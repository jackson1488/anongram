package com.anongram.app.features.transfer.streaming

import android.content.Context
import android.media.MediaDataSource
import android.util.Base64
import android.util.LruCache
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.core.db.schema.chats.ChatsDbDao
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import com.anongram.app.features.auth.data.remote.AuthRemoteApi
import com.anongram.app.features.chats.media.data.MediaVaultCategory
import com.anongram.app.features.chats.media.data.MediaVaultManager
import com.anongram.app.features.settings.data_storage.data.NetworkTrafficTracker
import com.anongram.app.features.settings.data_storage.data.TrafficCategory
import com.anongram.app.features.transfer.EphemeralMediaDescriptor
import com.anongram.app.features.transfer.PendingMediaDownloadStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

/**
 * Общий реестр активных дисковых потоковых кэшей по `fileId`, чтобы `MediaMetadataRetriever`,
 * `MediaPlayer` и повторное открытие видео делили уже загруженные чанки и не дублировали Range-запросы.
 */
internal object StreamingChunkSessionRegistry {
    private val sessions = ConcurrentHashMap<String, StreamChunkSession>()

    init {
        AnonGramEncryptedDb.addScopeResetListener { _, _ ->
            sessions.values.forEach { it.release() }
            sessions.clear()
        }
    }

    fun acquire(context: Context, descriptor: EphemeralMediaDescriptor): StreamChunkSession {
        return sessions.computeIfAbsent(descriptor.fileId) {
            StreamChunkSession(context.applicationContext, descriptor) {
                sessions.remove(descriptor.fileId)
            }
        }
    }

    fun release(fileId: String) {
        sessions.remove(fileId)?.release()
    }

    fun getBufferedEndFraction(fileId: String?, fromFraction: Float): Float {
        if (fileId.isNullOrBlank()) return 0f
        return sessions[fileId]?.getBufferedEndFraction(fromFraction) ?: 0f
    }
}

internal class StreamChunkSession(
    private val appCtx: Context,
    private val descriptor: EphemeralMediaDescriptor,
    private val onFinished: () -> Unit
) {
    private val key32: ByteArray = Base64.decode(descriptor.mediaKeyB64, Base64.NO_WRAP)
    private val prefetchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val streamDir = File(appCtx.cacheDir, "stream_cache").apply { mkdirs() }
    private val safeName = descriptor.fileId.replace(Regex("[^a-zA-Z0-9._-]"), "_")
    private val cacheFile = File(streamDir, "${safeName}.dat")
    private val legacyFile = File(streamDir, "${safeName}.legacy")

    private var raf: RandomAccessFile? = null
    private val diskIoLock = Any()

    // Горячий LRU на ~6 МБ (24 чанка по 256 КБ) для мгновенных мелких readAt без дискового I/O
    private val ramLru = object : LruCache<Int, ByteArray>(24) {}
    private var completedChunks: BooleanArray = BooleanArray(0)
    private val completedLock = Any()
    private val completedCount = AtomicInteger(0)
    private val downloadedBytes = AtomicLong(0L)

    // Singleflight для исключения двойного скачивания одного чанка разными потоками
    private val inFlight = ConcurrentHashMap<Int, CompletableDeferred<ByteArray?>>()

    // Приоритетная позиция перемотки и поколение seek:
    // при скачке воспроизведения (например, с 5-й минуты на 20-ю) префетч немедленно перепрыгивает туда.
    private val focusChunkIndex = AtomicInteger(0)
    private val lastReadChunkIndex = AtomicInteger(-1)
    private val seekEpoch = AtomicLong(0L)

    private val initLock = Any()
    @Volatile
    private var header: ChunkedE2eeMediaCodec.Header? = null
    @Volatile
    private var isLegacyMonolith = false
    @Volatile
    private var legacySize = 0L
    private var prefetchJob: Job? = null
    private val finalizedToVault = AtomicBoolean(false)
    private val released = AtomicBoolean(false)

    private val vaultCat: MediaVaultCategory =
        MediaVaultCategory.entries.firstOrNull { it.folderName == descriptor.categoryFolder }
            ?: MediaVaultCategory.VIDEO
    private val trafficCat: TrafficCategory = TrafficCategory.fromVaultCategory(vaultCat)

    companion object {
        private const val SEEK_BURST_CHUNKS = 6     // ~1.5 МБ сразу при скачке/перемотке
        private const val PREFETCH_BATCH_CHUNKS = 8 // ~2 МБ за один HTTP Range в префетче
        private const val LOOKAHEAD_WINDOW_CHUNKS = 32 // ~8 МБ вперёд от точки просмотра
    }

    private suspend fun downloadRangeWithRetry(startByte: Long, endByte: Long): ByteArray? {
        for (attempt in 1..3) {
            if (released.get()) return null
            val bytes = AuthRemoteApi.downloadEncryptedMediaRange(
                appCtx,
                descriptor.blobId,
                startByte,
                endByte
            ).getOrNull()
            if (bytes != null) return bytes
            if (attempt < 3 && !released.get() &&
                com.anongram.app.features.settings.dev.data.DevModeStore.isNetworkEnabled(appCtx)
            ) {
                delay(350L * attempt)
            }
        }
        return null
    }

    fun ensureInitialized(): Boolean {
        if (header != null || isLegacyMonolith) return true
        synchronized(initLock) {
            if (header != null || isLegacyMonolith) return true
            if (released.get()) return false

            com.anongram.app.features.transfer.RelayMediaTransferManager
                .cancelCompetingBackgroundDownloadForStream(descriptor.fileId)

            val hdrBytes = runBlocking {
                downloadRangeWithRetry(0L, (ChunkedE2eeMediaCodec.HEADER_BYTES - 1).toLong())
            } ?: return false
            NetworkTrafficTracker.recordReceived(appCtx, trafficCat, hdrBytes.size.toLong())

            val parsed = ChunkedE2eeMediaCodec.parseHeader(hdrBytes)
            if (parsed != null) {
                runCatching {
                    synchronized(diskIoLock) {
                        val r = RandomAccessFile(cacheFile, "rw")
                        r.setLength(parsed.plainTotalLen)
                        raf = r
                    }
                    synchronized(completedLock) {
                        completedChunks = BooleanArray(parsed.chunkCount)
                    }
                }.onFailure { return false }

                header = parsed
                PendingMediaDownloadStore.setDownloading(
                    fileId = descriptor.fileId,
                    downloading = true,
                    downloadedBytes = 0L,
                    totalBytes = parsed.plainTotalLen
                )
                startOrEnsurePrefetch(parsed)
                return true
            }

            // Фолбэк для старых не-чанковых блобов (потоково на диск без OOM)
            val tmpEnc = File(streamDir, "${safeName}.enc_tmp")
            return try {
                val downloaded = runBlocking {
                    AuthRemoteApi.downloadEncryptedMediaToFile(appCtx, descriptor.blobId, tmpEnc).getOrNull()
                } ?: return false
                NetworkTrafficTracker.recordReceived(appCtx, trafficCat, downloaded.length())
                val encBytes = downloaded.readBytes()
                val plain = ChunkedE2eeMediaCodec.decryptAny(encBytes, key32) ?: return false
                legacyFile.writeBytes(plain)
                legacySize = plain.size.toLong()
                synchronized(diskIoLock) {
                    raf = RandomAccessFile(legacyFile, "r")
                }
                isLegacyMonolith = true
                finalizeFileToVaultAsync(legacyFile)
                true
            } finally {
                tmpEnc.delete()
            }
        }
    }

    fun getSize(): Long {
        if (!ensureInitialized()) return descriptor.sizeBytes.coerceAtLeast(0L)
        return if (isLegacyMonolith) legacySize else (header?.plainTotalLen ?: descriptor.sizeBytes.coerceAtLeast(0L))
    }

    /**
     * Возвращает границу непрерывно буферизованного участка [fromFraction .. bufferedEndFraction]
     * для отображения серой полосы предзагрузки на таймлайне при стриминге.
     */
    fun getBufferedEndFraction(fromFraction: Float): Float {
        if (finalizedToVault.get() || isLegacyMonolith) return 1f
        val hdr = header ?: return 0f
        val count = hdr.chunkCount
        if (count <= 0) return 0f
        val cur = (fromFraction.coerceIn(0f, 1f) * count).toInt().coerceIn(0, count - 1)
        var lastContiguous = cur - 1
        synchronized(completedLock) {
            if (completedChunks.size < count) return 0f
            for (i in cur until count) {
                if (!completedChunks[i]) break
                lastContiguous = i
            }
        }
        return if (lastContiguous < cur) {
            fromFraction.coerceIn(0f, 1f)
        } else {
            ((lastContiguous + 1).toFloat() / count.toFloat()).coerceIn(0f, 1f)
        }
    }

    fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (size <= 0 || released.get()) return if (size <= 0) 0 else -1
        if (!ensureInitialized()) return -1

        if (isLegacyMonolith) {
            if (position < 0L || position >= legacySize) return -1
            val toRead = minOf(size.toLong(), legacySize - position).toInt()
            synchronized(diskIoLock) {
                val r = raf ?: return -1
                r.seek(position)
                var done = 0
                while (done < toRead) {
                    val n = r.read(buffer, offset + done, toRead - done)
                    if (n <= 0) break
                    done += n
                }
                return if (done > 0) done else -1
            }
        }

        val hdr = header ?: return -1
        if (position < 0L || position >= hdr.plainTotalLen) return -1
        val maxReadable = minOf(size.toLong(), hdr.plainTotalLen - position).toInt()
        val firstNeededChunk = (position / hdr.chunkSize).toInt()

        // Отслеживаем скачок курсора воспроизведения (перемотку) и мгновенно сдвигаем фокус префетчера
        val prevChunk = lastReadChunkIndex.getAndSet(firstNeededChunk)
        focusChunkIndex.set(firstNeededChunk)
        if (prevChunk >= 0 && abs(firstNeededChunk - prevChunk) >= 2) {
            seekEpoch.incrementAndGet()
        }

        var copied = 0
        var curPos = position
        while (copied < maxReadable) {
            val chunkIdx = (curPos / hdr.chunkSize).toInt()
            val chunkOffset = (curPos % hdr.chunkSize).toInt()
            val chunk = getOrFetchChunk(hdr, chunkIdx, allowBurstAhead = true)
                ?: return if (copied > 0) copied else -1
            val avail = (chunk.size - chunkOffset).coerceAtLeast(0)
            if (avail == 0) break
            val take = minOf(maxReadable - copied, avail)
            System.arraycopy(chunk, chunkOffset, buffer, offset + copied, take)
            copied += take
            curPos += take
        }
        return if (copied > 0) copied else -1
    }

    private fun startOrEnsurePrefetch(hdr: ChunkedE2eeMediaCodec.Header) {
        if (prefetchJob?.isActive == true) return
        prefetchJob = prefetchScope.launch {
            while (!released.get() && completedCount.get() < hdr.chunkCount) {
                val epochAtStart = seekEpoch.get()
                val curFocus = focusChunkIndex.get().coerceIn(0, (hdr.chunkCount - 1).coerceAtLeast(0))

                // 1. Сначала ищем ближайший недостающий чанк начиная ОТ текущей точки просмотра вперёд
                val forwardStart = findNextMissingChunk(hdr, curFocus, hdr.chunkCount - 1)
                val targetStart = if (forwardStart >= 0) {
                    forwardStart
                } else {
                    // Если всё от текущей позиции до конца уже скачано — добираем пропуски с начала файла
                    findNextMissingChunk(hdr, 0, (curFocus - 1).coerceAtLeast(0))
                }
                if (targetStart < 0) break

                // Определяем размер непрерывного окна недостающих чанков (до PREFETCH_BATCH_CHUNKS)
                var targetEnd = targetStart
                val maxEnd = minOf(hdr.chunkCount - 1, targetStart + PREFETCH_BATCH_CHUNKS - 1)
                while (targetEnd < maxEnd && !isChunkDownloaded(targetEnd + 1) && !inFlight.containsKey(targetEnd + 1)) {
                    targetEnd++
                }

                // Не запускаем фоновый батч, если пользователь прямо сейчас прыгнул в другую точку
                if (seekEpoch.get() != epochAtStart) {
                    yield()
                    continue
                }

                // Пока смотрим текущую позицию — не даём задним чанкам (0..curFocus) забивать канал, если в окне +24 ещё качается
                fetchChunkRangeBatch(hdr, targetStart, targetEnd)
                yield()
            }

            if (completedCount.get() >= hdr.chunkCount) {
                finalizeFileToVaultAsync(cacheFile)
            }
        }
    }

    private fun findNextMissingChunk(hdr: ChunkedE2eeMediaCodec.Header, fromInclusive: Int, toInclusive: Int): Int {
        if (hdr.chunkCount <= 0 || fromInclusive > toInclusive) return -1
        synchronized(completedLock) {
            val safeFrom = fromInclusive.coerceIn(0, hdr.chunkCount - 1)
            val safeTo = toInclusive.coerceIn(0, hdr.chunkCount - 1)
            for (i in safeFrom..safeTo) {
                if (!completedChunks[i]) return i
            }
        }
        return -1
    }

    private fun isChunkDownloaded(idx: Int): Boolean = synchronized(completedLock) {
        idx in completedChunks.indices && completedChunks[idx]
    }

    private fun readChunkFromDisk(hdr: ChunkedE2eeMediaCodec.Header, idx: Int): ByteArray? {
        ramLru.get(idx)?.let { return it }
        if (!isChunkDownloaded(idx)) return null
        val len = hdr.plainLenForChunk(idx)
        if (len <= 0) return ByteArray(0)
        val out = ByteArray(len)
        synchronized(diskIoLock) {
            val r = raf ?: return null
            r.seek(idx.toLong() * hdr.chunkSize.toLong())
            var done = 0
            while (done < len) {
                val n = r.read(out, done, len - done)
                if (n <= 0) return null
                done += n
            }
        }
        ramLru.put(idx, out)
        return out
    }

    private fun storeChunkToDiskAndRam(hdr: ChunkedE2eeMediaCodec.Header, idx: Int, plain: ByteArray) {
        synchronized(diskIoLock) {
            val r = raf ?: return
            r.seek(idx.toLong() * hdr.chunkSize.toLong())
            r.write(plain)
        }
        ramLru.put(idx, plain)
        val isNew = synchronized(completedLock) {
            if (idx in completedChunks.indices && !completedChunks[idx]) {
                completedChunks[idx] = true
                true
            } else {
                false
            }
        }
        if (isNew) {
            completedCount.incrementAndGet()
            val done = downloadedBytes.addAndGet(plain.size.toLong())
            PendingMediaDownloadStore.setDownloading(
                fileId = descriptor.fileId,
                downloading = completedCount.get() < hdr.chunkCount,
                downloadedBytes = done,
                totalBytes = hdr.plainTotalLen
            )
            if (completedCount.get() >= hdr.chunkCount) {
                finalizeFileToVaultAsync(cacheFile)
            }
        }
    }

    private fun getOrFetchChunk(
        hdr: ChunkedE2eeMediaCodec.Header,
        idx: Int,
        allowBurstAhead: Boolean
    ): ByteArray? {
        readChunkFromDisk(hdr, idx)?.let { return it }

        // Проверяем, не качает ли этот чанк прямо сейчас другой поток / префетчер
        inFlight[idx]?.let { existing ->
            runBlocking { existing.await() }?.let { return it }
            readChunkFromDisk(hdr, idx)?.let { return it }
        }

        // Если это demand-seek к ещё не скачанной области (например, прыжок на 20-ю минуту),
        // сразу забираем 1 МБ батчем [idx .. idx+3] одним HTTP Range-запросом
        var endIdx = idx
        if (allowBurstAhead) {
            val cap = minOf(hdr.chunkCount - 1, idx + SEEK_BURST_CHUNKS - 1)
            while (endIdx < cap && !isChunkDownloaded(endIdx + 1) && !inFlight.containsKey(endIdx + 1)) {
                endIdx++
            }
        }
        fetchChunkRangeBatch(hdr, idx, endIdx)
        return readChunkFromDisk(hdr, idx)
    }

    private fun fetchChunkRangeBatch(hdr: ChunkedE2eeMediaCodec.Header, startIdx: Int, endIdx: Int) {
        if (startIdx > endIdx || startIdx < 0 || endIdx >= hdr.chunkCount) return
        val claimed = ArrayList<Pair<Int, CompletableDeferred<ByteArray?>>>(endIdx - startIdx + 1)
        for (i in startIdx..endIdx) {
            if (isChunkDownloaded(i)) break
            val def = CompletableDeferred<ByteArray?>()
            if (inFlight.putIfAbsent(i, def) == null) {
                claimed.add(i to def)
            } else {
                break
            }
        }
        if (claimed.isEmpty()) return

        val actualStart = claimed.first().first
        val actualEnd = claimed.last().first
        val rangeStart = hdr.cipherRangeForChunk(actualStart).first
        val rangeEnd = hdr.cipherRangeForChunk(actualEnd).last

        try {
            val cipherBatch = runBlocking {
                downloadRangeWithRetry(rangeStart, rangeEnd)
            }
            if (cipherBatch == null) {
                claimed.forEach { (_, def) -> def.complete(null) }
                return
            }
            NetworkTrafficTracker.recordReceived(appCtx, trafficCat, cipherBatch.size.toLong())

            var cursor = 0
            for ((chunkIdx, def) in claimed) {
                val expectedCipherLen = hdr.plainLenForChunk(chunkIdx) +
                    ChunkedE2eeMediaCodec.GCM_IV_BYTES +
                    ChunkedE2eeMediaCodec.GCM_TAG_BYTES
                if (cursor + expectedCipherLen > cipherBatch.size) {
                    def.complete(null)
                    continue
                }
                val slice = cipherBatch.copyOfRange(cursor, cursor + expectedCipherLen)
                cursor += expectedCipherLen
                val plain = ChunkedE2eeMediaCodec.decryptSingleChunk(slice, key32, chunkIdx)
                if (plain != null) {
                    storeChunkToDiskAndRam(hdr, chunkIdx, plain)
                }
                def.complete(plain)
            }
        } catch (_: Throwable) {
            claimed.forEach { (_, def) -> if (!def.isCompleted) def.complete(null) }
        } finally {
            claimed.forEach { (idx, def) ->
                if (!def.isCompleted) def.complete(null)
                inFlight.remove(idx, def)
            }
        }
    }

    private fun finalizeFileToVaultAsync(sourceFile: File) {
        if (!finalizedToVault.compareAndSet(false, true)) return
        prefetchScope.launch {
            runCatching {
                if (MediaVaultManager.getIndexedMetadata(descriptor.fileId) == null && sourceFile.exists()) {
                    synchronized(diskIoLock) {
                        runCatching { raf?.close() }
                        raf = null
                    }
                    FileInputStream(sourceFile).use { fis ->
                        MediaVaultManager.encryptAndStore(
                            context = appCtx,
                            chatId = descriptor.chatId.ifBlank { "0" },
                            category = vaultCat,
                            source = fis,
                            mimeType = descriptor.mimeType,
                            durationMs = descriptor.durationMs,
                            fileId = descriptor.fileId
                        )
                    }
                }
                PendingMediaDownloadStore.remove(descriptor.fileId)
                val myPid = descriptor.myPublicId.ifBlank {
                    KeystoreVault(appCtx).loadIdentity()?.publicId?.lowercase().orEmpty()
                }
                if (myPid.isNotBlank()) {
                    AuthRemoteApi.ackEncryptedMedia(appCtx, descriptor.blobId, myPid)
                }
                if (descriptor.chatId.isNotBlank()) {
                    ChatsDbDao.notifyChatUpdated(descriptor.chatId)
                }
            }
            cleanupDiskTemp()
            onFinished()
        }
    }

    private fun cleanupDiskTemp() {
        synchronized(diskIoLock) {
            runCatching { raf?.close() }
            raf = null
        }
        runCatching { if (cacheFile.exists()) cacheFile.delete() }
        runCatching { if (legacyFile.exists()) legacyFile.delete() }
    }

    fun release() {
        released.set(true)
        prefetchJob?.cancel()
        ramLru.evictAll()
        cleanupDiskTemp()
    }
}

/**
 * Потоковый `MediaDataSource` для E2EE-видео/аудио по HTTP Range:
 * - Читает и расшифровывает 256-КБ чанки по требованию с приоритетом текущей позиции перемотки;
 * - При скачке (например, с 5-й на 20-ю минуту) мгновенно переносит фокус загрузки и префетча;
 * - Хранит кэш на диске (без OOM на длинных видео) и финализирует файл в [MediaVaultManager].
 */
class StreamingRelayMediaDataSource(
    context: Context,
    descriptor: EphemeralMediaDescriptor
) : MediaDataSource() {

    private val session = StreamingChunkSessionRegistry.acquire(context, descriptor)

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int =
        session.readAt(position, buffer, offset, size)

    override fun getSize(): Long = session.getSize()

    override fun close() {
        // Дисковая сессия продолжает догружать чанки в MediaVault в фоне при активном просмотре/повторном открытии.
    }
}
