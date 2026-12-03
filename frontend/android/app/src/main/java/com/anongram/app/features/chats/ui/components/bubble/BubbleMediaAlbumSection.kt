package com.anongram.app.features.chats.ui.components.bubble

import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.net.Uri
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.VolumeOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.viewinterop.AndroidView
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.features.chats.attach.components.SpoilerOverlay
import com.anongram.app.features.chats.attach.tabs.gallery.AlbumLayoutPlan
import com.anongram.app.features.chats.attach.tabs.gallery.computeAlbumLayoutPlan
import com.anongram.app.features.chats.attach.tabs.gallery.loadHdBitmap
import com.anongram.app.features.chats.attach.tabs.gallery.loadMediaThumbnail
import com.anongram.app.features.chats.attach.tabs.gallery.mediaSizeCache
import com.anongram.app.features.chats.attach.tabs.gallery.rememberMediaAspects
import com.anongram.app.features.chats.attach.tabs.gallery.resolveMediaDimensions
import com.anongram.app.features.chats.media.MediaUploadTracker
import com.anongram.app.features.chats.messages.domain.MessageAttachment
import com.anongram.app.features.chats.messages.domain.attachmentColor
import com.anongram.app.features.chats.ui.animations.LocalMessageSnapshotRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot

private val LocalUploadingMessageId = compositionLocalOf { "" }

/**
 * Реестр экранных координат ячеек фото и видео в чате (пузыри одиночных фото/видео и альбомов),
 * чтобы при закрытии полноэкранного просмотра фото или видео плавно уменьшалось и возвращалось
 * точно в свою карточку/ячейку сообщения в чате.
 */
object ChatMediaCellBoundsRegistry {
    private val byKey = java.util.concurrent.ConcurrentHashMap<String, Rect>()

    fun put(key: String, rect: Rect) {
        if (key.isNotBlank() && rect.width > 0f && rect.height > 0f) {
            byKey[key] = rect
        }
    }

    fun resolve(messageId: String, itemIndex: Int, uriString: String): Rect? {
        if (messageId.isNotBlank()) {
            byKey["$messageId#photo_$itemIndex"]?.let { return it }
            if (itemIndex == 0) {
                byKey[messageId]?.let { return it }
            }
        }
        if (uriString.isNotBlank()) {
            byKey["uri:$uriString"]?.let { return it }
        }
        return null
    }
}

/**
 * Одиночное сжатое фото или видео в пузыре сообщения.
 */
@Composable
internal fun ChatSinglePhotoSection(
    attachment: MessageAttachment.Photo,
    accent: Color,
    searchQuery: String,
    singlePhotoStretch: Boolean,
    isSelectionMode: Boolean,
    messageId: String = "",
    onSelect: () -> Unit,
    onLongClick: () -> Unit,
    onOpenPhotoAt: (Int) -> Unit
) {
    if (attachment.uri != null) {
        val context = LocalContext.current
        val density = LocalDensity.current.density
        val dims by produceState<Pair<Int, Int>?>(
            initialValue = mediaSizeCache.get(attachment.uri),
            key1 = attachment.uri,
            key2 = attachment.isVideo
        ) {
            if (value == null) {
                value = resolveMediaDimensions(context, attachment.uri, attachment.isVideo)
            }
        }

        val sizeModifier = if (dims != null) {
            val (rawW, rawH) = dims!!
            val aspect = (rawW.toFloat() / rawH.toFloat()).coerceIn(0.32f, 3.4f)
            // If photo or video was cropped small (e.g. rawW or rawH < 520px), scale the bubble down proportionally instead of stretching to 325dp!
            val pixelScale = (maxOf(rawW, rawH).toFloat() / 680f).coerceIn(0.45f, 1f)
            val maxW = (325f * pixelScale).coerceIn(135f, 325f)
            val minW = (135f * pixelScale).coerceIn(110f, 190f)
            val maxH = (480f * pixelScale).coerceIn(150f, 480f)
            val minH = (110f * pixelScale).coerceIn(95f, 180f)

            if (aspect >= 1.15f && pixelScale >= 0.85f) {
                val targetH = (325f / aspect).coerceIn(110f, 310f)
                Modifier
                    .fillMaxWidth()
                    .height(targetH.dp)
                    .clip(RoundedCornerShape(14.dp))
            } else {
                var targetW = maxW
                var targetH = targetW / aspect
                if (targetH > maxH) {
                    targetH = maxH
                    targetW = (targetH * aspect).coerceIn(minW, maxW)
                } else if (targetH < minH) {
                    targetH = minH
                    targetW = (targetH * aspect).coerceIn(minW, maxW)
                }
                Modifier
                    .width(targetW.dp)
                    .height(targetH.dp)
                    .clip(RoundedCornerShape(14.dp))
            }
        } else if (singlePhotoStretch) {
            Modifier
                .fillMaxWidth()
                .height(290.dp)
                .clip(RoundedCornerShape(14.dp))
        } else {
            Modifier
                .width(305.dp)
                .height(390.dp)
                .clip(RoundedCornerShape(14.dp))
        }

        CompositionLocalProvider(LocalUploadingMessageId provides messageId) {
            ChatRealPhotoBox(
                uriString = attachment.uri,
                isVideo = attachment.isVideo,
                hasSpoiler = attachment.hasSpoiler,
                coverUriString = attachment.coverUri,
                snapshotKey = messageId,
                onPhotoClick = {
                    if (isSelectionMode) onSelect() else onOpenPhotoAt(0)
                },
                onPhotoLongClick = onLongClick,
                modifier = sizeModifier
            )
        }
    } else {
        var spoilerRevealed by remember { mutableStateOf(false) }
        val showSpoiler = attachment.hasSpoiler && !spoilerRevealed
        Box(
            modifier = (if (singlePhotoStretch) Modifier.fillMaxWidth() else Modifier.width(225.dp))
                .height(190.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(attachmentColor(attachment.colorSeed))
                .then(
                    if (showSpoiler) {
                        Modifier.clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { spoilerRevealed = true }
                    } else Modifier
                ),
            contentAlignment = Alignment.Center
        ) {
            if (attachment.isVideo) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.5f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Outlined.PlayArrow,
                        contentDescription = "Воспроизвести",
                        tint = Color.White,
                        modifier = Modifier.size(24.dp)
                    )
                }
            }
            if (attachment.label.isNotBlank()) {
                Text(
                    text = if (searchQuery.isNotBlank()) {
                        buildHighlightedText(attachment.label, searchQuery, accent)
                    } else {
                        AnnotatedString(attachment.label)
                    },
                    color = Color.White.copy(alpha = 0.85f),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(8.dp)
                )
            }
            if (showSpoiler) {
                SpoilerOverlay(modifier = Modifier.fillMaxSize())
            }
        }
    }
}

/**
 * Отрисовка альбома медиа в чате:
 * - Если выбрано одно (или не все) фото — ничего не светится, горит только галочка на выбранных фото
 * - Если выбран весь альбом целиком (isFullAlbumSelected == true) — светится весь альбом целиком
 */
@Composable
internal fun ChatMediaAlbumGrid(
    items: List<MessageAttachment.AlbumMediaItem>,
    accent: Color,
    isSelectionMode: Boolean = false,
    selectedPhotoIndices: Set<Int> = emptySet(),
    messageId: String = "",
    isIncoming: Boolean = false,
    onPhotoClick: (Int) -> Unit = {},
    onPhotoLongClick: (Int) -> Unit = {}
) {
    val count = items.size
    if (count == 0) return
    val dividerColor = accent.copy(alpha = 0.55f)
    val isFullAlbumSelected = isSelectionMode && count > 0 && selectedPhotoIndices.size == count
    fun cellKey(idx: Int): String = if (messageId.isNotBlank()) "${messageId}#photo_$idx" else ""

    if (count == 1) {
        val single = items[0]
        CompositionLocalProvider(LocalUploadingMessageId provides messageId) {
            ChatRealPhotoBox(
                uriString = single.uri,
                isVideo = single.isVideo,
                hasSpoiler = single.hasSpoiler,
                showSelectionBadge = isSelectionMode,
                isPhotoSelected = 0 in selectedPhotoIndices,
                accent = accent,
                snapshotKey = cellKey(0),
                isIncoming = isIncoming,
                onPhotoClick = { onPhotoClick(0) },
                onPhotoLongClick = { onPhotoLongClick(0) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(220.dp)
                    .clip(RoundedCornerShape(14.dp))
            )
        }
        return
    }

    val aspects = rememberMediaAspects(items.map { it.uri to it.isVideo })
    val safeAspects = List(count) { idx -> aspects.getOrElse(idx) { 1f } }
    val plan = computeAlbumLayoutPlan(safeAspects, targetWidthDp = 270f)

    CompositionLocalProvider(LocalUploadingMessageId provides messageId) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
    ) {
        when (plan) {
            is AlbumLayoutPlan.TwoVertical -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(340.dp)
                ) {
                    ChatRealPhotoBox(
                        uriString = items[0].uri,
                        isVideo = items[0].isVideo,
                        hasSpoiler = items[0].hasSpoiler,
                        showSelectionBadge = isSelectionMode,
                        isPhotoSelected = 0 in selectedPhotoIndices,
                        accent = accent,
                        snapshotKey = cellKey(0),
                        isIncoming = isIncoming,
                        onPhotoClick = { onPhotoClick(0) },
                        onPhotoLongClick = { onPhotoLongClick(0) },
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                    )
                    Box(
                        modifier = Modifier
                            .width(1.5.dp)
                            .fillMaxHeight()
                            .background(dividerColor)
                    )
                    ChatRealPhotoBox(
                        uriString = items[1].uri,
                        isVideo = items[1].isVideo,
                        hasSpoiler = items[1].hasSpoiler,
                        showSelectionBadge = isSelectionMode,
                        isPhotoSelected = 1 in selectedPhotoIndices,
                        accent = accent,
                        snapshotKey = cellKey(1),
                        isIncoming = isIncoming,
                        onPhotoClick = { onPhotoClick(1) },
                        onPhotoLongClick = { onPhotoLongClick(1) },
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                    )
                }
            }
            is AlbumLayoutPlan.TwoStacked -> {
                Column(modifier = Modifier.fillMaxWidth()) {
                    ChatRealPhotoBox(
                        uriString = items[0].uri,
                        isVideo = items[0].isVideo,
                        hasSpoiler = items[0].hasSpoiler,
                        showSelectionBadge = isSelectionMode,
                        isPhotoSelected = 0 in selectedPhotoIndices,
                        accent = accent,
                        snapshotKey = cellKey(0),
                        isIncoming = isIncoming,
                        onPhotoClick = { onPhotoClick(0) },
                        onPhotoLongClick = { onPhotoLongClick(0) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(plan.topHeightDp.dp)
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(1.5.dp)
                            .background(dividerColor)
                    )
                    ChatRealPhotoBox(
                        uriString = items[1].uri,
                        isVideo = items[1].isVideo,
                        hasSpoiler = items[1].hasSpoiler,
                        showSelectionBadge = isSelectionMode,
                        isPhotoSelected = 1 in selectedPhotoIndices,
                        accent = accent,
                        snapshotKey = cellKey(1),
                        isIncoming = isIncoming,
                        onPhotoClick = { onPhotoClick(1) },
                        onPhotoLongClick = { onPhotoLongClick(1) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(plan.bottomHeightDp.dp)
                    )
                }
            }
            is AlbumLayoutPlan.ThreeLeftTall -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(390.dp)
                ) {
                    ChatRealPhotoBox(
                        uriString = items[0].uri,
                        isVideo = items[0].isVideo,
                        hasSpoiler = items[0].hasSpoiler,
                        showSelectionBadge = isSelectionMode,
                        isPhotoSelected = 0 in selectedPhotoIndices,
                        accent = accent,
                        snapshotKey = cellKey(0),
                        isIncoming = isIncoming,
                        onPhotoClick = { onPhotoClick(0) },
                        onPhotoLongClick = { onPhotoLongClick(0) },
                        modifier = Modifier
                            .weight(1.12f)
                            .fillMaxHeight()
                    )
                    Box(
                        modifier = Modifier
                            .width(1.5.dp)
                            .fillMaxHeight()
                            .background(dividerColor)
                    )
                    Column(
                        modifier = Modifier
                            .weight(0.85f)
                            .fillMaxHeight()
                    ) {
                        for (idx in 1..2) {
                            if (idx > 1) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(1.5.dp)
                                        .background(dividerColor)
                                )
                            }
                            ChatRealPhotoBox(
                                uriString = items[idx].uri,
                                isVideo = items[idx].isVideo,
                                hasSpoiler = items[idx].hasSpoiler,
                                showSelectionBadge = isSelectionMode,
                                isPhotoSelected = idx in selectedPhotoIndices,
                                accent = accent,
                                snapshotKey = cellKey(idx),
                                isIncoming = isIncoming,
                                onPhotoClick = { onPhotoClick(idx) },
                                onPhotoLongClick = { onPhotoLongClick(idx) },
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                            )
                        }
                    }
                }
            }
            is AlbumLayoutPlan.ThreeTopWide -> {
                Column(modifier = Modifier.fillMaxWidth()) {
                    ChatRealPhotoBox(
                        uriString = items[0].uri,
                        isVideo = items[0].isVideo,
                        hasSpoiler = items[0].hasSpoiler,
                        showSelectionBadge = isSelectionMode,
                        isPhotoSelected = 0 in selectedPhotoIndices,
                        accent = accent,
                        snapshotKey = cellKey(0),
                        isIncoming = isIncoming,
                        onPhotoClick = { onPhotoClick(0) },
                        onPhotoLongClick = { onPhotoLongClick(0) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(plan.topHeightDp.dp)
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(1.5.dp)
                            .background(dividerColor)
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(plan.bottomHeightDp.dp)
                    ) {
                        for (i in 0..1) {
                            if (i > 0) {
                                Box(
                                    modifier = Modifier
                                        .width(1.5.dp)
                                        .fillMaxHeight()
                                        .background(dividerColor)
                                )
                            }
                            val idx = i + 1
                            ChatRealPhotoBox(
                                uriString = items[idx].uri,
                                isVideo = items[idx].isVideo,
                                hasSpoiler = items[idx].hasSpoiler,
                                showSelectionBadge = isSelectionMode,
                                isPhotoSelected = idx in selectedPhotoIndices,
                                accent = accent,
                                snapshotKey = cellKey(idx),
                                isIncoming = isIncoming,
                                onPhotoClick = { onPhotoClick(idx) },
                                onPhotoLongClick = { onPhotoLongClick(idx) },
                                modifier = Modifier
                                    .weight(plan.bottomWeights.getOrElse(i) { 1f })
                                    .fillMaxHeight()
                            )
                        }
                    }
                }
            }
            is AlbumLayoutPlan.FourLeftTall -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(430.dp)
                ) {
                    ChatRealPhotoBox(
                        uriString = items[0].uri,
                        isVideo = items[0].isVideo,
                        hasSpoiler = items[0].hasSpoiler,
                        showSelectionBadge = isSelectionMode,
                        isPhotoSelected = 0 in selectedPhotoIndices,
                        accent = accent,
                        snapshotKey = cellKey(0),
                        isIncoming = isIncoming,
                        onPhotoClick = { onPhotoClick(0) },
                        onPhotoLongClick = { onPhotoLongClick(0) },
                        modifier = Modifier
                            .weight(1.15f)
                            .fillMaxHeight()
                    )
                    Box(
                        modifier = Modifier
                            .width(1.5.dp)
                            .fillMaxHeight()
                            .background(dividerColor)
                    )
                    Column(
                        modifier = Modifier
                            .weight(0.82f)
                            .fillMaxHeight()
                    ) {
                        for (idx in 1..3) {
                            if (idx > 1) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(1.5.dp)
                                        .background(dividerColor)
                                )
                            }
                            ChatRealPhotoBox(
                                uriString = items[idx].uri,
                                isVideo = items[idx].isVideo,
                                hasSpoiler = items[idx].hasSpoiler,
                                showSelectionBadge = isSelectionMode,
                                isPhotoSelected = idx in selectedPhotoIndices,
                                accent = accent,
                                snapshotKey = cellKey(idx),
                                isIncoming = isIncoming,
                                onPhotoClick = { onPhotoClick(idx) },
                                onPhotoLongClick = { onPhotoLongClick(idx) },
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                            )
                        }
                    }
                }
            }
            is AlbumLayoutPlan.FourTopWide -> {
                Column(modifier = Modifier.fillMaxWidth()) {
                    ChatRealPhotoBox(
                        uriString = items[0].uri,
                        isVideo = items[0].isVideo,
                        hasSpoiler = items[0].hasSpoiler,
                        showSelectionBadge = isSelectionMode,
                        isPhotoSelected = 0 in selectedPhotoIndices,
                        accent = accent,
                        snapshotKey = cellKey(0),
                        isIncoming = isIncoming,
                        onPhotoClick = { onPhotoClick(0) },
                        onPhotoLongClick = { onPhotoLongClick(0) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(plan.topHeightDp.dp)
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(1.5.dp)
                            .background(dividerColor)
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(plan.bottomHeightDp.dp)
                    ) {
                        for (i in 0..2) {
                            if (i > 0) {
                                Box(
                                    modifier = Modifier
                                        .width(1.5.dp)
                                        .fillMaxHeight()
                                        .background(dividerColor)
                                )
                            }
                            val idx = i + 1
                            ChatRealPhotoBox(
                                uriString = items[idx].uri,
                                isVideo = items[idx].isVideo,
                                hasSpoiler = items[idx].hasSpoiler,
                                showSelectionBadge = isSelectionMode,
                                isPhotoSelected = idx in selectedPhotoIndices,
                                accent = accent,
                                snapshotKey = cellKey(idx),
                                isIncoming = isIncoming,
                                onPhotoClick = { onPhotoClick(idx) },
                                onPhotoLongClick = { onPhotoLongClick(idx) },
                                modifier = Modifier
                                    .weight(plan.bottomWeights.getOrElse(i) { 1f })
                                    .fillMaxHeight()
                            )
                        }
                    }
                }
            }
            is AlbumLayoutPlan.MultiRow -> {
                Column(modifier = Modifier.fillMaxWidth()) {
                    plan.rows.forEachIndexed { rowIndex, row ->
                        if (rowIndex > 0) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(1.5.dp)
                                    .background(dividerColor)
                            )
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(row.heightDp.dp)
                        ) {
                            row.indices.forEachIndexed { colIdx, currentIdx ->
                                if (currentIdx < items.size) {
                                    if (colIdx > 0) {
                                        Box(
                                            modifier = Modifier
                                                .width(1.5.dp)
                                                .fillMaxHeight()
                                                .background(dividerColor)
                                        )
                                    }
                                    val m = items[currentIdx]
                                    ChatRealPhotoBox(
                                        uriString = m.uri,
                                        isVideo = m.isVideo,
                                        hasSpoiler = m.hasSpoiler,
                                        coverUriString = m.coverUri,
                                        showSelectionBadge = isSelectionMode,
                                        isPhotoSelected = currentIdx in selectedPhotoIndices,
                                        accent = accent,
                                        snapshotKey = cellKey(currentIdx),
                                        isIncoming = isIncoming,
                                        onPhotoClick = { onPhotoClick(currentIdx) },
                                        onPhotoLongClick = { onPhotoLongClick(currentIdx) },
                                        modifier = Modifier
                                            .weight(row.weights.getOrElse(colIdx) { 1f })
                                            .fillMaxHeight()
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Свечение при выделении всего альбома целиком
        if (isFullAlbumSelected) {
            val scheme = LocalAnonGramScheme.current
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .background(scheme.accent.copy(alpha = 0.24f))
                    .border(2.dp, scheme.accent, RoundedCornerShape(14.dp))
            )
        }
    }
    }
}

/**
 * Ячейка настоящего фото/видео в чате:
 * - При поштучном выборе (isPhotoSelected == true) сама ячейка НЕ светится, горит только кружок с галочкой
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ChatRealPhotoBox(
    uriString: String,
    isVideo: Boolean,
    hasSpoiler: Boolean,
    coverUriString: String? = null,
    showSelectionBadge: Boolean = false,
    isPhotoSelected: Boolean = false,
    accent: Color = LocalAnonGramScheme.current.accent,
    snapshotKey: String = "",
    isIncoming: Boolean = false,
    onPhotoClick: () -> Unit = {},
    onPhotoLongClick: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val scheme = LocalAnonGramScheme.current
    val context = LocalContext.current
    val messageId = LocalUploadingMessageId.current
    val uploadState = MediaUploadTracker.rememberState(messageId, uriString)
    val isUploading = uploadState != null
    val vaultFileId = remember(uriString) {
        com.anongram.app.features.chats.media.data.MediaVaultManager.extractFileId(uriString)
    }
    val pendingDownload = com.anongram.app.features.transfer.PendingMediaDownloadStore.rememberState(vaultFileId)
    val parsedUri = remember(uriString) { runCatching { Uri.parse(uriString) }.getOrNull() }
    val parsedCoverUri = remember(coverUriString) {
        coverUriString?.takeIf { it.isNotBlank() }?.let { runCatching { Uri.parse(it) }.getOrNull() }
    }
    val thumbTargetUri = parsedCoverUri ?: parsedUri
    var bitmap by remember(uriString, coverUriString) {
        mutableStateOf<ImageBitmap?>(
            thumbTargetUri?.let { com.anongram.app.features.chats.attach.tabs.gallery.getCachedGalleryBitmap(it)?.asImageBitmap() }
        )
    }
    var localSpoilerRevealed by remember(uriString) { mutableStateOf(false) }
    val showSpoiler = hasSpoiler && !localSpoilerRevealed

    val snapshotRegistry = LocalMessageSnapshotRegistry.current
    val isCaptureArmed = snapshotRegistry?.isCaptureArmed == true
    val deleteLayer = if (snapshotKey.isNotBlank() && isCaptureArmed) {
        rememberGraphicsLayer()
    } else null
    if (deleteLayer != null && snapshotRegistry != null) {
        DisposableEffect(snapshotKey, snapshotRegistry) {
            onDispose { snapshotRegistry.unregister(snapshotKey) }
        }
    }

    val isScrollingState = com.anongram.app.features.chats.ui.components.LocalIsListScrollingState.current
    val isDownloadDone = pendingDownload == null
    var isLocallyDeleted by remember(uriString) { mutableStateOf(false) }
    LaunchedEffect(thumbTargetUri, isVideo, isDownloadDone, vaultFileId) {
        if (thumbTargetUri != null && isDownloadDone) {
            if (bitmap == null) {
                var quick = withContext(Dispatchers.IO) { loadMediaThumbnail(context, thumbTargetUri) }
                if (quick == null) {
                    delay(180)
                    quick = withContext(Dispatchers.IO) { loadMediaThumbnail(context, thumbTargetUri) }
                }
                if (quick != null) {
                    bitmap = quick.asImageBitmap()
                    isLocallyDeleted = false
                } else if (vaultFileId != null) {
                    val exists = withContext(Dispatchers.IO) {
                        com.anongram.app.features.chats.media.data.MediaVaultManager.getIndexedMetadata(vaultFileId) != null
                    }
                    isLocallyDeleted = !exists
                }
            }
        } else {
            isLocallyDeleted = false
        }
    }
    val isScrollingNow = isScrollingState.value
    LaunchedEffect(thumbTargetUri, isVideo, parsedCoverUri, isScrollingNow, isDownloadDone) {
        if (thumbTargetUri != null && isDownloadDone && (!isVideo || parsedCoverUri != null) && !isScrollingNow) {
            delay(100)
            val hd = withContext(Dispatchers.IO) { loadHdBitmap(context, thumbTargetUri) }
            if (hd != null) bitmap = hd.asImageBitmap()
        }
    }

    var isVideoPrepared by remember(uriString) { mutableStateOf(false) }
    var videoDurationMs by remember(uriString) { mutableIntStateOf(0) }
    var videoProgress by remember(uriString) { mutableFloatStateOf(0f) }
    var videoRemainingMs by remember(uriString) { mutableIntStateOf(0) }

    Box(
        modifier = modifier
            .onGloballyPositioned { coordinates ->
                val rootBounds = coordinates.boundsInRoot()
                if (snapshotKey.isNotBlank()) {
                    ChatMediaCellBoundsRegistry.put(snapshotKey, rootBounds)
                }
                if (uriString.isNotBlank()) {
                    ChatMediaCellBoundsRegistry.put("uri:$uriString", rootBounds)
                }
            }
            .then(
                if (deleteLayer != null && snapshotRegistry != null) {
                    Modifier
                        .drawWithContent {
                            deleteLayer.record { this@drawWithContent.drawContent() }
                            drawLayer(deleteLayer)
                        }
                        .onGloballyPositioned { coordinates ->
                            snapshotRegistry.register(
                                messageId = snapshotKey,
                                layer = deleteLayer,
                                boundsInWindow = coordinates.boundsInWindow(),
                                isIncoming = isIncoming
                            )
                        }
                } else Modifier
            )
            .clipToBounds()
            .background(scheme.surface)
            .combinedClickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {
                    if (isUploading) {
                        MediaUploadTracker.cancelItem(messageId, uriString)
                    } else if (pendingDownload != null && vaultFileId != null) {
                        val canStream = isVideo && com.anongram.app.features.transfer.RelayMediaTransferManager
                            .canStreamUri(context, uriString)
                        if (canStream) {
                            onPhotoClick()
                        } else if (!pendingDownload.isDownloading) {
                            com.anongram.app.features.transfer.RelayMediaTransferManager.downloadPendingByFileId(
                                context,
                                vaultFileId
                            )
                        }
                    } else if (showSelectionBadge) {
                        onPhotoClick()
                    } else if (isLocallyDeleted) {
                        // Медиа удалено локально с устройства — не открываем пустой просмотрщик
                    } else if (showSpoiler) {
                        localSpoilerRevealed = true
                    } else {
                        onPhotoClick()
                    }
                },
                onLongClick = onPhotoLongClick
            ),
        contentAlignment = Alignment.Center
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap!!,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .then(
                        when {
                            showSpoiler -> Modifier.blur(22.dp)
                            isUploading -> Modifier.blur(12.dp)
                            else -> Modifier
                        }
                    )
            )
        }

        // If user explicitly set a custom cover on the video, keep their custom cover visible in the bubble instead of overwriting it with autoplay!
        var allowVideoAutoplay by remember(uriString, coverUriString) { mutableStateOf(false) }
        LaunchedEffect(uriString, isVideo, isUploading, parsedCoverUri, isDownloadDone) {
            if (isVideo && !isUploading && isDownloadDone && parsedCoverUri == null) {
                kotlinx.coroutines.delay(240L)
                allowVideoAutoplay = true
            } else {
                allowVideoAutoplay = false
            }
        }

        val liveVideoEditState = remember(uriString, isVideo) {
            if (isVideo) com.anongram.app.features.chats.mediaeditor.model.VideoLiveEditRegistry.getState(uriString) else null
        }
        val liveVideoOverlayBmp = remember(uriString, isVideo) {
            if (isVideo) com.anongram.app.features.chats.mediaeditor.model.VideoLiveEditRegistry.getOverlayBitmap(uriString)?.asImageBitmap() else null
        }
        val liveVideoBlurMaskBmp = remember(uriString, isVideo) {
            if (isVideo) com.anongram.app.features.chats.mediaeditor.model.VideoLiveEditRegistry.getBlurMaskBitmap(uriString)?.asImageBitmap() else null
        }

        if (isVideo && !showSpoiler && !isUploading && allowVideoAutoplay && parsedUri != null) {
            val crop = liveVideoEditState?.crop
            val mirrorSign = if (crop?.mirrorHorizontal == true) -1f else 1f
            val extraRot = (crop?.baseRotation90?.toFloat() ?: 0f) + (crop?.straightenDegrees ?: 0f)

            InlineMutedVideoPreview(
                uri = parsedUri,
                crop = crop,
                onPrepared = { durMs ->
                    videoDurationMs = durMs
                    videoRemainingMs = durMs
                    isVideoPrepared = true
                },
                onProgress = { posMs, durMs ->
                    if (durMs > 0) {
                        videoDurationMs = durMs
                        videoRemainingMs = (durMs - posMs).coerceAtLeast(0)
                        videoProgress = (posMs.toFloat() / durMs).coerceIn(0f, 1f)
                    }
                },
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        rotationZ = extraRot
                        scaleX = mirrorSign
                    }
            )

            // 1. Live Droplet Blur (Radial / Linear) mask across ALL playing video frames in the chat bubble
            if (liveVideoBlurMaskBmp != null) {
                Image(
                    bitmap = liveVideoBlurMaskBmp,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }

            // 2. Live color adjustments + Tone Curves (ALL / RED / GREEN / BLUE) across ALL playing video frames in the bubble!
            if (liveVideoEditState != null && liveVideoEditState.hasAnyAdjustments) {
                val adj = liveVideoEditState.adjustments
                val curves = liveVideoEditState.curves
                val curveAll = com.anongram.app.features.chats.mediaeditor.engine.PhotoFilterEngine.computeCurveChannelBias(curves.allPoints)
                val curveRed = com.anongram.app.features.chats.mediaeditor.engine.PhotoFilterEngine.computeCurveChannelBias(curves.redPoints)
                val curveGreen = com.anongram.app.features.chats.mediaeditor.engine.PhotoFilterEngine.computeCurveChannelBias(curves.greenPoints)
                val curveBlue = com.anongram.app.features.chats.mediaeditor.engine.PhotoFilterEngine.computeCurveChannelBias(curves.bluePoints)

                val exposureAlpha = (adj.exposure * 0.28f + adj.enhance * 0.12f + curveAll * 0.75f).coerceIn(-0.52f, 0.52f)
                val warmthAlpha = (adj.warmth * 0.22f).coerceIn(-0.35f, 0.35f)
                val contrastDarkAlpha = (adj.contrast * 0.16f - adj.shadows * 0.12f).coerceIn(-0.25f, 0.32f)
                if (exposureAlpha > 0.01f) {
                    Box(modifier = Modifier.fillMaxSize().background(Color.White.copy(alpha = exposureAlpha)))
                } else if (exposureAlpha < -0.01f) {
                    Box(modifier = Modifier.fillMaxSize().background(Color.Black.copy(alpha = -exposureAlpha)))
                }
                if (warmthAlpha > 0.01f) {
                    Box(modifier = Modifier.fillMaxSize().background(Color(0xFFFF9800).copy(alpha = warmthAlpha)))
                } else if (warmthAlpha < -0.01f) {
                    Box(modifier = Modifier.fillMaxSize().background(Color(0xFF2196F3).copy(alpha = -warmthAlpha)))
                }
                if (contrastDarkAlpha > 0.01f) {
                    Box(modifier = Modifier.fillMaxSize().background(Color.Black.copy(alpha = contrastDarkAlpha)))
                }

                val rShift = (curveRed * 0.85f).coerceIn(-0.52f, 0.52f)
                val gShift = (curveGreen * 0.85f).coerceIn(-0.52f, 0.52f)
                val bShift = (curveBlue * 0.85f).coerceIn(-0.52f, 0.52f)
                if (rShift > 0.01f) {
                    Box(modifier = Modifier.fillMaxSize().background(Color(0xFFFF1744).copy(alpha = rShift)))
                } else if (rShift < -0.01f) {
                    Box(modifier = Modifier.fillMaxSize().background(Color(0xFF00E5FF).copy(alpha = -rShift * 0.75f)))
                }
                if (gShift > 0.01f) {
                    Box(modifier = Modifier.fillMaxSize().background(Color(0xFF00E676).copy(alpha = gShift)))
                } else if (gShift < -0.01f) {
                    Box(modifier = Modifier.fillMaxSize().background(Color(0xFFD500F9).copy(alpha = -gShift * 0.75f)))
                }
                if (bShift > 0.01f) {
                    Box(modifier = Modifier.fillMaxSize().background(Color(0xFF2979FF).copy(alpha = bShift)))
                } else if (bShift < -0.01f) {
                    Box(modifier = Modifier.fillMaxSize().background(Color(0xFFFFEA00).copy(alpha = -bShift * 0.75f)))
                }
            }
            if (liveVideoOverlayBmp != null) {
                Image(
                    bitmap = liveVideoOverlayBmp,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }

            if (!isVideoPrepared) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.55f)),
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

            if (videoDurationMs > 0) {
                val totalSec = (videoRemainingMs / 1000).coerceAtLeast(0)
                val badgeText = String.format("%d:%02d", totalSec / 60, totalSec % 60)
                Row(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color.Black.copy(alpha = 0.52f))
                        .padding(horizontal = 6.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Text(
                        text = badgeText,
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Icon(
                        imageVector = Icons.Outlined.VolumeOff,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(12.dp)
                    )
                }
            }
        } else if (isVideo && !showSpoiler && !isUploading && isDownloadDone && !isLocallyDeleted) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.55f)),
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

        if (uploadState != null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.28f))
            )
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.55f))
                    .clickable { MediaUploadTracker.cancelItem(messageId, uriString) },
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(
                    progress = { uploadState.progress.coerceAtLeast(0.05f) },
                    color = Color.White,
                    trackColor = Color.White.copy(alpha = 0.25f),
                    strokeWidth = 2.5.dp,
                    modifier = Modifier.size(40.dp)
                )
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(18.dp)
                )
            }
            val mbLabel = formatUploadMbLabel(uploadState)
            if (mbLabel.isNotEmpty()) {
                Text(
                    text = mbLabel,
                    color = Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color.Black.copy(alpha = 0.56f))
                        .padding(horizontal = 6.dp, vertical = 3.dp)
                )
            }
        }

        if (pendingDownload != null && bitmap == null && !isUploading) {
            val microThumb = remember(pendingDownload.descriptor.thumbB64) {
                pendingDownload.descriptor.thumbB64.takeIf { it.isNotBlank() }?.let { b64 ->
                    runCatching {
                        val bytes = android.util.Base64.decode(b64, android.util.Base64.NO_WRAP)
                        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
                    }.getOrNull()
                }
            }
            val canStreamVideo = isVideo && com.anongram.app.features.transfer.RelayMediaTransferManager
                .canStreamUri(context, uriString)

            if (microThumb != null) {
                Image(
                    bitmap = microThumb,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .blur(20.dp)
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(scheme.card.copy(alpha = 0.88f))
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.22f)),
                contentAlignment = Alignment.Center
            ) {
                // Современный центральный Telegram-style индикатор загрузки / стриминга
                Box(
                    modifier = Modifier
                        .size(52.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.56f)),
                    contentAlignment = Alignment.Center
                ) {
                    if (pendingDownload.isDownloading) {
                        val prog = pendingDownload.progress
                        if (prog > 0.02f) {
                            CircularProgressIndicator(
                                progress = { prog.coerceIn(0.05f, 1f) },
                                color = Color.White,
                                trackColor = Color.White.copy(alpha = 0.24f),
                                strokeWidth = 2.6.dp,
                                modifier = Modifier.size(44.dp)
                            )
                        } else {
                            CircularProgressIndicator(
                                color = Color.White,
                                trackColor = Color.White.copy(alpha = 0.24f),
                                strokeWidth = 2.6.dp,
                                modifier = Modifier.size(44.dp)
                            )
                        }
                        Icon(
                            imageVector = if (canStreamVideo) Icons.Outlined.PlayArrow else Icons.Outlined.Close,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(20.dp)
                        )
                    } else if (canStreamVideo) {
                        Icon(
                            imageVector = Icons.Outlined.PlayArrow,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(28.dp)
                        )
                    } else {
                        androidx.compose.foundation.Canvas(modifier = Modifier.size(22.dp)) {
                            val stroke = androidx.compose.ui.graphics.drawscope.Stroke(
                                width = 2.4.dp.toPx(),
                                cap = androidx.compose.ui.graphics.StrokeCap.Round,
                                join = androidx.compose.ui.graphics.StrokeJoin.Round
                            )
                            val cx = size.width / 2f
                            drawLine(
                                color = Color.White,
                                start = androidx.compose.ui.geometry.Offset(cx, size.height * 0.16f),
                                end = androidx.compose.ui.geometry.Offset(cx, size.height * 0.78f),
                                strokeWidth = stroke.width,
                                cap = androidx.compose.ui.graphics.StrokeCap.Round
                            )
                            val chevron = androidx.compose.ui.graphics.Path().apply {
                                moveTo(size.width * 0.24f, size.height * 0.54f)
                                lineTo(cx, size.height * 0.80f)
                                lineTo(size.width * 0.76f, size.height * 0.54f)
                            }
                            drawPath(path = chevron, color = Color.White, style = stroke)
                        }
                    }
                }

                if (pendingDownload.descriptor.sizeBytes > 0L) {
                    val isRu = com.anongram.app.core.i18n.LanguageSettingsStore.language.value ==
                        com.anongram.app.core.i18n.AppLanguage.RU
                    val badgeText = if (pendingDownload.isDownloading && pendingDownload.downloadedBytes > 0L) {
                        val doneStr = com.anongram.app.features.settings.data_storage.data.StorageUsageManager
                            .formatSize(pendingDownload.downloadedBytes, isRu)
                        val totStr = com.anongram.app.features.settings.data_storage.data.StorageUsageManager
                            .formatSize(pendingDownload.totalBytes, isRu)
                        "$doneStr / $totStr"
                    } else {
                        com.anongram.app.features.settings.data_storage.data.StorageUsageManager
                            .formatSize(pendingDownload.descriptor.sizeBytes, isRu)
                    }
                    Text(
                        text = badgeText,
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(6.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color.Black.copy(alpha = 0.56f))
                            .padding(horizontal = 7.dp, vertical = 3.dp)
                    )
                }
            }
        }

        if (isLocallyDeleted && bitmap == null && pendingDownload == null && !isUploading) {
            val storageStrings = com.anongram.app.features.settings.data_storage.i18n.DataStorageI18n.current
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(scheme.card)
                    .padding(14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(CircleShape)
                        .background(scheme.surface),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = null,
                        tint = scheme.textMuted,
                        modifier = Modifier.size(20.dp)
                    )
                }
                androidx.compose.foundation.layout.Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = storageStrings.mediaDeletedPlaceholder,
                    color = scheme.textSecondary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    lineHeight = 16.sp
                )
            }
        }

        if (showSpoiler && !isUploading) {
            SpoilerOverlay(modifier = Modifier.fillMaxSize())
        }

        // В режиме выбора на отдельном фото отображается только круглая галочка (без подсветки самого фото)
        if (showSelectionBadge) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(if (isPhotoSelected) scheme.accent else Color.Black.copy(alpha = 0.45f))
                    .border(1.5.dp, Color.White, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                if (isPhotoSelected) {
                    Icon(
                        imageVector = Icons.Outlined.Check,
                        contentDescription = "Выбрано",
                        tint = scheme.onAccent,
                        modifier = Modifier.size(14.dp)
                    )
                }
            }
        }
    }
}

private fun formatUploadMbLabel(state: com.anongram.app.features.chats.media.MediaUploadItemState): String {
    if (state.totalBytes <= 0L) {
        val pct = (state.progress * 100).toInt().coerceIn(0, 100)
        return "$pct%"
    }
    val doneMb = state.processedBytes / (1024f * 1024f)
    val totalMb = state.totalBytes / (1024f * 1024f)
    return if (totalMb < 1f) {
        String.format("%.1f / %.1f МБ", doneMb, totalMb)
    } else {
        String.format("%.1f / %.1f МБ", doneMb, totalMb)
    }
}

@Composable
private fun InlineMutedVideoPreview(
    uri: Uri,
    crop: com.anongram.app.features.chats.mediaeditor.model.CropTransform? = null,
    onPrepared: (Int) -> Unit,
    onProgress: (Int, Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var mediaPlayer by remember(uri) { mutableStateOf<MediaPlayer?>(null) }
    var activeSurface by remember(uri) { mutableStateOf<Surface?>(null) }
    var isDisposed by remember(uri) { mutableStateOf(false) }

    fun safeReleasePlayer() {
        val mp = mediaPlayer
        mediaPlayer = null
        if (mp != null) {
            runCatching {
                if (mp.isPlaying) mp.stop()
            }
            runCatching { mp.reset() }
            runCatching { mp.release() }
        }
        val surf = activeSurface
        activeSurface = null
        runCatching { surf?.release() }
    }

    LaunchedEffect(mediaPlayer) {
        val mp = mediaPlayer ?: return@LaunchedEffect
        while (!isDisposed) {
            runCatching {
                if (mp.isPlaying) {
                    onProgress(mp.currentPosition, mp.duration)
                }
            }
            delay(100L)
        }
    }

    DisposableEffect(uri) {
        onDispose {
            isDisposed = true
            safeReleasePlayer()
        }
    }

    AndroidView(
        modifier = modifier.clipToBounds(),
        factory = { ctx ->
            TextureView(ctx).apply {
                isOpaque = false
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                        if (isDisposed) return
                        safeReleasePlayer()
                        val mp = MediaPlayer()
                        val winSurface = Surface(surface)
                        mediaPlayer = mp
                        activeSurface = winSurface
                        runCatching {
                            val ds = com.anongram.app.features.chats.media.data.MediaVaultManager
                                .openMediaDataSource(uri.toString())
                            if (ds != null) {
                                mp.setDataSource(ds)
                            } else {
                                mp.setDataSource(ctx, uri)
                            }
                            mp.setSurface(winSurface)
                            mp.isLooping = true
                            mp.setVolume(0f, 0f)
                            mp.setOnVideoSizeChangedListener { _, videoW, videoH ->
                                if (isDisposed) return@setOnVideoSizeChangedListener
                                if (videoW > 0 && videoH > 0 && width > 0 && height > 0) {
                                    val viewRatio = width.toFloat() / height
                                    val videoRatio = videoW.toFloat() / videoH
                                    val cropRect = crop?.cropRect
                                    val matrix = Matrix()
                                    if (cropRect != null && !cropRect.isFull) {
                                        val sx = (1f / cropRect.width).coerceIn(1f, 5f)
                                        val sy = (1f / cropRect.height).coerceIn(1f, 5f)
                                        val centerX = (cropRect.left + cropRect.right) * 0.5f
                                        val centerY = (cropRect.top + cropRect.bottom) * 0.5f
                                        matrix.setScale(sx, sy, width / 2f, height / 2f)
                                        matrix.postTranslate((0.5f - centerX) * width * sx, (0.5f - centerY) * height * sy)
                                    } else {
                                        val scaleX: Float
                                        val scaleY: Float
                                        if (videoRatio > viewRatio) {
                                            scaleX = videoRatio / viewRatio
                                            scaleY = 1f
                                        } else {
                                            scaleX = 1f
                                            scaleY = viewRatio / videoRatio
                                        }
                                        matrix.setScale(scaleX, scaleY, width / 2f, height / 2f)
                                    }
                                    setTransform(matrix)
                                }
                            }
                            mp.setOnPreparedListener { preparedMp ->
                                if (isDisposed || mediaPlayer !== preparedMp) {
                                    runCatching { preparedMp.release() }
                                    return@setOnPreparedListener
                                }
                                runCatching {
                                    preparedMp.setVolume(0f, 0f)
                                    preparedMp.isLooping = true
                                    preparedMp.start()
                                    onPrepared(preparedMp.duration)
                                }
                            }
                            mp.setOnErrorListener { _, _, _ -> true }
                            mp.prepareAsync()
                        }.onFailure {
                            safeReleasePlayer()
                        }
                    }

                    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) = Unit

                    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                        isDisposed = true
                        safeReleasePlayer()
                        return true
                    }

                    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
                }
            }
        }
    )
}
