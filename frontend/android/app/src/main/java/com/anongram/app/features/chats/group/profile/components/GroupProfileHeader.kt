package com.anongram.app.features.chats.group.profile.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.AddAPhoto
import androidx.compose.material.icons.outlined.AddToHomeScreen
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.safeNavigationBarPadding
import com.anongram.app.core.ui.safeStatusBarPadding
import com.anongram.app.features.chats.group.i18n.GroupI18n
import com.anongram.app.features.profile.avatar.ProfileAvatar
import com.anongram.app.features.profile.avatar.ProfileAvatarView
import com.anongram.app.features.settings.animations.data.AnimationsSettingsStore
import com.anongram.app.features.settings.common.ui.settingsGlassPill
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.launch

/**
 * 3-стадийная шапка профиля группы с поддержкой нескольких аватаров:
 * - Стадия 0 (круглая): 96dp аватар + имя + «N участников» + кнопки `←` и `✏️ | ⋮`
 * - Стадия 1 (Hero 380dp): полноширинный `HorizontalPager` всех аватаров группы + полоски сверху
 * - Стадия 2 (Stage 3 Fullscreen): отдельный полноэкранный просмотр с зумом, чистым режимом по тапу,
 *   счётчиком «1 из N» по центру и лентой миниатюр снизу.
 */
@Composable
fun GroupProfileHeader(
    title: String,
    membersCountText: String,
    avatars: List<ProfileAvatar>,
    isHeroExpanded: Boolean,
    expandProgress: Float = 0f,
    canEditGroupInfo: Boolean = true,
    canInviteLinks: Boolean = true,
    canViewRecentActions: Boolean = false,
    isOwner: Boolean = false,
    profileColorIndex: Int = -1,
    hazeState: HazeState,
    onToggleHero: () -> Unit,
    onOpenFullscreen: (Int) -> Unit,
    onBack: () -> Unit,
    onEditClick: () -> Unit,
    onAddAvatarClick: () -> Unit,
    onOpenInviteLinks: () -> Unit,
    onOpenRecentActions: () -> Unit = {},
    onOpenRosterVerification: (() -> Unit)? = null,
    onOpenGreeting: (() -> Unit)? = null,
    onOpenAdmins: (() -> Unit)? = null,
    onOpenMembers: (() -> Unit)? = null,
    onOpenBannedMembers: (() -> Unit)? = null,
    onOpenQrCode: (() -> Unit)? = null,
    onLeaveClick: () -> Unit,
    modifier: Modifier = Modifier,
    onCreateShortcut: (() -> Unit)? = null
) {
    val scheme = LocalAnonGramScheme.current
    val strings = GroupI18n.current
    val animState by AnimationsSettingsStore.state.collectAsState()
    val glassBlurEnabled = animState.glassBlurEnabled
    var overflowExpanded by remember { mutableStateOf(false) }

    val hasPhotos = avatars.isNotEmpty()
    val heroActive = isHeroExpanded && hasPhotos
    val pullExtraDp = if (hasPhotos) (expandProgress.coerceIn(0f, 1.2f) * 140f).dp else 0.dp
    val baseHeight by animateDpAsState(
        targetValue = if (heroActive) 380.dp else 300.dp,
        animationSpec = tween(240),
        label = "group_header_height"
    )
    val headerHeight = baseHeight + pullExtraDp

    val profileColors = com.anongram.app.core.theme.GroupProfilePalette.colors(profileColorIndex)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(headerHeight)
    ) {
        if (!heroActive) {
            GroupProfileBackdrop(profileColorIndex, Modifier.fillMaxSize())
        }
        if (heroActive) {
            val pagerState = rememberPagerState(pageCount = { avatars.size })
            HorizontalPager(
                state = pagerState,
                modifier = Modifier
                    .fillMaxSize()
                    .clickable { onOpenFullscreen(pagerState.currentPage) }
            ) { page ->
                ProfileAvatarView(
                    avatar = avatars[page],
                    displayName = title,
                    modifier = Modifier.fillMaxSize()
                )
            }

            // Верхний сегментированный индикатор если аватаров > 1
            if (avatars.size > 1) {
                Row(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .safeStatusBarPadding()
                        .padding(horizontal = 14.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    repeat(avatars.size) { i ->
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(2.5.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(
                                    if (i == pagerState.currentPage) scheme.textPrimary
                                    else scheme.textPrimary.copy(alpha = 0.35f)
                                )
                        )
                    }
                }
            }

            // Нижний градиент с названием и счётчиком участников (поднят выше, чтобы под ним помещались кнопки Чат/Звук/Покинуть)
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(170.dp)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                Color.Transparent,
                                scheme.background.copy(alpha = 0.88f)
                            )
                        )
                    )
            )
            Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 18.dp, end = 18.dp, bottom = 84.dp)
            ) {
                Text(
                    text = title,
                    color = scheme.textPrimary,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = membersCountText,
                    color = scheme.textSecondary,
                    fontSize = 14.sp
                )
            }
        } else {
            // Обычный режим: круглый аватар по центру + имя + N участников
            val avatarSize = (94f + if (hasPhotos) expandProgress.coerceIn(0f, 1f) * 44f else 0f).dp
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .safeStatusBarPadding()
                    .padding(top = 18.dp, bottom = 76.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(avatarSize)
                        .then(if (profileColors != null) Modifier
                            .border(2.dp, Brush.linearGradient(listOf(profileColors.first, profileColors.second)), CircleShape)
                            .padding(4.dp) else Modifier)
                        .clip(CircleShape)
                        .background(scheme.accent)
                        .clickable(enabled = hasPhotos || canEditGroupInfo) {
                            if (hasPhotos) onToggleHero() else if (canEditGroupInfo) onAddAvatarClick()
                        },
                    contentAlignment = Alignment.Center
                ) {
                    ProfileAvatarView(
                        avatar = avatars.firstOrNull() ?: ProfileAvatar.None,
                        displayName = title,
                        modifier = Modifier.fillMaxSize()
                    )
                }

                Spacer(Modifier.height(12.dp))

                Text(
                    text = title,
                    color = scheme.textPrimary,
                    fontSize = 21.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 32.dp)
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = membersCountText,
                    color = scheme.textSecondary,
                    fontSize = 13.sp
                )
            }
        }

        // Верхняя панель управления поверх шапки: `←` слева, `✏️ | ⋮` справа
        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .safeStatusBarPadding()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .settingsGlassPill(hazeState, CircleShape, glassBlurEnabled)
                    .clickable(onClick = onBack),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = strings.back,
                    tint = scheme.textPrimary,
                    modifier = Modifier.size(20.dp)
                )
            }

            Box {
                Row(
                    modifier = Modifier
                        .height(40.dp)
                        .settingsGlassPill(hazeState, RoundedCornerShape(20.dp), glassBlurEnabled)
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (canEditGroupInfo) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .clickable(onClick = onEditClick),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Edit,
                                contentDescription = strings.editTitle,
                                tint = scheme.textPrimary,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .clickable { overflowExpanded = true },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.MoreVert,
                            contentDescription = null,
                            tint = scheme.textPrimary,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }

                DropdownMenu(
                    expanded = overflowExpanded,
                    onDismissRequest = { overflowExpanded = false },
                    containerColor = scheme.card,
                    shape = RoundedCornerShape(16.dp)
                ) {
                    if (canEditGroupInfo) {
                        DropdownMenuItem(
                            text = { Text(strings.selectPhoto, color = scheme.textPrimary) },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Outlined.AddAPhoto,
                                    contentDescription = null,
                                    tint = scheme.textPrimary,
                                    modifier = Modifier.size(19.dp)
                                )
                            },
                            onClick = {
                                overflowExpanded = false
                                onAddAvatarClick()
                            }
                        )
                    }
                    if (onOpenMembers != null) {
                        DropdownMenuItem(
                            text = { Text(strings.members, color = scheme.textPrimary) },
                            onClick = { overflowExpanded = false; onOpenMembers() }
                        )
                    }
                    if (onOpenAdmins != null) {
                        DropdownMenuItem(
                            text = { Text(strings.administrators, color = scheme.textPrimary) },
                            onClick = { overflowExpanded = false; onOpenAdmins() }
                        )
                    }
                    if (onOpenBannedMembers != null) {
                        DropdownMenuItem(
                            text = { Text(strings.groupBannedMembers, color = scheme.textPrimary) },
                            onClick = { overflowExpanded = false; onOpenBannedMembers() }
                        )
                    }
                    if (onOpenGreeting != null) {
                        DropdownMenuItem(
                            text = { Text(strings.greeting, color = scheme.textPrimary) },
                            onClick = {
                                overflowExpanded = false
                                onOpenGreeting()
                            }
                        )
                    }
                    if (canViewRecentActions) {
                        DropdownMenuItem(
                            text = { Text(strings.recentActions, color = scheme.textPrimary) },
                            onClick = {
                                overflowExpanded = false
                                onOpenRecentActions()
                            }
                        )
                    }
                    if (onOpenRosterVerification != null) {
                        DropdownMenuItem(
                            text = { Text(strings.rosterVerification, color = scheme.textPrimary) },
                            onClick = { overflowExpanded = false; onOpenRosterVerification() }
                        )
                    }
                    if (canInviteLinks) {
                        DropdownMenuItem(
                            text = { Text(strings.inviteLinks, color = scheme.textPrimary) },
                            onClick = {
                                overflowExpanded = false
                                onOpenInviteLinks()
                            }
                        )
                    }
                    if (onOpenQrCode != null) {
                        DropdownMenuItem(
                            text = { Text(strings.qrCodeTitle, color = scheme.textPrimary) },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Outlined.QrCode2,
                                    contentDescription = null,
                                    tint = scheme.textPrimary,
                                    modifier = Modifier.size(19.dp)
                                )
                            },
                            onClick = {
                                overflowExpanded = false
                                onOpenQrCode()
                            }
                        )
                    }
                    if (onCreateShortcut != null) {
                        DropdownMenuItem(
                            text = { Text(com.anongram.app.features.chats.shortcuts.i18n.ShortcutI18n.current.create, color = scheme.textPrimary) },
                            leadingIcon = { Icon(Icons.Outlined.AddToHomeScreen, null, tint = scheme.textPrimary) },
                            onClick = { overflowExpanded = false; onCreateShortcut() }
                        )
                    }
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = if (isOwner) strings.deleteAndLeaveGroup else strings.leaveGroupOnly,
                                color = MaterialTheme.colorScheme.error
                            )
                        },
                        onClick = {
                            overflowExpanded = false
                            onLeaveClick()
                        }
                    )
                }
            }
        }
    }
}

/**
 * Полноэкранный просмотрщик мульти-аватаров группы (Стадия 3):
 * зум щипком/двойным тапом, чистый режим по тапу, «1 из N» по центру,
 * лента миниатюр снизу, назначение главного и удаление фото.
 */
@Composable
fun GroupAvatarFullscreenViewer(
    title: String,
    avatars: List<ProfileAvatar>,
    initialIndex: Int,
    onSetPrimary: (Int) -> Unit,
    onDeleteAt: (Int) -> Unit,
    onAddAvatar: () -> Unit,
    onClose: () -> Unit
) {
    if (avatars.isEmpty()) {
        onClose()
        return
    }
    val scheme = LocalAnonGramScheme.current
    val strings = GroupI18n.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val pagerState = rememberPagerState(
        initialPage = initialIndex.coerceIn(0, avatars.lastIndex),
        pageCount = { avatars.size }
    )
    var showChrome by remember { mutableStateOf(true) }
    var activePageScale by remember { mutableFloatStateOf(1f) }
    var menuExpanded by remember { mutableStateOf(false) }

    val dragY = remember { Animatable(0f) }
    val dismissThresholdPx = with(density) { 130.dp.toPx() }
    val bgAlpha = (1f - kotlin.math.abs(dragY.value) / (dismissThresholdPx * 3.5f)).coerceIn(0.15f, 1f)
    val contentScale = (1f - kotlin.math.abs(dragY.value) / (dismissThresholdPx * 7f)).coerceIn(0.84f, 1f)

    androidx.compose.runtime.LaunchedEffect(pagerState.currentPage) {
        activePageScale = 1f
    }

    fun dismissSmoothly() {
        scope.launch {
            val targetY = if (dragY.value >= 0f) dismissThresholdPx * 3.5f else -dismissThresholdPx * 3.5f
            dragY.animateTo(targetY, tween(170, easing = FastOutSlowInEasing))
            onClose()
        }
    }

    BackHandler(onBack = onClose)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = bgAlpha))
    ) {
        HorizontalPager(
            state = pagerState,
            userScrollEnabled = activePageScale <= 1.05f,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    translationY = dragY.value
                    scaleX = contentScale
                    scaleY = contentScale
                }
                .draggable(
                    orientation = Orientation.Vertical,
                    enabled = activePageScale <= 1.05f,
                    state = rememberDraggableState { delta ->
                        scope.launch { dragY.snapTo(dragY.value + delta) }
                    },
                    onDragStopped = { velocity ->
                        scope.launch {
                            if (kotlin.math.abs(dragY.value) > dismissThresholdPx || kotlin.math.abs(velocity) > 1100f) {
                                dismissSmoothly()
                            } else {
                                dragY.animateTo(0f, spring(dampingRatio = 0.85f, stiffness = 340f))
                            }
                        }
                    }
                )
        ) { page ->
            var scale by remember(page, pagerState.currentPage) { mutableFloatStateOf(1f) }
            var offsetX by remember(page, pagerState.currentPage) { mutableFloatStateOf(0f) }
            var offsetY by remember(page, pagerState.currentPage) { mutableFloatStateOf(0f) }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(page) {
                        detectTapGestures(
                            onTap = { showChrome = !showChrome },
                            onDoubleTap = {
                                if (scale > 1.05f) {
                                    scale = 1f
                                    offsetX = 0f
                                    offsetY = 0f
                                } else {
                                    scale = 2.4f
                                }
                                if (page == pagerState.currentPage) activePageScale = scale
                            }
                        )
                    }
                    .pointerInput(page) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            do {
                                val event = awaitPointerEvent()
                                val pointerCount = event.changes.count { it.pressed }
                                if (pointerCount >= 2 || scale > 1.05f) {
                                    val zoomChange = event.calculateZoom()
                                    val panChange = event.calculatePan()
                                    val nextScale = (scale * zoomChange).coerceIn(1f, 4f)
                                    scale = nextScale
                                    if (page == pagerState.currentPage) activePageScale = nextScale
                                    if (nextScale > 1.05f) {
                                        val maxX = (size.width * (nextScale - 1f)) / 2f
                                        val maxY = (size.height * (nextScale - 1f)) / 2f
                                        offsetX = (offsetX + panChange.x).coerceIn(-maxX, maxX)
                                        offsetY = (offsetY + panChange.y).coerceIn(-maxY, maxY)
                                        event.changes.forEach { if (it.positionChanged()) it.consume() }
                                    } else {
                                        offsetX = 0f
                                        offsetY = 0f
                                    }
                                }
                            } while (event.changes.any { it.pressed })
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                ProfileAvatarView(
                    avatar = avatars[page],
                    displayName = title,
                    fitInside = true,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                            translationX = offsetX
                            translationY = offsetY
                        }
                )
            }
        }

        // Верхняя панель HUD
        AnimatedVisibility(
            visible = showChrome,
            enter = fadeIn(tween(150)),
            exit = fadeOut(tween(150)),
            modifier = Modifier.align(Alignment.TopCenter)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(scheme.background.copy(alpha = 0.72f))
                    .safeStatusBarPadding()
                    .padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(scheme.card.copy(alpha = 0.7f))
                        .clickable(onClick = onClose),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = strings.back,
                        tint = scheme.textPrimary,
                        modifier = Modifier.size(20.dp)
                    )
                }

                Text(
                    text = String.format(strings.photoCounterOf, pagerState.currentPage + 1, avatars.size),
                    color = scheme.textPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.align(Alignment.Center)
                )

                Box(modifier = Modifier.align(Alignment.CenterEnd)) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(scheme.card.copy(alpha = 0.7f))
                            .clickable { menuExpanded = true },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.MoreVert,
                            contentDescription = null,
                            tint = scheme.textPrimary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                        containerColor = scheme.card,
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        DropdownMenuItem(
                            text = { Text(strings.selectPhoto, color = scheme.textPrimary) },
                            leadingIcon = { Icon(Icons.Outlined.AddAPhoto, null, tint = scheme.textPrimary) },
                            onClick = {
                                menuExpanded = false
                                onAddAvatar()
                            }
                        )
                        if (pagerState.currentPage != 0) {
                            DropdownMenuItem(
                                text = { Text(strings.save, color = scheme.textPrimary) },
                                leadingIcon = { Icon(Icons.Outlined.CheckCircle, null, tint = scheme.accent) },
                                onClick = {
                                    menuExpanded = false
                                    onSetPrimary(pagerState.currentPage)
                                    scope.launch { pagerState.animateScrollToPage(0) }
                                }
                            )
                        }
                        DropdownMenuItem(
                            text = { Text(strings.removeFromGroup, color = MaterialTheme.colorScheme.error) },
                            leadingIcon = { Icon(Icons.Outlined.DeleteOutline, null, tint = MaterialTheme.colorScheme.error) },
                            onClick = {
                                menuExpanded = false
                                val idx = pagerState.currentPage
                                onDeleteAt(idx)
                                if (avatars.size <= 1) onClose()
                            }
                        )
                    }
                }
            }
        }

        // Нижняя лента миниатюр если аватаров > 1
        AnimatedVisibility(
            visible = showChrome && avatars.size > 1,
            enter = fadeIn(tween(150)),
            exit = fadeOut(tween(150)),
            modifier = Modifier.align(Alignment.BottomCenter)
        ) {
            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(scheme.background.copy(alpha = 0.72f))
                    .safeNavigationBarPadding()
                    .padding(vertical = 12.dp),
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)
            ) {
                itemsIndexed(avatars) { idx, av ->
                    val isCurrent = idx == pagerState.currentPage
                    Box(
                        modifier = Modifier
                            .size(52.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .border(
                                width = if (isCurrent) 2.dp else 0.6.dp,
                                color = if (isCurrent) scheme.accent else scheme.divider,
                                shape = RoundedCornerShape(10.dp)
                            )
                            .clickable {
                                scope.launch { pagerState.animateScrollToPage(idx) }
                            }
                    ) {
                        ProfileAvatarView(
                            avatar = av,
                            displayName = title,
                            modifier = Modifier.size(52.dp)
                        )
                    }
                }
            }
        }
    }
}
