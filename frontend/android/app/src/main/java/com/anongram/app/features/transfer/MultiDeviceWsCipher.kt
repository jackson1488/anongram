package com.anongram.app.features.transfer

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Многоадресное E2EE-шифрование (`1x AES-256-GCM payload + Nx X25519-wrapped CEK`)
 * для синхронизации между активными устройствами одного аккаунта по WebSocket.
 */
internal object MultiDeviceWsCipher {

    private const val GCM_IV_LEN = 12
    private const val GCM_TAG_BITS = 128
    private const val KEY_LEN = 32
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
     * Зашифровывает [plaintext] один раз случайным 32-байтным CEK и оборачивает CEK
     * отдельно для каждого `(targetDeviceId, recipientEd25519Pub32)`.
     */
    fun sealForDevices(
        plaintext: ByteArray,
        aad: ByteArray,
        targets: List<Pair<String, ByteArray>>
    ): SealedEnvelope? {
        if (targets.isEmpty()) return null
        val cek = ByteArray(KEY_LEN).also { secureRandom.nextBytes(it) }
        val payloadIv = ByteArray(GCM_IV_LEN).also { secureRandom.nextBytes(it) }
        val ephSk = Ed25519ToX25519.generateEphemeralX25519PrivateKey()

        return try {
            val payloadCt = aesGcmEncrypt(cek, payloadIv, plaintext, aad)
            val payloadBlob = ByteArray(GCM_IV_LEN + payloadCt.size).apply {
                System.arraycopy(payloadIv, 0, this, 0, GCM_IV_LEN)
                System.arraycopy(payloadCt, 0, this, GCM_IV_LEN, payloadCt.size)
            }
            val ephPk = Ed25519ToX25519.x25519PublicKeyFromPrivate(ephSk)
            val wraps = ArrayList<DeviceWrap>(targets.size)

            for ((rawDeviceId, edPubBytes) in targets) {
                val deviceId = rawDeviceId.trim().lowercase()
                val peerX25519Pk = Ed25519ToX25519.ed25519PublicKeyToX25519(edPubBytes) ?: continue
                val shared = Ed25519ToX25519.x25519SharedSecret(ephSk, peerX25519Pk) ?: continue
                val kek = deriveWrapKek(shared, ephPk, peerX25519Pk, deviceId)
                val wrapIv = ByteArray(GCM_IV_LEN).also { secureRandom.nextBytes(it) }
                val wrapAad = ("wrap|$deviceId").toByteArray(StandardCharsets.UTF_8)
                val wrappedCt = aesGcmEncrypt(kek, wrapIv, cek, wrapAad)

                val wrappedBlob = ByteArray(KEY_LEN + GCM_IV_LEN + wrappedCt.size).apply {
                    System.arraycopy(ephPk, 0, this, 0, KEY_LEN)
                    System.arraycopy(wrapIv, 0, this, KEY_LEN, GCM_IV_LEN)
                    System.arraycopy(wrappedCt, 0, this, KEY_LEN + GCM_IV_LEN, wrappedCt.size)
                }
                shared.fill(0)
                kek.fill(0)

                wraps += DeviceWrap(
                    targetDeviceId = deviceId,
                    wrappedCekB64 = Base64.getEncoder().encodeToString(wrappedBlob)
                )
            }
            if (wraps.isEmpty()) return null

            SealedEnvelope(
                ciphertextB64 = Base64.getEncoder().encodeToString(payloadBlob),
                wraps = wraps
            )
        } finally {
            cek.fill(0)
            ephSk.fill(0)
        }
    }

    /**
     * Расшифровывает входящий `envelope`, адресованный текущему устройству [myDeviceId].
     */
    fun openForDevice(
        myDeviceId: String,
        myEd25519Seed32: ByteArray,
        wrappedCekB64: String,
        ciphertextB64: String,
        aad: ByteArray
    ): ByteArray? {
        if (myEd25519Seed32.size != KEY_LEN) return null
        val deviceId = myDeviceId.trim().lowercase()
        val wrappedBlob = runCatching { Base64.getDecoder().decode(wrappedCekB64) }.getOrNull() ?: return null
        val payloadBlob = runCatching { Base64.getDecoder().decode(ciphertextB64) }.getOrNull() ?: return null
        if (wrappedBlob.size <= KEY_LEN + GCM_IV_LEN + 16 || payloadBlob.size <= GCM_IV_LEN + 16) {
            return null
        }

        val ephPk = wrappedBlob.copyOfRange(0, KEY_LEN)
        val wrapIv = wrappedBlob.copyOfRange(KEY_LEN, KEY_LEN + GCM_IV_LEN)
        val wrappedCt = wrappedBlob.copyOfRange(KEY_LEN + GCM_IV_LEN, wrappedBlob.size)

        val myX25519Sk = Ed25519ToX25519.ed25519SeedToX25519PrivateKey(myEd25519Seed32)
        val myX25519Pk = Ed25519ToX25519.x25519PublicKeyFromPrivate(myX25519Sk)
        val shared = Ed25519ToX25519.x25519SharedSecret(myX25519Sk, ephPk) ?: run {
            myX25519Sk.fill(0)
            return null
        }
        val kek = deriveWrapKek(shared, ephPk, myX25519Pk, deviceId)
        myX25519Sk.fill(0)
        shared.fill(0)

        val wrapAad = ("wrap|$deviceId").toByteArray(StandardCharsets.UTF_8)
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

    private fun deriveWrapKek(
        shared: ByteArray,
        ephPk: ByteArray,
        recipientPk: ByteArray,
        targetDeviceId: String
    ): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        md.update("anongram/md-wrap/v1|".toByteArray(StandardCharsets.UTF_8))
        md.update(shared)
        md.update(ephPk)
        md.update(recipientPk)
        md.update(targetDeviceId.toByteArray(StandardCharsets.UTF_8))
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
