package com.anongram.app.features.settings.navigation

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.i18n.AppLanguage
import com.anongram.app.core.i18n.LanguageSettingsStore
import com.anongram.app.core.navigation.AnonGramTransitionScreen
import com.anongram.app.core.navigation.PhysicsSprings
import com.anongram.app.core.navigation.TransitionType
import com.anongram.app.core.navigation.swipeBackGesture
import com.anongram.app.core.theme.CrimsonKillSwitch
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import com.anongram.app.features.auth.data.transfer.DeviceLinkCoordinator
import com.anongram.app.features.settings.account.ui.AccountSettingsScreen
import com.anongram.app.features.settings.account.ui.DeleteAccountBySeedScreen
import com.anongram.app.features.settings.battery.ui.BatterySettingsScreen
import com.anongram.app.features.settings.chat_settings.ui.ChatAppearanceSettingsScreen
import com.anongram.app.features.settings.chat_settings.ui.ChatThemeSettingsScreen
import com.anongram.app.features.settings.chat_settings.ui.ChatWallpapersSettingsScreen
import com.anongram.app.features.settings.data_storage.ui.DataStorageSettingsScreen
import com.anongram.app.features.settings.devices.ui.DevicesSettingsScreen
import com.anongram.app.features.settings.animations.data.AnimationsSettingsStore
import com.anongram.app.features.settings.animations.ui.AnimationsSettingsScreen
import com.anongram.app.features.settings.animations.ui.messages.MessageAnimationsSettingsScreen
import com.anongram.app.features.settings.animations.ui.transitions.ScreenTransitionsSettingsScreen
import com.anongram.app.features.settings.language.ui.LanguageSettingsScreen
import com.anongram.app.features.settings.main.ui.SettingsMainScreen
import com.anongram.app.features.settings.modules.ui.ModulesSettingsScreen
import com.anongram.app.features.settings.modules.ui.ai.LocalAiModuleSettingsScreen
import com.anongram.app.features.settings.modules.ui.translation.TranslationModuleSettingsScreen
import com.anongram.app.features.settings.modules.ui.voice.VoiceModuleSettingsScreen
import com.anongram.app.features.settings.notifications.ui.NotificationsSettingsScreen
import com.anongram.app.features.settings.privacy.ui.PrivacySecuritySettingsScreen
import com.anongram.app.features.settings.security.ui.SecuritySettingsScreen
import com.anongram.app.features.settings.search.ui.SettingsSearchScreen
import com.anongram.app.features.profile.avatar.ProfileAvatarEditorScreen
import com.anongram.app.features.profile.avatar.ProfileAvatarPickerScreen
import com.anongram.app.features.settings.qr.ui.MyQrCodeScreen
import com.anongram.app.features.settings.qr.ui.QrCameraScannerScreen
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

/**
 * Навигационный хост раздела «Настройки» (`features/settings/`).
 * Обеспечивает плавные переходы между Главным меню, QR-хабом и всеми подразделами
 * через единый движок [AnonGramTransitionScreen].
 */
@Composable
fun SettingsNavHost(
    currentThemeId: String,
    onThemeSelect: (String) -> Unit,
    onLogout: () -> Unit = {},
    onAddAccount: () -> Unit = {},
    onBurnAccountForever: ((Result<Unit>) -> Unit) -> Unit = {},
    onSubScreenVisibilityChange: (Boolean) -> Unit = {},
    onAddContact: (com.anongram.app.features.contacts.common.Contact) -> Unit = {},
    onOpenChatWithContact: (com.anongram.app.features.qr.domain.VerifiedContactProfile) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val vault = remember { KeystoreVault(context) }
    val activeAccountId by com.anongram.app.features.auth.data.MultiAccountStore.activeAccountId.collectAsState()
    val profileMeta by com.anongram.app.features.profile.data.ProfileMetaStore.profileFlow.collectAsState()
    val identity = remember(activeAccountId) { vault.loadIdentity() }

    LaunchedEffect(activeAccountId) {
        com.anongram.app.features.profile.data.ProfileMetaStore.ensureLoaded(context)
    }

    var customDisplayName by remember(activeAccountId, identity?.publicId) {
        mutableStateOf(
            profileMeta?.displayName?.takeIf { it.isNotBlank() && !it.equals("null", true) }
                ?: identity?.nickname?.takeIf { it.isNotBlank() && !it.equals("null", true) }
                ?: "Anon"
        )
    }
    var customHandle by remember(activeAccountId, identity?.publicId) {
        mutableStateOf(
            profileMeta?.username?.removePrefix("@")?.takeIf { it.isNotBlank() && !it.equals("null", true) }
                ?: identity?.handle?.removePrefix("@")?.takeIf { it.isNotBlank() && !it.equals("null", true) }
                ?: vault.loadHandle()?.removePrefix("@")?.takeIf { it.isNotBlank() && !it.equals("null", true) }
                ?: ""
        )
    }
    LaunchedEffect(profileMeta, identity?.publicId) {
        val metaName = profileMeta?.displayName?.trim()?.takeIf { it.isNotBlank() && !it.equals("null", true) }
        val metaHandle = profileMeta?.username?.removePrefix("@")?.trim()?.takeIf { it.isNotBlank() && !it.equals("null", true) }
        if (metaName != null) customDisplayName = metaName
        if (metaHandle != null) customHandle = metaHandle
    }
    val publicKeyHex = identity?.masterVkHex ?: "8f91c2a0b47d12e8903fa12b94c8e391"
    val canonicalPublicId = identity?.publicId?.takeIf { it.isNotBlank() } ?: publicKeyHex

    var isResolvingQr by remember { mutableStateOf(false) }
    var resolvedQrTarget by remember { mutableStateOf<com.anongram.app.features.qr.domain.ResolvedQrTarget?>(null) }

    val animState by AnimationsSettingsStore.state.collectAsState()
    LaunchedEffect(Unit) {
        AnimationsSettingsStore.ensureInitialized(context)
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
    val backStack = remember { mutableStateListOf<SettingsRoute>(SettingsRoute.Main) }
    val currentRoute = backStack.lastOrNull() ?: SettingsRoute.Main

    fun handleScannedQr(raw: String) {
        if (isResolvingQr) return
        isResolvingQr = true
        scope.launch {
            val res = com.anongram.app.features.qr.domain.UniversalQrRouter.verifyAndResolve(context, raw)
            isResolvingQr = false
            when (res) {
                is com.anongram.app.features.qr.domain.ResolvedQrTarget.Error -> {
                    com.anongram.app.core.ui.AnonToastController.show(res.message, isLong = true)
                }
                else -> {
                    val top = backStack.lastOrNull()
                    if (top == SettingsRoute.QrScanner || top == SettingsRoute.DeviceLinkQrScanner) {
                        if (backStack.size > 1) backStack.removeAt(backStack.lastIndex)
                    }
                    resolvedQrTarget = res
                }
            }
        }
    }
    var underlayRoute by remember { mutableStateOf<SettingsRoute?>(null) }
    var isExiting by remember { mutableStateOf(false) }
    var showAvatarPickerSheet by remember { mutableStateOf(false) }
    val mediaPermissionCoordinator =
        com.anongram.app.features.chats.attach.permissions.rememberAttachPermissionCoordinator()
    var pendingEditorMedia by remember { mutableStateOf<Triple<Uri, Boolean, Long>?>(null) }
    val transitionProgress = remember { Animatable(0f) }

    LaunchedEffect(showAvatarPickerSheet, pendingEditorMedia, currentRoute) {
        onSubScreenVisibilityChange(showAvatarPickerSheet || pendingEditorMedia != null || currentRoute != SettingsRoute.Main)
    }

    val navigateTo: (SettingsRoute) -> Unit = { route ->
        if (route == SettingsRoute.ProfileAvatar) {
            mediaPermissionCoordinator.openWallpaperFlow {
                showAvatarPickerSheet = true
            }
        } else if (route is SettingsRoute.ProfileAvatarEditor) {
            pendingEditorMedia = Triple(Uri.parse(route.uriString), route.isVideo, route.durationMs)
        } else if (currentRoute != route) {
            val prev = currentRoute
            underlayRoute = prev
            isExiting = false
            isSystemGestureActive = false
            scope.launch {
                val skipEnter = navConfig.transitionType == TransitionType.INSTANT ||
                    (navConfig.transitionType.isBidirectional && !navConfig.enableEnterAnimation && !navConfig.enableBaseSmoothEnter) ||
                    (!navConfig.transitionType.isBidirectional && !navConfig.enableBaseSmoothEnter)
                if (skipEnter) {
                    transitionProgress.snapTo(0f)
                    backStack.add(route)
                    onSubScreenVisibilityChange(route != SettingsRoute.Main)
                } else {
                    transitionProgress.snapTo(1f)
                    backStack.add(route)
                    onSubScreenVisibilityChange(route != SettingsRoute.Main)
                    androidx.compose.runtime.withFrameNanos { }
                    if (navConfig.transitionType == TransitionType.PARTICLE_DISSOLVE) {
                        androidx.compose.runtime.withFrameNanos { }
                    }
                    transitionProgress.animateTo(
                        targetValue = 0f,
                        animationSpec = if (navConfig.transitionType == TransitionType.SPRING_SWIPE) {
                            PhysicsSprings.screenSpringSpec(
                                damping = navConfig.springDamping,
                                stiffness = navConfig.springStiffness * navConfig.speedMultiplier
                            )
                        } else {
                            tween(durationMillis = navConfig.effectiveDurationMs)
                        }
                    )
                }
                underlayRoute = null
            }
        }
    }

    val popBack: () -> Unit = {
        if (backStack.size > 1) {
            val target = backStack[backStack.lastIndex - 1]
            underlayRoute = target
            isExiting = true
            scope.launch {
                if (navConfig.transitionType != TransitionType.INSTANT) {
                    transitionProgress.animateTo(
                        targetValue = 1f,
                        animationSpec = if (navConfig.transitionType == TransitionType.SPRING_SWIPE) {
                            PhysicsSprings.screenSpringSpec(
                                damping = navConfig.springDamping,
                                stiffness = navConfig.springStiffness * navConfig.speedMultiplier
                            )
                        } else {
                            tween(durationMillis = navConfig.effectiveDurationMs)
                        }
                    )
                }
                if (backStack.size > 1) {
                    backStack.removeAt(backStack.lastIndex)
                }
                transitionProgress.snapTo(0f)
                isExiting = false
                isSystemGestureActive = false
                predictiveSwipeEdge = 0
                predictiveTouchYFraction = 0.5f
                predictiveReleaseProgress = 0f
                underlayRoute = null
                onSubScreenVisibilityChange((backStack.lastOrNull() ?: SettingsRoute.Main) != SettingsRoute.Main)
            }
        }
    }

    val cancelBackGesture: () -> Unit = {
        scope.launch {
            if (navConfig.transitionType != TransitionType.INSTANT) {
                transitionProgress.animateTo(
                    targetValue = 0f,
                    animationSpec = if (navConfig.transitionType == TransitionType.SPRING_SWIPE) {
                        PhysicsSprings.screenSpringSpec(
                            damping = navConfig.springDamping,
                            stiffness = navConfig.springStiffness * navConfig.speedMultiplier
                        )
                    } else {
                        tween(durationMillis = navConfig.effectiveDurationMs)
                    }
                )
            } else {
                transitionProgress.snapTo(0f)
            }
            isExiting = false
            isSystemGestureActive = false
            predictiveSwipeEdge = 0
            predictiveTouchYFraction = 0.5f
            predictiveReleaseProgress = 0f
            underlayRoute = null
        }
    }

    var hasInnerSubScreen by remember { mutableStateOf(false) }
    LaunchedEffect(currentRoute) {
        if (currentRoute != SettingsRoute.Security) {
            hasInnerSubScreen = false
        }
    }

    val isPureSwipeOrParallax = (navConfig.transitionType == TransitionType.SPRING_SWIPE ||
        navConfig.transitionType == TransitionType.CUPERTINO_PARALLAX) &&
        !navConfig.enableMiniCardCombo &&
        !navConfig.enablePredictiveBackCombo
    val usePredictiveBack = navConfig.transitionType != TransitionType.INSTANT && !isPureSwipeOrParallax
    androidx.activity.compose.BackHandler(enabled = backStack.size > 1 && !showAvatarPickerSheet && !hasInnerSubScreen && !usePredictiveBack) {
        popBack()
    }
    PredictiveBackHandler(enabled = backStack.size > 1 && !showAvatarPickerSheet && !hasInnerSubScreen && usePredictiveBack) { backEvents ->
        underlayRoute = backStack[backStack.lastIndex - 1]
        isExiting = true
        isPredictiveHolding = true
        predictiveReleaseProgress = 0f
        isSystemGestureActive = true
        val screenH = context.resources.displayMetrics.heightPixels.toFloat().coerceAtLeast(1f)
        try {
            backEvents.collect { event ->
                predictiveSwipeEdge = if (event.swipeEdge == 1) 1 else 0
                predictiveTouchYFraction = (event.touchY / screenH).coerceIn(0f, 1f)
                transitionProgress.snapTo(event.progress.coerceIn(0f, 1f) * 0.34f)
            }
            predictiveReleaseProgress = transitionProgress.value
            isPredictiveHolding = false
            popBack()
        } catch (_: CancellationException) {
            predictiveReleaseProgress = transitionProgress.value
            isPredictiveHolding = false
            cancelBackGesture()
        }
    }

    @Composable
    fun RenderRoute(route: SettingsRoute) {
        when (route) {
            SettingsRoute.Main -> {
                SettingsMainScreen(
                    onNavigate = navigateTo,
                    onLogout = onLogout,
                    onAddAccount = onAddAccount
                )
            }

            SettingsRoute.Search -> {
                SettingsSearchScreen(
                    onNavigate = navigateTo,
                    onBack = popBack
                )
            }

            SettingsRoute.MyQr -> {
                MyQrCodeScreen(
                    handle = customHandle,
                    publicKeyHex = canonicalPublicId,
                    onClose = popBack,
                    onOpenScanner = { navigateTo(SettingsRoute.QrScanner) }
                )
            }

            SettingsRoute.QrScanner -> {
                QrCameraScannerScreen(
                    onBack = popBack,
                    isScanningPaused = isResolvingQr || resolvedQrTarget != null,
                    showGalleryButton = true,
                    onQrDetected = ::handleScannedQr
                )
            }

            SettingsRoute.DeviceLinkQrScanner -> {
                QrCameraScannerScreen(
                    onBack = popBack,
                    isScanningPaused = isResolvingQr || resolvedQrTarget != null,
                    showGalleryButton = false,
                    onQrDetected = ::handleScannedQr
                )
            }

            SettingsRoute.Account -> {
                AccountSettingsScreen(
                    initialDisplayName = customDisplayName,
                    initialHandle = customHandle,
                    onSaveAccount = { newName, newHandle ->
                        customDisplayName = newName
                        customHandle = newHandle.uppercase()
                    },
                    onBack = popBack,
                    onLogout = onLogout,
                    onBurnAccountForever = onBurnAccountForever,
                    onOpenDeleteBySeed = { navigateTo(SettingsRoute.DeleteAccountBySeed) },
                    onAddAccount = onAddAccount
                )
            }

            SettingsRoute.DeleteAccountBySeed -> {
                DeleteAccountBySeedScreen(
                    onBack = popBack,
                    onAccountBurned = onLogout
                )
            }

            SettingsRoute.ProfileAvatar -> {
                ProfileAvatarPickerScreen(
                    displayName = customDisplayName,
                    subtitleText = "@$customHandle",
                    onPickMedia = { uri, isVideo, durationMs ->
                        navigateTo(
                            SettingsRoute.ProfileAvatarEditor(
                                uriString = uri.toString(),
                                isVideo = isVideo,
                                durationMs = durationMs
                            )
                        )
                    },
                    onBack = popBack
                )
            }

            is SettingsRoute.ProfileAvatarEditor -> {
                ProfileAvatarEditorScreen(
                    uri = Uri.parse(route.uriString),
                    isVideo = route.isVideo,
                    initialDurationMs = route.durationMs,
                    onSaved = {
                        showAvatarPickerSheet = false
                        popBack()
                    },
                    onBack = popBack
                )
            }

            SettingsRoute.ChatSettings -> {
                ChatAppearanceSettingsScreen(
                    currentThemeId = currentThemeId,
                    onThemeSelect = onThemeSelect,
                    onOpenChatTheme = { navigateTo(SettingsRoute.ChatTheme) },
                    onOpenChatWallpapers = {
                        mediaPermissionCoordinator.openWallpaperFlow {
                            navigateTo(SettingsRoute.ChatWallpapers)
                        }
                    },
                    onBack = popBack
                )
            }

            SettingsRoute.ChatTheme -> {
                ChatThemeSettingsScreen(
                    currentThemeId = currentThemeId,
                    onThemeSelect = onThemeSelect,
                    onBack = popBack
                )
            }

            SettingsRoute.ChatWallpapers -> {
                ChatWallpapersSettingsScreen(
                    onBack = popBack,
                    onInnerScreenActiveChange = { active -> hasInnerSubScreen = active }
                )
            }

            SettingsRoute.Privacy -> {
                PrivacySecuritySettingsScreen(
                    publicKeyHex = publicKeyHex,
                    onBack = popBack,
                    onInnerScreenActiveChange = { active -> hasInnerSubScreen = active }
                )
            }

            SettingsRoute.Security -> {
                SecuritySettingsScreen(
                    onBack = popBack,
                    onInnerScreenActiveChange = { active -> hasInnerSubScreen = active }
                )
            }

            SettingsRoute.Notifications -> {
                NotificationsSettingsScreen(
                    onBack = popBack,
                    onInnerScreenActiveChange = { active -> hasInnerSubScreen = active }
                )
            }

            SettingsRoute.DataStorage -> {
                DataStorageSettingsScreen(
                    onBack = popBack
                )
            }

            SettingsRoute.Animations -> {
                AnimationsSettingsScreen(
                    onOpenMessagesAnimations = { navigateTo(SettingsRoute.AnimationsMessages) },
                    onOpenTransitionsAnimations = { navigateTo(SettingsRoute.AnimationsTransitions) },
                    onBack = popBack
                )
            }

            SettingsRoute.AnimationsMessages -> {
                MessageAnimationsSettingsScreen(
                    onBack = popBack
                )
            }

            SettingsRoute.AnimationsTransitions -> {
                ScreenTransitionsSettingsScreen(
                    onBack = popBack
                )
            }

            SettingsRoute.Devices -> {
                DevicesSettingsScreen(
                    onOpenQrScanner = { navigateTo(SettingsRoute.DeviceLinkQrScanner) },
                    onBack = popBack,
                    onInnerScreenActiveChange = { active -> hasInnerSubScreen = active }
                )
            }

            SettingsRoute.Battery -> {
                BatterySettingsScreen(
                    onBack = popBack
                )
            }

            SettingsRoute.Language -> {
                LanguageSettingsScreen(
                    onBack = popBack
                )
            }

            SettingsRoute.Modules -> {
                ModulesSettingsScreen(
                    onOpenVoiceModule = { navigateTo(SettingsRoute.ModulesVoice) },
                    onOpenTinyAsrModule = { navigateTo(SettingsRoute.ModulesTinyAsr) },
                    onOpenTranslationModule = { navigateTo(SettingsRoute.ModulesTranslation) },
                    onOpenLocalAiModule = { navigateTo(SettingsRoute.ModulesLocalAi) },
                    onOpenFontsModule = { navigateTo(SettingsRoute.ModulesFonts) },
                    onBack = popBack
                )
            }

            SettingsRoute.ModulesVoice -> {
                VoiceModuleSettingsScreen(
                    onOpenTinyAsrModule = { navigateTo(SettingsRoute.ModulesTinyAsr) },
                    onBack = popBack
                )
            }

            SettingsRoute.ModulesTinyAsr -> {
                com.anongram.app.features.settings.modules.ui.tinyasr.TinyAsrModuleSettingsScreen(onBack = popBack)
            }

            SettingsRoute.ModulesTranslation -> {
                TranslationModuleSettingsScreen(
                    onBack = popBack
                )
            }

            SettingsRoute.ModulesLocalAi -> {
                LocalAiModuleSettingsScreen(
                    onBack = popBack
                )
            }

            SettingsRoute.ModulesFonts -> {
                com.anongram.app.features.settings.modules.ui.fonts.FontsModuleSettingsScreen(
                    onBack = popBack
                )
            }

            SettingsRoute.DevMode -> {
                com.anongram.app.features.settings.dev.ui.DevModeScreen(
                    onBack = popBack,
                    onPreviewSeedExport = { navigateTo(SettingsRoute.DevPreviewSeed) },
                    onPreviewOrbCeremony = { navigateTo(SettingsRoute.DevPreviewOrb) }
                )
            }

            SettingsRoute.DevPreviewSeed -> {
                val sampleIdentity = remember(identity, publicKeyHex) {
                    identity ?: com.anongram.app.features.auth.domain.model.UserIdentity(
                        publicId = publicKeyHex.take(32).padEnd(32, 'a'),
                        nickname = customDisplayName,
                        masterVkHex = publicKeyHex,
                        handle = customHandle
                    )
                }
                val sampleSeed = remember {
                    com.anongram.app.features.auth.domain.model.SeedPhrase(
                        words = listOf(
                            "abandon", "ability", "able", "about", "above", "absent", "absorb", "abstract",
                            "absurd", "abuse", "access", "accident", "account", "accuse", "achieve", "acid",
                            "acoustic", "acquire", "across", "act", "action", "actor", "actual", "adapt"
                        ),
                        language = com.anongram.app.features.auth.domain.model.SeedLanguage.EN
                    )
                }
                com.anongram.app.core.ui.AnonGramScreenSurface {
                    androidx.compose.foundation.layout.Column(modifier = Modifier.fillMaxSize()) {
                        com.anongram.app.features.auth.ui.components.AuthGlassHeader(
                            title = "Seed Export Preview",
                            hazeState = remember { dev.chrisbanes.haze.HazeState() },
                            scrollFraction = 0.4f,
                            onBack = popBack
                        )
                        com.anongram.app.features.auth.ui.registration.RegSeedExportScreen(
                            identity = sampleIdentity,
                            seedPhrase = sampleSeed,
                            confirmedBackup = true,
                            onConfirmedBackupChange = {},
                            onContinue = popBack,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            SettingsRoute.DevPreviewOrb -> {
                var demoProgress by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
                LaunchedEffect(Unit) {
                    while (true) {
                        for (i in 0..100) {
                            demoProgress = i / 100f
                            kotlinx.coroutines.delay(95L)
                        }
                        kotlinx.coroutines.delay(900L)
                    }
                }
                com.anongram.app.features.auth.ui.registration.RegOrbCreationScreen(
                    progress = demoProgress,
                    status = com.anongram.app.features.auth.registration.OrbCeremonyStatus.Running,
                    onStartOrRetry = {},
                    onContinueOffline = popBack,
                    onBackToEditHandle = popBack,
                    onBack = popBack
                )
            }
        }
    }

    val scheme = LocalAnonGramScheme.current
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(scheme.background)
    ) {
        underlayRoute?.let { bgRoute ->
            Box(modifier = Modifier.fillMaxSize()) {
                RenderRoute(bgRoute)
            }
        }

        AnonGramTransitionScreen(
            progress = transitionProgress.value,
            isExit = isExiting,
            config = navConfig,
            modifier = Modifier.swipeBackGesture(
                enabled = backStack.size > 1 && !showAvatarPickerSheet && !hasInnerSubScreen &&
                    pendingEditorMedia == null && !isResolvingQr && resolvedQrTarget == null,
                onDragStart = {
                    if (backStack.size > 1) {
                        underlayRoute = backStack[backStack.lastIndex - 1]
                        isExiting = true
                    }
                },
                onDragProgress = { p ->
                    if (navConfig.enableGesturePullCombo && navConfig.enableExitAnimation) {
                        scope.launch { transitionProgress.snapTo(p) }
                    }
                },
                onDragEnd = { shouldClose ->
                    if (shouldClose) popBack() else cancelBackGesture()
                }
            )
        ) {
            RenderRoute(currentRoute)
        }

        if (showAvatarPickerSheet) {
            ProfileAvatarPickerScreen(
                displayName = customDisplayName,
                subtitleText = "@$customHandle",
                onPickMedia = { uri, isVideo, durationMs ->
                    pendingEditorMedia = Triple(uri, isVideo, durationMs)
                },
                onBack = { showAvatarPickerSheet = false }
            )
        }

        val editorMedia = pendingEditorMedia
        if (editorMedia != null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(scheme.background)
            ) {
                ProfileAvatarEditorScreen(
                    uri = editorMedia.first,
                    isVideo = editorMedia.second,
                    initialDurationMs = editorMedia.third,
                    onSaved = {
                        pendingEditorMedia = null
                        showAvatarPickerSheet = false
                    },
                    onBack = { pendingEditorMedia = null }
                )
            }
        }

        com.anongram.app.features.qr.ui.UniversalQrResultHost(
            isResolving = isResolvingQr,
            resolvedTarget = resolvedQrTarget,
            onDismissTarget = { resolvedQrTarget = null },
            onAddContact = onAddContact,
            onOpenChatWithContact = { profile ->
                resolvedQrTarget = null
                onOpenChatWithContact(profile)
            },
            onShowContactQr = {
                resolvedQrTarget = null
                navigateTo(SettingsRoute.MyQr)
            },
            onDeviceLinkedSuccess = {
                if (currentRoute == SettingsRoute.QrScanner || currentRoute == SettingsRoute.DeviceLinkQrScanner) {
                    popBack()
                }
            }
        )
    }
}
