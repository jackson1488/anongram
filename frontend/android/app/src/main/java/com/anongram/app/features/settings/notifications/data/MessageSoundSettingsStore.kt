package com.anongram.app.features.settings.notifications.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.anongram.app.core.db.AnonGramEncryptedDb
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject

data class MessageSoundGlobalSettings(
    val sendEnabled: Boolean = true,
    val receiveEnabled: Boolean = true,
    val sendVolume: Int = 75,
    val receiveVolume: Int = 75
)

enum class MessageSoundOverride { INHERIT, SOUND, SILENT }

/** Device-local, account-scoped settings; entries never go into sync envelopes. */
object MessageSoundSettingsStore {
    private const val GLOBAL = "notification_sound_global_v1"
    private const val CHAT = "notification_sound_chat_v1."
    private val global = MutableStateFlow(MessageSoundGlobalSettings())
    private val chats = mutableMapOf<String, MutableStateFlow<MessageSoundOverride>>()
    private var loadedEpoch: Long? = null
    private val loadedChats = mutableSetOf<String>()

    init {
        AnonGramEncryptedDb.addScopeResetListener { _, _ ->
            synchronized(this) {
                loadedEpoch = null
                global.value = MessageSoundGlobalSettings()
                chats.values.forEach { it.value = MessageSoundOverride.INHERIT }
                chats.clear()
                loadedChats.clear()
            }
        }
    }

    private fun read(key: String): String? {
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return null
        return runCatching {
            db.query("SELECT v FROM secure_kv WHERE k = ? LIMIT 1", arrayOf(key)).use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        }.getOrNull()
    }

    private fun write(key: String, value: String, expectedEpoch: Long): Boolean {
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return false
        if (AnonGramEncryptedDb.scopeStateFlow.value.epoch != expectedEpoch) return false
        return runCatching {
            val cv = ContentValues().apply {
                put("k",key); put("v",value); put("updated_at",System.currentTimeMillis())
            }
            db.insert("secure_kv",SQLiteDatabase.CONFLICT_REPLACE,cv) != -1L &&
                AnonGramEncryptedDb.scopeStateFlow.value.epoch == expectedEpoch
        }.getOrDefault(false)
    }

    private fun ensureLoaded() {
        val scope = AnonGramEncryptedDb.scopeStateFlow.value
        if (!scope.unlocked || loadedEpoch == scope.epoch) return
        val data = runCatching { JSONObject(read(GLOBAL).orEmpty()) }.getOrNull()
        if (AnonGramEncryptedDb.scopeStateFlow.value != scope) return
        global.value = MessageSoundGlobalSettings(
            sendEnabled=data?.optBoolean("send", true) ?: true,
            receiveEnabled=data?.optBoolean("receive", true) ?: true,
            sendVolume=(data?.optInt("sendVolume",75) ?: 75).coerceIn(0,100),
            receiveVolume=(data?.optInt("receiveVolume",75) ?: 75).coerceIn(0,100)
        )
        loadedChats.clear()
        loadedEpoch=scope.epoch
    }

    @Synchronized
    fun observeGlobal(context: Context): StateFlow<MessageSoundGlobalSettings> {
        ensureLoaded()
        return global
    }

    @Synchronized
    fun updateGlobal(context: Context, transform: (MessageSoundGlobalSettings) -> MessageSoundGlobalSettings) {
        ensureLoaded()
        val epoch = loadedEpoch ?: return
        val next = transform(global.value).let { it.copy(sendVolume=it.sendVolume.coerceIn(0,100),
            receiveVolume=it.receiveVolume.coerceIn(0,100)) }
        if (next == global.value) return
        val serialized = JSONObject().apply {
            put("send",next.sendEnabled); put("receive",next.receiveEnabled)
            put("sendVolume",next.sendVolume); put("receiveVolume",next.receiveVolume)
        }.toString()
        if (write(GLOBAL,serialized,epoch)) global.value=next
    }

    @Synchronized
    fun observeChat(context: Context, chatId: String): StateFlow<MessageSoundOverride> {
        ensureLoaded()
        val flow = chats.getOrPut(chatId) { MutableStateFlow(MessageSoundOverride.INHERIT) }
        if (loadedEpoch != null && chatId !in loadedChats) {
            val stored = read(CHAT+chatId)
            flow.value = MessageSoundOverride.entries.firstOrNull{ it.name == stored }
                ?: MessageSoundOverride.INHERIT
            loadedChats.add(chatId)
        }
        return flow
    }

    @Synchronized
    fun setChatOverride(context: Context, chatId: String, override: MessageSoundOverride) {
        observeChat(context,chatId)
        val epoch = loadedEpoch ?: return
        if (write(CHAT+chatId,override.name,epoch)) chats[chatId]?.value=override
    }
}
