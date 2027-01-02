package com.anongram.app.features.chats.data

import com.anongram.app.core.db.AnonGramEncryptedDb.DbScopeEvent
import com.anongram.app.features.chats.common.IChatSession
import com.anongram.app.features.chats.messages.domain.MessageAttachment

import kotlinx.coroutines.flow.StateFlow

/**
 * Контракт локального хранилища чат-сессий.
 *
 * InMemory-реализация обслуживает этап до подключения Rust-моста; с появлением
 * ICryptoBridge заменяется на FfiChatListRepository за тем же интерфейсом —
 * без единой правки в ViewModel и UI. Флаги alsoForPeer / forEveryone в сетевой
 * версии управляют удалением у собеседника; локально обе семантики эквивалентны.
 */
interface ChatListRepository {
    val sessionsFlow: StateFlow<List<IChatSession>>
    val hydratedScope: StateFlow<DbScopeEvent?>

    suspend fun loadSessions(): List<IChatSession>

    suspend fun setPinned(sessionIds: Collection<String>, pinned: Boolean): List<IChatSession>

    /** untilEpochMs: null — включить звук, 0L — навсегда, иначе epoch millis. */
    suspend fun setMuted(sessionIds: Collection<String>, untilEpochMs: Long?): List<IChatSession>

    suspend fun setArchived(sessionIds: Collection<String>, archived: Boolean): List<IChatSession>

    suspend fun markAsRead(sessionIds: Collection<String>): List<IChatSession>

    suspend fun clearHistory(
        sessionIds: Collection<String>,
        forEveryone: Boolean
    ): List<IChatSession>

    suspend fun deleteSessions(
        sessionIds: Collection<String>,
        alsoForPeer: Boolean
    ): List<IChatSession>

    /** Возвращает существующий личный чат по отпечатку либо создаёт новый. */
    suspend fun findOrCreateDirectChat(name: String, fingerprint: String): IChatSession

    /** Добавляет или обновляет локальную групповую сессию в списке чатов. */
    suspend fun upsertGroupSession(session: com.anongram.app.features.chats.group.GroupChatSession): List<IChatSession> =
        loadSessions()

    /** Черновики ввода по чатам: сохраняются из экрана чата, видны в списке. */
    suspend fun saveDraft(sessionId: String, text: String)
    suspend fun loadDrafts(): Map<String, String>

    /** Обновление последнего сообщения сессии (текст, дата, вложение). */
    suspend fun updateLastMessage(
        sessionId: String,
        preview: String,
        epochMs: Long,
        attachment: MessageAttachment? = null
    ): List<IChatSession>
}
