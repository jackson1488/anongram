package com.anongram.app.features.navigation

import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.animation.core.tween
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.anongram.app.core.navigation.AnonGramTransitionScreen
import com.anongram.app.core.navigation.NavigationTransitionConfig
import com.anongram.app.core.navigation.PhysicsSprings
import com.anongram.app.core.navigation.TransitionType
import com.anongram.app.core.navigation.swipeBackGesture
import com.anongram.app.core.navigation.BackSwipeRegions
import com.anongram.app.core.navigation.LocalBackSwipeRegions
import androidx.compose.runtime.CompositionLocalProvider
import com.anongram.app.core.theme.ThemeController
import com.anongram.app.features.settings.animations.data.AnimationsSettingsStore
import kotlin.coroutines.cancellation.CancellationException
import com.anongram.app.core.ui.safeNavigationBarPadding
import com.anongram.app.core.ui.safeStatusBarPadding
import com.anongram.app.features.chats.archive.ArchiveScreen
import com.anongram.app.features.chats.common.IChatSession
import com.anongram.app.features.chats.data.InMemoryChatListRepository
import com.anongram.app.features.chats.mainmenu.ChatsMainMenuScreen
import com.anongram.app.features.chats.search.ChatSearchScreen
import com.anongram.app.features.chats.search.ChatSearchViewModel
import com.anongram.app.features.chats.state.ChatListViewModel
import com.anongram.app.features.chats.messages.data.InMemoryChatMessagesRepository
import com.anongram.app.features.chats.messages.state.ChatMessagesViewModel
import com.anongram.app.features.chats.ui.ChatScreen
import com.anongram.app.features.contacts.common.Contact
import com.anongram.app.features.contacts.data.ContactRepository
import com.anongram.app.features.contacts.data.InMemoryContactRepository
import com.anongram.app.features.contacts.state.ContactsViewModel
import com.anongram.app.features.contacts.ui.ContactsScreen
import com.anongram.app.features.navigation.components.AppHeader
import com.anongram.app.features.navigation.components.IslandLongPressMenu
import com.anongram.app.features.navigation.components.IslandLongPressOverlay
import com.anongram.app.features.contacts.ui.NewContactScreen
import com.anongram.app.features.auth.data.MultiAccountStore
import com.anongram.app.features.profile.avatar.ProfileAvatarStore
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import com.anongram.app.features.profile.ui.ProfileScreen
import com.anongram.app.features.qr.ui.QrHubOverlay
import com.anongram.app.features.services.ai.ui.LocalAiChatScreen
import com.anongram.app.features.services.ui.ServicesScreen
import com.anongram.app.features.settings.modules.ui.ai.LocalAiModuleSettingsScreen
import com.anongram.app.features.settings.ui.SettingsScreen
import com.anongram.app.features.settings.language.ui.LanguageSettingsScreen
import androidx.compose.ui.platform.LocalContext
import com.anongram.app.features.chats.media.player.ChatAudioController
import com.anongram.app.features.chats.media.player.ChatMusicPlayerSheet
import com.anongram.app.features.chats.media.player.MusicFullScreenPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Каркас приложения: 4 таба + плавающий остров с центральной QR-кнопкой,
 * полноэкранные оверлеи (поиск, контакты, архив, чат) на движке переходов.
 * Адаптивность: на Expanded-ширинах чат открывается в правой панели (two-pane).
 */
@Composable
fun MainAppShell(
    themeController: ThemeController,
    widthSizeClass: WindowWidthSizeClass,
    onLogout: () -> Unit = {},
    onBurnAccountForever: ((Result<Unit>) -> Unit) -> Unit = {},
    onAddAccount: () -> Unit = {},
    modifier: Modifier = Modifier,
    allowShortcutNavigation: Boolean = false
) {
    var currentTab by remember { mutableIntStateOf(0) }
    var isQrOpen by remember { mutableStateOf(false) }
    var isDirectScannerOpen by remember { mutableStateOf(false) }
    var directScanResolving by remember { mutableStateOf(false) }
    var directScanTarget by remember { mutableStateOf<com.anongram.app.features.qr.domain.ResolvedQrTarget?>(null) }
    var isSearchOpen by remember { mutableStateOf(false) }
    var isContactsOpen by remember { mutableStateOf(false) }
    var isArchiveOpen by remember { mutableStateOf(false) }
    var isLanguageOpen by remember { mutableStateOf(false) }
    var isLocalAiOpen by remember { mutableStateOf(false) }
    var isLocalAiModulesOpen by remember { mutableStateOf(false) }
    var isSettingsSubScreenOpen by remember { mutableStateOf(false) }
    var isProfileSubScreenOpen by remember { mutableStateOf(false) }
    var activeLongPressMenu by remember { mutableStateOf(IslandLongPressMenu.NONE) }
    var isQuickNewContactOpen by remember { mutableStateOf(false) }
    var isCreateGroupOpen by remember { mutableStateOf(false) }
    var isCreateGroupExiting by remember { mutableStateOf(false) }
    val createGroupProgress = remember { Animatable(1f) }
    var isCreateGroupInnerStepOpen by remember { mutableStateOf(false) }
    val rootMenuHaze = remember { HazeState() }
    var selectedSession by remember { mutableStateOf<IChatSession?>(null) }
    var shortcutNavigationKey by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val audioController = remember { ChatAudioController.getInstance(context) }
    val audioPlayerState by audioController.state.collectAsState()

    // Read precisely the same palette as the activity, not a second flow
    // collector that can momentarily lag behind during a theme change.
    val scheme = com.anongram.app.core.theme.LocalAnonGramScheme.current
    val animState by AnimationsSettingsStore.state.collectAsState()
    val activeAccountId by MultiAccountStore.activeAccountId.collectAsState()
    androidx.compose.runtime.LaunchedEffect(Unit) {
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            AnimationsSettingsStore.ensureInitialized(context)
            com.anongram.app.features.settings.dev.data.DevModeStore.ensureInitialized(context)
            MultiAccountStore.ensureInitialized(context)
            ProfileAvatarStore.ensureLoaded(context)
            com.anongram.app.core.theme.PerChatThemeStore.ensureInitialized(context)
            com.anongram.app.features.wallpapers.api.WallpaperModule.getProvider(context)
        }
    }

    // Постоянная WebSocket-синхронизация чатов и мгновенный отзыв сеанса с любого активного устройства
    androidx.compose.runtime.DisposableEffect(activeAccountId) {
        com.anongram.app.features.push.service.AnonChatSyncService.start(context)
        val revokedTriggered = java.util.concurrent.atomic.AtomicBoolean(false)
        com.anongram.app.features.transfer.MultiDeviceChatSyncManager.ensureStarted(context) { reason ->
            if (revokedTriggered.compareAndSet(false, true)) {
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    val isRu = com.anongram.app.core.i18n.LanguageSettingsStore.language.value ==
                        com.anongram.app.core.i18n.AppLanguage.RU
                    val toastText = if (reason == "account_burned") {
                        if (isRu) "Аккаунт удалён на мастер-устройстве. Данные очищены"
                        else "Account deleted on master device. Data wiped"
                    } else {
                        if (isRu) "Сеанс завершён" else "Session terminated"
                    }
                    com.anongram.app.core.ui.AnonToastController.show(toastText, isLong = true)
                    com.anongram.app.features.push.service.AnonChatSyncService.stop(context)
                    onLogout()
                }
            }
        }
        onDispose {
            if (!com.anongram.app.features.push.service.AnonChatSyncService.isRunning) {
                com.anongram.app.features.transfer.MultiDeviceChatSyncManager.stop()
            }
        }
    }

    // Оффлайн-безопасный наблюдатель индивидуального таймера отключения текущего связанного устройства
    val localDevicePerms by com.anongram.app.features.settings.devices.remote.data.LocalDevicePermissionsStore.state.collectAsState()
    val remoteControlStrings = com.anongram.app.features.settings.devices.remote.i18n.RemoteControlI18n.current
    androidx.compose.runtime.LaunchedEffect(activeAccountId, localDevicePerms.sessionExpiresAtSec) {
        val expSec = localDevicePerms.sessionExpiresAtSec
        if (expSec <= 0L) return@LaunchedEffect
        val vault = com.anongram.app.features.auth.data.crypto.KeystoreVault(context)
        if (vault.isMasterDevice()) return@LaunchedEffect
        val remainingMs = expSec * 1000L - System.currentTimeMillis()
        if (remainingMs > 0L) {
            kotlinx.coroutines.delay(remainingMs)
        }
        com.anongram.app.core.ui.AnonToastController.show(remoteControlStrings.timerExpiredToast, isLong = true)
        com.anongram.app.features.push.service.AnonChatSyncService.stop(context)
        onLogout()
    }

    // Монитор отзыва сеанса на связанных устройствах (HTTP-фолбэк на случай недоступности WS)
    androidx.compose.runtime.LaunchedEffect(activeAccountId) {
        val vault = com.anongram.app.features.auth.data.crypto.KeystoreVault(context)
        if (!vault.isMasterDevice()) {
            val identity = vault.loadIdentity()
            val myDeviceId = vault.loadDeviceIdHex()
            if (identity != null && myDeviceId.isNotBlank()) {
                kotlinx.coroutines.delay(2_000L)
                while (true) {
                    val res = com.anongram.app.features.auth.data.transfer.DeviceLinkCoordinator
                        .fetchDevicesSnapshot(context)
                    val err = res.exceptionOrNull()
                    val statusCode = (err as? com.anongram.app.features.auth.data.remote.HttpApiException)?.statusCode
                    val snapshot = res.getOrNull()
                    val revokedOnServer = if (statusCode == 410) {
                        true
                    } else if (snapshot != null && snapshot.devices.isNotEmpty()) {
                        snapshot.devices.none { dev ->
                            dev.deviceIdHex.equals(myDeviceId, ignoreCase = true) && !dev.revoked
                        }
                    } else {
                        false
                    }
                    if (revokedOnServer) {
                        val isRu = com.anongram.app.core.i18n.LanguageSettingsStore.language.value ==
                            com.anongram.app.core.i18n.AppLanguage.RU
                        val toastText = if (statusCode == 410) {
                            if (isRu) "Аккаунт удалён на мастер-устройстве. Данные очищены"
                            else "Account deleted on master device. Data wiped"
                        } else {
                            if (isRu) "Сеанс завершён" else "Session terminated"
                        }
                        com.anongram.app.core.ui.AnonToastController.show(toastText, isLong = true)
                        onLogout()
                        break
                    }
                    kotlinx.coroutines.delay(5_000L)
                }
            }
        }
    }

    var predictiveSwipeEdge by remember { mutableStateOf(0) }
    var predictiveTouchYFraction by remember { mutableStateOf(0.5f) }
    var isPredictiveHolding by remember { mutableStateOf(false) }
    var predictiveReleaseProgress by remember { mutableStateOf(0f) }
    var isSystemGestureActive by remember { mutableStateOf(false) }
    val navConfig = remember(animState, predictiveSwipeEdge, predictiveTouchYFraction, isPredictiveHolding, predictiveReleaseProgress, isSystemGestureActive) {
        animState.toNavigationTransitionConfig().copy(
            swipeEdge = predictiveSwipeEdge,
            touchYFraction = predictiveTouchYFraction,
            isPredictiveHolding = isPredictiveHolding,
            predictiveReleaseProgress = predictiveReleaseProgress,
            isSystemGestureActive = isSystemGestureActive
        )
    }
    val currentAccountKey = activeAccountId ?: com.anongram.app.core.db.AnonGramEncryptedDb.activeAccountScope
    val messagesRepository = remember(currentAccountKey) { InMemoryChatMessagesRepository() }
    val chatsRepository = remember(currentAccountKey, messagesRepository) { InMemoryChatListRepository(messagesRepository) }
    val contactsRepository = remember(currentAccountKey) { InMemoryContactRepository() }

    val chatsViewModel: ChatListViewModel = viewModel(
        key = "chat_list_$currentAccountKey",
        factory = viewModelFactory { initializer { ChatListViewModel(chatsRepository) } }
    )
    val searchViewModel: ChatSearchViewModel = viewModel(
        key = "chat_search_$currentAccountKey",
        factory = viewModelFactory {
            initializer { ChatSearchViewModel(chatsRepository, contactsRepository) }
        }
    )
    val contactsViewModel: ContactsViewModel = viewModel(
        key = "contacts_vm_$currentAccountKey",
        factory = viewModelFactory { initializer { ContactsViewModel(contactsRepository) } }
    )

    val detailProgress = remember { Animatable(0f) }
    val searchProgress = remember { Animatable(0f) }
    val contactsProgress = remember { Animatable(0f) }
    val archiveProgress = remember { Animatable(0f) }
    val languageProgress = remember { Animatable(0f) }
    val localAiProgress = remember { Animatable(0f) }
    val localAiModulesProgress = remember { Animatable(0f) }

    var isDetailExiting by remember { mutableStateOf(false) }
    var isSearchExiting by remember { mutableStateOf(false) }
    var isContactsExiting by remember { mutableStateOf(false) }
    var isArchiveExiting by remember { mutableStateOf(false) }
    var isLanguageExiting by remember { mutableStateOf(false) }
    var isLocalAiExiting by remember { mutableStateOf(false) }
    var isLocalAiModulesExiting by remember { mutableStateOf(false) }

    data class SavedSourceBackTarget(
        val savedSession: IChatSession,
        val sourceChatId: String,
        val position: com.anongram.app.features.chats.saved.state.SavedReturnPosition
    )
    var savedSourceBackTarget by remember(currentAccountKey) { mutableStateOf<SavedSourceBackTarget?>(null) }

    fun replaceDetailSession(session: IChatSession) {
        isDetailExiting=false
        selectedSession=session
        scope.launch { detailProgress.snapTo(0f) }
    }

    fun openSession(session: IChatSession) {
        chatsViewModel.clearSelection()
        chatsViewModel.markRead(session.id)
        isDetailExiting = false
        val prev=selectedSession
        if(prev?.id=="0" && session.id!="0") {
            val pending=com.anongram.app.features.chats.saved.state.SavedJumpBus.pending.value
            savedSourceBackTarget=pending?.takeIf{it.chatId==session.id &&
                it.accountScope==com.anongram.app.core.db.AnonGramEncryptedDb.activeAccountScope}
                ?.returnPosition?.let{SavedSourceBackTarget(prev,session.id,it)}
            // Stay inside the detail surface. Re-entering the root overlay here
            // would reveal the main chat list behind the transition.
            replaceDetailSession(session)
        } else {
            if(prev?.id!=session.id)savedSourceBackTarget=null
            scope.openOverlay(detailProgress, navConfig) { selectedSession = session }
        }
        val peerPid = when {
            session.id.startsWith("dm_") -> session.id.removePrefix("dm_")
            else -> session.fingerprint.removePrefix("0x")
        }.trim().lowercase()
        if (peerPid.length in 32..64 && peerPid.all { it in '0'..'9' || it in 'a'..'f' }) {
            scope.launch {
                val remoteAv = com.anongram.app.features.auth.data.remote.AuthRemoteApi
                    .fetchAccountAvatar(context, peerPid)
                    .getOrNull()?.first
                if (remoteAv != null) {
                    val normalized = remoteAv.ifBlank { null }
                    if (normalized != session.avatarUri) {
                        com.anongram.app.core.db.schema.chats.ChatsDbDao.updatePeerAvatar(peerPid, normalized)
                        com.anongram.app.features.contacts.data.InMemoryContactRepository.updateAvatarByPublicId(peerPid, normalized)
                    }
                }
            }
        }
    }

    val savedRequested by com.anongram.app.features.chats.saved.state.SavedJumpBus.openSavedRequested.collectAsState()
    val savedList by chatsViewModel.uiState.collectAsState()
    LaunchedEffect(savedRequested,savedList.sessions) {
        if (savedRequested) savedList.sessions.firstOrNull { it.id == "0" }?.let {
            com.anongram.app.features.chats.saved.state.SavedJumpBus.openSavedRequested.value=false
            openSession(it)
        }
    }

    // Resolve opaque launcher tokens only in the currently unlocked account, using
    // the existing chat list. Never create a replacement DM/group from an intent.
    val shortcutRequest by com.anongram.app.features.chats.shortcuts.data.ChatShortcutManager.pending.collectAsState()
    val shortcutDbScope by com.anongram.app.core.db.AnonGramEncryptedDb.scopeStateFlow.collectAsState()
    val shortcutStrings = com.anongram.app.features.chats.shortcuts.i18n.ShortcutI18n.current
    LaunchedEffect(shortcutRequest, shortcutDbScope, allowShortcutNavigation, savedList.isLoading, savedList.sessions) {
        val request = shortcutRequest ?: return@LaunchedEffect
        if (!allowShortcutNavigation || !shortcutDbScope.unlocked || savedList.isLoading ||
            shortcutDbScope.scope != com.anongram.app.core.db.AnonGramEncryptedDb.normalizeScope(currentAccountKey)) return@LaunchedEffect
        val manager = com.anongram.app.features.chats.shortcuts.data.ChatShortcutManager
        val openList = manager.isCurrentNotificationList(request)
        val chatId = manager.resolve(request, currentAccountKey)
        // The unlock event may arrive before asynchronous repository hydration.
        // Refresh metadata directly before deciding a launcher target is absent.
        chatsRepository.reloadFromDb()
        val target = chatsRepository.sessionsFlow.value.firstOrNull { it.id == chatId }
        manager.consume(request)
        if (target == null && !openList) {
            com.anongram.app.core.ui.AnonToastController.show(shortcutStrings.unavailable)
            return@LaunchedEffect
        }
        currentTab = 0
        isQrOpen = false
        isDirectScannerOpen = false
        isSearchOpen = false
        isContactsOpen = false
        isArchiveOpen = false
        isLanguageOpen = false
        isLocalAiOpen = false
        isLocalAiModulesOpen = false
        isCreateGroupOpen = false
        isQuickNewContactOpen = false
        savedSourceBackTarget=null
        com.anongram.app.features.chats.saved.state.SavedJumpBus.restorePosition.value=null
        shortcutNavigationKey++
        if (target != null && request.fromNotification) {
            chatsViewModel.clearSelection()
            replaceDetailSession(target)
        } else {
            selectedSession = null
            if (target != null) openSession(target)
        }
    }

    fun closeSession() {
        val backTarget=savedSourceBackTarget
        savedSourceBackTarget=null
        if(backTarget!=null && selectedSession?.id==backTarget.sourceChatId &&
            backTarget.position.accountScope==com.anongram.app.core.db.AnonGramEncryptedDb.activeAccountScope) {
            com.anongram.app.features.chats.saved.state.SavedJumpBus.restorePosition.value=backTarget.position
            replaceDetailSession(backTarget.savedSession)
            return
        }
        chatsViewModel.refresh()
        isDetailExiting = true
        scope.closeOverlay(detailProgress, navConfig) {
            selectedSession = null
            isDetailExiting = false
        }
    }

    fun openContact(contact: Contact) {
        scope.launch {
            val session = chatsViewModel.findOrCreateDirectChat(
                contact.name,
                contact.publicIdHex.ifBlank { contact.fingerprint }
            )
            isSearchOpen = false
            isContactsOpen = false
            openSession(session)
        }
    }

    fun openSearch() {
        chatsViewModel.clearSelection()
        isSearchExiting = false
        scope.openOverlay(searchProgress, navConfig) { isSearchOpen = true }
    }

    fun closeSearch() {
        isSearchExiting = true
        scope.closeOverlay(searchProgress, navConfig) {
            isSearchOpen = false
            isSearchExiting = false
        }
    }

    fun openContacts() {
        chatsViewModel.clearSelection()
        isContactsExiting = false
        scope.openOverlay(contactsProgress, navConfig) { isContactsOpen = true }
    }

    fun closeContacts() {
        isContactsExiting = true
        scope.closeOverlay(contactsProgress, navConfig) {
            isContactsOpen = false
            isContactsExiting = false
        }
    }

    fun openArchive() {
        chatsViewModel.clearSelection()
        isArchiveExiting = false
        scope.openOverlay(archiveProgress, navConfig) { isArchiveOpen = true }
    }

    fun closeArchive() {
        isArchiveExiting = true
        scope.closeOverlay(archiveProgress, navConfig) {
            isArchiveOpen = false
            isArchiveExiting = false
        }
    }

    fun openCreateGroup() {
        chatsViewModel.clearSelection()
        isCreateGroupExiting = false
        isCreateGroupInnerStepOpen = false
        scope.openOverlay(createGroupProgress, navConfig) { isCreateGroupOpen = true }
    }

    fun closeCreateGroup() {
        isCreateGroupExiting = true
        scope.closeOverlay(createGroupProgress, navConfig) {
            isCreateGroupOpen = false
            isCreateGroupExiting = false
            isCreateGroupInnerStepOpen = false
        }
    }

    fun openLanguage() {
        isLanguageExiting = false
        scope.openOverlay(languageProgress, navConfig) { isLanguageOpen = true }
    }

    fun closeLanguage() {
        isLanguageExiting = true
        scope.closeOverlay(languageProgress, navConfig) {
            isLanguageOpen = false
            isLanguageExiting = false
        }
    }

    fun openLocalAi() {
        isLocalAiExiting = false
        scope.openOverlay(localAiProgress, navConfig) { isLocalAiOpen = true }
    }

    fun closeLocalAi() {
        isLocalAiExiting = true
        scope.closeOverlay(localAiProgress, navConfig) {
            isLocalAiOpen = false
            isLocalAiExiting = false
        }
    }

    fun openLocalAiModules() {
        isLocalAiModulesExiting = false
        scope.openOverlay(localAiModulesProgress, navConfig) { isLocalAiModulesOpen = true }
    }

    fun closeLocalAiModules() {
        isLocalAiModulesExiting = true
        scope.closeOverlay(localAiModulesProgress, navConfig) {
            isLocalAiModulesOpen = false
            isLocalAiModulesExiting = false
        }
    }

    val showDetailPane = false
    val showDetailOverlay = selectedSession != null
    val chatAllowsLocalSounds=!isDetailExiting && !isSearchOpen && !isContactsOpen &&
        !isArchiveOpen && !isLanguageOpen && !isLocalAiOpen && !isLocalAiModulesOpen &&
        !isQrOpen && !isDirectScannerOpen && !isCreateGroupOpen && !isQuickNewContactOpen


    BackHandler(enabled = isQrOpen || isDirectScannerOpen) {
        when {
            directScanTarget != null -> directScanTarget = null
            isDirectScannerOpen -> isDirectScannerOpen = false
            else -> isQrOpen = false
        }
    }

    val hasTransitionOverlay = !isQrOpen && !isDirectScannerOpen && (
        isLocalAiModulesOpen || isLocalAiOpen || isLanguageOpen || isSearchOpen || isContactsOpen || isArchiveOpen || selectedSession != null
    )
    androidx.compose.runtime.LaunchedEffect(hasTransitionOverlay) {
        if (!hasTransitionOverlay) {
            isSystemGestureActive = false
            predictiveSwipeEdge = 0
            predictiveTouchYFraction = 0.5f
            predictiveReleaseProgress = 0f
        }
    }
    val isPureSwipeOrParallax = (navConfig.transitionType == TransitionType.SPRING_SWIPE ||
        navConfig.transitionType == TransitionType.CUPERTINO_PARALLAX) &&
        !navConfig.enableMiniCardCombo &&
        !navConfig.enablePredictiveBackCombo
    val usePredictiveBack = navConfig.transitionType != TransitionType.INSTANT && !isPureSwipeOrParallax
    val returnToSavedDirectly=savedSourceBackTarget?.sourceChatId==selectedSession?.id && savedSourceBackTarget!=null
    BackHandler(enabled = hasTransitionOverlay && (!usePredictiveBack || returnToSavedDirectly)) {
        when {
            isLocalAiModulesOpen -> closeLocalAiModules()
            isLocalAiOpen -> closeLocalAi()
            isLanguageOpen -> closeLanguage()
            isSearchOpen -> closeSearch()
            isContactsOpen -> closeContacts()
            isArchiveOpen -> closeArchive()
            else -> closeSession()
        }
    }
    PredictiveBackHandler(enabled = hasTransitionOverlay && usePredictiveBack && !returnToSavedDirectly) { backEvents ->
        val (activeProgress, setExiting, onFinish) = when {
            isLocalAiModulesOpen -> Triple(localAiModulesProgress, { v: Boolean -> isLocalAiModulesExiting = v }, ::closeLocalAiModules)
            isLocalAiOpen -> Triple(localAiProgress, { v: Boolean -> isLocalAiExiting = v }, ::closeLocalAi)
            isLanguageOpen -> Triple(languageProgress, { v: Boolean -> isLanguageExiting = v }, ::closeLanguage)
            isSearchOpen -> Triple(searchProgress, { v: Boolean -> isSearchExiting = v }, ::closeSearch)
            isContactsOpen -> Triple(contactsProgress, { v: Boolean -> isContactsExiting = v }, ::closeContacts)
            isArchiveOpen -> Triple(archiveProgress, { v: Boolean -> isArchiveExiting = v }, ::closeArchive)
            else -> Triple(detailProgress, { v: Boolean -> isDetailExiting = v }, ::closeSession)
        }
        val screenH = context.resources.displayMetrics.heightPixels.toFloat().coerceAtLeast(1f)
        setExiting(true)
        isPredictiveHolding = true
        predictiveReleaseProgress = 0f
        isSystemGestureActive = true
        try {
            backEvents.collect { event ->
                predictiveSwipeEdge = if (event.swipeEdge == 1) 1 else 0
                predictiveTouchYFraction = (event.touchY / screenH).coerceIn(0f, 1f)
                activeProgress.snapTo(event.progress.coerceIn(0f, 1f) * 0.34f)
            }
            predictiveReleaseProgress = activeProgress.value
            isPredictiveHolding = false
            onFinish()
        } catch (_: CancellationException) {
            predictiveReleaseProgress = activeProgress.value
            isPredictiveHolding = false
            scope.snapBackOverlay(activeProgress, navConfig) {
                setExiting(false)
                isSystemGestureActive = false
                predictiveSwipeEdge = 0
                predictiveTouchYFraction = 0.5f
                predictiveReleaseProgress = 0f
            }
        }
    }

    com.anongram.app.features.chats.links.browser.InAppBrowserHost(modifier = modifier) {
        val rootBgBrush = com.anongram.app.core.theme.rememberRainbowBackgroundBrush(scheme)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(rootBgBrush)
        ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(
                    if (activeLongPressMenu != IslandLongPressMenu.NONE) {
                        Modifier.hazeSource(state = rootMenuHaze)
                    } else {
                        Modifier
                    }
                )
        ) {
        Row(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .then(
                        if (showDetailPane) Modifier.weight(0.42f).fillMaxHeight()
                        else Modifier.fillMaxSize()
                    )
            ) {
                when (currentTab) {
                    0 -> ChatsMainMenuScreen(
                        viewModel = chatsViewModel,
                        onChatOpen = { session -> openSession(session) },
                        onOpenSearch = { openSearch() },
                        onOpenArchive = { openArchive() },
                        onOpenContacts = { openContacts() },
                        onOpenContactsLongClick = { activeLongPressMenu = IslandLongPressMenu.CONTACTS },
                        onCreateGroup = { openCreateGroup() },
                        onOpenQr = { isQrOpen = true }
                    )

                    1 -> {
                        AppHeader()
                        ServicesScreen(onOpenLocalAi = { openLocalAi() })
                    }

                    2 -> {
                        SettingsScreen(
                            currentThemeId = scheme.id,
                            onThemeSelect = themeController::selectTheme,
                            onOpenLanguage = { openLanguage() },
                            onLogout = onLogout,
                            onAddAccount = onAddAccount,
                            onBurnAccountForever = onBurnAccountForever,
                            onSubScreenVisibilityChange = { isSettingsSubScreenOpen = it },
                            onAddContact = { contact -> contactsViewModel.saveContact(contact) },
                            onOpenChatWithContact = { profile ->
                                scope.launch {
                                    val session = chatsViewModel.findOrCreateDirectChat(
                                        profile.displayName,
                                        profile.publicIdHex.ifBlank { profile.fingerprintHex }
                                    )
                                    openSession(session)
                                }
                            }
                        )
                    }

                    3 -> {
                        ProfileScreen(
                            onOpenSettings = { currentTab = 2 },
                            onSubScreenVisibilityChange = { isProfileSubScreenOpen = it },
                            onLogout = onLogout,
                            onBurnAccountForever = onBurnAccountForever,
                            onAddAccount = onAddAccount
                        )
                    }
                }
            }

            // Two-pane на широких экранах: чат живёт в правой панели.
            val chatsState by chatsViewModel.uiState.collectAsState()
            if (showDetailPane) {
                Box(
                    modifier = Modifier
                        .weight(0.58f)
                        .fillMaxHeight()
                        .background(scheme.background)
                        .safeStatusBarPadding()
                ) {
                    selectedSession?.let { session ->
                        val chatMessagesViewModel: ChatMessagesViewModel = viewModel(
                            key = "chat_msgs_${currentAccountKey}_${session.id}",
                            factory = viewModelFactory {
                                initializer { ChatMessagesViewModel(session.id, messagesRepository, chatsRepository) }
                            }
                        )
                        androidx.compose.runtime.key(currentAccountKey,session.id,shortcutNavigationKey) {
                        ChatScreen(
                            session = session,
                            messageSoundsVisible=chatAllowsLocalSounds,
                            viewModel = chatMessagesViewModel,
                            onBack = { closeSession() },
                            activeSessions = if(session.id=="0")(chatsState.sessions+chatsState.archivedSessions).distinctBy{it.id} else chatsState.sessions,
                            profileSessions = (chatsState.sessions + chatsState.archivedSessions).distinctBy { it.id },
                            peerViewModel = { peerId ->
                                viewModel(
                                    key = "chat_msgs_${currentAccountKey}_${peerId}",
                                    factory = viewModelFactory {
                                        initializer { ChatMessagesViewModel(peerId, messagesRepository, chatsRepository) }
                                    }
                                )
                            },
                            onOpenTargetSession = { target -> openSession(target) },
                            onOpenDirectPeer = { name, handleOrPhone, onReady ->
                                scope.launch {
                                    val target = chatsViewModel.findOrCreateDirectChat(name, handleOrPhone)
                                    onReady(target)
                                }
                            },
                            modifier = Modifier.fillMaxSize()
                        )
                        }
                    }
                }
            }
        }

        // Полноэкранный чат на компактных экранах.
        val chatsState by chatsViewModel.uiState.collectAsState()
        if (showDetailOverlay) {
            selectedSession?.let { session ->
                var isChatChildOverlayOpen by remember(currentAccountKey, session.id, shortcutNavigationKey) { mutableStateOf(false) }
                val chatMessagesViewModel: ChatMessagesViewModel = viewModel(
                    key = "chat_msgs_${currentAccountKey}_${session.id}",
                    factory = viewModelFactory {
                        initializer { ChatMessagesViewModel(session.id, messagesRepository, chatsRepository) }
                    }
                )
                val chatBackRegions = remember(session.id, shortcutNavigationKey) { BackSwipeRegions() }
                CompositionLocalProvider(LocalBackSwipeRegions provides chatBackRegions) {
                AnonGramTransitionScreen(
                    progress = detailProgress.value,
                    isExit = isDetailExiting,
                    config = navConfig,
                    modifier = Modifier.swipeBackGesture(
                        enabled = !isChatChildOverlayOpen,
                        captureInitialPass = true,
                        gestureKey = session.id to returnToSavedDirectly,
                        onDragStart = {
                            // A source return replaces the current detail in place;
                            // translating the entire detail would expose the main list.
                            if(!returnToSavedDirectly)isDetailExiting = true
                        },
                        onDragProgress = { p ->
                            if (!returnToSavedDirectly && navConfig.enableGesturePullCombo && navConfig.enableExitAnimation) {
                                scope.launch { detailProgress.snapTo(p) }
                            }
                        },
                        onDragEnd = { shouldClose ->
                            if (shouldClose && !isChatChildOverlayOpen) closeSession()
                            else if(!returnToSavedDirectly)scope.snapBackOverlay(detailProgress, navConfig) { isDetailExiting = false }
                        }
                    )
                ) {
                    androidx.compose.runtime.key(currentAccountKey,session.id,shortcutNavigationKey) {
                    ChatScreen(
                        session = session,
                        messageSoundsVisible=chatAllowsLocalSounds,
                        viewModel = chatMessagesViewModel,
                        onBack = { closeSession() },
                        activeSessions = if(session.id=="0")(chatsState.sessions+chatsState.archivedSessions).distinctBy{it.id} else chatsState.sessions,
                        profileSessions = (chatsState.sessions + chatsState.archivedSessions).distinctBy { it.id },
                        peerViewModel = { peerId ->
                            viewModel(
                                key = "chat_msgs_${currentAccountKey}_${peerId}",
                                factory = viewModelFactory {
                                    initializer { ChatMessagesViewModel(peerId, messagesRepository, chatsRepository) }
                                }
                            )
                        },
                        onOpenTargetSession = { target -> openSession(target) },
                        onOpenDirectPeer = { name, handleOrPhone, onReady ->
                            scope.launch {
                                val target = chatsViewModel.findOrCreateDirectChat(name, handleOrPhone)
                                onReady(target)
                            }
                        },
                        onChildOverlayOpenChange = { isChatChildOverlayOpen = it }
                    )
                    }
                }
                }
            }
        }

        if (isSearchOpen) {
            AnonGramTransitionScreen(
                progress = searchProgress.value,
                isExit = isSearchExiting,
                config = navConfig,
                modifier = Modifier.swipeBackGesture(
                    enabled = navConfig.allowFullWidthSwipe,
                    onDragStart = { isSearchExiting = true },
                    onDragProgress = { p -> scope.launch { searchProgress.snapTo(p) } },
                    onDragEnd = { shouldClose ->
                        if (shouldClose) closeSearch()
                        else scope.snapBackOverlay(searchProgress, navConfig) { isSearchExiting = false }
                    }
                )
            ) {
                ChatSearchScreen(
                    viewModel = searchViewModel,
                    onBack = { closeSearch() },
                    onSessionOpen = { session ->
                        closeSearch()
                        openSession(session)
                    },
                    onContactOpen = { contact -> openContact(contact) }
                )
            }
        }

        if (isContactsOpen) {
            AnonGramTransitionScreen(
                progress = contactsProgress.value,
                isExit = isContactsExiting,
                config = navConfig,
                modifier = Modifier.swipeBackGesture(
                    enabled = navConfig.allowFullWidthSwipe,
                    onDragStart = { isContactsExiting = true },
                    onDragProgress = { p -> scope.launch { contactsProgress.snapTo(p) } },
                    onDragEnd = { shouldClose ->
                        if (shouldClose) closeContacts()
                        else scope.snapBackOverlay(contactsProgress, navConfig) { isContactsExiting = false }
                    }
                )
            ) {
                ContactsScreen(
                    viewModel = contactsViewModel,
                    onBack = { closeContacts() },
                    onContactClick = { contact -> openContact(contact) },
                    onOpenChatDirect = { profile ->
                        scope.launch {
                            val session = chatsViewModel.findOrCreateDirectChat(
                                profile.displayName,
                                profile.publicIdHex.ifBlank { profile.fingerprintHex }
                            )
                            closeContacts()
                            openSession(session)
                        }
                    },
                    onOpenQr = { isQrOpen = true },
                    onOpenScannerFromQr = { isQrOpen = true },
                    onCreateGroupClick = {
                        closeContacts()
                        openCreateGroup()
                    }
                )
            }
        }

        if (isArchiveOpen) {
            AnonGramTransitionScreen(
                progress = archiveProgress.value,
                isExit = isArchiveExiting,
                config = navConfig,
                modifier = Modifier.swipeBackGesture(
                    enabled = navConfig.allowFullWidthSwipe,
                    onDragStart = { isArchiveExiting = true },
                    onDragProgress = { p -> scope.launch { archiveProgress.snapTo(p) } },
                    onDragEnd = { shouldClose ->
                        if (shouldClose) closeArchive()
                        else scope.snapBackOverlay(archiveProgress, navConfig) { isArchiveExiting = false }
                    }
                )
            ) {
                ArchiveScreen(
                    viewModel = chatsViewModel,
                    onBack = { closeArchive() },
                    onChatOpen = { session ->
                        closeArchive()
                        openSession(session)
                    }
                )
            }
        }

        if (isLanguageOpen) {
            AnonGramTransitionScreen(
                progress = languageProgress.value,
                isExit = isLanguageExiting,
                config = navConfig,
                modifier = Modifier.swipeBackGesture(
                    enabled = navConfig.allowFullWidthSwipe,
                    onDragStart = { isLanguageExiting = true },
                    onDragProgress = { p -> scope.launch { languageProgress.snapTo(p) } },
                    onDragEnd = { shouldClose ->
                        if (shouldClose) closeLanguage()
                        else scope.snapBackOverlay(languageProgress, navConfig) { isLanguageExiting = false }
                    }
                )
            ) {
                LanguageSettingsScreen(
                    onBack = { closeLanguage() }
                )
            }
        }

        if (isLocalAiOpen) {
            AnonGramTransitionScreen(
                progress = localAiProgress.value,
                isExit = isLocalAiExiting,
                config = navConfig,
                modifier = Modifier.swipeBackGesture(
                    enabled = navConfig.allowFullWidthSwipe,
                    onDragStart = { isLocalAiExiting = true },
                    onDragProgress = { p -> scope.launch { localAiProgress.snapTo(p) } },
                    onDragEnd = { shouldClose ->
                        if (shouldClose) closeLocalAi()
                        else scope.snapBackOverlay(localAiProgress, navConfig) { isLocalAiExiting = false }
                    }
                )
            ) {
                LocalAiChatScreen(
                    onClose = { closeLocalAi() },
                    onOpenModules = { openLocalAiModules() }
                )
            }
        }

        if (isLocalAiModulesOpen) {
            AnonGramTransitionScreen(
                progress = localAiModulesProgress.value,
                isExit = isLocalAiModulesExiting,
                config = navConfig,
                modifier = Modifier.swipeBackGesture(
                    enabled = navConfig.allowFullWidthSwipe,
                    onDragStart = { isLocalAiModulesExiting = true },
                    onDragProgress = { p -> scope.launch { localAiModulesProgress.snapTo(p) } },
                    onDragEnd = { shouldClose ->
                        if (shouldClose) closeLocalAiModules()
                        else scope.snapBackOverlay(localAiModulesProgress, navConfig) { isLocalAiModulesExiting = false }
                    }
                )
            ) {
                LocalAiModuleSettingsScreen(
                    onBack = { closeLocalAiModules() },
                    modifier = Modifier
                        .statusBarsPadding()
                        .navigationBarsPadding()
                )
            }
        }

        fun openResolvedGroupTarget(res: com.anongram.app.features.qr.domain.ResolvedQrTarget.GroupTarget) {
            val grp = res.group ?: res.groupId.takeIf { it.isNotBlank() }?.let {
                com.anongram.app.features.chats.group.data.DbGroupRepository.groupsFlow.value[it]
            }
            if (grp != null) {
                val primarySpec = com.anongram.app.features.chats.group.data.GroupAvatarStore.primarySpecFor(grp.groupId).ifBlank { null }
                val session = com.anongram.app.features.chats.group.GroupChatSession(
                    id = grp.groupId,
                    title = grp.title,
                    fingerprint = "GRP-" + grp.groupId.takeLast(8).uppercase(),
                    lastMessagePreview = "",
                    lastMessageEpochMs = System.currentTimeMillis(),
                    tier = com.anongram.app.features.chats.common.ChatSecurityTier.POST_QUANTUM,
                    avatarUri = primarySpec,
                    memberCount = grp.members.size,
                    description = grp.description,
                    isPublic = grp.groupType == com.anongram.app.features.chats.group.domain.GroupType.PUBLIC,
                    slowModeSec = grp.slowModeSeconds
                )
                chatsViewModel.upsertGroupSession(session)
                directScanTarget = null
                isDirectScannerOpen = false
                openSession(session)
            } else if (res.inviteCode.isNotBlank()) {
                directScanTarget = null
                isDirectScannerOpen = false
                com.anongram.app.features.chats.group.invites.GroupInvitePreviewBus.show(res.inviteCode)
            }
        }

        androidx.compose.animation.AnimatedVisibility(
            visible = isDirectScannerOpen,
            enter = androidx.compose.animation.slideInVertically { it } + androidx.compose.animation.fadeIn(),
            exit = androidx.compose.animation.slideOutVertically { it } + androidx.compose.animation.fadeOut()
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                com.anongram.app.features.settings.qr.ui.QrCameraScannerScreen(
                    onBack = {
                        directScanTarget = null
                        isDirectScannerOpen = false
                    },
                    isScanningPaused = directScanResolving || directScanTarget != null,
                    showGalleryButton = true,
                    onQrDetected = { rawQr ->
                        if (directScanResolving) return@QrCameraScannerScreen
                        directScanResolving = true
                        scope.launch {
                            val res = com.anongram.app.features.qr.domain.UniversalQrRouter.verifyAndResolve(context, rawQr)
                            directScanResolving = false
                            when (res) {
                                is com.anongram.app.features.qr.domain.ResolvedQrTarget.Error -> {
                                    com.anongram.app.core.ui.AnonToastController.show(res.message, isLong = true)
                                }
                                is com.anongram.app.features.qr.domain.ResolvedQrTarget.GroupTarget -> {
                                    openResolvedGroupTarget(res)
                                }
                                else -> directScanTarget = res
                            }
                        }
                    }
                )

                com.anongram.app.features.qr.ui.UniversalQrResultHost(
                    isResolving = directScanResolving,
                    resolvedTarget = directScanTarget,
                    onDismissTarget = { directScanTarget = null },
                    onAddContact = { contact -> contactsViewModel.saveContact(contact) },
                    onOpenChatWithContact = { profile ->
                        scope.launch {
                            val session = chatsViewModel.findOrCreateDirectChat(
                                profile.displayName,
                                profile.publicIdHex.ifBlank { profile.fingerprintHex }
                            )
                            directScanTarget = null
                            isDirectScannerOpen = false
                            openSession(session)
                        }
                    },
                    onShowContactQr = {
                        directScanTarget = null
                        isDirectScannerOpen = false
                        isQrOpen = true
                    },
                    onDeviceLinkedSuccess = {
                        directScanTarget = null
                        isDirectScannerOpen = false
                    }
                )
            }
        }

        // Системные Deep Links (`anongram://...`) из штатной камеры телефона -> сразу открываем нужную карточку
        val pendingDeepLinkUri by com.anongram.app.core.navigation.PendingDeepLinkBus.pendingUri.collectAsState()
        var deepLinkResolving by remember { mutableStateOf(false) }
        var deepLinkTarget by remember { mutableStateOf<com.anongram.app.features.qr.domain.ResolvedQrTarget?>(null) }

        androidx.compose.runtime.LaunchedEffect(pendingDeepLinkUri) {
            val uri = pendingDeepLinkUri ?: return@LaunchedEffect
            com.anongram.app.core.navigation.PendingDeepLinkBus.consume()
            // Переходим сразу в главное меню чатов и закрываем оверлеи, чтобы шторка всплыла чисто поверх списка чатов
            currentTab = 0
            selectedSession = null
            isQrOpen = false
            isDirectScannerOpen = false
            isSearchOpen = false
            isContactsOpen = false
            isArchiveOpen = false
            isLanguageOpen = false
            isLocalAiOpen = false
            isLocalAiModulesOpen = false
            // КРИТИЧНО: запускаем в `scope.launch`, а НЕ внутри `LaunchedEffect(pendingDeepLinkUri)`,
            // т.к. `consume()` сбрасывает ключ эффекта в `null` и отменил бы `LaunchedEffect` посреди резолва!
            scope.launch {
                deepLinkResolving = true
                try {
                    val res = com.anongram.app.features.qr.domain.UniversalQrRouter.verifyAndResolve(context, uri)
                    when (res) {
                        is com.anongram.app.features.qr.domain.ResolvedQrTarget.Error -> {
                            com.anongram.app.core.ui.AnonToastController.show(res.message, isLong = true)
                        }
                        is com.anongram.app.features.qr.domain.ResolvedQrTarget.GroupTarget -> {
                            deepLinkTarget = null
                            openResolvedGroupTarget(res)
                        }
                        else -> deepLinkTarget = res
                    }
                } catch (t: Throwable) {
                    com.anongram.app.core.ui.AnonToastController.show(
                        t.localizedMessage ?: "QR error",
                        isLong = true
                    )
                } finally {
                    deepLinkResolving = false
                }
            }
        }

        if (deepLinkResolving || deepLinkTarget != null) {
            Box(modifier = Modifier.fillMaxSize().zIndex(80f)) {
                com.anongram.app.features.qr.ui.UniversalQrResultHost(
                    isResolving = deepLinkResolving,
                    resolvedTarget = deepLinkTarget,
                    onDismissTarget = { deepLinkTarget = null },
                    onAddContact = { contact -> contactsViewModel.saveContact(contact) },
                    onOpenChatWithContact = { profile ->
                        scope.launch {
                            val session = chatsViewModel.findOrCreateDirectChat(
                                profile.displayName,
                                profile.publicIdHex.ifBlank { profile.fingerprintHex }
                            )
                            deepLinkTarget = null
                            openSession(session)
                        }
                    },
                    onShowContactQr = {
                        deepLinkTarget = null
                        isQrOpen = true
                    },
                    onDeviceLinkedSuccess = {
                        deepLinkTarget = null
                    }
                )
            }
        }

        androidx.compose.animation.AnimatedVisibility(
            visible = isQrOpen,
            enter = androidx.compose.animation.slideInVertically { it } + androidx.compose.animation.fadeIn(),
            exit = androidx.compose.animation.slideOutVertically { it } + androidx.compose.animation.fadeOut()
        ) {
            QrHubOverlay(
                onClose = { isQrOpen = false },
                onOpenContacts = {
                    isQrOpen = false
                    openContacts()
                },
                onAddContact = { contact -> contactsViewModel.saveContact(contact) },
                onOpenChatWithContact = { profile ->
                    scope.launch {
                        val session = chatsViewModel.findOrCreateDirectChat(
                            profile.displayName,
                            profile.publicIdHex.ifBlank { profile.fingerprintHex }
                        )
                        isQrOpen = false
                        openSession(session)
                    }
                }
            )
        }

        val incomingShare by com.anongram.app.features.chats.tools.IncomingShareBus.payload.collectAsState()
        incomingShare?.let { sharePayload ->
            val toolsStrings = com.anongram.app.features.chats.tools.i18n.ToolsI18n.current
            com.anongram.app.features.chats.tools.ForwardTargetPickerScreen(
                activeSessions = chatsState.sessions,
                titleOverride = toolsStrings.selectChatTitle,
                multiSelectMode = true,
                sharedPreviewText = sharePayload.text,
                sharedPreviewUris = sharePayload.uris,
                onClose = { com.anongram.app.features.chats.tools.IncomingShareBus.clear() },
                onConfirmMultiSelect = { targets, comment ->
                    val combinedText = listOfNotNull(
                        sharePayload.text?.takeIf { it.isNotBlank() },
                        comment.takeIf { it.isNotBlank() }
                    ).joinToString("\n")
                    val uris = sharePayload.uris
                    val attachment: com.anongram.app.features.chats.messages.domain.MessageAttachment? = when {
                        uris.size == 1 -> com.anongram.app.features.chats.messages.domain.MessageAttachment.Photo(
                            label = "Photo",
                            colorSeed = 1,
                            uri = uris.first()
                        )
                        uris.size > 1 -> com.anongram.app.features.chats.messages.domain.MessageAttachment.MediaAlbum(
                            items = uris.take(10).map {
                                com.anongram.app.features.chats.messages.domain.MessageAttachment.AlbumMediaItem(uri = it)
                            }
                        )
                        else -> null
                    }
                    scope.launch {
                        val now = System.currentTimeMillis()
                        targets.forEach { target ->
                            messagesRepository.addMessage(
                                target.id,
                                com.anongram.app.features.chats.messages.domain.ChatMessage(
                                    id = "share_${System.nanoTime()}_${target.id}",
                                    direction = com.anongram.app.features.chats.messages.domain.MessageDirection.OUTGOING,
                                    text = combinedText,
                                    epochMs = now,
                                    status = com.anongram.app.features.chats.messages.domain.MessageStatus.SENT,
                                    attachment = attachment
                                )
                            )
                        }
                        com.anongram.app.features.chats.tools.IncomingShareBus.clear()
                        com.anongram.app.core.ui.AnonToastController.show("Отправлено (${targets.size})")
                        targets.firstOrNull()?.let { openSession(it) }
                    }
                },
                onSelectSavedMessages = {
                    val saved = chatsState.sessions.firstOrNull { it.id == "0" }
                    if (saved != null) {
                        val combinedText = sharePayload.text.orEmpty()
                        val uris = sharePayload.uris
                        val attachment: com.anongram.app.features.chats.messages.domain.MessageAttachment? = when {
                            uris.size == 1 -> com.anongram.app.features.chats.messages.domain.MessageAttachment.Photo(
                                label = "Photo",
                                colorSeed = 1,
                                uri = uris.first()
                            )
                            uris.size > 1 -> com.anongram.app.features.chats.messages.domain.MessageAttachment.MediaAlbum(
                                items = uris.take(10).map {
                                    com.anongram.app.features.chats.messages.domain.MessageAttachment.AlbumMediaItem(uri = it)
                                }
                            )
                            else -> null
                        }
                        scope.launch {
                            messagesRepository.addMessage(
                                saved.id,
                                com.anongram.app.features.chats.messages.domain.ChatMessage(
                                    id = "share_${System.nanoTime()}_0",
                                    direction = com.anongram.app.features.chats.messages.domain.MessageDirection.OUTGOING,
                                    text = combinedText,
                                    epochMs = System.currentTimeMillis(),
                                    status = com.anongram.app.features.chats.messages.domain.MessageStatus.SENT,
                                    attachment = attachment
                                )
                            )
                            com.anongram.app.features.chats.tools.IncomingShareBus.clear()
                            openSession(saved)
                        }
                    } else {
                        com.anongram.app.features.chats.tools.IncomingShareBus.clear()
                    }
                },
                onSelectSession = { target ->
                    com.anongram.app.features.chats.tools.IncomingShareBus.clear()
                    openSession(target)
                },
                onSelectGlobalItem = { name, handle ->
                    com.anongram.app.features.chats.tools.IncomingShareBus.clear()
                    scope.launch {
                        val target = chatsViewModel.findOrCreateDirectChat(name, handle)
                        openSession(target)
                    }
                }
            )
        }

        // Остров виден только на корневых экранах: любой дочерний экран
        // (чат, поиск, контакты, архив, QR, язык, AI) его скрывает.
        val isRootScreen = selectedSession == null && !isSearchOpen && !isContactsOpen &&
            !isArchiveOpen && !isQrOpen && !isDirectScannerOpen && !isLanguageOpen && incomingShare == null &&
            !isLocalAiOpen && !isLocalAiModulesOpen && !isQuickNewContactOpen && !isCreateGroupOpen &&
            !(currentTab == 2 && isSettingsSubScreenOpen) &&
            !(currentTab == 3 && isProfileSubScreenOpen)

        AnimatedVisibility(
            visible = isRootScreen,
            enter = slideInVertically(initialOffsetY = { it }) + fadeIn(),
            exit = slideOutVertically(targetOffsetY = { it }) + fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter)
        ) {
            MainFloatingIsland(
                currentTab = currentTab,
                onTabSelected = { currentTab = it },
                onQrClick = { isDirectScannerOpen = true },
                onChatsLongClick = { activeLongPressMenu = IslandLongPressMenu.CHATS },
                onProfileLongClick = { activeLongPressMenu = IslandLongPressMenu.PROFILE },
                modifier = Modifier.safeNavigationBarPadding()
            )
        }
        } // end hazeSource(rootMenuHaze)

        val accounts by MultiAccountStore.accounts.collectAsState()
        val activeAccountId by MultiAccountStore.activeAccountId.collectAsState()
        val currentProfileAvatar by ProfileAvatarStore.avatar.collectAsState()
        val contactsList by contactsViewModel.contacts.collectAsState()
        val mainChatsState by chatsViewModel.uiState.collectAsState()

        androidx.compose.runtime.LaunchedEffect(Unit) {
            com.anongram.app.features.settings.data_storage.ui.DataStorageNavigationBus.openChatFlow.collect { targetChatId ->
                val target = mainChatsState.sessions.firstOrNull { it.id == targetChatId }
                    ?: mainChatsState.archivedSessions.firstOrNull { it.id == targetChatId }
                if (target != null) {
                    currentTab = 0
                    isSettingsSubScreenOpen = false
                    openSession(target)
                }
            }
        }

        androidx.compose.runtime.LaunchedEffect(Unit) {
            com.anongram.app.core.db.schema.chats.ChatsDbDao.chatDeletedFlow.collect { deletedId ->
                if (selectedSession?.id == deletedId) {
                    selectedSession = null
                }
            }
        }

        androidx.compose.runtime.LaunchedEffect(
            mainChatsState.sessions,
            mainChatsState.archivedSessions,
            selectedSession?.id
        ) {
            val activeId = selectedSession?.id ?: return@LaunchedEffect
            val fresh = mainChatsState.sessions.firstOrNull { it.id == activeId }
                ?: mainChatsState.archivedSessions.firstOrNull { it.id == activeId }
            if (fresh != null && fresh != selectedSession) {
                selectedSession = fresh
            }
        }

        IslandLongPressOverlay(
            activeMenu = activeLongPressMenu,
            hazeState = rootMenuHaze,
            accounts = accounts,
            activeAccountId = activeAccountId,
            currentProfileAvatar = currentProfileAvatar,
            archivedCount = mainChatsState.archivedSessions.size,
            contacts = contactsList,
            onDismiss = { activeLongPressMenu = IslandLongPressMenu.NONE },
            onAddAccount = onAddAccount,
            onSelectAccount = { accountId ->
                val appCtx = context.applicationContext
                scope.launch {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        MultiAccountStore.switchAccount(appCtx, accountId)
                    }
                    currentTab = 3
                }
            },
            onOpenArchive = { openArchive() },
            onOpenSaved = { chatsViewModel.uiState.value.sessions.firstOrNull { it.id == "0" }?.let { openSession(it) } },
            onAddContact = { isQuickNewContactOpen = true },
            onCreateGroup = { openCreateGroup() },
            onOpenContact = { contact ->
                scope.launch {
                    val session = chatsViewModel.findOrCreateDirectChat(
                        contact.name,
                        contact.publicIdHex.ifBlank { contact.fingerprint }
                    )
                    openSession(session)
                }
            }
        )

        if (isCreateGroupOpen) {
            androidx.activity.compose.PredictiveBackHandler(
                enabled = !isCreateGroupInnerStepOpen && navConfig.transitionType != TransitionType.INSTANT
            ) { backEvents ->
                isCreateGroupExiting = true
                try {
                    backEvents.collect { ev ->
                        createGroupProgress.snapTo(ev.progress.coerceIn(0f, 1f) * 0.34f)
                    }
                    closeCreateGroup()
                } catch (_: kotlinx.coroutines.CancellationException) {
                    scope.snapBackOverlay(createGroupProgress, navConfig) { isCreateGroupExiting = false }
                }
            }
            BackHandler(
                enabled = !isCreateGroupInnerStepOpen && navConfig.transitionType == TransitionType.INSTANT
            ) { closeCreateGroup() }
            val activeAccount = accounts.firstOrNull { it.id == activeAccountId }
            val ownerName = activeAccount?.displayName?.ifBlank { activeAccount.handle } ?: "Anon"
            val ownerAvatarUri = when (val av = currentProfileAvatar) {
                is com.anongram.app.features.profile.avatar.ProfileAvatar.Photo -> av.uriString
                is com.anongram.app.features.profile.avatar.ProfileAvatar.Video -> av.uriString
                else -> null
            }
            AnonGramTransitionScreen(
                progress = createGroupProgress.value,
                isExit = isCreateGroupExiting,
                config = navConfig,
                modifier = Modifier
                    .zIndex(25f)
                    .swipeBackGesture(
                        enabled = navConfig.allowFullWidthSwipe && !isCreateGroupInnerStepOpen,
                        edgeOnly = true,
                        onDragStart = { isCreateGroupExiting = true },
                        onDragProgress = { p -> scope.launch { createGroupProgress.snapTo(p) } },
                        onDragEnd = { shouldClose ->
                            if (shouldClose) closeCreateGroup()
                            else scope.snapBackOverlay(createGroupProgress, navConfig) { isCreateGroupExiting = false }
                        }
                    )
            ) {
                com.anongram.app.features.chats.group.api.CreateGroupFlowHost(
                    contacts = contactsList,
                    ownerName = ownerName,
                    ownerId = activeAccountId ?: "self",
                    ownerAvatarUri = ownerAvatarUri,
                    onInnerStepChange = { isCreateGroupInnerStepOpen = it },
                    onGroupCreated = { groupSession ->
                        isCreateGroupOpen = false
                        isCreateGroupExiting = false
                        isCreateGroupInnerStepOpen = false
                        chatsViewModel.upsertGroupSession(groupSession)
                        openSession(groupSession)
                    },
                    onClose = { closeCreateGroup() }
                )
            }
        }

        if (isQuickNewContactOpen) {
            NewContactScreen(
                onBack = { isQuickNewContactOpen = false },
                onCreate = { firstName, lastName, note ->
                    val fullName = listOf(firstName.trim(), lastName.trim())
                        .filter { it.isNotEmpty() }
                        .joinToString(" ")
                        .ifEmpty { "Anon" }
                    val cleanNote = com.anongram.app.features.contacts.data.ContactNotesStore.clampNote(note.trim())
                    val newContact = Contact(
                        id = "c_${System.currentTimeMillis()}",
                        name = fullName,
                        fingerprint = "0x" + System.currentTimeMillis().toString(16).takeLast(8).uppercase(),
                        note = cleanNote,
                        isOnline = false
                    )
                    contactsViewModel.saveContact(newContact)
                    isQuickNewContactOpen = false
                }
            )
        }

        // Глобальные оверлеи карточки плеера: открываются из любого таба поверх всего интерфейса
        if (!showDetailOverlay && audioPlayerState.isSheetOpen) {
            ChatMusicPlayerSheet(
                controller = audioController,
                onDismiss = { audioController.closeSheet() }
            )
        }

        if (!showDetailOverlay && audioPlayerState.isFullScreenOpen) {
            MusicFullScreenPlayer(
                controller = audioController,
                onDismiss = { audioController.closeFullScreen() }
            )
        }

        val needsNotifPermission = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU &&
            androidx.core.content.ContextCompat.checkSelfPermission(
                context,
                android.Manifest.permission.POST_NOTIFICATIONS
            ) != android.content.pm.PackageManager.PERMISSION_GRANTED
        var showNotifPermissionSheet by remember { mutableStateOf(needsNotifPermission) }
        val notifPermLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
            contract = androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
        ) { granted ->
            showNotifPermissionSheet = false
            if (granted) {
                com.anongram.app.features.push.service.AnonChatSyncService.start(context)
            }
        }
        if (showNotifPermissionSheet) {
            com.anongram.app.features.push.ui.NotificationPermissionSheet(
                onContinueClick = {
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                        val activity = context as? android.app.Activity
                        val prefs = context.getSharedPreferences("anongram_push_prefs", android.content.Context.MODE_PRIVATE)
                        val alreadyAsked = prefs.getBoolean("asked_notif_perm", false)
                        val canShowRationale = activity != null &&
                            androidx.core.app.ActivityCompat.shouldShowRequestPermissionRationale(
                                activity,
                                android.Manifest.permission.POST_NOTIFICATIONS
                            )
                        if (alreadyAsked && !canShowRationale) {
                            showNotifPermissionSheet = false
                            val settingsIntent = android.content.Intent(
                                android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS
                            ).apply {
                                putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName)
                            }
                            runCatching { context.startActivity(settingsIntent) }
                        } else {
                            prefs.edit().putBoolean("asked_notif_perm", true).apply()
                            notifPermLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                        }
                    } else {
                        showNotifPermissionSheet = false
                    }
                },
                onDismissClick = { showNotifPermissionSheet = false }
            )
        }
    }
    }
}

/** Открытие оверлея: подложить экран под анимацию входа. */
private fun CoroutineScope.openOverlay(
    progress: Animatable<Float, *>,
    config: NavigationTransitionConfig,
    show: () -> Unit
) {
    launch {
        val skipEnter = config.transitionType == TransitionType.INSTANT ||
            (config.transitionType.isBidirectional && !config.enableEnterAnimation && !config.enableBaseSmoothEnter) ||
            (!config.transitionType.isBidirectional && !config.enableBaseSmoothEnter)
        if (skipEnter) {
            progress.snapTo(0f)
            show()
        } else {
            progress.snapTo(1f)
            show()
            androidx.compose.runtime.withFrameNanos { }
            if (config.transitionType == TransitionType.PARTICLE_DISSOLVE) {
                androidx.compose.runtime.withFrameNanos { }
            }
            progress.animateTo(
                targetValue = 0f,
                animationSpec = if (config.transitionType == TransitionType.SPRING_SWIPE) {
                    PhysicsSprings.screenSpringSpec(
                        damping = config.springDamping,
                        stiffness = config.springStiffness * config.speedMultiplier
                    )
                } else {
                    tween(durationMillis = config.effectiveDurationMs)
                }
            )
        }
    }
}

/** Закрытие оверлея: анимация выхода, затем скрытие. */
private fun CoroutineScope.closeOverlay(
    progress: Animatable<Float, *>,
    config: NavigationTransitionConfig,
    hide: () -> Unit
) {
    launch {
        if (config.transitionType != TransitionType.INSTANT) {
            progress.animateTo(
                targetValue = 1f,
                animationSpec = if (config.transitionType == TransitionType.SPRING_SWIPE) {
                    PhysicsSprings.screenSpringSpec(
                        damping = config.springDamping,
                        stiffness = config.springStiffness * config.speedMultiplier
                    )
                } else {
                    tween(durationMillis = config.effectiveDurationMs)
                }
            )
        }
        hide()
        progress.snapTo(0f)
    }
}

/** Возврат оверлея на место при отмене свайпа или системного Predictive Back. */
private fun CoroutineScope.snapBackOverlay(
    progress: Animatable<Float, *>,
    config: NavigationTransitionConfig,
    onDone: () -> Unit = {}
) {
    launch {
        if (config.transitionType == TransitionType.INSTANT) {
            progress.snapTo(0f)
        } else {
            progress.animateTo(
                targetValue = 0f,
                animationSpec = if (config.transitionType == TransitionType.SPRING_SWIPE) {
                    PhysicsSprings.screenSpringSpec(
                        damping = config.springDamping,
                        stiffness = config.springStiffness * config.speedMultiplier
                    )
                } else {
                    tween(durationMillis = config.effectiveDurationMs)
                }
            )
        }
        onDone()
    }
}
