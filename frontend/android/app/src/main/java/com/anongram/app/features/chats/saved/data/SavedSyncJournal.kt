package com.anongram.app.features.chats.saved.data

import androidx.sqlite.db.SupportSQLiteDatabase
import org.json.JSONObject

/**
 * The Saved message rows, clear marker, deletion tombstones and pin stamp are the durable
 * source of operations. This account-local SQLCipher journal stores delivery state for each
 * revision and verified device, not a second copy of the private message body. Thus a crash
 * between writing a message and scheduling network work cannot lose the operation, and a
 * deleted message's body is not retained in an outbox.
 */
internal data class SavedSyncEvent(val key: String, val revision: String) {
    companion object {
        fun fromCommand(body: JSONObject): SavedSyncEvent? {
            if (body.optString("chatId") != "0" || body.optString("groupId").isNotBlank()) return null
            return when (body.optString("kind")) {
                "chat_msg_upsert" -> {
                    val msg = body.optJSONObject("msg") ?: return null
                    val id = msg.optString("id").takeIf { it.isNotBlank() } ?: return null
                    val payload = runCatching { JSONObject(msg.optString("payloadRaw", "{}")) }.getOrNull() ?: return null
                    SavedSyncEvent("message:$id", "${payload.optLong("savedUpdatedAt")}|${payload.optString("savedUpdateId")}")
                }
                "chat_msg_delete" -> body.optString("messageId").takeIf { it.isNotBlank() }
                    ?.let { SavedSyncEvent("message:$it", "deleted") }
                "chat_clear" -> body.optLong("beforeEpochMs").takeIf { it > 0L }
                    ?.let { SavedSyncEvent("clear", it.toString()) }
                "chat_pin_sync" -> SavedSyncEvent("pins", "${body.optLong("updatedAtMs")}|${body.optString("savedPinDevice")}")
                else -> null
            }
        }

        fun retryDelay(attempt: Int): Long =
            (30_000L * (1L shl (attempt - 1).coerceIn(0, 8))).coerceAtMost(6 * 60 * 60 * 1000L)

        fun acceptsReceipt(expected: SavedSyncEvent, receipt: SavedSyncEvent): Boolean = expected == receipt

        fun isAtLeast(current: Pair<Long, String>, incoming: Pair<Long, String>): Boolean =
            current.first > incoming.first || (current.first == incoming.first && current.second >= incoming.second)
    }
}

internal class SavedSyncJournal(private val db: SupportSQLiteDatabase) {
    init {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS saved_sync_receipts_v2 (
                device_id TEXT NOT NULL,
                event_key TEXT NOT NULL,
                revision TEXT NOT NULL,
                acked INTEGER NOT NULL DEFAULT 0,
                attempts INTEGER NOT NULL DEFAULT 0,
                next_attempt_ms INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY(device_id,event_key)
            )
            """.trimIndent()
        )
    }

    private data class State(val revision: String, val acked: Boolean, val attempts: Int, val nextAt: Long)

    private fun state(deviceId: String, key: String): State? =
        db.query("SELECT revision,acked,attempts,next_attempt_ms FROM saved_sync_receipts_v2 WHERE device_id=? AND event_key=?",
            arrayOf(deviceId, key)).use { c ->
            if (c.moveToFirst()) State(c.getString(0),c.getInt(1) != 0,c.getInt(2),c.getLong(3)) else null
        }

    /**
     * Returns true if this revision still needs an authenticated application receipt. Revisions
     * replace older pending ones; a delayed ACK can only complete its own exact revision.
     */
    fun isDue(deviceId: String, event: SavedSyncEvent, now: Long): Boolean {
        db.beginTransaction()
        try {
            val existing = state(deviceId, event.key)
            val due = if (existing == null || existing.revision != event.revision) {
                db.execSQL("INSERT OR REPLACE INTO saved_sync_receipts_v2(device_id,event_key,revision,acked,attempts,next_attempt_ms) VALUES(?,?,?,0,0,0)",
                    arrayOf(deviceId,event.key,event.revision))
                true
            } else {
                !existing.acked && (existing.nextAt <= now || existing.nextAt - now > 6 * 60 * 60 * 1000L)
            }
            db.setTransactionSuccessful()
            return due
        } finally { db.endTransaction() }
    }

    fun recordAttempt(deviceId: String, event: SavedSyncEvent, now: Long) {
        val old = state(deviceId,event.key) ?: return
        if (old.revision != event.revision || old.acked) return
        val attempt = (old.attempts + 1).coerceAtMost(30)
        db.execSQL("UPDATE saved_sync_receipts_v2 SET attempts=?,next_attempt_ms=? WHERE device_id=? AND event_key=? AND revision=? AND acked=0",
            arrayOf(attempt, now + SavedSyncEvent.retryDelay(attempt), deviceId,event.key,event.revision))
    }

    fun acknowledge(deviceId: String, event: SavedSyncEvent) {
        // Never insert on a receipt supplied by a peer. ACKs may complete only a known event.
        val current = state(deviceId,event.key) ?: return
        if (!SavedSyncEvent.acceptsReceipt(SavedSyncEvent(event.key,current.revision), event)) return
        db.execSQL("UPDATE saved_sync_receipts_v2 SET acked=1 WHERE device_id=? AND event_key=? AND revision=?",
            arrayOf(deviceId,event.key,event.revision))
    }

    /** The device that supplied a current operation already has that revision. */
    fun rememberSource(deviceId: String, event: SavedSyncEvent) {
        db.execSQL("INSERT OR IGNORE INTO saved_sync_receipts_v2(device_id,event_key,revision,acked) VALUES(?,?,?,1)",
            arrayOf(deviceId,event.key,event.revision))
        acknowledge(deviceId,event)
    }

    /** A clear operation supersedes old message rows. Their former receipts need not survive. */
    fun pruneObsoleteMessages() {
        db.execSQL("""DELETE FROM saved_sync_receipts_v2 WHERE event_key LIKE 'message:%'
            AND NOT EXISTS (SELECT 1 FROM messages WHERE chat_id='0' AND is_deleted=0 AND message_id=substr(event_key,9))
            AND NOT EXISTS (SELECT 1 FROM chat_tombstones WHERE chat_id='0' AND kind='msg' AND item_id=substr(event_key,9))""")
    }

    fun hasPending(): Boolean =
        db.query("SELECT 1 FROM saved_sync_receipts_v2 WHERE acked=0 LIMIT 1").use { it.moveToFirst() }

    /** Only call with a fresh, cryptographically verified snapshot of the account's devices. */
    fun retainDevices(deviceIds: Set<String>) {
        val obsolete = db.query("SELECT DISTINCT device_id FROM saved_sync_receipts_v2").use { c ->
            buildList { while(c.moveToNext()) { val id=c.getString(0); if (id !in deviceIds) add(id) } }
        }
        obsolete.forEach { db.delete("saved_sync_receipts_v2","device_id=?",arrayOf(it)) }
    }
}
