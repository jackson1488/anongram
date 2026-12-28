package com.anongram.app.features.chats.data

import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.core.db.schema.chats.ChatsDbDao
import com.anongram.app.core.db.schema.chats.PersistedChatMeta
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
 * - Загружает и сохраняет реальные и перенесённые чаты в шифрованную `anongram.db` (`chats`);
 * - Автоматически подхватывает потоковые обновления из [ChatsDbDao] при E2EE-переносе;
 * - При активном [DevModeStore] поддерживает 3 живых AI-чата: Алиса, Боб и совместную группу Алиса + Боб.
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
        AnonGramEncryptedDb.addScopeResetListener { _, _ ->
            synchronized(sessions) {
                sessions.clear()
                sessions.add(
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
                _sessionsFlow.value = emptyList()
            }
        }
        hydrateFromDbLocked()
        syncDevAiSessions(DevModeStore.state.value.enabled)
        scope.launch {
            DevModeStore.state.collect { devState ->
                syncDevAiSessions(devState.enabled, devState.aliceModel, devState.bobModel, devState.groupModel)
            }
        }
        scope.launch {
            AnonGramEncryptedDb.scopeStateFlow.collect { ev ->
                if (ev.unlocked) {
                    hydrateFromDbLocked()
                    syncDevAiSessions(DevModeStore.state.value.enabled)
                }
            }
        }
        scope.launch {
            ChatsDbDao.chatMetaUpdatesFlow.collect {
                if (AnonGramEncryptedDb.isUnlocked()) {
                    hydrateFromDbLocked()
                    syncDevAiSessions(DevModeStore.state.value.enabled)
                }
            }
        }
        scope.launch {
            ChatsDbDao.chatUpdatesFlow.collect { chatId ->
                if (AnonGramEncryptedDb.isUnlocked()) {
                    hydrateSingleChatFromDbLocked(chatId)
                }
            }
        }
    }

    private fun hydrateFromDbLocked() {
        if (!AnonGramEncryptedDb.isUnlocked()) return
        val dbMeta = ChatsDbDao.loadAllChatMeta()
        var changed = false
        synchronized(sessions) {
            if (sessions.removeAll { it.id != "0" && it !is GroupChatSession && !DevAiChatEngine.isDevSession(it.id) && it.id !in dbMeta }) {
                changed = true
            }
            for ((cid, meta) in dbMeta) {
                if (meta.isDeleted) {
                    if (cid != "0" && sessions.removeAll { it.id == cid }) changed = true
                    continue
                }
                val hydrated = metaToSession(meta)
                val idx = sessions.indexOfFirst { it.id == cid }
                if (idx >= 0) {
                    val cur = sessions[idx]
                    if (hydrated.lastMessageEpochMs != cur.lastMessageEpochMs ||
                        hydrated.lastMessagePreview != cur.lastMessagePreview ||
                        hydrated.unreadCount != cur.unreadCount ||
                        hydrated.isPinned != cur.isPinned ||
                        hydrated.isArchived != cur.isArchived ||
                        hydrated.avatarUri != cur.avatarUri ||
                        (hydrated.title.isNotBlank() && hydrated.title != cur.title)
                    ) {
                        sessions[idx] = hydrated
                        changed = true
                    }
                } else {
                    sessions.add(hydrated)
                    changed = true
                }
            }
            if (changed || _sessionsFlow.value.isEmpty()) {
                sortSessionsLocked()
                _sessionsFlow.value = sessions.toList()
            }
        }
    }

    private fun hydrateSingleChatFromDbLocked(chatId: String) {
        if (!AnonGramEncryptedDb.isUnlocked()) return
        val meta = ChatsDbDao.loadAllChatMeta()[chatId]
        val latest = ChatsDbDao.loadMessages(chatId, 1500).lastOrNull()
        synchronized(sessions) {
            val idx = sessions.indexOfFirst { it.id == chatId }
            if (meta == null || meta.isDeleted) {
                if (idx >= 0 && chatId != "0" && !DevAiChatEngine.isDevSession(chatId)) {
                    sessions.removeAt(idx)
                    sortSessionsLocked()
                    _sessionsFlow.value = sessions.toList()
                }
                return
            }
            if (idx >= 0) {
                val base = sessions[idx]
                val refreshedBase = metaToSession(meta)
                val updated = if (latest != null) {
                    refreshedBase.withLastMessage(
                        latest.text.ifBlank { attachmentPreview(latest.attachment) },
                        latest.epochMs,
                        latest.attachment
                    )
                } else {
                    refreshedBase.withLastMessage("", 0L, null)
                }
                if (updated != base) {
                    sessions[idx] = updated
                    sortSessionsLocked()
                    _sessionsFlow.value = sessions.toList()
                }
            } else {
                val created = if (latest != null) {
                    metaToSession(meta).withLastMessage(
                        latest.text.ifBlank { attachmentPreview(latest.attachment) },
                        latest.epochMs,
                        latest.attachment
                    )
                } else {
                    metaToSession(meta)
                }
                sessions.add(created)
                sortSessionsLocked()
                _sessionsFlow.value = sessions.toList()
            }
        }
    }

    private fun syncDevAiSessions(
        enabled: Boolean,
        aliceModel: String = DevModeStore.state.value.aliceModel,
        bobModel: String = DevModeStore.state.value.bobModel,
        groupModel: String = DevModeStore.state.value.groupModel
    ) {
        synchronized(sessions) {
            if (enabled) {
                val savedOffset = if (sessions.firstOrNull()?.id == "0") 1 else 0
                DevAiChatEngine.DEV_PRESETS.forEachIndexed { offset, preset ->
                    val idx = sessions.indexOfFirst { it.id == preset.id }
                    val modelTag = when (preset.botKey) {
                        "bob" -> bobModel
                        "group" -> "$aliceModel + $bobModel"
                        else -> aliceModel
                    }
                    if (idx < 0) {
                        val dbMeta = if (AnonGramEncryptedDb.isUnlocked()) ChatsDbDao.loadAllChatMeta()[preset.id] else null
                        val defaultPreview = when (preset.botKey) {
                            "group" -> "Алиса ($aliceModel) + Боб ($bobModel)"
                            else -> "Модель: $modelTag • потоковый AI + голос + медиа"
                        }
                        val created: IChatSession = if (dbMeta != null && !dbMeta.isDeleted) {
                            metaToSession(dbMeta)
                        } else if (preset.isGroup) {
                            GroupChatSession(
                                id = preset.id,
                                title = preset.title,
                                fingerprint = preset.fingerprint,
                                lastMessagePreview = defaultPreview,
                                lastMessageEpochMs = System.currentTimeMillis(),
                                isPinned = true,
                                tier = ChatSecurityTier.STANDARD,
                                memberCount = preset.memberCount
                            )
                        } else {
                            DirectChatSession(
                                id = preset.id,
                                title = preset.title,
                                fingerprint = preset.fingerprint,
                                lastMessagePreview = defaultPreview,
                                lastMessageEpochMs = System.currentTimeMillis(),
                                isPinned = true,
                                isOnline = true
                            )
                        }
                        sessions.add((savedOffset + offset).coerceAtMost(sessions.size), created)
                        if (AnonGramEncryptedDb.isUnlocked() && dbMeta == null) {
                            persistSessionMeta(created)
                        }
                    }
                }
            } else {
                sessions.removeAll { DevAiChatEngine.isDevSession(it.id) }
            }
            sortSessionsLocked()
            _sessionsFlow.value = sessions.toList()
        }
    }

    private fun notifyChanged() {
        synchronized(sessions) {
            sortSessionsLocked()
            _sessionsFlow.value = sessions.toList()
        }
    }

    private fun sortSessionsLocked() {
        sessions.sortWith(
            compareByDescending<IChatSession> { it.isPinned }
                .thenByDescending { it.lastMessageEpochMs }
        )
    }

    fun reloadFromDb() {
        hydrateFromDbLocked()
        syncDevAiSessions(DevModeStore.state.value.enabled)
    }

    override suspend fun loadSessions(): List<IChatSession> {
        hydrateFromDbLocked()
        syncDevAiSessions(DevModeStore.state.value.enabled)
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
                val updated = session.withLastMessage(
                    last.text.ifBlank { attachmentPreview(last.attachment) },
                    last.epochMs,
                    last.attachment
                )
                synchronized(sessions) {
                    val idx = sessions.indexOfFirst { it.id == session.id }
                    if (idx >= 0 && sessions[idx] != updated) {
                        sessions[idx] = updated
                        persistSessionMeta(updated)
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
                mutateAll(allowedToPin) { it.withPinned(true).also(::persistSessionMeta) }
            } else {
                mutateAll(sessionIds) { it.withPinned(false).also(::persistSessionMeta) }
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
            mutateAll(sessionIds) { it.withMutedUntil(untilEpochMs).also(::persistSessionMeta) }
        }
        notifyChanged()
        return synchronized(sessions) { sessions.toList() }
    }

    override suspend fun setArchived(
        sessionIds: Collection<String>,
        archived: Boolean
    ): List<IChatSession> {
        val syncableIds = sessionIds.filter { it.isNotBlank() && it != "0" && !it.startsWith("otp_") }
        synchronized(sessions) {
            mutateAll(sessionIds) { it.withArchived(archived).also(::persistSessionMeta) }
        }
        if (syncableIds.isNotEmpty()) {
            com.anongram.app.features.transfer.MultiDeviceChatSyncManager.publishChatArchiveSync(
                chatIds = syncableIds,
                isArchived = archived
            )
        }
        notifyChanged()
        return synchronized(sessions) { sessions.toList() }
    }

    override suspend fun markAsRead(sessionIds: Collection<String>): List<IChatSession> {
        val cleanIds = sessionIds.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        val matchedIds = mutableSetOf<String>()
        val newlyReadIds = mutableListOf<String>()
        synchronized(sessions) {
            sessions.forEach { s ->
                val isGroup = s is GroupChatSession
                val match = s.id in cleanIds || (!isGroup && cleanIds.any { cid ->
                    com.anongram.app.features.chats.direct.PeerPresenceStore.matchesPeer(s.id, cid) ||
                        com.anongram.app.features.chats.direct.PeerPresenceStore.matchesPeer(s.fingerprint, cid)
                })
                if (match) matchedIds += s.id
            }
            mutateAll(matchedIds) {
                if (it.unreadCount > 0 && it.id != "0" && !it.id.startsWith("otp_")) {
                    newlyReadIds += it.id
                }
                val next = when (it) {
                    is DirectChatSession -> it.copy(unreadCount = 0)
                    is GroupChatSession -> it.copy(unreadCount = 0)
                    is OtpBurnChatSession -> it.copy(unreadCount = 0)
                    else -> it
                }
                persistSessionMeta(next)
                next
            }
        }
        if (newlyReadIds.isNotEmpty()) {
            com.anongram.app.features.transfer.MultiDeviceChatSyncManager.publishChatReadSync(
                chatIds = newlyReadIds,
                readUpToMs = System.currentTimeMillis()
            )
        }
        notifyChanged()
        return synchronized(sessions) { sessions.toList() }
    }

    override suspend fun clearHistory(
        sessionIds: Collection<String>,
        forEveryone: Boolean
    ): List<IChatSession> {
        val now = System.currentTimeMillis()
        synchronized(sessions) {
            mutateAll(sessionIds) { it.withHistoryCleared().also(::persistSessionMeta) }
            if (AnonGramEncryptedDb.isUnlocked()) {
                sessionIds.forEach { cid ->
                    ChatsDbDao.markChatClearedBefore(cid, now)
                    ChatsDbDao.deleteMessagesUpTo(cid, now)
                }
            }
        }
        sessionIds.forEach { cid ->
            com.anongram.app.features.transfer.MultiDeviceChatSyncManager.publishChatClear(
                cid,
                now,
                forEveryone && cid != "0"
            )
        }
        notifyChanged()
        return synchronized(sessions) { sessions.toList() }
    }

    override suspend fun deleteSessions(
        sessionIds: Collection<String>,
        alsoForPeer: Boolean
    ): List<IChatSession> {
        val now = System.currentTimeMillis()
        val groupIdsToLeave = mutableListOf<String>()
        synchronized(sessions) {
            sessions.forEach { s ->
                if (s.id in sessionIds && s is GroupChatSession) {
                    groupIdsToLeave.add(s.id)
                }
            }
        }
        sessionIds.filter { it != "0" }.forEach { cid ->
            if (cid !in groupIdsToLeave && com.anongram.app.features.chats.group.data.DbGroupRepository.isGroup(cid)) {
                groupIdsToLeave.add(cid)
            }
            com.anongram.app.features.transfer.MultiDeviceChatSyncManager.publishChatDelete(
                cid,
                now,
                alsoForPeer
            )
        }
        if ("0" in sessionIds) {
            if (AnonGramEncryptedDb.isUnlocked()) {
                ChatsDbDao.markChatClearedBefore("0", now)
                ChatsDbDao.deleteMessagesUpTo("0", now)
            }
            com.anongram.app.features.transfer.MultiDeviceChatSyncManager.publishChatClear("0", now, false)
            com.anongram.app.features.transfer.MultiDeviceChatSyncManager.publishChatPinSync("0", emptyList(), false)
        }
        groupIdsToLeave.forEach { gid ->
            com.anongram.app.features.chats.group.data.DbGroupRepository.deleteOrLeaveGroup(gid)
        }
        synchronized(sessions) {
            sessions.removeAll { it.id in sessionIds && it.id != "0" }
            if (AnonGramEncryptedDb.isUnlocked()) {
                sessionIds.filter { it != "0" }.forEach { cid ->
                    ChatsDbDao.markChatClearedBefore(cid, now)
                    ChatsDbDao.deleteChatCompletely(cid)
                }
            }
        }
        notifyChanged()
        return synchronized(sessions) { sessions.toList() }
    }

    fun removeSessionImmediately(sessionId: String) {
        if (sessionId == "0") return
        val removed = synchronized(sessions) {
            sessions.removeAll { it.id == sessionId }
        }
        if (removed) notifyChanged()
    }

    override suspend fun findOrCreateDirectChat(name: String, fingerprint: String): IChatSession {
        val cleanFp = fingerprint.removePrefix("0x").removePrefix("0X").trim().lowercase()
        val isRealPeerId = cleanFp.length in 32..64 && cleanFp.all { it in '0'..'9' || it in 'a'..'f' }
        val deterministicId = if (isRealPeerId) "dm_$cleanFp" else null
        val contactAvatar = (com.anongram.app.features.contacts.data.InMemoryContactRepository.findByKeyOrId(cleanFp)
            ?: com.anongram.app.features.contacts.data.InMemoryContactRepository.findByKeyOrId(fingerprint))
            ?.avatarUri
            ?.takeIf { it.isNotBlank() }
        synchronized(sessions) {
            sessions.firstOrNull {
                it is DirectChatSession && (
                    (deterministicId != null && it.id.equals(deterministicId, ignoreCase = true)) ||
                        it.fingerprint.equals(fingerprint, ignoreCase = true) ||
                        (isRealPeerId && it.fingerprint.equals(cleanFp, ignoreCase = true))
                    )
            }?.let { existing ->
                val directExisting = existing as? DirectChatSession
                if (directExisting != null && contactAvatar != null && directExisting.avatarUri != contactAvatar) {
                    val idx = sessions.indexOfFirst { it.id == directExisting.id }
                    val updated = directExisting.copy(avatarUri = contactAvatar)
                    if (idx >= 0) sessions[idx] = updated
                    persistSessionMeta(updated)
                    notifyChanged()
                    return updated
                }
                return existing
            }

            val created = DirectChatSession(
                id = deterministicId ?: "d${nextId.incrementAndGet()}",
                title = name,
                fingerprint = if (isRealPeerId) cleanFp else fingerprint,
                lastMessagePreview = "",
                lastMessageEpochMs = System.currentTimeMillis(),
                avatarUri = contactAvatar
            )
            persistSessionMeta(created)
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
                val effectivePreview = preview.ifBlank { attachmentPreview(attachment) }
                val updated = current.withLastMessage(effectivePreview, epochMs, attachment)
                sessions[index] = updated
                persistSessionMeta(updated)
            }
        }
        notifyChanged()
        return synchronized(sessions) { sessions.toList() }
    }

    fun upsertGroupSessionFromSync(
        group: com.anongram.app.features.chats.group.domain.GroupDetailsUi,
        avatarSpec: String?
    ) {
        var changed = false
        synchronized(sessions) {
            val idx = sessions.indexOfFirst { it.id == group.groupId }
            if (idx >= 0) {
                val cur = sessions[idx] as? GroupChatSession
                if (cur != null) {
                    val updated = cur.copy(
                        title = group.title,
                        avatarUri = avatarSpec ?: cur.avatarUri.takeIf { group.viewerBanned },
                        memberCount = group.members.size,
                        description = group.description,
                        isPublic = group.groupType == com.anongram.app.features.chats.group.domain.GroupType.PUBLIC,
                        slowModeSec = group.slowModeSeconds
                    )
                    sessions[idx] = updated
                    persistSessionMeta(updated)
                    changed = true
                }
            } else {
                val saved = ChatsDbDao.loadAllChatMeta()[group.groupId]
                val created = GroupChatSession(
                    id = group.groupId,
                    title = group.title,
                    fingerprint = "GRP-" + group.groupId.takeLast(8).uppercase(),
                    lastMessagePreview = saved?.lastPreview.orEmpty(),
                    lastMessageEpochMs = saved?.lastTs ?: System.currentTimeMillis(),
                    isPinned = saved?.isPinned ?: false,
                    isArchived = saved?.isArchived ?: false,
                    mutedUntil = saved?.mutedUntilMs,
                    unreadCount = saved?.unreadCount ?: 0,
                    tier = ChatSecurityTier.POST_QUANTUM,
                    avatarUri = avatarSpec ?: saved?.avatarUri.takeIf { group.viewerBanned },
                    memberCount = group.members.size,
                    description = group.description,
                    isPublic = group.groupType == com.anongram.app.features.chats.group.domain.GroupType.PUBLIC,
                    slowModeSec = group.slowModeSeconds
                )
                sessions.add(0, created)
                persistSessionMeta(created)
                changed = true
            }
        }
        if (changed) notifyChanged()
    }

    private fun persistSessionMeta(session: IChatSession) {
        if (!AnonGramEncryptedDb.isUnlocked()) return
        val type = when (session) {
            is OtpBurnChatSession -> "otp"
            is GroupChatSession -> if (session.tier == ChatSecurityTier.POST_QUANTUM) "group_pq" else "group"
            else -> if (session.tier == ChatSecurityTier.POST_QUANTUM) "secret" else "direct"
        }
        ChatsDbDao.upsertChatMeta(
            PersistedChatMeta(
                chatId = session.id,
                title = session.title,
                chatType = type,
                fingerprint = session.fingerprint,
                lastPreview = session.lastMessagePreview,
                lastTs = session.lastMessageEpochMs,
                unreadCount = session.unreadCount,
                isPinned = session.isPinned,
                isArchived = session.isArchived,
                mutedUntilMs = session.mutedUntil,
                isDeleted = false,
                avatarUri = session.avatarUri
            )
        )
    }

    private fun metaToSession(meta: PersistedChatMeta): IChatSession {
        val t = meta.chatType.trim().lowercase()
        val isDev = DevAiChatEngine.isDevSession(meta.chatId)
        val displayTitle = DevAiChatEngine.DEV_PRESETS.firstOrNull { it.id == meta.chatId }?.title
            ?: meta.title
        val resolvedAvatarUri = meta.avatarUri?.takeIf { it.isNotBlank() }
            ?: (com.anongram.app.features.contacts.data.InMemoryContactRepository.findByKeyOrId(meta.chatId)
                ?: com.anongram.app.features.contacts.data.InMemoryContactRepository.findByKeyOrId(meta.fingerprint))
                ?.avatarUri
                ?.takeIf { it.isNotBlank() }
        return when {
            t == "otp" || t == "otp_pad" -> OtpBurnChatSession(
                id = meta.chatId,
                title = displayTitle,
                fingerprint = meta.fingerprint,
                lastMessagePreview = meta.lastPreview,
                lastMessageEpochMs = meta.lastTs,
                unreadCount = meta.unreadCount,
                isPinned = meta.isPinned,
                isArchived = meta.isArchived,
                mutedUntil = meta.mutedUntilMs,
                pagesLeft = 64
            )
            t == "group" || t == "group_pq" -> GroupChatSession(
                id = meta.chatId,
                title = displayTitle,
                fingerprint = meta.fingerprint,
                lastMessagePreview = meta.lastPreview,
                lastMessageEpochMs = meta.lastTs,
                unreadCount = meta.unreadCount,
                isPinned = meta.isPinned,
                isArchived = meta.isArchived,
                tier = if (t == "group_pq") ChatSecurityTier.POST_QUANTUM else ChatSecurityTier.STANDARD,
                mutedUntil = meta.mutedUntilMs,
                avatarUri = resolvedAvatarUri,
                memberCount = if (isDev) 3 else 4
            )
            else -> DirectChatSession(
                id = meta.chatId,
                title = displayTitle.ifBlank { if (meta.chatId == "0") "Избранное" else "Чат" },
                fingerprint = meta.fingerprint,
                lastMessagePreview = meta.lastPreview,
                lastMessageEpochMs = meta.lastTs,
                unreadCount = meta.unreadCount,
                isPinned = meta.isPinned,
                isOnline = isDev,
                isArchived = meta.isArchived,
                tier = if (t == "secret" || t == "post_quantum" || t == "pq") {
                    ChatSecurityTier.POST_QUANTUM
                } else {
                    ChatSecurityTier.STANDARD
                },
                mutedUntil = meta.mutedUntilMs,
                avatarUri = resolvedAvatarUri
            )
        }
    }

    override suspend fun upsertGroupSession(session: GroupChatSession): List<IChatSession> {
        return synchronized(sessions) {
            val idx = sessions.indexOfFirst { it.id == session.id }
            if (idx >= 0) {
                sessions[idx] = session
            } else {
                sessions.add(session)
            }
            val snap = sessions.toList()
            _sessionsFlow.value = snap
            snap
        }
    }

    private fun attachmentPreview(att: MessageAttachment?): String = when (att) {
        is MessageAttachment.Photo -> if (att.isVideo) "Видео" else "Фото"
        is MessageAttachment.MediaAlbum -> "Альбом (${att.items.size})"
        is MessageAttachment.Voice -> "Голосовое сообщение"
        is MessageAttachment.VideoCircle -> "Видеосообщение"
        is MessageAttachment.File -> att.name
        is MessageAttachment.FileGroup -> "Файлы (${att.items.size})"
        is MessageAttachment.Music -> "${att.artist} — ${att.title}"
        is MessageAttachment.MusicGroup -> "Треки (${att.items.size})"
        is MessageAttachment.Contact -> att.name
        is MessageAttachment.Geo -> "Геолокация"
        is MessageAttachment.Sticker -> att.symbol
        null -> ""
    }

    init {
        activeInstance = this
    }

    companion object {
        @Volatile
        var activeInstance: InMemoryChatListRepository? = null
    }
}
