package com.anongram.app.features.drafts

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import com.anongram.app.core.db.AnonGramEncryptedDb
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

class ChatDraftsRepository private constructor() {
    private val _drafts = MutableStateFlow<Map<String, ChatDraft>>(emptyMap())
    val drafts: StateFlow<Map<String, ChatDraft>> = _drafts.asStateFlow()

    /**
     * Эмитится ТОЛЬКО при применении удалённого черновика (по E2EE WebSocket от другого устройства),
     * чтобы открытый чат мог подхватить текст без петли обратного синка.
     */
    private val _remoteDraftUpdatedFlow = MutableSharedFlow<ChatDraft>(extraBufferCapacity = 32)
    val remoteDraftUpdatedFlow: SharedFlow<ChatDraft> = _remoteDraftUpdatedFlow.asSharedFlow()

    private val ioScope = CoroutineScope(Dispatchers.IO)

    init {
        AnonGramEncryptedDb.addScopeResetListener { _, _ ->
            _drafts.value = emptyMap()
        }
        ioScope.launch {
            AnonGramEncryptedDb.scopeStateFlow.collect { ev ->
                if (ev.unlocked) {
                    loadFromDb()
                }
            }
        }
    }

    fun getDraft(chatId: String): ChatDraft? = _drafts.value[chatId]

    fun saveDraft(draft: ChatDraft, fromSync: Boolean = false) {
        val fresh = if (fromSync && draft.updatedAtEpochMs > 0L) {
            draft
        } else {
            draft.copy(updatedAtEpochMs = System.currentTimeMillis())
        }
        _drafts.update { current ->
            if (fresh.isEmpty) current - fresh.chatId else current + (fresh.chatId to fresh)
        }
        ioScope.launch {
            val db = AnonGramEncryptedDb.getDbOrNull() ?: return@launch
            runCatching {
                if (fresh.isEmpty) {
                    db.delete("chat_drafts", "chat_id = ?", arrayOf(fresh.chatId))
                } else {
                    val cv = ContentValues().apply {
                        put("chat_id", fresh.chatId)
                        put("draft_text", encodeDraftJson(fresh))
                        if (fresh.replyToMessageId != null) put("reply_to_id", fresh.replyToMessageId)
                        else putNull("reply_to_id")
                        put("updated_at", fresh.updatedAtEpochMs)
                    }
                    db.insert("chat_drafts", SQLiteDatabase.CONFLICT_REPLACE, cv)
                }
            }
        }
        if (!fromSync && DraftSyncSettingsStore.isEnabled()) {
            com.anongram.app.features.transfer.MultiDeviceChatSyncManager.scheduleDraftSync(
                draft = fresh,
                immediate = fresh.isEmpty
            )
        }
    }

    fun clearDraft(chatId: String, fromSync: Boolean = false) {
        val hadDraft = _drafts.value.containsKey(chatId)
        _drafts.update { it - chatId }
        ioScope.launch {
            val db = AnonGramEncryptedDb.getDbOrNull() ?: return@launch
            runCatching {
                db.delete("chat_drafts", "chat_id = ?", arrayOf(chatId))
            }
        }
        if (!fromSync && hadDraft && DraftSyncSettingsStore.isEnabled()) {
            com.anongram.app.features.transfer.MultiDeviceChatSyncManager.scheduleDraftSync(
                draft = ChatDraft(chatId = chatId, text = "", updatedAtEpochMs = System.currentTimeMillis()),
                immediate = true
            )
        }
    }

    /**
     * Применяет черновик, пришедший по E2EE WebSocket (`chat_draft_sync`) от другого устройства аккаунта.
     * Работает ТОЛЬКО если на этом устройстве включён тумблер «Синхронизировать черновики» (`DraftSyncSettingsStore`),
     * с проверкой LWW (`updatedAtMs`) и без повторной рассылки.
     */
    fun applyRemoteDraft(
        chatId: String,
        text: String,
        replyToMessageId: String?,
        replyToSubIndex: Int?,
        replySnippet: String?,
        updatedAtMs: Long,
        bypassSettingCheckForTest: Boolean = false
    ): Boolean {
        if (!bypassSettingCheckForTest && !DraftSyncSettingsStore.isEnabled()) return false
        val cleanChatId = chatId.trim()
        if (cleanChatId.isEmpty() || cleanChatId == "0" || cleanChatId.startsWith("otp_")) return false
        val existing = _drafts.value[cleanChatId]
        val effectiveTs = if (updatedAtMs > 0L) updatedAtMs else System.currentTimeMillis()
        if (existing != null && existing.updatedAtEpochMs >= effectiveTs) {
            return false
        }
        val incoming = ChatDraft(
            chatId = cleanChatId,
            text = text,
            replyToMessageId = replyToMessageId?.takeIf { it.isNotBlank() },
            replyToSubIndex = replyToSubIndex,
            replySnippet = replySnippet?.takeIf { it.isNotBlank() },
            updatedAtEpochMs = effectiveTs
        )
        if (incoming.isEmpty) {
            clearDraft(cleanChatId, fromSync = true)
        } else {
            saveDraft(incoming, fromSync = true)
        }
        _remoteDraftUpdatedFlow.tryEmit(incoming)
        return true
    }

    private fun loadFromDb() {
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return
        val loaded = runCatching {
            val map = linkedMapOf<String, ChatDraft>()
            db.query("SELECT chat_id, draft_text, reply_to_id, updated_at FROM chat_drafts", emptyArray()).use { c ->
                while (c.moveToNext()) {
                    val chatId = c.getString(0)
                    val raw = c.getString(1)
                    val replyId = if (c.isNull(2)) null else c.getString(2)
                    val updatedAt = c.getLong(3)
                    val decoded = decodeDraft(chatId, raw, replyId, updatedAt)
                    if (!decoded.isEmpty) {
                        map[chatId] = decoded
                    }
                }
            }
            map
        }.getOrNull() ?: return

        _drafts.value = loaded
    }

    private fun encodeDraftJson(draft: ChatDraft): String = JSONObject().apply {
        put("text", draft.text)
        draft.replyToMessageId?.let { put("replyToMessageId", it) }
        draft.replyToSubIndex?.let { put("replyToSubIndex", it) }
        draft.replySnippet?.let { put("replySnippet", it) }
        draft.voiceUri?.let { put("voiceUri", it) }
        draft.voiceDurationLabel?.let { put("voiceDurationLabel", it) }
        if (draft.voiceWaveform.isNotEmpty()) {
            put("voiceWaveform", JSONArray(draft.voiceWaveform))
        }
        draft.videoUri?.let { put("videoUri", it) }
    }.toString()

    private fun decodeDraft(chatId: String, raw: String, replyId: String?, updatedAt: Long): ChatDraft {
        if (!raw.startsWith("{")) {
            return ChatDraft(chatId = chatId, text = raw, replyToMessageId = replyId, updatedAtEpochMs = updatedAt)
        }
        return runCatching {
            val obj = JSONObject(raw)
            val wf = obj.optJSONArray("voiceWaveform")?.let { arr ->
                List(arr.length()) { idx -> arr.optInt(idx, 0) }
            } ?: emptyList()
            ChatDraft(
                chatId = chatId,
                text = obj.optString("text", ""),
                replyToMessageId = obj.optString("replyToMessageId", "").ifEmpty { replyId },
                replyToSubIndex = if (obj.has("replyToSubIndex")) obj.optInt("replyToSubIndex") else null,
                replySnippet = obj.optString("replySnippet", "").ifEmpty { null },
                voiceUri = obj.optString("voiceUri", "").ifEmpty { null },
                voiceDurationLabel = obj.optString("voiceDurationLabel", "").ifEmpty { null },
                voiceWaveform = wf,
                videoUri = obj.optString("videoUri", "").ifEmpty { null },
                updatedAtEpochMs = updatedAt
            )
        }.getOrElse {
            ChatDraft(chatId = chatId, text = raw, replyToMessageId = replyId, updatedAtEpochMs = updatedAt)
        }
    }

    companion object {
        val instance = ChatDraftsRepository()
    }
}
