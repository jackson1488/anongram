package com.anongram.app.core.db.schema.chats

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.core.db.schema.core.SecureKvDao
import com.anongram.app.features.chats.media.data.MediaVaultManager
import com.anongram.app.features.chats.messages.domain.ChatMessage
import com.anongram.app.features.chats.messages.domain.FileKind
import com.anongram.app.features.chats.messages.domain.LinkPreview
import com.anongram.app.features.chats.messages.domain.MessageAttachment
import com.anongram.app.features.chats.messages.domain.MessageDirection
import com.anongram.app.features.chats.messages.domain.MessageStatus
import com.anongram.app.features.chats.messages.domain.matchesQuery
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import org.json.JSONArray
import org.json.JSONObject

data class PersistedChatMeta(
    val chatId: String,
    val title: String,
    val chatType: String,
    val fingerprint: String,
    val lastPreview: String,
    val lastTs: Long,
    val unreadCount: Int,
    val isPinned: Boolean,
    val isArchived: Boolean,
    val mutedUntilMs: Long?,
    val isDeleted: Boolean = false,
    val avatarUri: String? = null
)

/**
 * DAO для зашифрованных таблиц `chats` и `messages` в `anongram.db`.
 */
object ChatsDbDao {

    private val _chatUpdatesFlow = MutableSharedFlow<String>(extraBufferCapacity = 64)
    val chatUpdatesFlow: SharedFlow<String> = _chatUpdatesFlow.asSharedFlow()

    private val _chatMetaUpdatesFlow = MutableSharedFlow<Unit>(extraBufferCapacity = 16)
    val chatMetaUpdatesFlow: SharedFlow<Unit> = _chatMetaUpdatesFlow.asSharedFlow()

    private val _chatDeletedFlow = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val chatDeletedFlow: SharedFlow<String> = _chatDeletedFlow.asSharedFlow()

    fun notifyChatUpdated(chatId: String) {
        _chatUpdatesFlow.tryEmit(chatId)
        _chatMetaUpdatesFlow.tryEmit(Unit)
    }

    fun notifyChatMetaUpdated() {
        _chatMetaUpdatesFlow.tryEmit(Unit)
    }

    private fun pinnedMsgsKvKey(chatId: String): String = "chat_pinned_msgs_${chatId.trim()}"

    fun loadPinnedMessageIds(chatId: String): List<String> {
        val clean = chatId.trim()
        if (clean.isEmpty() || !AnonGramEncryptedDb.isUnlocked()) return emptyList()
        val raw = SecureKvDao.get(pinnedMsgsKvKey(clean)) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val mid = arr.optString(i, "").trim()
                    if (mid.isNotEmpty() && mid !in this) add(mid)
                }
            }
        }.getOrDefault(emptyList())
    }

    fun savePinnedMessageIds(chatId: String, ids: List<String>, notify: Boolean = true) {
        val clean = chatId.trim()
        if (clean.isEmpty() || !AnonGramEncryptedDb.isUnlocked()) return
        val deduped = ids.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        SecureKvDao.put(pinnedMsgsKvKey(clean), JSONArray(deduped).toString())
        if (notify) {
            _chatUpdatesFlow.tryEmit(clean)
        }
    }

    fun clearPinnedMessageIds(chatId: String) {
        val clean = chatId.trim()
        if (clean.isEmpty() || !AnonGramEncryptedDb.isUnlocked()) return
        SecureKvDao.put(pinnedMsgsKvKey(clean), "[]")
    }

    private const val SAVED_PIN_STAMP = "saved_pin_stamp_v1"
    fun savedPinStamp(): Pair<Long,String> = runCatching {
        JSONObject(SecureKvDao.get(SAVED_PIN_STAMP).orEmpty()).let { it.optLong("at") to it.optString("device") }
    }.getOrDefault(0L to "")

    @Synchronized
    fun applySavedPinStamp(at: Long, device: String): Boolean {
        val old = savedPinStamp()
        if (at < old.first || (at == old.first && device < old.second)) return false
        SecureKvDao.put(SAVED_PIN_STAMP, JSONObject().put("at",at).put("device",device).toString())
        return true
    }

    fun savedRevision(messageId: String): Pair<Long,String> {
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return 0L to ""
        return runCatching {
            db.query("SELECT payload_json FROM messages WHERE chat_id = '0' AND message_id = ? AND is_deleted = 0 LIMIT 1",
                arrayOf(messageId)).use { c ->
                if(c.moveToFirst()) JSONObject(c.getString(0)).let { it.optLong("savedUpdatedAt") to it.optString("savedUpdateId") }
                else 0L to ""
            }
        }.getOrDefault(0L to "")
    }

    fun savedDeletedIds(): List<String> {
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return emptyList()
        return runCatching {
            ensureTombstonesTable(db)
            db.query("SELECT item_id FROM chat_tombstones WHERE chat_id = '0' AND kind = 'msg'",emptyArray<String>()).use { c ->
                buildList { while(c.moveToNext()) add(c.getString(0)) }
            }
        }.getOrDefault(emptyList())
    }

    fun hasMessageInChat(chatId: String, messageId: String): Boolean {
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return false
        return runCatching {
            db.query("SELECT 1 FROM messages WHERE chat_id = ? AND message_id = ? AND is_deleted = 0 LIMIT 1",
                arrayOf(chatId, messageId)).use { it.moveToFirst() }
        }.getOrDefault(false)
    }

    fun hasMessages(chatId: String): Boolean {
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return false
        return runCatching {
            db.query(
                "SELECT 1 FROM messages WHERE chat_id = ? AND is_deleted = 0 LIMIT 1",
                arrayOf(chatId)
            ).use { it.moveToFirst() }
        }.getOrDefault(false)
    }

    fun loadMessage(chatId: String, messageId: String): ChatMessage? {
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return null
        return runCatching {
            db.query(
                "SELECT sender_id, body, reply_to_id, status, payload_json, created_at, edited_at " +
                    "FROM messages WHERE chat_id = ? AND message_id = ? AND is_deleted = 0 LIMIT 1",
                arrayOf(chatId, messageId)
            ).use { row ->
                if (!row.moveToFirst()) return@use null
                decodeMessage(
                    id = messageId, senderId = row.getString(0), body = row.getString(1),
                    replyToId = row.getString(2), statusOrd = row.getInt(3), payloadRaw = row.getString(4),
                    createdAt = row.getLong(5), isEdited = !row.isNull(6) && row.getLong(6) > 0L
                )
            }
        }.getOrNull()
    }

    fun loadUnreadMessages(chatId: String, limit: Int, throughMs: Long = Long.MAX_VALUE): List<ChatMessage> {
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return emptyList()
        return runCatching {
            db.query(
                "SELECT message_id, sender_id, body, reply_to_id, status, payload_json, created_at, edited_at " +
                    "FROM messages WHERE chat_id = ? AND is_deleted = 0 AND sender_id = 'INCOMING' " +
                    "AND instr(payload_json, '\"isUnread\":true') > 0 AND created_at <= ? " +
                    "ORDER BY created_at DESC, message_id DESC LIMIT ?",
                arrayOf(chatId, throughMs.toString(), limit.toString())
            ).use { row ->
                buildList {
                    while (row.moveToNext()) {
                        add(decodeMessage(
                            id = row.getString(0), senderId = row.getString(1), body = row.getString(2),
                            replyToId = row.getString(3), statusOrd = row.getInt(4), payloadRaw = row.getString(5),
                            createdAt = row.getLong(6), isEdited = !row.isNull(7) && row.getLong(7) > 0L
                        ))
                    }
                }.asReversed()
            }
        }.getOrDefault(emptyList())
    }

    fun loadMessages(chatId: String, limit: Int = 1000): List<ChatMessage> =
        loadMessagesPage(chatId, null, limit)

    fun loadMessagesPage(chatId: String, before: ChatMessage?, limit: Int): List<ChatMessage> {
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return emptyList()
        return runCatching {
            val out = mutableListOf<ChatMessage>()
            val cursor = if (before == null) "" else " AND (created_at < ? OR (created_at = ? AND message_id < ?))"
            val args = if (before == null) arrayOf(chatId, limit.toString()) else
                arrayOf(chatId, before.epochMs.toString(), before.epochMs.toString(), before.id, limit.toString())
            db.query(
                "SELECT message_id, sender_id, body, reply_to_id, status, payload_json, created_at, edited_at " +
                    "FROM messages WHERE chat_id = ? AND is_deleted = 0$cursor ORDER BY created_at DESC, message_id DESC LIMIT ?",
                args
            ).use { c ->
                while (c.moveToNext()) {
                    val id = c.getString(0)
                    val senderId = c.getString(1)
                    val body = c.getString(2)
                    val replyToId = if (c.isNull(3)) null else c.getString(3)
                    val statusOrd = c.getInt(4)
                    val payloadRaw = c.getString(5)
                    val createdAt = c.getLong(6)
                    val isEdited = !c.isNull(7) && c.getLong(7) > 0L
                    out += decodeMessage(id, senderId, body, replyToId, statusOrd, payloadRaw, createdAt, isEdited)
                }
            }
            out.asReversed()
        }.getOrDefault(emptyList())
    }


    private fun ensureTombstonesTable(db: SupportSQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS chat_tombstones (
                chat_id TEXT NOT NULL,
                item_id TEXT NOT NULL,
                kind TEXT NOT NULL,
                ts INTEGER NOT NULL,
                PRIMARY KEY(chat_id, item_id, kind)
            )
            """.trimIndent()
        )
    }

    fun markMessageDeletedTombstone(chatId: String, messageId: String) {
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return
        runCatching {
            ensureTombstonesTable(db)
            val cv = ContentValues().apply {
                put("chat_id", chatId)
                put("item_id", messageId)
                put("kind", "msg")
                put("ts", System.currentTimeMillis())
            }
            db.insert("chat_tombstones", SQLiteDatabase.CONFLICT_REPLACE, cv)
        }
    }

    fun isMessageDeletedTombstone(chatId: String, messageId: String): Boolean {
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return false
        return runCatching {
            ensureTombstonesTable(db)
            db.query(
                "SELECT 1 FROM chat_tombstones WHERE chat_id = ? AND item_id = ? AND kind = 'msg' LIMIT 1",
                arrayOf(chatId, messageId)
            ).use { it.moveToFirst() }
        }.getOrDefault(false)
    }

    fun markChatClearedBefore(chatId: String, beforeEpochMs: Long) {
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return
        runCatching {
            ensureTombstonesTable(db)
            db.beginTransaction()
            try {
                val targetTs = maxOf(getChatClearedBefore(chatId), beforeEpochMs)
                val cv = ContentValues().apply {
                    put("chat_id", chatId)
                    put("item_id", "__clear__")
                    put("kind", "clear_before")
                    put("ts", targetTs)
                }
                db.insert("chat_tombstones", SQLiteDatabase.CONFLICT_REPLACE, cv)
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
        }
    }

    fun getChatClearedBefore(chatId: String): Long {
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return 0L
        return runCatching {
            ensureTombstonesTable(db)
            db.query(
                "SELECT ts FROM chat_tombstones WHERE chat_id = ? AND item_id = '__clear__' AND kind = 'clear_before' LIMIT 1",
                arrayOf(chatId)
            ).use { c ->
                if (c.moveToFirst()) c.getLong(0) else 0L
            }
        }.getOrDefault(0L)
    }

    fun deleteMessagesUpTo(chatId: String, beforeEpochMs: Long) {
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return
        runCatching {
            val candidateFileIds = linkedSetOf<String>()
            val msgIds = mutableListOf<String>()
            db.query(
                "SELECT message_id, payload_json FROM messages WHERE chat_id = ? AND created_at <= ?",
                arrayOf(chatId, beforeEpochMs.toString())
            ).use { c ->
                while (c.moveToNext()) {
                    msgIds.add(c.getString(0))
                    val payloadRaw = c.getString(1)
                    candidateFileIds.addAll(extractVaultFileIds(payloadRaw))
                }
            }

            db.beginTransaction()
            try {
                db.delete(
                    "messages",
                    "chat_id = ? AND created_at <= ?",
                    arrayOf(chatId, beforeEpochMs.toString())
                )
                msgIds.forEach { mid ->
                    db.delete("messages_fts", "message_id = ?", arrayOf(mid))
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }

            if (chatId == "0") {
                val removed = msgIds.toSet()
                savePinnedMessageIds(chatId, loadPinnedMessageIds(chatId).filterNot { it in removed }, notify = false)
            }
            shredUnreferencedMedia(db, candidateFileIds)
            recomputeChatLastMessageMeta(db, chatId)
            AnonGramEncryptedDb.runCheckpointTruncate()
            _chatUpdatesFlow.tryEmit(chatId)
            _chatMetaUpdatesFlow.tryEmit(Unit)
        }
    }

    fun deleteChatCompletely(chatId: String) {
        clearChatMessages(chatId)
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return
        runCatching {
            db.beginTransaction()
            try {
                db.delete("chats", "chat_id = ?", arrayOf(chatId))
                db.delete("chat_drafts", "chat_id = ?", arrayOf(chatId))
                db.delete("per_chat_settings", "chat_id = ?", arrayOf(chatId))
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            AnonGramEncryptedDb.getAppContextOrNull()?.let { ctx ->
                com.anongram.app.features.chats.media.data.MediaVaultManager.clearChatMedia(ctx, chatId)
            }
            com.anongram.app.core.db.AnonGramGroupsDb.deleteGroupPhysically(chatId)
            AnonGramEncryptedDb.runCheckpointTruncate()
            _chatDeletedFlow.tryEmit(chatId)
            _chatMetaUpdatesFlow.tryEmit(Unit)
        }
    }

    /** Checked under the same transaction as the write, not before a competing local edit. */
    private fun acceptSavedUpsert(db: SupportSQLiteDatabase, message: ChatMessage): Boolean {
        if (isMessageDeletedTombstone("0",message.id) || message.epochMs <= getChatClearedBefore("0")) return false
        if (db.query("SELECT 1 FROM messages WHERE message_id = ? AND chat_id != '0' LIMIT 1", arrayOf(message.id))
                .use { it.moveToFirst() }) return false
        val prior = savedRevision(message.id)
        return prior.first < message.savedUpdatedAt ||
            (prior.first == message.savedUpdatedAt && prior.second <= message.savedUpdateId)
    }

    fun markSavedCommitted(messageId: String, revision: Pair<Long,String>): Boolean {
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return false
        db.beginTransaction()
        try {
            if (!hasMessageInChat("0",messageId) || savedRevision(messageId) != revision) return false
            val cv = ContentValues().apply { put("status",MessageStatus.SENT.ordinal) }
            if (db.update("messages",SQLiteDatabase.CONFLICT_ABORT,cv,"chat_id='0' AND message_id=?",arrayOf(messageId)) <= 0) return false
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        _chatUpdatesFlow.tryEmit("0")
        return true
    }

    fun hasSavedMessagesBefore(epochMs: Long): Boolean {
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return true
        return runCatching {
            db.query("SELECT 1 FROM messages WHERE chat_id='0' AND created_at <= ? LIMIT 1",
                arrayOf(epochMs.toString())).use { it.moveToFirst() }
        }.getOrDefault(true)
    }

    @Synchronized
    fun applySavedPins(at: Long, device: String, ids: List<String>): Boolean {
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return false
        db.beginTransaction()
        try {
            val stamp = savedPinStamp()
            if (at < stamp.first || (at == stamp.first && device < stamp.second) || at < getChatClearedBefore("0")) {
                db.setTransactionSuccessful()
                return true
            }
            val expected = ids.distinct().filter { !isMessageDeletedTombstone("0",it) }
            if (!applySavedPinStamp(at,device)) return false
            savePinnedMessageIds("0",expected,notify=false)
            if (savedPinStamp() != (at to device) || loadPinnedMessageIds("0") != expected) return false
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        notifyChatUpdated("0")
        return true
    }

    fun upsertMessage(chatId: String, message: ChatMessage, groupPeer: String? = null): Boolean {
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return false
        return runCatching {
            db.beginTransaction()
            try {
                if (isMessageDeletedTombstone(chatId, message.id) ||
                    (chatId == "0" && !acceptSavedUpsert(db,message)) ||
                    !canUpsert(db, chatId, message.id, groupPeer, message.isEdited)
                ) return@runCatching false
                db.insert("messages", SQLiteDatabase.CONFLICT_REPLACE, toContentValues(chatId, message))
                upsertFtsRow(db, chatId, message)
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            _chatUpdatesFlow.tryEmit(chatId)
            true
        }.getOrDefault(false)
    }

    fun canReceiveMessage(chatId: String, messageId: String, groupPeer: String?, isEdited: Boolean): Boolean {
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return false
        return runCatching { canUpsert(db, chatId, messageId, groupPeer, isEdited) }.getOrDefault(false)
    }

    private fun canUpsert(
        db: SupportSQLiteDatabase,
        chatId: String,
        messageId: String,
        groupPeer: String?,
        isEdited: Boolean
    ): Boolean = db.query(
        "SELECT chat_id, sender_id, payload_json, is_deleted FROM messages WHERE message_id = ? LIMIT 1",
        arrayOf(messageId)
    ).use { row ->
        if (!row.moveToFirst()) return@use groupPeer == null || !isEdited
        if (row.getString(0) != chatId || row.getInt(3) != 0) return@use false
        if (groupPeer == null) return@use true
        if (!isEdited || row.getString(1) != MessageDirection.INCOMING.name) return@use false
        val payload = JSONObject(row.getString(2))
        !payload.optBoolean("isSystemEvent") && payload.optString("serviceAction").isBlank() &&
            payload.optString("senderId").equals(groupPeer, ignoreCase = true)
    }

    fun upsertMessagesBatch(chatId: String, messages: List<ChatMessage>) {
        if (messages.isEmpty()) return
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return
        runCatching {
            db.beginTransaction()
            try {
                for (msg in messages) {
                    if (isMessageDeletedTombstone(chatId, msg.id)) continue
                    if (chatId == "0" && !acceptSavedUpsert(db,msg)) continue
                    if (!canUpsert(db, chatId, msg.id, groupPeer = null, isEdited = msg.isEdited)) continue
                    db.insert("messages", SQLiteDatabase.CONFLICT_REPLACE, toContentValues(chatId, msg))
                    upsertFtsRow(db, chatId, msg)
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            _chatUpdatesFlow.tryEmit(chatId)
        }
    }

    fun groupMessageAuthor(chatId: String, messageId: String): String? {
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return null
        return runCatching {
            db.query(
                "SELECT payload_json FROM messages WHERE chat_id = ? AND message_id = ? AND is_deleted = 0 LIMIT 1",
                arrayOf(chatId, messageId)
            ).use { cursor ->
                if (cursor.moveToFirst()) JSONObject(cursor.getString(0)).optString("senderId").takeIf { it.isNotBlank() } else null
            }
        }.getOrNull()
    }

    fun markMessageDeleted(messageId: String, expectedChatId: String? = null) {
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return
        runCatching {
            var payloadRaw: String? = null
            var chatId: String? = null
            val predicate = if (expectedChatId == null) "message_id = ?" else "message_id = ? AND chat_id = ?"
            val args = if (expectedChatId == null) arrayOf(messageId) else arrayOf(messageId, expectedChatId)
            db.query("SELECT chat_id, payload_json FROM messages WHERE $predicate LIMIT 1", args).use { c ->
                if (c.moveToFirst()) {
                    chatId = c.getString(0)
                    payloadRaw = c.getString(1)
                }
            }
            val candidateFileIds = extractVaultFileIds(payloadRaw)

            db.delete("messages", predicate, args)
            db.delete("messages_fts", predicate, args)

            shredUnreferencedMedia(db, candidateFileIds)
            chatId?.let { cid ->
                val curPinned = loadPinnedMessageIds(cid)
                if (messageId in curPinned) {
                    savePinnedMessageIds(cid, curPinned.filterNot { it == messageId }, notify = false)
                }
                recomputeChatLastMessageMeta(db, cid)
                _chatUpdatesFlow.tryEmit(cid)
            }
            _chatMetaUpdatesFlow.tryEmit(Unit)
            AnonGramEncryptedDb.runCheckpointTruncate()
        }
    }

    fun clearChatMessages(chatId: String) {
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return
        runCatching {
            val candidateFileIds = linkedSetOf<String>()
            db.query("SELECT payload_json FROM messages WHERE chat_id = ?", arrayOf(chatId)).use { c ->
                while (c.moveToNext()) {
                    val payloadRaw = c.getString(0)
                    candidateFileIds.addAll(extractVaultFileIds(payloadRaw))
                }
            }
            db.query("SELECT file_id FROM media_index WHERE chat_id = ?", arrayOf(chatId)).use { c ->
                while (c.moveToNext()) {
                    candidateFileIds.add(c.getString(0))
                }
            }

            db.delete("messages", "chat_id = ?", arrayOf(chatId))
            db.delete("messages_fts", "chat_id = ?", arrayOf(chatId))
            clearPinnedMessageIds(chatId)

            shredUnreferencedMedia(db, candidateFileIds)
            recomputeChatLastMessageMeta(db, chatId)
            AnonGramEncryptedDb.runCheckpointTruncate()
            _chatUpdatesFlow.tryEmit(chatId)
            _chatMetaUpdatesFlow.tryEmit(Unit)
        }
    }

    fun deleteChatMeta(chatId: String) {
        clearChatMessages(chatId)
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return
        runCatching {
            db.delete("chats", "chat_id = ?", arrayOf(chatId))
            _chatDeletedFlow.tryEmit(chatId)
            _chatMetaUpdatesFlow.tryEmit(Unit)
        }
    }

    private fun recomputeChatLastMessageMeta(db: SupportSQLiteDatabase, chatId: String) {
        runCatching {
            var found = false
            var preview = ""
            var ts = 0L
            db.query(
                "SELECT body, payload_json, created_at FROM messages WHERE chat_id = ? AND is_deleted = 0 ORDER BY created_at DESC LIMIT 1",
                arrayOf(chatId)
            ).use { c ->
                if (c.moveToFirst()) {
                    found = true
                    val body = c.getString(0).orEmpty()
                    val payloadRaw = c.getString(1)
                    ts = c.getLong(2)
                    preview = if (body.isNotBlank()) {
                        body
                    } else {
                        val decoded = runCatching {
                            decodeMessage("", "", body, null, 0, payloadRaw, ts, false)
                        }.getOrNull()
                        when (val att = decoded?.attachment) {
                            is MessageAttachment.Voice -> "Голосовое сообщение"
                            is MessageAttachment.VideoCircle -> "Видеосообщение"
                            is MessageAttachment.Photo -> if (att.isVideo) "Видео" else "Фото"
                            is MessageAttachment.Music -> att.title.ifBlank { "Аудио" }
                            is MessageAttachment.MusicGroup -> "Аудио (${att.items.size})"
                            is MessageAttachment.MediaAlbum -> "Альбом (${att.items.size})"
                            is MessageAttachment.File -> att.name.ifBlank { "Файл" }
                            is MessageAttachment.FileGroup -> "Файлы (${att.items.size})"
                            is MessageAttachment.Geo -> "Геопозиция"
                            is MessageAttachment.Contact -> att.name.ifBlank { "Контакт" }
                            is MessageAttachment.Sticker -> "Стикер"
                            null -> ""
                        }
                    }
                }
            }
            val unreadTotal = if (found) {
                loadMessages(chatId, 500).count { it.isUnread }
            } else {
                0
            }
            val cv = ContentValues().apply {
                put("last_msg_preview", if (found) preview else "")
                put("last_msg_ts", if (found) ts else 0L)
                put("unread_count", unreadTotal)
            }
            if (com.anongram.app.core.db.AnonGramGroupsDb.hasGroupChat(chatId)) {
                com.anongram.app.core.db.AnonGramGroupsDb.updateGroupChatSummary(
                    chatId = chatId,
                    preview = if (found) preview else "",
                    ts = if (found) ts else 0L,
                    unreadCount = unreadTotal
                )
            } else {
                db.update("chats", SQLiteDatabase.CONFLICT_REPLACE, cv, "chat_id = ?", arrayOf(chatId))
            }
        }
    }

    fun clearAllDrafts() {
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return
        runCatching {
            db.delete("chat_drafts", null, null)
        }
    }

    fun markAllRead(chatId: String) {
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return
        runCatching {
            val msgs = loadMessages(chatId, 200).filter { it.isUnread }
            if (msgs.isNotEmpty()) {
                upsertMessagesBatch(chatId, msgs.map { it.copy(isUnread = false) })
            }
            db.execSQL("UPDATE chats SET unread_count = 0 WHERE chat_id = ?", arrayOf(chatId))
            if (com.anongram.app.core.db.AnonGramGroupsDb.hasGroupChat(chatId)) {
                com.anongram.app.core.db.AnonGramGroupsDb.updateGroupChatUnread(chatId, 0)
            }
            _chatMetaUpdatesFlow.tryEmit(Unit)
        }
    }

    /**
     * Обновляет статус архивации указанных чатов (вызывается из E2EE `chat_archive_sync`).
     */
    fun setChatsArchived(chatIds: Collection<String>, archived: Boolean) {
        if (chatIds.isEmpty()) return
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return
        runCatching {
            val now = System.currentTimeMillis()
            val flag = if (archived) 1 else 0
            chatIds.forEach { cid ->
                val clean = cid.trim()
                if (clean.isNotEmpty() && clean != "0") {
                    db.execSQL(
                        "UPDATE chats SET is_archived = ?, updated_at = ? WHERE chat_id = ?",
                        arrayOf(flag, now, clean)
                    )
                }
            }
            com.anongram.app.core.db.AnonGramGroupsDb.setGroupChatsArchived(chatIds, archived)
            _chatMetaUpdatesFlow.tryEmit(Unit)
        }
    }

    /**
     * Помечает чат прочитанным до `readUpToMs` (вызывается из E2EE `chat_read_sync` от другого устройства).
     */
    fun markChatReadUpTo(chatId: String, readUpToMs: Long) {
        val clean = chatId.trim()
        if (clean.isEmpty()) return
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return
        runCatching {
            val through = if (readUpToMs > 0L) readUpToMs else Long.MAX_VALUE
            val unread = "\"isUnread\":true"
            val remainingUnread: Int
            db.beginTransaction()
            try {
                db.execSQL(
                    "UPDATE messages SET payload_json = replace(payload_json, ?, ?) " +
                        "WHERE chat_id = ? AND is_deleted = 0 AND sender_id = 'INCOMING' " +
                        "AND created_at <= ? AND instr(payload_json, ?) > 0",
                    arrayOf(unread, "\"isUnread\":false", clean, through, unread)
                )
                remainingUnread = db.query(
                    "SELECT count(*) FROM messages WHERE chat_id = ? AND is_deleted = 0 " +
                        "AND sender_id = 'INCOMING' AND instr(payload_json, ?) > 0",
                    arrayOf(clean, unread)
                ).use { row -> row.moveToFirst(); row.getInt(0) }
                db.execSQL("UPDATE chats SET unread_count = ? WHERE chat_id = ?", arrayOf(remainingUnread, clean))
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            if (com.anongram.app.core.db.AnonGramGroupsDb.hasGroupChat(clean)) {
                com.anongram.app.core.db.AnonGramGroupsDb.updateGroupChatUnread(clean, remainingUnread)
            }
            _chatUpdatesFlow.tryEmit(clean)
            _chatMetaUpdatesFlow.tryEmit(Unit)
        }
    }

    internal fun markOutgoingMessagesReadInChat(chatId: String, ids: List<String>): Boolean {
        if (ids.isEmpty()) return true
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return false
        return runCatching {
            val matchIds = ids.joinToString(",") { "?" }
            val args = arrayOf(MessageStatus.READ.ordinal.toString(), chatId,
                MessageStatus.SENT.ordinal.toString(), MessageStatus.SENDING.ordinal.toString()) + ids
            db.execSQL(
                "UPDATE messages SET status = ? WHERE chat_id = ? AND is_deleted = 0 " +
                    "AND sender_id = 'OUTGOING' AND status IN (?, ?) AND message_id IN ($matchIds)",
                args
            )
            _chatUpdatesFlow.tryEmit(chatId)
        }.isSuccess
    }

    fun markOutgoingMessagesReadByPeer(
        publicId: String,
        masterVkHex: String = "",
        readIds: List<String> = emptyList(),
        lastReadId: String = "",
        groupId: String = ""
    ) {
        val cleanGroup = groupId.trim().lowercase()
        val cleanPid = publicId.trim().removePrefix("dm_").removePrefix("0x").lowercase()
        val cleanVk = masterVkHex.trim().removePrefix("dm_").removePrefix("0x").lowercase()
        if (cleanGroup.isBlank() && cleanPid.isBlank() && cleanVk.isBlank()) return
        val allowedIds = buildSet {
            readIds.forEach { id -> id.trim().takeIf { it.isNotEmpty() }?.let(::add) }
            lastReadId.trim().takeIf { it.isNotEmpty() }?.let(::add)
        }
        if (allowedIds.isEmpty()) return
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return
        runCatching {
            val allMeta = loadAllChatMeta()
            val targets = if (cleanGroup.isNotBlank()) {
                allMeta.values.filter { m -> m.chatId.trim().lowercase() == cleanGroup }
            } else {
                allMeta.values.filter { m ->
                    !m.chatType.startsWith("group", ignoreCase = true) && (
                        (cleanPid.isNotBlank() && (
                            m.chatId.removePrefix("dm_").removePrefix("0x").lowercase() == cleanPid ||
                                m.fingerprint.removePrefix("0x").lowercase() == cleanPid
                            )) ||
                            (cleanVk.isNotBlank() && (
                                m.chatId.removePrefix("dm_").removePrefix("0x").lowercase() == cleanVk ||
                                    m.fingerprint.removePrefix("0x").lowercase() == cleanVk
                                ))
                        )
                }
            }
            val targetChatIds = if (targets.isNotEmpty()) {
                targets.map { it.chatId }
            } else if (cleanGroup.isNotBlank()) {
                listOf(cleanGroup)
            } else {
                emptyList()
            }
            for (chatId in targetChatIds) {
                val toMark = loadMessages(chatId, 500).filter {
                    it.direction == MessageDirection.OUTGOING &&
                        (it.status == MessageStatus.SENT || it.status == MessageStatus.SENDING) &&
                        it.id in allowedIds
                }
                if (toMark.isNotEmpty()) {
                    upsertMessagesBatch(chatId, toMark.map { it.copy(status = MessageStatus.READ) })
                    _chatUpdatesFlow.tryEmit(chatId)
                }
            }
        }
    }

    fun upsertChatMeta(meta: PersistedChatMeta) {
        if (meta.chatType.startsWith("group", ignoreCase = true)) {
            if (com.anongram.app.core.db.AnonGramGroupsDb.isUnlocked()) {
                com.anongram.app.core.db.AnonGramGroupsDb.upsertGroupChatMeta(meta)
                _chatMetaUpdatesFlow.tryEmit(Unit)
            }
            return
        }
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return
        runCatching {
            val payload = JSONObject().apply {
                put("isDeleted", meta.isDeleted)
            }.toString()
            val cv = ContentValues().apply {
                put("chat_id", meta.chatId)
                put("title", meta.title)
                put("chat_type", meta.chatType)
                put("fingerprint", meta.fingerprint)
                if (!meta.avatarUri.isNullOrBlank()) put("avatar_ref", meta.avatarUri) else putNull("avatar_ref")
                put("last_msg_preview", meta.lastPreview)
                put("last_msg_ts", meta.lastTs)
                put("unread_count", meta.unreadCount)
                put("is_pinned", if (meta.isPinned) 1 else 0)
                put("is_archived", if (meta.isArchived) 1 else 0)
                if (meta.mutedUntilMs != null) put("muted_until_ms", meta.mutedUntilMs) else putNull("muted_until_ms")
                put("payload_json", payload)
                put("updated_at", System.currentTimeMillis())
            }
            db.insert("chats", SQLiteDatabase.CONFLICT_REPLACE, cv)
            _chatMetaUpdatesFlow.tryEmit(Unit)
        }
    }

    fun updatePeerAvatar(publicId: String, avatarSpec: String?, masterVkHex: String = "") {
        val cleanPid = publicId.trim().removePrefix("dm_").removePrefix("0x").lowercase()
        val cleanVk = masterVkHex.trim().removePrefix("dm_").removePrefix("0x").lowercase()
        if (cleanPid.isBlank() && cleanVk.isBlank()) return
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return
        runCatching {
            val cleanSpec = avatarSpec?.trim()?.takeIf { it.isNotBlank() && !it.equals("null", true) }
            val cv = ContentValues().apply {
                if (cleanSpec != null) put("avatar_ref", cleanSpec) else putNull("avatar_ref")
                put("updated_at", System.currentTimeMillis())
            }
            val updated = if (cleanVk.isNotBlank() && cleanVk != cleanPid) {
                db.update(
                    "chats",
                    SQLiteDatabase.CONFLICT_REPLACE,
                    cv,
                    "chat_id IN (?, ?) OR LOWER(fingerprint) IN (?, ?)",
                    arrayOf("dm_$cleanPid", "dm_$cleanVk", cleanPid, cleanVk)
                )
            } else {
                db.update(
                    "chats",
                    SQLiteDatabase.CONFLICT_REPLACE,
                    cv,
                    "chat_id = ? OR LOWER(fingerprint) = ?",
                    arrayOf("dm_$cleanPid", cleanPid)
                )
            }
            if (updated > 0) {
                if (cleanPid.isNotBlank()) _chatUpdatesFlow.tryEmit("dm_$cleanPid")
                if (cleanVk.isNotBlank() && cleanVk != cleanPid) _chatUpdatesFlow.tryEmit("dm_$cleanVk")
                _chatMetaUpdatesFlow.tryEmit(Unit)
            }
        }
    }

    fun updatePeerTitleIfNotContact(publicId: String, masterVkHex: String, newTitle: String) {
        val cleanTitle = newTitle.trim()
        if (cleanTitle.isBlank()) return
        val cleanPid = publicId.trim().removePrefix("dm_").removePrefix("0x").lowercase()
        val cleanVk = masterVkHex.trim().removePrefix("dm_").removePrefix("0x").lowercase()
        if (cleanPid.isBlank() && cleanVk.isBlank()) return
        val isContact = com.anongram.app.features.contacts.data.InMemoryContactRepository.contactsFlow.value.any { c ->
            val cp = c.publicIdHex.trim().removePrefix("dm_").removePrefix("0x").lowercase()
            val cf = c.fingerprint.trim().removePrefix("dm_").removePrefix("0x").lowercase()
            val cid = c.id.trim().removePrefix("dm_").removePrefix("0x").lowercase()
            (cleanPid.isNotBlank() && (cp == cleanPid || cf == cleanPid || cid == cleanPid)) ||
                (cleanVk.isNotBlank() && (cp == cleanVk || cf == cleanVk || cid == cleanVk))
        }
        if (isContact) return
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return
        runCatching {
            val cv = ContentValues().apply {
                put("title", cleanTitle)
                put("updated_at", System.currentTimeMillis())
            }
            val updated = if (cleanVk.isNotBlank() && cleanVk != cleanPid) {
                db.update(
                    "chats",
                    SQLiteDatabase.CONFLICT_REPLACE,
                    cv,
                    "chat_id IN (?, ?) OR LOWER(fingerprint) IN (?, ?)",
                    arrayOf("dm_$cleanPid", "dm_$cleanVk", cleanPid, cleanVk)
                )
            } else {
                db.update(
                    "chats",
                    SQLiteDatabase.CONFLICT_REPLACE,
                    cv,
                    "chat_id = ? OR LOWER(fingerprint) = ?",
                    arrayOf("dm_$cleanPid", cleanPid)
                )
            }
            if (updated > 0) {
                if (cleanPid.isNotBlank()) _chatUpdatesFlow.tryEmit("dm_$cleanPid")
                if (cleanVk.isNotBlank() && cleanVk != cleanPid) _chatUpdatesFlow.tryEmit("dm_$cleanVk")
                _chatMetaUpdatesFlow.tryEmit(Unit)
            }
        }
    }

    /**
     * Физически удаляет сохранённый аватар и профильное имя удалённого собеседника в таблице `chats`,
     * оставляя лишь сам чат/переписку и криптографический ключ (`fingerprint` / `chat_id`).
     */
    fun purgeDeletedPeerData(publicId: String, masterVkHex: String = "") {
        val cleanPid = publicId.trim().removePrefix("dm_").removePrefix("p2p_").removePrefix("0x").lowercase()
        val cleanVk = masterVkHex.trim().removePrefix("dm_").removePrefix("p2p_").removePrefix("0x").lowercase()
        if (cleanPid.isBlank() && cleanVk.isBlank()) return
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return
        val fallbackKeyTitle = cleanPid.ifBlank { cleanVk }
        runCatching {
            val cv = ContentValues().apply {
                putNull("avatar_ref")
                put("title", fallbackKeyTitle)
                put("updated_at", System.currentTimeMillis())
            }
            val updated = if (cleanVk.isNotBlank() && cleanVk != cleanPid) {
                db.update(
                    "chats",
                    SQLiteDatabase.CONFLICT_REPLACE,
                    cv,
                    "chat_id IN (?, ?) OR LOWER(fingerprint) IN (?, ?)",
                    arrayOf("dm_$cleanPid", "dm_$cleanVk", cleanPid, cleanVk)
                )
            } else {
                db.update(
                    "chats",
                    SQLiteDatabase.CONFLICT_REPLACE,
                    cv,
                    "chat_id = ? OR LOWER(fingerprint) = ?",
                    arrayOf("dm_$cleanPid", cleanPid)
                )
            }
            if (updated > 0) {
                if (cleanPid.isNotBlank()) _chatUpdatesFlow.tryEmit("dm_$cleanPid")
                if (cleanVk.isNotBlank() && cleanVk != cleanPid) _chatUpdatesFlow.tryEmit("dm_$cleanVk")
                _chatMetaUpdatesFlow.tryEmit(Unit)
            }
        }
    }

    fun loadAllChatMeta(): Map<String, PersistedChatMeta> {
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return emptyMap()
        return runCatching {
            val map = linkedMapOf<String, PersistedChatMeta>()
            db.query(
                "SELECT chat_id, title, chat_type, fingerprint, last_msg_preview, last_msg_ts, unread_count, is_pinned, is_archived, muted_until_ms, payload_json, avatar_ref FROM chats",
                emptyArray()
            ).use { c ->
                while (c.moveToNext()) {
                    val ctype = c.getString(2)
                    if (ctype.startsWith("group", ignoreCase = true)) continue
                    val payload = runCatching { JSONObject(c.getString(10)) }.getOrNull()
                    val avatarRef = if (c.isNull(11)) null else c.getString(11)?.takeIf { it.isNotBlank() }
                    val meta = PersistedChatMeta(
                        chatId = c.getString(0),
                        title = c.getString(1),
                        chatType = ctype,
                        fingerprint = c.getString(3),
                        lastPreview = c.getString(4),
                        lastTs = c.getLong(5),
                        unreadCount = c.getInt(6),
                        isPinned = c.getInt(7) != 0,
                        isArchived = c.getInt(8) != 0,
                        mutedUntilMs = if (c.isNull(9)) null else c.getLong(9),
                        isDeleted = payload?.optBoolean("isDeleted", false) ?: false,
                        avatarUri = avatarRef
                    )
                    map[meta.chatId] = meta
                }
            }
            com.anongram.app.core.db.AnonGramGroupsDb.loadAllGroupChatMeta().forEach { (gid, gMeta) ->
                if (!com.anongram.app.core.db.AnonGramGroupsDb.isGroupDeletedTombstone(gid)) {
                    map[gid] = gMeta
                }
            }
            map
        }.getOrDefault(emptyMap())
    }

    private fun toContentValues(chatId: String, msg: ChatMessage): ContentValues {
        val payload = encodeMessagePayload(msg, includeSavedOrigin = chatId == "0")
        return ContentValues().apply {
            put("message_id", msg.id)
            put("chat_id", chatId)
            put("sender_id", msg.direction.name)
            put("body", msg.text)
            put("media_type", attachmentTypeTag(msg.attachment))
            putNull("media_id")
            if (msg.replyToId != null) put("reply_to_id", msg.replyToId) else putNull("reply_to_id")
            put("status", msg.status.ordinal)
            put("payload_json", payload)
            put("created_at", msg.epochMs)
            if (msg.isEdited) put("edited_at", System.currentTimeMillis()) else putNull("edited_at")
            put("is_deleted", 0)
        }
    }

    private fun attachmentTypeTag(att: MessageAttachment?): String? = when (att) {
        is MessageAttachment.Photo -> if (att.isVideo) "video" else "photo"
        is MessageAttachment.MediaAlbum -> "album"
        is MessageAttachment.File -> "file"
        is MessageAttachment.FileGroup -> "file_group"
        is MessageAttachment.Music -> "music"
        is MessageAttachment.MusicGroup -> "music_group"
        is MessageAttachment.Voice -> "voice"
        is MessageAttachment.VideoCircle -> "video_note"
        is MessageAttachment.Contact -> "contact"
        is MessageAttachment.Geo -> "geo"
        is MessageAttachment.Sticker -> "sticker"
        null -> null
    }

    fun encodeMessagePayload(msg: ChatMessage, includeSavedOrigin: Boolean = false): String = JSONObject().apply {
        if (includeSavedOrigin && msg.savedUpdatedAt > 0L) { put("savedUpdatedAt", msg.savedUpdatedAt); put("savedUpdateId", msg.savedUpdateId) }
        if (includeSavedOrigin && msg.savedTags.isNotEmpty()) put("savedTags", JSONArray(msg.savedTags.toList()))
        if (includeSavedOrigin) msg.savedOrigin?.let { origin ->
            put("savedOrigin", JSONObject().apply {
                put("v", 1)
                put("chatId", origin.chatId)
                put("messageId", origin.messageId)
                put("chatTitle", origin.chatTitle)
                origin.authorId?.let { put("authorId", it) }
                origin.authorName?.let { put("authorName", it) }
                com.anongram.app.features.chats.saved.domain.SavedOrigin.portableAvatar(origin.authorAvatarSpec)?.let { put("authorAvatarSpec", it) }
                com.anongram.app.features.chats.saved.domain.SavedOrigin.portableAvatar(origin.chatAvatarSpec)?.let { put("chatAvatarSpec", it) }
                put("wasMine", origin.wasMine)
                origin.subIndex?.let { put("subIndex", it) }
            })
        }
        msg.replyToSubIndex?.let { put("replyToSubIndex", it) }
        if (msg.isUnread) put("isUnread", true)
        msg.forwardedFrom?.let { put("forwardedFrom", it) }
        msg.senderId?.takeIf { it.isNotBlank() }?.let { put("senderId", it) }
        msg.senderName?.takeIf { it.isNotBlank() }?.let { put("senderName", it) }
        msg.senderAvatarUri?.takeIf { it.isNotBlank() }?.let { put("senderAvatarUri", it) }
        if (msg.isSystemEvent) put("isSystemEvent", true)
        msg.serviceAction?.takeIf { it.isNotBlank() }?.let { put("serviceAction", it) }
        msg.serviceTargetName?.takeIf { it.isNotBlank() }?.let { put("serviceTargetName", it) }
        msg.myReaction?.let { put("myReaction", it) }
        if (msg.reactions.isNotEmpty()) {
            val r = JSONObject()
            msg.reactions.forEach { (k, v) -> r.put(k, v) }
            put("reactions", r)
        }
        msg.linkPreview?.let { lp ->
            put("linkPreview", JSONObject().apply {
                put("url", lp.url)
                put("domain", lp.domain)
                put("title", lp.title)
                put("description", lp.description)
            })
        }
        msg.attachment?.let { att ->
            put("attachment", encodeAttachmentJson(att))
        }
    }.toString()

    fun encodeAttachmentJson(att: MessageAttachment): JSONObject = when (att) {
        is MessageAttachment.Photo -> JSONObject().apply {
            put("type", "photo")
            put("label", att.label)
            put("colorSeed", att.colorSeed)
            put("isVideo", att.isVideo)
            att.uri?.let { put("uri", it) }
            put("hasSpoiler", att.hasSpoiler)
            att.coverUri?.let { put("coverUri", it) }
            if (att.isHd) put("isHd", true)
        }
        is MessageAttachment.MediaAlbum -> JSONObject().apply {
            put("type", "album")
            put("hasSpoiler", att.hasSpoiler)
            put("items", JSONArray().apply {
                att.items.forEach { item ->
                    put(JSONObject().apply {
                        put("uri", item.uri)
                        put("isVideo", item.isVideo)
                        put("hasSpoiler", item.hasSpoiler)
                        item.coverUri?.let { put("coverUri", it) }
                        if (item.isHd) put("isHd", true)
                    })
                }
            })
        }
        is MessageAttachment.File -> encodeFile(att)
        is MessageAttachment.FileGroup -> JSONObject().apply {
            put("type", "file_group")
            put("items", JSONArray().apply { att.items.forEach { put(encodeFile(it)) } })
        }
        is MessageAttachment.Music -> encodeMusic(att)
        is MessageAttachment.MusicGroup -> JSONObject().apply {
            put("type", "music_group")
            put("items", JSONArray().apply { att.items.forEach { put(encodeMusic(it)) } })
        }
        is MessageAttachment.Voice -> JSONObject().apply {
            put("type", "voice")
            put("durationLabel", att.durationLabel)
            put("waveform", JSONArray(att.waveform))
            att.uri?.let { put("uri", it) }
            put("isVoiceListened", att.isVoiceListened)
        }
        is MessageAttachment.VideoCircle -> JSONObject().apply {
            put("type", "video_circle")
            put("durationLabel", att.durationLabel)
            put("colorSeed", att.colorSeed)
            att.uri?.let { put("uri", it) }
        }
        is MessageAttachment.Contact -> JSONObject().apply {
            put("type", "contact")
            put("name", att.name)
            put("phone", att.phone)
            put("fingerprint", att.fingerprint)
            put("isSasVerified", att.isSasVerified)
        }
        is MessageAttachment.Geo -> JSONObject().apply {
            put("type", "geo")
            put("address", att.address)
            put("lat", att.lat)
            put("lon", att.lon)
        }
        is MessageAttachment.Sticker -> JSONObject().apply {
            put("type", "sticker")
            put("symbol", att.symbol)
            put("colorSeed", att.colorSeed)
        }
    }

    private fun encodeFile(f: MessageAttachment.File) = JSONObject().apply {
        put("type", "file")
        put("name", f.name)
        put("sizeLabel", f.sizeLabel)
        put("kind", f.kind.name)
        f.uri?.let { put("uri", it) }
        if (f.isHd) put("isHd", true)
    }

    private fun encodeMusic(m: MessageAttachment.Music) = JSONObject().apply {
        put("type", "music")
        put("title", m.title)
        put("artist", m.artist)
        put("durationLabel", m.durationLabel)
        put("colorSeed", m.colorSeed)
        m.uri?.let { put("uri", it) }
        put("sizeLabel", m.sizeLabel)
    }

    fun decodeMessage(
        id: String,
        senderId: String,
        body: String,
        replyToId: String?,
        statusOrd: Int,
        payloadRaw: String,
        createdAt: Long,
        isEdited: Boolean
    ): ChatMessage {
        val dir = if (senderId == MessageDirection.OUTGOING.name) MessageDirection.OUTGOING else MessageDirection.INCOMING
        val status = MessageStatus.entries.getOrElse(statusOrd) { MessageStatus.READ }
        val obj = runCatching { JSONObject(payloadRaw) }.getOrNull()
        val reactions = obj?.optJSONObject("reactions")?.let { r ->
            buildMap {
                r.keys().forEach { k -> put(k, r.optInt(k, 1)) }
            }
        } ?: emptyMap()
        val lp = obj?.optJSONObject("linkPreview")?.let { o ->
            LinkPreview(
                url = o.optString("url"),
                domain = o.optString("domain"),
                title = o.optString("title"),
                description = o.optString("description")
            )
        }
        val att = obj?.optJSONObject("attachment")?.let { decodeAttachmentJson(it) }
        return ChatMessage(
            id = id,
            direction = dir,
            text = body,
            epochMs = createdAt,
            status = status,
            replyToId = replyToId,
            replyToSubIndex = obj?.takeIf { it.has("replyToSubIndex") }?.optInt("replyToSubIndex"),
            isEdited = isEdited,
            isUnread = obj?.optBoolean("isUnread", false) ?: false,
            forwardedFrom = obj?.optString("forwardedFrom", "")?.ifEmpty { null },
            senderId = obj?.optString("senderId", "")?.ifEmpty { null },
            senderName = obj?.optString("senderName", "")?.ifEmpty { null },
            senderAvatarUri = obj?.optString("senderAvatarUri", "")?.ifEmpty { null },
            isSystemEvent = obj?.optBoolean("isSystemEvent", false) ?: false,
            serviceAction = obj?.optString("serviceAction", "")?.ifEmpty { null },
            serviceTargetName = obj?.optString("serviceTargetName", "")?.ifEmpty { null },
            attachment = att,
            linkPreview = lp,
            reactions = reactions,
            myReaction = obj?.optString("myReaction", "")?.ifEmpty { null },
            savedUpdatedAt = obj?.optLong("savedUpdatedAt") ?: 0L,
            savedUpdateId = obj?.optString("savedUpdateId").orEmpty(),
            savedTags = obj?.optJSONArray("savedTags")?.let { array ->
                (0 until array.length()).mapNotNull { array.optString(it).trim().takeIf(String::isNotBlank) }.toSet()
            }.orEmpty(),
            savedOrigin = obj?.optJSONObject("savedOrigin")?.takeIf {
                it.optInt("v") == 1 && it.optString("chatId").isNotBlank() && it.optString("chatId") != "0" &&
                    it.optString("messageId").isNotBlank()
            }?.let {
                com.anongram.app.features.chats.saved.domain.SavedOrigin(
                    chatId = it.optString("chatId"), messageId = it.optString("messageId"),
                    chatTitle = it.optString("chatTitle"),
                    authorId = it.optString("authorId").ifBlank { null },
                    authorName = it.optString("authorName").ifBlank { null },
                    wasMine = it.optBoolean("wasMine"),
                    subIndex = if (it.has("subIndex")) it.optInt("subIndex") else null,
                    authorAvatarSpec = com.anongram.app.features.chats.saved.domain.SavedOrigin.portableAvatar(it.optString("authorAvatarSpec")),
                    chatAvatarSpec = com.anongram.app.features.chats.saved.domain.SavedOrigin.portableAvatar(it.optString("chatAvatarSpec"))
                )
            }
        )
    }

    fun decodeAttachmentJson(o: JSONObject): MessageAttachment? = when (o.optString("type")) {
        "photo" -> MessageAttachment.Photo(
            label = o.optString("label"),
            colorSeed = o.optInt("colorSeed", 0),
            isVideo = o.optBoolean("isVideo", false),
            uri = o.optString("uri", "").ifEmpty { null },
            hasSpoiler = o.optBoolean("hasSpoiler", false),
            coverUri = o.optString("coverUri", "").ifEmpty { null },
            isHd = o.optBoolean("isHd", false)
        )
        "album" -> {
            val arr = o.optJSONArray("items") ?: JSONArray()
            val items = (0 until arr.length()).mapNotNull { idx ->
                val item = arr.optJSONObject(idx) ?: return@mapNotNull null
                MessageAttachment.AlbumMediaItem(
                    uri = item.optString("uri"),
                    isVideo = item.optBoolean("isVideo", false),
                    hasSpoiler = item.optBoolean("hasSpoiler", false),
                    coverUri = item.optString("coverUri", "").ifEmpty { null },
                    isHd = item.optBoolean("isHd", false)
                )
            }
            MessageAttachment.MediaAlbum(items = items, hasSpoiler = o.optBoolean("hasSpoiler", false))
        }
        "file" -> decodeFile(o)
        "file_group" -> {
            val arr = o.optJSONArray("items") ?: JSONArray()
            MessageAttachment.FileGroup((0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(::decodeFile) })
        }
        "music" -> decodeMusic(o)
        "music_group" -> {
            val arr = o.optJSONArray("items") ?: JSONArray()
            MessageAttachment.MusicGroup((0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(::decodeMusic) })
        }
        "voice" -> {
            val arr = o.optJSONArray("waveform") ?: JSONArray()
            MessageAttachment.Voice(
                durationLabel = o.optString("durationLabel", "0:05"),
                waveform = List(arr.length()) { arr.optInt(it, 6) },
                uri = o.optString("uri", "").ifEmpty { null },
                isVoiceListened = o.optBoolean("isVoiceListened", false)
            )
        }
        "video_circle" -> MessageAttachment.VideoCircle(
            durationLabel = o.optString("durationLabel", "0:05"),
            colorSeed = o.optInt("colorSeed", 0),
            uri = o.optString("uri", "").ifEmpty { null }
        )
        "contact" -> MessageAttachment.Contact(
            name = o.optString("name"),
            phone = o.optString("phone"),
            fingerprint = o.optString("fingerprint"),
            isSasVerified = o.optBoolean("isSasVerified", false)
        )
        "geo" -> MessageAttachment.Geo(
            address = o.optString("address"),
            lat = o.optDouble("lat", 0.0),
            lon = o.optDouble("lon", 0.0)
        )
        "sticker" -> MessageAttachment.Sticker(
            symbol = o.optString("symbol"),
            colorSeed = o.optInt("colorSeed", 0)
        )
        else -> null
    }

    private fun decodeFile(o: JSONObject) = MessageAttachment.File(
        name = o.optString("name"),
        sizeLabel = o.optString("sizeLabel"),
        kind = FileKind.entries.firstOrNull { it.name == o.optString("kind") } ?: FileKind.UNKNOWN,
        uri = o.optString("uri", "").ifEmpty { null },
        isHd = o.optBoolean("isHd", false)
    )

    private fun decodeMusic(o: JSONObject) = MessageAttachment.Music(
        title = o.optString("title"),
        artist = o.optString("artist"),
        durationLabel = o.optString("durationLabel"),
        colorSeed = o.optInt("colorSeed", 0),
        uri = o.optString("uri", "").ifEmpty { null },
        sizeLabel = o.optString("sizeLabel", "3.7 MB")
    )

    private fun extractVaultFileIds(raw: String?): Set<String> {
        val attachment = raw?.let { runCatching { JSONObject(it).optJSONObject("attachment") }.getOrNull() }
            ?: return emptySet()
        return buildSet {
            visitAttachmentUris(attachment) { item, field ->
                MediaVaultManager.extractFileId(item.optString(field))?.let(::add)
            }
        }
    }

    fun visitAttachmentUris(attachment: JSONObject, visit: (JSONObject, String) -> Unit) {
        fun visitItem(item: JSONObject) {
            if (item.has("uri")) visit(item, "uri")
            if (item.has("coverUri")) visit(item, "coverUri")
        }
        visitItem(attachment)
        attachment.optJSONArray("items")?.let { items ->
            for (index in 0 until items.length()) items.optJSONObject(index)?.let(::visitItem)
        }
    }

    private fun shredUnreferencedMedia(db: SupportSQLiteDatabase, candidateFileIds: Set<String>) {
        // Физически удаляем .enc-файл только если это была последняя ссылка (пересланные копии не ломаются)
        candidateFileIds.forEach { fileId ->
            if (!isVaultFileReferenced(db, fileId)) {
                MediaVaultManager.deleteMediaFile(fileId)
            }
        }
    }

    private fun isVaultFileReferenced(db: SupportSQLiteDatabase, fileId: String): Boolean {
        val pattern = "%content://com.anongram.app.vault/$fileId%"
        val inMessages = db.query(
            "SELECT 1 FROM messages WHERE is_deleted = 0 AND payload_json LIKE ? LIMIT 1",
            arrayOf(pattern)
        ).use { it.moveToFirst() }
        if (inMessages) return true
        return db.query(
            "SELECT 1 FROM core_kv WHERE key = 'profile.avatars_json' AND value LIKE ? LIMIT 1",
            arrayOf(pattern)
        ).use { it.moveToFirst() }
    }

    private fun upsertFtsRow(db: SupportSQLiteDatabase, chatId: String, msg: ChatMessage) {
        db.delete("messages_fts", "message_id = ?", arrayOf(msg.id))
        val searchable = buildSearchableText(msg)
        if (searchable.isNotBlank()) {
            db.execSQL(
                "INSERT INTO messages_fts (message_id, chat_id, body) VALUES (?, ?, ?)",
                arrayOf<Any>(msg.id, chatId, searchable)
            )
        }
    }

    internal fun buildSearchableText(msg: ChatMessage): String {
        val parts = mutableListOf<String>()
        if (msg.text.isNotBlank()) parts += msg.text
        msg.forwardedFrom?.takeIf { it.isNotBlank() }?.let { parts += it }
        msg.linkPreview?.let { lp ->
            if (lp.title.isNotBlank()) parts += lp.title
            if (lp.description.isNotBlank()) parts += lp.description
            if (lp.domain.isNotBlank()) parts += lp.domain
            if (lp.url.isNotBlank()) parts += lp.url
        }
        when (val att = msg.attachment) {
            is MessageAttachment.Photo -> if (att.label.isNotBlank()) parts += att.label
            is MessageAttachment.File -> if (att.name.isNotBlank()) parts += att.name
            is MessageAttachment.FileGroup -> att.items.forEach { if (it.name.isNotBlank()) parts += it.name }
            is MessageAttachment.Music -> {
                if (att.title.isNotBlank()) parts += att.title
                if (att.artist.isNotBlank()) parts += att.artist
            }
            is MessageAttachment.MusicGroup -> att.items.forEach {
                if (it.title.isNotBlank()) parts += it.title
                if (it.artist.isNotBlank()) parts += it.artist
            }
            is MessageAttachment.Contact -> {
                if (att.name.isNotBlank()) parts += att.name
                if (att.phone.isNotBlank()) parts += att.phone
            }
            is MessageAttachment.Geo -> if (att.address.isNotBlank()) parts += att.address
            is MessageAttachment.Sticker -> if (att.symbol.isNotBlank()) parts += att.symbol
            else -> Unit
        }
        return parts.joinToString(" ").trim()
    }

    /**
     * Полнотекстовый и подстрочный поиск по всей зашифрованной БД для [chatId]
     * (текст, описание видео/фото/альбомов, имена файлов, треки, ссылки, гео).
     */
    fun searchMessageIdsInChat(chatId: String, query: String, limit: Int = 200): List<String> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return emptyList()

        return runCatching {
            val resultIds = linkedSetOf<String>()
            // 1. Быстрый FTS5-поиск по индексу
            val tokens = trimmed.split(Regex("\\s+"))
                .map { it.replace("\"", "").trim() }
                .filter { it.isNotEmpty() }
            if (tokens.isNotEmpty()) {
                val ftsQuery = tokens.joinToString(" AND ") { "\"$it\"*" }
                runCatching {
                    db.query(
                        "SELECT m.message_id FROM messages m " +
                            "INNER JOIN messages_fts f ON f.message_id = m.message_id " +
                            "WHERE m.chat_id = ? AND m.is_deleted = 0 AND messages_fts MATCH ? " +
                            "ORDER BY m.created_at DESC LIMIT ?",
                        arrayOf(chatId, ftsQuery, limit.toString())
                    ).use { c ->
                        while (c.moveToNext()) resultIds += c.getString(0)
                    }
                }
            }

            // 2. Регистронезависимый добор подстрок (в т.ч. середина слова и старые записи до FTS)
            val likePattern = "%${trimmed.replace("%", "").replace("_", "")}%"
            if (resultIds.size < limit && likePattern.length > 2) {
                db.query(
                    "SELECT message_id, sender_id, body, reply_to_id, status, payload_json, created_at, edited_at " +
                        "FROM messages WHERE chat_id = ? AND is_deleted = 0 " +
                        "AND (body LIKE ? COLLATE NOCASE OR payload_json LIKE ? COLLATE NOCASE) " +
                        "ORDER BY created_at DESC LIMIT ?",
                    arrayOf(chatId, likePattern, likePattern, limit.toString())
                ).use { c ->
                    while (c.moveToNext()) {
                        val id = c.getString(0)
                        if (id in resultIds) continue
                        val msg = decodeMessage(
                            id = id,
                            senderId = c.getString(1),
                            body = c.getString(2),
                            replyToId = if (c.isNull(3)) null else c.getString(3),
                            statusOrd = c.getInt(4),
                            payloadRaw = c.getString(5),
                            createdAt = c.getLong(6),
                            isEdited = !c.isNull(7) && c.getLong(7) > 0L
                        )
                        if (msg.matchesQuery(trimmed)) {
                            resultIds += id
                        }
                    }
                }
            }
            resultIds.toList()
        }.getOrDefault(emptyList())
    }

    /**
     * Догружает из БД непрерывный диапазон сообщений до [targetMessageId] (с запасом 30 сообщений до цели),
     * чтобы при поиске за пределами начального лимита (1000) можно было прыгнуть к любому старому сообщению.
     */
    fun loadMessagesDownTo(chatId: String, targetMessageId: String, contextPadding: Int = 30): List<ChatMessage> {
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return emptyList()
        return runCatching {
            var targetCreatedAt: Long? = null
            db.query(
                "SELECT created_at FROM messages WHERE chat_id = ? AND message_id = ? AND is_deleted = 0 LIMIT 1",
                arrayOf(chatId, targetMessageId)
            ).use { c ->
                if (c.moveToFirst()) targetCreatedAt = c.getLong(0)
            }
            val targetTs = targetCreatedAt ?: return emptyList()

            val afterTarget = mutableListOf<ChatMessage>()
            db.query(
                "SELECT message_id, sender_id, body, reply_to_id, status, payload_json, created_at, edited_at " +
                    "FROM messages WHERE chat_id = ? AND is_deleted = 0 AND created_at >= ? ORDER BY created_at ASC",
                arrayOf(chatId, targetTs.toString())
            ).use { c ->
                while (c.moveToNext()) {
                    afterTarget += decodeMessage(
                        id = c.getString(0),
                        senderId = c.getString(1),
                        body = c.getString(2),
                        replyToId = if (c.isNull(3)) null else c.getString(3),
                        statusOrd = c.getInt(4),
                        payloadRaw = c.getString(5),
                        createdAt = c.getLong(6),
                        isEdited = !c.isNull(7) && c.getLong(7) > 0L
                    )
                }
            }

            val beforeTarget = mutableListOf<ChatMessage>()
            db.query(
                "SELECT message_id, sender_id, body, reply_to_id, status, payload_json, created_at, edited_at " +
                    "FROM messages WHERE chat_id = ? AND is_deleted = 0 AND created_at < ? ORDER BY created_at DESC LIMIT ?",
                arrayOf(chatId, targetTs.toString(), contextPadding.toString())
            ).use { c ->
                while (c.moveToNext()) {
                    beforeTarget += decodeMessage(
                        id = c.getString(0),
                        senderId = c.getString(1),
                        body = c.getString(2),
                        replyToId = if (c.isNull(3)) null else c.getString(3),
                        statusOrd = c.getInt(4),
                        payloadRaw = c.getString(5),
                        createdAt = c.getLong(6),
                        isEdited = !c.isNull(7) && c.getLong(7) > 0L
                    )
                }
            }

            (beforeTarget.asReversed() + afterTarget).distinctBy { it.id }
        }.getOrDefault(emptyList())
    }

    data class GlobalMessageHit(
        val chatId: String,
        val message: ChatMessage
    )

    /**
     * Глобальный оффлайн-поиск сообщений по всей зашифрованной БД `anongram.db` (без интернета):
     * ищет по тексту, описаниям видео/фото, именам файлов, музыке, ссылкам, гео и контактам.
     */
    fun searchMessagesGlobal(query: String, limit: Int = 40): List<GlobalMessageHit> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return emptyList()

        return runCatching {
            val hits = mutableListOf<GlobalMessageHit>()
            val seenIds = HashSet<String>()

            // 1. Быстрый FTS5-поиск по индексу
            val tokens = trimmed.split(Regex("\\s+"))
                .map { it.replace("\"", "").trim() }
                .filter { it.isNotEmpty() }
            if (tokens.isNotEmpty()) {
                val ftsQuery = tokens.joinToString(" AND ") { "\"$it\"*" }
                runCatching {
                    db.query(
                        "SELECT m.chat_id, m.message_id, m.sender_id, m.body, m.reply_to_id, " +
                            "m.status, m.payload_json, m.created_at, m.edited_at " +
                            "FROM messages m INNER JOIN messages_fts f ON f.message_id = m.message_id " +
                            "WHERE m.is_deleted = 0 AND messages_fts MATCH ? " +
                            "ORDER BY m.created_at DESC LIMIT ?",
                        arrayOf(ftsQuery, limit.toString())
                    ).use { c ->
                        while (c.moveToNext()) {
                            val id = c.getString(1)
                            if (!seenIds.add(id)) continue
                            hits += GlobalMessageHit(
                                chatId = c.getString(0),
                                message = decodeMessage(
                                    id = id,
                                    senderId = c.getString(2),
                                    body = c.getString(3),
                                    replyToId = if (c.isNull(4)) null else c.getString(4),
                                    statusOrd = c.getInt(5),
                                    payloadRaw = c.getString(6),
                                    createdAt = c.getLong(7),
                                    isEdited = !c.isNull(8) && c.getLong(8) > 0L
                                )
                            )
                        }
                    }
                }
            }

            // 2. Добор подстрок (в т.ч. середина слова и старые записи до FTS)
            val likePattern = "%${trimmed.replace("%", "").replace("_", "")}%"
            if (hits.size < limit && likePattern.length > 2) {
                db.query(
                    "SELECT chat_id, message_id, sender_id, body, reply_to_id, status, payload_json, created_at, edited_at " +
                        "FROM messages WHERE is_deleted = 0 " +
                        "AND (body LIKE ? COLLATE NOCASE OR payload_json LIKE ? COLLATE NOCASE) " +
                        "ORDER BY created_at DESC LIMIT ?",
                    arrayOf(likePattern, likePattern, (limit * 2).toString())
                ).use { c ->
                    while (c.moveToNext() && hits.size < limit) {
                        val id = c.getString(1)
                        if (id in seenIds) continue
                        val msg = decodeMessage(
                            id = id,
                            senderId = c.getString(2),
                            body = c.getString(3),
                            replyToId = if (c.isNull(4)) null else c.getString(4),
                            statusOrd = c.getInt(5),
                            payloadRaw = c.getString(6),
                            createdAt = c.getLong(7),
                            isEdited = !c.isNull(8) && c.getLong(8) > 0L
                        )
                        if (msg.matchesQuery(trimmed)) {
                            seenIds.add(id)
                            hits += GlobalMessageHit(chatId = c.getString(0), message = msg)
                        }
                    }
                }
            }
            hits
        }.getOrDefault(emptyList())
    }
}
