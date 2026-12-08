package com.anongram.app.features.chats.ui.components.bubble

import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import com.anongram.app.features.chats.input.banner.ChatActionBannerBus
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Reply
import androidx.compose.material.icons.outlined.Android
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.Forward
import androidx.compose.material.icons.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.features.chats.attach.tabs.gallery.loadMediaThumbnail
import com.anongram.app.features.chats.media.MediaUploadItemState
import com.anongram.app.features.chats.media.MediaUploadTracker
import com.anongram.app.features.chats.media.data.MediaVaultManager
import com.anongram.app.features.chats.messages.domain.ChatMessage
import com.anongram.app.features.chats.messages.domain.FileKind
import com.anongram.app.features.chats.messages.domain.MessageAttachment
import com.anongram.app.features.chats.messages.domain.timeLabel
import com.anongram.app.features.chats.viewer.savePhotoToDeviceGallery
import com.anongram.app.features.chats.viewer.sharePhotoSystemChooser
import com.anongram.app.features.settings.data_storage.i18n.DataStorageI18n
import com.anongram.app.features.transfer.PendingMediaDownloadStore
import com.anongram.app.features.transfer.PendingMediaUiState
import com.anongram.app.features.transfer.RelayMediaTransferManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Строка файла или фотографии без сжатия внутри пузыря (одиночной или в группе до 10 шт.)
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ChatFileItemRow(
    message: ChatMessage,
    file: MessageAttachment.File,
    fileIndex: Int = 0,
    isIncoming: Boolean,
    accent: Color,
    searchQuery: String,
    showThreeDots: Boolean,
    showBottomTimestamp: Boolean,
    isSelectionMode: Boolean,
    isItemSelected: Boolean,
    isPinned: Boolean = false,
    onItemClick: () -> Unit?,
    onItemLongClick: () -> Unit,
    onSwipeReply: () -> Unit,
    onForwardItem: () -> Unit,
    onPinItem: (() -> Unit)? = null,
    onEditItem: (() -> Unit)? = null,
    onDeleteItem: () -> Unit,
    onRetry: () -> Unit,
    onOpenPhotoAt: (Int) -> Unit
) {
    val scheme = LocalAnonGramScheme.current
    val storageStrings = DataStorageI18n.current
    val bubbleText = if (isIncoming) scheme.incomingText else scheme.outgoingText
    val bubbleSubtext = bubbleText.copy(alpha = 0.70f)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var isMenuOpen by remember { mutableStateOf(false) }
    val ext = remember(file.name) { file.name.substringAfterLast('.', "").lowercase() }
    val isImageFile = file.kind == FileKind.IMAGE ||
        ext in setOf("jpg", "jpeg", "png", "webp", "heic", "gif", "bmp")
    val isVideoFile = file.kind == FileKind.VIDEO ||
        ext in setOf("mp4", "mov", "mkv", "webm", "3gp", "avi", "m4v")
    val isVisualFile = isImageFile || isVideoFile

    val uploadState = MediaUploadTracker.rememberState(message.id, file.uri)
    val vaultFileId = remember(file.uri) { MediaVaultManager.extractFileId(file.uri) }
    val pendingDownload = PendingMediaDownloadStore.rememberState(vaultFileId)
    val isDownloadDone = pendingDownload == null
    val parsedUri = remember(file.uri) { file.uri?.let { runCatching { Uri.parse(it) }.getOrNull() } }
    var thumbBitmap by remember(file.uri) { mutableStateOf<ImageBitmap?>(null) }
    var isLocallyDeleted by remember(file.uri) { mutableStateOf(false) }
    val microThumbBitmap = remember(pendingDownload?.descriptor?.thumbB64) {
        val b64 = pendingDownload?.descriptor?.thumbB64.orEmpty()
        if (b64.isBlank()) null
        else runCatching {
            val raw = Base64.decode(b64, Base64.DEFAULT)
            BitmapFactory.decodeByteArray(raw, 0, raw.size)?.asImageBitmap()
        }.getOrNull()
    }

    LaunchedEffect(parsedUri, isVisualFile, isDownloadDone, vaultFileId) {
        if (!isDownloadDone) {
            isLocallyDeleted = false
            return@LaunchedEffect
        }
        if (isVisualFile && parsedUri != null && thumbBitmap == null) {
            val quick = withContext(Dispatchers.IO) { loadMediaThumbnail(context, parsedUri) }
            if (quick != null) {
                thumbBitmap = quick.asImageBitmap()
                isLocallyDeleted = false
            } else if (vaultFileId != null) {
                val exists = withContext(Dispatchers.IO) { MediaVaultManager.getIndexedMetadata(vaultFileId) != null }
                isLocallyDeleted = !exists
            }
        } else if (vaultFileId != null) {
            val exists = withContext(Dispatchers.IO) { MediaVaultManager.getIndexedMetadata(vaultFileId) != null }
            isLocallyDeleted = !exists
        }
    }

    val extLabel = remember(file.name, file.kind) {
        val uExt = file.name.substringAfterLast('.', "").uppercase()
        if (uExt.isNotBlank() && uExt.length <= 5) uExt else file.kind.label
    }

    val startOrHandleTap = {
        if (isSelectionMode) {
            onItemClick()
        } else if (uploadState != null) {
            // Отмена активной отправки разрешена ТОЛЬКО по центральному крестику (✕)
            Unit
        } else if (pendingDownload != null) {
            if (isVideoFile && RelayMediaTransferManager.canStreamUri(context, file.uri)) {
                onOpenPhotoAt(fileIndex)
            } else if (!pendingDownload.isDownloading && vaultFileId != null) {
                RelayMediaTransferManager.downloadPendingByFileId(context, vaultFileId)
            }
        } else if (isLocallyDeleted) {
            Unit
        } else if (isVisualFile && !file.uri.isNullOrBlank()) {
            onOpenPhotoAt(fileIndex)
        } else {
            openFileInSystemViewer(context, file)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = { startOrHandleTap() },
                onLongClick = onItemLongClick
            )
            .padding(vertical = 3.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Левая часть: круг 48.dp с превью для фото/видео без сжатия (или иконкой файла) и реальным спиннером загрузки/отправки
            Box(contentAlignment = Alignment.Center) {
                if (isVisualFile) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(scheme.surface)
                            .clickable(enabled = !isSelectionMode) { startOrHandleTap() },
                        contentAlignment = Alignment.Center
                    ) {
                        val previewBmp = thumbBitmap ?: microThumbBitmap
                        if (previewBmp != null) {
                            Image(
                                bitmap = previewBmp,
                                contentDescription = file.name,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .then(
                                        if (thumbBitmap == null || pendingDownload != null || uploadState != null) {
                                            Modifier.blur(6.dp)
                                        } else {
                                            Modifier
                                        }
                                    )
                            )
                        } else {
                            Icon(
                                imageVector = if (isVideoFile) Icons.Outlined.Videocam else Icons.Outlined.InsertDriveFile,
                                contentDescription = null,
                                tint = accent,
                                modifier = Modifier.size(22.dp)
                            )
                        }

                        if (uploadState != null || pendingDownload != null) {
                            CircleTransferOverlay(
                                uploadState = uploadState,
                                pendingDownload = pendingDownload,
                                tint = Color.White,
                                onCancelUpload = {
                                    val u = file.uri
                                    if (u != null) MediaUploadTracker.cancelItem(message.id, u)
                                    else MediaUploadTracker.cancelMessage(message.id)
                                },
                                onStartDownload = {
                                    vaultFileId?.let { RelayMediaTransferManager.downloadPendingByFileId(context, it) }
                                },
                                onCancelDownload = {
                                    vaultFileId?.let { RelayMediaTransferManager.cancelDownload(it) }
                                }
                            )
                        } else if (isVideoFile && !isLocallyDeleted) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(Color.Black.copy(alpha = 0.32f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.PlayArrow,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }
                    }
                } else {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(if (isIncoming) accent else bubbleText)
                            .clickable(enabled = !isSelectionMode) { startOrHandleTap() },
                        contentAlignment = Alignment.Center
                    ) {
                        if (uploadState != null || pendingDownload != null) {
                            CircleTransferOverlay(
                                uploadState = uploadState,
                                pendingDownload = pendingDownload,
                                tint = if (isIncoming) scheme.onAccent else scheme.outgoingBubbleStart,
                                fillScrim = false,
                                onCancelUpload = {
                                    val u = file.uri
                                    if (u != null) MediaUploadTracker.cancelItem(message.id, u)
                                    else MediaUploadTracker.cancelMessage(message.id)
                                },
                                onStartDownload = {
                                    vaultFileId?.let { RelayMediaTransferManager.downloadPendingByFileId(context, it) }
                                },
                                onCancelDownload = {
                                    vaultFileId?.let { RelayMediaTransferManager.cancelDownload(it) }
                                }
                            )
                        } else {
                            val icon = when {
                                file.kind == FileKind.APK || ext == "apk" -> Icons.Outlined.Android
                                file.kind == FileKind.PDF || file.kind == FileKind.DOC -> Icons.Outlined.Description
                                else -> Icons.Outlined.InsertDriveFile
                            }
                            Icon(
                                imageVector = icon,
                                contentDescription = null,
                                tint = if (isIncoming) scheme.onAccent else scheme.outgoingBubbleStart,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                    }
                }

                // В режиме выбора на отдельном файле загорается только круглая галочка
                if (isSelectionMode) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .size(20.dp)
                            .clip(CircleShape)
                            .background(if (isItemSelected) scheme.accent else Color.Black.copy(alpha = 0.55f))
                            .border(1.5.dp, Color.White, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        if (isItemSelected) {
                            Icon(
                                imageVector = Icons.Outlined.Check,
                                contentDescription = "Выбрано",
                                tint = scheme.onAccent,
                                modifier = Modifier.size(13.dp)
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.width(10.dp))

            // Центральная часть: имя файла и снизу размер + расширение
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = if (showThreeDots) 24.dp else 4.dp)
            ) {
                Text(
                    text = if (searchQuery.isNotBlank()) {
                        buildHighlightedText(file.name, searchQuery, accent)
                    } else {
                        AnnotatedString(file.name)
                    },
                    color = bubbleText,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(2.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val statusSubText = when {
                        uploadState != null && uploadState.totalBytes > 0L -> {
                            val pct = (uploadState.progress * 100f).toInt().coerceIn(0, 100)
                            "${file.sizeLabel} • $pct%"
                        }
                        uploadState != null -> "${file.sizeLabel} $extLabel"
                        pendingDownload != null && pendingDownload.isDownloading && pendingDownload.totalBytes > 0L -> {
                            val pct = (pendingDownload.progress * 100f).toInt().coerceIn(0, 100)
                            "${file.sizeLabel} • $pct%"
                        }
                        isLocallyDeleted -> storageStrings.mediaDeletedPlaceholder
                        else -> "${file.sizeLabel} $extLabel"
                    }
                    Text(
                        text = statusSubText,
                        color = bubbleSubtext,
                        fontSize = 12.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (file.isHd && !isLocallyDeleted) {
                        Spacer(modifier = Modifier.width(6.dp))
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(5.dp))
                                .background(bubbleText.copy(alpha = 0.16f))
                                .padding(horizontal = 5.dp, vertical = 1.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "HD",
                                color = bubbleText,
                                fontSize = 9.5.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }

        // Кнопка «⋮» в правом верхнем углу
        if (showThreeDots) {
            Box(
                modifier = Modifier.align(Alignment.TopEnd)
            ) {
                IconButton(
                    onClick = { isMenuOpen = true },
                    modifier = Modifier.size(26.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.MoreVert,
                        contentDescription = "Меню файла",
                        tint = bubbleSubtext,
                        modifier = Modifier.size(18.dp)
                    )
                }

                DropdownMenu(
                    expanded = isMenuOpen,
                    onDismissRequest = { isMenuOpen = false },
                    containerColor = scheme.card,
                    modifier = Modifier
                        .width(235.dp)
                        .background(scheme.card, RoundedCornerShape(16.dp))
                        .border(0.5.dp, scheme.cardBorder, RoundedCornerShape(16.dp))
                ) {
                    DropdownMenuItem(
                        text = { Text("Ответить", color = scheme.textPrimary, fontSize = 14.5.sp) },
                        leadingIcon = {
                            Icon(Icons.AutoMirrored.Outlined.Reply, null, tint = scheme.textPrimary, modifier = Modifier.size(20.dp))
                        },
                        onClick = {
                            isMenuOpen = false
                            onSwipeReply()
                        }
                    )

                    DropdownMenuItem(
                        text = {
                            Text(
                                text = if (isImageFile) "Сохранить в галерею" else "Сохранить в загрузки",
                                color = scheme.textPrimary,
                                fontSize = 14.5.sp
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Outlined.Download,
                                contentDescription = null,
                                tint = scheme.textPrimary,
                                modifier = Modifier.size(20.dp)
                            )
                        },
                        onClick = {
                            isMenuOpen = false
                            scope.launch {
                                if (isImageFile && !file.uri.isNullOrBlank()) {
                                    val ok = savePhotoToDeviceGallery(context, file.uri)
                                    ChatActionBannerBus.show(
                                        icon = if (ok) Icons.Outlined.FileDownload else Icons.Outlined.ErrorOutline,
                                        isError = !ok
                                    ) { s ->
                                        if (ok) s.bannerSavedToGalleryNamed(file.name) else s.bannerPhotoSaveFailed
                                    }
                                } else {
                                    val ok = saveFileToDeviceDownloads(context, file)
                                    ChatActionBannerBus.show(
                                        icon = if (ok) Icons.Outlined.FileDownload else Icons.Outlined.ErrorOutline,
                                        isError = !ok
                                    ) { s ->
                                        if (ok) s.bannerSavedToDownloadsNamed(file.name) else s.bannerFileSaveFailed
                                    }
                                }
                            }
                        }
                    )

                    DropdownMenuItem(
                        text = { Text("Поделиться", color = scheme.textPrimary, fontSize = 14.5.sp) },
                        leadingIcon = {
                            Icon(Icons.Outlined.Share, null, tint = scheme.textPrimary, modifier = Modifier.size(20.dp))
                        },
                        onClick = {
                            isMenuOpen = false
                            if (!file.uri.isNullOrBlank()) {
                                sharePhotoSystemChooser(context, file.uri)
                            } else {
                                shareTextOrFileFallback(context, file.name)
                            }
                        }
                    )

                    DropdownMenuItem(
                        text = { Text("Переслать", color = scheme.textPrimary, fontSize = 14.5.sp) },
                        leadingIcon = {
                            Icon(Icons.Outlined.Forward, null, tint = scheme.textPrimary, modifier = Modifier.size(20.dp))
                        },
                        onClick = {
                            isMenuOpen = false
                            onForwardItem()
                        }
                    )

                    DropdownMenuItem(
                        text = { Text(if (isPinned) "Открепить" else "Закрепить", color = scheme.textPrimary, fontSize = 14.5.sp) },
                        leadingIcon = {
                            Icon(Icons.Outlined.PushPin, null, tint = scheme.textPrimary, modifier = Modifier.size(20.dp))
                        },
                        onClick = {
                            isMenuOpen = false
                            onPinItem?.invoke()
                        }
                    )

                    DropdownMenuItem(
                        text = { Text("Изменить", color = scheme.textPrimary, fontSize = 14.5.sp) },
                        leadingIcon = {
                            Icon(Icons.Outlined.Edit, null, tint = scheme.textPrimary, modifier = Modifier.size(20.dp))
                        },
                        onClick = {
                            isMenuOpen = false
                            onEditItem?.invoke()
                        }
                    )

                    DropdownMenuItem(
                        text = { Text("Удалить", color = Color(0xFFFF5252), fontSize = 14.5.sp) },
                        leadingIcon = {
                            Icon(Icons.Outlined.Delete, null, tint = Color(0xFFFF5252), modifier = Modifier.size(20.dp))
                        },
                        onClick = {
                            isMenuOpen = false
                            onDeleteItem()
                        }
                    )
                }
            }
        }

        // Время и галочки в правом нижнем углу последнего элемента
        if (showBottomTimestamp) {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 2.dp, bottom = 1.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = message.timeLabel(),
                    color = bubbleSubtext,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace
                )
                if (!isIncoming) {
                    Spacer(modifier = Modifier.width(3.dp))
                    DeliveryStatus(
                        status = message.status,
                        onRetry = onRetry,
                        mutedTint = bubbleSubtext,
                        isMediaLoading = true
                    )
                }
            }
        }
    }
}

/**
 * Общий круговой индикатор прогресса выгрузки/скачивания для файлов, фото/видео без сжатия и музыки.
 */
@Composable
internal fun CircleTransferOverlay(
    uploadState: MediaUploadItemState?,
    pendingDownload: PendingMediaUiState?,
    tint: Color,
    fillScrim: Boolean = true,
    onCancelUpload: () -> Unit,
    onStartDownload: () -> Unit,
    onCancelDownload: () -> Unit = {}
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .then(if (fillScrim) Modifier.background(Color.Black.copy(alpha = 0.48f)) else Modifier)
            .clickable {
                when {
                    uploadState != null -> onCancelUpload()
                    pendingDownload != null && pendingDownload.isDownloading -> onCancelDownload()
                    pendingDownload != null && !pendingDownload.isDownloading -> onStartDownload()
                }
            },
        contentAlignment = Alignment.Center
    ) {
        when {
            uploadState != null -> {
                val animatedProg by animateFloatAsState(
                    targetValue = uploadState.progress.coerceIn(0.05f, 1f),
                    label = "fileUploadRing"
                )
                if ((uploadState.progress > 0.02f && uploadState.totalBytes > 0L) ||
                    uploadState.phase == com.anongram.app.features.chats.media.UploadPhase.WAITING_NETWORK
                ) {
                    CircularProgressIndicator(
                        progress = { animatedProg },
                        color = tint,
                        trackColor = tint.copy(alpha = 0.25f),
                        strokeWidth = 2.5.dp,
                        modifier = Modifier.size(34.dp)
                    )
                } else {
                    CircularProgressIndicator(
                        color = tint,
                        trackColor = tint.copy(alpha = 0.25f),
                        strokeWidth = 2.5.dp,
                        modifier = Modifier.size(34.dp)
                    )
                }
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(16.dp)
                )
            }
            pendingDownload != null && pendingDownload.isDownloading -> {
                val animatedProg by animateFloatAsState(
                    targetValue = pendingDownload.progress.coerceIn(0.03f, 1f),
                    label = "fileDownloadRing"
                )
                if (pendingDownload.progress > 0.02f && pendingDownload.totalBytes > 0L) {
                    CircularProgressIndicator(
                        progress = { animatedProg },
                        color = tint,
                        trackColor = tint.copy(alpha = 0.25f),
                        strokeWidth = 2.5.dp,
                        modifier = Modifier.size(34.dp)
                    )
                } else {
                    CircularProgressIndicator(
                        color = tint,
                        trackColor = tint.copy(alpha = 0.25f),
                        strokeWidth = 2.5.dp,
                        modifier = Modifier.size(34.dp)
                    )
                }
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(16.dp)
                )
            }
            pendingDownload != null -> {
                Icon(
                    imageVector = Icons.Outlined.Download,
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(21.dp)
                )
            }
        }
    }
}
