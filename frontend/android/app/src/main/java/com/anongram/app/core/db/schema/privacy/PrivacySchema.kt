package com.anongram.app.core.db.schema.privacy

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.core.db.DbSchemaModule

/**
 * Модульная схема БД для Zero-Knowledge правил конфиденциальности и списков исключений.
 * Хранится строго локально в зашифрованной базе `anongram.db` — сервер не знает контактов и исключений.
 */
object PrivacySchema : DbSchemaModule {
    override val moduleId: String = "privacy"

    override fun onCreate(db: SupportSQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS privacy_rules (
                rule_key TEXT PRIMARY KEY NOT NULL,
                audience TEXT NOT NULL,
                extra_json TEXT NOT NULL DEFAULT '{}',
                updated_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS privacy_exceptions (
                rule_key TEXT NOT NULL,
                peer_id TEXT NOT NULL,
                mode TEXT NOT NULL,
                updated_at INTEGER NOT NULL,
                PRIMARY KEY (rule_key, peer_id)
            )
            """.trimIndent()
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_privacy_exceptions_rule ON privacy_exceptions(rule_key, mode)"
        )
    }

    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {
        onCreate(db)
    }
}

data class PrivacyRuleRow(
    val ruleKey: String,
    val audience: String,
    val extraJson: String,
    val updatedAt: Long
)

data class PrivacyExceptionRow(
    val ruleKey: String,
    val peerId: String,
    val mode: String // "ALLOW" | "DENY"
)

object PrivacyDbDao {

    fun loadAllRules(): Map<String, PrivacyRuleRow> {
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return emptyMap()
        val out = LinkedHashMap<String, PrivacyRuleRow>()
        runCatching {
            db.query(
                "SELECT rule_key, audience, extra_json, updated_at FROM privacy_rules",
                emptyArray()
            ).use { c ->
                while (c.moveToNext()) {
                    val row = PrivacyRuleRow(
                        ruleKey = c.getString(0),
                        audience = c.getString(1),
                        extraJson = c.getString(2),
                        updatedAt = c.getLong(3)
                    )
                    out[row.ruleKey] = row
                }
            }
        }
        return out
    }

    fun upsertRule(ruleKey: String, audience: String, extraJson: String = "{}") {
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return
        runCatching {
            val cv = ContentValues().apply {
                put("rule_key", ruleKey)
                put("audience", audience)
                put("extra_json", extraJson)
                put("updated_at", System.currentTimeMillis())
            }
            db.insert("privacy_rules", SQLiteDatabase.CONFLICT_REPLACE, cv)
        }
    }

    fun loadAllExceptions(): List<PrivacyExceptionRow> {
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return emptyList()
        val out = ArrayList<PrivacyExceptionRow>()
        runCatching {
            db.query(
                "SELECT rule_key, peer_id, mode FROM privacy_exceptions",
                emptyArray()
            ).use { c ->
                while (c.moveToNext()) {
                    out += PrivacyExceptionRow(
                        ruleKey = c.getString(0),
                        peerId = c.getString(1),
                        mode = c.getString(2)
                    )
                }
            }
        }
        return out
    }

    fun replaceExceptionsForRule(ruleKey: String, allowIds: Set<String>, denyIds: Set<String>) {
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return
        runCatching {
            val now = System.currentTimeMillis()
            db.beginTransaction()
            try {
                db.delete("privacy_exceptions", "rule_key = ?", arrayOf(ruleKey))
                allowIds.forEach { pid ->
                    val cv = ContentValues().apply {
                        put("rule_key", ruleKey)
                        put("peer_id", pid.trim().lowercase())
                        put("mode", "ALLOW")
                        put("updated_at", now)
                    }
                    db.insert("privacy_exceptions", SQLiteDatabase.CONFLICT_REPLACE, cv)
                }
                denyIds.forEach { pid ->
                    val cv = ContentValues().apply {
                        put("rule_key", ruleKey)
                        put("peer_id", pid.trim().lowercase())
                        put("mode", "DENY")
                        put("updated_at", now)
                    }
                    db.insert("privacy_exceptions", SQLiteDatabase.CONFLICT_REPLACE, cv)
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
    }
}
