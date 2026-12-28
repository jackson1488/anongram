package com.anongram.app.features.chats.user_profile.api

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import com.anongram.app.core.navigation.deferBackSwipeWhile
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.CheckCircleOutline
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.Report
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.anongram.app.core.i18n.AppLanguage
import com.anongram.app.core.i18n.LanguageSettingsStore
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.AnonGramScreenSurface
import com.anongram.app.core.ui.safeNavigationBarPadding
import kotlinx.coroutines.delay
import com.anongram.app.features.chats.common.IChatSession
import com.anongram.app.features.chats.messages.domain.ChatMessage
import com.anongram.app.features.chats.messages.domain.MessageAttachment
import com.anongram.app.features.chats.messages.state.SelfDestruct
import com.anongram.app.features.chats.user_profile.i18n.UserProfileI18n
import com.anongram.app.features.chats.user_profile.model.UserProfileAudioItem
import com.anongram.app.features.chats.user_profile.model.UserProfileBuckets
import com.anongram.app.features.chats.user_profile.model.UserProfileFileItem
import com.anongram.app.features.chats.user_profile.model.UserProfileLinkItem
import com.anongram.app.features.chats.user_profile.model.UserProfileMediaItem
import com.anongram.app.features.chats.user_profile.model.UserProfileTab
import com.anongram.app.features.chats.user_profile.ui.AddToContactsCard
import com.anongram.app.features.chats.user_profile.ui.AutoDeleteCustomSheet
import com.anongram.app.features.chats.user_profile.ui.UserProfileActionsRow
import com.anongram.app.features.chats.user_profile.ui.UserProfileAudioRow
import com.anongram.app.features.chats.user_profile.ui.UserProfileAvatarFullscreenOverlay
import com.anongram.app.features.chats.user_profile.ui.UserProfileFastScrollBar
import com.anongram.app.features.chats.user_profile.ui.UserProfileFileRow
import com.anongram.app.features.chats.user_profile.ui.UserProfileHeroHeader
import com.anongram.app.features.chats.user_profile.ui.UserProfileInfoCard
import com.anongram.app.features.chats.user_profile.ui.UserProfileLinkRow
import com.anongram.app.features.chats.user_profile.ui.UserProfileMediaGridRow
import com.anongram.app.features.chats.user_profile.ui.UserProfileOverflowMenu
import com.anongram.app.features.chats.user_profile.ui.UserProfileTabBar
import com.anongram.app.features.chats.user_profile.ui.UserProfileTopOverlayBar
import com.anongram.app.features.chats.user_profile.ui.tabSummaryText
import com.anongram.app.features.settings.qr.ui.MyQrCodeScreen
import com.anongram.app.features.settings.qr.ui.QrCameraScannerScreen
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.launch

private val URL_REGEX = Regex("""https?://[^\s<>"')]+""", RegexOption.IGNORE_CASE)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun UserProfileScreen(
    session: IChatSession,
    messages: List<ChatMessage>,
    selfDestruct: SelfDestruct,
    isContact: Boolean = false,
    username: String? = null,
    bio: String? = null,
    birthday: String? = null,
    onBack: () -> Unit,
    onToggleMute: () -> Unit,
    onSetSelfDestruct: (SelfDestruct) -> Unit,
    onOpenKeyVerification: () -> Unit,
    onOpenMediaMessage: (ChatMessage, Int) -> Unit,
    onShowInChat: (ChatMessage) -> Unit = {},
    onForwardMessages: (List<String>) -> Unit = {},
    onDeleteMessages: (List<String>) -> Unit = {},
    onAddContact: (() -> Unit)? = null,
    onDeleteChat: (() -> Unit)? = null,
    activeSessions: List<IChatSession> = emptyList(),
    onShareContactToChats: (List<IChatSession>, String) -> Unit = { _, _ -> },
    onInnerModalOpenChange: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier,
    hasChatActions: Boolean = true,
    onOpenChat: (() -> Unit)? = onBack
) {
    val context = LocalContext.current
    val lang by LanguageSettingsStore.language.collectAsState()
    val isRu = lang == AppLanguage.RU
    val strings = remember(lang) { UserProfileI18n.forLanguage(lang) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        com.anongram.app.features.chats.user_profile.data.BlockedUsersStore.ensureInitialized(context)
        com.anongram.app.features.contacts.data.ContactNotesStore.ensureLoaded(context)
    }
    LaunchedEffect(session.id, session.fingerprint) {
        val candidatePid = when {
            session.id.startsWith("dm_") -> session.id.removePrefix("dm_")
            else -> session.fingerprint.removePrefix("0x")
        }.trim().lowercase()
        while (true) {
            com.anongram.app.features.transfer.MultiDeviceChatSyncManager.refreshSinglePeerProfileFromServer(context, candidatePid)
            kotlinx.coroutines.delay(4500L)
        }
    }
    val blockedIds by com.anongram.app.features.chats.user_profile.data.BlockedUsersStore.blockedIds.collectAsState()
    val isBlocked = com.anongram.app.features.chats.user_profile.data.BlockedUsersStore.isBlockedIn(
        snapshot = blockedIds,
        rawPeerId = session.id,
        fallbackFingerprint = session.fingerprint
    )
    val deletedIds by com.anongram.app.features.chats.direct.DeletedAccountsStore.deletedIds.collectAsState()
    val peerStatesMap by com.anongram.app.features.chats.direct.PeerPresenceStore.peerStates.collectAsState()
    val remotePeerState = com.anongram.app.features.chats.direct.PeerPresenceStore.getPeerState(
        rawPeerId = session.id,
        fallbackFingerprint = session.fingerprint,
        snapshot = peerStatesMap
    )
    val isPeerDeleted = com.anongram.app.features.chats.direct.DeletedAccountsStore.normalize(session.id) in deletedIds ||
        com.anongram.app.features.chats.direct.DeletedAccountsStore.normalize(session.fingerprint) in deletedIds ||
        (remotePeerState.publicId.isNotBlank() && remotePeerState.publicId in deletedIds) ||
        remotePeerState.isDeleted

    var isExpandedHero by remember(session.id) { mutableStateOf(false) }
    val pullProgress = remember(session.id) { Animatable(0f) }
    var currentAvatarIndex by remember(session.id) { mutableIntStateOf(0) }
    var isAvatarFullscreenOpen by remember(session.id) { mutableStateOf(false) }
    var isOverflowOpen by remember { mutableStateOf(false) }
    var isCustomAutoDeleteOpen by remember { mutableStateOf(false) }
    var isMuteMenuOpen by remember { mutableStateOf(false) }
    var isMuteDrumOpen by remember { mutableStateOf(false) }
    var isNotificationSettingsOpen by remember { mutableStateOf(false) }
    var isNewContactSheetOpen by remember { mutableStateOf(false) }
    var isEditContactMode by remember { mutableStateOf(false) }
    var isShareContactPickerOpen by remember { mutableStateOf(false) }
    var isQrOverlayOpen by remember { mutableStateOf(false) }
    var isQrScannerOpen by remember { mutableStateOf(false) }
    var isEncryptionVerificationOpen by remember { mutableStateOf(false) }
    var isDirectP2pOpen by remember { mutableStateOf(false) }
    var isNoteEditorOpen by remember { mutableStateOf(false) }
    var isShortcutPreviewOpen by remember(session.id) { mutableStateOf(false) }
    var isMutedLocal by remember(session.id, session.isMuted) { mutableStateOf(session.isMuted) }
    val messageSoundOverride by remember(context, session.id) {
        com.anongram.app.features.settings.notifications.data.MessageSoundSettingsStore.observeChat(context,session.id)
    }.collectAsState()
    val isSoundMutedLocal = messageSoundOverride == com.anongram.app.features.settings.notifications.data.MessageSoundOverride.SILENT
    val savedContacts by com.anongram.app.features.contacts.data.InMemoryContactRepository.contactsFlow.collectAsState()
    val savedContactMatch = remember(savedContacts, session.id, session.fingerprint) {
        val cleanPid = session.id.removePrefix("dm_").ifBlank { session.fingerprint.removePrefix("0x") }.trim().lowercase()
        savedContacts.firstOrNull { c ->
            c.id == session.id ||
                (cleanPid.isNotBlank() && (
                    c.publicIdHex.removePrefix("dm_").equals(cleanPid, ignoreCase = true) ||
                        c.fingerprint.removePrefix("dm_").removePrefix("0x").equals(cleanPid, ignoreCase = true)
                    ))
        }
    }
    var addedToContactsLocal by remember(session.id, isContact, savedContactMatch) {
        mutableStateOf(isContact || savedContactMatch != null)
    }
    val contactNotesMap by com.anongram.app.features.contacts.data.ContactNotesStore.notes.collectAsState()
    val resolvedContactNote = remember(contactNotesMap, session.id, session.fingerprint, savedContactMatch?.note) {
        com.anongram.app.features.contacts.data.ContactNotesStore.resolveNote(
            primaryId = session.id,
            fallbackId = session.fingerprint,
            savedContactNote = savedContactMatch?.note,
            snapshot = contactNotesMap
        )
    }
    var gridColumns by remember { mutableIntStateOf(3) }
    var selectedKeys by remember(session.id) { mutableStateOf(emptySet<String>()) }
    val hazeState = remember { HazeState() }
    var activeBanner by remember { mutableStateOf<Triple<ImageVector, String, Long>?>(null) }
    val showBanner: (ImageVector, String) -> Unit = { icon, text ->
        activeBanner = Triple(icon, text, System.nanoTime())
    }
    LaunchedEffect(activeBanner?.third) {
        if (activeBanner != null) {
            delay(2200)
            activeBanner = null
        }
    }

    val buckets = remember(messages) { extractProfileBuckets(messages) }
    val availableTabs = remember(buckets) { buckets.availableTabs() }
    val pagerState = rememberPagerState(
        initialPage = 0,
        pageCount = { availableTabs.size.coerceAtLeast(1) }
    )
    val selectedTab = availableTabs.getOrNull(pagerState.currentPage) ?: availableTabs.firstOrNull() ?: UserProfileTab.MEDIA

    val listState = rememberLazyListState()
    val isCollapsed by remember {
        derivedStateOf {
            listState.firstVisibleItemIndex >= 1 || listState.firstVisibleItemScrollOffset > 220
        }
    }

    // Локальное имя контакта НЕ является @username! Показываем @username только если он реально задан.
    val realUsername = remember(username, savedContactMatch?.handle) {
        (username ?: savedContactMatch?.handle)
            ?.trim()
            ?.removePrefix("@")
            ?.takeIf { it.isNotBlank() && !it.equals("null", true) }
    }

    val hasInnerModal = isNotificationSettingsOpen || isMuteDrumOpen || isOverflowOpen || isAvatarFullscreenOpen || selectedKeys.isNotEmpty() || isQrScannerOpen ||
        isQrOverlayOpen || isEncryptionVerificationOpen || isDirectP2pOpen || isCustomAutoDeleteOpen || isMuteMenuOpen ||
        isNewContactSheetOpen || isShareContactPickerOpen || isNoteEditorOpen || isShortcutPreviewOpen

    androidx.compose.runtime.SideEffect {
        onInnerModalOpenChange(hasInnerModal)
    }

    BackHandler(enabled = hasInnerModal && !isShortcutPreviewOpen) {
        when {
            isAvatarFullscreenOpen -> isAvatarFullscreenOpen = false
            selectedKeys.isNotEmpty() -> selectedKeys = emptySet()
            isNoteEditorOpen -> isNoteEditorOpen = false
            isDirectP2pOpen -> isDirectP2pOpen = false
            isEncryptionVerificationOpen -> isEncryptionVerificationOpen = false
            isShareContactPickerOpen -> isShareContactPickerOpen = false
            isNewContactSheetOpen -> isNewContactSheetOpen = false
            isNotificationSettingsOpen -> isNotificationSettingsOpen = false
            isMuteDrumOpen -> isMuteDrumOpen = false
            isOverflowOpen -> isOverflowOpen = false
            isMuteMenuOpen -> isMuteMenuOpen = false
            isQrScannerOpen -> isQrScannerOpen = false
            isQrOverlayOpen -> isQrOverlayOpen = false
            isCustomAutoDeleteOpen -> isCustomAutoDeleteOpen = false
        }
    }

    // Use the same live, privacy-filtered avatar as the hero, not the stale
    // chat-list thumbnail. This keeps both stages of the avatar gesture valid.
    val profileAvatarUri = when {
        isPeerDeleted || remotePeerState.peerHidesAvatar -> null
        remotePeerState.avatarSpec.isNotBlank() -> remotePeerState.avatarSpec
        remotePeerState.publicId.isNotBlank() -> null
        else -> session.avatarUri?.takeIf { it.isNotBlank() }
    }
    val profileAvatarResIds = if (isPeerDeleted || remotePeerState.peerHidesAvatar) emptyList()
        else session.avatarResIds
    val hasRealAvatar = profileAvatarUri != null || profileAvatarResIds.isNotEmpty()
    LaunchedEffect(hasRealAvatar) {
        if (!hasRealAvatar) {
            isExpandedHero = false
            isAvatarFullscreenOpen = false
            pullProgress.snapTo(0f)
        }
    }
    val density = LocalDensity.current
    val pullThresholdPx = with(density) { 120.dp.toPx() }
    var lockPullUntilRelease by remember { mutableStateOf(false) }
    val currentHasRealAvatar by rememberUpdatedState(hasRealAvatar)
    val currentIsExpandedHero by rememberUpdatedState(isExpandedHero)
    val currentIsFullscreen by rememberUpdatedState(isAvatarFullscreenOpen)

    val pullDownNestedScroll = remember(pullThresholdPx) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput || currentIsFullscreen) return Offset.Zero
                val atTop = listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0
                if (currentHasRealAvatar && currentIsExpandedHero && available.y < -12f && !lockPullUntilRelease) {
                    isExpandedHero = false
                    lockPullUntilRelease = true
                    scope.launch { pullProgress.snapTo(0f) }
                    return Offset.Zero
                }
                if (currentHasRealAvatar && atTop && available.y > 0f && !lockPullUntilRelease) {
                    val next = (pullProgress.value + available.y / pullThresholdPx).coerceIn(0f, 1.2f)
                    scope.launch { pullProgress.snapTo(next) }
                    if (!currentIsExpandedHero && next >= 0.65f) {
                        isExpandedHero = true
                        lockPullUntilRelease = true
                        scope.launch { pullProgress.animateTo(0f, spring(dampingRatio = 0.88f, stiffness = 260f)) }
                    } else if (currentIsExpandedHero && next >= 0.55f) {
                        isAvatarFullscreenOpen = true
                        lockPullUntilRelease = true
                        scope.launch { pullProgress.animateTo(0f, spring(dampingRatio = 0.88f, stiffness = 260f)) }
                    }
                    return Offset(0f, available.y)
                }
                return Offset.Zero
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                lockPullUntilRelease = false
                if (pullProgress.value > 0f) {
                    scope.launch { pullProgress.animateTo(0f, spring(dampingRatio = 0.88f, stiffness = 260f)) }
                }
                return Velocity.Zero
            }
        }
    }

    AnonGramScreenSurface(
        applySystemBarsPadding = false,
        modifier = modifier.fillMaxSize()
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .nestedScroll(pullDownNestedScroll)
                    .navigationBarsPadding()
            ) {
                item(key = "hero_header") {
                    UserProfileHeroHeader(
                        session = session,
                        isExpandedHero = isExpandedHero,
                        strings = strings,
                        expandProgress = pullProgress.value,
                        currentAvatarIndex = currentAvatarIndex,
                        onSelectAvatarIndex = { currentAvatarIndex = it },
                        onOpenFullscreen = {
                            if (hasRealAvatar) {
                                isAvatarFullscreenOpen = true
                            }
                        },
                        onToggleExpand = {
                            if (hasRealAvatar) {
                                isExpandedHero = true
                            }
                        },
                        overlayActions = { actionHaze ->
                            UserProfileActionsRow(
                                isMuted = isMutedLocal,
                                isSoundMuted = isSoundMutedLocal,
                                allowCalls = hasChatActions && com.anongram.app.features.settings.devices.remote.data.LocalDevicePermissionsStore.state.collectAsState().value.acceptCalls &&
                                    !isPeerDeleted && !isBlocked && !remotePeerState.isBlockedByPeer && remotePeerState.allowCalls,
                                strings = strings,
                                hazeState = actionHaze,
                                isMuteMenuExpanded = isMuteMenuOpen,
                                onDismissMuteMenu = { isMuteMenuOpen = false },
                                onToggleSoundOnly = {
                                    val nowSoundMuted = !isSoundMutedLocal
                                    com.anongram.app.features.settings.notifications.data.MessageSoundSettingsStore.setChatOverride(
                                        context, session.id, if (nowSoundMuted)
                                            com.anongram.app.features.settings.notifications.data.MessageSoundOverride.SILENT
                                        else com.anongram.app.features.settings.notifications.data.MessageSoundOverride.INHERIT
                                    )
                                    showBanner(
                                        if (nowSoundMuted) Icons.Outlined.NotificationsOff else Icons.Outlined.VolumeUp,
                                        if (nowSoundMuted) strings.mutedForeverToast else strings.unmutedSoundToast
                                    )
                                },
                                onOpenMuteDrum = { isMuteDrumOpen = true },
                                onOpenMuteSettings = { isNotificationSettingsOpen = true },
                                onMuteForever = {
                                    if (!isMutedLocal) {
                                        isMutedLocal = true
                                        onToggleMute()
                                    }
                                    showBanner(Icons.Outlined.NotificationsOff, strings.disabledNotificationsToast)
                                },
                                onChatClick = onOpenChat ?: onBack,
                                showChat = onOpenChat != null && (hasChatActions || !isPeerDeleted),
                                showMute = hasChatActions,
                                onMuteToggle = { isMuteMenuOpen = true },
                                onCallClick = {
                                    showBanner(Icons.Outlined.Call, strings.callSoonToast)
                                },
                                onVideoClick = {
                                    showBanner(Icons.Outlined.Call, strings.callSoonToast)
                                }
                            )
                        }
                    )
                }

                item(key = "info_card") {
                    val peerStates by com.anongram.app.features.chats.direct.PeerPresenceStore.peerStates.collectAsState()
                    val remotePrivacy = com.anongram.app.features.chats.direct.PeerPresenceStore.getPeerState(
                        rawPeerId = session.id,
                        fallbackFingerprint = session.fingerprint,
                        snapshot = peerStates
                    )
                    val hasLiveSnapshot = remotePrivacy.publicId.isNotBlank()
                    val effectiveUsername = when {
                        isPeerDeleted -> null
                        hasLiveSnapshot -> remotePrivacy.handle.takeIf { it.isNotBlank() && !it.equals("null", true) }?.removePrefix("@")
                        else -> realUsername
                    }
                    val effectiveBio = when {
                        isPeerDeleted || remotePrivacy.peerHidesBio -> null
                        hasLiveSnapshot -> remotePrivacy.bio.takeIf { it.isNotBlank() }
                        else -> bio
                    }
                    val effectiveBirthday = when {
                        isPeerDeleted || remotePrivacy.peerHidesBirthday -> null
                        hasLiveSnapshot -> remotePrivacy.birthday.takeIf { it.isNotBlank() }
                        else -> birthday
                    }
                    Box(modifier = Modifier.hazeSource(state = hazeState)) {
                        UserProfileInfoCard(
                            anonIdOrFingerprint = session.fingerprint,
                            username = effectiveUsername,
                            bio = effectiveBio,
                            contactNote = if (isPeerDeleted) null else resolvedContactNote,
                            canEditNote = !isPeerDeleted &&
                                com.anongram.app.features.settings.devices.remote.data.LocalDevicePermissionsStore.state.collectAsState().value.canEditContacts,
                            birthday = effectiveBirthday,
                            securityLabel = session.securityLabel,
                            strings = strings,
                            onOpenQr = { isQrOverlayOpen = true },
                            onOpenEncryption = { isEncryptionVerificationOpen = true },
                            onEditNote = { isNoteEditorOpen = true },
                            onShowBanner = { showBanner(Icons.Outlined.ContentCopy, it) }
                        )
                    }
                }

                if (isBlocked) {
                    item(key = "unblock_profile_card") {
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp)
                                .clip(RoundedCornerShape(22.dp))
                                .background(Color(0x1FEF4444))
                                .border(1.dp, Color(0x55EF4444), RoundedCornerShape(22.dp))
                                .clickable {
                                    com.anongram.app.features.chats.user_profile.data.BlockedUsersStore.unblock(context, session.id)
                                }
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Icon(
                                imageVector = androidx.compose.material.icons.Icons.Outlined.LockOpen,
                                contentDescription = null,
                                tint = Color(0xFFEF4444),
                                modifier = Modifier.size(19.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = strings.unblockButton,
                                color = Color(0xFFEF4444),
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }

                if (!addedToContactsLocal && !isPeerDeleted) {
                    item(key = "add_to_contacts") {
                        Spacer(modifier = Modifier.height(10.dp))
                        AddToContactsCard(
                            strings = strings,
                            onClick = {
                                isEditContactMode = false
                                isNewContactSheetOpen = true
                            }
                        )
                    }
                }

                if (availableTabs.isNotEmpty()) {
                    item(key = "tabs_spacer") {
                        val profileAudioCtrl = remember(context) {
                            com.anongram.app.features.chats.media.player.ChatAudioController.getInstance(context)
                        }
                        com.anongram.app.features.chats.media.player.ChatMiniPlayer(
                            controller = profileAudioCtrl,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                    }

                    item(key = "pager_content") {
                        val stickyTabsIndex = when {
                            hasRealAvatar && isExpandedHero && addedToContactsLocal -> 3
                            hasRealAvatar && isExpandedHero -> 4
                            addedToContactsLocal -> 4
                            else -> 5
                        }
                        val pagerToOuterNestedScroll = remember(listState, stickyTabsIndex) {
                            object : NestedScrollConnection {
                                override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                                    if (available.y < 0f && listState.firstVisibleItemIndex < stickyTabsIndex) {
                                        val consumed = listState.dispatchRawDelta(-available.y)
                                        if (consumed != 0f) {
                                            return Offset(0f, -consumed)
                                        }
                                    }
                                    return Offset.Zero
                                }

                                override fun onPostScroll(
                                    consumed: Offset,
                                    available: Offset,
                                    source: NestedScrollSource
                                ): Offset {
                                    if (available.y > 0f) {
                                        val outerConsumed = listState.dispatchRawDelta(-available.y)
                                        if (outerConsumed != 0f) {
                                            return Offset(0f, -outerConsumed)
                                        }
                                    }
                                    return Offset.Zero
                                }
                            }
                        }

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .fillParentMaxHeight(0.92f)
                        ) {
                            HorizontalPager(
                                state = pagerState,
                                key = { availableTabs[it] },
                                modifier = Modifier
                                    .fillMaxSize()
                                    .deferBackSwipeWhile { pagerState.currentPage > 0 || pagerState.canScrollBackward }
                                    .nestedScroll(pagerToOuterNestedScroll)
                            ) { pageIdx ->
                                val pageTab = availableTabs.getOrNull(pageIdx) ?: return@HorizontalPager
                                val tabListState = rememberLazyListState()
                                var isFastDragging by remember { mutableStateOf(false) }
                                var showFastBar by remember { mutableStateOf(false) }
                                LaunchedEffect(tabListState.isScrollInProgress, isFastDragging) {
                                    if (tabListState.isScrollInProgress || isFastDragging) {
                                        showFastBar = true
                                    } else if (showFastBar) {
                                        kotlinx.coroutines.delay(1200)
                                        showFastBar = false
                                    }
                                }

                                val tabEpochs: List<Long> = remember(pageTab, buckets, gridColumns) {
                                    when (pageTab) {
                                        UserProfileTab.MEDIA -> buckets.media.chunked(gridColumns).map { it.firstOrNull()?.message?.epochMs ?: 0L }
                                        UserProfileTab.GIF -> buckets.gifs.chunked(gridColumns).map { it.firstOrNull()?.message?.epochMs ?: 0L }
                                        UserProfileTab.FILES -> buckets.files.map { it.message.epochMs }
                                        UserProfileTab.LINKS -> buckets.links.map { it.message.epochMs }
                                        UserProfileTab.VOICE -> buckets.voice.map { it.message.epochMs }
                                        UserProfileTab.AUDIO -> buckets.audio.map { it.message.epochMs }
                                    }
                                }

                                Box(modifier = Modifier.fillMaxSize()) {
                                when (pageTab) {
                                    UserProfileTab.MEDIA, UserProfileTab.GIF -> {
                                        val itemsList = if (pageTab == UserProfileTab.MEDIA) buckets.media else buckets.gifs
                                        val chunked = remember(itemsList, gridColumns) { itemsList.chunked(gridColumns) }
                                        var pinchAccum by remember { mutableFloatStateOf(1f) }
                                        val tileBounds = remember { mutableStateMapOf<String, Rect>() }
                                        var gridOriginInRoot by remember { mutableStateOf(Offset.Zero) }
                                        var dragVisitedKeys by remember { mutableStateOf(emptySet<String>()) }

                                        LazyColumn(
                                            state = tabListState,
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .onGloballyPositioned { coords ->
                                                    gridOriginInRoot = coords.positionInRoot()
                                                }
                                                .pointerInput(pageTab) {
                                                    awaitEachGesture {
                                                        awaitFirstDown(requireUnconsumed = false)
                                                        pinchAccum = 1f
                                                        do {
                                                            val event = awaitPointerEvent()
                                                            val pressedCount = event.changes.count { it.pressed }
                                                            if (pressedCount >= 2) {
                                                                val zoom = event.calculateZoom()
                                                                pinchAccum *= zoom
                                                                if (pinchAccum >= 1.24f) {
                                                                    gridColumns = (gridColumns - 1).coerceAtLeast(2)
                                                                    pinchAccum = 1f
                                                                } else if (pinchAccum <= 0.80f) {
                                                                    gridColumns = (gridColumns + 1).coerceAtMost(6)
                                                                    pinchAccum = 1f
                                                                }
                                                                event.changes.forEach { it.consume() }
                                                            }
                                                        } while (event.changes.any { it.pressed })
                                                    }
                                                }
                                                .pointerInput(pageTab, gridColumns) {
                                                    detectDragGesturesAfterLongPress(
                                                        onDragStart = { startOffset ->
                                                            val rootPt = gridOriginInRoot + startOffset
                                                            val hitKey = tileBounds.entries.firstOrNull { it.value.contains(rootPt) }?.key
                                                            if (hitKey != null) {
                                                                dragVisitedKeys = setOf(hitKey)
                                                                selectedKeys = selectedKeys + hitKey
                                                            } else {
                                                                dragVisitedKeys = emptySet()
                                                            }
                                                        },
                                                        onDragEnd = { dragVisitedKeys = emptySet() },
                                                        onDragCancel = { dragVisitedKeys = emptySet() },
                                                        onDrag = { change, _ ->
                                                            change.consume()
                                                            val rootPt = gridOriginInRoot + change.position
                                                            val hitKey = tileBounds.entries.firstOrNull { it.value.contains(rootPt) }?.key
                                                            if (hitKey != null && hitKey !in dragVisitedKeys) {
                                                                dragVisitedKeys = dragVisitedKeys + hitKey
                                                                selectedKeys = selectedKeys + hitKey
                                                            }
                                                        }
                                                    )
                                                },
                                            contentPadding = PaddingValues(top = 56.dp, bottom = 72.dp)
                                        ) {
                                            items(chunked) { rowItems ->
                                                UserProfileMediaGridRow(
                                                    rowItems = rowItems,
                                                    columns = gridColumns,
                                                    selectedKeys = selectedKeys,
                                                    onTilePositioned = { key, rect ->
                                                        tileBounds[key] = rect
                                                    },
                                                    onMediaClick = { item ->
                                                        if (selectedKeys.isNotEmpty()) {
                                                            val k = item.itemKey
                                                            selectedKeys = if (k in selectedKeys) selectedKeys - k else selectedKeys + k
                                                        } else {
                                                            val subIdx = item.itemKey.substringAfter("#").toIntOrNull() ?: 0
                                                            onOpenMediaMessage(item.message, subIdx)
                                                        }
                                                    },
                                                    onMediaLongClick = { item ->
                                                        val k = item.itemKey
                                                        selectedKeys = if (k in selectedKeys) selectedKeys - k else selectedKeys + k
                                                    }
                                                )
                                            }
                                        }
                                    }

                                    UserProfileTab.FILES -> {
                                        LazyColumn(
                                            state = tabListState,
                                            modifier = Modifier.fillMaxSize(),
                                            contentPadding = PaddingValues(top = 56.dp, bottom = 72.dp)
                                        ) {
                                            items(buckets.files) { fileItem ->
                                                UserProfileFileRow(item = fileItem)
                                            }
                                        }
                                    }

                                    UserProfileTab.LINKS -> {
                                        LazyColumn(
                                            state = tabListState,
                                            modifier = Modifier.fillMaxSize(),
                                            contentPadding = PaddingValues(top = 56.dp, bottom = 72.dp)
                                        ) {
                                            items(buckets.links) { linkItem ->
                                                UserProfileLinkRow(item = linkItem)
                                            }
                                        }
                                    }

                                    UserProfileTab.VOICE, UserProfileTab.AUDIO -> {
                                        val audioController = remember(context) {
                                            com.anongram.app.features.chats.media.player.ChatAudioController.getInstance(context)
                                        }
                                        val audioState by audioController.state.collectAsState()
                                        val listForTab = if (pageTab == UserProfileTab.VOICE) buckets.voice else buckets.audio
                                        val trackQueue = remember(listForTab, session.id, session.title) {
                                            listForTab.mapIndexed { idx, it ->
                                                com.anongram.app.features.chats.media.player.ChatTrack(
                                                    id = it.message.id + "_$idx",
                                                    messageId = it.message.id,
                                                    chatId = session.id,
                                                    uri = it.uri?.let { u -> android.net.Uri.parse(u) } ?: android.net.Uri.EMPTY,
                                                    title = it.title,
                                                    artist = it.subtitle,
                                                    durationLabel = it.subtitle.ifBlank { "0:00" },
                                                    isVoice = it.isVoice,
                                                    chatTitle = session.title
                                                )
                                            }
                                        }
                                        LazyColumn(
                                            state = tabListState,
                                            modifier = Modifier.fillMaxSize(),
                                            contentPadding = PaddingValues(top = 56.dp, bottom = 72.dp)
                                        ) {
                                            items(listForTab.size) { idx ->
                                                val audioItem = listForTab[idx]
                                                val track = trackQueue[idx]
                                                val isActive = audioState.currentTrack?.messageId == audioItem.message.id
                                                val progress = if (isActive && audioState.durationMs > 0L) {
                                                    audioState.positionMs.toFloat() / audioState.durationMs.toFloat()
                                                } else {
                                                    0f
                                                }
                                                UserProfileAudioRow(
                                                    item = audioItem,
                                                    isActive = isActive,
                                                    isPlaying = isActive && audioState.isPlaying,
                                                    progress = progress,
                                                    onAudioClick = {
                                                        if (isActive) {
                                                            audioController.togglePlayPause()
                                                        } else if (audioItem.isVoice) {
                                                            audioController.playVoiceSequence(
                                                                queue = trackQueue,
                                                                startTrack = track
                                                            )
                                                        } else {
                                                            audioController.play(
                                                                queue = trackQueue,
                                                                track = track,
                                                                autoStart = true
                                                            )
                                                        }
                                                    }
                                                )
                                            }
                                        }
                                    }
                                }

                                UserProfileFastScrollBar(
                                    listState = tabListState,
                                    itemEpochs = tabEpochs,
                                    visible = showFastBar && tabEpochs.size > 3,
                                    isDragging = isFastDragging,
                                    onDraggingChange = { isFastDragging = it },
                                    onScrollToIndex = { target ->
                                        scope.launch { tabListState.scrollToItem(target) }
                                    },
                                    modifier = Modifier
                                        .align(Alignment.CenterEnd)
                                        .fillMaxHeight()
                                        .padding(top = 56.dp, bottom = 72.dp, end = 4.dp)
                                )
                                }
                            }

                            // Плавающие Liquid Glass таблетки вкладок поверх скроллящегося контента
                            UserProfileTabBar(
                                tabs = availableTabs,
                                selectedTab = selectedTab,
                                hazeState = hazeState,
                                strings = strings,
                                onSelectTab = { tab ->
                                    val idx = availableTabs.indexOf(tab)
                                    if (idx >= 0) {
                                        scope.launch { pagerState.animateScrollToPage(idx) }
                                    }
                                },
                                modifier = Modifier.align(Alignment.TopCenter)
                            )
                        }
                    }
                } else {
                    item(key = "bottom_spacer") {
                        Spacer(modifier = Modifier.height(28.dp))
                    }
                }
            }

            UserProfileTopOverlayBar(
                session = session,
                hazeState = hazeState,
                isCollapsed = isCollapsed,
                collapsedSubtitle = if (availableTabs.isNotEmpty()) {
                    tabSummaryText(selectedTab, buckets, strings)
                } else {
                    ""
                },
                selectionCount = selectedKeys.size,
                strings = strings,
                onBack = onBack,
                onClearSelection = { selectedKeys = emptySet() },
                onShowInChat = {
                    val targetMsgId = selectedKeys.firstOrNull()?.substringBefore("#")
                    selectedKeys = emptySet()
                    val targetMsg = targetMsgId?.let { id -> messages.firstOrNull { it.id == id } }
                    if (targetMsg != null) {
                        onShowInChat(targetMsg)
                    }
                },
                onForwardSelected = {
                    val ids = selectedKeys.map { it.substringBefore("#") }.distinct()
                    selectedKeys = emptySet()
                    if (ids.isNotEmpty()) {
                        onForwardMessages(ids)
                    }
                },
                onDeleteSelected = {
                    val ids = selectedKeys.map { it.substringBefore("#") }.distinct()
                    selectedKeys = emptySet()
                    if (ids.isNotEmpty()) {
                        onDeleteMessages(ids)
                    }
                },
                onOpenOverflow = { isOverflowOpen = true },
                overflowMenu = {
                    val isInMediaSection by remember {
                        derivedStateOf {
                            val pagerItem = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "pager_content" }
                            listState.firstVisibleItemIndex >= 2 || (pagerItem != null && pagerItem.offset <= 500)
                        }
                    }
                    val isMediaGridTab = isInMediaSection && (selectedTab == UserProfileTab.MEDIA || selectedTab == UserProfileTab.GIF)
                    UserProfileOverflowMenu(
                        expanded = isOverflowOpen,
                        selfDestruct = selfDestruct,
                        isContact = addedToContactsLocal,
                        isBlocked = isBlocked,
                        showGridZoomOptions = isMediaGridTab,
                        canZoomIn = gridColumns > 2,
                        canZoomOut = gridColumns < 6,
                        strings = strings,
                        onDismiss = { isOverflowOpen = false },
                        onZoomIn = { gridColumns = (gridColumns - 1).coerceAtLeast(2) },
                        onZoomOut = { gridColumns = (gridColumns + 1).coerceAtMost(6) },
                        onSetSelfDestruct = onSetSelfDestruct,
                        hasChatActions = hasChatActions,
                        onOpenCustomAutoDelete = { isCustomAutoDeleteOpen = true },
                        onShareContact = {
                            isShareContactPickerOpen = true
                        },
                        onBlockUser = {
                            val nowBlocked = com.anongram.app.features.chats.user_profile.data.BlockedUsersStore.toggle(context, session.id)
                            showBanner(
                                if (nowBlocked) Icons.Outlined.Block else Icons.Outlined.CheckCircleOutline,
                                if (nowBlocked) strings.blockedToast else strings.unblockedToast
                            )
                        },
                        onEditContact = {
                            isEditContactMode = true
                            isNewContactSheetOpen = true
                        },
                        onDeleteContact = {
                            if (com.anongram.app.features.settings.devices.remote.data.LocalDevicePermissionsStore.current().canDeleteContacts) {
                                val delIds = listOf(session.id, session.fingerprint, remotePeerState.publicId)
                                    .filter { it.isNotBlank() }
                                    .toSet()
                                com.anongram.app.features.contacts.data.InMemoryContactRepository.deleteContacts(delIds, context)
                                addedToContactsLocal = false
                                onDeleteChat?.invoke()
                            }
                        },
                        onRestrictCopying = {
                            showBanner(Icons.Outlined.ContentCopy, strings.restrictCopyToast)
                        },
                        onOpenEncryptionVerification = {
                            isEncryptionVerificationOpen = true
                        },
                        onStartDirectP2p = {
                            isDirectP2pOpen = true
                        },
                        onReport = {
                            showBanner(Icons.Outlined.Report, strings.reportToast)
                        },
                        onCreateShortcut = if (!hasChatActions || session.id.startsWith("otp_")) null else {
                            { isShortcutPreviewOpen = true }
                        }
                    )
                },
                modifier = Modifier.align(Alignment.TopCenter)
            )

            if (isAvatarFullscreenOpen && hasRealAvatar) {
                UserProfileAvatarFullscreenOverlay(
                    avatarResIds = profileAvatarResIds,
                    title = session.title,
                    strings = strings,
                    initialPage = currentAvatarIndex,
                    avatarUri = profileAvatarUri,
                    onClose = { isAvatarFullscreenOpen = false }
                )
            }

            if (isCustomAutoDeleteOpen) {
                AutoDeleteCustomSheet(
                    current = selfDestruct,
                    isRu = isRu,
                    strings = strings,
                    onDismiss = { isCustomAutoDeleteOpen = false },
                    onApply = onSetSelfDestruct
                )
            }

            if (isMuteDrumOpen) {
                com.anongram.app.features.chats.ui.components.MuteDurationCustomBottomSheet(
                    onConfirm = { durationLabel ->
                        if (!isMutedLocal) {
                            isMutedLocal = true
                            onToggleMute()
                        }
                        showBanner(
                            Icons.Outlined.NotificationsOff,
                            strings.mutedForToastFormat(durationLabel)
                        )
                    },
                    onDismiss = { isMuteDrumOpen = false }
                )
            }

            if (isNotificationSettingsOpen) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .zIndex(45f)
                ) {
                    com.anongram.app.features.settings.notifications.ui.special.NotificationsSettingsDialog(
                        session = session,
                        onDismiss = { isNotificationSettingsOpen = false }
                    )
                }
            }

            AnimatedVisibility(
                visible = isDirectP2pOpen,
                enter = slideInVertically { it } + fadeIn(),
                exit = slideOutVertically { it } + fadeOut(),
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(46f)
            ) {
                com.anongram.app.features.chats.direct.p2p.ui.DirectP2pOverlayScreen(
                    peerPublicId = session.id,
                    peerName = session.title,
                    onClose = { isDirectP2pOpen = false }
                )
            }

            if (isEncryptionVerificationOpen) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .zIndex(45f)
                ) {
                    com.anongram.app.features.chats.direct.verification.ui.EncryptionVerificationScreen(
                        peerPublicId = session.id,
                        peerName = session.title,
                        peerFingerprintFallback = session.fingerprint,
                        onBack = { isEncryptionVerificationOpen = false }
                    )
                }
            }

            if (isQrOverlayOpen) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .zIndex(40f)
                ) {
                    val qrHandle = if (remotePeerState.publicId.isNotBlank()) {
                        if (remotePeerState.isBlockedByPeer) "" else remotePeerState.handle
                    } else {
                        realUsername.orEmpty()
                    }
                    MyQrCodeScreen(
                        handle = qrHandle,
                        publicKeyHex = session.fingerprint,
                        onClose = { isQrOverlayOpen = false },
                        onOpenScanner = { isQrScannerOpen = true }
                    )
                }
            }

            var isProfileQrResolving by remember { mutableStateOf(false) }
            var profileQrTarget by remember { mutableStateOf<com.anongram.app.features.qr.domain.ResolvedQrTarget?>(null) }

            if (isQrScannerOpen) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .zIndex(45f)
                ) {
                    QrCameraScannerScreen(
                        onBack = { isQrScannerOpen = false },
                        isScanningPaused = isProfileQrResolving || profileQrTarget != null,
                        showGalleryButton = true,
                        onQrDetected = { rawQr ->
                            if (isProfileQrResolving) return@QrCameraScannerScreen
                            isQrScannerOpen = false
                            isProfileQrResolving = true
                            scope.launch {
                                val res = com.anongram.app.features.qr.domain.UniversalQrRouter.verifyAndResolve(context, rawQr)
                                isProfileQrResolving = false
                                when (res) {
                                    is com.anongram.app.features.qr.domain.ResolvedQrTarget.Error -> {
                                        com.anongram.app.core.ui.AnonToastController.show(res.message, isLong = true)
                                    }
                                    else -> profileQrTarget = res
                                }
                            }
                        }
                    )
                }
            }

            com.anongram.app.features.qr.ui.UniversalQrResultHost(
                isResolving = isProfileQrResolving,
                resolvedTarget = profileQrTarget,
                onDismissTarget = { profileQrTarget = null },
                onAddContact = { contact ->
                    com.anongram.app.features.contacts.data.InMemoryContactRepository.upsertSavedContact(contact)
                },
                onShowContactQr = {
                    profileQrTarget = null
                    isQrOverlayOpen = true
                },
                modifier = Modifier.zIndex(48f)
            )

            if (isNewContactSheetOpen) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .zIndex(50f)
                ) {
                    val savedExisting = remember(session.id, session.fingerprint) {
                        com.anongram.app.features.contacts.data.InMemoryContactRepository.findByKeyOrId(session.id)
                            ?: com.anongram.app.features.contacts.data.InMemoryContactRepository.findByKeyOrId(session.fingerprint)
                    }
                    com.anongram.app.features.contacts.ui.NewContactScreen(
                        initialFirstName = savedExisting?.name ?: session.title,
                        initialNote = resolvedContactNote,
                        avatarResId = session.avatarResId,
                        statusText = if (session.isOnline) strings.online else strings.lastSeenRecently,
                        isEditMode = isEditContactMode,
                        onBack = { isNewContactSheetOpen = false },
                        onCreate = { firstName, lastName, note ->
                            val cleanNote = com.anongram.app.features.contacts.data.ContactNotesStore.saveNote(
                                context = context,
                                primaryId = session.id,
                                fallbackId = session.fingerprint,
                                rawNote = note
                            )
                            val fullName = listOf(firstName, lastName).filter { it.isNotBlank() }.joinToString(" ")
                            val cleanPid = when {
                                session.id.startsWith("dm_") -> session.id.removePrefix("dm_")
                                else -> session.fingerprint.removePrefix("0x")
                            }.trim().lowercase()
                            com.anongram.app.features.contacts.data.InMemoryContactRepository.upsertSavedContact(
                                com.anongram.app.features.contacts.common.Contact(
                                    id = if (cleanPid.isNotBlank()) "dm_$cleanPid" else session.id,
                                    name = fullName.ifBlank { session.title },
                                    fingerprint = cleanPid.ifBlank { session.fingerprint.ifBlank { session.id } },
                                    isOnline = session.isOnline,
                                    isSasVerified = true,
                                    handle = username?.takeIf { it.isNotBlank() },
                                    bio = bio?.takeIf { it.isNotBlank() },
                                    publicIdHex = cleanPid,
                                    note = cleanNote,
                                    avatarUri = session.avatarUri ?: savedExisting?.avatarUri,
                                    avatarResId = session.avatarResId
                                )
                            )
                            isNewContactSheetOpen = false
                            addedToContactsLocal = true
                            onAddContact?.invoke()
                            showBanner(Icons.Outlined.PersonAdd, strings.addedToContactsToast)
                        }
                    )
                }
            }

            if (isShareContactPickerOpen) {
                val toolsStrings = com.anongram.app.features.chats.tools.i18n.ToolsI18n.current
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .zIndex(50f)
                ) {
                    com.anongram.app.features.chats.tools.ForwardTargetPickerScreen(
                        activeSessions = activeSessions,
                        titleOverride = toolsStrings.selectChatTitle,
                        multiSelectMode = true,
                        sharedPreviewText = session.title,
                        onClose = { isShareContactPickerOpen = false },
                        onConfirmMultiSelect = { targets, comment ->
                            isShareContactPickerOpen = false
                            onShareContactToChats(targets, comment)
                            showBanner(Icons.Outlined.Share, strings.shareContactToast)
                        },
                        onSelectSession = { target ->
                            isShareContactPickerOpen = false
                            onShareContactToChats(listOf(target), "")
                            showBanner(Icons.Outlined.Share, strings.shareContactToast)
                        },
                        onSelectSavedMessages = {
                            val saved = activeSessions.firstOrNull { it.id == "0" }
                            isShareContactPickerOpen = false
                            if (saved != null) {
                                onShareContactToChats(listOf(saved), "")
                            }
                            showBanner(Icons.Outlined.Share, strings.shareContactToast)
                        },
                        onSelectGlobalItem = { _, _ ->
                            isShareContactPickerOpen = false
                            showBanner(Icons.Outlined.Share, strings.shareContactToast)
                        }
                    )
                }
            }

            if (isNoteEditorOpen) {
                val noteScheme = LocalAnonGramScheme.current
                val maxNoteLen = com.anongram.app.features.contacts.data.ContactNotesStore.MAX_NOTE_LENGTH
                var draftNote by remember(resolvedContactNote) {
                    mutableStateOf(resolvedContactNote.take(maxNoteLen))
                }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .zIndex(55f)
                        .background(Color.Black.copy(alpha = 0.56f))
                        .imePadding()
                        .clickable { isNoteEditorOpen = false }
                        .padding(horizontal = 20.dp),
                    contentAlignment = Alignment.Center
                ) {
                    androidx.compose.foundation.layout.Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(24.dp))
                            .background(noteScheme.surface)
                            .border(0.8.dp, noteScheme.islandBorder, RoundedCornerShape(24.dp))
                            .clickable(enabled = false) {}
                            .padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = strings.editContactNoteTitle,
                                color = noteScheme.textPrimary,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "${draftNote.length} / $maxNoteLen",
                                color = if (draftNote.length >= maxNoteLen) noteScheme.accent else noteScheme.textSecondary,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(18.dp))
                                .background(noteScheme.card)
                                .border(0.8.dp, noteScheme.islandBorder, RoundedCornerShape(18.dp))
                                .padding(horizontal = 14.dp, vertical = 12.dp)
                        ) {
                            if (draftNote.isEmpty()) {
                                Text(
                                    text = strings.addContactNotePlaceholder,
                                    color = noteScheme.textMuted,
                                    fontSize = 14.5.sp
                                )
                            }
                            androidx.compose.foundation.text.BasicTextField(
                                value = draftNote,
                                onValueChange = { draftNote = it.take(maxNoteLen) },
                                textStyle = androidx.compose.ui.text.TextStyle(
                                    color = noteScheme.textPrimary,
                                    fontSize = 14.5.sp
                                ),
                                cursorBrush = androidx.compose.ui.graphics.SolidColor(noteScheme.accent),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        Text(
                            text = strings.contactNoteHint,
                            color = noteScheme.textMuted,
                            fontSize = 12.sp
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (resolvedContactNote.isNotBlank()) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(20.dp))
                                        .background(noteScheme.card)
                                        .border(0.6.dp, noteScheme.islandBorder, RoundedCornerShape(20.dp))
                                        .clickable {
                                            com.anongram.app.features.contacts.data.ContactNotesStore.saveNote(
                                                context = context,
                                                primaryId = session.id,
                                                fallbackId = session.fingerprint,
                                                rawNote = ""
                                            )
                                            isNoteEditorOpen = false
                                            showBanner(Icons.Outlined.CheckCircleOutline, strings.noteClearedToast)
                                        }
                                        .padding(horizontal = 14.dp, vertical = 10.dp)
                                ) {
                                    Text(
                                        text = strings.noteClearAction,
                                        color = noteScheme.textSecondary,
                                        fontSize = 13.5.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.weight(1f))
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(20.dp))
                                    .background(noteScheme.card)
                                    .border(0.6.dp, noteScheme.islandBorder, RoundedCornerShape(20.dp))
                                    .clickable { isNoteEditorOpen = false }
                                    .padding(horizontal = 16.dp, vertical = 10.dp)
                            ) {
                                Text(
                                    text = strings.muteCancel,
                                    color = noteScheme.textSecondary,
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(20.dp))
                                    .background(noteScheme.accent)
                                    .clickable {
                                        val saved = com.anongram.app.features.contacts.data.ContactNotesStore.saveNote(
                                            context = context,
                                            primaryId = session.id,
                                            fallbackId = session.fingerprint,
                                            rawNote = draftNote
                                        )
                                        isNoteEditorOpen = false
                                        showBanner(
                                            Icons.Outlined.CheckCircleOutline,
                                            if (saved.isBlank()) strings.noteClearedToast else strings.noteSavedToast
                                        )
                                    }
                                    .padding(horizontal = 18.dp, vertical = 10.dp)
                            ) {
                                Text(
                                    text = strings.muteApply,
                                    color = noteScheme.onAccent,
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }
            }

            com.anongram.app.features.chats.shortcuts.ui.ChatShortcutPreviewHost(
                session = session, visible = isShortcutPreviewOpen,
                onClose = { isShortcutPreviewOpen = false }, modifier = Modifier.zIndex(75f)
            )

            val bannerScheme = LocalAnonGramScheme.current
            AnimatedVisibility(
                visible = activeBanner != null,
                enter = slideInVertically(initialOffsetY = { it / 2 }) + fadeIn(),
                exit = slideOutVertically(targetOffsetY = { it / 2 }) + fadeOut(),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .safeNavigationBarPadding()
                    .padding(horizontal = 20.dp, vertical = 18.dp)
                    .zIndex(60f)
            ) {
                activeBanner?.let { (icon, message, _) ->
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(22.dp))
                            .background(bannerScheme.islandBg)
                            .border(0.8.dp, bannerScheme.islandBorder, RoundedCornerShape(22.dp))
                            .clickable { activeBanner = null }
                            .padding(horizontal = 16.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = bannerScheme.accent,
                            modifier = Modifier.size(19.dp)
                        )
                        Text(
                            text = message,
                            color = bannerScheme.textPrimary,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

internal fun extractProfileBuckets(messages: List<ChatMessage>): UserProfileBuckets {
    val media = mutableListOf<UserProfileMediaItem>()
    val files = mutableListOf<UserProfileFileItem>()
    val links = mutableListOf<UserProfileLinkItem>()
    val gifs = mutableListOf<UserProfileMediaItem>()
    val voice = mutableListOf<UserProfileAudioItem>()
    val audio = mutableListOf<UserProfileAudioItem>()

    messages.asReversed().forEach { msg ->
        when (val att = msg.attachment) {
            is MessageAttachment.Photo -> {
                val uri = att.uri
                if (!uri.isNullOrBlank()) {
                    val isGif = uri.endsWith(".gif", ignoreCase = true) ||
                        att.label.contains("gif", ignoreCase = true)
                    if (isGif) {
                        gifs.add(UserProfileMediaItem(msg, uri, isVideo = false, itemKey = "${msg.id}#gif"))
                    } else {
                        media.add(UserProfileMediaItem(msg, uri, isVideo = att.isVideo, itemKey = "${msg.id}#photo"))
                    }
                }
            }

            is MessageAttachment.MediaAlbum -> {
                att.items.forEachIndexed { idx, item ->
                    if (item.uri.isNotBlank()) {
                        media.add(UserProfileMediaItem(msg, item.uri, isVideo = item.isVideo, itemKey = "${msg.id}#$idx"))
                    }
                }
            }

            is MessageAttachment.VideoCircle -> {
                media.add(
                    UserProfileMediaItem(
                        message = msg,
                        uri = att.uri.orEmpty(),
                        isVideo = true,
                        isVideoCircle = true,
                        colorSeed = att.colorSeed,
                        itemKey = "${msg.id}#vcircle"
                    )
                )
            }

            is MessageAttachment.File -> {
                val isGif = att.name.endsWith(".gif", ignoreCase = true) && !att.uri.isNullOrBlank()
                if (isGif) {
                    gifs.add(UserProfileMediaItem(msg, att.uri!!, isVideo = false, itemKey = "${msg.id}#fgif"))
                } else {
                    files.add(UserProfileFileItem(msg, att))
                }
            }

            is MessageAttachment.FileGroup -> {
                att.items.forEach { f ->
                    files.add(UserProfileFileItem(msg, f))
                }
            }

            is MessageAttachment.Music -> {
                audio.add(
                    UserProfileAudioItem(
                        message = msg,
                        title = att.title,
                        subtitle = listOf(att.artist, att.durationLabel).filter { it.isNotBlank() }.joinToString(" · "),
                        uri = att.uri,
                        isVoice = false
                    )
                )
            }

            is MessageAttachment.MusicGroup -> {
                att.items.forEach { track ->
                    audio.add(
                        UserProfileAudioItem(
                            message = msg,
                            title = track.title,
                            subtitle = listOf(track.artist, track.durationLabel).filter { it.isNotBlank() }.joinToString(" · "),
                            uri = track.uri,
                            isVoice = false
                        )
                    )
                }
            }

            is MessageAttachment.Voice -> {
                voice.add(
                    UserProfileAudioItem(
                        message = msg,
                        title = "Голосовое сообщение",
                        subtitle = att.durationLabel,
                        uri = att.uri,
                        isVoice = true
                    )
                )
            }

            else -> Unit
        }

        if (msg.text.isNotBlank()) {
            URL_REGEX.findAll(msg.text).forEach { match ->
                links.add(UserProfileLinkItem(msg, match.value))
            }
        }
    }

    return UserProfileBuckets(
        media = media,
        files = files,
        links = links,
        gifs = gifs,
        voice = voice,
        audio = audio
    )
}
