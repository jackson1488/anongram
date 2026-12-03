package com.anongram.app.features.transfer

import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Бирациональное преобразование ключей `Ed25519 <-> X25519` и RFC 7748 Montgomery ECDH.
 *
 * Позволяет использовать существующие `device_pk_hex` (Ed25519) на релее для E2EE-обёртывания
 * симметричного ключа (`CEK`) между устройствами одного аккаунта без отдельного X25519-рукопожатия.
 */
internal object Ed25519ToX25519 {

    private val P: BigInteger = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19))
    private val A24: BigInteger = BigInteger.valueOf(121665)
    private val BASE_U: ByteArray = ByteArray(32).apply { this[0] = 9 }
    private val secureRandom = SecureRandom()

    /**
     * Конвертирует 32-байтный публичный ключ Ed25519 в 32-байтный Montgomery `u`-ключ X25519:
     * `u = (1 + y) * (1 - y)^(-1) mod (2^255 - 19)`.
     */
    fun ed25519PublicKeyToX25519(ed25519Pub: ByteArray): ByteArray? {
        if (ed25519Pub.size != 32) return null
        val yBytes = ed25519Pub.copyOf()
        yBytes[31] = (yBytes[31].toInt() and 0x7F).toByte()
        val y = littleEndianToBigInteger(yBytes)
        if (y >= P) return null
        val oneMinusY = BigInteger.ONE.subtract(y).mod(P)
        if (oneMinusY == BigInteger.ZERO) return null
        val onePlusY = BigInteger.ONE.add(y).mod(P)
        val u = onePlusY.multiply(oneMinusY.modInverse(P)).mod(P)
        return bigIntegerToLittleEndian32(u)
    }

    /**
     * Извлекает клэмпированный 32-байтный приватный скаляр X25519 из 32-байтного seed Ed25519
     * (`SHA-512(seed)[0..32]` с маской RFC 7748/8032).
     */
    fun ed25519SeedToX25519PrivateKey(ed25519Seed: ByteArray): ByteArray {
        require(ed25519Seed.size == 32) { "Ed25519 seed must be 32 bytes" }
        val h = MessageDigest.getInstance("SHA-512").digest(ed25519Seed)
        val scalar = h.copyOfRange(0, 32)
        clampX25519Scalar(scalar)
        h.fill(0)
        return scalar
    }

    fun generateEphemeralX25519PrivateKey(): ByteArray {
        val sk = ByteArray(32)
        secureRandom.nextBytes(sk)
        clampX25519Scalar(sk)
        return sk
    }

    fun x25519PublicKeyFromPrivate(privateScalar: ByteArray): ByteArray {
        require(privateScalar.size == 32) { "X25519 private key must be 32 bytes" }
        return x25519ScalarMult(privateScalar, BASE_U)
    }

    /**
     * Вычисляет общий секрет X25519. Возвращает `null`, если получен невалидный нулевой результат.
     */
    fun x25519SharedSecret(privateScalar: ByteArray, peerPublicU: ByteArray): ByteArray? {
        if (privateScalar.size != 32 || peerPublicU.size != 32) return null
        val shared = x25519ScalarMult(privateScalar, peerPublicU)
        val nonZero = shared.any { it.toInt() != 0 }
        return if (nonZero) shared else null
    }

    /**
     * RFC 7748 Montgomery ladder по модулю `2^255 - 19`.
     */
    fun x25519ScalarMult(scalar: ByteArray, uBytes: ByteArray): ByteArray {
        val kBytes = scalar.copyOf()
        clampX25519Scalar(kBytes)
        val k = littleEndianToBigInteger(kBytes)

        val maskedU = uBytes.copyOf()
        maskedU[31] = (maskedU[31].toInt() and 0x7F).toByte()
        val u = littleEndianToBigInteger(maskedU).mod(P)

        var x1 = u
        var x2 = BigInteger.ONE
        var z2 = BigInteger.ZERO
        var x3 = u
        var z3 = BigInteger.ONE
        var swap = 0

        for (t in 254 downTo 0) {
            val kt = if (k.testBit(t)) 1 else 0
            swap = swap xor kt
            if (swap != 0) {
                val tx = x2; x2 = x3; x3 = tx
                val tz = z2; z2 = z3; z3 = tz
            }
            swap = kt

            val a = x2.add(z2).mod(P)
            val aa = a.multiply(a).mod(P)
            val b = x2.subtract(z2).mod(P)
            val bb = b.multiply(b).mod(P)
            val e = aa.subtract(bb).mod(P)
            val c = x3.add(z3).mod(P)
            val d = x3.subtract(z3).mod(P)
            val da = d.multiply(a).mod(P)
            val cb = c.multiply(b).mod(P)

            val daPlusCb = da.add(cb).mod(P)
            val daMinusCb = da.subtract(cb).mod(P)
            x3 = daPlusCb.multiply(daPlusCb).mod(P)
            z3 = x1.multiply(daMinusCb.multiply(daMinusCb).mod(P)).mod(P)

            x2 = aa.multiply(bb).mod(P)
            z2 = e.multiply(aa.add(A24.multiply(e).mod(P)).mod(P)).mod(P)
        }

        if (swap != 0) {
            x2 = x3
            z2 = z3
        }

        val zInv = if (z2 == BigInteger.ZERO) BigInteger.ZERO else z2.modPow(P.subtract(BigInteger.TWO), P)
        val res = x2.multiply(zInv).mod(P)
        kBytes.fill(0)
        return bigIntegerToLittleEndian32(res)
    }

    private fun clampX25519Scalar(scalar: ByteArray) {
        scalar[0] = (scalar[0].toInt() and 248).toByte()
        scalar[31] = (scalar[31].toInt() and 127).toByte()
        scalar[31] = (scalar[31].toInt() or 64).toByte()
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
}
