package com.anongram.app.features.chats.user_profile.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.ui.input.pointer.pointerInput
import kotlin.math.abs
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Redo
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.Icon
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.AnonGramGlassHeaderBackdrop
import com.anongram.app.core.ui.safeStatusBarPadding
import com.anongram.app.features.chats.common.IChatSession
import com.anongram.app.features.chats.user_profile.i18n.UserProfileStrings
import dev.chrisbanes.haze.HazeProgressive
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.launch

@Composable
internal fun UserProfileTopOverlayBar(
    session: IChatSession,
    hazeState: HazeState,
    isCollapsed: Boolean,
    collapsedSubtitle: String,
    selectionCount: Int,
    strings: UserProfileStrings,
    onBack: () -> Unit,
    onClearSelection: () -> Unit,
    onShowInChat: () -> Unit,
    onForwardSelected: () -> Unit,
    onDeleteSelected: () -> Unit,
    overflowMenu: @Composable () -> Unit,
    onOpenOverflow: () -> Unit,
    modifier: Modifier = Modifier
) {
    val scheme = LocalAnonGramScheme.current
    val deletedIds by com.anongram.app.features.chats.direct.DeletedAccountsStore.deletedIds.collectAsState()
    val peerStates by com.anongram.app.features.chats.direct.PeerPresenceStore.peerStates.collectAsState()
    val contacts by com.anongram.app.features.contacts.data.InMemoryContactRepository.contactsFlow.collectAsState()
    val remotePeer = com.anongram.app.features.chats.direct.PeerPresenceStore.getPeerState(
        rawPeerId = session.id,
        fallbackFingerprint = session.fingerprint,
        snapshot = peerStates
    )
    val savedContact = contacts.firstOrNull { c ->
        com.anongram.app.features.chats.direct.PeerPresenceStore.matchesPeer(c.publicIdHex.ifBlank { c.id }, session.id) ||
            (session.fingerprint.isNotBlank() &&
                com.anongram.app.features.chats.direct.PeerPresenceStore.matchesPeer(c.publicIdHex.ifBlank { c.fingerprint }, session.fingerprint))
    }
    val isPeerDeleted = com.anongram.app.features.chats.direct.DeletedAccountsStore.normalize(session.id) in deletedIds ||
        com.anongram.app.features.chats.direct.DeletedAccountsStore.normalize(session.fingerprint) in deletedIds ||
        (remotePeer.publicId.isNotBlank() && remotePeer.publicId in deletedIds)
    val liveTitle = when {
        isPeerDeleted -> com.anongram.app.features.chats.direct.DeletedAccountI18n.deletedAccountLabel
        remotePeer.isBlockedByPeer && savedContact == null -> session.fingerprint.ifBlank { session.id.removePrefix("dm_") }
        savedContact != null && savedContact.name.isNotBlank() -> savedContact.name
        remotePeer.displayName.isNotBlank() -> remotePeer.displayName
        remotePeer.handle.isNotBlank() -> remotePeer.handle.removePrefix("@")
        else -> session.title
    }
    val collapseAlpha by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (isCollapsed || selectionCount > 0) 1f else 0f,
        animationSpec = androidx.compose.animation.core.tween(durationMillis = 200),
        label = "profileHeaderCollapse"
    )

    Box(modifier = modifier.fillMaxWidth()) {
        if (collapseAlpha > 0.05f) {
            AnonGramGlassHeaderBackdrop(
                hazeState = hazeState,
                glassBlurEnabled = true,
                scrollFraction = collapseAlpha,
                modifier = Modifier.matchParentSize()
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .safeStatusBarPadding()
                .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        if (selectionCount > 0) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                CircleHeaderButton(
                    hazeState = hazeState,
                    onClick = onClearSelection,
                    content = {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = strings.back,
                            tint = scheme.textPrimary,
                            modifier = Modifier.size(21.dp)
                        )
                    }
                )
                Text(
                    text = selectionCount.toString(),
                    color = scheme.textPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(22.dp))
                    .hazeEffect(
                        state = hazeState,
                        style = HazeStyle(
                            backgroundColor = scheme.card.copy(alpha = 0.52f),
                            tint = HazeTint(color = scheme.surface.copy(alpha = 0.48f)),
                            blurRadius = 20.dp,
                            noiseFactor = 0.02f
                        )
                    )
                    .border(0.6.dp, scheme.islandBorder, RoundedCornerShape(22.dp))
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (selectionCount == 1) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .clickable(onClick = onShowInChat),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Visibility,
                            contentDescription = strings.showInChat,
                            tint = scheme.textPrimary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onForwardSelected),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.Redo,
                        contentDescription = strings.forward,
                        tint = scheme.textPrimary,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onDeleteSelected),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Outlined.DeleteOutline,
                        contentDescription = strings.delete,
                        tint = scheme.textPrimary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        } else {
            CircleHeaderButton(
                hazeState = hazeState,
                onClick = onBack,
                content = {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = strings.back,
                        tint = scheme.textPrimary,
                        modifier = Modifier.size(21.dp)
                    )
                }
            )

            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                if (collapseAlpha > 0.02f) {
                    Text(
                        text = liveTitle,
                        color = scheme.textPrimary.copy(alpha = collapseAlpha),
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (collapsedSubtitle.isNotBlank()) {
                        Text(
                            text = collapsedSubtitle,
                            color = scheme.textSecondary.copy(alpha = collapseAlpha),
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            Box {
                CircleHeaderButton(
                    hazeState = hazeState,
                    onClick = onOpenOverflow,
                    content = {
                        Icon(
                            imageVector = Icons.Outlined.MoreVert,
                            contentDescription = strings.moreOptions,
                            tint = scheme.textPrimary,
                            modifier = Modifier.size(21.dp)
                        )
                    }
                )
                overflowMenu()
            }
        }
        }
    }
}

@Composable
internal fun UserProfileHeroHeader(
    session: IChatSession,
    isExpandedHero: Boolean,
    strings: UserProfileStrings,
    onToggleExpand: () -> Unit,
    expandProgress: Float = if (isExpandedHero) 1f else 0f,
    currentAvatarIndex: Int = 0,
    onSelectAvatarIndex: (Int) -> Unit = {},
    onOpenFullscreen: () -> Unit = onToggleExpand,
    overlayActions: (@Composable (HazeState) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val scheme = LocalAnonGramScheme.current
    val deletedIds by com.anongram.app.features.chats.direct.DeletedAccountsStore.deletedIds.collectAsState()
    val peerStates by com.anongram.app.features.chats.direct.PeerPresenceStore.peerStates.collectAsState()
    val contacts by com.anongram.app.features.contacts.data.InMemoryContactRepository.contactsFlow.collectAsState()
    val appLang by com.anongram.app.core.i18n.LanguageSettingsStore.language.collectAsState()
    val isRu = appLang == com.anongram.app.core.i18n.AppLanguage.RU

    val remotePeer = com.anongram.app.features.chats.direct.PeerPresenceStore.getPeerState(
        rawPeerId = session.id,
        fallbackFingerprint = session.fingerprint,
        snapshot = peerStates
    )
    val savedContact = contacts.firstOrNull { c ->
        com.anongram.app.features.chats.direct.PeerPresenceStore.matchesPeer(c.publicIdHex.ifBlank { c.id }, session.id) ||
            (session.fingerprint.isNotBlank() &&
                com.anongram.app.features.chats.direct.PeerPresenceStore.matchesPeer(c.publicIdHex.ifBlank { c.fingerprint }, session.fingerprint))
    }
    val isPeerDeleted = com.anongram.app.features.chats.direct.DeletedAccountsStore.normalize(session.id) in deletedIds ||
        com.anongram.app.features.chats.direct.DeletedAccountsStore.normalize(session.fingerprint) in deletedIds ||
        (remotePeer.publicId.isNotBlank() && remotePeer.publicId in deletedIds)
    val liveTitle = when {
        isPeerDeleted -> com.anongram.app.features.chats.direct.DeletedAccountI18n.deletedAccountLabel
        remotePeer.isBlockedByPeer && savedContact == null -> session.fingerprint.ifBlank { session.id.removePrefix("dm_") }
        savedContact != null && savedContact.name.isNotBlank() -> savedContact.name
        remotePeer.displayName.isNotBlank() -> remotePeer.displayName
        remotePeer.handle.isNotBlank() -> remotePeer.handle.removePrefix("@")
        else -> session.title
    }
    val devState by com.anongram.app.features.settings.dev.data.DevModeStore.state.collectAsState()
    val deviceNetOnline by com.anongram.app.features.transfer.MultiDeviceChatSyncManager.deviceNetworkOnlineFlow.collectAsState()
    val wsHealthy by com.anongram.app.features.transfer.MultiDeviceChatSyncManager.wsHealthyFlow.collectAsState()
    val isLocalOnline = (!devState.enabled || devState.networkEnabled) && deviceNetOnline && wsHealthy
    val liveOnline = if (isPeerDeleted || !isLocalOnline) false else if (remotePeer.hasServerPresence) {
        !remotePeer.peerHidesLastSeen && remotePeer.isOnline
    } else session.isOnline
    val initials = (session.avatarMonogram ?: liveTitle.take(2)).uppercase()
    val statusText = com.anongram.app.features.chats.direct.PeerPresenceStore.formatStatusLine(
        rawPeerId = session.id,
        isOnlineFallback = session.isOnline,
        lastMessageEpochMs = session.lastMessageEpochMs,
        isPeerInContacts = savedContact != null,
        snapshot = peerStates,
        fallbackFingerprint = session.fingerprint,
        isRu = isRu,
        isDeleted = isPeerDeleted,
        isLocalOnline = isLocalOnline
    )
    val avatarResIds = if (isPeerDeleted || remotePeer.peerHidesAvatar) emptyList() else session.avatarResIds
    val primaryAvatar = if (isPeerDeleted || remotePeer.peerHidesAvatar) null else (avatarResIds.firstOrNull() ?: session.avatarResId)
    val peerAvatarUri = when {
        isPeerDeleted || remotePeer.peerHidesAvatar -> null
        remotePeer.avatarSpec.isNotBlank() -> remotePeer.avatarSpec
        remotePeer.publicId.isNotBlank() -> null
        else -> session.avatarUri?.takeIf { it.isNotBlank() }
    }
    val canExpandHero = !isPeerDeleted && (primaryAvatar != null || peerAvatarUri != null)
    val effectiveExpanded = canExpandHero && isExpandedHero
    val peerAppearancesMap by com.anongram.app.features.profile.appearance.ProfileAppearanceStore.peerAppearances.collectAsState()
    val peerAppearance = if (isPeerDeleted) {
        com.anongram.app.features.profile.appearance.ProfileAppearanceState()
    } else {
        remember(session.id, session.fingerprint, peerAppearancesMap) {
            val cleanPid = session.id.removePrefix("dm_").lowercase()
            val fpPid = session.fingerprint.removePrefix("0x").lowercase()
            peerAppearancesMap[session.id]
                ?: peerAppearancesMap[cleanPid]
                ?: peerAppearancesMap["dm_$cleanPid"]
                ?: peerAppearancesMap[fpPid]
                ?: com.anongram.app.features.profile.appearance.ProfileAppearanceStore.appearanceForPeer(session.id)
        }
    }
    val expandFraction by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (effectiveExpanded) 1f else 0f,
        animationSpec = androidx.compose.animation.core.tween(
            durationMillis = 380,
            easing = androidx.compose.animation.core.FastOutSlowInEasing
        ),
        label = "peerHeroExpandFraction"
    )
    val stage1Pull = if (!effectiveExpanded) expandProgress.coerceIn(0f, 1f) else 0f
    val stage1PullDp = (stage1Pull * 44f).dp
    val target60Dp = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp.dp * 0.60f
    val extraStage2Dp = (target60Dp - 410.dp).coerceAtLeast(72.dp)
    val stage2PullDp = if (effectiveExpanded) (expandProgress.coerceIn(0f, 1f) * extraStage2Dp.value).dp else 0.dp
    val collapsedBaseHeight = if (overlayActions != null) 340.dp else 260.dp
    val totalHeroHeight = androidx.compose.ui.unit.lerp(collapsedBaseHeight, 410.dp, expandFraction) + stage1PullDp + stage2PullDp

    val coverHaze = remember { HazeState() }
    val heroHaze = remember { HazeState() }
    val safeIndex = currentAvatarIndex.coerceIn(0, (avatarResIds.size - 1).coerceAtLeast(0))
    val displayedAvatar = if (primaryAvatar != null) avatarResIds.getOrElse(safeIndex) { primaryAvatar } else null

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        androidx.compose.foundation.layout.BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(totalHeroHeight)
        ) {
            if (expandFraction < 0.99f) {
                com.anongram.app.features.profile.appearance.ProfileCoverBackdrop(
                    appearance = peerAppearance,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = 1f - expandFraction }
                        .hazeSource(state = coverHaze)
                )
            }

            val circleSize = 104.dp * (1f + stage1Pull * 0.40f)
            val avatarW = androidx.compose.ui.unit.lerp(circleSize, maxWidth, expandFraction)
            val avatarH = androidx.compose.ui.unit.lerp(circleSize, totalHeroHeight, expandFraction)
            val avatarCorner = androidx.compose.ui.unit.lerp(circleSize / 2f, 0.dp, expandFraction)
            val avatarTopOffset = androidx.compose.ui.unit.lerp(82.dp, 0.dp, expandFraction)

            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = avatarTopOffset)
                    .size(width = avatarW, height = avatarH)
                    .clip(RoundedCornerShape(avatarCorner))
                    .background(
                        Brush.linearGradient(
                            colors = listOf(scheme.accent, scheme.accent.copy(alpha = 0.72f))
                        )
                    )
                    .hazeSource(state = heroHaze)
                    .pointerInput(canExpandHero, expandFraction, avatarResIds.size, safeIndex) {
                        detectTapGestures { offset ->
                            if (!canExpandHero) return@detectTapGestures
                            if (expandFraction < 0.25f) {
                                onToggleExpand()
                            } else if (avatarResIds.size > 1) {
                                when {
                                    offset.x < size.width * 0.30f -> {
                                        onSelectAvatarIndex((safeIndex - 1 + avatarResIds.size) % avatarResIds.size)
                                    }
                                    offset.x > size.width * 0.70f -> {
                                        onSelectAvatarIndex((safeIndex + 1) % avatarResIds.size)
                                    }
                                    else -> onOpenFullscreen()
                                }
                            } else {
                                onOpenFullscreen()
                            }
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                if (isPeerDeleted) {
                    com.anongram.app.features.chats.direct.DeletedAccountGhostAvatar(
                        modifier = Modifier.fillMaxSize()
                    )
                } else if (displayedAvatar != null) {
                    androidx.compose.foundation.Image(
                        painter = androidx.compose.ui.res.painterResource(id = displayedAvatar),
                        contentDescription = session.title,
                        contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else if (peerAvatarUri != null) {
                    com.anongram.app.features.profile.avatar.AnonPeerAvatarContent(
                        title = liveTitle,
                        avatarUri = peerAvatarUri,
                        monogram = initials,
                        monogramFontSize = 32.sp,
                        emojiFontSize = if (expandFraction > 0.5f) 84.sp else 46.sp,
                        textColor = scheme.onAccent,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Text(
                        text = initials,
                        color = scheme.onAccent,
                        fontSize = 32.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                if (expandFraction > 0.6f && avatarResIds.size > 1) {
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth()
                            .safeStatusBarPadding()
                            .padding(horizontal = 16.dp, vertical = 4.dp)
                            .graphicsLayer { alpha = ((expandFraction - 0.6f) / 0.4f).coerceIn(0f, 1f) },
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        avatarResIds.forEachIndexed { idx, _ ->
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(2.5.dp)
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(
                                        if (idx == safeIndex) Color.White else Color.White.copy(alpha = 0.35f)
                                    )
                            )
                        }
                    }
                }
            }

            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(bottom = 14.dp),
                horizontalAlignment = if (expandFraction > 0.5f) Alignment.Start else Alignment.CenterHorizontally
            ) {
                val collapsedTitleColor = if (peerAppearance.preset != null) Color.White else scheme.textPrimary
                val titleColor = androidx.compose.ui.graphics.lerp(collapsedTitleColor, Color.White, expandFraction)
                val collapsedStatusColor = when {
                    peerAppearance.preset != null -> Color.White.copy(alpha = 0.78f)
                    liveOnline -> scheme.accent
                    else -> scheme.textSecondary
                }
                val statusColor = androidx.compose.ui.graphics.lerp(
                    collapsedStatusColor,
                    if (liveOnline) scheme.accent else Color.White.copy(alpha = 0.82f),
                    expandFraction
                )

                Column(
                    modifier = Modifier.padding(horizontal = if (expandFraction > 0.5f) 18.dp else 24.dp),
                    horizontalAlignment = if (expandFraction > 0.5f) Alignment.Start else Alignment.CenterHorizontally
                ) {
                    Text(
                        text = liveTitle,
                        color = titleColor,
                        fontSize = androidx.compose.ui.unit.lerp(21.sp, 24.sp, expandFraction),
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(3.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = statusText,
                            color = statusColor,
                            fontSize = 13.5.sp
                        )
                        if (!liveOnline && !isPeerDeleted) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(
                                        if (expandFraction > 0.5f) Color.Black.copy(alpha = 0.35f)
                                        else scheme.card.copy(alpha = 0.80f)
                                    )
                                    .padding(horizontal = 8.dp, vertical = 2.dp)
                            ) {
                                Text(
                                    text = strings.whenQuestion,
                                    color = if (expandFraction > 0.5f) Color.White.copy(alpha = 0.88f) else scheme.textSecondary,
                                    fontSize = 11.5.sp
                                )
                            }
                        }
                    }
                }
                if (overlayActions != null) {
                    Spacer(modifier = Modifier.height(14.dp))
                    overlayActions(if (expandFraction > 0.5f) heroHaze else coverHaze)
                }
            }
        }
        Spacer(modifier = Modifier.height(12.dp))
    }
}

@Composable
private fun CircleHeaderButton(
    hazeState: HazeState,
    onClick: () -> Unit,
    content: @Composable () -> Unit
) {
    val scheme = LocalAnonGramScheme.current
    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(CircleShape)
            .hazeEffect(
                state = hazeState,
                style = HazeStyle(
                    backgroundColor = scheme.card.copy(alpha = 0.45f),
                    tint = HazeTint(color = scheme.surface.copy(alpha = 0.45f)),
                    blurRadius = 18.dp,
                    noiseFactor = 0.02f
                )
            )
            .border(0.6.dp, scheme.islandBorder, CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun UserProfileAvatarFullscreenOverlay(
    avatarResIds: List<Int>,
    title: String,
    strings: UserProfileStrings,
    onClose: () -> Unit,
    initialPage: Int = 0,
    avatarUri: String? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val cleanUri = avatarUri?.takeIf { it.isNotBlank() }
    val pageCount = if (avatarResIds.isNotEmpty()) avatarResIds.size else if (cleanUri != null) 1 else return
    val pagerState = androidx.compose.foundation.pager.rememberPagerState(
        initialPage = initialPage.coerceIn(0, (pageCount - 1).coerceAtLeast(0)),
        pageCount = { pageCount }
    )
    var isMenuOpen by remember { mutableStateOf(false) }
    var isHudVisible by remember { mutableStateOf(true) }
    val dismissOffsetY = remember { Animatable(0f) }
    var activePageScale by remember { mutableFloatStateOf(1f) }
    val dismissProgress = (abs(dismissOffsetY.value) / 560f).coerceIn(0f, 1f)
    val bgAlpha = (1f - dismissProgress * 0.78f).coerceIn(0.2f, 1f)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = bgAlpha))
            .draggable(
                orientation = Orientation.Vertical,
                enabled = activePageScale <= 1.02f,
                state = rememberDraggableState { delta ->
                    scope.launch {
                        dismissOffsetY.snapTo(dismissOffsetY.value + delta)
                    }
                },
                onDragStopped = { velocity ->
                    if (abs(dismissOffsetY.value) > 200f || abs(velocity) > 1100f) {
                        onClose()
                    } else {
                        scope.launch {
                            dismissOffsetY.animateTo(0f, spring())
                        }
                    }
                }
            )
    ) {
        androidx.compose.foundation.pager.HorizontalPager(
            state = pagerState,
            userScrollEnabled = activePageScale <= 1.02f,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    translationY = dismissOffsetY.value
                    val s = 1f - dismissProgress * 0.12f
                    scaleX = s
                    scaleY = s
                }
        ) { pageIdx ->
            var scale by remember(pageIdx) { mutableFloatStateOf(1f) }
            var offsetX by remember(pageIdx) { mutableFloatStateOf(0f) }
            var offsetY by remember(pageIdx) { mutableFloatStateOf(0f) }
            val transformState = rememberTransformableState { zoomChange, panChange, _ ->
                val next = (scale * zoomChange).coerceIn(1f, 4f)
                scale = next
                if (pageIdx == pagerState.currentPage) {
                    activePageScale = next
                }
                if (next > 1.02f) {
                    offsetX = (offsetX + panChange.x).coerceIn(-600f * next, 600f * next)
                    offsetY = (offsetY + panChange.y).coerceIn(-600f * next, 600f * next)
                } else {
                    offsetX = 0f
                    offsetY = 0f
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(pageIdx, pageCount, scale) {
                        detectTapGestures(
                            onDoubleTap = {
                                if (scale > 1.05f) {
                                    scale = 1f
                                    offsetX = 0f
                                    offsetY = 0f
                                } else {
                                    scale = 2.5f
                                }
                                if (pageIdx == pagerState.currentPage) {
                                    activePageScale = scale
                                }
                            },
                            onTap = { offset ->
                                if (pageCount > 1 && scale <= 1.02f) {
                                    when {
                                        offset.x < size.width * 0.24f -> {
                                            scope.launch {
                                                pagerState.animateScrollToPage((pageIdx - 1).coerceAtLeast(0))
                                            }
                                        }
                                        offset.x > size.width * 0.76f -> {
                                            scope.launch {
                                                pagerState.animateScrollToPage((pageIdx + 1).coerceAtMost(pageCount - 1))
                                            }
                                        }
                                        else -> isHudVisible = !isHudVisible
                                    }
                                } else {
                                    isHudVisible = !isHudVisible
                                }
                            }
                        )
                    },
                contentAlignment = Alignment.Center
            ) {
                val zoomModifier = Modifier
                    .fillMaxSize()
                    .transformable(
                        state = transformState,
                        canPan = { scale > 1.02f }
                    )
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = offsetX
                        translationY = offsetY
                    }
                if (avatarResIds.isNotEmpty()) {
                    androidx.compose.foundation.Image(
                        painter = androidx.compose.ui.res.painterResource(id = avatarResIds[pageIdx]),
                        contentDescription = title,
                        contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                        modifier = zoomModifier
                    )
                } else if (cleanUri != null) {
                    com.anongram.app.features.profile.avatar.AnonPeerAvatarContent(
                        title = title,
                        avatarUri = cleanUri,
                        monogramFontSize = 64.sp,
                        emojiFontSize = 110.sp,
                        textColor = Color.White,
                        modifier = zoomModifier
                    )
                }
            }
        }

        // Верхняя панель: стрелка назад и имя слева | счётчик строго по центру | 3 точки справа
        androidx.compose.animation.AnimatedVisibility(
            visible = isHudVisible,
            enter = androidx.compose.animation.fadeIn(),
            exit = androidx.compose.animation.fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Black.copy(alpha = 0.65f), Color.Transparent)
                        )
                    )
                    .safeStatusBarPadding()
                    .padding(horizontal = 8.dp, vertical = 10.dp)
            ) {
                Row(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .padding(end = 96.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    androidx.compose.material3.IconButton(onClick = onClose) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = strings.back,
                            tint = Color.White,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                    Text(
                        text = title,
                        color = Color.White,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = 4.dp)
                    )
                }
                if (pageCount > 1) {
                    Text(
                        text = "${pagerState.currentPage + 1} / $pageCount",
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.align(Alignment.Center)
                    )
                }
                Box(modifier = Modifier.align(Alignment.CenterEnd)) {
                    androidx.compose.material3.IconButton(onClick = { isMenuOpen = true }) {
                        Icon(
                            imageVector = Icons.Outlined.MoreVert,
                            contentDescription = strings.moreOptions,
                            tint = Color.White,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                    val scheme = LocalAnonGramScheme.current
                    androidx.compose.material3.DropdownMenu(
                        expanded = isMenuOpen,
                        onDismissRequest = { isMenuOpen = false },
                        modifier = Modifier
                            .background(scheme.card, RoundedCornerShape(16.dp))
                            .border(0.7.dp, scheme.islandBorder, RoundedCornerShape(16.dp))
                    ) {
                        androidx.compose.material3.DropdownMenuItem(
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Outlined.Download,
                                    contentDescription = null,
                                    tint = scheme.textPrimary,
                                    modifier = Modifier.size(20.dp)
                                )
                            },
                            text = { Text(strings.saveToGallery, color = scheme.textPrimary, fontSize = 14.sp) },
                            onClick = {
                                isMenuOpen = false
                                val ok = if (avatarResIds.isNotEmpty()) {
                                    saveDrawableToGallery(context, avatarResIds[pagerState.currentPage], "${title}_${pagerState.currentPage + 1}")
                                } else if (cleanUri != null) {
                                    saveUriAvatarToGallery(context, cleanUri, title)
                                } else false
                                com.anongram.app.core.ui.AnonToastController.show(if (ok) strings.savedToGalleryToast else "Error")
                            }
                        )
                        androidx.compose.material3.DropdownMenuItem(
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Outlined.Share,
                                    contentDescription = null,
                                    tint = scheme.textPrimary,
                                    modifier = Modifier.size(20.dp)
                                )
                            },
                            text = { Text(strings.sharePhoto, color = scheme.textPrimary, fontSize = 14.sp) },
                            onClick = {
                                isMenuOpen = false
                                if (avatarResIds.isNotEmpty()) {
                                    val resId = avatarResIds[pagerState.currentPage]
                                    shareDrawableSystem(context, resId, "${title}_${pagerState.currentPage + 1}")
                                } else if (cleanUri != null) {
                                    shareUriAvatarSystem(context, cleanUri, title)
                                }
                            }
                        )
                    }
                }
            }
        }

        // Нижняя лента миниатюр альбома аватаров
        androidx.compose.animation.AnimatedVisibility(
            visible = isHudVisible && avatarResIds.size > 1,
            enter = androidx.compose.animation.fadeIn(),
            exit = androidx.compose.animation.fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter)
        ) {
            androidx.compose.foundation.lazy.LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.7f))
                        )
                    )
                    .navigationBarsPadding()
                    .padding(vertical = 14.dp, horizontal = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)
            ) {
                items(avatarResIds.size) { idx ->
                    val isCurrent = idx == pagerState.currentPage
                    Box(
                        modifier = Modifier
                            .size(if (isCurrent) 52.dp else 44.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .border(
                                width = if (isCurrent) 2.dp else 0.7.dp,
                                color = if (isCurrent) Color.White else Color.White.copy(alpha = 0.4f),
                                shape = RoundedCornerShape(10.dp)
                            )
                            .clickable {
                                scope.launch { pagerState.animateScrollToPage(idx) }
                            }
                    ) {
                        androidx.compose.foundation.Image(
                            painter = androidx.compose.ui.res.painterResource(id = avatarResIds[idx]),
                            contentDescription = null,
                            contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }
        }
    }
}

private fun saveUriAvatarToGallery(context: android.content.Context, avatarUri: String, name: String): Boolean {
    return runCatching {
        val bmp = com.anongram.app.features.profile.avatar.decodeAvatarBitmap(context, avatarUri) ?: return false
        val values = android.content.ContentValues().apply {
            put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, "AnonGram_${name}.jpg")
            put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, "Pictures/AnonGram")
            }
        }
        val uri = context.contentResolver.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: return false
        context.contentResolver.openOutputStream(uri)?.use { out ->
            bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 95, out)
        }
        true
    }.getOrDefault(false)
}

private fun shareUriAvatarSystem(context: android.content.Context, avatarUri: String, name: String) {
    runCatching {
        val bmp = com.anongram.app.features.profile.avatar.decodeAvatarBitmap(context, avatarUri) ?: return
        val file = java.io.File(context.cacheDir, "share_avatar_${name}.jpg")
        java.io.FileOutputStream(file).use { out ->
            bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 95, out)
        }
        val uri = androidx.core.content.FileProvider.getUriForFile(
            context,
            "${context.packageName}.provider",
            file
        )
        val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
            type = "image/jpeg"
            putExtra(android.content.Intent.EXTRA_STREAM, uri)
            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(
            android.content.Intent.createChooser(intent, name)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}

private fun saveDrawableToGallery(context: android.content.Context, resId: Int, name: String): Boolean {
    return runCatching {
        val bmp = android.graphics.BitmapFactory.decodeResource(context.resources, resId) ?: return false
        val values = android.content.ContentValues().apply {
            put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, "AnonGram_${name}.jpg")
            put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, "Pictures/AnonGram")
            }
        }
        val uri = context.contentResolver.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: return false
        context.contentResolver.openOutputStream(uri)?.use { out ->
            bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 95, out)
        }
        true
    }.getOrDefault(false)
}

private fun shareDrawableSystem(context: android.content.Context, resId: Int, name: String) {
    runCatching {
        val bmp = android.graphics.BitmapFactory.decodeResource(context.resources, resId) ?: return
        val file = java.io.File(context.cacheDir, "share_avatar_${name}.jpg")
        java.io.FileOutputStream(file).use { out ->
            bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 95, out)
        }
        val uri = androidx.core.content.FileProvider.getUriForFile(
            context,
            "${context.packageName}.provider",
            file
        )
        val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
            type = "image/jpeg"
            putExtra(android.content.Intent.EXTRA_STREAM, uri)
            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(
            android.content.Intent.createChooser(intent, name)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}
