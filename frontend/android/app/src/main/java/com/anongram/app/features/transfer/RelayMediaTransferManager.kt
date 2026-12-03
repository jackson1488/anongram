package com.anongram.app.features.transfer

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.os.Build
import android.provider.MediaStore
import android.util.Base64
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateMapOf
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.core.db.schema.chats.ChatsDbDao
import com.anongram.app.core.db.schema.core.SecureKvDao
import com.anongram.app.features.auth.data.crypto.KeyGenerator
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import com.anongram.app.features.auth.data.remote.AuthRemoteApi
import com.anongram.app.features.chats.media.data.MediaVaultCategory
import com.anongram.app.features.chats.media.data.MediaVaultManager
import com.anongram.app.features.settings.data_storage.data.AutoDownloadPreferences
import com.anongram.app.features.settings.data_storage.data.NetworkTrafficTracker
import com.anongram.app.features.settings.data_storage.data.TrafficCategory
import com.anongram.app.features.transfer.streaming.ChunkedE2eeMediaCodec
import com.anongram.app.features.transfer.streaming.StreamingRelayMediaDataSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

data class EphemeralMediaDescriptor(
    val fileId: String,
    val blobId: String,
    val mediaKeyB64: String,
    val categoryFolder: String,
    val mimeType: String,
    val durationMs: Long,
    val sizeBytes: Long,
    val thumbB64: String = "",
    val chatId: String = "",
    val myPublicId: String = ""
)

data class PendingMediaUiState(
    val descriptor: EphemeralMediaDescriptor,
    val isDownloading: Boolean = false,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = descriptor.sizeBytes
) {
    val progress: Float
        get() = if (totalBytes > 0L) (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
}

/**
 * Хранилище и Compose-реестр медиафайлов, ожидающих ручной/потоковой загрузки
 * с ретранслятора (с учётом настроек автозагрузки и микро-превью под блюром).
 */
object PendingMediaDownloadStore {
    private const val DB_KEY_PENDING = "transfer.pending_media_downloads_v2"
    private val uiStates = mutableStateMapOf<String, PendingMediaUiState>()
    private val map = ConcurrentHashMap<String, EphemeralMediaDescriptor>()

    @Volatile
    private var hydrated = false

    fun ensureHydrated() {
        if (hydrated || !AnonGramEncryptedDb.isUnlocked()) return
        hydrated = true
        val raw = SecureKvDao.get(DB_KEY_PENDING) ?: return
        runCatching {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val d = EphemeralMediaDescriptor(
                    fileId = o.optString("fileId"),
                    blobId = o.optString("blobId"),
                    mediaKeyB64 = o.optString("mediaKeyB64"),
                    categoryFolder = o.optString("category", "files"),
                    mimeType = o.optString("mimeType", "application/octet-stream"),
                    durationMs = o.optLong("durationMs", 0L),
                    sizeBytes = o.optLong("sizeBytes", 0L),
                    thumbB64 = o.optString("thumbB64", ""),
                    chatId = o.optString("chatId"),
                    myPublicId = o.optString("myPublicId")
                )
                if (d.fileId.isNotBlank() && d.blobId.isNotBlank()) {
                    map[d.fileId] = d
                    uiStates[d.fileId] = PendingMediaUiState(d, isDownloading = false)
                }
            }
        }
    }

    fun resetMemory() {
        hydrated = false
        map.clear()
        uiStates.clear()
    }

    fun enqueue(descriptor: EphemeralMediaDescriptor) {
        ensureHydrated()
        map[descriptor.fileId] = descriptor
        uiStates[descriptor.fileId] = PendingMediaUiState(descriptor, isDownloading = false)
        persist()
    }

    fun setDownloading(
        fileId: String,
        downloading: Boolean,
        downloadedBytes: Long = uiStates[fileId]?.downloadedBytes ?: 0L,
        totalBytes: Long = uiStates[fileId]?.totalBytes ?: map[fileId]?.sizeBytes ?: 0L
    ) {
        val desc = map[fileId] ?: return
        uiStates[fileId] = PendingMediaUiState(
            descriptor = desc,
            isDownloading = downloading,
            downloadedBytes = downloadedBytes.coerceAtLeast(0L),
            totalBytes = totalBytes.coerceAtLeast(desc.sizeBytes)
        )
    }

    fun remove(fileId: String) {
        map.remove(fileId)
        uiStates.remove(fileId)
        persist()
    }

    fun get(fileId: String): EphemeralMediaDescriptor? {
        ensureHydrated()
        return map[fileId]
    }

    @Composable
    fun rememberState(fileId: String?): PendingMediaUiState? {
        if (fileId.isNullOrBlank()) return null
        ensureHydrated()
        return uiStates[fileId]
    }

    private fun persist() {
        if (!AnonGramEncryptedDb.isUnlocked()) return
        val arr = JSONArray()
        map.values.forEach { d ->
            arr.put(
                JSONObject().apply {
                    put("fileId", d.fileId)
                    put("blobId", d.blobId)
                    put("mediaKeyB64", d.mediaKeyB64)
                    put("category", d.categoryFolder)
                    put("mimeType", d.mimeType)
                    put("durationMs", d.durationMs)
                    put("sizeBytes", d.sizeBytes)
                    if (d.thumbB64.isNotBlank()) put("thumbB64", d.thumbB64)
                    put("chatId", d.chatId)
                    put("myPublicId", d.myPublicId)
                }
            )
        }
        SecureKvDao.put(DB_KEY_PENDING, arr.toString())
    }
}

/**
 * Быстрый zero-knowledge E2EE-транспорт для фото, видео, голосовых и файлов:
 * - Шифрует чанками по 256 КБ (`ChunkedE2eeMediaCodec`) для реального стриминга по HTTP Range;
 * - Генерирует микро-превью (`thumbB64`, 24×24 JPEG) для красивого размытия фото/видео до скачивания;
 * - Учитывает трафик в `NetworkTrafficTracker` и автосохранение в системную галерею.
 */
object RelayMediaTransferManager {

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val secureRandom = SecureRandom()
    private val activeDownloads = ConcurrentHashMap<String, Boolean>()

    fun openStreamingOrVaultDataSource(context: Context, uriOrFileId: String?): MediaDataSource? {
        if (uriOrFileId.isNullOrBlank()) return null
        MediaVaultManager.openMediaDataSource(uriOrFileId)?.let { return it }
        val fileId = MediaVaultManager.extractFileId(uriOrFileId) ?: return null
        AutoDownloadPreferences.ensureLoaded(context)
        if (!AutoDownloadPreferences.state.value.streamingEnabled) return null
        val desc = PendingMediaDownloadStore.get(fileId) ?: return null
        return StreamingRelayMediaDataSource(context, desc)
    }

    fun canStreamUri(context: Context, uriOrFileId: String?): Boolean {
        if (uriOrFileId.isNullOrBlank()) return false
        val fileId = MediaVaultManager.extractFileId(uriOrFileId) ?: return false
        if (MediaVaultManager.getIndexedMetadata(fileId) != null) return false
        AutoDownloadPreferences.ensureLoaded(context)
        return AutoDownloadPreferences.state.value.streamingEnabled &&
            PendingMediaDownloadStore.get(fileId) != null
    }

    fun generateMicroThumbB64(
        context: Context,
        plainBytes: ByteArray,
        isVideo: Boolean,
        vaultUri: String? = null
    ): String {
        return runCatching {
            val srcBmp: Bitmap? = if (isVideo) {
                val mmr = MediaMetadataRetriever()
                try {
                    val ds = vaultUri?.let { MediaVaultManager.openMediaDataSource(it) }
                    if (ds != null) {
                        mmr.setDataSource(ds)
                    } else {
                        val tmp = File.createTempFile("ag_vthumb_", ".mp4", context.cacheDir)
                        try {
                            tmp.writeBytes(plainBytes.copyOf(minOf(plainBytes.size, 2 * 1024 * 1024)))
                            mmr.setDataSource(tmp.absolutePath)
                        } finally {
                            tmp.delete()
                        }
                    }
                    mmr.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                        ?: mmr.frameAtTime
                } finally {
                    runCatching { mmr.release() }
                }
            } else {
                val opts = BitmapFactory.Options().apply { inSampleSize = 8 }
                BitmapFactory.decodeByteArray(plainBytes, 0, plainBytes.size, opts)
                    ?: BitmapFactory.decodeByteArray(plainBytes, 0, plainBytes.size)
            }
            if (srcBmp == null) return ""
            val w = srcBmp.width.coerceAtLeast(1)
            val h = srcBmp.height.coerceAtLeast(1)
            val maxDim = 28f
            val scale = (maxDim / maxOf(w, h).toFloat()).coerceAtMost(1f)
            val dstW = (w * scale).toInt().coerceAtLeast(1)
            val dstH = (h * scale).toInt().coerceAtLeast(1)
            val tiny = Bitmap.createScaledBitmap(srcBmp, dstW, dstH, true)
            val out = ByteArrayOutputStream()
            tiny.compress(Bitmap.CompressFormat.JPEG, 55, out)
            if (tiny !== srcBmp) tiny.recycle()
            srcBmp.recycle()
            Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        }.getOrDefault("")
    }

    suspend fun uploadEncryptedBlob(
        context: Context,
        publicId: String,
        deviceIdHex: String,
        ed25519Seed: ByteArray,
        plainBytes: ByteArray,
        fileId: String,
        categoryFolder: String,
        mimeType: String,
        durationMs: Long,
        expectedAcks: Int,
        thumbB64: String = ""
    ): EphemeralMediaDescriptor? {
        if (plainBytes.isEmpty() || ed25519Seed.size != 32) return null
        val keyBytes = ByteArray(32).also { secureRandom.nextBytes(it) }
        val sealed = runCatching {
            ChunkedE2eeMediaCodec.encryptChunked(plainBytes, keyBytes)
        }.getOrNull() ?: return null

        val nonce = AuthRemoteApi.fetchChallenge(context, publicId, "media_upload").getOrNull() ?: return null
        val acks = expectedAcks.coerceIn(1, 32)
        val authMsg = KeyGenerator.buildAuthSigningMessage(
            action = "media_upload",
            publicId = publicId,
            nonce = nonce,
            extra = "${sealed.size}:$acks"
        )
        val sigHex = KeyGenerator.bytesToHex(KeyGenerator.signEd25519(ed25519Seed, authMsg))
        val blobId = AuthRemoteApi.uploadEncryptedMedia(
            context = context,
            publicId = publicId,
            deviceIdHex = deviceIdHex,
            nonce = nonce,
            signatureHex = sigHex,
            expectedAcks = acks,
            cipherBytes = sealed
        ).getOrNull() ?: return null

        val cat = MediaVaultCategory.entries.firstOrNull { it.folderName == categoryFolder }
            ?: MediaVaultCategory.FILES
        NetworkTrafficTracker.recordSent(context, TrafficCategory.fromVaultCategory(cat), sealed.size.toLong())

        return EphemeralMediaDescriptor(
            fileId = fileId,
            blobId = blobId,
            mediaKeyB64 = Base64.encodeToString(keyBytes, Base64.NO_WRAP),
            categoryFolder = categoryFolder,
            mimeType = mimeType,
            durationMs = durationMs,
            sizeBytes = plainBytes.size.toLong(),
            thumbB64 = thumbB64
        )
    }

    suspend fun downloadAndStoreBlob(
        context: Context,
        descriptor: EphemeralMediaDescriptor
    ): Boolean {
        if (MediaVaultManager.getIndexedMetadata(descriptor.fileId) != null) {
            PendingMediaDownloadStore.remove(descriptor.fileId)
            return true
        }
        if (activeDownloads.putIfAbsent(descriptor.fileId, true) != null) return false
        PendingMediaDownloadStore.setDownloading(descriptor.fileId, true, 0L, descriptor.sizeBytes)
        return try {
            val keyBytes = Base64.decode(descriptor.mediaKeyB64, Base64.NO_WRAP)
            val cat = MediaVaultCategory.entries.firstOrNull { it.folderName == descriptor.categoryFolder }
                ?: MediaVaultCategory.FILES
            val trafficCat = TrafficCategory.fromVaultCategory(cat)

            val plain: ByteArray? = downloadChunkedWithProgress(context, descriptor, keyBytes, trafficCat)
                ?: run {
                    val sealed = AuthRemoteApi.downloadEncryptedMedia(context, descriptor.blobId).getOrNull()
                        ?: return false
                    NetworkTrafficTracker.recordReceived(context, trafficCat, sealed.size.toLong())
                    ChunkedE2eeMediaCodec.decryptAny(sealed, keyBytes)
                }
            if (plain == null) return false

            val storedUri = MediaVaultManager.encryptAndStore(
                context = context,
                chatId = descriptor.chatId.ifBlank { "0" },
                category = cat,
                source = ByteArrayInputStream(plain),
                mimeType = descriptor.mimeType,
                durationMs = descriptor.durationMs,
                fileId = descriptor.fileId
            )
            if (storedUri == null) return false
            PendingMediaDownloadStore.remove(descriptor.fileId)

            // Автосохранение входящего фото/видео в галерею, если включено в настройках
            if (cat == MediaVaultCategory.PHOTO || cat == MediaVaultCategory.VIDEO) {
                val meta = ChatsDbDao.loadAllChatMeta()[descriptor.chatId]
                val isGroup = meta?.chatType?.startsWith("group") == true
                if (AutoDownloadPreferences.shouldSaveToGallery(context, isGroup)) {
                    saveBytesToSystemGallery(context, plain, cat == MediaVaultCategory.VIDEO, descriptor.fileId)
                }
            }

            val myPid = descriptor.myPublicId.ifBlank {
                KeystoreVault(context).loadIdentity()?.publicId?.lowercase().orEmpty()
            }
            if (myPid.isNotBlank()) {
                AuthRemoteApi.ackEncryptedMedia(context, descriptor.blobId, myPid)
            }
            if (descriptor.chatId.isNotBlank()) {
                ChatsDbDao.notifyChatUpdated(descriptor.chatId)
            }
            true
        } finally {
            PendingMediaDownloadStore.setDownloading(descriptor.fileId, false)
            activeDownloads.remove(descriptor.fileId)
        }
    }

    private suspend fun downloadChunkedWithProgress(
        context: Context,
        descriptor: EphemeralMediaDescriptor,
        key32: ByteArray,
        trafficCat: TrafficCategory
    ): ByteArray? {
        val hdrBytes = AuthRemoteApi.downloadEncryptedMediaRange(
            context,
            descriptor.blobId,
            0L,
            (ChunkedE2eeMediaCodec.HEADER_BYTES - 1).toLong()
        ).getOrNull() ?: return null
        val hdr = ChunkedE2eeMediaCodec.parseHeader(hdrBytes) ?: return null
        NetworkTrafficTracker.recordReceived(context, trafficCat, hdrBytes.size.toLong())
        val out = ByteArrayOutputStream(hdr.plainTotalLen.toInt().coerceAtLeast(0))
        var done = 0L
        for (i in 0 until hdr.chunkCount) {
            val range = hdr.cipherRangeForChunk(i)
            val encChunk = AuthRemoteApi.downloadEncryptedMediaRange(
                context,
                descriptor.blobId,
                range.first,
                range.last
            ).getOrNull() ?: return null
            NetworkTrafficTracker.recordReceived(context, trafficCat, encChunk.size.toLong())
            val plainChunk = ChunkedE2eeMediaCodec.decryptSingleChunk(encChunk, key32, i) ?: return null
            out.write(plainChunk)
            done += plainChunk.size
            PendingMediaDownloadStore.setDownloading(descriptor.fileId, true, done, hdr.plainTotalLen)
        }
        return out.toByteArray()
    }

    private fun saveBytesToSystemGallery(
        context: Context,
        bytes: ByteArray,
        isVideo: Boolean,
        fileId: String
    ) {
        runCatching {
            val ext = if (isVideo) "mp4" else "jpg"
            val mime = if (isVideo) "video/mp4" else "image/jpeg"
            val collection = if (isVideo) {
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            } else {
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            }
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "AnonGram_${fileId.take(10)}.$ext")
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(
                        MediaStore.MediaColumns.RELATIVE_PATH,
                        if (isVideo) "Movies/AnonGram" else "Pictures/AnonGram"
                    )
                }
            }
            val uri = context.contentResolver.insert(collection, values) ?: return
            context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
        }
    }

    fun downloadPendingByFileId(context: Context, fileId: String) {
        val desc = PendingMediaDownloadStore.get(fileId) ?: return
        val appCtx = context.applicationContext
        ioScope.launch {
            downloadAndStoreBlob(appCtx, desc)
        }
    }
}
