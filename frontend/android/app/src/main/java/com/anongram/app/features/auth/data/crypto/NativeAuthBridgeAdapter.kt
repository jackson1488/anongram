package com.anongram.app.features.auth.data.crypto

import com.anongram.app.core.crypto.NativeCryptoBridge
import java.nio.charset.StandardCharsets

/**
 * Прямой и безопасный адаптер к нативному Rust-ядру [NativeCryptoBridge].
 * В JVM unit-тестах (где libanongram_ffi.so не загружена) возвращает `null`,
 * позволяя тестировать детерминированный JVM-фолбэк.
 */
internal object NativeAuthBridgeAdapter {

    fun isReady(): Boolean = runCatching { NativeCryptoBridge.isEngineReady }.getOrDefault(false)

    fun generateSeed24(languageCode: String = "en"): List<String>? {
        if (!isReady()) return null
        val raw = runCatching { NativeCryptoBridge.generateSeed24(languageCode) }.getOrNull() ?: return null
        val words = raw.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        return words.takeIf { it.size == 24 }
    }

    fun deriveIdentity24Json(phraseText: String, passphrase: String = ""): String? {
        if (!isReady()) return null
        return runCatching { NativeCryptoBridge.deriveIdentity24Json(phraseText, passphrase) }.getOrNull()
    }

    fun buildSignedPassport(
        phraseText: String,
        version: Long,
        devicesJson: String,
        profilePlain: ByteArray,
        passphrase: String = ""
    ): ByteArray? {
        if (!isReady()) return null
        return runCatching {
            NativeCryptoBridge.buildSignedPassport(
                phrase = phraseText,
                passphrase = passphrase,
                version = version,
                devicesJson = devicesJson,
                profilePlain = profilePlain
            )
        }.getOrNull()
    }

    fun signChallengeJson(phraseText: String, message: ByteArray, passphrase: String = ""): String? {
        if (!isReady()) return null
        return runCatching { NativeCryptoBridge.signChallengeJson(phraseText, passphrase, message) }.getOrNull()
    }

    fun signChallengeJson(phraseText: String, messageUtf8: String): String? =
        signChallengeJson(phraseText, messageUtf8.toByteArray(StandardCharsets.UTF_8))

    fun signWithDeviceSeedHex(deviceSeedHex: String, message: ByteArray): String? {
        if (!isReady()) return null
        return runCatching { NativeCryptoBridge.signWithDeviceSeedHex(deviceSeedHex, message) }.getOrNull()
    }

    fun generateLinkKemKeypairJson(): String? {
        if (!isReady()) return null
        return runCatching { NativeCryptoBridge.generateLinkKemKeypairJson() }.getOrNull()
    }

    fun sealTransferArchive(ephemeralPkB64: String, plainBytes: ByteArray): ByteArray? {
        if (!isReady()) return null
        return runCatching { NativeCryptoBridge.sealTransferArchive(ephemeralPkB64, plainBytes) }.getOrNull()
    }

    fun openTransferArchive(ephemeralSkB64: String, sealedBytes: ByteArray): ByteArray? {
        if (!isReady()) return null
        return runCatching { NativeCryptoBridge.openTransferArchive(ephemeralSkB64, sealedBytes) }.getOrNull()
    }

    fun rotateServerEndpoint(
        endpoint: String,
        version: Long,
        signature: ByteArray,
        verifyingKey: ByteArray
    ): Boolean {
        if (!isReady()) return false
        val m = runCatching {
            NativeCryptoBridge::class.java.getMethod(
                "rotateServerEndpoint",
                String::class.java,
                Long::class.javaPrimitiveType,
                ByteArray::class.java,
                ByteArray::class.java
            )
        }.getOrNull() ?: return false
        return runCatching {
            (m.invoke(NativeCryptoBridge, endpoint, version, signature, verifyingKey) as? Boolean) ?: false
        }.getOrDefault(false)
    }
}
