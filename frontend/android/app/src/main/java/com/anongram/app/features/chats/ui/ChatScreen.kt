package com.anongram.app.features.chats.ui

import androidx.compose.runtime.DisposableEffect
import android.Manifest
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.graphics.graphicsLayer
import com.anongram.app.core.navigation.AnonGramSubScreenTransitionHost
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import com.anongram.app.features.chats.saved.domain.*
import com.anongram.app.features.chats.saved.state.SavedUiState
import com.anongram.app.features.chats.saved.state.SavedRoute
import com.anongram.app.features.chats.saved.state.SavedJumpBus
import com.anongram.app.features.chats.saved.state.SavedJumpRequest
import com.anongram.app.features.chats.saved.state.SavedReturnPosition
import com.anongram.app.features.chats.saved.ui.*
import com.anongram.app.features.chats.saved.i18n.SavedI18n
import kotlinx.coroutines.flow.first
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.anongram.app.core.ui.safeNavigationBarPadding
import com.anongram.app.core.ui.safeStatusBarPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import com.anongram.app.features.chats.ui.animations.LocalMessageSnapshotRegistry
import com.anongram.app.features.chats.ui.animations.MessageDeleteOverlay
import com.anongram.app.features.chats.ui.animations.rememberMessageSnapshotRegistry
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.anongram.app.core.permissions.PermissionUtils
import com.anongram.app.features.chats.attach.AttachTab
import com.anongram.app.features.chats.common.IChatSession
import com.anongram.app.features.chats.media.circle.VideoCircleRecordOverlay
import com.anongram.app.features.chats.media.player.ChatAudioController
import com.anongram.app.features.chats.messages.domain.ChatMessage
import com.anongram.app.features.chats.messages.domain.MessageDirection
import com.anongram.app.features.chats.messages.state.ChatMessagesViewModel
import com.anongram.app.features.chats.messages.state.RecordMode
import com.anongram.app.features.chats.ui.components.ChatMessagesBody
import com.anongram.app.features.chats.ui.components.ChatOverlaysHost
import com.anongram.app.features.chats.input.ChatInputDock
import com.anongram.app.features.chats.input.banner.ChatActionBannerBus
import com.anongram.app.features.chats.input.banner.ChatActionBannerHost
import com.anongram.app.features.chats.input.banner.SelectionLimitBannerHost
import com.anongram.app.features.chats.input.rememberChatImeMetrics
import com.anongram.app.features.wallpapers.ui.WallpaperBackground
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Экран активного чата (тонкий оркестратор состояния и композиции):
 * объединяет фон/список сообщений, нижнюю панель ввода (`ChatInputDock`),
 * оверлей записи кружков, плавающую шапку, модальные оверлеи и баннеры уведомлений.
 */
@Composable
fun ChatScreen(
    session: IChatSession,
    viewModel: ChatMessagesViewModel,
    onBack: () -> Unit,
    activeSessions: List<IChatSession> = emptyList(),
    onOpenTargetSession: (IChatSession) -> Unit = {},
    onOpenDirectPeer: (name: String, handleOrPhone: String, onSessionReady: (IChatSession) -> Unit) -> Unit = { _, _, _ -> },
    onChildOverlayOpenChange: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier,
    // The parent supplies its account-scoped VM factory so a member profile
    // reads the same history as the direct chat, never another repository.
    peerViewModel: (@Composable (String) -> ChatMessagesViewModel)? = null,
    profileSessions: List<IChatSession> = activeSessions,
    profileEntrySourceId: String? = null,
    messageSoundsVisible:Boolean=true,
): Unit {
    val fullState by viewModel.uiState.collectAsState()
    val context = LocalContext.current
    val accountScope = com.anongram.app.core.db.AnonGramEncryptedDb.activeAccountScope
    val themeDbEvent by com.anongram.app.core.db.AnonGramEncryptedDb.scopeStateFlow.collectAsState()
    val chatThemeSnapshot by com.anongram.app.core.theme.PerChatThemeStore.state.collectAsState()
    LaunchedEffect(context, themeDbEvent.epoch) {
        com.anongram.app.core.theme.PerChatThemeStore.ensureInitialized(context)
    }
    // Do not paint a chat with the global violet palette until its persisted
    // custom palette is known. The app shell normally preloads this snapshot.
    if (themeDbEvent.unlocked && !chatThemeSnapshot.isReadyFor(themeDbEvent)) {
        Box(modifier.fillMaxSize().background(com.anongram.app.core.theme.LocalAnonGramScheme.current.background))
        return
    }
    if (session is com.anongram.app.features.chats.group.GroupChatSession) {
        val groups by com.anongram.app.features.chats.group.data.DbGroupRepository.groupsFlow.collectAsState()
        val trust = com.anongram.app.features.chats.group.crypto.GroupRosterTrust
        val revision by trust.revision.collectAsState()
        val group = groups[session.id]
        val mustVerify = remember(group, revision) {
            group != null && !group.viewerBanned && (trust.requiresCode(group) ||
                (com.anongram.app.features.chats.group.crypto.GroupTrustedInvite.anchor(group.groupId) != null &&
                    trust.verified(group) == null))
        }
        if (mustVerify && group != null) {
            val identity = remember(accountScope) {
                com.anongram.app.features.auth.data.crypto.KeystoreVault(context).loadIdentity()?.publicId
            }
            val owner = group.members.any {
                it.id == identity && it.role == com.anongram.app.features.chats.group.domain.GroupMemberRole.OWNER
            }
            com.anongram.app.features.chats.group.settings.GroupEncryptionScreen(
                group, viewerIsOwner = owner, onBack = onBack, entryOnly = true, onVerified = {}
            )
            return
        }
    }
    val isSavedChat = session.id == SAVED_CHAT_ID
    val initialSavedReturn=remember(accountScope,session.id) {
        if(isSavedChat)SavedJumpBus.restorePosition.value?.takeIf{it.accountScope==accountScope} else null
    }
    val initialSourceJump=remember(accountScope,session.id) {
        SavedJumpBus.pending.value?.takeIf{it.accountScope==accountScope && it.chatId==session.id}
    }
    val initialSourceIndex=initialSourceJump?.let{request->fullState.messages.asReversed().indexOfFirst{it.id==request.messageId}}
        ?.coerceAtLeast(0) ?: 0
    val savedUi = remember(accountScope, session.id) {
        SavedUiState(context.applicationContext,accountScope).apply {
            initialSavedReturn?.let{select(it.collectionKey)}
        }
    }
    val ordinaryListState=rememberLazyListState(initialFirstVisibleItemIndex=initialSourceIndex)
    // Keep one LazyListState per virtual collection. The transition may briefly
    // compose two different histories; sharing one state would attach it to two lists.
    val savedListStates=remember(accountScope,session.id){mutableMapOf<String,LazyListState>()}
    fun savedListFor(key:String): LazyListState=savedListStates.getOrPut(key) {
        val restore=initialSavedReturn?.takeIf{it.collectionKey==key}
        LazyListState(firstVisibleItemIndex=restore?.index ?: 0,firstVisibleItemScrollOffset=restore?.scrollOffset ?: 0)
    }
    val listState=if(isSavedChat)savedListFor(savedUi.scope) else ordinaryListState
    fun stateForSavedScope(key:String): com.anongram.app.features.chats.messages.state.ChatMessagesUiState {
        val messages=savedMessagesFor(fullState.messages,key)
        val visibleIds=messages.mapTo(HashSet(messages.size)){it.id}
        val pins=fullState.pinnedIds.filter{it in visibleIds}
        return fullState.copy(messages=messages,pinnedIds=pins,
            pinnedId=fullState.pinnedId?.takeIf{it in visibleIds} ?: pins.firstOrNull())
    }
    val state=remember(fullState,savedUi.scope,isSavedChat) {
        if(isSavedChat)stateForSavedScope(savedUi.scope) else fullState
    }
    var savedRestorePending by remember(accountScope,session.id) { mutableStateOf(initialSavedReturn) }
    LaunchedEffect(initialSavedReturn) {
        if(initialSavedReturn!=null)SavedJumpBus.consumeRestore(accountScope)
    }
    LaunchedEffect(savedRestorePending,state.messages.size,savedUi.route) {
        val request=savedRestorePending ?: return@LaunchedEffect
        if(!savedUi.isMessageRoute || state.messages.isEmpty())return@LaunchedEffect
        val located=state.messages.asReversed().indexOfFirst{it.id==request.messageId}
        listState.scrollToItem(if(located>=0)located else request.index.coerceIn(0,state.messages.lastIndex),request.scrollOffset)
        savedRestorePending=null
    }
    val savedScope = androidx.compose.runtime.rememberCoroutineScope()
    val savedStrings = SavedI18n.current
    var pendingSavedJump by remember(session.id) { mutableStateOf<String?>(null) }
    var isDirectSourceJump by remember(session.id) { mutableStateOf(false) }
    val pendingJumpRequest by SavedJumpBus.pending.collectAsState()
    LaunchedEffect(session.id, pendingJumpRequest) {
        val request = SavedJumpBus.consume(accountScope,session.id) ?: return@LaunchedEffect
        isDirectSourceJump=true
        viewModel.closeSearch()
        viewModel.clearSelection()
        viewModel.ensureSearchMatchLoaded(request.messageId)
        pendingSavedJump = request.messageId
    }
    LaunchedEffect(pendingSavedJump, state.messages.size) {
        val id = pendingSavedJump ?: return@LaunchedEffect
        val index = state.messages.asReversed().indexOfFirst { it.id == id }
        if (index >= 0) {
            viewModel.highlightMessage(id)
            runCatching {
                if(isDirectSourceJump)listState.scrollToItem(index)
                else listState.animateScrollAndCenterItem(index)
            }
            pendingSavedJump = null
            isDirectSourceJump=false
        }
    }
    val pendingSavedForward by com.anongram.app.features.chats.tools.forward.PendingForwardStore.state.collectAsState()
    LaunchedEffect(isSavedChat,pendingSavedForward) {
        if (isSavedChat && pendingSavedForward?.targetSessionId == SAVED_CHAT_ID) savedUi.select(SAVED_ALL)
    }
    var previousSavedCollection by remember(session.id) { mutableStateOf(savedUi.scope) }
    LaunchedEffect(savedUi.scope) {
        if (isSavedChat && previousSavedCollection != savedUi.scope) {
            viewModel.clearSelection()
            previousSavedCollection = savedUi.scope
        }
    }
    val drawerDrag = savedUi.sidebarDragProgress
    val animatedSidebarProgress=androidx.compose.runtime.key(savedUi.route) {
        animateFloatAsState(
            targetValue=if(isSavedChat) drawerDrag ?: if(savedUi.sidebarOpen)1f else 0f else 0f,
            animationSpec=if(drawerDrag!=null)snap() else spring(),label="savedSidebar").value
    }
    val sidebarProgress = if(isSavedChat && savedUi.isMessageRoute) drawerDrag ?: animatedSidebarProgress else 0f
    val savedGroups by com.anongram.app.features.chats.group.data.InMemoryGroupRepository.groupsFlow.collectAsState()
    fun originProfile(origin: SavedOrigin): IChatSession? {
        val authorId=origin.authorId?.removePrefix("dm_")?.removePrefix("0x")
        val authorSession=authorId?.takeIf{it.isNotBlank()}?.let { id ->
            activeSessions.firstOrNull { it.id == "dm_$id" ||
                (it is com.anongram.app.features.chats.direct.DirectChatSession && it.fingerprint.removePrefix("0x").equals(id,true)) }
        }
        if(authorSession!=null)return authorSession
        val source=activeSessions.firstOrNull{it.id==origin.chatId}
        if(source is com.anongram.app.features.chats.direct.DirectChatSession)return source
        val member=savedGroups[origin.chatId]?.members?.firstOrNull{
            it.id.removePrefix("dm_").equals(authorId,true)
        }
        if(!origin.wasMine && authorId!=null && authorId.length in 32..64 && authorId.all{ch->ch in '0'..'9'||ch.lowercaseChar() in 'a'..'f'}) {
            return com.anongram.app.features.chats.direct.DirectChatSession(id="dm_$authorId",
                title=member?.name ?: origin.authorName ?: origin.chatTitle,fingerprint=authorId,
                lastMessagePreview="",lastMessageEpochMs=0L,avatarUri=member?.avatarUri ?: origin.authorAvatarSpec)
        }
        return source
    }
    val savedActions = if (isSavedChat) SavedOriginActions(
        openProfile = { origin ->
            val peer=originProfile(origin)
            if(peer!=null)savedUi.profile(peer)
            else com.anongram.app.core.ui.AnonToastController.show(savedStrings.unavailable)
        },
        openOriginal = { origin ->
            val target=activeSessions.firstOrNull {it.id==origin.chatId}
            if(target==null) {
                com.anongram.app.core.ui.AnonToastController.show(savedStrings.unavailable)
            } else savedScope.launch {
                val exists=kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    runCatching { com.anongram.app.core.db.schema.chats.ChatsDbDao.hasMessageInChat(target.id,origin.messageId) }.getOrDefault(false)
                }
                if(exists) {
                    val returnPosition=SavedReturnPosition(accountScope,savedUi.scope,
                        state.messages.asReversed().getOrNull(listState.firstVisibleItemIndex)?.id,
                        listState.firstVisibleItemIndex,listState.firstVisibleItemScrollOffset)
                    SavedJumpBus.pending.value=SavedJumpRequest(accountScope,target.id,origin.messageId,returnPosition)
                    onOpenTargetSession(target)
                } else com.anongram.app.core.ui.AnonToastController.show(savedStrings.unavailable)
            }
        },
        title={origin->originProfile(origin)?.title ?: origin.authorName ?: origin.chatTitle},
        sourceAvatar={origin->originProfile(origin)},
        canOpenOriginal={origin->activeSessions.any{it.id==origin.chatId} &&
            com.anongram.app.core.db.schema.chats.ChatsDbDao.hasMessageInChat(origin.chatId,origin.messageId)}
    ) else null
    val density = LocalDensity.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val inputFocusRequester = remember { FocusRequester() }

    var isWallpaperOpen by remember { mutableStateOf(false) }
    var isReplyPreviewOpen by remember { mutableStateOf(false) }
    var isSearchListMode by remember { mutableStateOf(false) }
    var isShortcutPreviewOpen by remember(session.id) { mutableStateOf(false) }
    var savedSearchReturn by remember(session.id) { mutableStateOf<Pair<Int,Int>?>(null) }
    val openSavedSearch = {
        savedSearchReturn=listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset
        savedUi.sidebarOpen=false
        viewModel.openSearch()
    }
    val closeSavedSearch = {
        keyboardController?.hide()
        viewModel.closeSearch()
        isSearchListMode=false
        savedSearchReturn?.let { (index,offset)->
            savedScope.launch { runCatching { listState.scrollToItem(index,offset) } }
        }
        savedSearchReturn=null
    }
    var viewingMediaMessage by remember { mutableStateOf<ChatMessage?>(null) }
    var viewingMediaNewestFirst by remember { mutableStateOf(false) }
    var viewingGeoMessage by remember { mutableStateOf<ChatMessage?>(null) }
    var viewingMediaInitialIndex by remember { mutableIntStateOf(0) }
    var viewingOverrideSingleUri by remember { mutableStateOf<String?>(null) }
    var wasKeyboardOpenBeforeViewer by remember { mutableStateOf(false) }
    var forwardingMessageIds by remember { mutableStateOf<List<String>?>(null) }
    var isReplaceAttachSheetOpen by remember { mutableStateOf(false) }
    var isEditMediaEditorOpen by remember { mutableStateOf(false) }
    var replaceInitialTab by remember { mutableStateOf(AttachTab.GALLERY) }
    var isMusicSheetOpen by remember { mutableStateOf(false) }
    var isFullEditorOpen by remember { mutableStateOf(false) }
    var isUserProfileOpen by remember(session.id) { mutableStateOf(profileEntrySourceId != null) }
    var profileEntryOpenedChat by remember(session.id) { mutableStateOf(false) }
    val isProfileOnlyEntry = profileEntrySourceId != null && !profileEntryOpenedChat
    var isProfileInnerModalOpen by remember { mutableStateOf(false) }
    fun closeProfileToChat() {
        profileEntryOpenedChat = true
        isUserProfileOpen = false
    }
    fun dismissUserProfile() {
        if (isProfileOnlyEntry) onBack() else isUserProfileOpen = false
    }
    var groupMemberProfileId by remember(session.id) { mutableStateOf<String?>(null) }
    var groupProfileInitialScreen by remember(session.id) {
        mutableStateOf(com.anongram.app.features.chats.group.api.GroupSubScreen.PROFILE)
    }
    var isChatThemeSheetOpen by remember { mutableStateOf(false) }
    var isDirectP2pOpen by remember { mutableStateOf(false) }
    LaunchedEffect(session.id, session.fingerprint, isProfileOnlyEntry) {
        if (!isProfileOnlyEntry) viewModel.refreshMessages()
    }
    LaunchedEffect(isSavedChat,savedUi.route) {
        if(isSavedChat && savedUi.route==SavedRoute.CATALOG) {
            // A cached chat VM may still carry search/selection from a prior visit.
            // These hidden states must not disable Back on the catalog root.
            if(fullState.isSearchOpen) viewModel.closeSearch()
            if(fullState.isSelectionMode) viewModel.clearSelection()
            isSearchListMode=false
            keyboardController?.hide()
        }
    }
    var fullTextMessageModal by remember { mutableStateOf<ChatMessage?>(null) }
    var actionMenuAnchorTopY by remember { mutableFloatStateOf(0f) }
    var actionMenuAnchorBottomY by remember { mutableFloatStateOf(0f) }

    val audioController = remember { ChatAudioController.getInstance(context) }
    val isVideoCircleExpanded by remember {
        audioController.state.map { it.currentTrack?.isVideoCircle == true }.distinctUntilChanged()
    }.collectAsState(initial = false)
    val isAudioSheetOpen by remember {
        audioController.state.map { it.isSheetOpen }.distinctUntilChanged()
    }.collectAsState(initial = false)
    val isAudioFullScreenOpen by remember {
        audioController.state.map { it.isFullScreenOpen }.distinctUntilChanged()
    }.collectAsState(initial = false)
    val attachPermissionCoordinator = com.anongram.app.features.chats.attach.permissions.rememberAttachPermissionCoordinator()

    var pendingRecordMode by remember { mutableStateOf<RecordMode?>(null) }
    val recordPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val audioGranted = permissions[Manifest.permission.RECORD_AUDIO] == true ||
            PermissionUtils.hasRecordAudioPermission(context)
        val cameraGranted = permissions[Manifest.permission.CAMERA] == true ||
            PermissionUtils.hasCameraPermission(context)
        val mode = pendingRecordMode
        pendingRecordMode = null
        when {
            mode == RecordMode.VOICE && audioGranted -> viewModel.startRecording(RecordMode.VOICE, context)
            mode == RecordMode.CIRCLE && audioGranted && cameraGranted -> viewModel.startRecording(RecordMode.CIRCLE, context)
            else -> ChatActionBannerBus.show(Icons.Outlined.ErrorOutline, isError = true) {
                it.bannerRecordPermissionRequired
            }
        }
    }

    DisposableEffect(session.id, isProfileOnlyEntry) {
        // Opening a profile is not opening its private conversation. Only
        // activate read receipts once the actual chat content is entered.
        if (!isProfileOnlyEntry) {
            com.anongram.app.features.transfer.MultiDeviceChatSyncManager.setActiveOpenChat(session.id)
            viewModel.onChatScreenEntered()
        }
        onDispose {
            if (!isProfileOnlyEntry) {
                viewModel.onChatScreenExited()
                com.anongram.app.features.transfer.MultiDeviceChatSyncManager.setActiveOpenChat(profileEntrySourceId)
            }
        }
    }

    val voiceLifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(voiceLifecycleOwner, viewModel, isProfileOnlyEntry) {
        val observer=androidx.lifecycle.LifecycleEventObserver { _, event ->
            if(!isProfileOnlyEntry && event==androidx.lifecycle.Lifecycle.Event.ON_PAUSE)
                viewModel.preserveVoiceCapture()
        }
        voiceLifecycleOwner.lifecycle.addObserver(observer)
        onDispose { voiceLifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(session.id, session.fingerprint) {
        if (isSavedChat) return@LaunchedEffect
        val rawPid = when {
            session.id.startsWith("dm_") -> session.id.removePrefix("dm_")
            else -> session.fingerprint.removePrefix("0x")
        }
        while (true) {
            com.anongram.app.features.transfer.MultiDeviceChatSyncManager.refreshSinglePeerProfileFromServer(context, rawPid)
            kotlinx.coroutines.delay(4500L)
        }
    }

    LaunchedEffect(isSavedChat, fullState.messages, savedUi.scope, fullState.isSearchOpen) {
        if(isSavedChat && fullState.isSearchOpen && fullState.searchQuery.isNotBlank()) {
            viewModel.onSavedSearchQueryChange(fullState.searchQuery,savedUi.scope)
        }
    }
    LaunchedEffect(state.isSearchOpen, state.searchQuery) {
        if (!state.isSearchOpen || state.searchQuery.isBlank()) {
            isSearchListMode = false
        }
    }

    LaunchedEffect(state.searchIndex, state.searchMatches, state.messages.size) {
        val currentMatchId = state.searchMatches.getOrNull(state.searchIndex)
        if (currentMatchId != null) {
            val matchIndex = state.messages.asReversed().indexOfFirst { it.id == currentMatchId }
            if (matchIndex >= 0) {
                viewModel.highlightMessage(currentMatchId)
                runCatching { listState.animateScrollAndCenterItem(matchIndex) }
            } else if (!state.isSearchJumping) {
                viewModel.ensureSearchMatchLoaded(currentMatchId)
            }
        }
    }

    val previousMessagesCount = remember(session.id,savedUi.scope) { mutableIntStateOf(state.messages.size) }
    LaunchedEffect(state.messages.size,listState,isProfileOnlyEntry) {
        if (isProfileOnlyEntry) {
            previousMessagesCount.intValue = state.messages.size
            return@LaunchedEffect
        }
        if (previousMessagesCount.intValue > 0 && state.messages.size > previousMessagesCount.intValue) {
            val lastMessage = state.messages.lastOrNull()
            val isOutgoing = lastMessage?.direction == MessageDirection.OUTGOING
            val isNearBottom = listState.firstVisibleItemIndex <= 1
            if (isOutgoing || isNearBottom) {
                if (listState.firstVisibleItemIndex > 12) {
                    listState.scrollToItem(12)
                }
                listState.animateScrollToItem(0)
                if (isNearBottom && !isProfileOnlyEntry) {
                    viewModel.clearUnreadBadge()
                }
            }
        }
        previousMessagesCount.intValue = state.messages.size
    }

    LaunchedEffect(listState, isProfileOnlyEntry) {
        if (isProfileOnlyEntry) return@LaunchedEffect
        snapshotFlow { listState.firstVisibleItemIndex }
            .distinctUntilChanged()
            .collect { idx ->
                if (idx <= 1 && state.unreadBadge > 0) {
                    viewModel.clearUnreadBadge()
                }
            }
    }

    var voiceEditorActive by remember(session.id) { mutableStateOf(false) }
    val hasMessageLocalBackTarget = voiceEditorActive || fullTextMessageModal != null ||
        isFullEditorOpen ||
        state.videoReviewDraft != null ||
        (state.voiceReviewDraft != null && state.editing != null) ||
        state.voiceCaptureBusy ||
        state.expandedVideoCircle != null ||
        isMusicSheetOpen ||
        isReplaceAttachSheetOpen ||
        state.deleteDialogFor != null ||
        forwardingMessageIds != null ||
        viewingMediaMessage != null ||
        isWallpaperOpen ||
        isChatThemeSheetOpen ||
        isReplyPreviewOpen ||
        isSearchListMode ||
        state.isSearchOpen ||
        state.isSelectionMode ||
        state.isEmojiOpen ||
        state.isAttachOpen ||
        state.actionMenuFor != null ||
        state.isNotificationsOpen ||
        state.isKeyCheckOpen ||
        state.editing != null
    val hasChatLocalBackTarget = isShortcutPreviewOpen ||
        ((!isSavedChat || savedUi.isMessageRoute) && hasMessageLocalBackTarget)
    val hasInnerBackTarget = hasChatLocalBackTarget ||
        (isSavedChat && (savedUi.sidebarOpen || savedUi.hasInnerRoute || savedUi.catalogSearching))

    // Only a truly visible conversation owns local send/receive sounds.
    // This is deliberately not the active-chat/read-receipt flag.
    val soundOwner=remember(accountScope,session.id){Any()}
    val soundChatVisible=messageSoundsVisible && !isProfileOnlyEntry && !isUserProfileOpen &&
        groupMemberProfileId==null && viewingMediaMessage==null && viewingGeoMessage==null &&
        !isFullEditorOpen && !isWallpaperOpen && !isChatThemeSheetOpen && !isDirectP2pOpen &&
        !state.isNotificationsOpen && !state.isKeyCheckOpen && !isShortcutPreviewOpen &&
        !isSearchListMode && (!isSavedChat || (savedUi.isMessageRoute && !savedUi.sidebarOpen))
    androidx.compose.runtime.SideEffect {
        com.anongram.app.features.settings.notifications.sound.MessageSoundPlayer.setVisibleChat(
            soundOwner,session.id.takeIf{soundChatVisible})
    }
    DisposableEffect(soundOwner) {
        onDispose {
            com.anongram.app.features.settings.notifications.sound.MessageSoundPlayer.setVisibleChat(soundOwner,null)
        }
    }

    // Publish ownership after every committed composition so outer and inner
    // gesture handlers never intentionally compete for the same Saved page.
    androidx.compose.runtime.SideEffect {
        onChildOverlayOpenChange((isUserProfileOpen && (!isProfileOnlyEntry || isProfileInnerModalOpen)) || viewingMediaMessage!=null || isDirectP2pOpen ||
            isShortcutPreviewOpen || hasInnerBackTarget)
    }

    val focusManager = LocalFocusManager.current

    BackHandler(enabled = hasInnerBackTarget) {
        when {
            voiceEditorActive -> { focusManager.clearFocus(); keyboardController?.hide(); voiceEditorActive=false }
            isShortcutPreviewOpen -> isShortcutPreviewOpen=false
            isSavedChat && !savedUi.isMessageRoute -> {
                if(savedUi.catalogSearching)keyboardController?.hide()
                savedUi.back(onBack)
            }
            fullTextMessageModal != null -> fullTextMessageModal = null
            isFullEditorOpen -> isFullEditorOpen = false
            state.videoReviewDraft != null -> viewModel.discardVideoReview()
            state.voiceReviewDraft != null && state.editing != null -> viewModel.discardVoiceReview()
            state.voiceCaptureBusy -> Unit
            state.expandedVideoCircle != null -> viewModel.closeExpandedVideoCircle()
            isMusicSheetOpen -> isMusicSheetOpen = false
            isReplaceAttachSheetOpen -> isReplaceAttachSheetOpen = false
            state.deleteDialogFor != null -> viewModel.dismissDeleteDialog()
            forwardingMessageIds != null -> forwardingMessageIds = null
            viewingMediaMessage != null -> {
                viewingMediaMessage = null
                viewingOverrideSingleUri = null
                wasKeyboardOpenBeforeViewer = false
            }
            isChatThemeSheetOpen -> isChatThemeSheetOpen = false
            isWallpaperOpen -> isWallpaperOpen = false
            isReplyPreviewOpen -> isReplyPreviewOpen = false
            isSearchListMode -> isSearchListMode = false
            state.isSearchOpen -> if(isSavedChat)closeSavedSearch() else viewModel.closeSearch()
            state.isSelectionMode -> viewModel.clearSelection()
            state.isEmojiOpen -> viewModel.closeEmojiPanel()
            state.isAttachOpen -> viewModel.closeAttach()
            state.actionMenuFor != null -> viewModel.closeActionMenu()
            state.isNotificationsOpen -> viewModel.closeNotifications()
            state.isKeyCheckOpen -> viewModel.closeKeyCheck()
            state.editing != null -> viewModel.cancelEdit()
            isSavedChat -> {
                if(savedUi.catalogSearching)keyboardController?.hide()
                savedUi.back(onBack)
            }
            else -> onBack()
        }
    }

    val imeMetrics = rememberChatImeMetrics(state, isReplaceAttachOpen = isReplaceAttachSheetOpen)
    var videoAudioLevel by remember(session.id) { androidx.compose.runtime.mutableFloatStateOf(0f) }
    val isCircleOverlayActive = state.recording.mode == RecordMode.CIRCLE || state.videoReviewDraft != null
    val globalScheme = com.anongram.app.core.theme.LocalAnonGramScheme.current
    val liveGroupsMap by com.anongram.app.features.chats.group.data.DbGroupRepository.groupsFlow.collectAsState()
    val isGroupSession = session is com.anongram.app.features.chats.group.GroupChatSession
    val activeGroupForScreen = if (isGroupSession) liveGroupsMap[session.id] else null
    val perChatSpec = chatThemeSnapshot.themes[session.id].takeIf { chatThemeSnapshot.scope == accountScope }
    val groupAppearance = activeGroupForScreen?.appearance
    val groupScheme = remember(groupAppearance?.chatTheme, globalScheme.isDark) {
        groupAppearance?.let { com.anongram.app.features.chats.group.settings.resolveGroupChatScheme(it, globalScheme.isDark) }
    }
    val scheme = remember(perChatSpec, globalScheme, groupScheme, isGroupSession, session.id, session.title) {
        if (isGroupSession) {
            groupScheme ?: globalScheme
        } else {
            perChatSpec?.let {
                com.anongram.app.core.theme.ThemePaletteEngine.buildScheme("chat_${session.id}", session.title, it)
            } ?: globalScheme
        }
    }

    val videoReviewKey = state.videoReviewDraft?.uri
    var isVideoReviewPlaying by remember(videoReviewKey) { mutableStateOf(false) }
    var videoReviewDurationMs by remember(videoReviewKey) { mutableLongStateOf(1000L) }
    var videoReviewProgress by remember(videoReviewKey) { mutableFloatStateOf(0f) }
    var videoReviewTrimStart by remember(videoReviewKey) { mutableFloatStateOf(0f) }
    var videoReviewTrimEnd by remember(videoReviewKey) { mutableFloatStateOf(1f) }
    var videoReviewSeekCount by remember(videoReviewKey) { mutableIntStateOf(0) }
    var videoReviewSeekTrigger by remember(videoReviewKey) { mutableStateOf<Pair<Int, Float>?>(null) }

    val snapshotRegistry = rememberMessageSnapshotRegistry()
    snapshotRegistry.isCaptureArmed = state.actionMenuFor != null ||
        state.isSelectionMode ||
        !state.deleteDialogFor.isNullOrEmpty() ||
        viewingMediaMessage != null

    // The global palette is already animated by AnonGramTheme. Only a
    // genuine per-chat override needs its own animation.
    val effectiveScheme = if (groupScheme != null || (!isGroupSession && perChatSpec != null)) com.anongram.app.core.theme.rememberLiveRainbowScheme(scheme) else scheme
    val revealedSpoilersMap = remember(session.id) { androidx.compose.runtime.mutableStateMapOf<String, Set<Int>>() }
    val myPublicIdForScreen = remember(context) {
        com.anongram.app.features.auth.data.crypto.KeystoreVault(context).loadIdentity()
            ?.publicId?.trim()?.lowercase().orEmpty()
    }
    val myRoleInGroup = remember(activeGroupForScreen, myPublicIdForScreen) {
        activeGroupForScreen?.members?.firstOrNull {
            it.id.trim().lowercase().removePrefix("dm_") == myPublicIdForScreen
        }?.role
    }
    val groupDeviceRestricted = activeGroupForScreen?.deliveryDevices == "MASTER_ONLY" &&
        !com.anongram.app.features.auth.data.crypto.KeystoreVault(context).isMasterDevice()
    val groupSendDeadlines by com.anongram.app.features.transfer.MultiDeviceChatSyncManager.groupSendDeadlines.collectAsState()
    val groupSendDeadline = groupSendDeadlines[myPublicIdForScreen to session.id] ?: 0L
    val slowModeSecondsLeft by androidx.compose.runtime.produceState(0L, groupSendDeadline, activeGroupForScreen?.slowModeSeconds, myRoleInGroup) {
        value = 0L
        if ((activeGroupForScreen?.slowModeSeconds ?: 0) == 0 ||
            myRoleInGroup != com.anongram.app.features.chats.group.domain.GroupMemberRole.MEMBER) return@produceState
        while (true) {
            val ms = groupSendDeadline - android.os.SystemClock.elapsedRealtime()
            value = ((ms + 999L) / 1000L).coerceAtLeast(0L)
            if (value == 0L) break
            kotlinx.coroutines.delay(250)
        }
    }
    val effectivePermsForScreen = remember(activeGroupForScreen, myPublicIdForScreen) {
        activeGroupForScreen?.let {
            com.anongram.app.features.chats.group.data.DbGroupRepository.effectivePermissionsFor(it, myPublicIdForScreen)
        }
    }
    val isProtectContentRestricted = isGroupSession &&
        (activeGroupForScreen?.protectContent == true || effectivePermsForScreen?.restrictCopyForward == true)
    val isScreenshotBlockedForScreen = isGroupSession &&
        (activeGroupForScreen?.protectContent == true || activeGroupForScreen?.permissions?.blockScreenshots == true ||
            effectivePermsForScreen?.blockScreenshots == true)

    com.anongram.app.core.ui.SecureWindowCapture(isScreenshotBlockedForScreen, blurOnBackground = true)

    CompositionLocalProvider(
        com.anongram.app.core.theme.LocalAnonGramScheme provides effectiveScheme,
        LocalMessageSnapshotRegistry provides snapshotRegistry,
        com.anongram.app.features.chats.ui.components.bubble.LocalChatRevealedSpoilers provides revealedSpoilersMap,
        com.anongram.app.features.chats.ui.components.LocalChatProtectContent provides isProtectContentRestricted,
        com.anongram.app.features.chats.ui.components.LocalChatCanPin provides (
            !isGroupSession || effectivePermsForScreen?.pinMessages == true
        ),
        LocalSavedOriginActions provides savedActions
    ) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .savedSidebarOpenGesture(savedUi,isSavedChat && savedUi.isMessageRoute &&
                !savedUi.sidebarOpen && !state.isSelectionMode && !state.isSearchOpen && !isShortcutPreviewOpen)
            .background(effectiveScheme.background)
    ) {
    val peerProfileContent: @Composable (IChatSession, () -> Unit, (Boolean) -> Unit) -> Unit =
        { requested, back, inner ->
            val existing = profileSessions.firstOrNull { candidate ->
                candidate.id == requested.id ||
                    (candidate is com.anongram.app.features.chats.direct.DirectChatSession &&
                     requested is com.anongram.app.features.chats.direct.DirectChatSession &&
                     com.anongram.app.features.chats.direct.PeerPresenceStore.matchesPeer(candidate.id, requested.fingerprint))
            }
            if (existing != null && peerViewModel != null && existing.id != session.id) {
                val targetViewModel = peerViewModel(existing.id)
                androidx.compose.runtime.key(existing.id) {
                    ChatScreen(
                        session = existing,
                        viewModel = targetViewModel,
                        onBack = back,
                        activeSessions = activeSessions,
                        onOpenTargetSession = onOpenTargetSession,
                        onOpenDirectPeer = onOpenDirectPeer,
                        onChildOverlayOpenChange = inner,
                        peerViewModel = peerViewModel,
                        profileSessions = profileSessions,
                        profileEntrySourceId = if (isProfileOnlyEntry) profileEntrySourceId ?: session.id else session.id,
                        messageSoundsVisible=messageSoundsVisible
                    )
                }
            } else {
                // Group member without an existing DM: use the full profile,
                // but do not fabricate a chat or offer unavailable chat actions.
                com.anongram.app.features.chats.user_profile.api.UserProfileScreen(
                    session = requested,
                    messages = emptyList(),
                    selfDestruct = com.anongram.app.features.chats.messages.state.SelfDestruct.OFF,
                    onBack = back,
                    onOpenChat = {
                        if (existing != null) onOpenTargetSession(existing)
                        else onOpenDirectPeer(requested.title, requested.fingerprint, onOpenTargetSession)
                    },
                    hasChatActions = false,
                    onToggleMute = {},
                    onSetSelfDestruct = {},
                    onOpenKeyVerification = {},
                    onOpenMediaMessage = { _, _ -> },
                    activeSessions = activeSessions,
                    onShareContactToChats = { targets, comment ->
                        viewModel.sendContactToChats(targets.map { it.id }, requested.title, requested.fingerprint, comment)
                    },
                    onInnerModalOpenChange = inner
                )
            }
        }

    val chatContent: @Composable (String) -> Unit = { renderScope ->
    val isActiveScope=!isSavedChat || renderScope==savedUi.scope
    val renderState=if(isActiveScope)state else remember(fullState,renderScope) {
        stateForSavedScope(renderScope).copy(selection=emptySet(),isSearchOpen=false,
            searchMatches=emptyList(),searchQuery="",actionMenuFor=null)
    }
    val renderListState=if(isSavedChat)savedListFor(renderScope) else listState
    val hiddenGroupEvents = activeGroupForScreen?.hiddenChatEvents.orEmpty()
    val state = remember(renderState, hiddenGroupEvents) {
        if (hiddenGroupEvents.isEmpty()) renderState else renderState.copy(
            messages = renderState.messages.filterNot { message ->
                message.isSystemEvent && message.serviceAction != "GROUP_GREETING" &&
                    com.anongram.app.features.chats.group.domain.GroupChatEventCategory.forAction(message.serviceAction) in hiddenGroupEvents
            }
        )
    }
    val listState=renderListState
    val animSettings by com.anongram.app.features.settings.animations.data.AnimationsSettingsStore.state.collectAsState()
    val hasSavedSources=remember(state.messages,isSavedChat) { isSavedChat && state.messages.any{it.savedOrigin!=null} }
    val savedArrowHaze=remember(renderScope,hasSavedSources,animSettings.glassBlurEnabled) {
        if(hasSavedSources && animSettings.glassBlurEnabled)HazeState() else null
    }
    val recordingGlassActive = isActiveScope && (state.recording.mode == RecordMode.VOICE ||
        state.voiceReviewDraft != null || state.voiceCaptureBusy)
    val recordingHaze = remember(renderScope, recordingGlassActive, animSettings.glassBlurEnabled) {
        if (recordingGlassActive && animSettings.glassBlurEnabled) HazeState() else null
    }
    Box(Modifier.fillMaxSize().graphicsLayer { translationX = if(isActiveScope)-size.width*.62f*sidebarProgress else 0f }) {
        val groupWallpaperOverride = remember(groupAppearance) {
            groupAppearance?.let { com.anongram.app.features.chats.group.settings.resolveGroupWallpaper(it) }
        }
        WallpaperBackground(
            chatId = groupAppearance?.let {
                com.anongram.app.features.chats.group.settings.groupWallpaperChatId(session.id, it)
            } ?: session.id,
            previewWallpaper = groupWallpaperOverride,
            blurOverride = groupAppearance?.wallpaperBlur,
            adaptWallpaperPolarity = false,
            modifier = Modifier
                .matchParentSize()
                .then(if (isCircleOverlayActive || isReplyPreviewOpen) Modifier.blur(22.dp) else Modifier)
                .then(if(savedArrowHaze!=null)Modifier.hazeSource(state=savedArrowHaze) else Modifier)
                .then(if(recordingHaze!=null)Modifier.hazeSource(state=recordingHaze) else Modifier)
        )

        CompositionLocalProvider(LocalSavedArrowHaze provides savedArrowHaze) {
        ChatMessagesBody(
            session = session,
            state = state,
            viewModel = viewModel,
            listState = listState,
            audioController = audioController,
            inputFocusRequester = inputFocusRequester,
            isCircleOverlayActive = isCircleOverlayActive,
            isVideoCircleExpanded = isVideoCircleExpanded,
            isKeyboardVisible = imeMetrics.isKeyboardVisible,
            isSearchListMode = isSearchListMode,
            bottomDockSpacePx = imeMetrics.bottomDockSpacePx,
            topListPadding = imeMetrics.topListPadding,
            bottomListPadding = imeMetrics.bottomListPadding,
            onCloseSearchListMode = { isSearchListMode = false },
            onOpenActionMenu = { message, topY, bottomY ->
                actionMenuAnchorTopY = topY
                actionMenuAnchorBottomY = bottomY
                viewModel.openActionMenu(message)
            },
            onOpenMediaViewer = { message, initialIndex, overrideUri ->
                wasKeyboardOpenBeforeViewer = imeMetrics.isKeyboardVisible
                if (imeMetrics.isKeyboardVisible) keyboardController?.hide()
                viewingOverrideSingleUri = overrideUri
                viewingMediaInitialIndex = initialIndex
                viewingMediaNewestFirst = false
                viewingMediaMessage = message
            },
            onOpenDirectPeer = onOpenDirectPeer,
            onOpenGroupMember = { memberId ->
                groupMemberProfileId = memberId
                groupProfileInitialScreen = com.anongram.app.features.chats.group.api.GroupSubScreen.MEMBER_PROFILE
                isUserProfileOpen = true
            },
            onOpenTargetSession = onOpenTargetSession,
            onStartForward = { ids -> forwardingMessageIds = ids },
            onOpenFullTextMessage = { msg -> fullTextMessageModal = msg },
            onOpenGeoViewer = { msg ->
                if (imeMetrics.isKeyboardVisible) keyboardController?.hide()
                viewingGeoMessage = msg
            },
            modifier = Modifier.fillMaxSize().then(if(recordingHaze!=null)Modifier.hazeSource(state=recordingHaze) else Modifier)
        )
        }

        val liveGroupsMap by com.anongram.app.features.chats.group.data.InMemoryGroupRepository.groupsFlow.collectAsState()
        val liveGroupMembersCount = if (session is com.anongram.app.features.chats.group.GroupChatSession) {
            liveGroupsMap[session.id]?.members?.size ?: session.memberCount
        } else 0

        if (session is com.anongram.app.features.chats.group.GroupChatSession &&
            activeGroupForScreen?.viewerBanned != true &&
            state.messages.none { !it.isSystemEvent && it.serviceAction == null } &&
            liveGroupMembersCount <= 1
        ) {
            com.anongram.app.features.chats.group.chat.GroupChatEmptyWelcomeCard(
                modifier = Modifier
                    .align(Alignment.Center)
                    .zIndex(0.5f)
            )
        }

        if (isCircleOverlayActive) {
            VideoCircleRecordOverlay(
                recordingState = state.recording,
                onAudioLevel = { videoAudioLevel=it },
                isKeyboardVisible = imeMetrics.effectiveKeyboardVisible,
                bottomInputTopDp = with(density) { imeMetrics.bottomInputTopPx(density).toDp() },
                reviewVideo = state.videoReviewDraft,
                isReviewPlaying = isVideoReviewPlaying,
                reviewProgress = videoReviewProgress,
                reviewTrimStart = videoReviewTrimStart,
                reviewTrimEnd = videoReviewTrimEnd,
                reviewSeekTrigger = videoReviewSeekTrigger,
                onToggleReviewPlay = { isVideoReviewPlaying = !isVideoReviewPlaying },
                onReviewDurationReady = { dur -> videoReviewDurationMs = dur },
                onReviewProgressChange = { prog -> videoReviewProgress = prog },
                onReviewPlayingChange = { playing -> isVideoReviewPlaying = playing },
                onCancel = {
                    if (state.videoReviewDraft != null) {
                        viewModel.discardVideoReview()
                    } else {
                        viewModel.cancelRecording()
                    }
                },
                onSend = viewModel::stopLockedRecording,
                onToggleLock = viewModel::lockRecording,
                onPauseReview = viewModel::pauseVoiceRecordingToDraft,
                onPauseVideoReview = { uri, dur -> viewModel.pauseVideoRecordingToDraft(uri, dur) },
                onSendVideo = { uri, dur -> viewModel.sendVideoCircle(uri, dur) },
                modifier = Modifier.zIndex(2f)
            )
        }

        androidx.compose.runtime.LaunchedEffect(Unit) {
            com.anongram.app.features.chats.user_profile.data.BlockedUsersStore.ensureInitialized(context)
        }
        val blockedIds by com.anongram.app.features.chats.user_profile.data.BlockedUsersStore.blockedIds.collectAsState()
        val isPeerBlocked = com.anongram.app.features.chats.user_profile.data.BlockedUsersStore.isBlockedIn(
            snapshot = blockedIds,
            rawPeerId = session.id,
            fallbackFingerprint = session.fingerprint
        )
        val peerStates by com.anongram.app.features.chats.direct.PeerPresenceStore.peerStates.collectAsState()
        val remotePeer = com.anongram.app.features.chats.direct.PeerPresenceStore.getPeerState(
            rawPeerId = session.id,
            fallbackFingerprint = session.fingerprint,
            snapshot = peerStates
        )
        val isBlockedByPeer = remotePeer.isBlockedByPeer
        val deletedIds by com.anongram.app.features.chats.direct.DeletedAccountsStore.deletedIds.collectAsState()
        val isPeerDeleted = com.anongram.app.features.chats.direct.DeletedAccountsStore.normalize(session.id) in deletedIds ||
            com.anongram.app.features.chats.direct.DeletedAccountsStore.normalize(session.fingerprint) in deletedIds ||
            com.anongram.app.features.chats.direct.DeletedAccountsStore.normalize(remotePeer.publicId) in deletedIds

        if (isPeerDeleted) {
            val lang by com.anongram.app.core.i18n.LanguageSettingsStore.language.collectAsState()
            val deletedLabel = if (lang == com.anongram.app.core.i18n.AppLanguage.RU) {
                "Аккаунт удалён"
            } else {
                "Account deleted"
            }
            Box(
                modifier = Modifier
                    .zIndex(3f)
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .safeNavigationBarPadding()
                    .padding(horizontal = 12.dp, vertical = 10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .clip(RoundedCornerShape(26.dp))
                        .background(scheme.card.copy(alpha = 0.78f))
                        .border(0.7.dp, scheme.islandBorder, RoundedCornerShape(26.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = deletedLabel,
                        color = scheme.textSecondary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        } else if (isPeerBlocked) {
            val lang by com.anongram.app.core.i18n.LanguageSettingsStore.language.collectAsState()
            val unblockLabel = remember(lang) {
                com.anongram.app.features.chats.user_profile.i18n.UserProfileI18n.forLanguage(lang).unblockButton
            }
            Box(
                modifier = Modifier
                    .zIndex(3f)
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .safeNavigationBarPadding()
                    .padding(horizontal = 12.dp, vertical = 10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .clip(RoundedCornerShape(26.dp))
                        .background(scheme.card.copy(alpha = 0.78f))
                        .border(0.7.dp, scheme.islandBorder, RoundedCornerShape(26.dp))
                        .clickable {
                            com.anongram.app.features.chats.user_profile.data.BlockedUsersStore.unblock(context, session.id)
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = unblockLabel,
                        color = scheme.accent,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        } else if (isBlockedByPeer) {
            val lang by com.anongram.app.core.i18n.LanguageSettingsStore.language.collectAsState()
            val restrictedLabel = if (lang == com.anongram.app.core.i18n.AppLanguage.RU) {
                "Пользователь ограничил получение сообщений"
            } else {
                "User restricted messages"
            }
            Box(
                modifier = Modifier
                    .zIndex(3f)
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .safeNavigationBarPadding()
                    .padding(horizontal = 12.dp, vertical = 10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .clip(RoundedCornerShape(26.dp))
                        .background(scheme.card.copy(alpha = 0.78f))
                        .border(0.7.dp, scheme.islandBorder, RoundedCornerShape(26.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = restrictedLabel,
                        color = scheme.textSecondary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        } else if (!com.anongram.app.features.settings.devices.remote.data.LocalDevicePermissionsStore.state.collectAsState().value.canSend) {
            val restrictedSendingLabel = com.anongram.app.features.settings.devices.remote.i18n.RemoteControlI18n.current.restrictedSendingBanner
            Box(
                modifier = Modifier
                    .zIndex(3f)
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .safeNavigationBarPadding()
                    .padding(horizontal = 12.dp, vertical = 10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .clip(RoundedCornerShape(26.dp))
                        .background(scheme.card.copy(alpha = 0.88f))
                        .border(0.7.dp, scheme.islandBorder, RoundedCornerShape(26.dp))
                        .padding(horizontal = 14.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = restrictedSendingLabel,
                        color = scheme.textSecondary,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1
                    )
                }
            }
        } else {
            val pendingForward by com.anongram.app.features.chats.tools.forward.PendingForwardStore.state.collectAsState()
            val activePending = pendingForward?.takeIf { it.targetSessionId == session.id }
            var isPendingForwardPreviewOpen by remember(session.id) { mutableStateOf(false) }
            val groupDetailForInput = if (session is com.anongram.app.features.chats.group.GroupChatSession) {
                com.anongram.app.features.chats.group.data.DbGroupRepository.groupsFlow.collectAsState().value[session.id]
            } else null
            val myPidForInput = remember {
                com.anongram.app.core.db.AnonGramEncryptedDb.getAppContextOrNull()
                    ?.let { com.anongram.app.features.auth.data.crypto.KeystoreVault(it).loadIdentity()?.publicId }
                    .orEmpty()
            }
            val effectiveGroupPerms = remember(groupDetailForInput, myPidForInput) {
                groupDetailForInput?.let {
                    com.anongram.app.features.chats.group.data.DbGroupRepository.effectivePermissionsFor(it, myPidForInput)
                }
            }
            val groupStrings = com.anongram.app.features.chats.group.i18n.GroupI18n.current
            val rosterTrust = com.anongram.app.features.chats.group.crypto.GroupRosterTrust
            val rosterRevision by rosterTrust.revision.collectAsState()
            val groupAwaitingRoster = remember(session.id, groupDetailForInput, myPidForInput, rosterRevision) {
                session is com.anongram.app.features.chats.group.GroupChatSession &&
                    groupDetailForInput?.let(rosterTrust::current)?.let { roster ->
                        val device = com.anongram.app.core.db.AnonGramEncryptedDb.getAppContextOrNull()?.let {
                            com.anongram.app.features.auth.data.crypto.KeystoreVault(it).loadDeviceIdHex()
                        }
                        device != null && roster.key(myPidForInput, device) != null
                    } != true
            }
            val allowGroupText = effectiveGroupPerms?.sendText ?: true
            val allowGroupStickers = effectiveGroupPerms?.sendStickersAndGifs ?: true
            val allowGroupAttach = if (effectiveGroupPerms != null) {
                effectiveGroupPerms.sendPhotos ||
                    effectiveGroupPerms.sendVideos ||
                    effectiveGroupPerms.sendMusic ||
                    effectiveGroupPerms.sendFiles ||
                    effectiveGroupPerms.sendContactsAndGeo
            } else true
            val allowGroupVoice = isSavedChat || if (effectiveGroupPerms != null) effectiveGroupPerms.sendVoiceMessages else remotePeer.allowVoice
            val allowGroupVideo = isSavedChat || if (effectiveGroupPerms != null) effectiveGroupPerms.sendVideoMessages else remotePeer.allowVideo
            val canSendAnythingInGroup = allowGroupText || allowGroupStickers || allowGroupAttach || allowGroupVoice || allowGroupVideo

            LaunchedEffect(allowGroupAttach, allowGroupText, allowGroupStickers) {
                if (!allowGroupAttach && state.isAttachOpen) {
                    viewModel.closeAttach()
                }
                if (!allowGroupText && !allowGroupStickers && state.isEmojiOpen) {
                    viewModel.closeEmojiPanel()
                }
            }

            if (isSavedChat && renderScope != SAVED_ALL && renderScope != SAVED_NOTES && state.editing == null) {
                // A source collection is a private history view, never a conversation with its author.
            } else if (groupDetailForInput?.viewerBanned == true || groupDeviceRestricted || groupAwaitingRoster || !canSendAnythingInGroup || slowModeSecondsLeft > 0) {
                Box(
                    modifier = Modifier
                        .zIndex(3f)
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .safeNavigationBarPadding()
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp)
                            .clip(RoundedCornerShape(26.dp))
                            .background(scheme.card.copy(alpha = 0.88f))
                            .border(0.7.dp, scheme.islandBorder, RoundedCornerShape(26.dp))
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = when {
                                groupDetailForInput?.viewerBanned == true -> groupStrings.groupYouAreBanned
                                groupDeviceRestricted -> groupStrings.groupMasterOnlyHere
                                groupAwaitingRoster -> groupStrings.rosterReadOnly
                                slowModeSecondsLeft > 0 -> String.format(groupStrings.slowModeWaitToast, slowModeSecondsLeft)
                                else -> groupStrings.groupMessagingRestrictedBanner
                            },
                            color = scheme.textSecondary,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Medium,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center
                        )
                    }
                }
            } else {
                CompositionLocalProvider(com.anongram.app.features.chats.input.recording.LocalRecordingHaze provides recordingHaze) {
                ChatInputDock(
                    state = state,
                    peerName = session.title,
                    viewModel = viewModel,
                    listState = listState,
                    imeMetrics = imeMetrics,
                    inputFocusRequester = inputFocusRequester,
                    isSearchListMode = isSearchListMode,
                    onToggleSearchListMode = { isSearchListMode = !isSearchListMode },
                    isVideoReviewPlaying = isVideoReviewPlaying,
                    videoReviewProgress = videoReviewProgress,
                    videoReviewDurationMs = videoReviewDurationMs,
                    videoReviewTrimStart = videoReviewTrimStart,
                    videoReviewTrimEnd = videoReviewTrimEnd,
                    onToggleVideoReviewPlay = { isVideoReviewPlaying = !isVideoReviewPlaying },
                    onSeekVideoReview = { frac ->
                        videoReviewProgress = frac
                        videoReviewSeekCount += 1
                        videoReviewSeekTrigger = videoReviewSeekCount to frac
                    },
                    onVideoTrimStartChange = { start -> videoReviewTrimStart = start },
                    onVideoTrimEndChange = { end -> videoReviewTrimEnd = end },
                    onFinishVideoReviewSend = {
                        viewModel.sendVideoReview(context, videoReviewTrimStart, videoReviewTrimEnd)
                    },
                    onOpenFullEditor = { isFullEditorOpen = true },
                    onOpenReplyPreview = { isReplyPreviewOpen = true },
                    onOpenReplaceAttach = { tab ->
                        when (tab) {
                            AttachTab.GALLERY, AttachTab.FILE -> {
                                attachPermissionCoordinator.requestSingle(
                                    com.anongram.app.features.chats.attach.permissions.AttachPermissionStep.GALLERY
                                ) {
                                    replaceInitialTab = tab
                                    isReplaceAttachSheetOpen = true
                                }
                            }
                            AttachTab.MUSIC -> {
                                attachPermissionCoordinator.requestSingle(
                                    com.anongram.app.features.chats.attach.permissions.AttachPermissionStep.MUSIC
                                ) {
                                    replaceInitialTab = tab
                                    isReplaceAttachSheetOpen = true
                                }
                            }
                            else -> {
                                replaceInitialTab = tab
                                isReplaceAttachSheetOpen = true
                            }
                        }
                    },
                    onEditMediaAttachment = {
                        isEditMediaEditorOpen = true
                    },
                    onRequestRecordPermissions = { mode, perms ->
                        pendingRecordMode = mode
                        recordPermissionLauncher.launch(perms)
                    },
                    pendingForward = activePending,
                    onPendingForwardClick = { isPendingForwardPreviewOpen = true },
                    onCancelPendingForward = {
                        com.anongram.app.features.chats.tools.forward.PendingForwardStore.clear()
                    },
                    onSendPendingForward = {
                        val currentPending = activePending ?: return@ChatInputDock
                        val msgs = currentPending.activeItems.map { it.resolvedMessage }
                        com.anongram.app.features.chats.tools.forward.PendingForwardStore.clear()
                        if (msgs.isNotEmpty()) {
                            viewModel.sendForwardedMessages(msgs, currentPending.sourceSession, currentPending.activeItems.map { it.key })
                        }
                    },
                    allowText = allowGroupText,
                    allowStickers = allowGroupStickers,
                    allowAttach = allowGroupAttach,
                    allowVoice = allowGroupVoice,
                    allowVideo = allowGroupVideo,
                    textRestrictedPlaceholder = groupStrings.groupTextRestrictedPlaceholder,
                    voiceEditorActive = voiceEditorActive,
                    videoAudioLevel = videoAudioLevel,
                    onVoiceEditorActiveChange = { voiceEditorActive=it },
                    modifier = Modifier
                        .zIndex(3f)
                        .align(Alignment.BottomCenter)
                )
                }
            }

            if (isPendingForwardPreviewOpen && activePending != null) {
                Box(modifier = Modifier.fillMaxSize().zIndex(12f)) {
                    com.anongram.app.features.chats.tools.forward.ForwardPreviewOverlay(
                        chatId = session.id,
                        pending = activePending,
                        peerName = session.title,
                        onToggleItem = { key ->
                            val emptied = com.anongram.app.features.chats.tools.forward.PendingForwardStore.toggleInclude(key)
                            if (emptied) {
                                isPendingForwardPreviewOpen = false
                            }
                        },
                        onCancelAll = {
                            isPendingForwardPreviewOpen = false
                            com.anongram.app.features.chats.tools.forward.PendingForwardStore.clear()
                        },
                        onDismiss = { isPendingForwardPreviewOpen = false }
                    )
                }
            }
        }

        val scrimHeight = if (state.pinnedMessage != null && !state.isSearchOpen && !state.isSelectionMode) {
            144.dp
        } else {
            100.dp
        }
        ChatHeaderScrim(
            listState = listState,
            scrimHeight = scrimHeight,
            isBlurred = isCircleOverlayActive,
            modifier = Modifier
                .zIndex(1f)
                .align(Alignment.TopCenter)
        )

        var showGroupAddBanner by remember(session.id) { mutableStateOf(true) }

        ChatFloatingTopHeader(
            session = session,
            state = state,
            viewModel = viewModel,
            listState = listState,
            audioController = audioController,
            inputFocusRequester = inputFocusRequester,
            isCircleOverlayActive = isCircleOverlayActive,
            onBack = { if (isSavedChat) savedUi.back(onBack) else onBack() },
            savedHeader = if (isSavedChat) {
                { SavedHeader(savedUi,fullState.messages,activeSessions,state.isSearchOpen,state.searchQuery,
                    {viewModel.onSavedSearchQueryChange(it,renderScope)},openSavedSearch,closeSavedSearch,
                    onBack={savedUi.back(onBack)},collectionKey=renderScope) }
            } else null,
            onCycleWallpaper = {
                if (isGroupSession) {
                    groupProfileInitialScreen = com.anongram.app.features.chats.group.api.GroupSubScreen.APPEARANCE
                    isUserProfileOpen = true
                } else {
                    attachPermissionCoordinator.openWallpaperFlow { isWallpaperOpen = true }
                }
            },
            onOpenChatTheme = {
                if (isGroupSession) {
                    groupProfileInitialScreen = com.anongram.app.features.chats.group.api.GroupSubScreen.APPEARANCE
                    isUserProfileOpen = true
                } else {
                    isChatThemeSheetOpen = true
                }
            },
            onStartForward = { ids -> forwardingMessageIds = ids },
            onOpenMusicSheet = {
                isMusicSheetOpen = true
                audioController.openSheet()
            },
            onOpenProfile = {
                if (activeGroupForScreen?.viewerBanned != true) {
                    groupProfileInitialScreen = com.anongram.app.features.chats.group.api.GroupSubScreen.PROFILE
                    isUserProfileOpen = true
                }
            },
            onOpenDirectP2p = { isDirectP2pOpen = true },
            modifier = Modifier
                .zIndex(1f)
                .align(Alignment.TopCenter)
        )

        if (session is com.anongram.app.features.chats.group.GroupChatSession &&
            showGroupAddBanner &&
            liveGroupMembersCount <= 1 &&
            !state.isSearchOpen &&
            !state.isSelectionMode
        ) {
            com.anongram.app.features.chats.group.chat.GroupAddMembersBanner(
                onAddMembersClick = {
                    groupProfileInitialScreen = com.anongram.app.features.chats.group.api.GroupSubScreen.ADD_MEMBERS
                    isUserProfileOpen = true
                },
                onDismiss = { showGroupAddBanner = false },
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .zIndex(1.5f)
                    .safeStatusBarPadding()
                    .padding(top = 60.dp)
            )
        }

        if (session is com.anongram.app.features.chats.group.GroupChatSession &&
            !state.isSearchOpen &&
            !state.isSelectionMode
        ) {
            val liveGroup = liveGroupsMap[session.id]
            val reqCount = liveGroup?.pendingJoinRequests?.size ?: 0
            val myPid = remember {
                val ctx = com.anongram.app.core.db.AnonGramEncryptedDb.getAppContextOrNull()
                if (ctx != null) com.anongram.app.features.auth.data.crypto.KeystoreVault(ctx).loadIdentity()?.publicId?.trim()?.lowercase().orEmpty() else ""
            }
            val isPriv = liveGroup?.members?.firstOrNull {
                it.id.trim().lowercase().removePrefix("dm_") == myPid
            }?.let {
                it.role == com.anongram.app.features.chats.group.domain.GroupMemberRole.OWNER ||
                    it.role == com.anongram.app.features.chats.group.domain.GroupMemberRole.ADMIN
            } ?: false
            if (isPriv && reqCount > 0) {
                val isRu = com.anongram.app.core.i18n.LanguageSettingsStore.language.collectAsState().value !=
                    com.anongram.app.core.i18n.AppLanguage.EN
                val bannerText = if (isRu) "Заявки на вступление ($reqCount)" else "Join Requests ($reqCount)"
                Row(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .zIndex(1.6f)
                        .safeStatusBarPadding()
                        .padding(top = 62.dp, start = 14.dp, end = 14.dp)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(scheme.card.copy(alpha = 0.96f))
                        .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(18.dp))
                        .clickable {
                            groupProfileInitialScreen = com.anongram.app.features.chats.group.api.GroupSubScreen.JOIN_REQUESTS
                            isUserProfileOpen = true
                        }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = bannerText,
                        color = scheme.accent,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = if (isRu) "Открыть" else "View",
                        color = scheme.accent,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }

        // Модальные оверлеи (скрепка, замена вложения, просмотр медиа, меню и т.д.)
        // ВСЕГДА выше шапки (z=1) и поля ввода (z=3).
        Box(
            modifier = Modifier
                .fillMaxSize()
                .zIndex(10f)
        ) {
            val jumpScope = androidx.compose.runtime.rememberCoroutineScope()
            LaunchedEffect(isUserProfileOpen) {
                if (!isUserProfileOpen) isProfileInnerModalOpen = false
            }
            AnonGramSubScreenTransitionHost(
                targetState = isUserProfileOpen,
                previousState = false.takeIf { isUserProfileOpen },
                depthOf = { if (it) 1 else 0 },
                canGoBack = isUserProfileOpen && !isProfileInnerModalOpen && !isProfileOnlyEntry,
                onBack = ::dismissUserProfile,
                swipeEdgeOnly = false,
                captureSwipeInitialPass = true,
                keepSwipeBackAvailable = true
            ) { showProfile ->
                if (showProfile) {
                    if (session is com.anongram.app.features.chats.group.GroupChatSession) {
                        val allContacts by com.anongram.app.features.contacts.data.InMemoryContactRepository.contactsFlow.collectAsState()
                        com.anongram.app.features.chats.group.api.GroupProfileHost(
                            session = session,
                            messages = state.messages,
                            contacts = allContacts,
                            activeSessions = activeSessions,
                            onOpenTargetSession = onOpenTargetSession,
                            initialScreen = groupProfileInitialScreen,
                            initialMemberProfileId = groupMemberProfileId,
                            onOpenDirectPeer = onOpenDirectPeer,
                            peerProfileContent = peerProfileContent,
                            appScheme = globalScheme,
                            onInnerScreenActiveChange = { isProfileInnerModalOpen = it },
                            onLeaveGroup = {
                                isUserProfileOpen = false
                                viewModel.deleteChat(forEveryone = false)
                                onBack()
                            },
                            onOpenChat = ::closeProfileToChat,
                            onClose = ::dismissUserProfile
                        )
                    } else {
                        com.anongram.app.features.chats.user_profile.api.UserProfileScreen(
                            session = session,
                            messages = state.messages,
                            selfDestruct = state.selfDestruct,
                            bio = null,
                            birthday = null,
                            onBack = ::dismissUserProfile,
                            onOpenChat = ::closeProfileToChat,
                            onToggleMute = viewModel::openNotifications,
                            onSetSelfDestruct = viewModel::setSelfDestruct,
                            onOpenKeyVerification = viewModel::openKeyCheck,
                            onOpenMediaMessage = { msg, subIdx ->
                                viewingMediaMessage = msg
                                viewingMediaInitialIndex = subIdx
                                viewingOverrideSingleUri = null
                                viewingMediaNewestFirst = true
                            },
                            onShowInChat = { msg ->
                                closeProfileToChat()
                                viewModel.highlightMessage(msg.id)
                                val matchIndex = state.messages.asReversed().indexOfFirst { it.id == msg.id }
                                if (matchIndex >= 0) {
                                    jumpScope.launch {
                                        runCatching { listState.animateScrollAndCenterItem(matchIndex) }
                                    }
                                }
                            },
                            onForwardMessages = { ids ->
                                closeProfileToChat()
                                forwardingMessageIds = ids
                            },
                            onDeleteMessages = { ids ->
                                viewModel.requestDelete(ids)
                            },
                            onDeleteChat = {
                                isUserProfileOpen = false
                                viewModel.deleteChat(forEveryone = false)
                                onBack()
                            },
                            activeSessions = activeSessions,
                            onShareContactToChats = { targets, comment ->
                                viewModel.sendContactToChats(
                                    targetSessionIds = targets.map { it.id },
                                    name = session.title,
                                    fingerprint = session.fingerprint,
                                    comment = comment
                                )
                            },
                            onInnerModalOpenChange = { isProfileInnerModalOpen = it }
                        )
                    }
                }
            }

            ChatOverlaysHost(
                session = session,
                state = state,
                viewModel = viewModel,
                listState = listState,
                audioController = audioController,
                imeMetrics = imeMetrics,
                inputFocusRequester = inputFocusRequester,
                activeSessions = activeSessions,
                onOpenTargetSession = onOpenTargetSession,
                onOpenDirectPeer = onOpenDirectPeer,
                isFullEditorOpen = isFullEditorOpen,
                onCloseFullEditor = { isFullEditorOpen = false },
                isWallpaperOpen = isWallpaperOpen,
                onCloseWallpaper = { isWallpaperOpen = false },
                isReplyPreviewOpen = isReplyPreviewOpen,
                onCloseReplyPreview = { isReplyPreviewOpen = false },
                isReplaceAttachSheetOpen = isReplaceAttachSheetOpen,
                replaceInitialTab = replaceInitialTab,
                onCloseReplaceAttach = { isReplaceAttachSheetOpen = false },
                isEditMediaEditorOpen = isEditMediaEditorOpen,
                onCloseEditMediaEditor = { isEditMediaEditorOpen = false },
                forwardingMessageIds = forwardingMessageIds,
                onStartForward = { ids -> forwardingMessageIds = ids },
                onCloseForward = { forwardingMessageIds = null },
                viewingMediaMessage = viewingMediaMessage,
                viewingMediaInitialIndex = viewingMediaInitialIndex,
                viewingOverrideSingleUri = viewingOverrideSingleUri,
                viewingMediaNewestFirst = viewingMediaNewestFirst,
                wasKeyboardOpenBeforeViewer = wasKeyboardOpenBeforeViewer,
                onUpdateMediaViewer = { updated -> viewingMediaMessage = updated },
                onCloseMediaViewer = { _ ->
                    viewingMediaMessage = null
                    viewingOverrideSingleUri = null
                    wasKeyboardOpenBeforeViewer = false
                },
                actionMenuAnchorTopY = actionMenuAnchorTopY,
                actionMenuAnchorBottomY = actionMenuAnchorBottomY,
                isMusicSheetOpen = isMusicSheetOpen,
                isAudioSheetOpen = isAudioSheetOpen,
                isAudioFullScreenOpen = isAudioFullScreenOpen,
                onCloseMusicSheet = { isMusicSheetOpen = false },
                fullTextMessageModal = fullTextMessageModal,
                onCloseFullTextModal = { fullTextMessageModal = null },
                viewingGeoMessage = viewingGeoMessage,
                onCloseGeoViewer = { viewingGeoMessage = null },
                onBeforeShowInChat = { closeProfileToChat() }
            )
        }

        MessageDeleteOverlay(
            registry = snapshotRegistry,
            modifier = Modifier.zIndex(2f)
        )

        SelectionLimitBannerHost(
            warningText = state.limitWarning,
            onDismiss = viewModel::dismissLimitWarning,
            bottomOffsetPx = imeMetrics.bottomInputTopPx
        )
        ChatActionBannerHost(bottomOffsetPx = imeMetrics.bottomInputTopPx)

        if (isChatThemeSheetOpen) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(40f)
                    .background(scheme.overlayScrim)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = { isChatThemeSheetOpen = false }
                    )
            )
        }

        AnimatedVisibility(
            visible = isChatThemeSheetOpen,
            enter = slideInVertically(
                initialOffsetY = { it },
                animationSpec = tween(240)
            ) + fadeIn(tween(180)),
            exit = slideOutVertically(
                targetOffsetY = { it },
                animationSpec = tween(200)
            ) + fadeOut(tween(150)),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .zIndex(41f)
                .padding(horizontal = 12.dp, vertical = 12.dp)
                .safeNavigationBarPadding()
        ) {
            com.anongram.app.features.settings.chat_settings.ui.components.FullOsColorPaletteSheet(
                currentSpec = scheme.spec,
                onSelectSpec = { newSpec ->
                    com.anongram.app.core.theme.PerChatThemeStore.setChatTheme(context, session.id, newSpec)
                },
                onReset = {
                    com.anongram.app.core.theme.PerChatThemeStore.clearChatTheme(context, session.id)
                },
                onDone = { isChatThemeSheetOpen = false }
            )
        }

        // Отдельный полноэкранный Direct P2P-чат (открывается снизу-вверх, закрывается сверху-вниз)
        AnimatedVisibility(
            visible = isDirectP2pOpen,
            enter = slideInVertically(
                initialOffsetY = { it },
                animationSpec = tween(260)
            ) + fadeIn(tween(180)),
            exit = slideOutVertically(
                targetOffsetY = { it },
                animationSpec = tween(220)
            ) + fadeOut(tween(150)),
            modifier = Modifier
                .fillMaxSize()
                .zIndex(45f)
        ) {
            com.anongram.app.features.chats.direct.p2p.ui.DirectP2pOverlayScreen(
                peerPublicId = session.id,
                peerName = session.title,
                onClose = { isDirectP2pOpen = false }
            )
        }
    }
    }
    if (isSavedChat) {
        SavedOverlayHost(
            ui=savedUi,messages=fullState.messages,sessions=activeSessions,sidebarProgress=sidebarProgress,
            onExit=onBack,onJump={pendingSavedJump=it.id},
            onClear={deleteChat->
                viewModel.clearHistory(false)
                if(deleteChat)onBack() else savedUi.select(SAVED_ALL)
            },
            onShortcut={isShortcutPreviewOpen=true},
            onTags=viewModel::setSavedTags,
            peerProfileContent=peerProfileContent,
            onWallpaper={attachPermissionCoordinator.openWallpaperFlow{isWallpaperOpen=true}},
            canNavigateBack=!hasChatLocalBackTarget,
            modifier=Modifier.zIndex(36f),
            chatContent=chatContent
        )
        com.anongram.app.features.chats.shortcuts.ui.ChatShortcutPreviewHost(
            session=session,visible=isShortcutPreviewOpen,onClose={isShortcutPreviewOpen=false},
            modifier=Modifier.zIndex(45f)
        )
    } else chatContent(SAVED_ALL)
    }
    }
}
