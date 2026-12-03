package com.anongram.app.features.transfer.streaming

import android.content.Context
import android.media.MediaDataSource
import android.util.Base64
import com.anongram.app.core.db.schema.chats.ChatsDbDao
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import com.anongram.app.features.auth.data.remote.AuthRemoteApi
import com.anongram.app.features.chats.media.data.MediaVaultCategory
import com.anongram.app.features.chats.media.data.MediaVaultManager
import com.anongram.app.features.settings.data_storage.data.NetworkTrafficTracker
import com.anongram.app.features.settings.data_storage.data.TrafficCategory
import com.anongram.app.features.transfer.EphemeralMediaDescriptor
import com.anongram.app.features.transfer.PendingMediaDownloadStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Реальный потоковый `MediaDataSource` для E2EE-видео и аудио в AnonGram:
 * - Загружает заголовок `AGST` и нужные 256-КБ чанки по HTTP `Range: bytes=...` на лету;
 * - Поддерживает мгновенную перемотку длинных видео (seek к `moov` и произвольным позициям);
 * - В фоне докачивает все чанки, кэширует в локальный `MediaVaultManager` и шлёт `/ack` на сервер.
 */
class StreamingRelayMediaDataSource(
    context: Context,
    private val descriptor: EphemeralMediaDescriptor
) : MediaDataSource() {

    private val appCtx = context.applicationContext
    private val key32: ByteArray = Base64.decode(descriptor.mediaKeyB64, Base64.NO_WRAP)
    private val chunkCache = ConcurrentHashMap<Int, ByteArray>()
    private val downloadedBytes = AtomicLong(0L)
    private val persistedToVault = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private val prefetchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var header: ChunkedE2eeMediaCodec.Header? = null

    @Volatile
    private var legacyPlainFallback: ByteArray? = null

    private val vaultCat: MediaVaultCategory =
        MediaVaultCategory.entries.firstOrNull { it.folderName == descriptor.categoryFolder }
            ?: MediaVaultCategory.VIDEO
    private val trafficCat: TrafficCategory = TrafficCategory.fromVaultCategory(vaultCat)

    private fun ensureInitialized(): Boolean {
        if (header != null || legacyPlainFallback != null) return true
        synchronized(this) {
            if (header != null || legacyPlainFallback != null) return true
            val hdrBytes = runBlocking {
                AuthRemoteApi.downloadEncryptedMediaRange(
                    appCtx,
                    descriptor.blobId,
                    0L,
                    (ChunkedE2eeMediaCodec.HEADER_BYTES - 1).toLong()
                ).getOrNull()
            } ?: return false
            NetworkTrafficTracker.recordReceived(appCtx, trafficCat, hdrBytes.size.toLong())

            val parsed = ChunkedE2eeMediaCodec.parseHeader(hdrBytes)
            if (parsed != null) {
                header = parsed
                PendingMediaDownloadStore.setDownloading(
                    fileId = descriptor.fileId,
                    downloading = true,
                    downloadedBytes = 0L,
                    totalBytes = parsed.plainTotalLen
                )
                startBackgroundPrefetch(parsed)
                return true
            }

            // Фолбэк для старых монолитных (не чанковых) блобов
            val full = runBlocking {
                AuthRemoteApi.downloadEncryptedMedia(appCtx, descriptor.blobId).getOrNull()
            } ?: return false
            NetworkTrafficTracker.recordReceived(appCtx, trafficCat, full.size.toLong())
            val plain = ChunkedE2eeMediaCodec.decryptAny(full, key32) ?: return false
            legacyPlainFallback = plain
            commitPlainToVaultAsync(plain)
            return true
        }
    }

    private fun startBackgroundPrefetch(hdr: ChunkedE2eeMediaCodec.Header) {
        prefetchScope.launch {
            for (idx in 0 until hdr.chunkCount) {
                if (closed.get() && chunkCache.size == 0) break
                fetchChunkIfNeeded(hdr, idx)
            }
            tryFinalizeToVault(hdr)
        }
    }

    private fun fetchChunkIfNeeded(hdr: ChunkedE2eeMediaCodec.Header, idx: Int): ByteArray? {
        chunkCache[idx]?.let { return it }
        val range = hdr.cipherRangeForChunk(idx)
        val encBytes = runBlocking {
            AuthRemoteApi.downloadEncryptedMediaRange(
                appCtx,
                descriptor.blobId,
                range.first,
                range.last
            ).getOrNull()
        } ?: return null
        NetworkTrafficTracker.recordReceived(appCtx, trafficCat, encBytes.size.toLong())
        val plain = ChunkedE2eeMediaCodec.decryptSingleChunk(encBytes, key32, idx) ?: return null
        if (chunkCache.putIfAbsent(idx, plain) == null) {
            val done = downloadedBytes.addAndGet(plain.size.toLong())
            PendingMediaDownloadStore.setDownloading(
                fileId = descriptor.fileId,
                downloading = done < hdr.plainTotalLen,
                downloadedBytes = done,
                totalBytes = hdr.plainTotalLen
            )
            if (chunkCache.size >= hdr.chunkCount) {
                tryFinalizeToVault(hdr)
            }
        }
        return plain
    }

    private fun tryFinalizeToVault(hdr: ChunkedE2eeMediaCodec.Header) {
        if (chunkCache.size < hdr.chunkCount) return
        if (!persistedToVault.compareAndSet(false, true)) return
        prefetchScope.launch {
            runCatching {
                val out = ByteArrayOutputStream(hdr.plainTotalLen.toInt().coerceAtLeast(0))
                for (i in 0 until hdr.chunkCount) {
                    val c = chunkCache[i] ?: return@runCatching
                    out.write(c)
                }
                commitPlainToVault(out.toByteArray())
            }
        }
    }

    private fun commitPlainToVaultAsync(plain: ByteArray) {
        if (!persistedToVault.compareAndSet(false, true)) return
        prefetchScope.launch { commitPlainToVault(plain) }
    }

    private suspend fun commitPlainToVault(plain: ByteArray) {
        if (MediaVaultManager.getIndexedMetadata(descriptor.fileId) == null) {
            MediaVaultManager.encryptAndStore(
                context = appCtx,
                chatId = descriptor.chatId.ifBlank { "0" },
                category = vaultCat,
                source = ByteArrayInputStream(plain),
                mimeType = descriptor.mimeType,
                durationMs = descriptor.durationMs,
                fileId = descriptor.fileId
            )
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

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (size <= 0) return 0
        if (!ensureInitialized()) return -1

        legacyPlainFallback?.let { plain ->
            if (position >= plain.size) return -1
            val toCopy = minOf(size, (plain.size - position).toInt())
            System.arraycopy(plain, position.toInt(), buffer, offset, toCopy)
            return toCopy
        }

        val hdr = header ?: return -1
        if (position >= hdr.plainTotalLen) return -1
        val maxReadable = minOf(size.toLong(), hdr.plainTotalLen - position).toInt()
        var copied = 0
        var curPos = position
        while (copied < maxReadable) {
            val chunkIdx = (curPos / hdr.chunkSize).toInt()
            val chunkOffset = (curPos % hdr.chunkSize).toInt()
            val chunk = fetchChunkIfNeeded(hdr, chunkIdx) ?: return if (copied > 0) copied else -1
            val avail = (chunk.size - chunkOffset).coerceAtLeast(0)
            if (avail == 0) break
            val take = minOf(maxReadable - copied, avail)
            System.arraycopy(chunk, chunkOffset, buffer, offset + copied, take)
            copied += take
            curPos += take
        }
        return if (copied > 0) copied else -1
    }

    override fun getSize(): Long {
        if (!ensureInitialized()) return descriptor.sizeBytes.coerceAtLeast(0L)
        legacyPlainFallback?.let { return it.size.toLong() }
        return header?.plainTotalLen ?: descriptor.sizeBytes.coerceAtLeast(0L)
    }

    override fun close() {
        closed.set(true)
    }
}
