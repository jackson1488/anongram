package com.anongram.app.core.db.schema.ai

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.features.services.ai.data.AiChatSession
import com.anongram.app.features.services.ai.data.AiMessage
import com.anongram.app.features.services.ai.data.CloudModelInfo
import com.anongram.app.features.services.ai.data.CloudProviderProfile
import org.json.JSONArray
import org.json.JSONObject

/**
 * DAO для работы с таблицами ИИ (`ai_chats`, `ai_messages`, `ai_providers`, `ai_settings`)
 * внутри зашифрованной `anongram.db` (SQLCipher).
 */
object AiDbDao {

    fun isAvailable(): Boolean = AnonGramEncryptedDb.isUnlocked() && AnonGramEncryptedDb.getDbOrNull() != null

    // --- Провайдеры и API-ключи ---

    fun hasProviders(): Boolean {
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return false
        return runCatching {
            db.query("SELECT 1 FROM ai_providers LIMIT 1", emptyArray()).use { it.moveToFirst() }
        }.getOrDefault(false)
    }

    fun loadProviders(decryptApiKey: (String) -> String): List<CloudProviderProfile> {
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return emptyList()
        return runCatching {
            val out = mutableListOf<CloudProviderProfile>()
            db.query(
                "SELECT provider_id, name, base_url, api_key_enc, models_json, is_preset FROM ai_providers",
                emptyArray()
            ).use { c ->
                while (c.moveToNext()) {
                    val modelsArr = runCatching { JSONArray(c.getString(4)) }.getOrDefault(JSONArray())
                    val models = buildList {
                        for (i in 0 until modelsArr.length()) {
                            val mObj = modelsArr.optJSONObject(i) ?: continue
                            val mId = mObj.optString("id").takeIf { it.isNotBlank() } ?: continue
                            add(
                                CloudModelInfo(
                                    id = mId,
                                    displayName = mObj.optString("displayName", mId),
                                    supportsVision = mObj.optBoolean("supportsVision", false),
                                    supportsTools = mObj.optBoolean("supportsTools", true)
                                )
                            )
                        }
                    }
                    out += CloudProviderProfile(
                        id = c.getString(0),
                        name = c.getString(1),
                        baseUrl = c.getString(2).trimEnd('/'),
                        apiKey = decryptApiKey(c.getString(3)),
                        models = models,
                        isPreset = c.getInt(5) != 0
                    )
                }
            }
            out
        }.getOrDefault(emptyList())
    }

    fun saveProviders(
        profiles: List<CloudProviderProfile>,
        encryptApiKey: (String) -> String
    ) {
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return
        val now = System.currentTimeMillis()
        runCatching {
            db.beginTransaction()
            try {
                db.delete("ai_providers", null, null)
                profiles.forEach { p ->
                    val mArr = JSONArray()
                    p.models.forEach { m ->
                        mArr.put(
                            JSONObject().apply {
                                put("id", m.id)
                                put("displayName", m.displayName)
                                put("supportsVision", m.supportsVision)
                                put("supportsTools", m.supportsTools)
                            }
                        )
                    }
                    val cv = ContentValues().apply {
                        put("provider_id", p.id)
                        put("name", p.name)
                        put("base_url", p.baseUrl.trimEnd('/'))
                        put("api_key_enc", encryptApiKey(p.apiKey))
                        put("models_json", mArr.toString())
                        put("is_preset", if (p.isPreset) 1 else 0)
                        put("updated_at", now)
                    }
                    db.insert("ai_providers", SQLiteDatabase.CONFLICT_REPLACE, cv)
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
    }

    // --- Чаты и сообщения ИИ ---

    fun hasChats(): Boolean {
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return false
        return runCatching {
            db.query("SELECT 1 FROM ai_chats LIMIT 1", emptyArray()).use { it.moveToFirst() }
        }.getOrDefault(false)
    }

    fun loadSessions(): List<AiChatSession> {
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return emptyList()
        return runCatching {
            val sessions = mutableListOf<AiChatSession>()
            db.query(
                "SELECT chat_id, title, is_pinned, updated_at FROM ai_chats ORDER BY is_pinned DESC, updated_at DESC",
                emptyArray()
            ).use { c ->
                while (c.moveToNext()) {
                    val chatId = c.getString(0)
                    val msgs = loadMessagesForChat(db, chatId)
                    sessions += AiChatSession(
                        id = chatId,
                        title = c.getString(1),
                        isPinned = c.getInt(2) != 0,
                        updatedAtMs = c.getLong(3),
                        messages = msgs
                    )
                }
            }
            sessions
        }.getOrDefault(emptyList())
    }

    private fun loadMessagesForChat(
        db: androidx.sqlite.db.SupportSQLiteDatabase,
        chatId: String
    ): List<AiMessage> {
        val msgs = mutableListOf<AiMessage>()
        db.query(
            "SELECT message_id, role, content, thinking, thinking_duration_sec, created_at " +
                "FROM ai_messages WHERE chat_id = ? ORDER BY created_at ASC",
            arrayOf(chatId)
        ).use { mc ->
            while (mc.moveToNext()) {
                msgs += AiMessage(
                    id = mc.getString(0),
                    isUser = mc.getString(1) == "user",
                    content = mc.getString(2),
                    thinking = mc.getString(3),
                    thinkingDurationSec = mc.getFloat(4),
                    timestampMs = mc.getLong(5)
                )
            }
        }
        return msgs
    }

    fun saveSessions(sessions: List<AiChatSession>) {
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return
        runCatching {
            db.beginTransaction()
            try {
                db.delete("ai_messages", null, null)
                db.delete("ai_chats", null, null)
                sessions.take(50).forEach { s ->
                    val chatCv = ContentValues().apply {
                        put("chat_id", s.id)
                        put("title", s.title)
                        put("is_pinned", if (s.isPinned) 1 else 0)
                        put("created_at", s.updatedAtMs)
                        put("updated_at", s.updatedAtMs)
                    }
                    db.insert("ai_chats", SQLiteDatabase.CONFLICT_REPLACE, chatCv)
                    s.messages.takeLast(120).forEach { m ->
                        val msgCv = ContentValues().apply {
                            put("message_id", m.id)
                            put("chat_id", s.id)
                            put("role", if (m.isUser) "user" else "assistant")
                            put("content", m.content)
                            put("thinking", m.thinking)
                            put("thinking_duration_sec", m.thinkingDurationSec)
                            put("created_at", m.timestampMs)
                            put("attachments_json", "[]")
                            put("meta_json", "{}")
                        }
                        db.insert("ai_messages", SQLiteDatabase.CONFLICT_REPLACE, msgCv)
                    }
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
    }

    fun deleteChat(chatId: String) {
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return
        runCatching {
            db.delete("ai_messages", "chat_id = ?", arrayOf(chatId))
            db.delete("ai_chats", "chat_id = ?", arrayOf(chatId))
        }
    }

    // --- Настройки ИИ ---

    fun getSetting(key: String): String? {
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return null
        return runCatching {
            db.query("SELECT value FROM ai_settings WHERE key = ? LIMIT 1", arrayOf(key)).use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
    }

    fun getAllSettings(): Map<String, String> {
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return emptyMap()
        return runCatching {
            val map = linkedMapOf<String, String>()
            db.query("SELECT key, value FROM ai_settings", emptyArray()).use { c ->
                while (c.moveToNext()) {
                    map[c.getString(0)] = c.getString(1)
                }
            }
            map
        }.getOrDefault(emptyMap())
    }

    fun putSetting(key: String, value: String) {
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return
        runCatching {
            val cv = ContentValues().apply {
                put("key", key)
                put("value", value)
                put("updated_at", System.currentTimeMillis())
            }
            db.insert("ai_settings", SQLiteDatabase.CONFLICT_REPLACE, cv)
        }
    }

    fun putSettingsBatch(values: Map<String, String>) {
        if (values.isEmpty()) return
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return
        val now = System.currentTimeMillis()
        runCatching {
            db.beginTransaction()
            try {
                values.forEach { (k, v) ->
                    val cv = ContentValues().apply {
                        put("key", k)
                        put("value", v)
                        put("updated_at", now)
                    }
                    db.insert("ai_settings", SQLiteDatabase.CONFLICT_REPLACE, cv)
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
    }
}
