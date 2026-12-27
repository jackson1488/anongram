package com.anongram.app.features.chats.group.crypto

import com.anongram.app.core.db.AnonGramGroupsDb
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Only retain the encrypted distribution until the expected accounts acknowledge it. */
internal object GroupKeyReceipts {
    private fun database() = AnonGramGroupsDb.getDbOrNull()?.also {
        it.execSQL("""CREATE TABLE IF NOT EXISTS group_key_receipts (
            gid TEXT NOT NULL, epoch INTEGER NOT NULL, sender TEXT NOT NULL,
            token TEXT NOT NULL, frame TEXT, PRIMARY KEY(gid,epoch,sender))""")
    }

    @Synchronized
    fun remember(group: String, epoch: Int, sender: String, token: String, frame: JSONObject?): Boolean {
        val db = database() ?: return false
        db.execSQL("DELETE FROM group_key_receipts WHERE gid=? AND epoch<?",arrayOf(group,epoch))
        db.execSQL("INSERT OR REPLACE INTO group_key_receipts(gid,epoch,sender,token,frame) VALUES(?,?,?,?,?)",
            arrayOf(group,epoch,sender,token,frame?.toString()))
        return true
    }

    @Synchronized
    fun matches(group: String, epoch: Int, sender: String, token: String): Boolean =
        database()?.query("SELECT 1 FROM group_key_receipts WHERE gid=? AND epoch=? AND sender=? AND token=?",
            arrayOf(group,epoch.toString(),sender,token))?.use { it.moveToFirst() } == true

    @Synchronized
    fun pending(group: String, epoch: Int, sender: String, keepMessageId: Boolean = false): JSONObject? {
        val db = database() ?: return null
        val raw = db.query("SELECT frame FROM group_key_receipts WHERE gid=? AND epoch=? AND sender=? AND frame IS NOT NULL",
            arrayOf(group,epoch.toString(),sender)).use { if (it.moveToFirst()) it.getString(0) else null }
        return raw?.let { JSONObject(it).apply { if (!keepMessageId) put("clientMsgId", UUID.randomUUID().toString()) } }
    }

    @Synchronized
    fun relayAccepted(group: String, epoch: Int, sender: String, messageId: String) {
        if (messageId.isBlank()) return
        val frame = pending(group, epoch, sender, keepMessageId = true) ?: return
        if (frame.optString("clientMsgId") == messageId) {
            database()?.execSQL("UPDATE group_key_receipts SET frame = NULL WHERE gid=? AND epoch=? AND sender=?",
                arrayOf(group, epoch, sender))
        }
    }

    @Synchronized
    fun acknowledge(group: String, epoch: Int, sender: String, token: String, recipient: String) {
        if (!matches(group,epoch,sender,token)) return
        val frame = pending(group,epoch,sender) ?: return
        val original = frame.getJSONArray("wraps")
        val remaining = JSONArray()
        for (index in 0 until original.length()) {
            val entry = original.getJSONObject(index)
            if (entry.getString("recipientId") != recipient) remaining.put(entry)
        }
        if (remaining.length() == original.length()) return
        remember(group,epoch,sender,token,if (remaining.length() == 0) null else frame.put("wraps",remaining))
    }
}
