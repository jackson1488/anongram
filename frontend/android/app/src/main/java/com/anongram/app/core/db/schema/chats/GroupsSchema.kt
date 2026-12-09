package com.anongram.app.core.db.schema.chats

import androidx.sqlite.db.SupportSQLiteDatabase
import com.anongram.app.core.db.DbSchemaModule

/**
 * Схема таблиц групповых чатов, участников, приглашений и Sender Keys (`Epoch`).
 */
object GroupsSchema : DbSchemaModule {
    override val moduleId: String = "groups_tables"

    override fun onCreate(db: SupportSQLiteDatabase) {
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
                updated_at INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )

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
        runCatching {
            db.execSQL("ALTER TABLE group_members ADD COLUMN avatar_ref TEXT NOT NULL DEFAULT ''")
        }
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_group_members_group ON group_members (group_id)"
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS group_invites (
                code TEXT PRIMARY KEY NOT NULL,
                group_id TEXT NOT NULL,
                label TEXT NOT NULL DEFAULT '',
                created_by TEXT NOT NULL DEFAULT '',
                requires_approval INTEGER NOT NULL DEFAULT 0,
                max_uses INTEGER NOT NULL DEFAULT 0,
                uses INTEGER NOT NULL DEFAULT 0,
                expires_at INTEGER NOT NULL DEFAULT 0,
                revoked INTEGER NOT NULL DEFAULT 0,
                created_at INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )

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
    }
}
