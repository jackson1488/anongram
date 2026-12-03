package com.anongram.app.features.chats.media.data

import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Потокобезопасный seekable-ридер для файлов, зашифрованных AES-256-CTR (`AES/CTR/NoPadding`).
 * Позволяет [EncryptedMediaProvider] и `MediaPlayer`/`MediaMetadataRetriever` выполнять
 * произвольные перемотки (`seekTo`) и читать `moov`-атом видео без расшифровки файла на диск.
 */
class SeekableAesCtrSource(
    private val file: File,
    key: ByteArray,
    baseIv: ByteArray
) : Closeable {

    private val keySpec = SecretKeySpec(key.copyOf(32), "AES")
    private val baseIvCopy = baseIv.copyOf(16)
    private val raf = RandomAccessFile(file, "r")
    val size: Long = file.length()

    @Synchronized
    fun readAt(offset: Long, requestedSize: Int, data: ByteArray): Int {
        if (offset < 0L || offset >= size || requestedSize <= 0 || data.isEmpty()) return 0
        val toRead = minOf(requestedSize.toLong(), data.size.toLong(), size - offset).toInt()
        if (toRead <= 0) return 0

        val blockIndex = offset ushr 4 // offset / 16
        val blockOffset = (offset and 0x0FL).toInt() // offset % 16

        val cipher = Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.DECRYPT_MODE, keySpec, IvParameterSpec(computeCtrIv(baseIvCopy, blockIndex)))
        }
        if (blockOffset > 0) {
            // Выравниваем keystream внутри 16-байтного блока
            cipher.update(ByteArray(blockOffset))
        }

        raf.seek(offset)
        val encryptedBuf = ByteArray(toRead)
        var totalRead = 0
        while (totalRead < toRead) {
            val n = raf.read(encryptedBuf, totalRead, toRead - totalRead)
            if (n <= 0) break
            totalRead += n
        }
        if (totalRead <= 0) return 0

        val decrypted = cipher.update(encryptedBuf, 0, totalRead) ?: ByteArray(0)
        val finalPart = cipher.doFinal()
        val copiedMain = minOf(decrypted.size, totalRead)
        if (copiedMain > 0) {
            System.arraycopy(decrypted, 0, data, 0, copiedMain)
        }
        val remaining = totalRead - copiedMain
        if (remaining > 0 && finalPart.isNotEmpty()) {
            System.arraycopy(finalPart, 0, data, copiedMain, minOf(remaining, finalPart.size))
        }
        return totalRead
    }

    @Synchronized
    override fun close() {
        runCatching { raf.close() }
    }

    companion object {
        private const val TRANSFORMATION = "AES/CTR/NoPadding"

        /**
         * Вычисляет 16-байтный big-endian IV счётчика для `blockIndex` (NIST SP 800-38A).
         */
        fun computeCtrIv(baseIv: ByteArray, blockIndex: Long): ByteArray {
            val iv = baseIv.copyOf(16)
            var carry = blockIndex
            var i = 15
            while (i >= 0 && carry != 0L) {
                val sum = (iv[i].toLong() and 0xFFL) + (carry and 0xFFL)
                iv[i] = (sum and 0xFFL).toByte()
                carry = (carry ushr 8) + (sum ushr 8)
                i -= 1
            }
            return iv
        }
    }
}

/**
 * Потокобезопасный `MediaDataSource` для прямого воспроизведения и чтения метаданных
 * видео/кружков из AES-256-CTR хранилища в памяти процесса (без IPC `ProxyFileDescriptor`).
 */
class VaultMediaDataSource(
    private val source: SeekableAesCtrSource
) : android.media.MediaDataSource() {

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (position >= source.size) return -1
        val toRead = minOf(size.toLong(), source.size - position).toInt()
        if (toRead <= 0) return 0
        val tmp = if (offset == 0) buffer else ByteArray(toRead)
        val n = source.readAt(position, toRead, tmp)
        if (n <= 0) return -1
        if (offset != 0) {
            System.arraycopy(tmp, 0, buffer, offset, n)
        }
        return n
    }

    override fun getSize(): Long = source.size

    override fun close() {
        source.close()
    }
}
