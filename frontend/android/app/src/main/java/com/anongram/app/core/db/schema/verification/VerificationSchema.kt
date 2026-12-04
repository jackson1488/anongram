package com.anongram.app.core.db.schema.verification

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.core.db.DbSchemaModule

/**
 * Модульная схема БД для хранения статусов проверки сквозного шифрования (E2EE Key Verification).
 */
object VerificationSchema : DbSchemaModule {
    override val moduleId: String = "verification"

    override fun onCreate(db: SupportSQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS key_verifications (
                peer_public_id TEXT PRIMARY KEY NOT NULL,
                verified_master_vk TEXT NOT NULL,
                safety_number_60 TEXT NOT NULL,
                server_proof_hash TEXT NOT NULL DEFAULT '',
                auto_verified_at INTEGER NOT NULL DEFAULT 0,
                qr_verified_at INTEGER NOT NULL DEFAULT 0,
                key_version INTEGER NOT NULL DEFAULT 1,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {
        onCreate(db)
    }
}

data class KeyVerificationRecord(
    val peerPublicId: String,
    val verifiedMasterVk: String,
    val safetyNumber60: String,
    val serverProofHash: String,
    val autoVerifiedAt: Long,
    val qrVerifiedAt: Long,
    val keyVersion: Int,
    val updatedAt: Long
)

object VerificationDbDao {

    fun getRecord(peerPublicId: String): KeyVerificationRecord? {
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return null
        val key = peerPublicId.trim().lowercase().removePrefix("dm_")
        if (key.isBlank()) return null
        return runCatching {
            db.query(
                "SELECT peer_public_id, verified_master_vk, safety_number_60, server_proof_hash, " +
                    "auto_verified_at, qr_verified_at, key_version, updated_at " +
                    "FROM key_verifications WHERE peer_public_id = ? LIMIT 1",
                arrayOf(key)
            ).use { c ->
                if (!c.moveToFirst()) return@use null
                KeyVerificationRecord(
                    peerPublicId = c.getString(0),
                    verifiedMasterVk = c.getString(1),
                    safetyNumber60 = c.getString(2),
                    serverProofHash = c.getString(3),
                    autoVerifiedAt = c.getLong(4),
                    qrVerifiedAt = c.getLong(5),
                    keyVersion = c.getInt(6),
                    updatedAt = c.getLong(7)
                )
            }
        }.getOrNull()
    }

    fun upsertRecord(record: KeyVerificationRecord) {
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return
        val key = record.peerPublicId.trim().lowercase().removePrefix("dm_")
        if (key.isBlank()) return
        runCatching {
            val cv = ContentValues().apply {
                put("peer_public_id", key)
                put("verified_master_vk", record.verifiedMasterVk.trim().lowercase())
                put("safety_number_60", record.safetyNumber60.filter { it.isDigit() })
                put("server_proof_hash", record.serverProofHash)
                put("auto_verified_at", record.autoVerifiedAt)
                put("qr_verified_at", record.qrVerifiedAt)
                put("key_version", record.keyVersion)
                put("updated_at", record.updatedAt)
            }
            db.insert("key_verifications", SQLiteDatabase.CONFLICT_REPLACE, cv)
        }
    }
}
