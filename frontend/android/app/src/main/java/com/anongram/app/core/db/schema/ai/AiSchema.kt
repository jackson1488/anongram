package com.anongram.app.core.db.schema.ai

import androidx.sqlite.db.SupportSQLiteDatabase
import com.anongram.app.core.db.DbSchemaModule

/**
 * Закрытая модульная схема БД для ИИ-подсистемы внутри зашифрованной `anongram.db` (SQLCipher):
 * - `ai_chats`: локальные сессии ИИ-чатов;
 * - `ai_messages`: сообщения и размышления (`thinking`);
 * - `ai_providers`: облачные провайдеры с дополнительно зашифрованными API-ключами (`api_key_enc`);
 * - `ai_settings`: локальные настройки движка и активной модели.
 */
object AiSchema : DbSchemaModule {
    override val moduleId: String = "ai"

    override fun onCreate(db: SupportSQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS ai_chats (
                chat_id TEXT PRIMARY KEY NOT NULL,
                title TEXT NOT NULL DEFAULT '',
                is_pinned INTEGER NOT NULL DEFAULT 0,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS ai_messages (
                message_id TEXT PRIMARY KEY NOT NULL,
                chat_id TEXT NOT NULL,
                role TEXT NOT NULL,
                content TEXT NOT NULL DEFAULT '',
                thinking TEXT NOT NULL DEFAULT '',
                thinking_duration_sec REAL NOT NULL DEFAULT 0.0,
                created_at INTEGER NOT NULL,
                attachments_json TEXT NOT NULL DEFAULT '[]',
                meta_json TEXT NOT NULL DEFAULT '{}'
            )
            """.trimIndent()
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_ai_messages_chat ON ai_messages (chat_id, created_at ASC)"
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS ai_providers (
                provider_id TEXT PRIMARY KEY NOT NULL,
                name TEXT NOT NULL,
                base_url TEXT NOT NULL,
                api_key_enc TEXT NOT NULL DEFAULT '',
                models_json TEXT NOT NULL DEFAULT '[]',
                is_preset INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS ai_settings (
                key TEXT PRIMARY KEY NOT NULL,
                value TEXT NOT NULL,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
    }
}
