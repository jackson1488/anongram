package com.anongram.app.features.chats.input.attach

import android.content.Context
import com.anongram.app.features.chats.attach.api.AttachmentDraft
import com.anongram.app.features.chats.media.MediaCompressor
import com.anongram.app.features.chats.media.MediaUploadTracker
import com.anongram.app.features.chats.media.UploadPhase
import com.anongram.app.features.chats.messages.domain.FileKind
import com.anongram.app.features.chats.messages.domain.MessageAttachment
import com.anongram.app.features.chats.messages.state.ChatMessagesViewModel
import com.anongram.app.features.chats.input.editor.TextStyleFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Единый маппер черновиков вложений (отправка с группировкой по 10 шт.,
 * замена 1-на-1 при редактировании и форматирование текста из полного редактора).
 */
internal fun AttachmentDraft.File.toMessageAttachment(): MessageAttachment.File {
    val ext = name.substringAfterLast('.', "").lowercase()
    val kind = when (ext) {
        "jpg", "jpeg", "png", "webp", "heic", "gif", "bmp" -> FileKind.IMAGE
        "mp4", "mov", "mkv", "webm", "3gp", "avi", "m4v" -> FileKind.VIDEO
        "pdf" -> FileKind.PDF
        "apk" -> FileKind.APK
        "doc", "docx", "txt", "rtf" -> FileKind.DOC
        "zip", "rar", "7z", "tar", "gz" -> FileKind.ARCHIVE
        else -> FileKind.UNKNOWN
    }
    val kb = size / 1024.0
    val sizeLabel = if (kb >= 1024.0) {
        String.format(Locale.forLanguageTag("ru"), "%.1f MB", kb / 1024.0)
    } else {
        String.format(Locale.forLanguageTag("ru"), "%.1f KB", kb.coerceAtLeast(0.1))
    }
    return MessageAttachment.File(
        name = name,
        sizeLabel = sizeLabel,
        kind = kind,
        uri = uri.toString(),
        isHd = kind == FileKind.VIDEO
    )
}

internal fun AttachmentDraft.Audio.toMessageAttachment(colorSeed: Int = 1): MessageAttachment.Music {
    val min = durationMs / 60000
    val sec = (durationMs % 60000) / 1000
    val durLabel = String.format("%d:%02d", min, sec)
    return MessageAttachment.Music(
        title = title,
        artist = artist,
        durationLabel = durLabel,
        colorSeed = colorSeed,
        uri = uri.toString()
    )
}

internal fun sendOptimisticAttachDraftsToChat(
    context: Context,
    scope: CoroutineScope,
    drafts: List<AttachmentDraft>,
    viewModel: ChatMessagesViewModel
) {
    val groupedMedia = drafts.filterIsInstance<AttachmentDraft.Media>().filter { !it.ungrouped }
    if (groupedMedia.isNotEmpty()) {
        val anyCaption = groupedMedia.firstOrNull { it.caption.isNotBlank() }?.caption ?: ""
        val mediaChunks = groupedMedia.chunked(10)
        mediaChunks.forEachIndexed { chunkIdx, chunk ->
            val chunkCaption = if (chunkIdx == mediaChunks.lastIndex) anyCaption else ""
            launchOptimisticMediaChunk(context, scope, chunk, chunkCaption, viewModel)
        }
    }

    drafts.filterIsInstance<AttachmentDraft.Media>().filter { it.ungrouped }.forEach { draft ->
        launchOptimisticMediaChunk(context, scope, listOf(draft), draft.caption, viewModel)
    }

    val nonMediaDrafts = drafts.filterNot { it is AttachmentDraft.Media }
    if (nonMediaDrafts.isNotEmpty()) {
        sendAttachDraftsToChat(nonMediaDrafts, viewModel)
    }
}

private fun launchOptimisticMediaChunk(
    context: Context,
    scope: CoroutineScope,
    chunk: List<AttachmentDraft.Media>,
    caption: String,
    viewModel: ChatMessagesViewModel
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

    val messageId = viewModel.insertPendingAttachment(initialAttachment, caption)

    scope.launch(Dispatchers.IO) {
        val results = chunk.map { media ->
            val origUriStr = media.uri.toString()
            val totalBytes = MediaCompressor.queryMediaSizeBytes(context, media.uri)
            val job = async {
                try {
                    val outUri = MediaCompressor.compressSingleMedia(
                        context = context,
                        sourceUri = media.uri,
                        isVideo = media.isVideo,
                        hd = media.hd,
                        onTempFileCreated = { tempFile ->
                            MediaUploadTracker.attachTempFile(messageId, origUriStr, tempFile)
                        },
                        onProgress = { progress ->
                            MediaUploadTracker.update(
                                messageId = messageId,
                                uri = origUriStr,
                                progress = progress,
                                processedBytes = (totalBytes * progress).toLong(),
                                totalBytes = totalBytes,
                                phase = UploadPhase.COMPRESSING
                            )
                        }
                    )
                    MediaUploadTracker.complete(messageId, origUriStr)
                    val outUriStr = outUri.toString()
                    com.anongram.app.features.chats.mediaeditor.model.VideoLiveEditRegistry.alias(origUriStr, outUriStr)
                    com.anongram.app.features.chats.attach.tabs.gallery.mediaSizeCache.get(origUriStr)?.let { (w, h) ->
                        com.anongram.app.features.chats.attach.tabs.gallery.putMediaDimensions(outUriStr, w, h)
                    }
                    media.copy(uri = outUri)
                } catch (_: CancellationException) {
                    MediaUploadTracker.complete(messageId, origUriStr)
                    null
                } catch (_: Throwable) {
                    MediaUploadTracker.complete(messageId, origUriStr)
                    media
                }
            }
            MediaUploadTracker.register(
                messageId = messageId,
                uri = origUriStr,
                totalBytes = totalBytes,
                job = job,
                onCancel = {
                    viewModel.cancelPendingMediaItem(messageId, origUriStr)
                }
            )
            job
        }.awaitAll().filterNotNull()

        if (results.isEmpty()) return@launch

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
        viewModel.finishPendingAttachment(messageId, finalAttachment)
    }
}

internal fun sendAttachDraftsToChat(
    drafts: List<AttachmentDraft>,
    viewModel: ChatMessagesViewModel
) {
    // 1. Сжатые медиа с группировкой (до 10 шт. в альбом)
    val groupedMedia = drafts.filterIsInstance<AttachmentDraft.Media>().filter { !it.ungrouped }
    if (groupedMedia.isNotEmpty()) {
        val anyCaption = groupedMedia.firstOrNull { it.caption.isNotBlank() }?.caption ?: ""
        val mediaChunks = groupedMedia.chunked(10)
        mediaChunks.forEachIndexed { chunkIdx, chunk ->
            val chunkCaption = if (chunkIdx == mediaChunks.lastIndex) anyCaption else ""
            if (chunk.size == 1) {
                val m = chunk[0]
                viewModel.sendAttachment(
                    MessageAttachment.Photo(
                        label = "",
                        colorSeed = 1,
                        isVideo = m.isVideo,
                        uri = m.uri.toString(),
                        hasSpoiler = m.hasSpoiler,
                        coverUri = m.coverUri?.toString(),
                        isHd = m.hd
                    ),
                    caption = chunkCaption
                )
            } else {
                viewModel.sendAttachment(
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
                    ),
                    caption = chunkCaption
                )
            }
        }
    }

    // 2. Сжатые медиа «Отправить без группировки» — каждое отдельным пузырём
    drafts.filterIsInstance<AttachmentDraft.Media>().filter { it.ungrouped }.forEach { draft ->
        viewModel.sendAttachment(
            MessageAttachment.Photo(
                label = "",
                colorSeed = 1,
                isVideo = draft.isVideo,
                uri = draft.uri.toString(),
                hasSpoiler = draft.hasSpoiler,
                coverUri = draft.coverUri?.toString(),
                isHd = draft.hd
            ),
            caption = draft.caption
        )
    }

    // 3. Файлы и фото без сжатия — слитно группами по 10 штук
    val fileDrafts = drafts.filterIsInstance<AttachmentDraft.File>()
    if (fileDrafts.isNotEmpty()) {
        val anyFileCaption = fileDrafts.firstOrNull { it.caption.isNotBlank() }?.caption ?: ""
        val fileChunks = fileDrafts.chunked(10)
        fileChunks.forEachIndexed { chunkIdx, chunk ->
            val chunkCaption = if (chunkIdx == fileChunks.lastIndex) anyFileCaption else ""
            val mappedFiles = chunk.map { it.toMessageAttachment() }
            if (mappedFiles.size == 1) {
                viewModel.sendAttachment(mappedFiles[0], caption = chunkCaption)
            } else {
                viewModel.sendAttachment(MessageAttachment.FileGroup(items = mappedFiles), caption = chunkCaption)
            }
        }
    }

    // 4. Музыка — слитно группами по 10 треков
    val audioDrafts = drafts.filterIsInstance<AttachmentDraft.Audio>()
    if (audioDrafts.isNotEmpty()) {
        val anyAudioCaption = audioDrafts.firstOrNull { it.caption.isNotBlank() }?.caption ?: ""
        val audioChunks = audioDrafts.chunked(10)
        audioChunks.forEachIndexed { chunkIdx, chunk ->
            val chunkCaption = if (chunkIdx == audioChunks.lastIndex) anyAudioCaption else ""
            val mappedTracks = chunk.mapIndexed { idx, draft ->
                draft.toMessageAttachment(colorSeed = (idx % 6) + 1)
            }
            if (mappedTracks.size == 1) {
                viewModel.sendAttachment(mappedTracks[0], caption = chunkCaption)
            } else {
                viewModel.sendAttachment(MessageAttachment.MusicGroup(items = mappedTracks), caption = chunkCaption)
            }
        }
    }

    // 5. Контакты и геопозиции — отправляются поштучно
    drafts.forEach { draft ->
        when (draft) {
            is AttachmentDraft.Location -> {
                viewModel.sendAttachment(
                    MessageAttachment.Geo(
                        address = draft.address ?: "${draft.lat}, ${draft.lon}",
                        lat = draft.lat,
                        lon = draft.lon
                    )
                )
            }
            is AttachmentDraft.Contact -> {
                viewModel.sendAttachment(
                    MessageAttachment.Contact(
                        name = draft.name,
                        phone = draft.fingerprint.ifBlank { draft.phones.firstOrNull() ?: "" },
                        fingerprint = draft.fingerprint,
                        isSasVerified = draft.isSasVerified
                    )
                )
            }
            else -> Unit
        }
    }
}

internal fun mapSingleReplaceDraft(draft: AttachmentDraft): Pair<MessageAttachment?, String?> = when (draft) {
    is AttachmentDraft.Media -> MessageAttachment.Photo(
        label = "",
        colorSeed = 1,
        isVideo = draft.isVideo,
        uri = draft.uri.toString(),
        hasSpoiler = draft.hasSpoiler,
        coverUri = draft.coverUri?.toString(),
        isHd = draft.hd
    ) to draft.caption
    is AttachmentDraft.File -> draft.toMessageAttachment() to draft.caption
    is AttachmentDraft.Audio -> draft.toMessageAttachment(colorSeed = 1) to draft.caption
    else -> null to null
}

internal fun formatFullEditorMessageText(
    text: String,
    format: TextStyleFormat,
    language: String
): String = when (format) {
    TextStyleFormat.CODE -> if (text.startsWith("```")) text else "```$language\n$text\n```"
    TextStyleFormat.SPOILER -> if (text.contains("||")) text else "||$text||"
    TextStyleFormat.HEADING -> if (text.startsWith("#")) text else "# $text"
    TextStyleFormat.QUOTE -> if (text.startsWith(">")) text else "> $text"
    TextStyleFormat.CALLOUT -> if (text.startsWith(">>>")) text else ">>> $text"
    else -> text
}
