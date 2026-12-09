package com.anongram.app.core.db

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import com.anongram.app.core.db.schema.chats.PersistedChatMeta
import com.anongram.app.features.settings.security.data.PasscodeStore
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import org.json.JSONObject
import java.io.File

/**
 * Выделенная зашифрованная SQLCipher-база данных только для групповых чатов (`anongram_groups.db`).
 * Полностью изолирована от 1-на-1 переписок, контактов и секретных чатов в [AnonGramEncryptedDb].
 */
object AnonGramGroupsDb {

    private const val DB_NAME = "anongram_groups.db"
    private const val DB_VERSION = 1

    private val dbLock = Any()

    @Volatile
    private var activeScope: String = "default"

    @Volatile
    private var activeHelper: SupportSQLiteOpenHelper? = null

    @Volatile
    private var activeDb: SupportSQLiteDatabase? = null

    @Volatile
    private var activeHelperScope: String? = null

    fun dbNameForScope(scope: String): String {
        val clean = AnonGramEncryptedDb.normalizeScope(scope)
        return if (clean == "default") DB_NAME else "anongram_groups_${clean}.db"
    }

    fun getDbOrNull(): SupportSQLiteDatabase? =
        activeDb?.takeIf { runCatching { it.isOpen }.getOrDefault(false) }

    fun isUnlocked(): Boolean = getDbOrNull() != null

    private fun enableSecureDelete(db: SupportSQLiteDatabase) {
        runCatching {
            db.query("PRAGMA secure_delete = ON;").use { it.moveToFirst() }
        }.onFailure {
            runCatching { db.execSQL("PRAGMA secure_delete = ON;") }
        }
    }

    fun runCheckpointTruncate() {
        val db = getDbOrNull() ?: return
        runCatching {
            db.query("PRAGMA wal_checkpoint(TRUNCATE);").use { it.moveToFirst() }
        }.onFailure {
            runCatching { db.execSQL("PRAGMA wal_checkpoint(TRUNCATE);") }
        }
    }

    fun openWithKey(
        context: Context,
        keyBytes: ByteArray,
        scope: String,
        legacyMainDb: SupportSQLiteDatabase? = null
    ): SupportSQLiteDatabase {
        return synchronized(dbLock) {
            val cleanScope = AnonGramEncryptedDb.normalizeScope(scope)
            if (activeHelperScope == cleanScope) {
                activeDb?.takeIf { runCatching { it.isOpen }.getOrDefault(false) }?.let { return@synchronized it }
                activeHelper?.close()
                activeHelper = null
                activeDb = null
                activeHelperScope = null
            } else {
                activeDb = null
                runCatching { activeHelper?.close() }
                activeHelper = null
                activeHelperScope = null
            }

            activeScope = cleanScope
            val dbName = dbNameForScope(cleanScope)
            val factory = SupportOpenHelperFactory(keyBytes.copyOf())
            val config = SupportSQLiteOpenHelper.Configuration.builder(context.applicationContext)
                .name(dbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(DB_VERSION) {
                    override fun onConfigure(db: SupportSQLiteDatabase) {
                        super.onConfigure(db)
                        enableSecureDelete(db)
                    }

                    override fun onOpen(db: SupportSQLiteDatabase) {
                        super.onOpen(db)
                        enableSecureDelete(db)
                    }

                    override fun onCreate(db: SupportSQLiteDatabase) {
                        ensureSchema(db)
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {
                        ensureSchema(db)
                    }
                })
                .build()
            val helper = factory.create(config)
            val writable = try {
                helper.writableDatabase
            } catch (t: Throwable) {
                runCatching { helper.close() }
                val dbFile = context.applicationContext.getDatabasePath(dbName)
                if (PasscodeStore.isPasscodeEnabled(context, cleanScope) || (dbFile.exists() && dbFile.length() > 0L)) {
                    throw t
                }
                deleteDbFiles(context, cleanScope)
                factory.create(config).writableDatabase
            }

            ensureSchema(writable)
            if (legacyMainDb != null) {
                migrateFromMainDbIfNeeded(legacyMainDb, writable)
            }
            activeHelper = helper
            activeDb = writable
            activeHelperScope = cleanScope
            writable
        }
    }

    fun rekey(context: Context, newKeyBytes: ByteArray): Boolean {
        return synchronized(dbLock) {
            val db = activeHelper?.writableDatabase ?: return@synchronized false
            runCatching {
                db.query("PRAGMA wal_checkpoint(TRUNCATE);").use { it.moveToFirst() }
            }
            val cipherDb = db as? net.zetetic.database.sqlcipher.SQLiteDatabase ?: return@synchronized false
            val ok = runCatching {
                cipherDb.changePassword(newKeyBytes)
                true
            }.getOrDefault(false)
            if (!ok) return@synchronized false
            activeDb = null
            runCatching { activeHelper?.close() }
            activeHelper = null
            activeHelperScope = null
            runCatching {
                openWithKey(context, newKeyBytes, activeScope, null)
                true
            }.getOrDefault(false)
        }
    }

    fun lock() {
        synchronized(dbLock) {
            activeDb = null
            runCatching { activeHelper?.close() }
            activeHelper = null
            activeHelperScope = null
        }
    }

    fun resetDbForFreshLogin(context: Context, rawAccountId: String?) {
        synchronized(dbLock) {
            lock()
            val target = AnonGramEncryptedDb.normalizeScope(rawAccountId)
            activeScope = target
            deleteDbFiles(context.applicationContext, target)
        }
    }

    private fun deleteDbFiles(context: Context, scope: String) {
        val dbName = dbNameForScope(scope)
        val dbFile = context.getDatabasePath(dbName)
        runCatching { dbFile.delete() }
        listOf("-wal", "-shm", "-journal").forEach { suffix ->
            runCatching { File(dbFile.parentFile, dbName + suffix).delete() }
        }
    }

    private fun ensureSchema(db: SupportSQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS groups (
                group_id TEXT PRIMARY KEY NOT NULL,
                title TEXT NOT NULL,
                description TEXT NOT NULL DEFAULT '',
                avatar_ref TEXT,
                appearance_json TEXT NOT NULL DEFAULT '{}',
                group_type TEXT NOT NULL DEFAULT 'PRIVATE',
                public_username TEXT NOT NULL DEFAULT '',
                history_visibility TEXT NOT NULL DEFAULT 'HIDDEN',
                permissions_json TEXT NOT NULL DEFAULT '{}',
                slow_mode_seconds INTEGER NOT NULL DEFAULT 0,
                auto_delete_seconds INTEGER NOT NULL DEFAULT 0,
                reactions_mode TEXT NOT NULL DEFAULT 'ALL',
                encryption_mode TEXT NOT NULL DEFAULT 'PAIRWISE',
                epoch INTEGER NOT NULL DEFAULT 1,
                owner_id TEXT NOT NULL DEFAULT '',
                join_approval_required INTEGER NOT NULL DEFAULT 0,
                recent_actions_public INTEGER NOT NULL DEFAULT 0,
                protect_content INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        runCatching { db.execSQL("ALTER TABLE groups ADD COLUMN join_approval_required INTEGER NOT NULL DEFAULT 0") }
        runCatching { db.execSQL("ALTER TABLE groups ADD COLUMN recent_actions_public INTEGER NOT NULL DEFAULT 0") }
        runCatching { db.execSQL("ALTER TABLE groups ADD COLUMN protect_content INTEGER NOT NULL DEFAULT 0") }

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS group_members (
                group_id TEXT NOT NULL,
                public_id TEXT NOT NULL,
                display_name TEXT NOT NULL DEFAULT '',
                role TEXT NOT NULL DEFAULT 'MEMBER',
                custom_title TEXT NOT NULL DEFAULT '',
                avatar_ref TEXT NOT NULL DEFAULT '',
                is_anonymous INTEGER NOT NULL DEFAULT 0,
                admin_rights_json TEXT NOT NULL DEFAULT '{}',
                restricted_rights_json TEXT NOT NULL DEFAULT '{}',
                joined_at INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY(group_id, public_id)
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_group_members_group ON group_members (group_id)")

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS group_invites (
                code TEXT PRIMARY KEY NOT NULL,
                group_id TEXT NOT NULL,
                label TEXT NOT NULL DEFAULT '',
                created_by TEXT NOT NULL DEFAULT '',
                is_primary INTEGER NOT NULL DEFAULT 0,
                requires_approval INTEGER NOT NULL DEFAULT 0,
                max_uses INTEGER NOT NULL DEFAULT 0,
                uses INTEGER NOT NULL DEFAULT 0,
                expires_at INTEGER NOT NULL DEFAULT 0,
                revoked INTEGER NOT NULL DEFAULT 0,
                created_at INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        runCatching { db.execSQL("ALTER TABLE group_invites ADD COLUMN is_primary INTEGER NOT NULL DEFAULT 0") }

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS group_sender_keys (
                group_id TEXT NOT NULL,
                sender_id TEXT NOT NULL,
                epoch INTEGER NOT NULL,
                chain_key_b64 TEXT NOT NULL,
                counter INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY(group_id, sender_id, epoch)
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS group_chat_meta (
                chat_id TEXT PRIMARY KEY NOT NULL,
                title TEXT NOT NULL,
                chat_type TEXT NOT NULL DEFAULT 'group_pq',
                fingerprint TEXT NOT NULL DEFAULT '',
                avatar_ref TEXT,
                last_msg_preview TEXT NOT NULL DEFAULT '',
                last_msg_ts INTEGER NOT NULL DEFAULT 0,
                unread_count INTEGER NOT NULL DEFAULT 0,
                is_pinned INTEGER NOT NULL DEFAULT 0,
                is_archived INTEGER NOT NULL DEFAULT 0,
                muted_until_ms INTEGER,
                payload_json TEXT NOT NULL DEFAULT '{}',
                updated_at INTEGER NOT NULL
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS group_deleted_tombstones (
                group_id TEXT PRIMARY KEY NOT NULL,
                role TEXT NOT NULL DEFAULT 'MEMBER',
                deleted_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
    }

    private fun migrateFromMainDbIfNeeded(mainDb: SupportSQLiteDatabase, groupDb: SupportSQLiteDatabase) {
        runCatching {
            val hasGroups = mainDb.query("SELECT 1 FROM groups LIMIT 1").use { it.moveToFirst() }
            val hasGroupChats = mainDb.query("SELECT 1 FROM chats WHERE LOWER(chat_type) LIKE 'group%' LIMIT 1").use { it.moveToFirst() }
            if (!hasGroups && !hasGroupChats) return

            groupDb.beginTransaction()
            try {
                if (hasGroups) {
                    mainDb.query(
                        "SELECT group_id, title, description, avatar_ref, appearance_json, group_type, public_username, history_visibility, permissions_json, slow_mode_seconds, auto_delete_seconds, reactions_mode, encryption_mode, epoch, owner_id, updated_at FROM groups"
                    ).use { c ->
                        while (c.moveToNext()) {
                            val cv = ContentValues().apply {
                                put("group_id", c.getString(0))
                                put("title", c.getString(1))
                                put("description", c.getString(2))
                                if (!c.isNull(3)) put("avatar_ref", c.getString(3))
                                put("appearance_json", c.getString(4))
                                put("group_type", c.getString(5))
                                put("public_username", c.getString(6))
                                put("history_visibility", c.getString(7))
                                put("permissions_json", c.getString(8))
                                put("slow_mode_seconds", c.getInt(9))
                                put("auto_delete_seconds", c.getInt(10))
                                put("reactions_mode", c.getString(11))
                                put("encryption_mode", c.getString(12))
                                put("epoch", c.getInt(13))
                                put("owner_id", c.getString(14))
                                put("updated_at", c.getLong(15))
                            }
                            groupDb.insert("groups", SQLiteDatabase.CONFLICT_IGNORE, cv)
                        }
                    }

                    mainDb.query(
                        "SELECT group_id, public_id, display_name, role, custom_title, is_anonymous, admin_rights_json, restricted_rights_json, joined_at FROM group_members"
                    ).use { c ->
                        while (c.moveToNext()) {
                            val cv = ContentValues().apply {
                                put("group_id", c.getString(0))
                                put("public_id", c.getString(1))
                                put("display_name", c.getString(2))
                                put("role", c.getString(3))
                                put("custom_title", c.getString(4))
                                put("is_anonymous", c.getInt(5))
                                put("admin_rights_json", c.getString(6))
                                put("restricted_rights_json", c.getString(7))
                                put("joined_at", c.getLong(8))
                            }
                            groupDb.insert("group_members", SQLiteDatabase.CONFLICT_IGNORE, cv)
                        }
                    }

                    mainDb.query(
                        "SELECT code, group_id, label, created_by, requires_approval, max_uses, uses, expires_at, revoked, created_at FROM group_invites"
                    ).use { c ->
                        while (c.moveToNext()) {
                            val cv = ContentValues().apply {
                                put("code", c.getString(0))
                                put("group_id", c.getString(1))
                                put("label", c.getString(2))
                                put("created_by", c.getString(3))
                                put("requires_approval", c.getInt(4))
                                put("max_uses", c.getInt(5))
                                put("uses", c.getInt(6))
                                put("expires_at", c.getLong(7))
                                put("revoked", c.getInt(8))
                                put("created_at", c.getLong(9))
                            }
                            groupDb.insert("group_invites", SQLiteDatabase.CONFLICT_IGNORE, cv)
                        }
                    }

                    mainDb.query(
                        "SELECT group_id, sender_id, epoch, chain_key_b64, counter, updated_at FROM group_sender_keys"
                    ).use { c ->
                        while (c.moveToNext()) {
                            val cv = ContentValues().apply {
                                put("group_id", c.getString(0))
                                put("sender_id", c.getString(1))
                                put("epoch", c.getInt(2))
                                put("chain_key_b64", c.getString(3))
                                put("counter", c.getInt(4))
                                put("updated_at", c.getLong(5))
                            }
                            groupDb.insert("group_sender_keys", SQLiteDatabase.CONFLICT_IGNORE, cv)
                        }
                    }
                }

                if (hasGroupChats) {
                    mainDb.query(
                        "SELECT chat_id, title, chat_type, fingerprint, avatar_ref, last_msg_preview, last_msg_ts, unread_count, is_pinned, is_archived, muted_until_ms, payload_json, updated_at FROM chats WHERE LOWER(chat_type) LIKE 'group%'"
                    ).use { c ->
                        while (c.moveToNext()) {
                            val cv = ContentValues().apply {
                                put("chat_id", c.getString(0))
                                put("title", c.getString(1))
                                put("chat_type", c.getString(2))
                                put("fingerprint", c.getString(3))
                                if (!c.isNull(4)) put("avatar_ref", c.getString(4))
                                put("last_msg_preview", c.getString(5))
                                put("last_msg_ts", c.getLong(6))
                                put("unread_count", c.getInt(7))
                                put("is_pinned", c.getInt(8))
                                put("is_archived", c.getInt(9))
                                if (!c.isNull(10)) put("muted_until_ms", c.getLong(10))
                                put("payload_json", c.getString(11))
                                put("updated_at", c.getLong(12))
                            }
                            groupDb.insert("group_chat_meta", SQLiteDatabase.CONFLICT_IGNORE, cv)
                        }
                    }
                }

                groupDb.setTransactionSuccessful()
            } finally {
                groupDb.endTransaction()
            }

            mainDb.beginTransaction()
            try {
                mainDb.delete("groups", null, null)
                mainDb.delete("group_members", null, null)
                mainDb.delete("group_invites", null, null)
                mainDb.delete("group_sender_keys", null, null)
                mainDb.delete("chats", "LOWER(chat_type) LIKE 'group%'", null)
                mainDb.setTransactionSuccessful()
            } finally {
                mainDb.endTransaction()
            }
        }
    }

    // --- Group Tombstones & Physical Wipe ---

    fun markGroupDeletedTombstone(groupId: String, role: String = "MEMBER") {
        val db = getDbOrNull() ?: return
        runCatching {
            val cv = ContentValues().apply {
                put("group_id", groupId)
                put("role", role)
                put("deleted_at", System.currentTimeMillis())
            }
            db.insert("group_deleted_tombstones", SQLiteDatabase.CONFLICT_REPLACE, cv)
        }
    }

    fun clearGroupDeletedTombstone(groupId: String) {
        val db = getDbOrNull() ?: return
        runCatching {
            db.delete("group_deleted_tombstones", "group_id = ?", arrayOf(groupId))
        }
    }

    fun isGroupDeletedTombstone(groupId: String): Boolean {
        val db = getDbOrNull() ?: return false
        return runCatching {
            db.query(
                "SELECT 1 FROM group_deleted_tombstones WHERE group_id = ? LIMIT 1",
                arrayOf(groupId)
            ).use { it.moveToFirst() }
        }.getOrDefault(false)
    }

    fun listDeletedTombstones(): List<Pair<String, String>> {
        val db = getDbOrNull() ?: return emptyList()
        return runCatching {
            val out = mutableListOf<Pair<String, String>>()
            db.query("SELECT group_id, role FROM group_deleted_tombstones", emptyArray()).use { c ->
                while (c.moveToNext()) {
                    out.add(c.getString(0) to c.getString(1))
                }
            }
            out
        }.getOrDefault(emptyList())
    }

    fun deleteGroupPhysically(groupId: String) {
        val db = getDbOrNull() ?: return
        runCatching {
            db.beginTransaction()
            try {
                db.delete("groups", "group_id = ?", arrayOf(groupId))
                db.delete("group_members", "group_id = ?", arrayOf(groupId))
                db.delete("group_invites", "group_id = ?", arrayOf(groupId))
                db.delete("group_sender_keys", "group_id = ?", arrayOf(groupId))
                db.delete("group_chat_meta", "chat_id = ?", arrayOf(groupId))
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            runCheckpointTruncate()
        }
    }

    // --- Separate Group Chat List Meta DAO (`group_chat_meta`) ---

    fun upsertGroupChatMeta(meta: PersistedChatMeta) {
        val db = getDbOrNull() ?: return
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
            db.insert("group_chat_meta", SQLiteDatabase.CONFLICT_REPLACE, cv)
        }
    }

    fun loadAllGroupChatMeta(): Map<String, PersistedChatMeta> {
        val db = getDbOrNull() ?: return emptyMap()
        return runCatching {
            val map = linkedMapOf<String, PersistedChatMeta>()
            db.query(
                "SELECT chat_id, title, chat_type, fingerprint, last_msg_preview, last_msg_ts, unread_count, is_pinned, is_archived, muted_until_ms, payload_json, avatar_ref FROM group_chat_meta",
                emptyArray()
            ).use { c ->
                while (c.moveToNext()) {
                    val payload = runCatching { JSONObject(c.getString(10)) }.getOrNull()
                    val avatarRef = if (c.isNull(11)) null else c.getString(11)?.takeIf { it.isNotBlank() }
                    val meta = PersistedChatMeta(
                        chatId = c.getString(0),
                        title = c.getString(1),
                        chatType = c.getString(2),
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
            map
        }.getOrDefault(emptyMap())
    }

    fun hasGroupChat(chatId: String): Boolean {
        val db = getDbOrNull() ?: return false
        return runCatching {
            db.query(
                "SELECT 1 FROM group_chat_meta WHERE chat_id = ? UNION SELECT 1 FROM groups WHERE group_id = ? LIMIT 1",
                arrayOf(chatId, chatId)
            ).use { it.moveToFirst() }
        }.getOrDefault(false)
    }

    fun updateGroupChatSummary(chatId: String, preview: String, ts: Long, unreadCount: Int) {
        val db = getDbOrNull() ?: return
        runCatching {
            val cv = ContentValues().apply {
                put("last_msg_preview", preview)
                put("last_msg_ts", ts)
                put("unread_count", unreadCount)
            }
            db.update("group_chat_meta", SQLiteDatabase.CONFLICT_REPLACE, cv, "chat_id = ?", arrayOf(chatId))
        }
    }

    fun updateGroupChatUnread(chatId: String, unreadCount: Int) {
        val db = getDbOrNull() ?: return
        runCatching {
            db.execSQL("UPDATE group_chat_meta SET unread_count = ? WHERE chat_id = ?", arrayOf(unreadCount, chatId))
        }
    }

    fun setGroupChatsArchived(chatIds: Collection<String>, archived: Boolean) {
        if (chatIds.isEmpty()) return
        val db = getDbOrNull() ?: return
        runCatching {
            val now = System.currentTimeMillis()
            val flag = if (archived) 1 else 0
            chatIds.forEach { cid ->
                db.execSQL(
                    "UPDATE group_chat_meta SET is_archived = ?, updated_at = ? WHERE chat_id = ?",
                    arrayOf(flag, now, cid.trim())
                )
            }
        }
    }

    fun updateGroupAvatarSpec(groupId: String, encodedListJson: String, primarySpec: String?) {
        val db = getDbOrNull() ?: return
        runCatching {
            val cv = ContentValues().apply { put("avatar_ref", encodedListJson) }
            db.update("groups", 0, cv, "group_id = ?", arrayOf(groupId))
            val chatCv = ContentValues().apply {
                if (!primarySpec.isNullOrBlank()) put("avatar_ref", primarySpec) else putNull("avatar_ref")
            }
            db.update("group_chat_meta", 0, chatCv, "chat_id = ?", arrayOf(groupId))
        }
    }
}
