package com.anongram.app.features.transfer.sync

import android.content.Context
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.core.db.schema.chats.ChatsDbDao
import com.anongram.app.features.chats.media.data.MediaVaultCategory
import com.anongram.app.features.chats.media.data.MediaVaultManager
import com.anongram.app.features.chats.messages.domain.ChatMessage
import com.anongram.app.features.chats.messages.domain.MessageAttachment
import com.anongram.app.features.transfer.EphemeralMediaDescriptor
import com.anongram.app.features.transfer.PendingMediaUploadStore
import com.anongram.app.features.transfer.PendingOutboxStore
import com.anongram.app.features.transfer.RelayMediaTransferManager
import com.anongram.app.features.transfer.RelayWsSyncClient
import java.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

/** Prepares relay attachments and retries uploads for messages in the local outbox. */
internal class OutgoingMedia(
    private val loadCredentials: (Context) -> RelayWsSyncClient.Credentials?,
    private val loadMyEd25519Seed: (Context) -> ByteArray?,
    private val expectedAcknowledgements: suspend (Context, String, RelayWsSyncClient.Credentials) -> Int
) {
    private companion object {
        private const val MAX_INLINE_MEDIA_BYTES = 6 * 1024 * 1024
        private const val MAX_TOTAL_MEDIA_BYTES = 8 * 1024 * 1024
    }

    private val mediaOutboxPrepareMutex = Mutex()
    private val mediaUploadInProgress = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    fun hasMedia(attachment: MessageAttachment?): Boolean =
        collectMediaRefs(attachment).isNotEmpty()

    fun hasAllLocalMedia(attachment: MessageAttachment?): Boolean =
        collectMediaRefs(attachment).all { MediaVaultManager.getIndexedMetadata(it.fileId) != null }

    suspend fun attachInitialMedia(
        ctx: Context,
        creds: RelayWsSyncClient.Credentials,
        message: ChatMessage,
        expectedAcks: Int,
        mediaRelay: JSONArray,
        mediaBlobs: JSONArray
    ): Boolean {
        mediaUploadInProgress[message.id] = true
        return try {
            attachMediaArraysForAttachment(
                ctx, creds, message.id, message.attachment, expectedAcks, mediaRelay, mediaBlobs
            )
        } finally {
            mediaUploadInProgress.remove(message.id)
        }
    }

    suspend fun attachSavedMedia(
        ctx: Context,
        creds: RelayWsSyncClient.Credentials,
        message: ChatMessage,
        mediaRelay: JSONArray,
        mediaBlobs: JSONArray,
        stillActive: () -> Boolean
    ): Boolean {
        if (!hasMedia(message.attachment)) return true
        return mediaOutboxPrepareMutex.withLock {
            if (!stillActive()) return@withLock false
            try {
                attachMediaArraysForAttachment(
                    ctx, creds, message.id, message.attachment,
                    expectedAcks = 1, mediaRelay = mediaRelay, mediaBlobs = mediaBlobs
                )
            } catch (cancelled: CancellationException) {
                // A cancelled upload is superseded by the Saved deletion tombstone.
                if (com.anongram.app.features.chats.media.MediaUploadTracker.isMessageCancelled(message.id)) false
                else throw cancelled
            }
        }
    }

    /**
     * Загружает все `vault://`-вложения сообщения в ретранслятор (с ретраями и трекингом прогресса)
     * или в inline-`mediaBlobs` (<= 6 МБ). Возвращает `true`, если ни одно вложение не потеряно.
     */
    private suspend fun attachMediaArraysForAttachment(
        ctx: Context,
        creds: RelayWsSyncClient.Credentials,
        messageId: String,
        attachment: MessageAttachment?,
        expectedAcks: Int,
        mediaRelay: JSONArray,
        mediaBlobs: JSONArray
    ): Boolean {
        val refs = collectMediaRefs(attachment)
        if (refs.isEmpty()) return true
        val edSeed = loadMyEd25519Seed(ctx)
        var totalInlineBytes = 0
        var allAttached = true
        try {
            val networkAvailable = com.anongram.app.features.settings.dev.data.DevModeStore.isNetworkEnabled(ctx)
            for (ref in refs) {
                val info = MediaVaultManager.getIndexedMetadata(ref.fileId)
                if (info == null) {
                    allAttached = false
                    continue
                }
                val maxAllowedBytes = 1024L * 1024L * 1024L
                if (info.sizeBytes <= 0L || info.sizeBytes > maxAllowedBytes) {
                    allAttached = false
                    continue
                }
                val cat = info.category
                val catFolder = cat.folderName
                val mime = info.mimeType.ifBlank { ref.defaultMime }
                val dur = info.durationMs
                val vaultUri = MediaVaultManager.buildVaultUri(ref.fileId)
                val isVisualFile = cat == MediaVaultCategory.FILES &&
                    (mime.startsWith("image/", ignoreCase = true) || mime.startsWith("video/", ignoreCase = true))
                val isVideoThumb = cat == MediaVaultCategory.VIDEO ||
                    (cat == MediaVaultCategory.FILES && mime.startsWith("video/", ignoreCase = true))
                val thumbB64 = if (cat == MediaVaultCategory.PHOTO || cat == MediaVaultCategory.VIDEO || isVisualFile) {
                    RelayMediaTransferManager.generateMicroThumbB64(
                        context = ctx,
                        plainBytes = null,
                        isVideo = isVideoThumb,
                        vaultUri = vaultUri
                    )
                } else ""

                var uploaded: EphemeralMediaDescriptor? = null
                if (edSeed != null) {
                    val attempts = if (!networkAvailable) 1 else if (info.sizeBytes > MAX_INLINE_MEDIA_BYTES) 2 else 2
                    for (attempt in 1..attempts) {
                        if (com.anongram.app.features.chats.media.MediaUploadTracker.isMessageCancelled(messageId)) {
                            PendingMediaUploadStore.removeAndDeleteStage(ctx, ref.fileId)
                            return false
                        }
                        uploaded = try {
                            RelayMediaTransferManager.uploadEncryptedVaultBlob(
                                context = ctx,
                                publicId = creds.publicId,
                                deviceIdHex = creds.deviceId,
                                ed25519Seed = edSeed,
                                fileId = ref.fileId,
                                plainTotalLen = info.sizeBytes,
                                categoryFolder = catFolder,
                                mimeType = mime,
                                durationMs = dur,
                                expectedAcks = expectedAcks,
                                thumbB64 = thumbB64,
                                cancelTag = messageId,
                                onEncryptProgress = { done, total ->
                                    com.anongram.app.features.chats.media.MediaUploadTracker.updateEncryptProgress(
                                        messageId = messageId,
                                        uri = vaultUri,
                                        processedBytes = done,
                                        totalBytes = total
                                    )
                                },
                                onProgress = { sent, total ->
                                    val frac = if (total > 0L) sent.toFloat() / total.toFloat() else 0f
                                    com.anongram.app.features.chats.media.MediaUploadTracker.updateUploadProgress(
                                        messageId = messageId,
                                        uri = vaultUri,
                                        progress = frac,
                                        processedBytes = sent,
                                        totalBytes = total
                                    )
                                }
                            )
                        } catch (ce: kotlinx.coroutines.CancellationException) {
                            PendingMediaUploadStore.removeAndDeleteStage(ctx, ref.fileId)
                            throw ce
                        } catch (_: Exception) {
                            if (com.anongram.app.features.chats.media.MediaUploadTracker.isMessageCancelled(messageId)) {
                                PendingMediaUploadStore.removeAndDeleteStage(ctx, ref.fileId)
                                return false
                            }
                            null
                        }
                        if (com.anongram.app.features.chats.media.MediaUploadTracker.isMessageCancelled(messageId)) {
                            PendingMediaUploadStore.removeAndDeleteStage(ctx, ref.fileId)
                            return false
                        }
                        if (uploaded != null || !com.anongram.app.features.settings.dev.data.DevModeStore.isNetworkEnabled(ctx)) break
                        if (attempt < attempts) kotlinx.coroutines.delay(600L * attempt)
                    }
                }

                if (uploaded != null) {
                    mediaRelay.put(
                        JSONObject().apply {
                            put("fileId", uploaded.fileId)
                            put("blobId", uploaded.blobId)
                            put("mediaKeyB64", uploaded.mediaKeyB64)
                            put("category", uploaded.categoryFolder)
                            put("mimeType", uploaded.mimeType)
                            put("durationMs", uploaded.durationMs)
                            put("sizeBytes", uploaded.sizeBytes)
                            if (uploaded.thumbB64.isNotBlank()) put("thumbB64", uploaded.thumbB64)
                        }
                    )
                } else if (info.sizeBytes <= MAX_INLINE_MEDIA_BYTES &&
                    totalInlineBytes + info.sizeBytes <= MAX_TOTAL_MEDIA_BYTES
                ) {
                    val bytes = MediaVaultManager.decryptToBytes(
                        fileId = ref.fileId,
                        cacheInRam = false,
                        maxBytes = MAX_INLINE_MEDIA_BYTES
                    )
                    if (bytes != null) {
                        totalInlineBytes += bytes.size
                        mediaBlobs.put(
                            JSONObject().apply {
                                put("fileId", ref.fileId)
                                put("category", catFolder)
                                put("mimeType", mime)
                                put("durationMs", dur)
                                put("b64", Base64.getEncoder().encodeToString(bytes))
                            }
                        )
                    } else {
                        allAttached = false
                    }
                } else {
                    allAttached = false
                }
            }
        } finally {
            edSeed?.fill(0)
        }
        return allAttached
    }

    /**
     * Повторно прикрепляет E2EE-медиа для отложенного сообщения в `PendingOutboxStore`,
     * у которого при первичной отправке не было сети для выгрузки на ретранслятор.
     */
    suspend fun preparePendingOutboxBodyForSend(context: Context, bodyObj: JSONObject): Boolean {
        if (!bodyObj.optBoolean("_needsMediaUpload", false)) return true
        if (!AnonGramEncryptedDb.isUnlocked()) return false
        val mObj = bodyObj.optJSONObject("msg") ?: return false
        val msgId = mObj.optString("id", "")
        if (msgId.isNotBlank() && mediaUploadInProgress.containsKey(msgId)) return false
        if (com.anongram.app.features.chats.media.MediaUploadTracker.isMessageCancelled(msgId)) return false
        return mediaOutboxPrepareMutex.withLock {
            if (msgId.isNotBlank() && mediaUploadInProgress.containsKey(msgId)) return@withLock false
            if (msgId.isNotBlank()) mediaUploadInProgress[msgId] = true
            try {
                val appCtx = context.applicationContext
                val creds = loadCredentials(appCtx) ?: return@withLock false
                val chatId = bodyObj.optString("chatId", "")
                val decoded = ChatsDbDao.decodeMessage(
                    id = msgId,
                    senderId = mObj.optString("direction", "OUTGOING"),
                    body = mObj.optString("text", ""),
                    replyToId = mObj.optString("replyToId", "").ifEmpty { null },
                    statusOrd = mObj.optInt("statusOrd", 1),
                    payloadRaw = mObj.optString("payloadRaw", "{}"),
                    createdAt = mObj.optLong("epochMs", System.currentTimeMillis()),
                    isEdited = mObj.optBoolean("isEdited", false)
                )
                val mediaRelay = JSONArray()
                val mediaBlobs = JSONArray()
                com.anongram.app.features.chats.media.MediaUploadTracker.bindContext(appCtx) { c, active ->
                    if (active) com.anongram.app.features.chats.media.MediaUploadService.startOrSync(c)
                }
                com.anongram.app.features.chats.media.MediaUploadTracker.markMessageUploadingInitial(
                    messageId = msgId,
                    attachment = decoded.attachment,
                    phase = com.anongram.app.features.chats.media.UploadPhase.UPLOADING
                )
                val ok = attachMediaArraysForAttachment(
                    ctx = appCtx,
                    creds = creds,
                    messageId = msgId,
                    attachment = decoded.attachment,
                    expectedAcks = expectedAcknowledgements(appCtx, chatId, creds),
                    mediaRelay = mediaRelay,
                    mediaBlobs = mediaBlobs
                )
                if (ok || com.anongram.app.features.chats.media.MediaUploadTracker.isMessageCancelled(msgId)) {
                    PendingMediaUploadStore.removeByMessageIdAndCleanup(appCtx, msgId)
                    com.anongram.app.features.chats.media.MediaUploadTracker.completeMessageUploads(msgId)
                } else {
                    com.anongram.app.features.chats.media.MediaUploadTracker.markMessageWaitingForNetwork(msgId)
                }
                if (!ok) return@withLock false
                if (mediaRelay.length() > 0) bodyObj.put("mediaRelay", mediaRelay) else bodyObj.remove("mediaRelay")
                if (mediaBlobs.length() > 0) bodyObj.put("mediaBlobs", mediaBlobs) else bodyObj.remove("mediaBlobs")
                bodyObj.remove("_needsMediaUpload")
                true
            } finally {
                if (msgId.isNotBlank()) mediaUploadInProgress.remove(msgId)
            }
        }
    }

    private data class MediaRef(
        val fileId: String,
        val category: MediaVaultCategory,
        val defaultMime: String
    )

    private fun collectMediaRefs(att: MessageAttachment?): List<MediaRef> {
        if (att == null) return emptyList()
        val out = mutableListOf<MediaRef>()
        fun addIfVault(uri: String?, cat: MediaVaultCategory, mime: String) {
            val fid = MediaVaultManager.extractFileId(uri) ?: return
            if (out.none { it.fileId == fid }) {
                out += MediaRef(fid, cat, mime)
            }
        }
        when (att) {
            is MessageAttachment.Photo -> {
                addIfVault(
                    att.uri,
                    if (att.isVideo) MediaVaultCategory.VIDEO else MediaVaultCategory.PHOTO,
                    if (att.isVideo) "video/mp4" else "image/jpeg"
                )
                addIfVault(att.coverUri, MediaVaultCategory.PHOTO, "image/jpeg")
            }
            is MessageAttachment.MediaAlbum -> att.items.forEach { item ->
                addIfVault(
                    item.uri,
                    if (item.isVideo) MediaVaultCategory.VIDEO else MediaVaultCategory.PHOTO,
                    if (item.isVideo) "video/mp4" else "image/jpeg"
                )
                addIfVault(item.coverUri, MediaVaultCategory.PHOTO, "image/jpeg")
            }
            is MessageAttachment.Voice -> addIfVault(att.uri, MediaVaultCategory.VOICE, "audio/mp4")
            is MessageAttachment.VideoCircle -> addIfVault(att.uri, MediaVaultCategory.VIDEO_NOTES, "video/mp4")
            is MessageAttachment.File -> addIfVault(att.uri, MediaVaultCategory.FILES, "application/octet-stream")
            is MessageAttachment.FileGroup -> att.items.forEach {
                addIfVault(it.uri, MediaVaultCategory.FILES, "application/octet-stream")
            }
            is MessageAttachment.Music -> addIfVault(att.uri, MediaVaultCategory.MUSIC, "audio/mpeg")
            is MessageAttachment.MusicGroup -> att.items.forEach {
                addIfVault(it.uri, MediaVaultCategory.MUSIC, "audio/mpeg")
            }
            else -> Unit
        }
        return out
    }

    // The cache index is SHA-256 of the canonical hybrid master VK (checked in JNI).
}
