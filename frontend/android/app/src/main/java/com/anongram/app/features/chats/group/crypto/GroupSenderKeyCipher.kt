package com.anongram.app.features.chats.group.crypto

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.util.Base64
import com.anongram.app.core.db.AnonGramEncryptedDb
import org.json.JSONObject
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Постквантовый Epoch Sender Keys шифр для групп (21+ участников).
 *
 * Каждое сообщение продвигает цепочку (HMAC-SHA256) вперёд на 1 шаг и шифруется AES-256-GCM.
 * Распределение начального ключа эпохи (SenderKeyDistribution) идёт через гибридный PQC v2 транспорт.
 */
object GroupSenderKeyCipher {

    private const val GCM_TAG_BITS = 128
    private const val GCM_IV_BYTES = 12
    private val rng = SecureRandom()

    data class SenderChainState(
        val groupId: String,
        val senderId: String,
        val epoch: Int,
        val chainKey: ByteArray,
        val counter: Int
    )

    data class SealedSenderKeyMessage(
        val epoch: Int,
        val counter: Int,
        val ciphertextB64: String
    )

    fun getOrCreateOwnChain(groupId: String, ownPublicId: String, epoch: Int): SenderChainState {
        loadChain(groupId, ownPublicId, epoch)?.let { return it }
        val freshKey = ByteArray(32).also { rng.nextBytes(it) }
        val state = SenderChainState(groupId, ownPublicId, epoch, freshKey, 0)
        saveChain(state)
        return state
    }

    fun loadChain(groupId: String, senderId: String, epoch: Int): SenderChainState? {
        val db = com.anongram.app.core.db.AnonGramGroupsDb.getDbOrNull() ?: return null
        return runCatching {
            db.query(
                "SELECT chain_key_b64, counter FROM group_sender_keys WHERE group_id = ? AND sender_id = ? AND epoch = ? LIMIT 1",
                arrayOf(groupId, senderId, epoch.toString())
            ).use { c ->
                if (!c.moveToFirst()) return@use null
                val keyBytes = Base64.decode(c.getString(0), Base64.NO_WRAP)
                if (keyBytes.size != 32) return@use null
                SenderChainState(groupId, senderId, epoch, keyBytes, c.getInt(1))
            }
        }.getOrNull()
    }

    fun saveChain(state: SenderChainState) {
        val db = com.anongram.app.core.db.AnonGramGroupsDb.getDbOrNull() ?: return
        val cv = ContentValues().apply {
            put("group_id", state.groupId)
            put("sender_id", state.senderId)
            put("epoch", state.epoch)
            put("chain_key_b64", Base64.encodeToString(state.chainKey, Base64.NO_WRAP))
            put("counter", state.counter)
            put("updated_at", System.currentTimeMillis())
        }
        runCatching {
            db.insert("group_sender_keys", SQLiteDatabase.CONFLICT_REPLACE, cv)
        }
    }

    fun buildDistributionJson(state: SenderChainState): String {
        return JSONObject().apply {
            put("kind", "sender_key_dist")
            put("groupId", state.groupId)
            put("senderId", state.senderId)
            put("epoch", state.epoch)
            put("chainKeyB64", Base64.encodeToString(state.chainKey, Base64.NO_WRAP))
            put("counter", state.counter)
        }.toString()
    }

    fun acceptDistributionJson(jsonText: String): Boolean {
        val obj = runCatching { JSONObject(jsonText) }.getOrNull() ?: return false
        if (obj.optString("kind") != "sender_key_dist") return false
        val groupId = obj.optString("groupId")
        val senderId = obj.optString("senderId")
        val epoch = obj.optInt("epoch", 0)
        val keyB64 = obj.optString("chainKeyB64")
        val counter = obj.optInt("counter", 0)
        if (groupId.isBlank() || senderId.isBlank() || epoch <= 0 || keyB64.isBlank()) return false
        val key = runCatching { Base64.decode(keyB64, Base64.NO_WRAP) }.getOrNull() ?: return false
        if (key.size != 32) return false
        saveChain(SenderChainState(groupId, senderId, epoch, key, counter))
        return true
    }

    fun encryptWithOwnChain(
        groupId: String,
        ownPublicId: String,
        epoch: Int,
        plaintext: ByteArray
    ): SealedSenderKeyMessage? {
        val current = getOrCreateOwnChain(groupId, ownPublicId, epoch)
        val (msgKey, nextChain) = ratchetStep(current.chainKey)
        val iv = ByteArray(GCM_IV_BYTES).also { rng.nextBytes(it) }
        val aad = "ag-sk:$groupId:$ownPublicId:$epoch:${current.counter}".toByteArray(Charsets.UTF_8)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(msgKey, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(aad)
        val ct = cipher.doFinal(plaintext)
        val packed = ByteArray(4 + iv.size + ct.size)
        val c = current.counter
        packed[0] = ((c ushr 24) and 0xFF).toByte()
        packed[1] = ((c ushr 16) and 0xFF).toByte()
        packed[2] = ((c ushr 8) and 0xFF).toByte()
        packed[3] = (c and 0xFF).toByte()
        System.arraycopy(iv, 0, packed, 4, iv.size)
        System.arraycopy(ct, 0, packed, 4 + iv.size, ct.size)

        saveChain(current.copy(chainKey = nextChain, counter = current.counter + 1))
        return SealedSenderKeyMessage(epoch, c, Base64.encodeToString(packed, Base64.NO_WRAP))
    }

    fun decryptFromSender(
        groupId: String,
        senderId: String,
        epoch: Int,
        ciphertextB64: String
    ): ByteArray? {
        val packed = runCatching { Base64.decode(ciphertextB64, Base64.NO_WRAP) }.getOrNull() ?: return null
        if (packed.size <= 4 + GCM_IV_BYTES) return null
        val targetCounter = ((packed[0].toInt() and 0xFF) shl 24) or
            ((packed[1].toInt() and 0xFF) shl 16) or
            ((packed[2].toInt() and 0xFF) shl 8) or
            (packed[3].toInt() and 0xFF)

        var state = loadChain(groupId, senderId, epoch) ?: return null
        if (targetCounter < state.counter || targetCounter - state.counter > 512) return null

        var chain = state.chainKey
        var idx = state.counter
        var msgKey = ByteArray(32)
        while (idx <= targetCounter) {
            val (mk, next) = ratchetStep(chain)
            msgKey = mk
            chain = next
            idx++
        }

        val iv = packed.copyOfRange(4, 4 + GCM_IV_BYTES)
        val ct = packed.copyOfRange(4 + GCM_IV_BYTES, packed.size)
        val aad = "ag-sk:$groupId:$senderId:$epoch:$targetCounter".toByteArray(Charsets.UTF_8)
        val pt = runCatching {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(msgKey, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(aad)
            cipher.doFinal(ct)
        }.getOrNull() ?: return null

        saveChain(state.copy(chainKey = chain, counter = targetCounter + 1))
        return pt
    }

    private fun ratchetStep(chainKey: ByteArray): Pair<ByteArray, ByteArray> {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(chainKey, "HmacSHA256"))
        val msgKey = mac.doFinal("AnonGramSenderMsgKey".toByteArray(Charsets.UTF_8))
        mac.init(SecretKeySpec(chainKey, "HmacSHA256"))
        val nextChain = mac.doFinal("AnonGramSenderChainKey".toByteArray(Charsets.UTF_8))
        return msgKey to nextChain
    }
}
