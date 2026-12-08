package com.anongram.app.features.chats.viewer.video

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.SurfaceTexture
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.net.Uri
import android.os.Build
import android.view.Surface
import android.view.TextureView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.AspectRatio
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.material.icons.outlined.FullscreenExit
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.features.chats.attach.tabs.gallery.loadMediaThumbnail
import com.anongram.app.features.chats.viewer.i18n.ViewerI18n
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

@Stable
internal class ViewerVideoPlaybackState {
    var currentPositionMs by mutableLongStateOf(0L)
    var durationMs by mutableLongStateOf(0L)
    var isPlaying by mutableStateOf(false)
    var isFillExpanded by mutableStateOf(false)
    var canRotateLandscape by mutableStateOf(false)
    var bufferedFraction by mutableFloatStateOf(0f)
    var isStreamingActive by mutableStateOf(false)
    internal var onSeekRequest: ((Long) -> Unit)? = null
    internal var onTogglePlayPauseRequest: (() -> Unit)? = null

    fun seekTo(positionMs: Long) {
        onSeekRequest?.invoke(positionMs)
    }

    fun togglePlayPause() {
        onTogglePlayPauseRequest?.invoke()
    }
}

/**
 * Полноэкранная страница видеоплеера в стиле Telegram (подпапка `viewer/video/`):
 * - TextureView + MediaPlayer (совместим со свайпом вверх/вниз и прозрачностью без артефактов)
 * - Адаптивные пропорции под вертикальное и горизонтальное видео + кнопка `[ ]`
 * - По центру только Пауза/Плей (без кнопок назад/вперёд), появляется по тапу
 * - Жесты как в Telegram:
 *   - двойной тап слева/справа: перемотка ±5с с накоплением (5, 10, 15...)
 *   - удержание справа: ускорение 2x >> до отпускания
 *   - удержание слева: пошаговая перемотка назад со счётчиком секунд (1, 2, 3...) до отпускания
 */
@Composable
internal fun ViewerVideoPage(
    uriString: String,
    isActivePage: Boolean,
    showControls: Boolean,
    playbackSpeed: Float,
    isLooping: Boolean,
    playbackState: ViewerVideoPlaybackState,
    onTap: () -> Unit,
    resetZoomSignal: Int = 0,
    onScaleChanged: (Float) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val strings = ViewerI18n.current
    val parsedUri = remember(uriString) { runCatching { Uri.parse(uriString) }.getOrNull() }
    val vaultFileId = remember(uriString) {
        com.anongram.app.features.chats.media.data.MediaVaultManager.extractFileId(uriString)
    }
    val pendingDownload = com.anongram.app.features.transfer.PendingMediaDownloadStore.rememberState(vaultFileId)
    val isVaultIndexed = remember(vaultFileId, pendingDownload) {
        vaultFileId == null ||
            com.anongram.app.features.chats.media.data.MediaVaultManager.getIndexedMetadata(vaultFileId) != null
    }
    val canStreamVideo = remember(uriString, pendingDownload) {
        vaultFileId != null && com.anongram.app.features.transfer.RelayMediaTransferManager.canStreamUri(context, uriString)
    }
    val isSourceReady = isVaultIndexed || canStreamVideo

    LaunchedEffect(vaultFileId, isSourceReady, pendingDownload?.isDownloading) {
        if (vaultFileId != null && !isSourceReady && pendingDownload != null && !pendingDownload.isDownloading) {
            com.anongram.app.features.transfer.RelayMediaTransferManager.downloadPendingByFileId(context, vaultFileId)
        }
    }

    var videoAspect by remember(uriString) { mutableFloatStateOf(16f / 9f) }
    var videoRotation by remember(uriString) { mutableIntStateOf(0) }
    var mmrAspectResolved by remember(uriString) { mutableStateOf(false) }
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    var activeSurfaceTexture by remember(uriString) { mutableStateOf<SurfaceTexture?>(null) }
    var mediaPlayer by remember(uriString) { mutableStateOf<MediaPlayer?>(null) }
    var activeDataSource by remember(uriString) { mutableStateOf<android.media.MediaDataSource?>(null) }
    var isPrepared by remember(uriString) { mutableStateOf(false) }
    var isPlaying by remember(uriString) { mutableStateOf(false) }
    var isBuffering by remember(uriString) { mutableStateOf(true) }
    var previewThumb by remember(uriString) { mutableStateOf<ImageBitmap?>(null) }

    var pendingSeekTargetMs by remember(uriString) { mutableLongStateOf(-1L) }
    var seekFreezeUntilMs by remember(uriString) { mutableLongStateOf(0L) }

    // Плавный щипковый зум двумя пальцами (двойной тап остаётся только для перемотки ±5с)
    var zoomScale by remember(uriString) { mutableFloatStateOf(1f) }
    var zoomOffset by remember(uriString) { mutableStateOf(Offset.Zero) }

    LaunchedEffect(resetZoomSignal, isActivePage) {
        if (!isActivePage || resetZoomSignal > 0) {
            zoomScale = 1f
            zoomOffset = Offset.Zero
            onScaleChanged(1f)
        }
    }

    // Жестовые состояния Telegram
    var doubleTapSide by remember { mutableIntStateOf(0) } // -1 = left, +1 = right, 0 = none
    var doubleTapAccumSec by remember { mutableIntStateOf(0) }
    var doubleTapBumpToken by remember { mutableIntStateOf(0) }

    var holdMode by remember { mutableIntStateOf(0) } // -1 = left rewind, +1 = right 2x, 0 = none
    var rewindHoldSec by remember { mutableIntStateOf(0) }

    // Определение реальных пропорций видео (учитывая rotation) + мгновенный кадр-превью
    LaunchedEffect(parsedUri, isSourceReady) {
        if (parsedUri != null && isSourceReady) {
            if (previewThumb == null) {
                val quickThumb = withContext(Dispatchers.IO) { loadMediaThumbnail(context, parsedUri) }
                if (quickThumb != null) {
                    previewThumb = quickThumb.asImageBitmap()
                    if (!mmrAspectResolved && quickThumb.width > 0 && quickThumb.height > 0) {
                        videoAspect = (quickThumb.width.toFloat() / quickThumb.height.toFloat()).coerceIn(0.35f, 3.0f)
                    }
                }
            }
            val (aspect, detectedRot, resolved) = withContext(Dispatchers.IO) {
                val retriever = MediaMetadataRetriever()
                val ds = com.anongram.app.features.transfer.RelayMediaTransferManager
                    .openStreamingOrVaultDataSource(context, parsedUri.toString())
                try {
                    if (ds != null) {
                        retriever.setDataSource(ds)
                    } else if (vaultFileId == null) {
                        retriever.setDataSource(context, parsedUri)
                    } else {
                        return@withContext Triple(16f / 9f, 0, false)
                    }
                    val w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                    val h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                    val rot = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                    if (w > 0 && h > 0) {
                        val realW = if (rot == 90 || rot == 270) h else w
                        val realH = if (rot == 90 || rot == 270) w else h
                        Triple((realW.toFloat() / realH.toFloat()).coerceIn(0.35f, 3.0f), rot, true)
                    } else {
                        Triple(16f / 9f, 0, false)
                    }
                } catch (_: Exception) {
                    Triple(16f / 9f, 0, false)
                } finally {
                    runCatching { ds?.close() }
                    runCatching { retriever.release() }
                }
            }
            videoRotation = detectedRot
            if (resolved) {
                mmrAspectResolved = true
                videoAspect = aspect
            }
        }
    }

    // Сброс накопленных секунд двойного тапа после паузы между нажатиями
    LaunchedEffect(doubleTapBumpToken) {
        if (doubleTapBumpToken > 0) {
            delay(1150)
            doubleTapSide = 0
            doubleTapAccumSec = 0
        }
    }

    // Пошаговая перемотка назад при удержании слева (-1с каждые 300мс)
    LaunchedEffect(holdMode, isPrepared) {
        if (holdMode == -1 && isPrepared) {
            rewindHoldSec = 0
            val player = mediaPlayer ?: return@LaunchedEffect
            val wasPlaying = player.isPlaying
            if (wasPlaying) {
                runCatching { player.pause() }
            }
            while (isActive && holdMode == -1) {
                delay(300)
                if (holdMode != -1) break
                rewindHoldSec += 1
                val cur = runCatching { player.currentPosition }.getOrDefault(0)
                val target = (cur - 1000).coerceAtLeast(0)
                runCatching { player.seekTo(target) }
                playbackState.currentPositionMs = target.toLong()
            }
            if (isActivePage && isPlaying) {
                runCatching { player.start() }
            }
        }
    }

    // Применение скорости и зацикливания
    LaunchedEffect(playbackSpeed, isLooping, holdMode, isPrepared, mediaPlayer) {
        val player = mediaPlayer ?: return@LaunchedEffect
        if (!isPrepared) return@LaunchedEffect
        runCatching {
            player.isLooping = isLooping
        }
        val effectiveSpeed = if (holdMode == 1) 2.0f else playbackSpeed
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            runCatching {
                val params = (player.playbackParams ?: PlaybackParams()).setSpeed(effectiveSpeed)
                player.playbackParams = params
            }
        }
    }

    // Автопауза / автостарт при перелистывании страниц HorizontalPager
    LaunchedEffect(isActivePage, isPrepared, mediaPlayer) {
        val player = mediaPlayer ?: return@LaunchedEffect
        if (!isPrepared) return@LaunchedEffect
        if (isActivePage) {
            if (!player.isPlaying) {
                runCatching { player.start() }
            }
            isPlaying = true
        } else {
            if (player.isPlaying) {
                runCatching { player.pause() }
            }
            isPlaying = false
        }
    }

    fun togglePlayPause() {
        val player = mediaPlayer ?: return
        if (!isPrepared) return
        if (player.isPlaying) {
            runCatching { player.pause() }
            isPlaying = false
            playbackState.isPlaying = false
        } else {
            runCatching { player.start() }
            isPlaying = true
            playbackState.isPlaying = true
        }
    }

    // Обновление прогресса воспроизведения
    LaunchedEffect(isActivePage, isPrepared, mediaPlayer) {
        if (isActivePage) {
            playbackState.isFillExpanded = false
            playbackState.canRotateLandscape = (videoAspect > 1.05f || isLandscape)
            playbackState.onTogglePlayPauseRequest = { togglePlayPause() }
            playbackState.onSeekRequest = { targetMs ->
                val player = mediaPlayer
                if (player != null && isPrepared) {
                    val durMs = playbackState.durationMs.coerceAtLeast(0L)
                    val clamped = targetMs.coerceIn(0L, durMs)
                    pendingSeekTargetMs = clamped
                    seekFreezeUntilMs = System.currentTimeMillis() + 1200L
                    isBuffering = true
                    runCatching {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            player.seekTo(clamped, MediaPlayer.SEEK_CLOSEST)
                        } else {
                            player.seekTo(clamped.toInt())
                        }
                    }
                    playbackState.currentPositionMs = clamped
                }
            }
        }
        while (isActive && isActivePage) {
            playbackState.canRotateLandscape = (videoAspect > 1.05f || isLandscape)
            val player = mediaPlayer
            val now = System.currentTimeMillis()
            if (player != null && isPrepared) {
                val dur = runCatching { player.duration.toLong() }.getOrDefault(playbackState.durationMs)
                val playingNow = runCatching { player.isPlaying }.getOrDefault(false)
                if (pendingSeekTargetMs >= 0L && now < seekFreezeUntilMs) {
                    playbackState.currentPositionMs = pendingSeekTargetMs
                } else {
                    if (now >= seekFreezeUntilMs) pendingSeekTargetMs = -1L
                    val pos = runCatching { player.currentPosition.toLong() }.getOrDefault(playbackState.currentPositionMs)
                    playbackState.currentPositionMs = pos
                }
                if (dur > 0) playbackState.durationMs = dur
                playbackState.isPlaying = playingNow
            }
            val effDur = playbackState.durationMs.coerceAtLeast(1L)
            val curFrac = (playbackState.currentPositionMs.toFloat() / effDur).coerceIn(0f, 1f)
            val streamingNow = vaultFileId != null && !isVaultIndexed
            playbackState.isStreamingActive = streamingNow
            playbackState.bufferedFraction = if (streamingNow) {
                com.anongram.app.features.transfer.RelayMediaTransferManager
                    .getStreamingBufferedFraction(context, uriString, curFrac)
            } else 1f
            delay(120)
        }
    }

    DisposableEffect(uriString) {
        onDispose {
            val oldMp = mediaPlayer
            val oldDs = activeDataSource
            mediaPlayer = null
            activeDataSource = null
            isPrepared = false
            pendingSeekTargetMs = -1L
            if (oldMp != null || oldDs != null) {
                CoroutineScope(Dispatchers.IO).launch {
                    runCatching { oldMp?.stop() }
                    runCatching { oldMp?.release() }
                    runCatching { oldDs?.close() }
                }
            }
            context.findViewerActivity()?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    fun performDoubleTapSeek(side: Int) {
        val player = mediaPlayer ?: return
        if (!isPrepared) return
        val deltaSec = if (side > 0) 5 else -5
        doubleTapAccumSec = if (doubleTapSide == side) doubleTapAccumSec + 5 else 5
        doubleTapSide = side
        doubleTapBumpToken += 1

        val now = System.currentTimeMillis()
        val dur = runCatching { player.duration.toLong() }
            .getOrDefault(playbackState.durationMs)
            .coerceAtLeast(0L)
        val cur = runCatching { player.currentPosition.toLong() }
            .getOrDefault(playbackState.currentPositionMs)
            .coerceAtLeast(0L)
        val anchorMs = if (pendingSeekTargetMs >= 0L && now < seekFreezeUntilMs) pendingSeekTargetMs else cur
        val target = (anchorMs + deltaSec * 1000L).coerceIn(0L, dur)
        pendingSeekTargetMs = target
        seekFreezeUntilMs = now + 1350L
        playbackState.currentPositionMs = target
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                player.seekTo(target, MediaPlayer.SEEK_CLOSEST)
            } else {
                player.seekTo(target.toInt())
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .pointerInput(uriString) {
                val touchSlop = viewConfiguration.touchSlop
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    var panMoved = 0f
                    do {
                        val event = awaitPointerEvent()
                        val pressedCount = event.changes.count { it.pressed }
                        if (pressedCount >= 2 || zoomScale > 1.02f) {
                            val zoomChange = event.calculateZoom()
                            val panChange = event.calculatePan()
                            if (pressedCount >= 2) {
                                val nextScale = (zoomScale * zoomChange).coerceIn(1f, 4f)
                                if (nextScale != zoomScale) {
                                    zoomScale = nextScale
                                    onScaleChanged(nextScale)
                                }
                                val maxX = (size.width * (zoomScale - 1f)) / 2f
                                val maxY = (size.height * (zoomScale - 1f)) / 2f
                                zoomOffset = if (zoomScale <= 1.01f) {
                                    Offset.Zero
                                } else {
                                    Offset(
                                        x = (zoomOffset.x + panChange.x).coerceIn(-maxX, maxX),
                                        y = (zoomOffset.y + panChange.y).coerceIn(-maxY, maxY)
                                    )
                                }
                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                            } else if (zoomScale > 1.02f) {
                                panMoved += panChange.getDistance()
                                if (panMoved > touchSlop) {
                                    val maxX = (size.width * (zoomScale - 1f)) / 2f
                                    val maxY = (size.height * (zoomScale - 1f)) / 2f
                                    zoomOffset = Offset(
                                        x = (zoomOffset.x + panChange.x).coerceIn(-maxX, maxX),
                                        y = (zoomOffset.y + panChange.y).coerceIn(-maxY, maxY)
                                    )
                                    event.changes.forEach { if (it.positionChanged()) it.consume() }
                                }
                            }
                        }
                    } while (event.changes.any { it.pressed })

                    if (zoomScale < 1.02f && zoomScale != 1f) {
                        zoomScale = 1f
                        zoomOffset = Offset.Zero
                        onScaleChanged(1f)
                    }
                }
            }
            .pointerInput(uriString, isPrepared) {
                detectTapGestures(
                    onTap = { onTap() },
                    onDoubleTap = { tapOffset ->
                        val isRight = tapOffset.x >= size.width / 2f
                        performDoubleTapSeek(if (isRight) 1 else -1)
                    },
                    onLongPress = { pressOffset ->
                        val isRight = pressOffset.x >= size.width / 2f
                        holdMode = if (isRight) 1 else -1
                    },
                    onPress = {
                        tryAwaitRelease()
                        if (holdMode != 0) {
                            holdMode = 0
                            rewindHoldSec = 0
                        }
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        // Видео-поверхность (адаптивная под пропорции видео, никогда не растягивается; щипковый зум разворачивается на весь экран)
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .clipToBounds()
                .graphicsLayer {
                    scaleX = zoomScale
                    scaleY = zoomScale
                    translationX = zoomOffset.x
                    translationY = zoomOffset.y
                },
            contentAlignment = Alignment.Center
        ) {
            val containerAspect = if (maxHeight > 0.dp) maxWidth / maxHeight else 0.56f
            val videoBoxModifier = if (playbackState.isFillExpanded) {
                // Заполнение экрана без искажения пропорций (Crop-to-Fill)
                if (videoAspect >= containerAspect) {
                    Modifier
                        .fillMaxHeight()
                        .aspectRatio(videoAspect)
                } else {
                    Modifier
                        .fillMaxWidth()
                        .aspectRatio(videoAspect)
                }
            } else {
                // Вместить целиком (Fit, стандартный режим для фильмов и видео)
                if (videoAspect >= containerAspect) {
                    Modifier
                        .fillMaxWidth()
                        .aspectRatio(videoAspect)
                } else {
                    Modifier
                        .fillMaxHeight()
                        .aspectRatio(videoAspect)
                }
            }

            val liveVideoEditState = remember(uriString) {
                com.anongram.app.features.chats.mediaeditor.model.VideoLiveEditRegistry.getState(uriString)
            }
            val liveVideoOverlayBmp = remember(uriString) {
                com.anongram.app.features.chats.mediaeditor.model.VideoLiveEditRegistry.getOverlayBitmap(uriString)?.asImageBitmap()
            }
            val liveVideoBlurMaskBmp = remember(uriString) {
                com.anongram.app.features.chats.mediaeditor.model.VideoLiveEditRegistry.getBlurMaskBitmap(uriString)?.asImageBitmap()
            }

            val crop = liveVideoEditState?.crop
            val effectiveVideoAspect = if (crop != null && !crop.cropRect.isFull) {
                (videoAspect * (crop.cropRect.width / crop.cropRect.height)).coerceIn(0.32f, 3.2f)
            } else {
                videoAspect
            }

            val croppedVideoBoxModifier = if (playbackState.isFillExpanded) {
                if (effectiveVideoAspect >= containerAspect) {
                    Modifier.fillMaxHeight().aspectRatio(effectiveVideoAspect).clipToBounds()
                } else {
                    Modifier.fillMaxWidth().aspectRatio(effectiveVideoAspect).clipToBounds()
                }
            } else {
                if (effectiveVideoAspect >= containerAspect) {
                    Modifier.fillMaxWidth().aspectRatio(effectiveVideoAspect).clipToBounds()
                } else {
                    Modifier.fillMaxHeight().aspectRatio(effectiveVideoAspect).clipToBounds()
                }
            }

            val cropCenterOffsetX = if (crop != null && !crop.cropRect.isFull) {
                0.5f - (crop.cropRect.left + crop.cropRect.right) * 0.5f
            } else 0f
            val cropCenterOffsetY = if (crop != null && !crop.cropRect.isFull) {
                0.5f - (crop.cropRect.top + crop.cropRect.bottom) * 0.5f
            } else 0f
            val cropZoom = if (crop != null && !crop.cropRect.isFull) {
                maxOf(1f / crop.cropRect.width, 1f / crop.cropRect.height).coerceIn(1f, 4f)
            } else 1f
            val mirrorSign = if (crop?.mirrorHorizontal == true) -1f else 1f
            val extraRot = (crop?.baseRotation90?.toFloat() ?: 0f) + (crop?.straightenDegrees ?: 0f)

            LaunchedEffect(uriString, activeSurfaceTexture, isSourceReady) {
                val st = activeSurfaceTexture ?: return@LaunchedEffect
                if (parsedUri == null || !isSourceReady || mediaPlayer != null) return@LaunchedEffect
                isBuffering = true
                val surface = Surface(st)
                val mp = MediaPlayer()
                var openedDs: android.media.MediaDataSource? = null
                runCatching {
                    openedDs = withContext(Dispatchers.IO) {
                        com.anongram.app.features.transfer.RelayMediaTransferManager
                            .openStreamingOrVaultDataSource(context, parsedUri.toString())
                    }
                    if (openedDs != null) {
                        mp.setDataSource(openedDs)
                    } else if (vaultFileId == null) {
                        mp.setDataSource(context, parsedUri)
                    } else {
                        throw IllegalStateException("Vault video source unavailable")
                    }
                    activeDataSource = openedDs
                    mp.setSurface(surface)
                    mp.isLooping = isLooping
                    mp.setOnPreparedListener { preparedMp ->
                        val vw = preparedMp.videoWidth
                        val vh = preparedMp.videoHeight
                        if (!mmrAspectResolved && vw > 0 && vh > 0) {
                            // MediaPlayer обычно уже возвращает размеры с учётом rotation; поворачиваем только если не было замечено
                            videoAspect = (vw.toFloat() / vh.toFloat()).coerceIn(0.35f, 3.0f)
                        }
                        playbackState.durationMs = preparedMp.duration.toLong().coerceAtLeast(0L)
                        isPrepared = true
                        isBuffering = false
                        mediaPlayer = preparedMp
                        if (isActivePage) {
                            preparedMp.start()
                            isPlaying = true
                            playbackState.isPlaying = true
                        }
                    }
                    mp.setOnSeekCompleteListener {
                        pendingSeekTargetMs = -1L
                        isBuffering = false
                    }
                    mp.setOnInfoListener { _, what, _ ->
                        when (what) {
                            MediaPlayer.MEDIA_INFO_BUFFERING_START -> isBuffering = true
                            MediaPlayer.MEDIA_INFO_BUFFERING_END,
                            MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START -> isBuffering = false
                        }
                        false
                    }
                    mp.setOnErrorListener { _, _, _ ->
                        isBuffering = false
                        if (vaultFileId != null && !isVaultIndexed) {
                            com.anongram.app.features.transfer.RelayMediaTransferManager
                                .downloadPendingByFileId(context, vaultFileId)
                        }
                        true
                    }
                    mp.setOnCompletionListener {
                        if (!isLooping) {
                            isPlaying = false
                            playbackState.isPlaying = false
                        }
                    }
                    mp.prepareAsync()
                }.onFailure {
                    runCatching { mp.release() }
                    runCatching { surface.release() }
                    runCatching { openedDs?.close() }
                    isBuffering = false
                }
            }

            Box(modifier = croppedVideoBoxModifier) {
                AndroidView(
                    factory = { ctx ->
                        TextureView(ctx).apply {
                            surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                                override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                                    activeSurfaceTexture = st
                                }

                                override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) = Unit

                                override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                                    activeSurfaceTexture = null
                                    val oldMp = mediaPlayer
                                    val oldDs = activeDataSource
                                    mediaPlayer = null
                                    activeDataSource = null
                                    isPrepared = false
                                    pendingSeekTargetMs = -1L
                                    if (oldMp != null || oldDs != null) {
                                        CoroutineScope(Dispatchers.IO).launch {
                                            runCatching { oldMp?.stop() }
                                            runCatching { oldMp?.release() }
                                            runCatching { oldDs?.close() }
                                        }
                                    }
                                    return true
                                }

                                override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                            }
                        }
                    },
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            rotationZ = extraRot
                            scaleX = mirrorSign * cropZoom
                            scaleY = cropZoom
                            translationX = cropCenterOffsetX * size.width * cropZoom
                            translationY = cropCenterOffsetY * size.height * cropZoom
                        }
                )

                // 1. Live Droplet Blur (Radial / Linear) mask across ALL playing video frames in fullscreen viewer
                if (liveVideoBlurMaskBmp != null) {
                    Image(
                        bitmap = liveVideoBlurMaskBmp,
                        contentDescription = null,
                        contentScale = ContentScale.FillBounds,
                        modifier = Modifier.fillMaxSize()
                    )
                }

                // 2. Render live color adjustments + Tone Curves (ALL / RED / GREEN / BLUE) across ALL frames of the playing video in fullscreen viewer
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
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize()
                    )
                }

                if (!isPrepared && previewThumb != null) {
                    Image(
                        bitmap = previewThumb!!,
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }

        // Индикатор буферизации/подгрузки при старте или перемотке потокового видео
        if ((isSourceReady || pendingDownload != null) && (!isPrepared || isBuffering)) {
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.45f)),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(
                    color = Color.White,
                    trackColor = Color.White.copy(alpha = 0.24f),
                    strokeWidth = 3.dp,
                    modifier = Modifier.size(34.dp)
                )
            }
        }

        // Центральная кнопка Пауза / Плей (только по тапу, без кнопок назад/вперёд)
        AnimatedVisibility(
            visible = showControls && isPrepared && !isBuffering && holdMode == 0 && doubleTapSide == 0,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.Center)
        ) {
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.48f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = { togglePlayPause() }
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    contentDescription = if (isPlaying) strings.pause else strings.play,
                    tint = Color.White,
                    modifier = Modifier.size(36.dp)
                )
            }
        }

        // Индикатор двойного тапа (±5, ±10, ±15...)
        AnimatedVisibility(
            visible = doubleTapSide != 0 && doubleTapAccumSec > 0,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(if (doubleTapSide < 0) Alignment.CenterStart else Alignment.CenterEnd)
                .padding(horizontal = 28.dp)
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(24.dp))
                    .background(Color.Black.copy(alpha = 0.68f))
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (doubleTapSide < 0) {
                    Icon(Icons.Filled.FastRewind, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
                    Text(
                        text = "-${doubleTapAccumSec} ${strings.secondsUnit}",
                        color = Color.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                } else {
                    Text(
                        text = "+${doubleTapAccumSec} ${strings.secondsUnit}",
                        color = Color.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Icon(Icons.Filled.FastForward, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
                }
            }
        }

        // Индикатор удержания: справа 2x >>, слева пошаговая перемотка назад -1, -2, -3...
        AnimatedVisibility(
            visible = holdMode != 0,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(if (holdMode > 0) Alignment.CenterEnd else Alignment.CenterStart)
                .padding(horizontal = 28.dp)
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(20.dp))
                    .background(Color.Black.copy(alpha = 0.72f))
                    .padding(horizontal = 14.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (holdMode > 0) {
                    Text(
                        text = "2x",
                        color = Color.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Icon(Icons.Filled.FastForward, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                } else {
                    Icon(Icons.Filled.FastRewind, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                    Text(
                        text = "-${rewindHoldSec} ${strings.secondsUnit}",
                        color = Color.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

internal tailrec fun Context.findViewerActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findViewerActivity()
    else -> null
}
