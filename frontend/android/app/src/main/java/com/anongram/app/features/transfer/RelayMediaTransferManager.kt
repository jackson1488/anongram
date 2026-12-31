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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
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
) {
    fun hasValidReference(): Boolean = MediaVaultManager.isValidFileId(fileId) &&
        blobId.matches(Regex("[0-9a-f]{32}")) && mediaKeyB64.isNotBlank()
}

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
    private val uiStatesFlow = MutableStateFlow<Map<String, PendingMediaUiState>>(emptyMap())
    private val map = ConcurrentHashMap<String, EphemeralMediaDescriptor>()

    @Volatile
    private var hydrated = false

    init {
        AnonGramEncryptedDb.addScopeResetListener { _, unlocked ->
            resetMemory()
            if (unlocked) {
                ensureHydrated()
            }
        }
    }

    @Synchronized
    fun ensureHydrated() {
        if (hydrated || !AnonGramEncryptedDb.isUnlocked()) return
        hydrated = true
        val raw = SecureKvDao.get(DB_KEY_PENDING) ?: return
        runCatching {
            val arr = JSONArray(raw)
            val loadedMap = LinkedHashMap<String, PendingMediaUiState>()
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
                if (d.hasValidReference()) {
                    map[d.fileId] = d
                    loadedMap[d.fileId] = PendingMediaUiState(d, isDownloading = false)
                }
            }
            if (loadedMap.isNotEmpty()) {
                uiStatesFlow.value = loadedMap
            }
        }
    }

    @Synchronized
    fun resetMemory() {
        hydrated = false
        map.clear()
        uiStatesFlow.value = emptyMap()
    }

    fun enqueue(descriptor: EphemeralMediaDescriptor) {
        if (!descriptor.hasValidReference()) return
        ensureHydrated()
        map[descriptor.fileId] = descriptor
        val cur = uiStatesFlow.value.toMutableMap()
        val prev = cur[descriptor.fileId]
        if (prev == null || !prev.isDownloading) {
            cur[descriptor.fileId] = PendingMediaUiState(descriptor, isDownloading = false)
            uiStatesFlow.value = cur
        }
        persist()
    }

    fun setDownloading(
        fileId: String,
        downloading: Boolean,
        downloadedBytes: Long = uiStatesFlow.value[fileId]?.downloadedBytes ?: 0L,
        totalBytes: Long = uiStatesFlow.value[fileId]?.totalBytes ?: map[fileId]?.sizeBytes ?: 0L
    ) {
        val desc = map[fileId] ?: return
        val cur = uiStatesFlow.value.toMutableMap()
        cur[fileId] = PendingMediaUiState(
            descriptor = desc,
            isDownloading = downloading,
            downloadedBytes = downloadedBytes.coerceAtLeast(0L),
            totalBytes = totalBytes.coerceAtLeast(desc.sizeBytes)
        )
        uiStatesFlow.value = cur
    }

    fun remove(fileId: String) {
        map.remove(fileId)
        val cur = uiStatesFlow.value.toMutableMap()
        if (cur.remove(fileId) != null) {
            uiStatesFlow.value = cur
        }
        persist()
    }

    fun get(fileId: String): EphemeralMediaDescriptor? {
        ensureHydrated()
        return map[fileId]
    }

    fun currentProgress(fileId: String): Float = uiStatesFlow.value[fileId]?.progress ?: 0f

    fun listAll(): List<EphemeralMediaDescriptor> {
        ensureHydrated()
        return map.values.toList()
    }

    @Composable
    fun rememberState(fileId: String?): PendingMediaUiState? {
        if (fileId.isNullOrBlank()) return null
        ensureHydrated()
        val states by uiStatesFlow.collectAsState()
        return states[fileId]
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
    private val activeDownloadJobs = ConcurrentHashMap<String, kotlinx.coroutines.Job>()
    private val activeDownloadConnections = ConcurrentHashMap<String, java.net.HttpURLConnection>()
    private val cancelledDownloads = ConcurrentHashMap<String, Boolean>()

    fun isDownloadCancelled(fileId: String?): Boolean {
        if (fileId.isNullOrBlank()) return false
        return cancelledDownloads[fileId] == true
    }

    fun attachDownloadConnection(fileId: String?, conn: java.net.HttpURLConnection) {
        if (fileId.isNullOrBlank()) return
        if (isDownloadCancelled(fileId)) {
            runCatching { conn.disconnect() }
            return
        }
        activeDownloadConnections[fileId] = conn
    }

    fun detachDownloadConnection(fileId: String?, conn: java.net.HttpURLConnection) {
        if (fileId.isNullOrBlank()) return
        activeDownloadConnections.remove(fileId, conn)
    }

    fun cancelDownload(fileId: String) {
        if (fileId.isBlank()) return
        cancelledDownloads[fileId] = true
        activeDownloadJobs.remove(fileId)?.cancel()
        activeDownloadConnections.remove(fileId)?.let { conn ->
            runCatching { conn.disconnect() }
        }
        activeDownloads.remove(fileId)
        val total = PendingMediaDownloadStore.get(fileId)?.sizeBytes ?: 0L
        PendingMediaDownloadStore.setDownloading(fileId, false, 0L, total)
    }

    /**
     * Отменяет последовательную фоновую загрузку при старте потокового воспроизведения,
     * чтобы не дублировать HTTP-трафик и позволить StreamChunkSession догрузить чанки в MediaVault.
     */
    fun cancelCompetingBackgroundDownloadForStream(fileId: String) {
        if (fileId.isBlank()) return
        activeDownloadJobs.remove(fileId)?.cancel()
        activeDownloadConnections.remove(fileId)?.let { conn ->
            runCatching { conn.disconnect() }
        }
        activeDownloads.remove(fileId)
    }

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

    fun getStreamingBufferedFraction(context: Context, uriOrFileId: String?, fromFraction: Float): Float {
        if (uriOrFileId.isNullOrBlank()) return 0f
        val fileId = MediaVaultManager.extractFileId(uriOrFileId) ?: return 0f
        if (MediaVaultManager.getIndexedMetadata(fileId) != null) return 1f
        val streamFrac = com.anongram.app.features.transfer.streaming.StreamingChunkSessionRegistry
            .getBufferedEndFraction(fileId, fromFraction)
        if (streamFrac > 0f) return streamFrac
        return PendingMediaDownloadStore.currentProgress(fileId).coerceIn(0f, 1f)
    }

    fun generateMicroThumbB64(
        context: Context,
        plainBytes: ByteArray? = null,
        isVideo: Boolean,
        vaultUri: String? = null
    ): String {
        return runCatching {
            val fileId = vaultUri?.let { MediaVaultManager.extractFileId(it) }
            val srcBmp: Bitmap? = if (isVideo) {
                val mmr = MediaMetadataRetriever()
                try {
                    val ds = vaultUri?.let { MediaVaultManager.openMediaDataSource(it) }
                    if (ds != null) {
                        mmr.setDataSource(ds)
                    } else if (plainBytes != null) {
                        val tmp = File.createTempFile("ag_vthumb_", ".mp4", context.cacheDir)
                        try {
                            tmp.writeBytes(plainBytes.copyOf(minOf(plainBytes.size, 2 * 1024 * 1024)))
                            mmr.setDataSource(tmp.absolutePath)
                        } finally {
                            tmp.delete()
                        }
                    } else {
                        null
                    }
                    mmr.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                        ?: mmr.frameAtTime
                } finally {
                    runCatching { mmr.release() }
                }
            } else {
                val opts = BitmapFactory.Options().apply { inSampleSize = 8 }
                when {
                    plainBytes != null -> {
                        BitmapFactory.decodeByteArray(plainBytes, 0, plainBytes.size, opts)
                            ?: BitmapFactory.decodeByteArray(plainBytes, 0, plainBytes.size)
                    }
                    fileId != null -> {
                        MediaVaultManager.openDecryptedStream(fileId)?.use { stream ->
                            BitmapFactory.decodeStream(stream, null, opts)
                        } ?: MediaVaultManager.openDecryptedStream(fileId)?.use { stream ->
                            BitmapFactory.decodeStream(stream)
                        }
                    }
                    else -> null
                }
            }
            if (srcBmp == null) return ""
            val w = srcBmp.width.coerceAtLeast(1)
            val h = srcBmp.height.coerceAtLeast(1)
            val maxDim = if (isVideo) 28f else 224f
            val scale = (maxDim / maxOf(w, h).toFloat()).coerceAtMost(1f)
            val dstW = (w * scale).toInt().coerceAtLeast(1)
            val dstH = (h * scale).toInt().coerceAtLeast(1)
            val tiny = Bitmap.createScaledBitmap(srcBmp, dstW, dstH, true)
            val out = ByteArrayOutputStream()
            tiny.compress(Bitmap.CompressFormat.JPEG, 55, out)
            if (out.size() > 12_000) {
                out.reset()
                tiny.compress(Bitmap.CompressFormat.JPEG, 35, out)
            }
            if (tiny !== srcBmp) tiny.recycle()
            srcBmp.recycle()
            if (out.size() <= 12_000) Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP) else ""
        }.getOrDefault("")
    }

    /**
     * Потоково шифрует файл из `MediaVaultManager` в персистентный `AGST`-файл на диске (чанками по 256 КБ)
     * и выгружает на ретранслятор:
     * - для файлов `> 4 МБ` использует возобновляемую чанковую выгрузку (`4 МБ` на запрос), поэтому обрыв
     *   связи на 80% не сбрасывает загрузку в `0`;
     * - при отсутствии сети сохраняет уже зашифрованный стейдж и прогресс в [PendingMediaUploadStore] для авто-доотправки.
     */
    suspend fun uploadEncryptedVaultBlob(
        context: Context,
        publicId: String,
        deviceIdHex: String,
        ed25519Seed: ByteArray,
        fileId: String,
        plainTotalLen: Long,
        categoryFolder: String,
        mimeType: String,
        durationMs: Long,
        expectedAcks: Int,
        thumbB64: String = "",
        cancelTag: String? = null,
        onEncryptProgress: ((doneBytes: Long, totalBytes: Long) -> Unit)? = null,
        onProgress: ((sentBytes: Long, totalBytes: Long) -> Unit)? = null
    ): EphemeralMediaDescriptor? {
        if (plainTotalLen <= 0L || ed25519Seed.size != 32) return null
        if (com.anongram.app.features.chats.media.MediaUploadTracker.isMessageCancelled(cancelTag)) {
            throw kotlinx.coroutines.CancellationException("upload_cancelled")
        }
        val stageFile = PendingMediaUploadStore.stageFileFor(context, fileId)
        val existing = PendingMediaUploadStore.get(context, fileId)
        val hasStageOnDisk = existing != null &&
            existing.sealedLen > 0L &&
            File(existing.stagePath).let { it.exists() && it.length() == existing.sealedLen } &&
            existing.mediaKeyB64.isNotBlank()

        val keyBytes: ByteArray
        val expectedSealedLen: Long
        if (hasStageOnDisk && existing != null) {
            keyBytes = Base64.decode(existing.mediaKeyB64, Base64.NO_WRAP)
            expectedSealedLen = existing.sealedLen
            onEncryptProgress?.invoke(plainTotalLen, plainTotalLen)
        } else {
            keyBytes = ByteArray(32).also { secureRandom.nextBytes(it) }
            expectedSealedLen = ChunkedE2eeMediaCodec.computeSealedLength(plainTotalLen)
        }

        if (com.anongram.app.features.chats.media.MediaUploadTracker.isMessageCancelled(cancelTag)) {
            PendingMediaUploadStore.removeAndDeleteStage(context, fileId)
            throw kotlinx.coroutines.CancellationException("upload_cancelled")
        }

        val acks = expectedAcks.coerceIn(1, 32)
        val onlineNow = com.anongram.app.features.settings.dev.data.DevModeStore.isNetworkEnabled(context)

        // Одновременный конвейер для файлов > 4 МБ: шифруем в stageFile и параллельно шлём готовые 4 МБ-куски
        if (!hasStageOnDisk && expectedSealedLen > RESUMABLE_THRESHOLD_BYTES && onlineNow) {
            return runCatching {
                kotlinx.coroutines.coroutineScope {
                    val encryptedFlushed = java.util.concurrent.atomic.AtomicLong(0L)
                    val encryptCompleted = java.util.concurrent.atomic.AtomicBoolean(false)
                    val encryptFailed = java.util.concurrent.atomic.AtomicBoolean(false)
                    val progressSignal = kotlinx.coroutines.channels.Channel<Unit>(
                        kotlinx.coroutines.channels.Channel.CONFLATED
                    )

                    PendingMediaUploadStore.upsert(
                        context,
                        PendingMediaUploadStore.StagedUploadRecord(
                            fileId = fileId,
                            messageId = cancelTag.orEmpty(),
                            stagePath = stageFile.absolutePath,
                            mediaKeyB64 = Base64.encodeToString(keyBytes, Base64.NO_WRAP),
                            plainTotalLen = plainTotalLen,
                            sealedLen = expectedSealedLen,
                            expectedAcks = expectedAcks,
                            categoryFolder = categoryFolder,
                            mimeType = mimeType,
                            durationMs = durationMs,
                            thumbB64 = thumbB64
                        )
                    )

                    val encryptJob = async(Dispatchers.IO) {
                        try {
                            MediaVaultManager.openDecryptedStream(fileId)?.use { input ->
                                ChunkedE2eeMediaCodec.encryptStreamChunkedToFile(
                                    source = input,
                                    plainTotalLen = plainTotalLen,
                                    destFile = stageFile,
                                    key32 = keyBytes,
                                    onProgress = onEncryptProgress,
                                    onEncryptedBytesFlushed = { flushed ->
                                        encryptedFlushed.set(flushed)
                                        progressSignal.trySend(Unit)
                                    }
                                )
                            } ?: run {
                                encryptFailed.set(true)
                                progressSignal.trySend(Unit)
                                return@async 0L
                            }
                            encryptedFlushed.set(stageFile.length())
                            encryptCompleted.set(true)
                            progressSignal.trySend(Unit)
                            stageFile.length()
                        } catch (ce: kotlinx.coroutines.CancellationException) {
                            PendingMediaUploadStore.removeAndDeleteStage(context, fileId)
                            throw ce
                        } catch (_: Throwable) {
                            encryptFailed.set(true)
                            progressSignal.trySend(Unit)
                            0L
                        }
                    }

                    val blobId = uploadResumableChunks(
                        context = context,
                        publicId = publicId,
                        deviceIdHex = deviceIdHex,
                        ed25519Seed = ed25519Seed,
                        fileId = fileId,
                        stageFile = stageFile,
                        sealedLen = expectedSealedLen,
                        expectedAcks = acks,
                        cancelTag = cancelTag,
                        waitUntilOffsetReady = { neededEnd ->
                            while (encryptedFlushed.get() < neededEnd && !encryptCompleted.get()) {
                                if (encryptFailed.get()) return@uploadResumableChunks false
                                if (com.anongram.app.features.chats.media.MediaUploadTracker.isMessageCancelled(cancelTag)) {
                                    throw kotlinx.coroutines.CancellationException("upload_cancelled")
                                }
                                progressSignal.receive()
                            }
                            !encryptFailed.get()
                        },
                        onProgress = onProgress
                    )

                    val actualSealed = encryptJob.await()
                    if (blobId.isNullOrBlank() || actualSealed <= 0L) {
                        return@coroutineScope null
                    }
                    PendingMediaUploadStore.removeAndDeleteStage(context, fileId)
                    val cat = MediaVaultCategory.entries.firstOrNull { it.folderName == categoryFolder }
                        ?: MediaVaultCategory.FILES
                    NetworkTrafficTracker.recordSent(context, TrafficCategory.fromVaultCategory(cat), actualSealed)
                    EphemeralMediaDescriptor(
                        fileId = fileId,
                        blobId = blobId,
                        mediaKeyB64 = Base64.encodeToString(keyBytes, Base64.NO_WRAP),
                        categoryFolder = categoryFolder,
                        mimeType = mimeType,
                        durationMs = durationMs,
                        sizeBytes = actualSealed,
                        thumbB64 = thumbB64
                    )
                }
            }.getOrElse { t ->
                if (t is kotlinx.coroutines.CancellationException) throw t
                android.util.Log.w("AnonMediaRelay", "pipelined upload exception fileId=$fileId", t)
                null
            }
        }

        val sealedLen: Long = if (hasStageOnDisk && existing != null) {
            existing.sealedLen
        } else {
            val computedLen = try {
                MediaVaultManager.openDecryptedStream(fileId)?.use { input ->
                    ChunkedE2eeMediaCodec.encryptStreamChunkedToFile(
                        source = input,
                        plainTotalLen = plainTotalLen,
                        destFile = stageFile,
                        key32 = keyBytes,
                        onProgress = onEncryptProgress
                    )
                } ?: run {
                    android.util.Log.w("AnonMediaRelay", "uploadEncryptedVaultBlob: openDecryptedStream null for fileId=$fileId")
                    return null
                }
            } catch (ce: kotlinx.coroutines.CancellationException) {
                PendingMediaUploadStore.removeAndDeleteStage(context, fileId)
                throw ce
            } catch (t: Throwable) {
                runCatching { if (stageFile.exists()) stageFile.delete() }
                android.util.Log.w("AnonMediaRelay", "uploadEncryptedVaultBlob encrypt failed fileId=$fileId", t)
                return null
            }
            PendingMediaUploadStore.upsert(
                context,
                PendingMediaUploadStore.StagedUploadRecord(
                    fileId = fileId,
                    messageId = cancelTag.orEmpty(),
                    stagePath = stageFile.absolutePath,
                    mediaKeyB64 = Base64.encodeToString(keyBytes, Base64.NO_WRAP),
                    plainTotalLen = plainTotalLen,
                    sealedLen = computedLen,
                    expectedAcks = expectedAcks,
                    categoryFolder = categoryFolder,
                    mimeType = mimeType,
                    durationMs = durationMs,
                    thumbB64 = thumbB64
                )
            )
            computedLen
        }

        if (com.anongram.app.features.chats.media.MediaUploadTracker.isMessageCancelled(cancelTag)) {
            PendingMediaUploadStore.removeAndDeleteStage(context, fileId)
            throw kotlinx.coroutines.CancellationException("upload_cancelled")
        }
        if (!com.anongram.app.features.settings.dev.data.DevModeStore.isNetworkEnabled(context)) {
            return null
        }

        return try {
            val activeStage = PendingMediaUploadStore.get(context, fileId)?.stagePath?.let { File(it) } ?: stageFile
            val blobId = if (sealedLen <= RESUMABLE_THRESHOLD_BYTES) {
                val challengeRes = AuthRemoteApi.fetchChallenge(context, publicId, "media_upload")
                val nonce = challengeRes.getOrNull() ?: return null
                val authMsg = KeyGenerator.buildAuthSigningMessage(
                    action = "media_upload",
                    publicId = publicId,
                    nonce = nonce,
                    extra = "${sealedLen}:$acks"
                )
                val sigHex = KeyGenerator.bytesToHex(KeyGenerator.signEd25519(ed25519Seed, authMsg))
                AuthRemoteApi.uploadEncryptedMediaFile(
                    context = context,
                    publicId = publicId,
                    deviceIdHex = deviceIdHex,
                    nonce = nonce,
                    signatureHex = sigHex,
                    expectedAcks = acks,
                    cipherFile = activeStage,
                    cancelTag = cancelTag,
                    onProgress = onProgress
                ).getOrNull() ?: return null
            } else {
                uploadResumableChunks(
                    context = context,
                    publicId = publicId,
                    deviceIdHex = deviceIdHex,
                    ed25519Seed = ed25519Seed,
                    fileId = fileId,
                    stageFile = activeStage,
                    sealedLen = sealedLen,
                    expectedAcks = acks,
                    cancelTag = cancelTag,
                    onProgress = onProgress
                ) ?: return null
            }

            PendingMediaUploadStore.removeAndDeleteStage(context, fileId)
            val cat = MediaVaultCategory.entries.firstOrNull { it.folderName == categoryFolder }
                ?: MediaVaultCategory.FILES
            NetworkTrafficTracker.recordSent(context, TrafficCategory.fromVaultCategory(cat), sealedLen)

            EphemeralMediaDescriptor(
                fileId = fileId,
                blobId = blobId,
                mediaKeyB64 = Base64.encodeToString(keyBytes, Base64.NO_WRAP),
                categoryFolder = categoryFolder,
                mimeType = mimeType,
                durationMs = durationMs,
                sizeBytes = plainTotalLen,
                thumbB64 = thumbB64
            )
        } catch (ce: kotlinx.coroutines.CancellationException) {
            PendingMediaUploadStore.removeAndDeleteStage(context, fileId)
            throw ce
        } catch (t: Throwable) {
            android.util.Log.w("AnonMediaRelay", "uploadEncryptedVaultBlob exception fileId=$fileId", t)
            null
        }
    }

    private const val RESUMABLE_THRESHOLD_BYTES = 4L * 1024L * 1024L
    private const val DEFAULT_UPLOAD_CHUNK_BYTES = 4L * 1024L * 1024L

    private suspend fun uploadResumableChunks(
        context: Context,
        publicId: String,
        deviceIdHex: String,
        ed25519Seed: ByteArray,
        fileId: String,
        stageFile: File,
        sealedLen: Long,
        expectedAcks: Int,
        cancelTag: String?,
        waitUntilOffsetReady: (suspend (neededEndOffset: Long) -> Boolean)? = null,
        onProgress: ((sentBytes: Long, totalBytes: Long) -> Unit)?
    ): String? {
        var record = PendingMediaUploadStore.get(context, fileId)
        var uploadId = record?.uploadId.orEmpty()
        var uploadToken = record?.uploadToken.orEmpty()
        var offset = 0L
        var chunkSize = DEFAULT_UPLOAD_CHUNK_BYTES

        if (uploadId.isNotBlank() && uploadToken.isNotBlank()) {
            val stRes = AuthRemoteApi.getResumableMediaUploadStatus(context, uploadId, uploadToken)
            val serverOffset = stRes.getOrNull()
            if (serverOffset != null) {
                offset = serverOffset.coerceIn(0L, sealedLen)
            } else {
                val err = stRes.exceptionOrNull()
                if (AuthRemoteApi.isNetworkFailure(err)) {
                    return null
                }
                uploadId = ""
                uploadToken = ""
            }
        }

        if (uploadId.isBlank() || uploadToken.isBlank()) {
            val nonce = AuthRemoteApi.fetchChallenge(context, publicId, "media_upload_init").getOrNull()
                ?: return null
            val authMsg = KeyGenerator.buildAuthSigningMessage(
                action = "media_upload_init",
                publicId = publicId,
                nonce = nonce,
                extra = "${sealedLen}:$expectedAcks"
            )
            val sigHex = KeyGenerator.bytesToHex(KeyGenerator.signEd25519(ed25519Seed, authMsg))
            val init = AuthRemoteApi.initResumableMediaUpload(
                context = context,
                publicId = publicId,
                deviceIdHex = deviceIdHex,
                nonce = nonce,
                signatureHex = sigHex,
                totalSize = sealedLen,
                expectedAcks = expectedAcks
            ).getOrNull() ?: return null
            uploadId = init.uploadId
            uploadToken = init.uploadToken
            chunkSize = init.chunkSize.toLong().coerceAtLeast(512L * 1024L)
            offset = init.uploadedBytes.coerceIn(0L, sealedLen)
            PendingMediaUploadStore.updateSessionProgress(context, fileId, uploadId, uploadToken, offset)
        }

        onProgress?.invoke(offset, sealedLen)

        while (offset < sealedLen) {
            if (com.anongram.app.features.chats.media.MediaUploadTracker.isMessageCancelled(cancelTag)) {
                throw kotlinx.coroutines.CancellationException("upload_cancelled")
            }
            val nextLen = minOf(chunkSize, sealedLen - offset)
            if (waitUntilOffsetReady != null && !waitUntilOffsetReady(offset + nextLen)) {
                return null
            }
            var chunkDone = false
            for (chunkAttempt in 1..3) {
                if (com.anongram.app.features.chats.media.MediaUploadTracker.isMessageCancelled(cancelTag)) {
                    throw kotlinx.coroutines.CancellationException("upload_cancelled")
                }
                val chunkRes = AuthRemoteApi.uploadResumableMediaChunk(
                    context = context,
                    uploadId = uploadId,
                    uploadToken = uploadToken,
                    offset = offset,
                    chunkLen = nextLen,
                    cipherFile = stageFile,
                    cancelTag = cancelTag
                ) { sentInChunk ->
                    onProgress?.invoke((offset + sentInChunk).coerceAtMost(sealedLen), sealedLen)
                }
                val outcome = chunkRes.getOrNull()
                if (outcome != null) {
                    offset = outcome.uploadedBytes.coerceIn(0L, sealedLen)
                    PendingMediaUploadStore.updateSessionProgress(context, fileId, uploadId, uploadToken, offset)
                    onProgress?.invoke(offset, sealedLen)
                    chunkDone = true
                    break
                }
                val err = chunkRes.exceptionOrNull()
                if (err is kotlinx.coroutines.CancellationException) throw err
                if (err is com.anongram.app.features.auth.data.remote.HttpApiException &&
                    (err.statusCode == 404 || err.statusCode == 410)
                ) {
                    PendingMediaUploadStore.updateSessionProgress(context, fileId, "", "", 0L)
                    return null
                }
                if (chunkAttempt < 3 && com.anongram.app.features.settings.dev.data.DevModeStore.isNetworkEnabled(context)) {
                    kotlinx.coroutines.delay(500L * chunkAttempt)
                } else {
                    break
                }
            }
            if (!chunkDone) return null
        }

        return AuthRemoteApi.finishResumableMediaUpload(context, uploadId, uploadToken).getOrNull()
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
        if (!descriptor.hasValidReference()) return false
        val accountScope = AnonGramEncryptedDb.activeAccountScope
        if (descriptor.myPublicId.isNotBlank() && AnonGramEncryptedDb.normalizeScope(descriptor.myPublicId) != accountScope) {
            return false
        }
        val existing = MediaVaultManager.getIndexedMetadata(descriptor.fileId)
        if (existing != null) {
            if (existing.chatId != descriptor.chatId) return false
            PendingMediaDownloadStore.remove(descriptor.fileId)
            return true
        }
        if (activeDownloads.putIfAbsent(descriptor.fileId, true) != null) return false
        cancelledDownloads.remove(descriptor.fileId)
        kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]?.let { job ->
            activeDownloadJobs[descriptor.fileId] = job
        }
        PendingMediaDownloadStore.setDownloading(descriptor.fileId, true, 0L, descriptor.sizeBytes)
        val tmpPlain = File.createTempFile("ag_dl_plain_", ".tmp", context.cacheDir)
        val tmpEnc = File.createTempFile("ag_dl_enc_", ".tmp", context.cacheDir)
        return try {
            val keyBytes = Base64.decode(descriptor.mediaKeyB64, Base64.NO_WRAP)
            val cat = MediaVaultCategory.entries.firstOrNull { it.folderName == descriptor.categoryFolder }
                ?: MediaVaultCategory.FILES
            val trafficCat = TrafficCategory.fromVaultCategory(cat)

            var downloadedOk = false
            for (attempt in 1..3) {
                if (isDownloadCancelled(descriptor.fileId)) return false
                tmpPlain.delete()
                tmpEnc.delete()
                val okChunked = downloadChunkedToFileWithProgress(context, descriptor, keyBytes, trafficCat, tmpPlain)
                if (isDownloadCancelled(descriptor.fileId)) return false
                if (okChunked) {
                    downloadedOk = true
                    break
                }
                val encFile = AuthRemoteApi.downloadEncryptedMediaToFile(
                    context = context,
                    blobId = descriptor.blobId,
                    destFile = tmpEnc,
                    cancelDownloadFileId = descriptor.fileId
                ).getOrNull()
                if (isDownloadCancelled(descriptor.fileId)) return false
                if (encFile != null && encFile.length() > 0L) {
                    NetworkTrafficTracker.recordReceived(context, trafficCat, encFile.length())
                    if (encFile.length() <= 64L * 1024L * 1024L) {
                        val sealed = encFile.readBytes()
                        val plain = ChunkedE2eeMediaCodec.decryptAny(sealed, keyBytes)
                        if (plain != null) {
                            tmpPlain.writeBytes(plain)
                            downloadedOk = true
                            break
                        }
                    }
                }
                if (attempt < 3 && com.anongram.app.features.settings.dev.data.DevModeStore.isNetworkEnabled(context)) {
                    PendingMediaDownloadStore.setDownloading(descriptor.fileId, true, 0L, descriptor.sizeBytes)
                    kotlinx.coroutines.delay(800L * attempt)
                }
            }
            if (!downloadedOk || isDownloadCancelled(descriptor.fileId) ||
                accountScope != AnonGramEncryptedDb.activeAccountScope
            ) return false

            val storedUri = java.io.BufferedInputStream(java.io.FileInputStream(tmpPlain), 64 * 1024).use { fis ->
                MediaVaultManager.encryptAndStore(
                    context = context,
                    chatId = descriptor.chatId.ifBlank { "0" },
                    category = cat,
                    source = fis,
                    mimeType = descriptor.mimeType,
                    durationMs = descriptor.durationMs,
                    fileId = descriptor.fileId
                )
            }
            if (storedUri == null) return false
            PendingMediaDownloadStore.remove(descriptor.fileId)
            if (descriptor.chatId.isNotBlank() &&
                (cat == MediaVaultCategory.PHOTO || cat == MediaVaultCategory.FILES)
            ) {
                runCatching {
                    com.anongram.app.features.push.messages.ChatMessageNotifications.refreshChat(context, descriptor.chatId)
                }
            }

            // Автосохранение входящего фото/видео в галерею, если включено в настройках
            if (cat == MediaVaultCategory.PHOTO || cat == MediaVaultCategory.VIDEO) {
                val meta = ChatsDbDao.loadAllChatMeta()[descriptor.chatId]
                val isGroup = meta?.chatType?.startsWith("group") == true
                if (AutoDownloadPreferences.shouldSaveToGallery(context, isGroup)) {
                    saveFileToSystemGallery(context, tmpPlain, cat == MediaVaultCategory.VIDEO, descriptor.fileId)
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
        } catch (_: kotlinx.coroutines.CancellationException) {
            false
        } finally {
            runCatching { tmpPlain.delete() }
            runCatching { tmpEnc.delete() }
            PendingMediaDownloadStore.setDownloading(descriptor.fileId, false, 0L, descriptor.sizeBytes)
            activeDownloads.remove(descriptor.fileId)
            activeDownloadJobs.remove(descriptor.fileId)
            activeDownloadConnections.remove(descriptor.fileId)
        }
    }

    private suspend fun downloadRangeWithRetry(
        context: Context,
        blobId: String,
        startByte: Long,
        endByte: Long,
        fileId: String
    ): ByteArray? {
        for (attempt in 1..3) {
            if (isDownloadCancelled(fileId)) return null
            val bytes = AuthRemoteApi.downloadEncryptedMediaRange(
                context = context,
                blobId = blobId,
                startByte = startByte,
                endByte = endByte,
                cancelDownloadFileId = fileId
            ).getOrNull()
            if (bytes != null) return bytes
            if (isDownloadCancelled(fileId)) return null
            if (attempt < 3) kotlinx.coroutines.delay(500L * attempt)
        }
        return null
    }

    private suspend fun downloadChunkedToFileWithProgress(
        context: Context,
        descriptor: EphemeralMediaDescriptor,
        key32: ByteArray,
        trafficCat: TrafficCategory,
        destFile: File
    ): Boolean {
        val hdrBytes = downloadRangeWithRetry(
            context = context,
            blobId = descriptor.blobId,
            startByte = 0L,
            endByte = (ChunkedE2eeMediaCodec.HEADER_BYTES - 1).toLong(),
            fileId = descriptor.fileId
        ) ?: return false
        val hdr = ChunkedE2eeMediaCodec.parseHeader(hdrBytes) ?: return false
        NetworkTrafficTracker.recordReceived(context, trafficCat, hdrBytes.size.toLong())

        val batchSize = 6
        var done = 0L
        java.io.BufferedOutputStream(java.io.FileOutputStream(destFile), 64 * 1024).use { bos ->
            var idx = 0
            while (idx < hdr.chunkCount) {
                if (isDownloadCancelled(descriptor.fileId)) return false
                val batchEnd = minOf(hdr.chunkCount - 1, idx + batchSize - 1)
                val rangeStart = hdr.cipherRangeForChunk(idx).first
                val rangeEnd = hdr.cipherRangeForChunk(batchEnd).last
                val encBatch = downloadRangeWithRetry(
                    context = context,
                    blobId = descriptor.blobId,
                    startByte = rangeStart,
                    endByte = rangeEnd,
                    fileId = descriptor.fileId
                ) ?: return false
                if (isDownloadCancelled(descriptor.fileId)) return false
                NetworkTrafficTracker.recordReceived(context, trafficCat, encBatch.size.toLong())

                var cursor = 0
                for (cIdx in idx..batchEnd) {
                    val expectedCipherLen = hdr.plainLenForChunk(cIdx) +
                        ChunkedE2eeMediaCodec.GCM_IV_BYTES +
                        ChunkedE2eeMediaCodec.GCM_TAG_BYTES
                    if (cursor + expectedCipherLen > encBatch.size) return false
                    val slice = encBatch.copyOfRange(cursor, cursor + expectedCipherLen)
                    cursor += expectedCipherLen
                    val plainChunk = ChunkedE2eeMediaCodec.decryptSingleChunk(slice, key32, cIdx) ?: return false
                    bos.write(plainChunk)
                    done += plainChunk.size
                }
                PendingMediaDownloadStore.setDownloading(descriptor.fileId, true, done, hdr.plainTotalLen)
                idx = batchEnd + 1
            }
            bos.flush()
        }
        return true
    }

    private fun saveFileToSystemGallery(
        context: Context,
        plainFile: File,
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
            context.contentResolver.openOutputStream(uri)?.use { out ->
                java.io.BufferedInputStream(java.io.FileInputStream(plainFile), 64 * 1024).use { input ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                    }
                }
            }
        }
    }

    fun downloadPendingByFileId(context: Context, fileId: String) {
        val desc = PendingMediaDownloadStore.get(fileId) ?: return
        cancelledDownloads.remove(fileId)
        val appCtx = context.applicationContext
        val job = ioScope.launch {
            downloadAndStoreBlob(appCtx, desc)
        }
        activeDownloadJobs[fileId] = job
    }

    /**
     * Дозагружает отложенные медиафайлы (фото, видео, кружки, голосовые, файлы),
     * которые ещё не были скачаны при временном обрыве связи / смене сети на Wi-Fi
     * и удовлетворяют локальным правилам автозагрузки текущего устройства.
     */
    fun retryEligiblePendingDownloads(context: Context) {
        if (!AnonGramEncryptedDb.isUnlocked()) return
        val appCtx = context.applicationContext
        if (!com.anongram.app.features.settings.dev.data.DevModeStore.isNetworkEnabled(appCtx)) return
        ioScope.launch {
            val pending = PendingMediaDownloadStore.listAll()
            if (pending.isEmpty()) return@launch
            for (desc in pending) {
                if (isDownloadCancelled(desc.fileId)) continue
                if (activeDownloads.containsKey(desc.fileId)) continue
                if (MediaVaultManager.getIndexedMetadata(desc.fileId) != null) {
                    PendingMediaDownloadStore.remove(desc.fileId)
                    continue
                }
                val cat = MediaVaultCategory.entries.firstOrNull { it.folderName == desc.categoryFolder }
                    ?: MediaVaultCategory.FILES
                if (AutoDownloadPreferences.shouldAutoDownload(appCtx, cat, desc.sizeBytes)) {
                    launch {
                        downloadAndStoreBlob(appCtx, desc)
                    }
                }
            }
        }
    }
}
