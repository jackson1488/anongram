package com.anongram.app.features.settings.data_storage.ui.storage

import android.net.Uri
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Icon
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.ui.safeStatusBarPadding
import com.anongram.app.features.chats.attach.tabs.gallery.loadHdBitmap
import com.anongram.app.features.chats.media.data.IndexedMediaEntry
import com.anongram.app.features.chats.media.data.MediaVaultCategory
import com.anongram.app.features.chats.media.data.MediaVaultManager
import com.anongram.app.features.chats.viewer.video.ViewerVideoPage
import com.anongram.app.features.chats.viewer.video.ViewerVideoPlaybackState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * Модульный полноэкранный просмотрщик медиа для «Использование памяти» и шторки чата:
 * - Горизонтальный свайп (`HorizontalPager`) между всеми фото и видео раздела;
 * - Плавное вертикальное закрытие свайпом вверх/вниз с масштабированием и затуханием фона.
 */
@Composable
fun StorageMediaFullscreenViewer(
    entries: List<IndexedMediaEntry>,
    initialIndex: Int,
    onClose: () -> Unit
) {
    if (entries.isEmpty()) {
        onClose()
        return
    }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val safeStart = initialIndex.coerceIn(0, entries.lastIndex)
    val pagerState = rememberPagerState(initialPage = safeStart, pageCount = { entries.size })

    val dragY = remember { Animatable(0f) }
    val dismissThresholdPx = with(LocalDensity.current) { 120.dp.toPx() }
    val dragProgress = (abs(dragY.value) / (dismissThresholdPx * 2.2f)).coerceIn(0f, 1f)
    val bgAlpha = (1f - dragProgress * 0.85f).coerceIn(0.15f, 1f)
    val contentScale = (1f - dragProgress * 0.14f).coerceIn(0.84f, 1f)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = bgAlpha))
            .draggable(
                orientation = Orientation.Vertical,
                state = rememberDraggableState { delta ->
                    scope.launch { dragY.snapTo(dragY.value + delta) }
                },
                onDragStopped = { velocity ->
                    scope.launch {
                        if (abs(dragY.value) > dismissThresholdPx || abs(velocity) > 1200f) {
                            val targetY = if (dragY.value >= 0f) dismissThresholdPx * 4f else -dismissThresholdPx * 4f
                            dragY.animateTo(targetY, tween(170))
                            onClose()
                        } else {
                            dragY.animateTo(0f, spring(dampingRatio = 0.84f, stiffness = 360f))
                        }
                    }
                }
            )
    ) {
        HorizontalPager(
            state = pagerState,
            beyondViewportPageCount = 1,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    translationY = dragY.value
                    scaleX = contentScale
                    scaleY = contentScale
                }
        ) { page ->
            val entry = entries[page]
            val vaultUriStr = remember(entry.fileId) { MediaVaultManager.buildVaultUri(entry.fileId) }
            val isVideo = entry.category == MediaVaultCategory.VIDEO ||
                entry.category == MediaVaultCategory.VIDEO_NOTES ||
                entry.mimeType.lowercase().startsWith("video/")

            if (isVideo) {
                var showControls by remember(entry.fileId) { mutableStateOf(true) }
                val playbackState = remember(entry.fileId) { ViewerVideoPlaybackState() }
                ViewerVideoPage(
                    uriString = vaultUriStr,
                    isActivePage = page == pagerState.currentPage,
                    showControls = showControls,
                    playbackSpeed = 1f,
                    isLooping = true,
                    playbackState = playbackState,
                    onTap = { showControls = !showControls },
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                var bmp by remember(entry.fileId) { mutableStateOf<ImageBitmap?>(null) }
                LaunchedEffect(entry.fileId) {
                    bmp = withContext(Dispatchers.IO) {
                        loadHdBitmap(context, Uri.parse(vaultUriStr))?.asImageBitmap()
                    }
                }
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    if (bmp != null) {
                        Image(
                            bitmap = bmp!!,
                            contentDescription = null,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }
        }

        // Верхняя кнопка закрытия + счётчик (1 / N)
        Box(
            modifier = Modifier
                .align(Alignment.TopStart)
                .safeStatusBarPadding()
                .padding(14.dp)
                .size(40.dp)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.56f * bgAlpha))
                .clickable(onClick = onClose),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Outlined.Close, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
        }

        if (entries.size > 1) {
            Text(
                text = "${pagerState.currentPage + 1} / ${entries.size}",
                color = Color.White.copy(alpha = bgAlpha),
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .safeStatusBarPadding()
                    .padding(top = 20.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color.Black.copy(alpha = 0.45f * bgAlpha))
                    .padding(horizontal = 12.dp, vertical = 5.dp)
            )
        }
    }
}
