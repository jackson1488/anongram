package com.anongram.app.features.chats.attach.tabs.gallery

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.provider.MediaStore
import android.util.Size
import android.view.Surface
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.UnfoldMore
import androidx.compose.material.icons.rounded.Brush
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import com.anongram.app.features.chats.attach.i18n.LocalAttachStrings
import com.anongram.app.features.chats.attach.components.AttachInputBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.anongram.app.core.permissions.PermissionUtils
import com.anongram.app.features.chats.attach.components.PartialAccessBanner
import com.anongram.app.features.chats.attach.components.PermissionDeniedView
import com.anongram.app.features.chats.mediaeditor.api.EditableMediaItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

import androidx.compose.runtime.Immutable
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.features.chats.attach.components.SpoilerOverlay

@Immutable
data class GalleryMedia(
    val uri: Uri,
    val isVideo: Boolean,
    val durationMs: Long = 0L,
    val bucketName: String = "",
    val dateAdded: Long = 0L,
    val hasSpoiler: Boolean = false,
    val editedUri: Uri? = null,
    val coverUri: Uri? = null
) {
    val effectiveUri: Uri get() = editedUri ?: uri
    val displayUri: Uri get() = coverUri ?: editedUri ?: uri
    val isEdited: Boolean get() = editedUri != null || coverUri != null
}

const val ALL_MEDIA_ALBUM_ID = "__all_media__"

@Immutable
data class GalleryAlbum(
    val name: String,
    val count: Int,
    val coverUri: Uri?
)

private var cachedDeviceGalleryMedia: List<GalleryMedia>? = null

@Composable
fun GalleryTab(
    onLaunchCamera: () -> Unit,
    onOpenEditor: (List<EditableMediaItem>) -> Unit,
    selectedAlbum: String = ALL_MEDIA_ALBUM_ID,
    onSelectAlbum: (String) -> Unit = {},
    isAlbumsSheetOpen: Boolean = false,
    onCloseAlbumsSheet: () -> Unit = {},
    onOpenAlbumsSheet: () -> Unit = {},
    selectedMedia: List<GalleryMedia> = emptyList(),
    onToggleSelectMedia: (GalleryMedia) -> Unit = {},
    caption: String = "",
    onCaptionChange: (String) -> Unit = {},
    onSend: () -> Unit = {},
    capturedMediaItems: List<GalleryMedia> = emptyList(),
    isFullscreen: Boolean = false,
    onOpenViewer: ((List<GalleryMedia>, Int) -> Unit)? = null,
    onAlbumsLoaded: ((List<GalleryAlbum>) -> Unit)? = null,
    onTileBoundsChanged: ((String, androidx.compose.ui.geometry.Rect) -> Unit)? = null,
    showSelectionCircles: Boolean = true,
    allowPhotos: Boolean = true,
    allowVideos: Boolean = true,
    leadingExtraTile: (@Composable () -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var hasPermission by remember {
        mutableStateOf(PermissionUtils.hasFullGalleryPermission(context))
    }
    val hasCameraPerm = remember {
        PermissionUtils.hasCameraPermission(context)
    }
    val isPartial = remember(hasPermission) {
        PermissionUtils.isGalleryPartialAccess(context)
    }

    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        hasPermission = PermissionUtils.hasFullGalleryPermission(context)
    }

    if (!hasPermission) {
        PermissionDeniedView(
            message = LocalAttachStrings.current.galleryPermissionDesc,
            onRequestPermission = {
                launcher.launch(PermissionUtils.getFullGalleryRequestPermissions())
            },
            modifier = modifier
        )
        return
    }

    var allMedia by remember { mutableStateOf<List<GalleryMedia>>(cachedDeviceGalleryMedia.orEmpty()) }
    var isLoading by remember { mutableStateOf(cachedDeviceGalleryMedia == null) }
    var viewerIndex by remember { mutableStateOf<Int?>(null) }

    LaunchedEffect(Unit) {
        if (cachedDeviceGalleryMedia == null) {
            isLoading = true
        }
        val loaded = withContext(Dispatchers.IO) {
            loadDeviceGalleryMedia(context)
        }
        cachedDeviceGalleryMedia = loaded
        allMedia = loaded
        isLoading = false
    }

    val allCombinedMedia = remember(capturedMediaItems, allMedia, allowPhotos, allowVideos) {
        (capturedMediaItems + allMedia).filter { item ->
            (allowPhotos && !item.isVideo) || (allowVideos && item.isVideo)
        }
    }

    val albumsList = remember(allCombinedMedia) {
        val all = GalleryAlbum(
            name = ALL_MEDIA_ALBUM_ID,
            count = allCombinedMedia.size,
            coverUri = allCombinedMedia.firstOrNull()?.uri
        )
        val buckets = allCombinedMedia
            .filter { it.bucketName.isNotBlank() }
            .groupBy { it.bucketName }
            .map { (bucket, items) ->
                GalleryAlbum(
                    name = bucket,
                    count = items.size,
                    coverUri = items.firstOrNull()?.uri
                )
            }
        listOf(all) + buckets
    }

    LaunchedEffect(albumsList) {
        onAlbumsLoaded?.invoke(albumsList)
    }

    val filteredMedia = remember(allCombinedMedia, selectedAlbum) {
        if (selectedAlbum == ALL_MEDIA_ALBUM_ID || selectedAlbum == "Все медиа" || selectedAlbum == "Все" || selectedAlbum.isBlank()) {
            allCombinedMedia
        } else {
            allCombinedMedia.filter { it.bucketName.equals(selectedAlbum, ignoreCase = true) }
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            if (isPartial) {
                PartialAccessBanner(
                    onManageAccess = {
                        launcher.launch(PermissionUtils.getGalleryPermissions())
                    }
                )
            }

            val topGridPadding = 12.dp

            val openViewerHelper: (Int) -> Unit = { index ->
                if (onOpenViewer != null) {
                    onOpenViewer(filteredMedia, index)
                } else {
                    viewerIndex = index
                }
            }

            if (isLoading) {
                com.anongram.app.features.chats.attach.components.GalleryGridSkeleton(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentPadding = PaddingValues(start = 2.dp, top = topGridPadding, end = 2.dp, bottom = 84.dp)
                )
            } else {
                val gridState = rememberLazyGridState()
                val dragSelectController = rememberGalleryDragSelectController()
                val fastScrollScope = rememberCoroutineScope()
                var isDraggingThumb by remember { mutableStateOf(false) }
                var showFastThumb by remember { mutableStateOf(false) }

                LaunchedEffect(gridState.isScrollInProgress, isDraggingThumb) {
                    if (gridState.isScrollInProgress || isDraggingThumb) {
                        showFastThumb = true
                    } else {
                        kotlinx.coroutines.delay(1500L)
                        showFastThumb = false
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                ) {
                    // Сетка медиа 3 колонки (ТЗ, шаг 5)
                    LazyVerticalGrid(
                        state = gridState,
                        columns = GridCells.Fixed(3),
                        modifier = Modifier
                            .fillMaxSize()
                            .galleryDragToSelect(
                                enabled = showSelectionCircles,
                                gridState = gridState,
                                controller = dragSelectController,
                                items = filteredMedia,
                                selectedMedia = selectedMedia,
                                onToggleSelectMedia = onToggleSelectMedia,
                                hasCameraHeaderRow = true
                            ),
                        contentPadding = PaddingValues(start = 2.dp, top = topGridPadding, end = 2.dp, bottom = 84.dp),
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                // Первая плитка: живое превью камеры высотой в 2 фото по вертикали (ТЗ, шаг 5)
                item(span = { GridItemSpan(maxLineSpan) }) {
                    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                        val colWidth = (maxWidth - 4.dp) / 3
                        val tileHeight = colWidth * 2 + 2.dp
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(tileHeight),
                            horizontalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            // Камера слева: 1 колонка в ширину, 2 фото в высоту
                            LiveCameraTile(
                                hasCameraPermission = hasCameraPerm,
                                onLaunchCamera = onLaunchCamera,
                                modifier = Modifier
                                    .width(colWidth)
                                    .fillMaxHeight()
                            )

                            // Справа 2x2 фото
                            Column(
                                modifier = Modifier.weight(2f),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().height(colWidth),
                                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    for (i in 0..1) {
                                        if (i == 0 && leadingExtraTile != null) {
                                            Box(
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .fillMaxHeight()
                                            ) {
                                                leadingExtraTile()
                                            }
                                        } else {
                                            val mediaIdx = if (leadingExtraTile != null) i - 1 else i
                                            val media = filteredMedia.getOrNull(mediaIdx)
                                            if (media != null) {
                                                val selectedIndex = selectedMedia.indexOfFirst { it.uri == media.uri }
                                                val isSelected = selectedIndex >= 0
                                                val effectiveMedia = if (isSelected) selectedMedia[selectedIndex] else media
                                                GalleryItemTile(
                                                    media = effectiveMedia,
                                                    isSelected = isSelected,
                                                    selectionNumber = if (isSelected) selectedIndex + 1 else 0,
                                                    onOpenViewer = { openViewerHelper(mediaIdx) },
                                                    onToggleSelect = { onToggleSelectMedia(effectiveMedia) },
                                                    onBoundsChanged = { rect -> onTileBoundsChanged?.invoke(effectiveMedia.uri.toString(), rect) },
                                                    showSelectionCircles = showSelectionCircles,
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .fillMaxHeight()
                                                )
                                            } else {
                                                Spacer(modifier = Modifier.weight(1f).fillMaxHeight())
                                            }
                                        }
                                    }
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth().height(colWidth),
                                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    for (i in 2..3) {
                                        val mediaIdx = if (leadingExtraTile != null) i - 1 else i
                                        val media = filteredMedia.getOrNull(mediaIdx)
                                        if (media != null) {
                                            val selectedIndex = selectedMedia.indexOfFirst { it.uri == media.uri }
                                            val isSelected = selectedIndex >= 0
                                            val effectiveMedia = if (isSelected) selectedMedia[selectedIndex] else media
                                            GalleryItemTile(
                                                media = effectiveMedia,
                                                isSelected = isSelected,
                                                selectionNumber = if (isSelected) selectedIndex + 1 else 0,
                                                onOpenViewer = { openViewerHelper(mediaIdx) },
                                                onToggleSelect = { onToggleSelectMedia(effectiveMedia) },
                                                onBoundsChanged = { rect -> onTileBoundsChanged?.invoke(effectiveMedia.uri.toString(), rect) },
                                                showSelectionCircles = showSelectionCircles,
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .fillMaxHeight()
                                            )
                                        } else {
                                            Spacer(modifier = Modifier.weight(1f).fillMaxHeight())
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Остальные элементы медиатеки
                items(filteredMedia.drop(if (leadingExtraTile != null) 3 else 4), key = { it.uri.toString() }) { media ->
                    val selectedIndex = selectedMedia.indexOfFirst { it.uri == media.uri }
                    val isSelected = selectedIndex >= 0
                    val effectiveMedia = if (isSelected) selectedMedia[selectedIndex] else media
                    val originalIndex = filteredMedia.indexOf(media)

                    GalleryItemTile(
                        media = effectiveMedia,
                        isSelected = isSelected,
                        selectionNumber = if (isSelected) selectedIndex + 1 else 0,
                        deferDecode = isDraggingThumb,
                        showSelectionCircles = showSelectionCircles,
                        onBoundsChanged = { rect -> onTileBoundsChanged?.invoke(effectiveMedia.uri.toString(), rect) },
                        onOpenViewer = {
                            if (originalIndex >= 0) {
                                openViewerHelper(originalIndex)
                            }
                        },
                        onToggleSelect = {
                            onToggleSelectMedia(effectiveMedia)
                        }
                    )
                }
            }

                    if (filteredMedia.size >= 100) {
                        GalleryFastScrollBar(
                            gridState = gridState,
                            filteredMedia = filteredMedia,
                            visible = showFastThumb || isDraggingThumb,
                            isDragging = isDraggingThumb,
                            onDraggingChange = { isDraggingThumb = it },
                            dateFormatter = LocalAttachStrings.current.monthYearFormatter,
                            onScrollToIndex = { targetIdx ->
                                fastScrollScope.launch {
                                    gridState.scrollToItem(targetIdx)
                                }
                            },
                            modifier = Modifier
                                .align(Alignment.CenterEnd)
                                .fillMaxHeight()
                                .padding(top = topGridPadding + 8.dp, bottom = 92.dp, end = 4.dp)
                        )
                    }
                }
            }
        }

        // Полноэкранный просмотр фото/видео со свайпом влево-вправо (если не перехвачен родителем)
        if (viewerIndex != null && onOpenViewer == null) {
            GalleryMediaViewer(
                mediaList = filteredMedia,
                initialIndex = viewerIndex ?: 0,
                selectedMedia = selectedMedia,
                onToggleSelect = onToggleSelectMedia,
                caption = caption,
                onCaptionChange = onCaptionChange,
                onSend = onSend,
                onClose = { viewerIndex = null },
                onEditMedia = { media ->
                    viewerIndex = null
                    onOpenEditor(
                        listOf(
                            EditableMediaItem(
                                id = media.uri.toString(),
                                uri = media.effectiveUri,
                                isVideo = media.isVideo,
                                durationMs = media.durationMs
                            )
                        )
                    )
                },
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

/**
 * Первая плитка Галереи: реальное живое превью камеры со значком камеры в углу (ТЗ, шаг 5).
 */
@SuppressLint("MissingPermission")
@Composable
private fun LiveCameraTile(
    hasCameraPermission: Boolean,
    onLaunchCamera: () -> Unit,
    modifier: Modifier = Modifier.aspectRatio(1f)
) {
    val scheme = LocalAnonGramScheme.current
    Box(
        modifier = modifier
            .background(scheme.card)
            .clickable { onLaunchCamera() },
        contentAlignment = Alignment.Center
    ) {
        val isEmulatorOrWaydroid = remember {
            android.os.Build.FINGERPRINT.contains("waydroid", ignoreCase = true) ||
            android.os.Build.HARDWARE.contains("waydroid", ignoreCase = true) ||
            android.os.Build.PRODUCT.contains("waydroid", ignoreCase = true)
        }
        if (hasCameraPermission && !isEmulatorOrWaydroid) {
            AndroidView(
                factory = { ctx ->
                    TextureView(ctx).apply {
                        surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                            var cameraDevice: CameraDevice? = null
                            var captureSession: CameraCaptureSession? = null
                            var cameraThread: HandlerThread? = null
                            var cameraHandler: Handler? = null

                            override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                                try {
                                    val thread = HandlerThread("CameraBackgroundThread").apply { start() }
                                    cameraThread = thread
                                    val handler = Handler(thread.looper)
                                    cameraHandler = handler

                                    val manager = ctx.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return
                                    val cameraId = manager.cameraIdList.firstOrNull { id ->
                                        manager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
                                    } ?: manager.cameraIdList.firstOrNull() ?: return

                                    manager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                                        override fun onOpened(camera: CameraDevice) {
                                            cameraDevice = camera
                                            try {
                                                val previewSurface = Surface(surface)
                                                val requestBuilder = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                                    addTarget(previewSurface)
                                                }
                                                camera.createCaptureSession(listOf(previewSurface), object : CameraCaptureSession.StateCallback() {
                                                    override fun onConfigured(session: CameraCaptureSession) {
                                                        captureSession = session
                                                        try {
                                                            session.setRepeatingRequest(requestBuilder.build(), null, handler)
                                                        } catch (_: Exception) {}
                                                    }
                                                    override fun onConfigureFailed(session: CameraCaptureSession) {}
                                                }, handler)
                                            } catch (_: Exception) {}
                                        }

                                        override fun onDisconnected(camera: CameraDevice) {
                                            camera.close()
                                        }

                                        override fun onError(camera: CameraDevice, error: Int) {
                                            camera.close()
                                        }
                                    }, handler)
                                } catch (_: SecurityException) {
                                } catch (_: Exception) {}
                            }

                            override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {}

                            override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                                try {
                                    captureSession?.close()
                                    cameraDevice?.close()
                                    cameraThread?.quitSafely()
                                } catch (_: Exception) {}
                                return true
                            }

                            override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
                        }
                    }
                },
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                val strings = LocalAttachStrings.current
                Icon(
                    imageVector = Icons.Rounded.CameraAlt,
                    contentDescription = strings.camera,
                    tint = scheme.accent,
                    modifier = Modifier.size(34.dp)
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = strings.camera,
                    color = scheme.textPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }

        // Значок камеры в углу (ТЗ, шаг 5)
        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(6.dp)
                .size(28.dp)
                .clip(CircleShape)
                .background(Color(0x99000000)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.CameraAlt,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

@Composable
fun AlbumDropdownRowItem(
    album: GalleryAlbum,
    isSelected: Boolean = false,
    onClick: () -> Unit
) {
    val scheme = LocalAnonGramScheme.current
    val context = LocalContext.current
    var bitmap by remember(album.coverUri) { mutableStateOf<ImageBitmap?>(null) }

    LaunchedEffect(album.coverUri) {
        album.coverUri?.let { uri ->
            val bmp = withContext(Dispatchers.IO) {
                loadMediaThumbnail(context, uri)
            }
            bitmap = bmp?.asImageBitmap()
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(if (isSelected) scheme.accentSoft else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Квадратная превьюшка 38x38dp со скруглением 6dp (media_1793211707146.png)
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(scheme.surface),
            contentAlignment = Alignment.Center
        ) {
            if (bitmap != null) {
                Image(
                    bitmap = bitmap!!,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Icon(
                    imageVector = Icons.Rounded.CameraAlt,
                    contentDescription = null,
                    tint = scheme.textMuted,
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        Spacer(modifier = Modifier.width(12.dp))

        // Название альбома жирным и сразу количество
        val displayName = if (album.name == ALL_MEDIA_ALBUM_ID || album.name == "Все медиа") LocalAttachStrings.current.tabGallery else album.name
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = displayName,
                color = scheme.textPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = album.count.toString(),
                color = scheme.textSecondary,
                fontSize = 14.sp
            )
        }
    }
}

@Composable
private fun GalleryItemTile(
    media: GalleryMedia,
    isSelected: Boolean,
    selectionNumber: Int,
    onOpenViewer: () -> Unit,
    onToggleSelect: () -> Unit,
    onBoundsChanged: ((androidx.compose.ui.geometry.Rect) -> Unit)? = null,
    deferDecode: Boolean = false,
    showSelectionCircles: Boolean = true,
    modifier: Modifier = Modifier
) {
    val scheme = LocalAnonGramScheme.current
    val context = LocalContext.current
    val displayTargetUri = media.displayUri
    var bitmap by remember(displayTargetUri) {
        mutableStateOf<ImageBitmap?>(thumbnailCache.get(displayTargetUri)?.asImageBitmap())
    }

    LaunchedEffect(displayTargetUri, deferDecode) {
        if (bitmap == null && !deferDecode) {
            val bmp = withContext(Dispatchers.IO) {
                loadMediaThumbnail(context, displayTargetUri)
            }
            bitmap = bmp?.asImageBitmap()
        }
    }

    val tileScale by animateFloatAsState(
        targetValue = if (isSelected) 0.84f else 1f,
        animationSpec = tween(160),
        label = "galleryTileScale"
    )

    Box(
        modifier = modifier
            .aspectRatio(1f)
            .onGloballyPositioned { coords ->
                if (coords.isAttached) {
                    onBoundsChanged?.invoke(coords.boundsInRoot())
                }
            }
            .background(scheme.surface)
            .clickable { onOpenViewer() }
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = tileScale
                    scaleY = tileScale
                }
                .clip(RoundedCornerShape(if (isSelected) 10.dp else 0.dp))
                .background(scheme.card)
        ) {
            if (bitmap != null) {
                Image(
                    bitmap = bitmap!!,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .then(if (isSelected && media.hasSpoiler) Modifier.blur(18.dp) else Modifier)
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(scheme.card)
                )
            }

            if (media.isEdited) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(5.dp)
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(scheme.accent),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Brush,
                        contentDescription = null,
                        tint = scheme.onAccent,
                        modifier = Modifier.size(13.dp)
                    )
                }
            }

            if (media.isVideo) {
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(4.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(Color(0x99000000))
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Videocam,
                        contentDescription = "Video",
                        tint = Color.White,
                        modifier = Modifier.size(12.dp)
                    )
                    if (media.durationMs > 0) {
                        Spacer(modifier = Modifier.width(3.dp))
                        Text(
                            text = formatVideoTime(media.durationMs),
                            color = Color.White,
                            fontSize = 10.sp
                        )
                    }
                }
            }

            // Анимированный спойлер, если включён
            if (isSelected && media.hasSpoiler) {
                SpoilerOverlay(modifier = Modifier.fillMaxSize())
            }
        }

        // Кружок выбора в правом верхнем углу (ТЗ, шаг 9: ТОЛЬКО выбирает/снимает выбор)
        if (showSelectionCircles) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(if (isSelected) scheme.accent else Color(0x66000000))
                    .border(
                        width = 1.5.dp,
                        color = if (isSelected) scheme.accent else Color.White,
                        shape = CircleShape
                    )
                    .clickable { onToggleSelect() },
                contentAlignment = Alignment.Center
            ) {
                if (isSelected) {
                    Text(
                        text = selectionNumber.toString(),
                        color = scheme.onAccent,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

/**
 * Полноэкранный просмотр медиа (ТЗ, шаг 9):
 * - Свайп влево-вправо между файлами
 * - Сверху: кнопка Назад, "3 из 24", кружок выбора
 * - Снизу: панель ввода с подписью и кнопкой отправки, если есть выбранные
 * - Видео: большая кнопка Play по центру
 */
@Composable
fun GalleryMediaViewer(
    mediaList: List<GalleryMedia>,
    initialIndex: Int,
    selectedMedia: List<GalleryMedia>,
    onToggleSelect: (GalleryMedia) -> Unit,
    caption: String,
    onCaptionChange: (String) -> Unit,
    onSend: () -> Unit,
    onClose: () -> Unit,
    onEditMedia: ((GalleryMedia) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    BackHandler { onClose() }

    val scheme = LocalAnonGramScheme.current
    val safeInitial = initialIndex.coerceIn(0, (mediaList.size - 1).coerceAtLeast(0))
    val pagerState = rememberPagerState(initialPage = safeInitial, pageCount = { mediaList.size })
    val currentMedia = mediaList.getOrNull(pagerState.currentPage)
    val currentSelectedIdx = currentMedia?.let { m -> selectedMedia.indexOfFirst { it.uri == m.uri } } ?: -1
    val isSelected = currentSelectedIdx >= 0

    val topInset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 8.dp

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        // Свайп влево-вправо между файлами
        HorizontalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize()
        ) { page ->
            val item = mediaList.getOrNull(page)
            if (item != null) {
                val resolved = selectedMedia.firstOrNull { it.uri == item.uri } ?: item
                GalleryMediaPageItem(media = resolved)
            }
        }

        // Верхняя панель навигации
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = topInset, start = 8.dp, end = 16.dp)
                .align(Alignment.TopCenter),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onClose,
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(Color(0x66000000))
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = LocalAttachStrings.current.back,
                    tint = Color.White
                )
            }

            Spacer(modifier = Modifier.weight(1f))

            Text(
                text = LocalAttachStrings.current.pagerIndexOf(pagerState.currentPage + 1, mediaList.size),
                color = Color.White,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold
            )

            Spacer(modifier = Modifier.weight(1f))

            if (onEditMedia != null && currentMedia != null) {
                val resolvedCurrent = selectedMedia.firstOrNull { it.uri == currentMedia.uri } ?: currentMedia
                IconButton(
                    onClick = { onEditMedia(resolvedCurrent) },
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(Color(0x66000000))
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Brush,
                        contentDescription = null,
                        tint = if (resolvedCurrent.isEdited) scheme.accent else Color.White,
                        modifier = Modifier.size(19.dp)
                    )
                }
                Spacer(modifier = Modifier.width(10.dp))
            }

            // Кружок выбора
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(if (isSelected) scheme.accent else Color(0x66000000))
                    .border(
                        width = 1.5.dp,
                        color = if (isSelected) scheme.accent else Color.White,
                        shape = CircleShape
                    )
                    .clickable {
                        currentMedia?.let { onToggleSelect(it) }
                    },
                contentAlignment = Alignment.Center
            ) {
                if (isSelected) {
                    Text(
                        text = (currentSelectedIdx + 1).toString(),
                        color = scheme.onAccent,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        // Нижняя панель с подписью и кнопкой отправки при выборе
        AttachInputBar(
            caption = caption,
            onCaptionChange = onCaptionChange,
            selectedCount = selectedMedia.size,
            visible = selectedMedia.isNotEmpty(),
            onSend = onSend,
            modifier = Modifier.align(Alignment.BottomCenter)
        )
    }
}

@Composable
private fun GalleryMediaPageItem(
    media: GalleryMedia,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var bitmap by remember(media.effectiveUri) { mutableStateOf<ImageBitmap?>(null) }
    var isPlayingVideo by remember { mutableStateOf(false) }

    LaunchedEffect(media.effectiveUri) {
        val bmp = withContext(Dispatchers.IO) {
            try {
                if (media.isVideo) {
                    loadMediaThumbnail(context, media.effectiveUri)
                } else {
                    val stream = context.contentResolver.openInputStream(media.effectiveUri)
                    BitmapFactory.decodeStream(stream).also { stream?.close() }
                }
            } catch (_: Exception) {
                null
            }
        }
        bitmap = bmp?.asImageBitmap()
    }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap!!,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize()
            )
        }

        // Кнопка Play по центру для видео
        if (media.isVideo) {
            Box(
                modifier = Modifier
                    .size(68.dp)
                    .clip(CircleShape)
                    .background(Color(0x99000000))
                    .border(2.dp, Color.White, CircleShape)
                    .clickable { isPlayingVideo = !isPlayingVideo },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = LocalAttachStrings.current.play,
                    tint = Color.White,
                    modifier = Modifier.size(42.dp)
                )
            }
        }
    }
}

private fun formatVideoTime(ms: Long): String {
    val sec = (ms / 1000).coerceAtLeast(0)
    val m = sec / 60
    val s = sec % 60
    return String.format("%d:%02d", m, s)
}

internal val thumbnailCache = android.util.LruCache<Uri, Bitmap>(150)

internal val hdBitmapCache = object : android.util.LruCache<Uri, Bitmap>(
    (Runtime.getRuntime().maxMemory() / 6).toInt()
) {
    override fun sizeOf(key: Uri, value: Bitmap): Int = value.byteCount
}

internal fun getCachedGalleryBitmap(uri: Uri): Bitmap? {
    return hdBitmapCache.get(uri) ?: thumbnailCache.get(uri)
}

internal fun loadMediaThumbnail(context: Context, uri: Uri): Bitmap? {
    thumbnailCache.get(uri)?.let { return it }
    val bmp: Bitmap? = try {
        var loaded: Bitmap? = null
        val vaultId = com.anongram.app.features.chats.media.data.MediaVaultManager.extractFileId(uri.toString())
        if (vaultId != null) {
            val mime = com.anongram.app.features.chats.media.data.MediaVaultManager.getMimeType(vaultId)
            val isVideo = mime?.startsWith("video/") == true
            if (!isVideo) {
                val raw = com.anongram.app.features.chats.media.data.MediaVaultManager.decryptToBytes(vaultId)
                if (raw != null && raw.isNotEmpty()) {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
                    var sample = 1
                    val longest = maxOf(bounds.outWidth, bounds.outHeight)
                    while (longest > 0 && longest / sample > 360) sample *= 2
                    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                    loaded = BitmapFactory.decodeByteArray(raw, 0, raw.size, opts)
                }
            }
            if (loaded == null && (isVideo || mime.isNullOrBlank() || mime == "application/octet-stream")) {
                val ds = com.anongram.app.features.chats.media.data.MediaVaultManager.openMediaDataSource(vaultId)
                if (ds != null) {
                    val retriever = MediaMetadataRetriever()
                    loaded = try {
                        retriever.setDataSource(ds)
                        retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                            ?: retriever.frameAtTime
                    } catch (_: Throwable) {
                        null
                    } finally {
                        try { retriever.release() } catch (_: Throwable) {}
                        try { ds.close() } catch (_: Throwable) {}
                    }
                }
            }
        }
        if (loaded == null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && uri.scheme == "content" && vaultId == null) {
            val mimeCheck = try { context.contentResolver.getType(uri) } catch (_: Throwable) { null }
            val uriLowerCheck = uri.toString().lowercase()
            val isVidCheck = mimeCheck?.startsWith("video/") == true ||
                uriLowerCheck.endsWith(".mp4") || uriLowerCheck.endsWith(".mov") ||
                uriLowerCheck.endsWith(".mkv") || uriLowerCheck.endsWith(".webm") ||
                uriLowerCheck.endsWith(".3gp") || uriLowerCheck.endsWith(".m4v")
            if (!isVidCheck) {
                loaded = try {
                    context.contentResolver.loadThumbnail(uri, Size(360, 360), null)
                } catch (_: Throwable) {
                    null
                }
            }
        }
        if (loaded == null) {
            val mime = try { context.contentResolver.getType(uri) } catch (_: Throwable) { null }
            val uriLower = uri.toString().lowercase()
            val isLikelyVideo = mime?.startsWith("video/") == true ||
                uriLower.endsWith(".mp4") || uriLower.endsWith(".mov") ||
                uriLower.endsWith(".mkv") || uriLower.endsWith(".webm") ||
                uriLower.endsWith(".3gp") || uriLower.endsWith(".m4v")
            if (!isLikelyVideo) {
                loaded = try {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                    var sample = 1
                    val longest = maxOf(bounds.outWidth, bounds.outHeight)
                    while (longest > 0 && longest / sample > 360) sample *= 2
                    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                    context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
                } catch (_: Throwable) {
                    null
                }
            }
            if (loaded == null) {
                val retriever = MediaMetadataRetriever()
                loaded = try {
                    retriever.setDataSource(context, uri)
                    retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                        ?: retriever.frameAtTime
                } catch (_: Throwable) {
                    null
                } finally {
                    try { retriever.release() } catch (_: Throwable) {}
                }
            }
        }
        loaded
    } catch (_: Throwable) {
        null
    }
    if (bmp != null) {
        thumbnailCache.put(uri, bmp)
    }
    return bmp
}

/**
 * Качественная загрузка для предпросмотра/полноэкранного просмотра:
 * декодируем оригинал с даунсэмплом до maxSide по длинной стороне (без мыла).
 */
internal fun loadHdBitmap(context: Context, uri: Uri, maxSide: Int = 1600): Bitmap? {
    hdBitmapCache.get(uri)?.let { return it }
    val vaultId = com.anongram.app.features.chats.media.data.MediaVaultManager.extractFileId(uri.toString())
    if (vaultId != null) {
        val raw = com.anongram.app.features.chats.media.data.MediaVaultManager.decryptToBytes(vaultId)
        if (raw != null && raw.isNotEmpty()) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
            var sample = 1
            val longest = maxOf(bounds.outWidth, bounds.outHeight)
            while (longest > 0 && longest / sample > maxSide) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val bmp = BitmapFactory.decodeByteArray(raw, 0, raw.size, opts)
            if (bmp != null) {
                hdBitmapCache.put(uri, bmp)
                return bmp
            }
        }
    }
    return try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        val longest = maxOf(bounds.outWidth, bounds.outHeight)
        while (longest / sample > maxSide) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val bmp = context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, opts)
        }
        if (bmp != null) {
            hdBitmapCache.put(uri, bmp)
            bmp
        } else {
            loadMediaThumbnail(context, uri)
        }
    } catch (_: Throwable) {
        loadMediaThumbnail(context, uri)
    }
}

internal fun loadDeviceGalleryMedia(context: Context): List<GalleryMedia> {
    val list = mutableListOf<GalleryMedia>()
    val contentResolver = context.contentResolver

    // Query Images
    try {
        val imgUri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val imgProjection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
            MediaStore.Images.Media.DATE_ADDED
        )
        val imgOrder = "${MediaStore.Images.Media.DATE_ADDED} DESC"
        contentResolver.query(imgUri, imgProjection, null, null, imgOrder)?.use { c ->
            val idIdx = c.getColumnIndex(MediaStore.Images.Media._ID)
            val bucketIdx = c.getColumnIndex(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)
            val dateIdx = c.getColumnIndex(MediaStore.Images.Media.DATE_ADDED)

            while (c.moveToNext()) {
                val id = if (idIdx >= 0) c.getLong(idIdx) else 0L
                val bucket = if (bucketIdx >= 0) c.getString(bucketIdx) ?: "" else ""
                val dateAdded = if (dateIdx >= 0) c.getLong(dateIdx) else 0L

                list.add(
                    GalleryMedia(
                        uri = ContentUris.withAppendedId(imgUri, id),
                        isVideo = false,
                        bucketName = bucket,
                        dateAdded = dateAdded
                    )
                )
            }
        }
    } catch (_: Exception) {}

    // Query Videos
    try {
        val vidUri = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val vidProjection = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.BUCKET_DISPLAY_NAME,
            MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.DATE_ADDED
        )
        val vidOrder = "${MediaStore.Video.Media.DATE_ADDED} DESC"
        contentResolver.query(vidUri, vidProjection, null, null, vidOrder)?.use { c ->
            val idIdx = c.getColumnIndex(MediaStore.Video.Media._ID)
            val bucketIdx = c.getColumnIndex(MediaStore.Video.Media.BUCKET_DISPLAY_NAME)
            val durIdx = c.getColumnIndex(MediaStore.Video.Media.DURATION)
            val dateIdx = c.getColumnIndex(MediaStore.Video.Media.DATE_ADDED)

            while (c.moveToNext()) {
                val id = if (idIdx >= 0) c.getLong(idIdx) else 0L
                val bucket = if (bucketIdx >= 0) c.getString(bucketIdx) ?: "" else ""
                val dur = if (durIdx >= 0) c.getLong(durIdx) else 0L
                val dateAdded = if (dateIdx >= 0) c.getLong(dateIdx) else 0L

                list.add(
                    GalleryMedia(
                        uri = ContentUris.withAppendedId(vidUri, id),
                        isVideo = true,
                        durationMs = dur,
                        bucketName = bucket,
                        dateAdded = dateAdded
                    )
                )
            }
        }
    } catch (_: Exception) {}

    return list.sortedByDescending { it.dateAdded }
}

@Composable
private fun GalleryFastScrollBar(
    gridState: androidx.compose.foundation.lazy.grid.LazyGridState,
    filteredMedia: List<GalleryMedia>,
    visible: Boolean,
    isDragging: Boolean,
    onDraggingChange: (Boolean) -> Unit,
    dateFormatter: (Long) -> String,
    onScrollToIndex: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val scheme = LocalAnonGramScheme.current
    val density = LocalDensity.current
    var trackHeightPx by remember { mutableStateOf(1f) }
    val thumbHeightDp = 48.dp
    val thumbHeightPx = with(density) { thumbHeightDp.toPx() }
    val usableHeightPx = (trackHeightPx - thumbHeightPx).coerceAtLeast(1f)

    val totalGridItems = (filteredMedia.size - 4).coerceAtLeast(0) + 1
    val totalRows = 1 + ((filteredMedia.size - 4).coerceAtLeast(0) + 2) / 3
    val firstIdx = gridState.firstVisibleItemIndex
    val currentRow = if (firstIdx == 0) 0 else 1 + (firstIdx - 1) / 3
    val autoFraction = (currentRow.toFloat() / (totalRows - 1).coerceAtLeast(1)).coerceIn(0f, 1f)
    var dragFraction by remember { mutableStateOf(0f) }

    val activeFraction = if (isDragging) dragFraction else autoFraction
    val thumbOffsetY = (activeFraction * usableHeightPx).roundToInt()

    val visibleMediaIdx = if (firstIdx == 0) 0 else (firstIdx + 3).coerceIn(0, (filteredMedia.size - 1).coerceAtLeast(0))
    val dateSec = filteredMedia.getOrNull(visibleMediaIdx)?.dateAdded ?: 0L
    val dateLabel = remember(dateSec) { dateFormatter(dateSec) }

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(150)),
        exit = fadeOut(tween(250)),
        modifier = modifier
    ) {
        Box(
            modifier = Modifier
                .fillMaxHeight()
                .width(180.dp)
                .onSizeChanged { trackHeightPx = it.height.toFloat().coerceAtLeast(1f) }
        ) {
            if (dateLabel.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .offset { IntOffset(x = -with(density) { 40.dp.roundToPx() }, y = thumbOffsetY + with(density) { 8.dp.roundToPx() }) }
                        .clip(RoundedCornerShape(16.dp))
                        .background(scheme.islandBg.copy(alpha = 0.96f))
                        .border(1.dp, scheme.islandBorder, RoundedCornerShape(16.dp))
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = dateLabel,
                        color = scheme.textPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                }
            }

            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset { IntOffset(x = 0, y = thumbOffsetY) }
                    .width(34.dp)
                    .height(thumbHeightDp)
                    .pointerInput(totalGridItems, usableHeightPx) {
                        detectVerticalDragGestures(
                            onDragStart = {
                                dragFraction = autoFraction
                                onDraggingChange(true)
                            },
                            onDragEnd = { onDraggingChange(false) },
                            onDragCancel = { onDraggingChange(false) },
                            onVerticalDrag = { change, dragAmount ->
                                change.consume()
                                dragFraction = (dragFraction + dragAmount / usableHeightPx).coerceIn(0f, 1f)
                                val target = (dragFraction * (totalGridItems - 1)).roundToInt().coerceIn(0, totalGridItems - 1)
                                onScrollToIndex(target)
                            }
                        )
                    },
                contentAlignment = Alignment.CenterEnd
            ) {
                Box(
                    modifier = Modifier
                        .width(26.dp)
                        .height(42.dp)
                        .clip(RoundedCornerShape(13.dp))
                        .background(if (isDragging) scheme.accent else scheme.islandBg.copy(alpha = 0.94f))
                        .border(1.dp, if (isDragging) scheme.accent else scheme.islandBorder, RoundedCornerShape(13.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.UnfoldMore,
                        contentDescription = null,
                        tint = if (isDragging) scheme.onAccent else scheme.textPrimary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}
