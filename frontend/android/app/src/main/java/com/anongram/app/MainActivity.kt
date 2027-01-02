package com.anongram.app

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.fragment.app.FragmentActivity
import androidx.compose.ui.draw.blur
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.calculateWindowSizeClass
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.features.chats.mainmenu.components.ChatListSkeleton
import com.anongram.app.core.i18n.AppLanguage
import com.anongram.app.core.i18n.LanguageSettingsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import com.anongram.app.core.theme.AnonGramTheme
import com.anongram.app.core.theme.SharedPrefsThemeRepository
import com.anongram.app.core.theme.ThemeController
import com.anongram.app.core.ui.isSecureContentVisible
import com.anongram.app.core.ui.safeNavigationBarPadding
import com.anongram.app.core.ui.shouldBlurSecureContent
import com.anongram.app.features.auth.data.repository.AuthRepositoryImpl
import com.anongram.app.features.auth.domain.model.AuthState
import com.anongram.app.features.auth.ui.navigation.AuthNavGraph
import com.anongram.app.features.auth.ui.state.AuthViewModel
import com.anongram.app.features.navigation.MainAppShell
import com.anongram.app.features.settings.security.data.PasscodeStore
import com.anongram.app.features.settings.security.ui.components.PasscodeLockOverlay
import com.anongram.app.features.settings.security.ui.components.PasscodeScreenMode
import com.anongram.app.features.settings.security.ui.components.ShieldOrbView

/**
 * Главная точка входа в приложение AnonGram.
 *
 * Интегрирует:
 * - Edge-to-Edge полноэкранный режим;
 * - WindowSizeClass для адаптивного дизайна под планшеты и смартфоны;
 * - Контроллер тем оформления AnonGram;
 * - Модуль авторизации: проверяет сессию пользователя и плавно переключает
 *   между графом авторизации [AuthNavGraph] и основным интерфейсом [MainAppShell].
 */
class MainActivity : FragmentActivity() {

    private var hasWindowFocus by mutableStateOf(true)
    private var isInRecentsOrPaused by mutableStateOf(false)

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        hasWindowFocus = hasFocus
    }

    override fun onUserLeaveHint() {
        isInRecentsOrPaused = true
        super.onUserLeaveHint()
    }

    override fun onPause() {
        com.anongram.app.features.settings.notifications.sound.MessageSoundPlayer.setForeground(this,false)
        isInRecentsOrPaused = true
        com.anongram.app.features.transfer.MultiDeviceChatSyncManager.setForegroundOnline(this, false)
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        com.anongram.app.features.push.service.AnonChatSyncService.start(applicationContext)
        com.anongram.app.features.push.wake.FcmWakeSettings.scheduleRegistration(applicationContext)
        com.anongram.app.features.push.wake.NotificationInboxSync.enqueue(applicationContext)

        com.anongram.app.features.settings.notifications.sound.MessageSoundPlayer.setForeground(this,true)
        isInRecentsOrPaused = false
        com.anongram.app.features.transfer.MultiDeviceChatSyncManager.setForegroundOnline(this, true)
    }

    @OptIn(ExperimentalMaterial3WindowSizeClassApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        com.anongram.app.features.settings.dev.data.DevModeStore.ensureInitialized(applicationContext)
        com.anongram.app.features.transfer.AnonBackgroundSyncScheduler.ensureStarted(applicationContext)
        com.anongram.app.features.push.wake.NotificationInboxSync.ensureStarted(applicationContext)
        com.anongram.app.features.chats.media.data.TempCacheSweeper.sweepStaleCachesAsync(applicationContext)
        handleShareIntent(intent)
        handleDeepLinkIntent(intent)

        setContent {
            val windowSizeClass = calculateWindowSizeClass(this)
            val isSystemDark = isSystemInDarkTheme()
            val themeController = remember {
                ThemeController(SharedPrefsThemeRepository(applicationContext), initialSystemDark = isSystemDark)
            }
            SideEffect {
                themeController.updateSystemDark(isSystemDark)
            }
            val collectedScheme by themeController.scheme.collectAsState()
            val scheme = if (themeController.isFollowingSystem()) {
                themeController.resolveEffectiveScheme(isSystemDark)
            } else {
                collectedScheme
            }

            val authRepository = remember { AuthRepositoryImpl(applicationContext) }
            val authViewModel = remember { AuthViewModel(authRepository, applicationContext) }
            val authState by authViewModel.authState.collectAsState()

            AnonGramTheme(scheme = scheme, controller = themeController) {
                val showSecureCover = isInRecentsOrPaused && isSecureContentVisible(window)
                val blurSecureCover = showSecureCover && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    shouldBlurSecureContent(window)
                Box(modifier = Modifier.fillMaxSize().then(if (blurSecureCover) Modifier.blur(44.dp) else Modifier)) {
                    AnimatedContent(
                    targetState = authState,
                    transitionSpec = { fadeIn() togetherWith fadeOut() },
                    label = "main_auth_switch",
                    modifier = Modifier.fillMaxSize()
                ) { state ->
                    when (state) {
                        is AuthState.Loading -> {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(scheme.background),
                                contentAlignment = Alignment.Center
                            ) {
                                ShieldOrbView(size = 96.dp)
                            }
                        }

                        is AuthState.Unauthenticated -> {
                            AuthNavGraph(
                                viewModel = authViewModel,
                                onAuthSuccess = {
                                    // При успешной авторизации authRepository автоматически эмитит Authenticated
                                }
                            )
                        }

                        is AuthState.Authenticated -> {
                            LaunchedEffect(Unit) {
                                com.anongram.app.features.chats.media.voice.stt.tinyasr.TinyAsrBootstrap.start(applicationContext)
                            }
                            val lang by LanguageSettingsStore.language.collectAsState()
                            val isRu = lang == AppLanguage.RU
                            val activeAccountScopeId by com.anongram.app.features.auth.data.MultiAccountStore
                                .activeAccountId.collectAsState()
                            val secPrefs = remember {
                                applicationContext.getSharedPreferences("anongram_security_settings", Context.MODE_PRIVATE)
                            }
                            var passcodeEnabled by remember(state.identity.publicId, activeAccountScopeId) {
                                mutableStateOf(PasscodeStore.isPasscodeEnabled(applicationContext))
                            }
                            val freshlyRegistered = remember { authViewModel.consumeRegistrationActivated() }
                            var isUnlocked by remember(state.identity.publicId, activeAccountScopeId) {
                                mutableStateOf(!passcodeEnabled || freshlyRegistered || AnonGramEncryptedDb.isUnlocked())
                            }
                            var showEnablePrompt by remember { mutableStateOf(!passcodeEnabled) }
                            var isCreatingPasscode by remember { mutableStateOf(false) }
                            var isAddingAccount by remember { mutableStateOf(false) }
                            var blurInRecents by remember {
                                mutableStateOf(secPrefs.getBoolean("key_blur_in_recents", false))
                            }
                            var passcodePromptBannerEnabled by remember {
                                mutableStateOf(secPrefs.getBoolean("key_passcode_prompt_banner", false))
                            }
                            var autoLockOption by remember {
                                mutableStateOf(secPrefs.getString("key_autolock_option", "через 1 мин.") ?: "через 1 мин.")
                            }
                            var lastInteractionMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

                            DisposableEffect(secPrefs) {
                                val listener = SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
                                    when (key) {
                                        "key_blur_in_recents" -> {
                                            blurInRecents = prefs.getBoolean("key_blur_in_recents", false)
                                        }
                                        "key_passcode_prompt_banner" -> {
                                            passcodePromptBannerEnabled = prefs.getBoolean("key_passcode_prompt_banner", false)
                                        }
                                        "key_autolock_option" -> {
                                            autoLockOption = prefs.getString("key_autolock_option", "через 1 мин.")
                                                ?: "через 1 мин."
                                        }
                                    }
                                }
                                secPrefs.registerOnSharedPreferenceChangeListener(listener)
                                onDispose { secPrefs.unregisterOnSharedPreferenceChangeListener(listener) }
                            }

                            val lifecycleOwner = LocalLifecycleOwner.current
                            DisposableEffect(lifecycleOwner) {
                                val observer = LifecycleEventObserver { _, event ->
                                    when (event) {
                                        Lifecycle.Event.ON_START, Lifecycle.Event.ON_RESUME -> {
                                            isInRecentsOrPaused = false
                                            val enabled = PasscodeStore.isPasscodeEnabled(applicationContext)
                                            passcodeEnabled = enabled
                                            blurInRecents = secPrefs.getBoolean("key_blur_in_recents", false)
                                            autoLockOption = secPrefs.getString("key_autolock_option", "через 1 мин.")
                                                ?: "через 1 мин."
                                            if (!enabled) {
                                                isUnlocked = true
                                                if (event == Lifecycle.Event.ON_START) {
                                                    showEnablePrompt = true
                                                }
                                                com.anongram.app.features.transfer.MultiDeviceChatSyncManager
                                                    .triggerForegroundCatchUp(applicationContext)
                                            } else {
                                                lastInteractionMs = System.currentTimeMillis()
                                                if (isUnlocked) {
                                                    com.anongram.app.features.transfer.MultiDeviceChatSyncManager
                                                        .triggerForegroundCatchUp(applicationContext)
                                                }
                                            }
                                        }
                                        Lifecycle.Event.ON_PAUSE -> {
                                            isInRecentsOrPaused = true
                                        }
                                        Lifecycle.Event.ON_STOP -> {
                                            isInRecentsOrPaused = true
                                            val enabled = PasscodeStore.isPasscodeEnabled(applicationContext)
                                            val opt = secPrefs.getString("key_autolock_option", "через 1 мин.")
                                                ?: "через 1 мин."
                                            val isDisabledOpt = opt.equals("выключена", ignoreCase = true) ||
                                                opt.equals("Disabled", ignoreCase = true)
                                            if (enabled && !isDisabledOpt) {
                                                isUnlocked = false
                                                AnonGramEncryptedDb.lock()
                                            }
                                        }
                                        else -> Unit
                                    }
                                }
                                lifecycleOwner.lifecycle.addObserver(observer)
                                onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
                            }

                            // Адаптивная автоблокировка при бездействии внутри приложения (макс 15 мин)
                            LaunchedEffect(passcodeEnabled, isUnlocked, autoLockOption) {
                                if (!passcodeEnabled || !isUnlocked) return@LaunchedEffect
                                val timeoutMs = parseAutoLockTimeoutMs(autoLockOption) ?: return@LaunchedEffect
                                while (true) {
                                    delay(1000)
                                    val liveEnabled = PasscodeStore.isPasscodeEnabled(applicationContext)
                                    val liveOpt = secPrefs.getString("key_autolock_option", autoLockOption) ?: autoLockOption
                                    if (!liveEnabled) break
                                    val liveTimeout = parseAutoLockTimeoutMs(liveOpt) ?: break
                                    if (System.currentTimeMillis() - lastInteractionMs >= liveTimeout) {
                                        isUnlocked = false
                                        AnonGramEncryptedDb.lock()
                                        break
                                    }
                                    if (liveTimeout != timeoutMs) {
                                        autoLockOption = liveOpt
                                    }
                                }
                            }

                            LaunchedEffect(passcodeEnabled, state.identity.publicId, activeAccountScopeId) {
                                // Не позволяем устаревшему state.identity откатывать DB-scope назад на старый аккаунт в момент переключения!
                                val stateScope = AnonGramEncryptedDb.normalizeScope(state.identity.publicId)
                                if (!activeAccountScopeId.isNullOrBlank() && activeAccountScopeId != stateScope) {
                                    return@LaunchedEffect
                                }
                                if (!passcodeEnabled) {
                                    withContext(Dispatchers.IO) {
                                        runCatching {
                                            AnonGramEncryptedDb.setActiveAccountScope(
                                                applicationContext,
                                                state.identity.publicId,
                                                lockCurrent = false
                                            )
                                            AnonGramEncryptedDb.ensureOpenWithoutPasscode(applicationContext)
                                        }
                                    }
                                }
                            }

                            val shouldBlurRecents = (!hasWindowFocus || isInRecentsOrPaused) && blurInRecents && !showSecureCover

                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .pointerInput(Unit) {
                                        awaitPointerEventScope {
                                            while (true) {
                                                awaitPointerEvent(PointerEventPass.Initial)
                                                lastInteractionMs = System.currentTimeMillis()
                                            }
                                        }
                                    }
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .then(
                                            if (shouldBlurRecents && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                                Modifier.blur(36.dp)
                                            } else {
                                                Modifier
                                            }
                                        )
                                ) {
                                val activeAccountId by com.anongram.app.features.auth.data.MultiAccountStore
                                    .activeAccountId.collectAsState()
                                androidx.compose.runtime.key(activeAccountId ?: "default") {
                                    MainAppShell(
                                        themeController = themeController,
                                        widthSizeClass = windowSizeClass.widthSizeClass,
                                        onLogout = { authViewModel.logout() },
                                        onBurnAccountForever = { onComplete ->
                                            authViewModel.burnAccountForever(onComplete)
                                        },
                                        onAddAccount = { isAddingAccount = true },
                                        allowShortcutNavigation = isUnlocked && !isAddingAccount && !isCreatingPasscode
                                    )
                                }
                                }

                                val pendingInviteCode by com.anongram.app.features.chats.group.invites.GroupInvitePreviewBus
                                    .pendingCode.collectAsState()
                                pendingInviteCode?.let { inviteCode ->
                                    com.anongram.app.features.chats.group.invites.GroupJoinPreviewSheet(
                                        code = inviteCode,
                                        onJoined = { joinedGroup ->
                                            com.anongram.app.features.chats.group.invites.GroupInvitePreviewBus.dismiss()
                                            com.anongram.app.core.navigation.PendingDeepLinkBus.emit("anongram://group/${joinedGroup.groupId}")
                                        },
                                        onDismiss = {
                                            com.anongram.app.features.chats.group.invites.GroupInvitePreviewBus.dismiss()
                                        }
                                    )
                                }

                                if (shouldBlurRecents) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .background(scheme.background.copy(alpha = 0.36f))
                                    )
                                }

                                AnimatedVisibility(
                                    visible = isAddingAccount,
                                    enter = fadeIn(),
                                    exit = fadeOut(),
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .zIndex(60f)
                                ) {
                                    AuthNavGraph(
                                        viewModel = authViewModel,
                                        isAddAccountMode = true,
                                        onCancelAddAccount = { isAddingAccount = false },
                                        onAuthSuccess = {
                                            com.anongram.app.features.auth.data.MultiAccountStore.syncCurrentIdentity(applicationContext)
                                            isAddingAccount = false
                                        }
                                    )
                                }

                                // Нижняя карточка-напоминание (по умолчанию выключена, управляется в Настройки -> Безопасность)
                                AnimatedVisibility(
                                    visible = !passcodeEnabled && showEnablePrompt && passcodePromptBannerEnabled && !isCreatingPasscode,
                                    enter = slideInVertically(initialOffsetY = { it }) + fadeIn(),
                                    exit = slideOutVertically(targetOffsetY = { it }) + fadeOut(),
                                    modifier = Modifier
                                        .align(Alignment.BottomCenter)
                                        .safeNavigationBarPadding()
                                        .padding(horizontal = 16.dp, vertical = 14.dp)
                                        .zIndex(50f)
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(22.dp))
                                            .background(scheme.islandBg)
                                            .border(0.8.dp, scheme.islandBorder, RoundedCornerShape(22.dp))
                                            .clickable { isCreatingPasscode = true }
                                            .padding(horizontal = 16.dp, vertical = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(38.dp)
                                                .clip(RoundedCornerShape(12.dp))
                                                .background(scheme.accentSoft),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = Icons.Outlined.Lock,
                                                contentDescription = null,
                                                tint = scheme.accent,
                                                modifier = Modifier.size(20.dp)
                                            )
                                        }
                                        Spacer(modifier = Modifier.width(12.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = if (isRu) "Включить код-пароль" else "Enable Passcode",
                                                color = scheme.textPrimary,
                                                fontSize = 14.5.sp,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                            Text(
                                                text = if (isRu) {
                                                    "Защита чатов и шифрование базы"
                                                } else {
                                                    "Protect chats & encrypt local database"
                                                },
                                                color = scheme.textSecondary,
                                                fontSize = 12.sp
                                            )
                                        }
                                        IconButton(
                                            onClick = { showEnablePrompt = false },
                                            modifier = Modifier.size(32.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Outlined.Close,
                                                contentDescription = if (isRu) "Закрыть" else "Dismiss",
                                                tint = scheme.textMuted,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    }
                                }

                                if (isCreatingPasscode) {
                                    PasscodeLockOverlay(
                                        mode = PasscodeScreenMode.CREATE,
                                        hasWindowFocus = hasWindowFocus && !isInRecentsOrPaused,
                                        onSuccess = {
                                            passcodeEnabled = true
                                            isUnlocked = true
                                            showEnablePrompt = false
                                            isCreatingPasscode = false
                                        },
                                        onBack = { isCreatingPasscode = false },
                                        modifier = Modifier.zIndex(70f)
                                    )
                                }

                                AnimatedVisibility(
                                    visible = passcodeEnabled && !isUnlocked,
                                    enter = EnterTransition.None,
                                    exit = fadeOut(tween(180)),
                                    modifier = Modifier.fillMaxSize().zIndex(80f)
                                ) {
                                    PasscodeLockOverlay(
                                        mode = PasscodeScreenMode.UNLOCK,
                                        allowBack = false,
                                        hasWindowFocus = hasWindowFocus && !isInRecentsOrPaused,
                                        onSuccess = {
                                            lastInteractionMs = System.currentTimeMillis()
                                            isUnlocked = true
                                        },
                                        onBack = {},
                                        onAccountSwitchWithPasscode = { targetId, rawPasscode ->
                                            com.anongram.app.features.auth.data.MultiAccountStore
                                                .switchAccount(applicationContext, targetId, rawPasscode = rawPasscode)
                                        },
                                        openingContent = { account -> ChatListSkeleton(account) }
                                    )
                                }
                            }
                        }
                    }
                    }
                    if (showSecureCover) {
                        val cover = if (blurSecureCover) scheme.surface.copy(alpha = 0.64f) else scheme.surface
                        Box(Modifier.fillMaxSize().background(cover).zIndex(210f))
                    }
                    com.anongram.app.core.ui.AnonToastHost(modifier = Modifier.zIndex(200f))
                }
            }
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShareIntent(intent)
        handleDeepLinkIntent(intent)
    }

    private fun handleDeepLinkIntent(intent: android.content.Intent?) {
        if (com.anongram.app.features.chats.shortcuts.data.ChatShortcutManager.accept(intent)) return
        if (intent?.action == com.anongram.app.features.chats.saved.data.SavedShortcut.ACTION) {
            com.anongram.app.features.chats.shortcuts.data.ChatShortcutManager.acceptLegacySaved()
            return
        }
        if (intent?.action != android.content.Intent.ACTION_VIEW) return
        val data = intent.data ?: return
        val raw = data.toString()
        if (com.anongram.app.features.chats.group.crypto.GroupTrustedInvite.isTrustedLink(raw)) {
            com.anongram.app.features.chats.group.invites.GroupInvitePreviewBus.show(raw)
            return
        }
        val isCustomScheme = data.scheme.equals("anongram", ignoreCase = true)
        val isAppLink = (data.scheme.equals("https", ignoreCase = true) || data.scheme.equals("http", ignoreCase = true)) &&
            (data.host.equals("api.anongram.kairat.engineer", ignoreCase = true) ||
                data.host.equals("anongram.kairat.engineer", ignoreCase = true)) &&
            data.path.orEmpty().startsWith("/q/", ignoreCase = true)
        val rawPath = data.path.orEmpty().trim()
        val isAnonHost = data.host.equals("api.anongram.kairat.engineer", ignoreCase = true) ||
            data.host.equals("anongram.kairat.engineer", ignoreCase = true) ||
            data.host.equals("anongram.me", ignoreCase = true)
        val isHttp = data.scheme.equals("https", ignoreCase = true) || data.scheme.equals("http", ignoreCase = true)
        val publicGroupSeg = rawPath.removePrefix("/").trim()
        val isPublicGroupPath = isHttp && isAnonHost &&
            !rawPath.startsWith("/+") &&
            !rawPath.startsWith("/q/", ignoreCase = true) &&
            publicGroupSeg.length >= 5 &&
            !publicGroupSeg.contains('/') &&
            publicGroupSeg !in setOf("api", "ws", "health", "assets", "static")
        val isGroupInviteLink = isHttp && isAnonHost && (rawPath.startsWith("/+") || isPublicGroupPath)
        if (isGroupInviteLink) {
            val code = if (rawPath.startsWith("/+")) rawPath.removePrefix("/+").trim() else "@$publicGroupSeg"
            if (code.isNotBlank()) {
                com.anongram.app.features.chats.group.invites.GroupInvitePreviewBus.show(code)
            }
        }
        if (isCustomScheme || isAppLink || isGroupInviteLink) {
            com.anongram.app.core.navigation.PendingDeepLinkBus.emit(raw)
        }
    }

    @Suppress("DEPRECATION")
    private fun handleShareIntent(intent: android.content.Intent?) {
        val action = intent?.action ?: return
        if (action != android.content.Intent.ACTION_SEND && action != android.content.Intent.ACTION_SEND_MULTIPLE) return

        val sharedText = intent.getStringExtra(android.content.Intent.EXTRA_TEXT)
        val rawUris = mutableListOf<android.net.Uri>()
        if (action == android.content.Intent.ACTION_SEND) {
            intent.getParcelableExtra<android.net.Uri>(android.content.Intent.EXTRA_STREAM)?.let { rawUris.add(it) }
        } else {
            intent.getParcelableArrayListExtra<android.net.Uri>(android.content.Intent.EXTRA_STREAM)
                ?.filterNotNull()
                ?.let { rawUris.addAll(it) }
        }
        if (rawUris.isEmpty() && intent.clipData != null) {
            val clip = intent.clipData!!
            for (i in 0 until clip.itemCount) {
                clip.getItemAt(i)?.uri?.let { rawUris.add(it) }
            }
        }

        if (rawUris.isEmpty()) {
            if (!sharedText.isNullOrBlank()) {
                com.anongram.app.features.chats.tools.IncomingShareBus.emit(sharedText, emptyList())
            }
            return
        }

        val appCtx = applicationContext
        Thread {
            val shareDir = java.io.File(appCtx.cacheDir, "shared_media").apply { mkdirs() }
            val resolved = rawUris.mapNotNull { uri ->
                if (uri.scheme == "file") {
                    uri.toString()
                } else {
                    runCatching {
                        val mime = appCtx.contentResolver.getType(uri).orEmpty()
                        val ext = when {
                            mime.contains("png") -> ".png"
                            mime.contains("webp") -> ".webp"
                            mime.contains("gif") -> ".gif"
                            mime.contains("mp4") || mime.contains("video") -> ".mp4"
                            else -> ".jpg"
                        }
                        val dest = java.io.File(shareDir, "share_${System.nanoTime()}$ext")
                        appCtx.contentResolver.openInputStream(uri)?.use { input ->
                            dest.outputStream().use { output -> input.copyTo(output) }
                        }
                        if (dest.exists() && dest.length() > 0L) {
                            android.net.Uri.fromFile(dest).toString()
                        } else {
                            uri.toString()
                        }
                    }.getOrElse { uri.toString() }
                }
            }
            com.anongram.app.features.chats.tools.IncomingShareBus.emit(sharedText, resolved)
        }.start()
    }
}

private fun parseAutoLockTimeoutMs(option: String): Long? {
    val norm = option.lowercase()
    return when {
        norm.contains("выкл") || norm.contains("disabled") -> null
        norm.contains("30") && (norm.contains("сек") || norm.contains("sec")) -> 30_000L
        norm.contains("15") -> 15 * 60_000L
        norm.contains("10") -> 10 * 60_000L
        norm.contains("5") -> 5 * 60_000L
        norm.contains("3") -> 3 * 60_000L
        norm.contains("2") -> 2 * 60_000L
        norm.contains("1") -> 60_000L
        else -> 60_000L
    }
}
