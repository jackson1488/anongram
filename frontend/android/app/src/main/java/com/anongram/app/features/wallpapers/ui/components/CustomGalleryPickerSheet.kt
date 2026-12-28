package com.anongram.app.features.wallpapers.ui.components

import android.app.Activity
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.LocalOverscrollConfiguration
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.anongram.app.core.i18n.LanguageSettingsStore
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.features.camera.api.CameraScreen
import com.anongram.app.features.chats.attach.AttachTab
import com.anongram.app.features.chats.attach.i18n.AttachI18n
import com.anongram.app.features.chats.attach.i18n.LocalAttachStrings
import com.anongram.app.features.chats.attach.state.rememberAttachSheetDragState
import com.anongram.app.features.chats.attach.state.rememberAttachSheetState
import com.anongram.app.features.chats.attach.tabs.gallery.GalleryAlbumsDropdownOverlay
import com.anongram.app.features.chats.attach.tabs.gallery.GalleryFloatingTopBar
import com.anongram.app.features.chats.attach.tabs.gallery.GalleryTab
import com.anongram.app.features.chats.attach.tabs.gallery.getCachedGalleryBitmap
import com.anongram.app.features.chats.attach.tabs.gallery.loadMediaThumbnail
import com.anongram.app.features.settings.animations.data.AnimationsSettingsStore
import com.anongram.app.core.navigation.TransitionType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * Шторка выбора фото для обоев на базе компонентов модуля вложений (`features/chats/attach`):
 * та же плавная физика открытия/перетаскивания, та же плавающая шапка (`GalleryFloatingTopBar`)
 * с учётом статус-бара, выбором альбомов и меню «⋮», но без нижней панели вкладок и без кружков
 * мультивыбора на фото — тап по фото или съёмка с камеры сразу передаёт Uri.
 */
@Composable
fun CustomGalleryPickerSheet(
    onPickUri: (Uri) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    previewUri: Uri? = null,
    onPreviewBack: () -> Unit = {},
    previewContent: (@Composable () -> Unit)? = null,
    busy: Boolean = false
) {
    val scheme = LocalAnonGramScheme.current
    val appLanguage by LanguageSettingsStore.language.collectAsState()
    val attachStrings = remember(appLanguage) { AttachI18n.forLanguage(appLanguage) }
    val context = LocalContext.current
    val attachPermCoordinator =
        com.anongram.app.features.chats.attach.permissions.rememberAttachPermissionCoordinator()

    val systemChooserLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val data = result.data
            val pickedUri = data?.data ?: data?.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
            if (pickedUri != null) {
                onPickUri(pickedUri)
            }
        }
    }

    var sheetBounds by remember { mutableStateOf(Rect.Zero) }
    val progress = remember { Animatable(0f) }
    var visiblePreviewUri by remember { mutableStateOf<Uri?>(null) }
    val animationSettings by AnimationsSettingsStore.state.collectAsState()
    val transitions = animationSettings.toNavigationTransitionConfig()
    val animate = transitions.transitionType != TransitionType.INSTANT
    val duration = (220f / animationSettings.transitionSpeedMultiplier).roundToInt()

    LaunchedEffect(previewUri) {
        if (previewUri != null) {
            if (visiblePreviewUri != previewUri) progress.snapTo(0f)
            visiblePreviewUri = previewUri
            if (animate && animationSettings.enableEnterAnimation) {
                progress.animateTo(1f, tween(duration, easing = FastOutSlowInEasing))
            } else progress.snapTo(1f)
        } else if (visiblePreviewUri != null) {
            if (animate && animationSettings.enableExitAnimation) {
                progress.animateTo(0f, tween(duration, easing = FastOutSlowInEasing))
            } else progress.snapTo(0f)
            visiblePreviewUri = null
        }
    }

    BoxWithConstraints(modifier.fillMaxSize().onGloballyPositioned { sheetBounds = it.boundsInRoot() }) {
        val totalHeightPx = constraints.maxHeight.toFloat()
        val sheetState = rememberAttachSheetState(AttachTab.GALLERY)
        val dragState = rememberAttachSheetDragState(
            totalHeightPx = totalHeightPx,
            context = context,
            wasKeyboardOpen = false,
            onRestoreKeyboard = {},
            onDismiss = onDismiss,
            sheetState = sheetState
        )

        LaunchedEffect(totalHeightPx) {
            dragState.animateTo(dragState.openOffset, 300)
        }

        LaunchedEffect(dragState.offsetPx) {
            if (dragState.offsetPx > 10f && sheetState.isAlbumsSheetOpen) {
                sheetState.isAlbumsSheetOpen = false
            }
        }

        BackHandler {
            when {
                previewUri != null -> onPreviewBack()
                visiblePreviewUri != null -> Unit // Keep the sheet until the return animation finishes.
                sheetState.isCameraOpen -> sheetState.isCameraOpen = false
                sheetState.isAlbumsSheetOpen -> sheetState.isAlbumsSheetOpen = false
                else -> dragState.requestDismiss()
            }
        }

        // Затемнение фона как в AttachSheetContent
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    alpha = ((totalHeightPx - dragState.offsetPx) / totalHeightPx * 0.70f).coerceIn(0f, 0.70f)
                }
                .background(scheme.overlayScrim.copy(alpha = 1f))
                .clickable(
                    indication = null,
                    interactionSource = remember { MutableInteractionSource() }
                ) { dragState.requestDismiss() }
        )

        @OptIn(ExperimentalFoundationApi::class)
        CompositionLocalProvider(
            LocalOverscrollConfiguration provides null,
            LocalAttachStrings provides attachStrings
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer { translationY = dragState.offsetPx }
                    .nestedScroll(dragState.nestedScrollConnection)
            ) {
                Column(
                    Modifier
                        .fillMaxSize()
                        .clip(RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
                        .background(scheme.surface)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { /* поглощаем клики внутри шторки */ }
                ) {
                    Box(
                        Modifier
                            .weight(1f)
                            .fillMaxWidth()
                    ) {
                        GalleryTab(
                            onLaunchCamera = {
                                attachPermCoordinator.requestSingle(
                                    com.anongram.app.features.chats.attach.permissions.AttachPermissionStep.CAMERA
                                ) {
                                    sheetState.isCameraOpen = true
                                }
                            },
                            onOpenEditor = { items ->
                                items.firstOrNull()?.uri?.let(onPickUri)
                            },
                            selectedAlbum = sheetState.selectedAlbum,
                            onSelectAlbum = { sheetState.selectedAlbum = it },
                            isAlbumsSheetOpen = sheetState.isAlbumsSheetOpen,
                            onCloseAlbumsSheet = { sheetState.isAlbumsSheetOpen = false },
                            onOpenAlbumsSheet = { sheetState.isAlbumsSheetOpen = true },
                            selectedMedia = emptyList(),
                            onToggleSelectMedia = { media ->
                                sheetState.isAlbumsSheetOpen = false
                                onPickUri(media.uri)
                            },
                            caption = "",
                            onCaptionChange = {},
                            onSend = {},
                            capturedMediaItems = sheetState.capturedMediaList.toList(),
                            isFullscreen = dragState.isFull,
                            onOpenViewer = { list, idx ->
                                sheetState.isAlbumsSheetOpen = false
                                list.getOrNull(idx)?.uri?.let(onPickUri)
                            },
                            onAlbumsLoaded = { sheetState.availableAlbums = it },
                            showSelectionCircles = false,
                            allowVideos = false,
                            onTileBoundsChanged = { id, rect -> sheetState.galleryTileBounds[id] = rect },
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }

                // Тонкая верхняя ручка перетаскивания
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .height(18.dp)
                        .graphicsLayer {
                            alpha = ((dragState.offsetPx - totalHeightPx * 0.03f) / (totalHeightPx * 0.05f)).coerceIn(0f, 1f)
                        }
                        .draggable(
                            orientation = Orientation.Vertical,
                            state = rememberDraggableState { d ->
                                dragState.offsetPx = (dragState.offsetPx + d).coerceIn(0f, totalHeightPx)
                            },
                            onDragStarted = { dragState.animJob?.cancel() },
                            onDragStopped = { v -> dragState.release(v) }
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .width(24.dp)
                            .height(1.5.dp)
                            .clip(CircleShape)
                            .background(scheme.textMuted.copy(alpha = 0.25f))
                    )
                }

                // Штатная плавающая шапка Галереи (с учётом статус-бара и выбором альбомов, без ⋮)
                if (dragState.isExpanded95) {
                    val topBarAlpha = ((totalHeightPx * 0.05f - dragState.offsetPx) / (totalHeightPx * 0.05f)).coerceIn(0f, 1f)
                    GalleryFloatingTopBar(
                        selectedAlbum = sheetState.selectedAlbum,
                        selectedMedia = emptyList(),
                        attachStrings = attachStrings,
                        topBarAlpha = topBarAlpha,
                        isAlbumsSheetOpen = sheetState.isAlbumsSheetOpen,
                        onToggleAlbumsSheet = { sheetState.isAlbumsSheetOpen = !sheetState.isAlbumsSheetOpen },
                        onBack = { dragState.requestDismiss() },
                        onOpenPreviewOrder = {},
                        onLaunchSystemChooser = { systemChooserLauncher.launch(it) },
                        onToggleSpoiler = {},
                        onSendHd = {},
                        showSendInHd = false,
                        hasActionMenu = false
                    )
                }
            }

            GalleryAlbumsDropdownOverlay(
                sheetState = sheetState,
                dragState = dragState
            )

            if (sheetState.isCameraOpen) {
                CameraScreen(
                    onResult = { captured ->
                        sheetState.isCameraOpen = false
                        if (!captured.isVideo) {
                            sheetState.capturedMediaList.add(0, com.anongram.app.features.chats.attach.tabs.gallery.GalleryMedia(
                                uri = captured.uri, isVideo = false, durationMs = 0L, dateAdded = System.currentTimeMillis()
                            ))
                            onPickUri(captured.uri)
                        }
                    },
                    onClose = { sheetState.isCameraOpen = false },
                    modifier = Modifier
                        .fillMaxSize()
                        .zIndex(20f)
                )
            }

            // The GalleryTab stays composed under this modal. Its remembered album, lazy-grid
            // scroll and source tile bounds therefore survive the entire edit/cancel round trip.
            val showingUri = visiblePreviewUri
            if (showingUri != null && previewContent != null) {
                val origin = sheetState.galleryTileBounds[showingUri.toString()]
                GalleryPhotoPreviewTransition(
                    uri = showingUri, origin = origin, root = sheetBounds,
                    progress = progress.value, content = previewContent,
                    modifier = Modifier.zIndex(100f)
                )
            } else if (busy) {
                Box(
                    Modifier.fillMaxSize().zIndex(90f).background(scheme.overlayScrim)
                        .clickable(indication = null, interactionSource = remember { MutableInteractionSource() }) {},
                    contentAlignment = Alignment.Center
                ) {
                    androidx.compose.material3.CircularProgressIndicator(color = scheme.accent)
                }
            }
        }
    }
}

/** Zoom the selected photograph from/to its actual measured gallery tile, not a guessed screen corner. */
@Composable
private fun GalleryPhotoPreviewTransition(
    uri: Uri,
    origin: Rect?,
    root: Rect,
    progress: Float,
    content: @Composable () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    var bitmap by remember(uri) { mutableStateOf(getCachedGalleryBitmap(uri)?.asImageBitmap()) }
    LaunchedEffect(uri) {
        if (bitmap == null) bitmap = withContext(Dispatchers.IO) { loadMediaThumbnail(context, uri)?.asImageBitmap() }
    }
    val photoBounds = galleryPhotoMorphBounds(origin, root, progress)
    val canMorph = photoBounds != null && bitmap != null
    val transitionRunning = progress < 1f
    Box(modifier.fillMaxSize().clipToBounds().pointerInput(transitionRunning) {
        // Block clicks to the underlying sheet and don't interact with fading controls.
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (transitionRunning) event.changes.forEach { it.consume() }
            }
        }
    }) {
        Box(Modifier.fillMaxSize().graphicsLayer {
            alpha = if (canMorph) ((progress - .60f) / .40f).coerceIn(0f, 1f) else progress
        }) { content() }
        if (photoBounds != null && transitionRunning) {
            val image = bitmap
            if (image != null) {
                val p = progress.coerceIn(0f, 1f)
                Image(
                    bitmap = image, contentDescription = null, contentScale = ContentScale.Crop,
                    modifier = Modifier.offset { IntOffset(photoBounds.left.roundToInt(), photoBounds.top.roundToInt()) }
                        .requiredSize(with(density) { photoBounds.width.toDp() }, with(density) { photoBounds.height.toDp() })
                        .graphicsLayer { alpha = ((1f - p) / .25f).coerceIn(0f, 1f) }
                )
            }
        }
    }
}


// Convert root coordinates to picker-local coordinates, accounting for the sheet translation.
// No target for external chooser URIs or tiles that no longer intersect the picker.
internal fun galleryPhotoMorphBounds(origin: Rect?, root: Rect, progress: Float): Rect? {
    val tile = origin?.takeIf {
        it.width > 1f && it.height > 1f && root.width > 1f && root.height > 1f &&
            it.left < root.right && it.right > root.left && it.top < root.bottom && it.bottom > root.top
    } ?: return null
    val p = progress.coerceIn(0f, 1f)
    val left = (tile.left - root.left) * (1f - p)
    val top = (tile.top - root.top) * (1f - p)
    return Rect(left, top, left + tile.width + (root.width - tile.width) * p,
        top + tile.height + (root.height - tile.height) * p)
}
