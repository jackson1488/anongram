package com.anongram.app.features.chats.media

import android.content.Context
import com.anongram.app.features.chats.attach.api.AttachmentDraft
import com.anongram.app.features.chats.input.attach.toMessageAttachment
import com.anongram.app.features.chats.data.ChatListRepository
import com.anongram.app.features.chats.messages.data.ChatMessagesRepository
import com.anongram.app.features.chats.messages.domain.ChatMessage
import com.anongram.app.features.chats.messages.domain.MessageAttachment
import com.anongram.app.features.chats.messages.domain.MessageDirection
import com.anongram.app.features.chats.messages.domain.MessageStatus
import com.anongram.app.features.transfer.PendingOutboxStore
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch

/**
 * Глобальный (app-scoped) диспетчер фоновой подготовки, сжатия и E2EE-выгрузки медиафайлов.
 *
 * Работает на независимом `SupervisorJob` + `MediaUploadService` (`dataSync`),
 * поэтому отправка длинного видео/альбома/файлов не прерывается при выходе из чата,
 * переходе в другой раздел или сворачивании приложения, а отмена по `✕` (в чате или
 * шторке уведомлений) немедленно останавливает сжатие и сетевой стрим.
 */
internal object BackgroundMediaSendManager {

    private val sendScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun sendDrafts(
        context: Context,
        sessionId: String,
        replyToId: String?,
        replyToSubIndex: Int?,
        drafts: List<AttachmentDraft>,
        repository: ChatMessagesRepository,
        chatsRepository: ChatListRepository
    ) {
        if (drafts.isEmpty()) return
        val appCtx = context.applicationContext
        MediaUploadTracker.bindContext(appCtx) { ctx, active ->
            if (active) MediaUploadService.startOrSync(ctx)
        }

        val groupedMedia = drafts.filterIsInstance<AttachmentDraft.Media>().filter { !it.ungrouped }
        if (groupedMedia.isNotEmpty()) {
            val anyCaption = groupedMedia.firstOrNull { it.caption.isNotBlank() }?.caption ?: ""
            val mediaChunks = groupedMedia.chunked(10)
            mediaChunks.forEachIndexed { chunkIdx, chunk ->
                val chunkCaption = if (chunkIdx == mediaChunks.lastIndex) anyCaption else ""
                launchMediaChunk(
                    appCtx = appCtx,
                    sessionId = sessionId,
                    replyToId = replyToId,
                    replyToSubIndex = replyToSubIndex,
                    chunk = chunk,
                    caption = chunkCaption,
                    repository = repository,
                    chatsRepository = chatsRepository
                )
            }
        }

        drafts.filterIsInstance<AttachmentDraft.Media>().filter { it.ungrouped }.forEach { draft ->
            launchMediaChunk(
                appCtx = appCtx,
                sessionId = sessionId,
                replyToId = replyToId,
                replyToSubIndex = replyToSubIndex,
                chunk = listOf(draft),
                caption = draft.caption,
                repository = repository,
                chatsRepository = chatsRepository
            )
        }

        val nonMediaDrafts = drafts.filterNot { it is AttachmentDraft.Media }
        if (nonMediaDrafts.isNotEmpty()) {
            launchNonMediaDrafts(
                appCtx = appCtx,
                sessionId = sessionId,
                replyToId = replyToId,
                replyToSubIndex = replyToSubIndex,
                drafts = nonMediaDrafts,
                repository = repository,
                chatsRepository = chatsRepository
            )
        }
    }

    private fun launchMediaChunk(
        appCtx: Context,
        sessionId: String,
        replyToId: String?,
        replyToSubIndex: Int?,
        chunk: List<AttachmentDraft.Media>,
        caption: String,
        repository: ChatMessagesRepository,
        chatsRepository: ChatListRepository
    ) {
        val initialAttachment: MessageAttachment = if (chunk.size == 1) {
            val m = chunk[0]
            MessageAttachment.Photo(
                label = "",
                colorSeed = 1,
                isVideo = m.isVideo,
                uri = m.uri.toString(),
                hasSpoiler = m.hasSpoiler,
                coverUri = m.coverUri?.toString(),
                isHd = m.hd
            )
        } else {
            MessageAttachment.MediaAlbum(
                items = chunk.map { m ->
                    MessageAttachment.AlbumMediaItem(
                        uri = m.uri.toString(),
                        isVideo = m.isVideo,
                        hasSpoiler = m.hasSpoiler,
                        coverUri = m.coverUri?.toString(),
                        isHd = m.hd
                    )
                },
                hasSpoiler = chunk.any { it.hasSpoiler }
            )
        }

        val messageId = "out_${System.nanoTime()}"
        val message = ChatMessage(
            id = messageId,
            direction = MessageDirection.OUTGOING,
            text = caption,
            epochMs = System.currentTimeMillis(),
            status = MessageStatus.SENDING,
            replyToId = replyToId,
            replyToSubIndex = replyToSubIndex,
            attachment = initialAttachment
        )

        MediaUploadTracker.registerMessageCancelHandler(messageId) {
            sendScope.launch {
                cancelAndRemoveMessage(appCtx, sessionId, messageId, repository)
            }
        }

        sendScope.launch {
            val sendJob = coroutineContext[kotlinx.coroutines.Job]
            MediaUploadTracker.attachUploadJob(messageId, sendJob)
            try {
            val initBytes = chunk.sumOf { MediaCompressor.queryMediaSizeBytes(appCtx, it.uri) }
            MediaUploadTracker.markMessageUploadingInitial(
                messageId = messageId,
                attachment = initialAttachment,
                defaultTotalBytes = initBytes,
                phase = UploadPhase.COMPRESSING
            )
            chatsRepository.saveDraft(sessionId, "")
            com.anongram.app.features.drafts.ChatDraftsRepository.instance.clearDraft(sessionId)
            chatsRepository.updateLastMessage(sessionId, caption, message.epochMs, initialAttachment)
            repository.addMessage(sessionId, message, deferPersist = true)

            val resultsWithOrig = chunk.map { media ->
                val origUriStr = media.uri.toString()
                val totalBytes = MediaCompressor.queryMediaSizeBytes(appCtx, media.uri)
                val job = async {
                    try {
                        val exportedVideo = media.pendingVideoEdit?.let { pendingEdit ->
                            com.anongram.app.features.chats.mediaeditor.engine.BitmapExportRenderer.exportSingleVideoDeferred(
                                context = appCtx,
                                item = pendingEdit,
                                onTempFileCreated = { tempFile ->
                                    MediaUploadTracker.attachTempFile(messageId, origUriStr, tempFile)
                                },
                                onProgress = { progress ->
                                    MediaUploadTracker.update(
                                        messageId = messageId,
                                        uri = origUriStr,
                                        progress = (progress * 0.85f).coerceIn(0f, 0.85f),
                                        processedBytes = (totalBytes * progress * 0.85f).toLong(),
                                        totalBytes = totalBytes,
                                        phase = UploadPhase.COMPRESSING
                                    )
                                }
                            )
                        }
                        val compressionSourceUri = exportedVideo?.uri ?: media.uri
                        val effectiveHd = exportedVideo?.hd ?: media.hd
                        val effectiveCoverUri = exportedVideo?.coverUri ?: media.coverUri
                        val outUri = MediaCompressor.compressSingleMedia(
                            context = appCtx,
                            sourceUri = compressionSourceUri,
                            isVideo = media.isVideo,
                            hd = effectiveHd,
                            onTempFileCreated = { tempFile ->
                                MediaUploadTracker.attachTempFile(messageId, origUriStr, tempFile)
                            },
                            onProgress = { progress ->
                                val scaled = if (exportedVideo != null) 0.85f + progress * 0.15f else progress
                                MediaUploadTracker.update(
                                    messageId = messageId,
                                    uri = origUriStr,
                                    progress = scaled,
                                    processedBytes = (totalBytes * scaled).toLong(),
                                    totalBytes = totalBytes,
                                    phase = UploadPhase.COMPRESSING
                                )
                            }
                        )
                        val outUriStr = outUri.toString()
                        val outBytes = MediaCompressor.queryMediaSizeBytes(appCtx, outUri)
                            .takeIf { it > 0L } ?: totalBytes
                        MediaUploadTracker.update(
                            messageId = messageId,
                            uri = origUriStr,
                            progress = 0f,
                            processedBytes = 0L,
                            totalBytes = outBytes,
                            phase = UploadPhase.ENCRYPTING
                        )
                        com.anongram.app.features.chats.mediaeditor.model.VideoLiveEditRegistry.alias(origUriStr, outUriStr)
                        com.anongram.app.features.chats.attach.tabs.gallery.mediaSizeCache.get(origUriStr)?.let { (w, h) ->
                            com.anongram.app.features.chats.attach.tabs.gallery.putMediaDimensions(outUriStr, w, h)
                        }
                        origUriStr to media.copy(
                            uri = outUri,
                            hd = effectiveHd,
                            coverUri = effectiveCoverUri,
                            pendingVideoEdit = null
                        )
                    } catch (_: CancellationException) {
                        MediaUploadTracker.complete(messageId, origUriStr)
                        null
                    } catch (_: Throwable) {
                        MediaUploadTracker.update(
                            messageId = messageId,
                            uri = origUriStr,
                            progress = 0f,
                            processedBytes = 0L,
                            totalBytes = totalBytes,
                            phase = UploadPhase.ENCRYPTING
                        )
                        origUriStr to media
                    }
                }
                MediaUploadTracker.register(
                    messageId = messageId,
                    uri = origUriStr,
                    totalBytes = totalBytes,
                    job = job,
                    onCancel = {
                        sendScope.launch {
                            removeSinglePendingItem(appCtx, sessionId, messageId, origUriStr, repository, chatsRepository)
                        }
                    }
                )
                job
            }.awaitAll().filterNotNull()

            if (resultsWithOrig.isEmpty() || MediaUploadTracker.isMessageCancelled(messageId)) {
                cancelAndRemoveMessage(appCtx, sessionId, messageId, repository)
                return@launch
            }
            val results = resultsWithOrig.map { it.second }

            val finalAttachment: MessageAttachment = if (results.size == 1) {
                val m = results[0]
                MessageAttachment.Photo(
                    label = "",
                    colorSeed = 1,
                    isVideo = m.isVideo,
                    uri = m.uri.toString(),
                    hasSpoiler = m.hasSpoiler,
                    coverUri = m.coverUri?.toString(),
                    isHd = m.hd
                )
            } else {
                MessageAttachment.MediaAlbum(
                    items = results.map { m ->
                        MessageAttachment.AlbumMediaItem(
                            uri = m.uri.toString(),
                            isVideo = m.isVideo,
                            hasSpoiler = m.hasSpoiler,
                            coverUri = m.coverUri?.toString(),
                            isHd = m.hd
                        )
                    },
                    hasSpoiler = results.any { it.hasSpoiler }
                )
            }

            val current = repository.loadMessages(sessionId).firstOrNull { it.id == messageId } ?: message
            val updated = current.copy(attachment = finalAttachment)
            val perItemSizes = results.map { MediaCompressor.queryMediaSizeBytes(appCtx, it.uri) }
            MediaUploadTracker.transitionAttachmentUris(
                messageId = messageId,
                fromUris = resultsWithOrig.map { it.first },
                toUris = results.map { it.uri.toString() },
                totalBytesList = perItemSizes,
                phase = UploadPhase.ENCRYPTING
            )
            chatsRepository.updateLastMessage(sessionId, updated.text, updated.epochMs, finalAttachment)
            repository.updateMessage(sessionId, updated)
            } finally {
                MediaUploadTracker.detachUploadJob(messageId, sendJob)
            }
        }
    }

    private fun launchNonMediaDrafts(
        appCtx: Context,
        sessionId: String,
        replyToId: String?,
        replyToSubIndex: Int?,
        drafts: List<AttachmentDraft>,
        repository: ChatMessagesRepository,
        chatsRepository: ChatListRepository
    ) {
        suspend fun enqueueNonMedia(att: MessageAttachment, caption: String = "", totalBytes: Long = 0L) {
            val msg = ChatMessage(
                id = "out_${System.nanoTime()}",
                direction = MessageDirection.OUTGOING,
                text = caption,
                epochMs = System.currentTimeMillis(),
                status = MessageStatus.SENDING,
                replyToId = replyToId,
                replyToSubIndex = replyToSubIndex,
                attachment = att
            )
            MediaUploadTracker.registerMessageCancelHandler(msg.id) {
                sendScope.launch { cancelAndRemoveMessage(appCtx, sessionId, msg.id, repository) }
            }
            MediaUploadTracker.markMessageUploadingInitial(
                messageId = msg.id,
                attachment = att,
                defaultTotalBytes = totalBytes,
                phase = UploadPhase.ENCRYPTING
            )
            chatsRepository.saveDraft(sessionId, "")
            com.anongram.app.features.drafts.ChatDraftsRepository.instance.clearDraft(sessionId)
            chatsRepository.updateLastMessage(sessionId, caption, msg.epochMs, att)
            repository.addMessage(sessionId, msg, deferPersist = false)
        }

        sendScope.launch {
            val fileDrafts = drafts.filterIsInstance<AttachmentDraft.File>()
            if (fileDrafts.isNotEmpty()) {
                val anyCaption = fileDrafts.firstOrNull { it.caption.isNotBlank() }?.caption ?: ""
                val chunks = fileDrafts.chunked(10)
                chunks.forEachIndexed { idx, chunk ->
                    val chunkCap = if (idx == chunks.lastIndex) anyCaption else ""
                    val totalBytes = chunk.sumOf { d ->
                        d.size.takeIf { it > 0L } ?: MediaCompressor.queryMediaSizeBytes(appCtx, d.uri)
                    }
                    val mapped = chunk.map { it.toMessageAttachment() }
                    enqueueNonMedia(
                        if (mapped.size == 1) mapped[0] else MessageAttachment.FileGroup(mapped),
                        chunkCap,
                        totalBytes = totalBytes
                    )
                }
            }

            val audioDrafts = drafts.filterIsInstance<AttachmentDraft.Audio>()
            if (audioDrafts.isNotEmpty()) {
                val anyCaption = audioDrafts.firstOrNull { it.caption.isNotBlank() }?.caption ?: ""
                val chunks = audioDrafts.chunked(10)
                chunks.forEachIndexed { idx, chunk ->
                    val chunkCap = if (idx == chunks.lastIndex) anyCaption else ""
                    val totalBytes = chunk.sumOf { d -> MediaCompressor.queryMediaSizeBytes(appCtx, d.uri) }
                    val mapped = chunk.mapIndexed { i, d -> d.toMessageAttachment(colorSeed = (i % 6) + 1) }
                    enqueueNonMedia(
                        if (mapped.size == 1) mapped[0] else MessageAttachment.MusicGroup(mapped),
                        chunkCap,
                        totalBytes = totalBytes
                    )
                }
            }

            drafts.forEach { d ->
                when (d) {
                    is AttachmentDraft.Location -> enqueueNonMedia(
                        MessageAttachment.Geo(
                            address = d.address ?: "${d.lat}, ${d.lon}",
                            lat = d.lat,
                            lon = d.lon
                        )
                    )
                    is AttachmentDraft.Contact -> enqueueNonMedia(
                        MessageAttachment.Contact(
                            name = d.name,
                            phone = d.fingerprint.ifBlank { d.phones.firstOrNull() ?: "" },
                            fingerprint = d.fingerprint,
                            isSasVerified = d.isSasVerified
                        )
                    )
                    else -> Unit
                }
            }
        }
    }

    private suspend fun removeSinglePendingItem(
        appCtx: Context,
        sessionId: String,
        messageId: String,
        itemUri: String,
        repository: ChatMessagesRepository,
        chatsRepository: ChatListRepository
    ) {
        val current = repository.loadMessages(sessionId).firstOrNull { it.id == messageId } ?: return
        when (val att = current.attachment) {
            is MessageAttachment.MediaAlbum -> {
                val remaining = att.items.filterNot { it.uri == itemUri }
                when {
                    remaining.isEmpty() -> cancelAndRemoveMessage(appCtx, sessionId, messageId, repository)
                    remaining.size == 1 -> {
                        val s = remaining[0]
                        val updated = current.copy(
                            attachment = MessageAttachment.Photo(
                                label = "",
                                colorSeed = 1,
                                isVideo = s.isVideo,
                                uri = s.uri,
                                hasSpoiler = s.hasSpoiler,
                                coverUri = s.coverUri,
                                isHd = s.isHd
                            )
                        )
                        repository.updateMessage(sessionId, updated)
                        chatsRepository.updateLastMessage(sessionId, updated.text, updated.epochMs, updated.attachment)
                    }
                    else -> {
                        val updated = current.copy(attachment = att.copy(items = remaining))
                        repository.updateMessage(sessionId, updated)
                    }
                }
            }
            else -> cancelAndRemoveMessage(appCtx, sessionId, messageId, repository)
        }
    }

    private suspend fun cancelAndRemoveMessage(
        appCtx: Context,
        sessionId: String,
        messageId: String,
        repository: ChatMessagesRepository
    ) {
        MediaUploadTracker.completeMessageUploads(messageId)
        com.anongram.app.features.transfer.PendingMediaUploadStore.removeByMessageIdAndCleanup(appCtx, messageId)
        val pid = runCatching { KeystoreVault(appCtx).loadIdentity()?.publicId }.getOrNull()
        val scope = pid?.let { AnonGramEncryptedDb.normalizeScope(it) } ?: AnonGramEncryptedDb.activeAccountScope
        runCatching {
            PendingOutboxStore.removeAndMarkDelivered(
                context = appCtx,
                rawAccountScope = scope,
                chatId = sessionId,
                messageId = messageId,
                recordReceipt = false
            )
        }
        repository.deleteMessage(sessionId, messageId, forEveryone = false)
    }
}
