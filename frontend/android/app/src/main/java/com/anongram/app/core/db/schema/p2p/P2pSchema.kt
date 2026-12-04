package com.anongram.app.core.db.schema.p2p

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.core.db.DbSchemaModule
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * Изолированная модульная схема БД для Peer-to-Peer (P2P) сессий и сообщений без сервера.
 * Позволяет одновременно вести обычный Direct-чат (`chats`/`messages`) и отдельный P2P-чат
 * с тем же собеседником, не смешивая истории и не отправляя P2P-данные в серверную синхронизацию.
 */
object P2pSchema : DbSchemaModule {
    override val moduleId: String = "p2p"

    override fun onCreate(db: SupportSQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS p2p_sessions (
                p2p_chat_id TEXT PRIMARY KEY NOT NULL,
                peer_public_id TEXT NOT NULL,
                peer_title TEXT NOT NULL,
                last_endpoint TEXT NOT NULL DEFAULT '',
                last_preview TEXT NOT NULL DEFAULT '',
                last_ts INTEGER NOT NULL DEFAULT 0,
                unread_count INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS p2p_messages (
                message_id TEXT PRIMARY KEY NOT NULL,
                p2p_chat_id TEXT NOT NULL,
                direction TEXT NOT NULL,
                body TEXT NOT NULL,
                created_at INTEGER NOT NULL,
                is_delivered INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_p2p_messages_chat_ts ON p2p_messages(p2p_chat_id, created_at)"
        )
    }

    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {
        onCreate(db)
    }
}

data class P2pSessionRow(
    val p2pChatId: String,
    val peerPublicId: String,
    val peerTitle: String,
    val lastEndpoint: String,
    val lastPreview: String,
    val lastTs: Long,
    val unreadCount: Int
)

data class P2pMessageRow(
    val messageId: String,
    val p2pChatId: String,
    val isOutgoing: Boolean,
    val body: String,
    val createdAt: Long,
    val isDelivered: Boolean
)

object P2pDbDao {

    private val _updates = MutableSharedFlow<String>(extraBufferCapacity = 32)
    val updates: SharedFlow<String> = _updates.asSharedFlow()

    fun p2pChatIdForPeer(peerPublicId: String): String =
        "p2p_${peerPublicId.trim().lowercase().removePrefix("dm_").removePrefix("p2p_")}"

    fun loadAllSessions(): List<P2pSessionRow> {
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return emptyList()
        val out = ArrayList<P2pSessionRow>()
        runCatching {
            db.query(
                "SELECT p2p_chat_id, peer_public_id, peer_title, last_endpoint, last_preview, last_ts, unread_count " +
                    "FROM p2p_sessions ORDER BY last_ts DESC",
                emptyArray()
            ).use { c ->
                while (c.moveToNext()) {
                    out += P2pSessionRow(
                        p2pChatId = c.getString(0),
                        peerPublicId = c.getString(1),
                        peerTitle = c.getString(2),
                        lastEndpoint = c.getString(3),
                        lastPreview = c.getString(4),
                        lastTs = c.getLong(5),
                        unreadCount = c.getInt(6)
                    )
                }
            }
        }
        return out
    }

    fun upsertSession(session: P2pSessionRow) {
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return
        runCatching {
            val cv = ContentValues().apply {
                put("p2p_chat_id", session.p2pChatId)
                put("peer_public_id", session.peerPublicId.trim().lowercase().removePrefix("dm_"))
                put("peer_title", session.peerTitle)
                put("last_endpoint", session.lastEndpoint)
                put("last_preview", session.lastPreview)
                put("last_ts", session.lastTs)
                put("unread_count", session.unreadCount)
                put("updated_at", System.currentTimeMillis())
            }
            db.insert("p2p_sessions", SQLiteDatabase.CONFLICT_REPLACE, cv)
            _updates.tryEmit(session.p2pChatId)
        }
    }

    fun loadMessages(p2pChatId: String, limit: Int = 500): List<P2pMessageRow> {
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return emptyList()
        val out = ArrayList<P2pMessageRow>()
        runCatching {
            db.query(
                "SELECT message_id, p2p_chat_id, direction, body, created_at, is_delivered " +
                    "FROM p2p_messages WHERE p2p_chat_id = ? ORDER BY created_at DESC LIMIT ?",
                arrayOf(p2pChatId, limit.toString())
            ).use { c ->
                while (c.moveToNext()) {
                    out += P2pMessageRow(
                        messageId = c.getString(0),
                        p2pChatId = c.getString(1),
                        isOutgoing = c.getString(2) == "OUT",
                        body = c.getString(3),
                        createdAt = c.getLong(4),
                        isDelivered = c.getInt(5) != 0
                    )
                }
            }
        }
        return out.asReversed()
    }

    fun insertMessage(msg: P2pMessageRow) {
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return
        runCatching {
            val cv = ContentValues().apply {
                put("message_id", msg.messageId)
                put("p2p_chat_id", msg.p2pChatId)
                put("direction", if (msg.isOutgoing) "OUT" else "IN")
                put("body", msg.body)
                put("created_at", msg.createdAt)
                put("is_delivered", if (msg.isDelivered) 1 else 0)
            }
            db.insert("p2p_messages", SQLiteDatabase.CONFLICT_REPLACE, cv)
            _updates.tryEmit(msg.p2pChatId)
        }
    }

    fun clearHistory(p2pChatId: String) {
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return
        runCatching {
            db.delete("p2p_messages", "p2p_chat_id = ?", arrayOf(p2pChatId))
            _updates.tryEmit(p2pChatId)
        }
    }
}
