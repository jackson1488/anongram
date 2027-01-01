package com.anongram.app.features.push.wake

import com.anongram.app.core.crypto.NativeCryptoBridge
import com.anongram.app.features.auth.data.crypto.KeyGenerator
import com.anongram.app.features.transfer.MultiDeviceWsCipher
import org.json.JSONObject
import java.util.Base64

/** The relay sees only the sealed payload, including when it forwards it as FCM data. */
internal object FcmPreviewEnvelope {
    private const val MAX_WIRE_BYTES = 3600
    private const val MAX_TEXT_BYTES = 420
    private val accountId = Regex("[0-9a-f]{32,128}")
    internal val deviceId = Regex("[0-9a-f]{32}")
    private val messageId = Regex("[0-9a-f-]{36}")
    private val signingKey = Regex("[0-9a-fA-F]{64}")

    data class Excerpt(
        val sender: String,
        val device: String,
        val message: String,
        val sent: Long,
        val text: String
    ) {
        internal fun transcript(recipient: String, target: String): ByteArray =
            "anongram/notification-preview-signature/v2|$sender|$device|$recipient|$target|$message|$sent|$text"
                .toByteArray()
    }

    private fun binding(recipient: String, target: String) =
        "anongram/notification-preview/v2|$recipient|$target".toByteArray()

    fun seal(excerpt: Excerpt, recipient: String, target: String, publicKey: ByteArray, seed: ByteArray): String? {
        val text = StringBuilder()
        var length = 0
        var offset = 0
        while (offset < excerpt.text.length) {
            val point = excerpt.text.codePointAt(offset)
            val scalar = String(Character.toChars(point))
            length += scalar.toByteArray().size
            if (length > MAX_TEXT_BYTES) break
            text.append(scalar)
            offset += Character.charCount(point)
        }
        val shortened = excerpt.copy(text = text.toString())
        val signature = NativeCryptoBridge.signGroupDevice(seed, shortened.transcript(recipient, target))
            ?: return null
        val payload = JSONObject()
            .put("sender", shortened.sender).put("device", shortened.device)
            .put("message", shortened.message).put("sent", shortened.sent)
            .put("text", shortened.text).put("sig", Base64.getEncoder().encodeToString(signature))
            .toString().toByteArray()
        return try {
            val sealed = MultiDeviceWsCipher.sealForHybridTargets(
                payload, binding(recipient, target), listOf(target to publicKey)
            ) ?: return null
            "v2|${sealed.ciphertextB64}|${sealed.wraps.single().wrappedCekB64}"
                .takeIf { it.length <= MAX_WIRE_BYTES }
        } finally {
            payload.fill(0)
        }
    }

    class Opened internal constructor(val excerpt: Excerpt, private val signature: ByteArray) {
        fun verify(recipient: String, target: String, key: String): Boolean =
            key.matches(signingKey) && NativeCryptoBridge.verifyGroupDevice(
                KeyGenerator.hexToBytes(key), excerpt.transcript(recipient, target), signature
            )
    }

    fun open(payload: String, recipient: String, target: String, publicKey: ByteArray, secret: ByteArray): Opened? {
        if (payload.length > MAX_WIRE_BYTES || !payload.startsWith("v2|")) return null
        val parts = payload.split('|', limit = 3)
        if (parts.size != 3) return null
        val plain = MultiDeviceWsCipher.openWithHybridSecret(
            target, secret, publicKey, parts[2], parts[1], binding(recipient, target)
        ) ?: return null
        return try {
            val data = JSONObject(plain.toString(Charsets.UTF_8))
            val excerpt = Excerpt(
                data.getString("sender"), data.getString("device"), data.getString("message"),
                data.getLong("sent"), data.getString("text")
            )
            val age = System.currentTimeMillis() / 1000 - excerpt.sent
            val signature = Base64.getDecoder().decode(data.getString("sig"))
            if (!excerpt.sender.matches(accountId) || excerpt.sender == recipient || !excerpt.device.matches(deviceId) ||
                !excerpt.message.matches(messageId) || excerpt.text.isBlank() || excerpt.text.toByteArray().size > MAX_TEXT_BYTES ||
                age !in -120L..900L || signature.size != 64) null else Opened(excerpt, signature)
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: org.json.JSONException) {
            null
        } finally {
            plain.fill(0)
        }
    }
}
