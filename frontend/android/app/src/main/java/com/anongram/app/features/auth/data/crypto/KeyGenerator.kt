package com.anongram.app.features.auth.data.crypto

import com.anongram.app.features.auth.domain.model.DeviceRole
import com.anongram.app.features.auth.domain.model.SeedPhrase
import com.anongram.app.features.auth.domain.model.UserIdentity
import org.json.JSONObject
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.Normalizer
import java.util.Base64
import java.util.Locale
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Криптографический генератор ключей и децентрализованной идентичности AnonGram (строго 24 слова BIP-39).
 *
 * При наличии нативного ядра `NativeCryptoBridge` делегирует деривацию и подпись Rust-ядру;
 * в противном случае (и в JVM unit-тестах) использует эталонную чистую реализацию:
 * - `PBKDF2-HMAC-SHA512` (2048 итераций) -> 512-битный Master Seed;
 * - RFC 8032 Ed25519 (`deriveEd25519PublicKey`, `signEd25519`, `verifyEd25519Signature`);
 * - `Public ID` = первые 32 hex-символа от `SHA-256(MasterVK)`;
 * - `PBKDF2-HMAC-SHA256` (60 000 итераций) для `liteRecoveryTokenHex`.
 */
object KeyGenerator {

    /** Простое число поля Curve25519: 2^255 - 19 */
    private val P: BigInteger = BigInteger.valueOf(2).pow(255).subtract(BigInteger.valueOf(19))

    /** Порядок подгруппы Ed25519: 2^252 + 27742317777372353535851937790883648493 */
    private val L: BigInteger = BigInteger.valueOf(2).pow(252)
        .add(BigInteger("27742317777372353535851937790883648493"))

    /** Константа sqrt(-1) mod P: 2^((P-1)/4) mod P */
    private val SQRT_M1: BigInteger by lazy {
        BigInteger.valueOf(2).modPow(P.subtract(BigInteger.ONE).divide(BigInteger.valueOf(4)), P)
    }

    /** Коэффициент d для кривой Эдвардса Ed25519: -121665 / 121666 mod P */
    private val D: BigInteger by lazy {
        val num = BigInteger.valueOf(-121665).mod(P)
        val den = BigInteger.valueOf(121666).modInverse(P)
        num.multiply(den).mod(P)
    }

    /** Координата Y базовой точки B: 4/5 mod P */
    private val BY: BigInteger by lazy {
        BigInteger.valueOf(4).multiply(BigInteger.valueOf(5).modInverse(P)).mod(P)
    }

    /** Координата X базовой точки B */
    private val BX: BigInteger by lazy {
        recoverX(BY, false)
    }

    private val secureRandom = SecureRandom()

    /**
     * Создаёт [UserIdentity] на основе никнейма и 24-словной мнемоники [SeedPhrase].
     */
    fun deriveIdentity(
        nickname: String,
        seedPhrase: SeedPhrase,
        handle: String? = null,
        deviceRole: DeviceRole = DeviceRole.MASTER,
        deviceIdHex: String = ""
    ): UserIdentity {
        val nativeJson = NativeAuthBridgeAdapter.deriveIdentity24Json(
            phraseText = seedPhrase.text,
            passphrase = ""
        )
        if (nativeJson != null) {
            val parsed = runCatching { JSONObject(nativeJson) }.getOrNull()
            if (parsed != null) {
                val publicId = parsed.optString("publicId", parsed.optString("public_id", ""))
                val masterVk = parsed.optString("masterVkHex", parsed.optString("ed25519VkHex", ""))
                if (publicId.isNotBlank() && masterVk.isNotBlank()) {
                    val pqVk = parsed.optString("pqMasterVkHex", "").ifBlank { null }
                    val mldsaB64 = parsed.optString("mldsaVkBase64", "").ifBlank { null }
                    val nativeDeviceId = parsed.optString("masterDeviceIdHex", "")
                    val resolvedDeviceId = deviceIdHex.ifBlank {
                        nativeDeviceId.ifBlank {
                            sha256Hex("device|$masterVk".toByteArray(StandardCharsets.UTF_8)).take(32)
                        }
                    }
                    return UserIdentity(
                        publicId = publicId,
                        nickname = nickname.trim(),
                        avatarUri = null,
                        masterVkHex = masterVk,
                        pqMasterVkHex = pqVk,
                        isBiometricsEnabled = false,
                        isPinSet = false,
                        handle = handle,
                        deviceRole = deviceRole,
                        deviceIdHex = resolvedDeviceId,
                        mldsaVkBase64 = mldsaB64
                    )
                }
            }
        }

        val masterSeed = deriveMasterSeed(seedPhrase)
        val ed25519PrivKey = masterSeed.copyOfRange(0, 32)
        val ed25519PubKey = deriveEd25519PublicKey(ed25519PrivKey)
        val masterVkHex = ed25519PubKey.toHex()

        val publicId = sha256Hex(masterVkHex.toByteArray(StandardCharsets.UTF_8)).take(32)
        val pqSeed = masterSeed.copyOfRange(32, 64)
        val pqMasterVkHex = sha256Hex(pqSeed)
        val mldsaVkBase64 = Base64.getEncoder().encodeToString(pqSeed)
        val resolvedDeviceId = deviceIdHex.ifBlank {
            sha256Hex("device|$masterVkHex".toByteArray(StandardCharsets.UTF_8)).take(32)
        }

        masterSeed.fill(0)
        ed25519PrivKey.fill(0)

        return UserIdentity(
            publicId = publicId,
            nickname = nickname.trim(),
            avatarUri = null,
            masterVkHex = masterVkHex,
            pqMasterVkHex = pqMasterVkHex,
            isBiometricsEnabled = false,
            isPinSet = false,
            handle = handle,
            deviceRole = deviceRole,
            deviceIdHex = resolvedDeviceId,
            mldsaVkBase64 = mldsaVkBase64
        )
    }

    /**
     * Деривирует 512-битный (64 байта) Master Seed из 24-словной мнемоники BIP-39 (PBKDF2-HMAC-SHA512, 2048 итераций).
     */
    fun deriveMasterSeed(seedPhrase: SeedPhrase, passphrase: String = ""): ByteArray {
        val normPhrase = Normalizer.normalize(seedPhrase.text, Normalizer.Form.NFKD)
        val normPass = Normalizer.normalize(passphrase, Normalizer.Form.NFKD)
        val password = normPhrase.toByteArray(StandardCharsets.UTF_8)
        val salt = ("mnemonic$normPass").toByteArray(StandardCharsets.UTF_8)
        return pbkdf2Hmac(
            algorithm = "HmacSHA512",
            hashLen = 64,
            password = password,
            salt = salt,
            iterations = 2048,
            keyLengthBytes = 64
        )
    }

    /**
     * Деривирует 32-байтный приватный seed Ed25519 из мнемоники.
     */
    fun deriveEd25519Seed(seedPhrase: SeedPhrase): ByteArray {
        val masterSeed = deriveMasterSeed(seedPhrase)
        return masterSeed.copyOfRange(0, 32).also { masterSeed.fill(0) }
    }

    /**
     * Деривирует 32-байтный Ed25519 seed мастер-ключа, согласованный с Rust HKDF-SHA512
     * (`salt = "anongram/master/v1"`, `info = "identity/ed25519"`), с фолбэком на чистый JVM-вывод.
     */
    fun deriveMasterEd25519SigningSeed(
        seedPhrase: SeedPhrase,
        passphrase: String = "",
        expectedMasterVkHex: String? = null
    ): ByteArray {
        val masterSeed = deriveMasterSeed(seedPhrase, passphrase)
        return try {
            val hkdfEd = hkdfSha512(
                salt = "anongram/master/v1".toByteArray(StandardCharsets.UTF_8),
                ikm = masterSeed,
                info = "identity/ed25519".toByteArray(StandardCharsets.UTF_8),
                length = 32
            )
            if (!expectedMasterVkHex.isNullOrBlank()) {
                val hkdfVk = deriveEd25519PublicKey(hkdfEd).toHex()
                if (hkdfVk.equals(expectedMasterVkHex, ignoreCase = true)) {
                    return hkdfEd
                }
                val fallbackEd = masterSeed.copyOfRange(0, 32)
                val fallbackVk = deriveEd25519PublicKey(fallbackEd).toHex()
                if (fallbackVk.equals(expectedMasterVkHex, ignoreCase = true)) {
                    hkdfEd.fill(0)
                    return fallbackEd
                }
                fallbackEd.fill(0)
            }
            hkdfEd
        } finally {
            masterSeed.fill(0)
        }
    }

    /**
     * RFC 5869 HKDF-SHA512 Extract + Expand.
     */
    fun hkdfSha512(
        salt: ByteArray,
        ikm: ByteArray,
        info: ByteArray,
        length: Int = 32
    ): ByteArray {
        require(length in 1..(255 * 64))
        val effectiveSalt = if (salt.isEmpty()) ByteArray(64) else salt
        val extractMac = Mac.getInstance("HmacSHA512").apply {
            init(SecretKeySpec(effectiveSalt, "HmacSHA512"))
        }
        val prk = extractMac.doFinal(ikm)
        val out = ByteArray(length)
        var t = ByteArray(0)
        var offset = 0
        var counter = 1
        return try {
            val expandMac = Mac.getInstance("HmacSHA512").apply {
                init(SecretKeySpec(prk, "HmacSHA512"))
            }
            while (offset < length) {
                expandMac.reset()
                expandMac.update(t)
                expandMac.update(info)
                expandMac.update(counter.toByte())
                t = expandMac.doFinal()
                val copyLen = minOf(t.size, length - offset)
                System.arraycopy(t, 0, out, offset, copyLen)
                offset += copyLen
                counter++
            }
            out
        } finally {
            prk.fill(0)
        }
    }

    data class HybridSignatureData(
        val ed25519Hex: String,
        val mldsaBase64: String
    )

    /**
     * Формирует каноническую строку авторизации сервера:
     * `"ANONGRAM_AUTH_V1|<action>|<publicId>|<nonce>|<extra>"`
     */
    fun buildAuthSigningMessage(
        action: String,
        publicId: String,
        nonce: String,
        extra: String
    ): ByteArray = "ANONGRAM_AUTH_V1|$action|$publicId|$nonce|$extra"
        .toByteArray(StandardCharsets.UTF_8)

    /**
     * Подписывает произвольное сообщение гибридным мастер-ключом (`Ed25519` + `ML-DSA-87`),
     * используя нативное Rust-ядро при доступности и JVM-фолбэк в unit-тестах.
     */
    fun signHybridWithSeedPhrase(seedPhrase: SeedPhrase, message: ByteArray): HybridSignatureData {
        require(message.startsWithDomain("ANONGRAM_AUTH_V1|") ||
            message.startsWithDomain("ANONGRAM_PREKEY_V1|") || message.startsWithDomain("ANONGRAM_GROUP_V1|") ||
            message.startsWithDomain("ANONGRAM_GROUP_ROSTER_V1|"))
        val nativeSig = NativeAuthBridgeAdapter.signChallengeJson(
            phraseText = seedPhrase.text,
            message = message
        )
        if (nativeSig != null) {
            val parsed = runCatching { JSONObject(nativeSig) }.getOrNull()
            val edHex = parsed?.optString("ed25519Hex", parsed.optString("ed25519_hex", ""))
            val mlB64 = parsed?.optString("mldsaBase64", parsed.optString("mldsa_base64", ""))
            if (!edHex.isNullOrBlank() && edHex.length == 128 && !mlB64.isNullOrBlank()) {
                return HybridSignatureData(ed25519Hex = edHex, mldsaBase64 = mlB64)
            }
        }
        val privSeed = deriveEd25519Seed(seedPhrase)
        return try {
            val sigHex = signEd25519(privSeed, message).toHex()
            HybridSignatureData(ed25519Hex = sigHex, mldsaBase64 = "")
        } finally {
            privSeed.fill(0)
        }
    }

    /**
     * Подписывает произвольное сообщение приватным мастер-ключом, полученным из 24-словной мнемоники.
     */
    private fun ByteArray.startsWithDomain(domain: String): Boolean =
        size >= domain.length && domain.indices.all { this[it] == domain[it].code.toByte() }

    fun signWithSeedPhrase(seedPhrase: SeedPhrase, message: ByteArray): ByteArray {
        require(message.startsWithDomain("ANONGRAM_AUTH_V1|") ||
            message.startsWithDomain("anongram/endpoint-rotate/v1|") ||
            message.startsWithDomain("ANONGRAM_LEGACY_PASSPORT_V1|"))
        val nativeSig = NativeAuthBridgeAdapter.signChallengeJson(
            phraseText = seedPhrase.text,
            message = message
        )
        if (nativeSig != null) {
            val parsed = runCatching { JSONObject(nativeSig) }.getOrNull()
            val sigHex = parsed?.optString("ed25519Hex", parsed.optString("signatureHex", ""))
            if (!sigHex.isNullOrBlank() && sigHex.length == 128) {
                return hexToBytes(sigHex)
            }
        }
        val privSeed = deriveEd25519Seed(seedPhrase)
        return try {
            signEd25519(privSeed, message)
        } finally {
            privSeed.fill(0)
        }
    }

    /**
     * Деривирует токен облегчённого восстановления:
     * `PBKDF2-HMAC-SHA256(passwordUtf8, "anongram/lite-recovery/v1|" + publicId.lowercase(), 60_000, 32).toHex()`
     */
    fun deriveLiteRecoveryTokenHex(password: String, publicId: String): String {
        val passwordUtf8 = password.toByteArray(StandardCharsets.UTF_8)
        val salt = ("anongram/lite-recovery/v1|" + publicId.trim().lowercase(Locale.ROOT))
            .toByteArray(StandardCharsets.UTF_8)
        val derived = pbkdf2Hmac(
            algorithm = "HmacSHA256",
            hashLen = 32,
            password = passwordUtf8,
            salt = salt,
            iterations = 60_000,
            keyLengthBytes = 32
        )
        return derived.toHex().also { derived.fill(0) }
    }

    /**
     * Генерирует случайный 32-байтный seed нового привязанного устройства (в hex, 64 символа).
     */
    fun generateLocalLinkedDeviceSeedHex(): String {
        val bytes = ByteArray(32)
        secureRandom.nextBytes(bytes)
        return bytes.toHex().also { bytes.fill(0) }
    }

    /**
     * Деривирует публичный ключ Ed25519 (hex) из 32-байтного hex seed.
     */
    fun deriveEd25519PublicKeyFromSeedHex(seedHex: String): String {
        val seedBytes = hexToBytes(seedHex)
        return deriveEd25519PublicKey(seedBytes).toHex()
    }

    /**
     * Вычисляет 16-байтный (32 hex) идентификатор устройства из публичного ключа.
     */
    fun deriveDeviceIdHex(publicKeyHex: String): String {
        return sha256Hex("device|$publicKeyHex".toByteArray(StandardCharsets.UTF_8)).take(32)
    }

    /**
     * Деривирует публичный ключ Ed25519 (32 байта) из 32-байтного приватного семени (RFC 8032).
     */
    fun deriveEd25519PublicKey(privateKeySeed: ByteArray): ByteArray {
        require(privateKeySeed.size == 32) { "Приватный ключ Ed25519 должен быть ровно 32 байта" }
        val h = MessageDigest.getInstance("SHA-512").digest(privateKeySeed)
        val aBytes = h.copyOfRange(0, 32)
        clampScalarBytes(aBytes)
        val scalar = littleEndianToBigInteger(aBytes)
        val point = scalarMultiply(scalar, BX, BY)
        return encodePoint(point.first, point.second)
    }

    /**
     * Подписывает [message] приватным seed Ed25519 (32 байта) по RFC 8032 -> 64 байта подписи `(R || S)`.
     */
    fun signEd25519(privateKeySeed: ByteArray, message: ByteArray): ByteArray {
        require(privateKeySeed.size == 32) { "Приватный ключ Ed25519 должен быть ровно 32 байта" }
        val sha512 = MessageDigest.getInstance("SHA-512")
        val h = sha512.digest(privateKeySeed)
        val aBytes = h.copyOfRange(0, 32)
        clampScalarBytes(aBytes)
        val a = littleEndianToBigInteger(aBytes)
        val prefix = h.copyOfRange(32, 64)

        val pubPoint = scalarMultiply(a, BX, BY)
        val aEncoded = encodePoint(pubPoint.first, pubPoint.second)

        sha512.reset()
        sha512.update(prefix)
        sha512.update(message)
        val r = littleEndianToBigInteger(sha512.digest()).mod(L)
        val rPoint = scalarMultiply(r, BX, BY)
        val rEncoded = encodePoint(rPoint.first, rPoint.second)

        sha512.reset()
        sha512.update(rEncoded)
        sha512.update(aEncoded)
        sha512.update(message)
        val k = littleEndianToBigInteger(sha512.digest()).mod(L)

        val s = r.add(k.multiply(a)).mod(L)
        val sEncoded = bigIntegerToLittleEndian32(s)

        val sig = ByteArray(64)
        System.arraycopy(rEncoded, 0, sig, 0, 32)
        System.arraycopy(sEncoded, 0, sig, 32, 32)
        return sig
    }

    /**
     * Проверяет подпись Ed25519 (64 байта) для сообщения [message] и публичного ключа [publicKey] (32 байта).
     */
    fun verifyEd25519Signature(publicKey: ByteArray, message: ByteArray, signature: ByteArray): Boolean {
        if (publicKey.size != 32 || signature.size != 64) return false
        val aPoint = decodePoint(publicKey) ?: return false
        val rBytes = signature.copyOfRange(0, 32)
        val rPoint = decodePoint(rBytes) ?: return false
        val sBytes = signature.copyOfRange(32, 64)
        val s = littleEndianToBigInteger(sBytes)
        if (s >= L) return false

        val sha512 = MessageDigest.getInstance("SHA-512")
        sha512.update(rBytes)
        sha512.update(publicKey)
        sha512.update(message)
        val k = littleEndianToBigInteger(sha512.digest()).mod(L)

        val lhs = scalarMultiply(s, BX, BY)
        val kA = scalarMultiply(k, aPoint.first, aPoint.second)
        val rhs = addPoints(rPoint.first, rPoint.second, kA.first, kA.second)
        return lhs.first == rhs.first && lhs.second == rhs.second
    }

    fun sha256Hex(data: ByteArray): String {
        return MessageDigest.getInstance("SHA-256").digest(data).toHex()
    }

    fun hexToBytes(hex: String): ByteArray {
        val clean = hex.trim().removePrefix("0x").removePrefix("0X")
        require(clean.length % 2 == 0) { "Нечётная длина hex-строки" }
        return ByteArray(clean.length / 2) { i ->
            clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }

    fun bytesToHex(bytes: ByteArray): String = bytes.toHex()

    // ---------------------------------------------------------------------------------------------
    // Математика кривой Ed25519 (RFC 8032)
    // ---------------------------------------------------------------------------------------------

    private fun clampScalarBytes(aBytes: ByteArray) {
        aBytes[0] = (aBytes[0].toInt() and 248).toByte()
        aBytes[31] = (aBytes[31].toInt() and 127).toByte()
        aBytes[31] = (aBytes[31].toInt() or 64).toByte()
    }

    private fun recoverX(y: BigInteger, sign: Boolean): BigInteger {
        val y2 = y.multiply(y).mod(P)
        val u = y2.subtract(BigInteger.ONE).mod(P)
        val v = D.multiply(y2).add(BigInteger.ONE).mod(P)
        var x = u.multiply(v.modInverse(P))
            .modPow(P.add(BigInteger.valueOf(3)).divide(BigInteger.valueOf(8)), P)
        if (x.multiply(x).subtract(u.multiply(v.modInverse(P))).mod(P) != BigInteger.ZERO) {
            x = x.multiply(SQRT_M1).mod(P)
        }
        if (x.testBit(0) != sign) {
            x = P.subtract(x)
        }
        return x
    }

    private fun decodePoint(encoded: ByteArray): Pair<BigInteger, BigInteger>? {
        if (encoded.size != 32) return null
        val sign = (encoded[31].toInt() and 0x80) != 0
        val yCopy = encoded.copyOf()
        yCopy[31] = (yCopy[31].toInt() and 0x7F).toByte()
        val y = littleEndianToBigInteger(yCopy)
        if (y >= P) return null

        val y2 = y.multiply(y).mod(P)
        val u = y2.subtract(BigInteger.ONE).mod(P)
        val v = D.multiply(y2).add(BigInteger.ONE).mod(P)
        if (v == BigInteger.ZERO) return null

        val v3 = v.pow(3).mod(P)
        val v7 = v3.multiply(v3).multiply(v).mod(P)
        val exp = P.subtract(BigInteger.valueOf(5)).divide(BigInteger.valueOf(8))
        var x = u.multiply(v3).multiply(u.multiply(v7).modPow(exp, P)).mod(P)

        val check = v.multiply(x).multiply(x).mod(P)
        if (check != u) {
            if (check == u.negate().mod(P)) {
                x = x.multiply(SQRT_M1).mod(P)
            } else {
                return null
            }
        }
        if (x == BigInteger.ZERO && sign) return null
        if (x.testBit(0) != sign) {
            x = P.subtract(x)
        }
        // Проверка принадлежности кривой: -x^2 + y^2 == 1 + d*x^2*y^2 mod P
        val x2 = x.multiply(x).mod(P)
        val lhs = y2.subtract(x2).mod(P)
        val rhs = BigInteger.ONE.add(D.multiply(x2).multiply(y2)).mod(P)
        if (lhs != rhs) return null
        return Pair(x, y)
    }

    private fun addPoints(x1: BigInteger, y1: BigInteger, x2: BigInteger, y2: BigInteger): Pair<BigInteger, BigInteger> {
        val x1x2 = x1.multiply(x2).mod(P)
        val y1y2 = y1.multiply(y2).mod(P)
        val dx1x2y1y2 = D.multiply(x1x2).multiply(y1y2).mod(P)

        val x3Num = x1.multiply(y2).add(y1.multiply(x2)).mod(P)
        val x3Den = BigInteger.ONE.add(dx1x2y1y2).mod(P)
        val x3 = x3Num.multiply(x3Den.modInverse(P)).mod(P)

        val y3Num = y1y2.add(x1x2).mod(P)
        val y3Den = BigInteger.ONE.subtract(dx1x2y1y2).mod(P)
        val y3 = y3Num.multiply(y3Den.modInverse(P)).mod(P)

        return Pair(x3, y3)
    }

    private fun scalarMultiply(scalar: BigInteger, bx: BigInteger, by: BigInteger): Pair<BigInteger, BigInteger> {
        var rx = BigInteger.ZERO
        var ry = BigInteger.ONE
        var qx = bx
        var qy = by

        var s = scalar
        while (s > BigInteger.ZERO) {
            if (s.testBit(0)) {
                val sum = addPoints(rx, ry, qx, qy)
                rx = sum.first
                ry = sum.second
            }
            val dbl = addPoints(qx, qy, qx, qy)
            qx = dbl.first
            qy = dbl.second
            s = s.shiftRight(1)
        }
        return Pair(rx, ry)
    }

    private fun encodePoint(x: BigInteger, y: BigInteger): ByteArray {
        val bytes = ByteArray(32)
        val yBytes = y.toByteArray()
        var i = 0
        while (i < 32) {
            val srcIndex = yBytes.size - 1 - i
            bytes[i] = if (srcIndex >= 0) yBytes[srcIndex] else 0
            i++
        }
        if (x.testBit(0)) {
            bytes[31] = (bytes[31].toInt() or 0x80).toByte()
        }
        return bytes
    }

    private fun littleEndianToBigInteger(bytes: ByteArray): BigInteger {
        val reversed = ByteArray(bytes.size + 1)
        for (i in bytes.indices) {
            reversed[bytes.size - i] = bytes[i]
        }
        return BigInteger(reversed)
    }

    private fun bigIntegerToLittleEndian32(value: BigInteger): ByteArray {
        val out = ByteArray(32)
        val be = value.toByteArray()
        for (i in 0 until 32) {
            val src = be.size - 1 - i
            out[i] = if (src >= 0) be[src] else 0
        }
        return out
    }

    private fun pbkdf2Hmac(
        algorithm: String,
        hashLen: Int,
        password: ByteArray,
        salt: ByteArray,
        iterations: Int,
        keyLengthBytes: Int
    ): ByteArray {
        val mac = Mac.getInstance(algorithm)
        mac.init(SecretKeySpec(password, algorithm))

        val result = ByteArray(keyLengthBytes)
        val l = (keyLengthBytes + hashLen - 1) / hashLen

        var destPos = 0
        for (i in 1..l) {
            val uBlock = ByteArray(salt.size + 4)
            System.arraycopy(salt, 0, uBlock, 0, salt.size)
            uBlock[salt.size] = (i ushr 24).toByte()
            uBlock[salt.size + 1] = (i ushr 16).toByte()
            uBlock[salt.size + 2] = (i ushr 8).toByte()
            uBlock[salt.size + 3] = i.toByte()

            var u = mac.doFinal(uBlock)
            val t = u.copyOf()

            for (c in 2..iterations) {
                u = mac.doFinal(u)
                for (k in 0 until hashLen) {
                    t[k] = (t[k].toInt() xor u[k].toInt()).toByte()
                }
            }

            val copyLen = minOf(hashLen, keyLengthBytes - destPos)
            System.arraycopy(t, 0, result, destPos, copyLen)
            destPos += copyLen
        }
        return result
    }

    private fun ByteArray.toHex(): String {
        val hexChars = "0123456789abcdef"
        val sb = StringBuilder(this.size * 2)
        for (b in this) {
            val v = b.toInt() and 0xFF
            sb.append(hexChars[v ushr 4])
            sb.append(hexChars[v and 0x0F])
        }
        return sb.toString()
    }
}
