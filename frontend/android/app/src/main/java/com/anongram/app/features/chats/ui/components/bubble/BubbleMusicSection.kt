package com.anongram.app.features.chats.ui.components.bubble

import com.anongram.app.features.chats.input.banner.ChatActionBannerBus
import androidx.compose.foundation.ExperimentalFoundationApi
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
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.Forward
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import com.anongram.app.features.chats.media.player.ChatAudioController
import com.anongram.app.features.chats.media.player.ChatTrack
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.features.chats.messages.domain.ChatMessage
import com.anongram.app.features.chats.messages.domain.MessageAttachment
import com.anongram.app.features.chats.messages.domain.timeLabel
import kotlinx.coroutines.launch

import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import com.anongram.app.features.chats.media.MediaUploadTracker
import com.anongram.app.features.chats.media.data.MediaVaultManager
import com.anongram.app.features.chats.media.player.AudioMetadataHelper
import com.anongram.app.features.transfer.PendingMediaDownloadStore
import com.anongram.app.features.transfer.RelayMediaTransferManager
import kotlin.math.roundToInt

/**
 * Строка музыкального трека (одиночного или в слитной группе до 10 треков)
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ChatMusicItemRow(
    message: ChatMessage,
    music: MessageAttachment.Music,
    isIncoming: Boolean,
    accent: Color,
    searchQuery: String,
    showThreeDots: Boolean,
    showBottomTimestamp: Boolean,
    isSelectionMode: Boolean,
    isItemSelected: Boolean,
    isPinned: Boolean = false,
    onPlayTrack: ((ChatTrack) -> Unit)? = null,
    onItemClick: () -> Unit,
    onItemLongClick: () -> Unit,
    onSwipeReply: () -> Unit,
    onForwardItem: () -> Unit,
    onPinItem: (() -> Unit)? = null,
    onEditItem: (() -> Unit)? = null,
    onDeleteItem: () -> Unit,
    onRetry: () -> Unit
) {
    val scheme = LocalAnonGramScheme.current
    val bubbleText = if (isIncoming) scheme.incomingText else scheme.outgoingText
    val bubbleSubtext = bubbleText.copy(alpha = 0.72f)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val audioController = remember { ChatAudioController.getInstance(context) }
    val playerState by audioController.state.collectAsState()
    val isCurrentlyActive = playerState.currentTrack?.title == music.title
    val isPlaying = isCurrentlyActive && playerState.isPlaying
    var isMenuOpen by remember { mutableStateOf(false) }

    val uploadState = MediaUploadTracker.rememberState(message.id, music.uri)
    val vaultFileId = remember(music.uri) { MediaVaultManager.extractFileId(music.uri) }
    val pendingDownload = PendingMediaDownloadStore.rememberState(vaultFileId)

    var albumArt by remember(music.uri, music.title, music.artist) {
        mutableStateOf(AudioMetadataHelper.getCachedArt(music.uri ?: "${music.artist}_${music.title}"))
    }
    LaunchedEffect(music.uri, music.title, music.artist, pendingDownload == null) {
        if (albumArt == null && pendingDownload == null) {
            val parsedUri = music.uri?.let { android.net.Uri.parse(it) }
            val meta = AudioMetadataHelper.extractMetadata(context, parsedUri, music.title, music.artist)
            albumArt = meta.albumArt
        }
    }

    val displayTitle = remember(music.artist, music.title) {
        if (music.artist.isNotBlank() && music.artist != "Неизвестен" && !music.title.contains(music.artist)) {
            "${music.artist} — ${music.title}"
        } else {
            music.title
        }
    }

    val togglePlay = {
        if (pendingDownload != null && !RelayMediaTransferManager.canStreamUri(context, music.uri)) {
            if (!pendingDownload.isDownloading && vaultFileId != null) {
                RelayMediaTransferManager.downloadPendingByFileId(context, vaultFileId)
            }
        } else if (isCurrentlyActive) {
            audioController.togglePlayPause()
        } else {
            val durMs = AudioMetadataHelper.parseDurationLabelToMs(music.durationLabel)
            val track = ChatTrack(
                id = "${message.id}_${music.title}",
                messageId = message.id,
                title = music.title,
                artist = music.artist,
                performer = if (music.artist.isNotBlank() && music.artist != "Неизвестен") music.artist else "AnonGram",
                durationLabel = music.durationLabel,
                durationMs = durMs,
                sizeLabel = music.sizeLabel,
                albumArtBitmap = albumArt,
                uri = music.uri?.let { android.net.Uri.parse(it) } ?: android.net.Uri.EMPTY
            )
            onPlayTrack?.invoke(track) ?: audioController.play(listOf(track), track)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = {
                    if (isSelectionMode) {
                        onItemClick()
                    } else {
                        togglePlay()
                    }
                },
                onLongClick = onItemLongClick
            )
            .padding(vertical = 4.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(contentAlignment = Alignment.Center) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .clickable {
                            if (isSelectionMode) onItemClick() else togglePlay()
                        },
                    contentAlignment = Alignment.Center
                ) {
                    if (albumArt != null) {
                        Image(
                            bitmap = albumArt!!.asImageBitmap(),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color.Black.copy(alpha = 0.35f)),
                            contentAlignment = Alignment.Center
                        ) {
                            if (uploadState != null || pendingDownload != null) {
                                CircleTransferOverlay(
                                    uploadState = uploadState,
                                    pendingDownload = pendingDownload,
                                    tint = Color.White,
                                    fillScrim = false,
                                    onCancelUpload = {
                                        val u = music.uri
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
                                Icon(
                                    imageVector = if (isPlaying) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                                    contentDescription = if (isPlaying) "Пауза" else "Играть",
                                    tint = Color.White,
                                    modifier = Modifier.size(24.dp)
                                )
                            }
                        }
                    } else {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(if (isIncoming) accent else bubbleText),
                            contentAlignment = Alignment.Center
                        ) {
                            if (uploadState != null || pendingDownload != null) {
                                CircleTransferOverlay(
                                    uploadState = uploadState,
                                    pendingDownload = pendingDownload,
                                    tint = if (isIncoming) scheme.onAccent else scheme.outgoingBubbleStart,
                                    fillScrim = false,
                                    onCancelUpload = {
                                        val u = music.uri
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
                                Icon(
                                    imageVector = if (isPlaying) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                                    contentDescription = if (isPlaying) "Пауза" else "Играть",
                                    tint = if (isIncoming) scheme.onAccent else scheme.outgoingBubbleStart,
                                    modifier = Modifier.size(24.dp)
                                )
                            }
                        }
                    }
                }

                if (isSelectionMode) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .size(18.dp)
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
                                modifier = Modifier.size(12.dp)
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.width(10.dp))

            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = if (showThreeDots) 24.dp else 4.dp)
            ) {
                Text(
                    text = if (searchQuery.isNotBlank()) {
                        buildHighlightedText(displayTitle, searchQuery, accent)
                    } else {
                        AnnotatedString(displayTitle)
                    },
                    color = bubbleText,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                if (isCurrentlyActive && (isPlaying || playerState.progressMs > 0)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(20.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = playerState.positionLabel,
                            color = bubbleText.copy(alpha = 0.85f),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            fontFamily = FontFamily.Monospace
                        )
                        Spacer(modifier = Modifier.width(8.dp))

                        var isDragging by remember { mutableStateOf(false) }
                        var dragProgress by remember { mutableFloatStateOf(0f) }
                        val currentProgress = if (isDragging) dragProgress else playerState.progress

                        BoxWithConstraints(
                            modifier = Modifier
                                .weight(1f)
                                .height(20.dp)
                                .pointerInput(playerState.durationMs) {
                                    detectHorizontalDragGestures(
                                        onDragStart = { offset ->
                                            isDragging = true
                                            dragProgress = (offset.x / size.width).coerceIn(0f, 1f)
                                        },
                                        onDragEnd = {
                                            isDragging = false
                                            val targetMs = (dragProgress * playerState.durationMs.coerceAtLeast(1L)).toLong()
                                            audioController.seek(targetMs)
                                        },
                                        onDragCancel = {
                                            isDragging = false
                                        },
                                        onHorizontalDrag = { change, _ ->
                                            change.consume()
                                            dragProgress = (change.position.x / size.width).coerceIn(0f, 1f)
                                        }
                                    )
                                },
                            contentAlignment = Alignment.CenterStart
                        ) {
                            val widthPx = constraints.maxWidth.toFloat()
                            val thumbXPx = (currentProgress * widthPx).coerceIn(0f, widthPx)

                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(2.5.dp)
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(bubbleText.copy(alpha = 0.28f))
                            )
                            Box(
                                modifier = Modifier
                                    .width(with(LocalDensity.current) { thumbXPx.toDp() })
                                    .height(2.5.dp)
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(bubbleText)
                            )
                            Box(
                                modifier = Modifier
                                    .offset { IntOffset((thumbXPx - 5.dp.toPx()).roundToInt(), 0) }
                                    .size(10.dp)
                                    .clip(CircleShape)
                                    .background(bubbleText)
                            )
                        }
                    }
                } else {
                    Text(
                        text = "${music.durationLabel} • ${music.sizeLabel}",
                        color = bubbleSubtext,
                        fontSize = 12.5.sp,
                        maxLines = 1
                    )
                }

                if (showBottomTimestamp) {
                    Spacer(modifier = Modifier.height(14.dp))
                }
            }
        }

        if (showThreeDots) {
            Box(modifier = Modifier.align(Alignment.TopEnd)) {
                IconButton(
                    onClick = { isMenuOpen = true },
                    modifier = Modifier.size(26.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.MoreVert,
                        contentDescription = "Меню музыки",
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
                                text = "Сохранить в музыку",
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
                                val ok = saveMusicToDeviceMusic(context, music)
                                ChatActionBannerBus.show(
                                    icon = if (ok) Icons.Outlined.FileDownload else Icons.Outlined.ErrorOutline,
                                    isError = !ok
                                ) { s ->
                                    if (ok) s.bannerSavedToMusicNamed(displayTitle) else s.bannerTrackSaveFailed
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
                            shareTextOrFileFallback(context, displayTitle)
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
