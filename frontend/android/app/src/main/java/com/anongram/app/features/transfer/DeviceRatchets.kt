package com.anongram.app.features.transfer

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import com.anongram.app.core.crypto.NativeCryptoBridge
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.features.auth.data.crypto.KeyGenerator
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** No process-global session keys. State belongs to the unlocked account database. */
internal object DeviceRatchets {
    private val random = SecureRandom()
    private val empty = ByteArray(0)
    private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
    private fun hex(bytes: ByteArray) = KeyGenerator.bytesToHex(bytes).lowercase()
    private fun sessionKey(me: RelayWsSyncClient.Credentials, peer: String, device: String, vk: ByteArray) =
        "${me.publicId}|${me.deviceId}|$peer|$device|${hex(vk)}"

    private fun database(me: RelayWsSyncClient.Credentials): SupportSQLiteDatabase? {
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return null
        if (AnonGramEncryptedDb.normalizeScope(me.publicId) != AnonGramEncryptedDb.activeAccountScope ||
            db !== AnonGramEncryptedDb.getDbOrNull()) return null
        db.execSQL("CREATE TABLE IF NOT EXISTS dr_sessions_v1 (pair TEXT,sid TEXT,state BLOB NOT NULL,PRIMARY KEY(pair,sid))")
        db.execSQL("CREATE TABLE IF NOT EXISTS dr_inbox_v1 (packet TEXT PRIMARY KEY, body BLOB NOT NULL)")
        return db
    }

    // Concurrent first sends may establish two sessions. Both peers choose the same one for replies.
    private fun read(db: SupportSQLiteDatabase, pair: String, sid: String? = null): ByteArray =
        db.query("SELECT state FROM dr_sessions_v1 WHERE pair=? " +
            (if (sid == null) "ORDER BY sid LIMIT 1" else "AND sid=?"),
            if (sid == null) arrayOf(pair) else arrayOf(pair, sid)
        ).use { if (it.moveToFirst()) it.getBlob(0) else empty }

    private fun step(db: SupportSQLiteDatabase, pair: String, sending: Boolean, state: ByteArray,
                     kem: ByteArray, identity: ByteArray, aad: ByteArray, input: ByteArray): ByteArray? {
        val result = NativeCryptoBridge.ratchet(sending, state, kem, identity, aad, input) ?: return null
        try {
            val size = ByteBuffer.wrap(result).int
            if (size !in 32..20000 || size + 4 >= result.size) return null
            val snapshot = result.copyOfRange(4, 4 + size)
            try {
                db.execSQL("INSERT OR REPLACE INTO dr_sessions_v1(pair,sid,state) VALUES(?,?,?)",
                    arrayOf(pair, hex(snapshot.copyOfRange(0, 32)), snapshot))
            } finally { snapshot.fill(0) }
            return result.copyOfRange(4 + size, result.size)
        } finally { result.fill(0) }
    }

    internal fun crypt(mode: Int, key: ByteArray, iv: ByteArray, aad: ByteArray, bytes: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(mode, SecretKeySpec(key,"AES"), GCMParameterSpec(128, iv))
        cipher.updateAAD(aad)
        return cipher.doFinal(bytes)
    }

    internal fun binding(from: String, source: String, to: String, target: String, digest: ByteArray) =
        "anongram/device-wrap/v1|$from|$source|$to|$target|".toByteArray() + digest

    fun seal(me: RelayWsSyncClient.Credentials, seed: ByteArray, peer: String, plaintext: ByteArray,
             aad: ByteArray, targets: List<Pair<String,ByteArray>>,
             lookup: (String, ByteArray) -> ByteArray?): MultiDeviceWsCipher.SealedEnvelope? = runCatching {
        val db = database(me) ?: return null
        if (targets.isEmpty() || targets.distinctBy { it.first }.size != targets.size) return null
        // Never hold a SQLite write lock across a directory request.
        val prekeys = targets.associate { (id,vk) ->
            val old = read(db,sessionKey(me,peer,id,vk))
            val fresh = old.isEmpty()
            old.fill(0)
            id to if (fresh) (lookup(id,vk) ?: return null) else empty
        }
        val cek = ByteArray(32).also(random::nextBytes)
        try {
            val iv = ByteArray(12).also(random::nextBytes)
            val payload = iv + crypt(Cipher.ENCRYPT_MODE,cek,iv,aad,plaintext)
            val digest = hash(payload)
            db.beginTransaction()
            try {
                val wraps = targets.map { (id,vk) ->
                    val pair = sessionKey(me,peer,id,vk)
                    val state = read(db,pair)
                    val packet = try {
                        step(db,pair,true,state,prekeys.getValue(id),seed,
                            binding(me.publicId,me.deviceId,peer,id,digest),cek)
                    } finally { state.fill(0) } ?: return null
                    MultiDeviceWsCipher.DeviceWrap(id,Base64.getEncoder().encodeToString(packet))
                }
                val frame = MultiDeviceWsCipher.SealedEnvelope(Base64.getEncoder().encodeToString(payload),wraps)
                db.setTransactionSuccessful()
                frame
            } finally { db.endTransaction() }
        } finally { cek.fill(0) }
    }.getOrNull()

    data class Received(val body: ByteArray,val receipt: String,val db: SupportSQLiteDatabase) {
        fun applied() = db.execSQL("DELETE FROM dr_inbox_v1 WHERE packet=?",arrayOf(receipt))
    }

    fun open(context: Context, me: RelayWsSyncClient.Credentials, peer: String, device: String,
             vk: ByteArray, wrap: String, ciphertext: String, aad: ByteArray): Received? = runCatching {
        if (wrap.length !in 100..2800) return null
        val packet = Base64.getDecoder().decode(wrap)
        if (packet.size !in 100..2048 || !packet.copyOfRange(0,3).contentEquals("DR1".toByteArray())) return null
        val payload = Base64.getDecoder().decode(ciphertext)
        if (payload.size < 28) return null
        val sid = hex(packet.copyOfRange(3,35))
        val db = database(me) ?: return null
        val pair = sessionKey(me,peer,device,vk)
        val bound = binding(peer,device,me.publicId,me.deviceId,hash(payload))
        val receipt = hex(hash(bound + packet))
        db.beginTransaction()
        try {
            db.query("SELECT body FROM dr_inbox_v1 WHERE packet=?",arrayOf(receipt)).use {
                if (it.moveToFirst()) return Received(it.getBlob(0),receipt,db)
            }
            val state = read(db,pair,sid)
            val cek = try {
                if (state.isNotEmpty()) step(db,pair,false,state,empty,vk,bound,packet)
                else {
                    val vault = KeystoreVault(context)
                    fun bootstrap(keys: Pair<ByteArray,ByteArray>?): ByteArray? {
                        val sk = keys?.second ?: return null
                        return try { step(db,pair,false,state,sk,vk,bound,packet) } finally { sk.fill(0) }
                    }
                    bootstrap(vault.getOrCreateHybridKemKeypair()) ?: bootstrap(vault.previousKemKeypair())
                }
            } finally { state.fill(0) } ?: return null
            val body = try {
                crypt(Cipher.DECRYPT_MODE,cek,payload.copyOfRange(0,12),aad,payload.copyOfRange(12,payload.size))
            } finally { cek.fill(0) }
            // If Android kills the process before delivery, retry without reusing a ratchet key.
            db.execSQL("INSERT INTO dr_inbox_v1(packet,body) VALUES(?,?)",arrayOf(receipt,body))
            db.setTransactionSuccessful()
            Received(body,receipt,db)
        } finally { db.endTransaction() }
    }.getOrNull()
}
