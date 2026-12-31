package com.anongram.app.core.crypto

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Реализация [ICryptoBridge] поверх нативного Rust-ядра (`libanongram_ffi.so`).
 * Загружается лениво при первом обращении; при отсутствии `.so` (например, в UI-превью)
 * безопасно переходит в режим `isEngineReady = false`.
 */
object NativeCryptoBridge : ICryptoBridge {

    private val loaded: Boolean = try {
        System.loadLibrary("anongram_ffi")
        true
    } catch (_: UnsatisfiedLinkError) {
        false
    }

    private val sessionKeys = ConcurrentHashMap<String, ByteArray>()

    override val isEngineReady: Boolean
        get() = loaded

    override val engineVersion: String
        get() = if (loaded) {
            runCatching { nativeVersion() }.getOrElse { "0.1.0-fallback" }
        } else {
            "unavailable"
        }

    override suspend fun deriveFingerprint(publicKey: ByteArray): String =
        withContext(Dispatchers.Default) {
            if (loaded) {
                runCatching { nativeDeriveFingerprint(publicKey) }.getOrNull()?.takeIf { it.isNotBlank() }
                    ?: fallbackFingerprint(publicKey)
            } else {
                fallbackFingerprint(publicKey)
            }
        }

    override suspend fun encryptMessage(sessionId: String, plaintext: ByteArray): CipherEnvelope? =
        withContext(Dispatchers.Default) {
            if (!loaded) return@withContext null
            val key = sessionKeys[sessionId] ?: return@withContext null
            val aad = sessionId.toByteArray(Charsets.UTF_8)
            val sealed = nativeAeadSeal(key, aad, plaintext) ?: return@withContext null
            if (sealed.size < 24) return@withContext null
            val nonce = sealed.copyOfRange(0, 24)
            CipherEnvelope(
                ciphertext = sealed,
                nonce = nonce,
                algorithm = "XChaCha20-Poly1305"
            )
        }

    override suspend fun decryptMessage(sessionId: String, envelope: CipherEnvelope): ByteArray? =
        withContext(Dispatchers.Default) {
            if (!loaded) return@withContext null
            val key = sessionKeys[sessionId] ?: return@withContext null
            val aad = sessionId.toByteArray(Charsets.UTF_8)
            nativeAeadOpen(key, aad, envelope.ciphertext)
        }

    override suspend fun wipeSessionKeys(sessionId: String): Boolean =
        withContext(Dispatchers.Default) {
            sessionKeys.remove(sessionId)?.fill(0)
            true
        }

    override suspend fun stripImageMetadata(data: ByteArray): ByteArray =
        withContext(Dispatchers.Default) {
            if (!loaded || data.isEmpty()) return@withContext data
            runCatching { nativeStripImageMetadata(data) }.getOrNull() ?: data
        }

    override suspend fun sealMedia(key: ByteArray, mediaType: Int, data: ByteArray): ByteArray? =
        withContext(Dispatchers.Default) {
            if (!loaded || key.size != 32) return@withContext null
            runCatching { nativeSealMedia(key, mediaType, data) }.getOrNull()
        }

    override suspend fun openMedia(key: ByteArray, sealed: ByteArray): ByteArray? =
        withContext(Dispatchers.Default) {
            if (!loaded || key.size != 32) return@withContext null
            runCatching { nativeOpenMedia(key, sealed) }.getOrNull()
        }

    fun registerSessionKey(sessionId: String, key32: ByteArray) {
        if (key32.size == 32) {
            sessionKeys[sessionId] = key32.copyOf()
        }
    }

    fun generateSeed24(langCode: String): String? {
        if (!loaded) return null
        return runCatching { nativeGenerateSeed24(langCode) }.getOrNull()
    }

    fun validateSeed24(phrase: String): Boolean? {
        if (!loaded) return null
        return runCatching { nativeValidateSeed24(phrase) }.getOrNull()
    }

    fun deriveIdentity24Json(phrase: String, passphrase: String): String? {
        if (!loaded) return null
        return runCatching { nativeDeriveIdentity24Json(phrase, passphrase) }.getOrNull()
    }

    fun buildSignedPassport(
        phrase: String,
        passphrase: String,
        version: Long,
        devicesJson: String,
        profilePlain: ByteArray
    ): ByteArray? {
        if (!loaded) return null
        return runCatching {
            nativeBuildSignedPassport(phrase, passphrase, version, devicesJson, profilePlain)
        }.getOrNull()
    }

    fun verifiedGroup(sender: String, group: String, level: String, raw: ByteArray): ByteArray? =
        if (loaded) runCatching { nativeVerifiedGroup(sender, group, level, raw) }.getOrNull() else null

    private external fun nativeVerifiedGroup(sender: String, group: String, level: String, raw: ByteArray): ByteArray?

    fun signGroupDevice(seed: ByteArray, transcript: ByteArray): ByteArray? =
        if (loaded) runCatching { nativeSignGroupDevice(seed, transcript) }.getOrNull() else null

    fun verifyGroupDevice(key: ByteArray, transcript: ByteArray, signature: ByteArray): Boolean =
        loaded && runCatching { nativeVerifyGroupDevice(key, transcript, signature) }.getOrDefault(false)

    private external fun nativeSignGroupDevice(seed: ByteArray, transcript: ByteArray): ByteArray?
    private external fun nativeVerifyGroupDevice(key: ByteArray, transcript: ByteArray, signature: ByteArray): Boolean

    fun verifyGroupTransition(previous: ByteArray, proof: ByteArray, passport: Boolean = false): ByteArray? =
        if (loaded) runCatching { nativeVerifyGroupTransition(previous, proof, passport) }.getOrNull() else null

    private external fun nativeVerifyGroupTransition(previous: ByteArray, proof: ByteArray, passport: Boolean): ByteArray?

    fun verifyGroupInvite(previous: ByteArray, proof: ByteArray): ByteArray? =
        if (loaded) runCatching { nativeVerifyGroupInvite(previous, proof) }.getOrNull() else null

    private external fun nativeVerifyGroupInvite(previous: ByteArray, proof: ByteArray): ByteArray?

    fun verifiedPrekey(expectedId: String, json: ByteArray): ByteArray? =
        if (loaded) runCatching { nativeVerifiedPrekey(expectedId, json) }.getOrNull() else null

    @Synchronized
    fun argon2id(password: ByteArray, salt: ByteArray, database: Boolean): ByteArray {
        check(loaded)
        return checkNotNull(nativeArgon2id(password, salt, database))
    }

    private external fun nativeVerifiedPrekey(expectedId: String, json: ByteArray): ByteArray?
    private external fun nativeArgon2id(password: ByteArray, salt: ByteArray, database: Boolean): ByteArray?

    fun signChallengeJson(phrase: String, passphrase: String, message: ByteArray): String? {
        if (!loaded) return null
        return runCatching { nativeSignChallengeJson(phrase, passphrase, message) }.getOrNull()
    }

    fun signWithDeviceSeedHex(deviceSeedHex: String, message: ByteArray): String? {
        if (!loaded) return null
        return runCatching { nativeSignWithDeviceSeedHex(deviceSeedHex, message) }.getOrNull()
    }

    fun generateLinkKemKeypairJson(): String? {
        if (!loaded) return null
        return runCatching { nativeGenerateLinkKemKeypairJson() }.getOrNull()
    }

    fun sealTransferArchive(ephemeralPkB64: String, plainArchive: ByteArray): ByteArray? {
        if (!loaded) return null
        return runCatching { nativeSealTransferArchive(ephemeralPkB64, plainArchive) }.getOrNull()
    }

    fun openTransferArchive(secretKeyB64: String, sealedArchive: ByteArray): ByteArray? {
        if (!loaded) return null
        return runCatching { nativeOpenTransferArchive(secretKeyB64, sealedArchive) }.getOrNull()
    }

    fun generateStoredKem(): ByteArray? =
        if (loaded) runCatching { nativeGenerateStoredKem() }.getOrNull() else null

    fun verifiedDevices(publicId: String, blob: ByteArray): String? =
        if (loaded) runCatching { nativeVerifiedDevices(publicId, blob) }.getOrNull() else null

    private external fun nativeGenerateStoredKem(): ByteArray?
    private external fun nativeVerifiedDevices(publicId: String, blob: ByteArray): String?

    /**
     * Инкапсулирует гибридный ключ (`X25519 + ML-KEM-1024`) под [hybridPkBytes] (`x25519_pk(32) || mlkem_pk`).
     * Возвращает `shared_secret(32) || x25519_eph_pk(32) || mlkem_ct`.
     */
    internal fun ratchet(sending: Boolean, state: ByteArray, kem: ByteArray, identity: ByteArray,
                         aad: ByteArray, input: ByteArray): ByteArray? =
        if (loaded) nativeRatchet(sending, state, kem, identity, aad, input) else null

    private external fun nativeRatchet(sending: Boolean, state: ByteArray, kem: ByteArray,
                                       identity: ByteArray, aad: ByteArray, input: ByteArray): ByteArray?

    fun hybridKemEncapsulate(hybridPkBytes: ByteArray): ByteArray? {
        if (!loaded || hybridPkBytes.size <= 32) return null
        return runCatching { nativeHybridKemEncapsulate(hybridPkBytes) }.getOrNull()
    }

    /**
     * Декапсулирует гибридный шифртекст (`x25519_eph_pk(32) || mlkem_ct`) секретным ключом [hybridSkBytes].
     * Возвращает `shared_secret(32)`.
     */
    fun hybridKemDecapsulate(hybridSkBytes: ByteArray, hybridCtBytes: ByteArray): ByteArray? {
        if (!loaded || hybridSkBytes.size <= 32 || hybridCtBytes.size <= 32) return null
        return runCatching { nativeHybridKemDecapsulate(hybridSkBytes, hybridCtBytes) }.getOrNull()
    }

    fun shredFile(path: String): Boolean {
        if (loaded) {
            val nativeResult = runCatching { nativeShredFile(path) }.getOrNull()
            if (nativeResult != null) return nativeResult
        }
        return fallbackShredFile(path)
    }

    private fun fallbackShredFile(path: String): Boolean = runCatching {
        val file = File(path)
        if (!file.exists() || !file.isFile || java.nio.file.Files.isSymbolicLink(file.toPath())) return false
        val len = file.length()
        if (len > 0L) {
            RandomAccessFile(file, "rw").use { raf ->
                val zeros = ByteArray(8192)
                var remaining = len
                raf.seek(0)
                while (remaining > 0L) {
                    val chunk = minOf(remaining, zeros.size.toLong()).toInt()
                    raf.write(zeros, 0, chunk)
                    remaining -= chunk
                }
                raf.fd.sync()
            }
        }
        file.delete()
    }.getOrDefault(false)

    private fun fallbackFingerprint(publicKey: ByteArray): String {
        val hash = MessageDigest.getInstance("SHA-256").digest(publicKey)
        return hash.take(16).joinToString("") { "%02X".format(it) }
    }

    private external fun nativeVersion(): String
    private external fun nativeDeriveFingerprint(publicKey: ByteArray): String
    private external fun nativeAeadSeal(key: ByteArray, aad: ByteArray, plain: ByteArray): ByteArray?
    private external fun nativeAeadOpen(key: ByteArray, aad: ByteArray, cipher: ByteArray): ByteArray?
    private external fun nativeStripImageMetadata(data: ByteArray): ByteArray?
    private external fun nativeSealMedia(key: ByteArray, mediaType: Int, data: ByteArray): ByteArray?
    private external fun nativeOpenMedia(key: ByteArray, sealed: ByteArray): ByteArray?
    private external fun nativeGenerateSeed24(langCode: String): String?
    private external fun nativeValidateSeed24(phrase: String): Boolean
    private external fun nativeDeriveIdentity24Json(phrase: String, passphrase: String): String?
    private external fun nativeBuildSignedPassport(
        phrase: String,
        passphrase: String,
        version: Long,
        devicesJson: String,
        profilePlain: ByteArray
    ): ByteArray?
    private external fun nativeSignChallengeJson(
        phrase: String,
        passphrase: String,
        message: ByteArray
    ): String?
    private external fun nativeSignWithDeviceSeedHex(
        deviceSeedHex: String,
        message: ByteArray
    ): String?
    private external fun nativeGenerateLinkKemKeypairJson(): String?
    private external fun nativeSealTransferArchive(
        ephemeralPkB64: String,
        plainArchive: ByteArray
    ): ByteArray?
    private external fun nativeOpenTransferArchive(
        secretKeyB64: String,
        sealedArchive: ByteArray
    ): ByteArray?
    private external fun nativeHybridKemEncapsulate(hybridPk: ByteArray): ByteArray?
    private external fun nativeHybridKemDecapsulate(hybridSk: ByteArray, hybridCt: ByteArray): ByteArray?
    private external fun nativeShredFile(path: String): Boolean
}
