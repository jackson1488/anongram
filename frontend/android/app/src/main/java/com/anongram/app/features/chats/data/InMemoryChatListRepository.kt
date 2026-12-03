package com.anongram.app.features.chats.data

import com.anongram.app.features.chats.common.ChatSecurityTier
import com.anongram.app.features.chats.common.IChatSession
import com.anongram.app.features.chats.direct.DirectChatSession
import com.anongram.app.features.chats.group.GroupChatSession
import com.anongram.app.features.chats.messages.data.ChatMessagesRepository
import com.anongram.app.features.chats.messages.domain.MessageAttachment
import com.anongram.app.features.chats.otp.OtpBurnChatSession
import com.anongram.app.features.devai.DevAiChatEngine
import com.anongram.app.features.settings.dev.data.DevModeStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

const val DEV_TEST_DATA_ENABLED = false

/**
 * Хранилище чат-сессий:
 * - В продакшен-режиме содержит только «Избранное» (`0`) и реальные чаты пользователя (без фейковых моков);
 * - При активном [DevModeStore] динамически добавляет живой AI-чат `AnonGram AI (Dev)`.
 */
class InMemoryChatListRepository(
    private val messagesRepository: ChatMessagesRepository? = null
) : ChatListRepository {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val nextId = AtomicLong(100)

    private val sessions = mutableListOf<IChatSession>(
        DirectChatSession(
            id = "0",
            title = "Избранное",
            fingerprint = "0x0000…SAVED",
            lastMessagePreview = "",
            lastMessageEpochMs = System.currentTimeMillis(),
            isPinned = true,
            lastMessageAttachment = null
        )
    )

    private val _sessionsFlow = MutableStateFlow<List<IChatSession>>(emptyList())
    override val sessionsFlow: StateFlow<List<IChatSession>> = _sessionsFlow.asStateFlow()

    init {
        syncDevAiSession(DevModeStore.state.value.enabled, DevModeStore.state.value.selectedModel)
        scope.launch {
            DevModeStore.state.collect { devState ->
                syncDevAiSession(devState.enabled, devState.selectedModel)
            }
        }
    }

    private fun syncDevAiSession(enabled: Boolean, modelName: String) {
        synchronized(sessions) {
            val idx = sessions.indexOfFirst { it.id == DevAiChatEngine.DEV_AI_SESSION_ID }
            if (enabled) {
                if (idx < 0) {
                    val savedCount = if (sessions.firstOrNull()?.id == "0") 1 else 0
                    sessions.add(
                        savedCount,
                        DirectChatSession(
                            id = DevAiChatEngine.DEV_AI_SESSION_ID,
                            title = DevAiChatEngine.DEV_AI_TITLE,
                            fingerprint = DevAiChatEngine.DEV_AI_FINGERPRINT,
                            lastMessagePreview = "Модель: $modelName • можно просить 10/100 фото, видео, гео",
                            lastMessageEpochMs = System.currentTimeMillis(),
                            isPinned = true,
                            isOnline = true
                        )
                    )
                }
            } else if (idx >= 0) {
                sessions.removeAt(idx)
            }
            _sessionsFlow.value = sessions.toList()
        }
    }

    private fun notifyChanged() {
        synchronized(sessions) {
            _sessionsFlow.value = sessions.toList()
        }
    }

    override suspend fun loadSessions(): List<IChatSession> {
        syncDevAiSession(DevModeStore.state.value.enabled, DevModeStore.state.value.selectedModel)
        if (messagesRepository != null) {
            syncWithMessages(messagesRepository)
        }
        return synchronized(sessions) { sessions.toList() }
    }

    suspend fun syncWithMessages(repo: ChatMessagesRepository) {
        var changed = false
        val snapshot = synchronized(sessions) { sessions.toList() }
        for (session in snapshot) {
            val msgs = repo.loadMessages(session.id)
            if (msgs.isNotEmpty()) {
                val last = msgs.last()
                val updated = session.withLastMessage(last.text, last.epochMs, last.attachment)
                synchronized(sessions) {
                    val idx = sessions.indexOfFirst { it.id == session.id }
                    if (idx >= 0 && sessions[idx] != updated) {
                        sessions[idx] = updated
                        changed = true
                    }
                }
            }
        }
        if (changed) notifyChanged()
    }

    override suspend fun setPinned(
        sessionIds: Collection<String>,
        pinned: Boolean
    ): List<IChatSession> {
        synchronized(sessions) {
            if (pinned) {
                val currentlyPinnedCount = sessions.count { it.isPinned && it.id !in sessionIds }
                val allowedCount = (10 - currentlyPinnedCount).coerceAtLeast(0)
                val allowedToPin = sessionIds.take(allowedCount).toSet()
                mutateAll(allowedToPin) { it.withPinned(true) }
            } else {
                mutateAll(sessionIds) { it.withPinned(false) }
            }
        }
        notifyChanged()
        return synchronized(sessions) { sessions.toList() }
    }

    override suspend fun setMuted(
        sessionIds: Collection<String>,
        untilEpochMs: Long?
    ): List<IChatSession> {
        synchronized(sessions) {
            mutateAll(sessionIds) { it.withMutedUntil(untilEpochMs) }
        }
        notifyChanged()
        return synchronized(sessions) { sessions.toList() }
    }

    override suspend fun setArchived(
        sessionIds: Collection<String>,
        archived: Boolean
    ): List<IChatSession> {
        synchronized(sessions) {
            mutateAll(sessionIds) { it.withArchived(archived) }
        }
        notifyChanged()
        return synchronized(sessions) { sessions.toList() }
    }

    override suspend fun markAsRead(sessionIds: Collection<String>): List<IChatSession> {
        synchronized(sessions) {
            mutateAll(sessionIds) {
                when (it) {
                    is DirectChatSession -> it.copy(unreadCount = 0)
                    is GroupChatSession -> it.copy(unreadCount = 0)
                    is OtpBurnChatSession -> it.copy(unreadCount = 0)
                    else -> it
                }
            }
        }
        notifyChanged()
        return synchronized(sessions) { sessions.toList() }
    }

    override suspend fun clearHistory(
        sessionIds: Collection<String>,
        forEveryone: Boolean
    ): List<IChatSession> {
        synchronized(sessions) {
            mutateAll(sessionIds) { it.withHistoryCleared() }
        }
        notifyChanged()
        return synchronized(sessions) { sessions.toList() }
    }

    override suspend fun deleteSessions(
        sessionIds: Collection<String>,
        alsoForPeer: Boolean
    ): List<IChatSession> {
        synchronized(sessions) {
            sessions.removeAll { it.id in sessionIds && it.id != "0" }
        }
        notifyChanged()
        return synchronized(sessions) { sessions.toList() }
    }

    override suspend fun findOrCreateDirectChat(name: String, fingerprint: String): IChatSession {
        synchronized(sessions) {
            sessions.firstOrNull { it is DirectChatSession && it.fingerprint == fingerprint }
                ?.let { return it }

            val created = DirectChatSession(
                id = "d${nextId.incrementAndGet()}",
                title = name,
                fingerprint = fingerprint,
                lastMessagePreview = "",
                lastMessageEpochMs = System.currentTimeMillis()
            )
            val pinnedCount = sessions.count { it.isPinned }
            sessions.add(pinnedCount, created)
            notifyChanged()
            return created
        }
    }

    private fun mutateAll(
        sessionIds: Collection<String>,
        transform: (IChatSession) -> IChatSession
    ) {
        for (index in sessions.indices) {
            val session = sessions[index]
            if (session.id in sessionIds) {
                sessions[index] = transform(session)
            }
        }
    }

    private val drafts = mutableMapOf<String, String>()

    override suspend fun saveDraft(sessionId: String, text: String) {
        if (text.isBlank()) drafts.remove(sessionId) else drafts[sessionId] = text
    }

    override suspend fun loadDrafts(): Map<String, String> = drafts.toMap()

    override suspend fun updateLastMessage(
        sessionId: String,
        preview: String,
        epochMs: Long,
        attachment: MessageAttachment?
    ): List<IChatSession> {
        synchronized(sessions) {
            val index = sessions.indexOfFirst { it.id == sessionId }
            if (index >= 0) {
                val current = sessions[index]
                val updated = current.withLastMessage(preview, epochMs, attachment)
                sessions.removeAt(index)
                if (updated.isPinned) {
                    sessions.add(0, updated)
                } else {
                    val pinnedCount = sessions.count { it.isPinned }
                    sessions.add(pinnedCount, updated)
                }
            }
        }
        notifyChanged()
        return synchronized(sessions) { sessions.toList() }
    }
}
