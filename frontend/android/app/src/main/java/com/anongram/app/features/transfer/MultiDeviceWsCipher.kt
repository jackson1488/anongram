package com.anongram.app.features.transfer

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Group payloads and sender-key distribution. Direct and sibling wraps use DeviceRatchets. */
internal object MultiDeviceWsCipher {

    private const val GCM_IV_LEN = 12
    private const val GCM_TAG_BITS = 128
    private const val KEY_LEN = 32
    private val V2_MAGIC = byteArrayOf('V'.code.toByte(), '2'.code.toByte())
    private val secureRandom = SecureRandom()

    data class DeviceWrap(
        val targetDeviceId: String,
        val wrappedCekB64: String
    )

    data class SealedEnvelope(
        val ciphertextB64: String,
        val wraps: List<DeviceWrap>
    )

    /**
     * Постквантовое гибридное шифрование v2 (`X25519 + ML-KEM-1024 + AES-256-GCM`)
     * через нативное Rust-ядро [com.anongram.app.core.crypto.NativeCryptoBridge].
     * Формат wrappedBlob: `"V2"(2) || len_ct(4 big-endian) || hybrid_ct || wrapIv(12) || wrapped_cek_ct`.
     */
    fun sealForHybridTargets(
        plaintext: ByteArray,
        aad: ByteArray,
        targets: List<Pair<String, ByteArray>>
    ): SealedEnvelope? {
        if (targets.isEmpty()) return null
        val cek = ByteArray(KEY_LEN).also { secureRandom.nextBytes(it) }
        val payloadIv = ByteArray(GCM_IV_LEN).also { secureRandom.nextBytes(it) }
        return try {
            val payloadCt = aesGcmEncrypt(cek, payloadIv, plaintext, aad)
            val payloadBlob = ByteArray(GCM_IV_LEN + payloadCt.size).apply {
                System.arraycopy(payloadIv, 0, this, 0, GCM_IV_LEN)
                System.arraycopy(payloadCt, 0, this, GCM_IV_LEN, payloadCt.size)
            }
            val wraps = ArrayList<DeviceWrap>(targets.size)
            for ((rawTargetId, hybridPk) in targets) {
                if (hybridPk.size != 1600) continue
                val targetId = rawTargetId.trim().lowercase()
                val enc = com.anongram.app.core.crypto.NativeCryptoBridge.hybridKemEncapsulate(hybridPk) ?: continue
                if (enc.size <= KEY_LEN * 2) continue
                val shared = enc.copyOfRange(0, KEY_LEN)
                val hybridCt = enc.copyOfRange(KEY_LEN, enc.size)
                enc.fill(0)
                val kek = deriveWrapKekV2(shared, hybridCt, hybridPk, targetId)
                shared.fill(0)
                val wrapIv = ByteArray(GCM_IV_LEN).also { secureRandom.nextBytes(it) }
                val wrapAad = ("wrap-v2|$targetId").toByteArray(StandardCharsets.UTF_8)
                val wrappedCt = aesGcmEncrypt(kek, wrapIv, cek, wrapAad)
                kek.fill(0)

                val ctLen = hybridCt.size
                val wrappedBlob = ByteArray(2 + 4 + ctLen + GCM_IV_LEN + wrappedCt.size).apply {
                    this[0] = V2_MAGIC[0]
                    this[1] = V2_MAGIC[1]
                    this[2] = ((ctLen ushr 24) and 0xFF).toByte()
                    this[3] = ((ctLen ushr 16) and 0xFF).toByte()
                    this[4] = ((ctLen ushr 8) and 0xFF).toByte()
                    this[5] = (ctLen and 0xFF).toByte()
                    System.arraycopy(hybridCt, 0, this, 6, ctLen)
                    System.arraycopy(wrapIv, 0, this, 6 + ctLen, GCM_IV_LEN)
                    System.arraycopy(wrappedCt, 0, this, 6 + ctLen + GCM_IV_LEN, wrappedCt.size)
                }
                wraps += DeviceWrap(
                    targetDeviceId = targetId,
                    wrappedCekB64 = Base64.getEncoder().encodeToString(wrappedBlob)
                )
            }
            if (wraps.size != targets.size) return null
            SealedEnvelope(
                ciphertextB64 = Base64.getEncoder().encodeToString(payloadBlob),
                wraps = wraps
            )
        } finally {
            cek.fill(0)
        }
    }

    /**
     * Расшифровывает гибридный конверт v2 (`X25519 + ML-KEM-1024`) с помощью [hybridSkBytes].
     */
    fun openWithHybridSecret(
        targetId: String,
        hybridSkBytes: ByteArray,
        hybridPkBytes: ByteArray,
        wrappedCekB64: String,
        ciphertextB64: String,
        aad: ByteArray
    ): ByteArray? {
        if (hybridSkBytes.size <= KEY_LEN) return null
        val cleanTarget = targetId.trim().lowercase()
        val wrappedBlob = runCatching { Base64.getDecoder().decode(wrappedCekB64) }.getOrNull() ?: return null
        val payloadBlob = runCatching { Base64.getDecoder().decode(ciphertextB64) }.getOrNull() ?: return null
        if (wrappedBlob.size < 2 + 4 + KEY_LEN + GCM_IV_LEN + 16 || payloadBlob.size <= GCM_IV_LEN + 16) {
            return null
        }
        if (wrappedBlob[0] != V2_MAGIC[0] || wrappedBlob[1] != V2_MAGIC[1]) return null
        val ctLen = ((wrappedBlob[2].toInt() and 0xFF) shl 24) or
            ((wrappedBlob[3].toInt() and 0xFF) shl 16) or
            ((wrappedBlob[4].toInt() and 0xFF) shl 8) or
            (wrappedBlob[5].toInt() and 0xFF)
        if (ctLen <= KEY_LEN || wrappedBlob.size < 6 + ctLen + GCM_IV_LEN + 16) return null

        val hybridCt = wrappedBlob.copyOfRange(6, 6 + ctLen)
        val wrapIv = wrappedBlob.copyOfRange(6 + ctLen, 6 + ctLen + GCM_IV_LEN)
        val wrappedCt = wrappedBlob.copyOfRange(6 + ctLen + GCM_IV_LEN, wrappedBlob.size)

        val shared = com.anongram.app.core.crypto.NativeCryptoBridge.hybridKemDecapsulate(hybridSkBytes, hybridCt)
            ?: return null
        val kek = deriveWrapKekV2(shared, hybridCt, hybridPkBytes, cleanTarget)
        shared.fill(0)

        val wrapAad = ("wrap-v2|$cleanTarget").toByteArray(StandardCharsets.UTF_8)
        val cek = aesGcmDecrypt(kek, wrapIv, wrappedCt, wrapAad) ?: run {
            kek.fill(0)
            return null
        }
        kek.fill(0)
        return try {
            val payloadIv = payloadBlob.copyOfRange(0, GCM_IV_LEN)
            val payloadCt = payloadBlob.copyOfRange(GCM_IV_LEN, payloadBlob.size)
            aesGcmDecrypt(cek, payloadIv, payloadCt, aad)
        } finally {
            cek.fill(0)
        }
    }

    private fun deriveWrapKekV2(
        shared: ByteArray,
        hybridCt: ByteArray,
        recipientPk: ByteArray,
        targetId: String
    ): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        md.update("anongram/md-wrap/v2-pqc|".toByteArray(StandardCharsets.UTF_8))
        md.update(shared)
        md.update(hybridCt)
        md.update(recipientPk)
        md.update(targetId.toByteArray(StandardCharsets.UTF_8))
        return md.digest()
    }

    private fun aesGcmEncrypt(
        key: ByteArray,
        iv: ByteArray,
        plain: ByteArray,
        aad: ByteArray
    ): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
        if (aad.isNotEmpty()) cipher.updateAAD(aad)
        return cipher.doFinal(plain)
    }

    private fun aesGcmDecrypt(
        key: ByteArray,
        iv: ByteArray,
        ciphertext: ByteArray,
        aad: ByteArray
    ): ByteArray? = runCatching {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
        if (aad.isNotEmpty()) cipher.updateAAD(aad)
        cipher.doFinal(ciphertext)
    }.getOrNull()
}
