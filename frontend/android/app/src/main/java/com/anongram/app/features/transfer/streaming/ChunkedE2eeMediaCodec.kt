package com.anongram.app.features.transfer.streaming

import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Чанковый E2EE-кодек для потокового воспроизведения видео и аудио по HTTP Range:
 * Формат:
 * - [0..3]  Magic "AGST"
 * - [4..7]  chunkSize (Int BE, по умолчанию 262_144 = 256 КБ)
 * - [8..15] plainTotalLen (Long BE)
 * - Далее N чанков, каждый: [12B IV + encryptedChunk + 16B GCM Tag] с AAD = chunkIndex (4B BE).
 */
object ChunkedE2eeMediaCodec {
    private val MAGIC = byteArrayOf('A'.code.toByte(), 'G'.code.toByte(), 'S'.code.toByte(), 'T'.code.toByte())
    const val HEADER_BYTES = 16
    const val DEFAULT_CHUNK_SIZE = 256 * 1024
    const val GCM_IV_BYTES = 12
    const val GCM_TAG_BYTES = 16
    private const val GCM_TAG_BITS = 128
    private val random = SecureRandom()

    data class Header(
        val chunkSize: Int,
        val plainTotalLen: Long
    ) {
        val chunkCount: Int
            get() = if (plainTotalLen <= 0L) 0 else ((plainTotalLen + chunkSize - 1L) / chunkSize).toInt()

        fun plainLenForChunk(index: Int): Int {
            val start = index.toLong() * chunkSize.toLong()
            val rem = (plainTotalLen - start).coerceAtLeast(0L)
            return minOf(chunkSize.toLong(), rem).toInt()
        }

        fun cipherRangeForChunk(index: Int): LongRange {
            val fullCipherChunkLen = chunkSize.toLong() + GCM_IV_BYTES + GCM_TAG_BYTES
            val start = HEADER_BYTES.toLong() + index.toLong() * fullCipherChunkLen
            val thisCipherLen = plainLenForChunk(index).toLong() + GCM_IV_BYTES + GCM_TAG_BYTES
            return start until (start + thisCipherLen)
        }
    }

    fun isChunkedFormat(bytes: ByteArray): Boolean {
        if (bytes.size < HEADER_BYTES) return false
        return bytes[0] == MAGIC[0] && bytes[1] == MAGIC[1] && bytes[2] == MAGIC[2] && bytes[3] == MAGIC[3]
    }

    fun parseHeader(headerBytes: ByteArray): Header? {
        if (!isChunkedFormat(headerBytes)) return null
        val bb = ByteBuffer.wrap(headerBytes, 4, 12)
        val chunkSize = bb.int
        val plainTotalLen = bb.long
        if (chunkSize < 1024 || chunkSize > 4 * 1024 * 1024 || plainTotalLen < 0L) return null
        return Header(chunkSize = chunkSize, plainTotalLen = plainTotalLen)
    }

    fun encryptChunked(
        plainBytes: ByteArray,
        key32: ByteArray,
        chunkSize: Int = DEFAULT_CHUNK_SIZE
    ): ByteArray {
        val keySpec = SecretKeySpec(key32, "AES")
        val header = ByteBuffer.allocate(HEADER_BYTES)
            .put(MAGIC)
            .putInt(chunkSize)
            .putLong(plainBytes.size.toLong())
            .array()

        val numChunks = if (plainBytes.isEmpty()) 0 else (plainBytes.size + chunkSize - 1) / chunkSize
        val estimatedSize = HEADER_BYTES + plainBytes.size + numChunks * (GCM_IV_BYTES + GCM_TAG_BYTES)
        val out = ByteArrayOutputStream(estimatedSize)
        out.write(header)

        val aadBuf = ByteBuffer.allocate(4)
        var offset = 0
        var chunkIdx = 0
        while (offset < plainBytes.size) {
            val len = minOf(chunkSize, plainBytes.size - offset)
            val iv = ByteArray(GCM_IV_BYTES).also { random.nextBytes(it) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, keySpec, GCMParameterSpec(GCM_TAG_BITS, iv))
            aadBuf.clear()
            aadBuf.putInt(chunkIdx)
            cipher.updateAAD(aadBuf.array())
            val ct = cipher.doFinal(plainBytes, offset, len)
            out.write(iv)
            out.write(ct)
            offset += len
            chunkIdx++
        }
        return out.toByteArray()
    }

    fun computeSealedLength(plainTotalLen: Long, chunkSize: Int = DEFAULT_CHUNK_SIZE): Long {
        if (plainTotalLen <= 0L) return HEADER_BYTES.toLong()
        val numChunks = (plainTotalLen + chunkSize.toLong() - 1L) / chunkSize.toLong()
        return HEADER_BYTES.toLong() + plainTotalLen + numChunks * (GCM_IV_BYTES + GCM_TAG_BYTES).toLong()
    }

    /**
     * Потоково шифрует входной поток чанками `chunkSize` (по умолчанию 256 КБ) прямо в [destFile] на диске,
     * не загружая весь файл в RAM. Возвращает итоговый размер зашифрованного файла.
     */
    fun encryptStreamChunkedToFile(
        source: InputStream,
        plainTotalLen: Long,
        destFile: File,
        key32: ByteArray,
        chunkSize: Int = DEFAULT_CHUNK_SIZE,
        onProgress: ((plainDone: Long, plainTotal: Long) -> Unit)? = null,
        onEncryptedBytesFlushed: ((encryptedWritten: Long) -> Unit)? = null
    ): Long {
        val keySpec = SecretKeySpec(key32, "AES")
        val header = ByteBuffer.allocate(HEADER_BYTES)
            .put(MAGIC)
            .putInt(chunkSize)
            .putLong(plainTotalLen)
            .array()

        val buf = ByteArray(chunkSize)
        val aadBuf = ByteBuffer.allocate(4)
        var totalWritten = 0L
        var totalPlainDone = 0L
        var lastReportedPlain = -1L
        var chunkIdx = 0

        onProgress?.invoke(0L, plainTotalLen)
        BufferedOutputStream(FileOutputStream(destFile), 64 * 1024).use { bos ->
            bos.write(header)
            totalWritten += header.size

            while (true) {
                var filled = 0
                while (filled < chunkSize) {
                    val n = source.read(buf, filled, chunkSize - filled)
                    if (n <= 0) break
                    filled += n
                }
                if (filled <= 0) break

                val iv = ByteArray(GCM_IV_BYTES).also { random.nextBytes(it) }
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, keySpec, GCMParameterSpec(GCM_TAG_BITS, iv))
                aadBuf.clear()
                aadBuf.putInt(chunkIdx)
                cipher.updateAAD(aadBuf.array())
                val ct = cipher.doFinal(buf, 0, filled)
                bos.write(iv)
                bos.write(ct)
                totalWritten += iv.size + ct.size
                totalPlainDone += filled
                chunkIdx++
                if (onEncryptedBytesFlushed != null && (chunkIdx % 4 == 0 || totalPlainDone >= plainTotalLen)) {
                    bos.flush()
                    onEncryptedBytesFlushed(totalWritten)
                }
                if (totalPlainDone - lastReportedPlain >= 512L * 1024L || totalPlainDone >= plainTotalLen) {
                    lastReportedPlain = totalPlainDone
                    onProgress?.invoke(totalPlainDone, plainTotalLen)
                }
            }
            bos.flush()
        }
        onEncryptedBytesFlushed?.invoke(totalWritten)
        onProgress?.invoke(plainTotalLen, plainTotalLen)
        return totalWritten
    }

    fun decryptSingleChunk(
        chunkCipherBytes: ByteArray,
        key32: ByteArray,
        chunkIndex: Int
    ): ByteArray? {
        if (chunkCipherBytes.size < GCM_IV_BYTES + GCM_TAG_BYTES) return null
        return runCatching {
            val iv = chunkCipherBytes.copyOfRange(0, GCM_IV_BYTES)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(key32, "AES"),
                GCMParameterSpec(GCM_TAG_BITS, iv)
            )
            val aad = ByteBuffer.allocate(4).putInt(chunkIndex).array()
            cipher.updateAAD(aad)
            cipher.doFinal(chunkCipherBytes, GCM_IV_BYTES, chunkCipherBytes.size - GCM_IV_BYTES)
        }.getOrNull()
    }

    /**
     * Расшифровывает как новый чанковый формат `AGST`, так и старый монолитный `[12B IV + CT + Tag]`.
     */
    fun decryptAny(sealed: ByteArray, key32: ByteArray): ByteArray? {
        if (isChunkedFormat(sealed)) {
            val header = parseHeader(sealed) ?: return null
            val out = ByteArrayOutputStream(header.plainTotalLen.toInt().coerceAtLeast(0))
            for (i in 0 until header.chunkCount) {
                val range = header.cipherRangeForChunk(i)
                val start = range.first.toInt()
                val endExcl = (range.last + 1L).toInt()
                if (endExcl > sealed.size) return null
                val slice = sealed.copyOfRange(start, endExcl)
                val plainChunk = decryptSingleChunk(slice, key32, i) ?: return null
                out.write(plainChunk)
            }
            return out.toByteArray()
        }
        if (sealed.size <= GCM_IV_BYTES + GCM_TAG_BYTES) return null
        return runCatching {
            val iv = sealed.copyOfRange(0, GCM_IV_BYTES)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(key32, "AES"),
                GCMParameterSpec(GCM_TAG_BITS, iv)
            )
            cipher.doFinal(sealed, GCM_IV_BYTES, sealed.size - GCM_IV_BYTES)
        }.getOrNull()
    }
}
