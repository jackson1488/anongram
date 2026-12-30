package com.anongram.app.features.push.messages

import android.content.Context
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.core.db.schema.core.SecureKvDao
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

internal object ChatNotificationThreads {
    private const val PREFIX = "notification_route."
    const val MAX_MESSAGES = 10

    data class Thread(
        val chatId: String,
        val messageId: String,
        val revision: String,
        val receivedAt: Long = 0L,
        val replies: List<String> = emptyList(),
        val replySession: String = revision
    )

    fun token(chatId: String): String = MessageDigest.getInstance("SHA-256")
        .digest("${AnonGramEncryptedDb.activeAccountScope}/$chatId".toByteArray())
        .take(16).joinToString("") { "%02x".format(it) }

    fun get(token: String): Thread? = SecureKvDao.get(PREFIX + token)?.let(::decode)

    fun all(): Map<String, Thread> = SecureKvDao.getByPrefix(PREFIX).mapNotNull { (key, raw) ->
        decode(raw)?.takeIf { it.receivedAt > 0L }?.let { key.removePrefix(PREFIX) to it }
    }.toMap()

    fun put(token: String, thread: Thread) {
        SecureKvDao.put(PREFIX + token, JSONObject()
            .put("chat", thread.chatId)
            .put("message", thread.messageId)
            .put("revision", thread.revision)
            .put("receivedAt", thread.receivedAt)
            .put("replySession", thread.replySession)
            .put("replies", JSONArray(thread.replies)).toString())
    }

    fun remove(token: String) = SecureKvDao.remove(PREFIX + token)

    fun deferDismissal(context: Context, token: String, revision: String) {
        dismissals(context).edit().putString(token, revision).apply()
    }

    fun takeDismissals(context: Context): Map<String, String> {
        val prefs = dismissals(context)
        val pending = prefs.all.mapNotNull { (token, value) -> (value as? String)?.let { token to it } }.toMap()
        if (pending.isNotEmpty()) prefs.edit().also { editor -> pending.keys.forEach(editor::remove) }.apply()
        return pending
    }

    private fun dismissals(context: Context) = context.getSharedPreferences(
        AnonGramEncryptedDb.scopedPrefsName("chat_notification_dismissals"), Context.MODE_PRIVATE
    )

    fun newestFirst(threads: Map<String, Thread>): List<String> =
        threads.entries.sortedWith(compareByDescending<Map.Entry<String, Thread>> { it.value.receivedAt }
            .thenBy { it.key }).map { it.key }

    private fun decode(raw: String): Thread? = runCatching {
        val data = JSONObject(raw)
        val replies = data.optJSONArray("replies")
        Thread(
            data.getString("chat"), data.getString("message"), data.getString("revision"),
            data.optLong("receivedAt"),
            if (replies == null) emptyList() else (0 until replies.length()).map(replies::getString),
            data.optString("replySession").ifBlank { data.getString("revision") }
        )
    }.getOrNull()
}
