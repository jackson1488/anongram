package com.anongram.app.features.auth.registration

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.BuildConfig
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.AnonGramScreenSurface
import com.anongram.app.core.ui.safeNavigationBarPadding
import com.anongram.app.core.ui.safeStatusBarPadding
import com.anongram.app.features.auth.i18n.AuthI18n
import com.anongram.app.features.auth.ui.components.AuthBottomStepBar
import com.anongram.app.features.auth.ui.components.AuthGlassHeader
import com.anongram.app.features.auth.ui.registration.RegHandleStepScreen
import com.anongram.app.features.auth.ui.registration.RegPasswordStepScreen
import com.anongram.app.features.auth.ui.registration.RegRandomConfirmScreen
import com.anongram.app.features.auth.ui.registration.RegSeedExportScreen
import com.anongram.app.features.settings.dev.data.DevModeStore
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Контейнер шагов 1..4 регистрации:
 * - Перед переходом со шагов с вводом текста сперва закрывает клавиатуру, затем плавно перелистывает шаг;
 * - В Dev Mode / DEBUG в правом верхнем углу доступна кнопка «Пропустить (Dev)»,
 *   позволяющая быстро пропустить запоминание 24 слов и тест подтверждения для тестирования.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RegistrationFlowScreen(
    viewModel: RegistrationViewModel,
    onExitToWelcome: () -> Unit,
    onGoToLogin: () -> Unit,
    onProceedToAppPin: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scheme = LocalAnonGramScheme.current
    val draft by viewModel.state.collectAsState()
    val strings = AuthI18n.current
    val scope = rememberCoroutineScope()
    val hazeState = remember { HazeState() }
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current

    LaunchedEffect(Unit) {
        DevModeStore.ensureInitialized(context)
    }
    val devState by DevModeStore.state.collectAsState()
    val showDevSkip = BuildConfig.DEBUG || devState.enabled

    val canLeaveHandle = draft.handleInput.isBlank() ||
        draft.handleInput == "@" ||
        draft.handleCheck is HandleCheckUiState.ValidAvailable
    val hasValidPassword = draft.recoveryPassword.length >= 6 &&
        !draft.recoveryPassword.any { it.isWhitespace() || it == '\n' || it == '\r' }
    val canLeaveSeed = draft.seedBackupConfirmed && draft.generatedSeedPhrase != null

    val maxUnlockedPage = when {
        !canLeaveHandle -> 0
        !hasValidPassword || draft.generatedSeedPhrase == null -> 1
        !canLeaveSeed -> 2
        else -> 3
    }

    val pagerState = rememberPagerState(
        initialPage = 0,
        pageCount = { maxUnlockedPage + 1 }
    )

    // Принудительно убираем клавиатуру при переходе на сид-фразу или проверку слов
    LaunchedEffect(pagerState.currentPage) {
        if (pagerState.currentPage >= 2) {
            focusManager.clearFocus(force = true)
            keyboardController?.hide()
            viewModel.ensureIdentityPrepared()
        }
    }

    fun navigateToPageDismissingKeyboard(targetPage: Int, prepareIdentityFirst: Boolean = false) {
        scope.launch {
            focusManager.clearFocus(force = true)
            keyboardController?.hide()
            delay(150L)
            if (prepareIdentityFirst) {
                viewModel.ensureIdentityPreparedSuspend()
            }
            pagerState.animateScrollToPage(targetPage.coerceIn(0, 3))
        }
    }

    fun triggerDevSkip() {
        scope.launch {
            focusManager.clearFocus(force = true)
            keyboardController?.hide()
            delay(100L)
            if (draft.handleInput.isBlank()) {
                viewModel.skipHandle()
            }
            if (!hasValidPassword) {
                viewModel.skipRecoveryPassword()
            }
            viewModel.ensureIdentityPreparedSuspend()
            viewModel.setSeedBackupConfirmed(true)
            viewModel.markQuizPassed()
            onProceedToAppPin()
        }
    }

    val currentTitle = when (pagerState.currentPage) {
        0 -> strings.handleStepTitle
        1 -> strings.passwordStepTitle
        2 -> strings.seedExportTitle
        else -> strings.quizTitle
    }

    val isKeyboardOpen = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    var userCollapsedBar by remember { mutableStateOf(false) }

    AnonGramScreenSurface(
        applySystemBarsPadding = false,
        modifier = modifier
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            HorizontalPager(
                state = pagerState,
                beyondViewportPageCount = 1,
                modifier = Modifier
                    .fillMaxSize()
                    .hazeSource(state = hazeState)
                    .safeStatusBarPadding()
                    .safeNavigationBarPadding()
                    .imePadding()
                    .padding(
                        top = 56.dp,
                        bottom = if (isKeyboardOpen) 8.dp else 44.dp
                    )
            ) { page ->
                when (page) {
                    0 -> RegHandleStepScreen(
                        handleInput = draft.handleInput,
                        handleCheck = draft.handleCheck,
                        onHandleChange = viewModel::updateHandleInput,
                        onContinue = { navigateToPageDismissingKeyboard(1) },
                        onSkip = {
                            viewModel.skipHandle()
                            navigateToPageDismissingKeyboard(1)
                        },
                        onGoToLogin = {
                            focusManager.clearFocus(force = true)
                            keyboardController?.hide()
                            onGoToLogin()
                        }
                    )

                    1 -> RegPasswordStepScreen(
                        initialPassword = draft.recoveryPassword,
                        onContinue = { pwd ->
                            viewModel.setRecoveryPassword(pwd)
                            navigateToPageDismissingKeyboard(2, prepareIdentityFirst = true)
                        }
                    )

                    2 -> RegSeedExportScreen(
                        identity = draft.generatedIdentity,
                        seedPhrase = draft.generatedSeedPhrase,
                        confirmedBackup = draft.seedBackupConfirmed,
                        onConfirmedBackupChange = viewModel::setSeedBackupConfirmed,
                        onContinue = { navigateToPageDismissingKeyboard(3) }
                    )

                    3 -> {
                        val phrase = draft.generatedSeedPhrase
                        if (phrase != null) {
                            RegRandomConfirmScreen(
                                seedPhrase = phrase,
                                onPassed = {
                                    viewModel.markQuizPassed()
                                    onProceedToAppPin()
                                }
                            )
                        }
                    }
                }
            }

            // Единая шапка с кнопкой «Пропустить (Dev)» в углу
            AuthGlassHeader(
                title = currentTitle,
                hazeState = hazeState,
                scrollFraction = 0.25f,
                onBack = {
                    focusManager.clearFocus(force = true)
                    keyboardController?.hide()
                    if (pagerState.currentPage > 0) {
                        scope.launch {
                            pagerState.animateScrollToPage(pagerState.currentPage - 1)
                        }
                    } else {
                        onExitToWelcome()
                    }
                },
                trailing = if (showDevSkip) {
                    {
                        Surface(
                            shape = RoundedCornerShape(20.dp),
                            color = scheme.accent.copy(alpha = 0.16f),
                            border = BorderStroke(1.dp, scheme.accent.copy(alpha = 0.55f)),
                            modifier = Modifier
                                .clip(RoundedCornerShape(20.dp))
                                .clickable { triggerDevSkip() }
                        ) {
                            Text(
                                text = strings.devSkipCornerButton,
                                color = scheme.accent,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                        }
                    }
                } else null,
                modifier = Modifier.align(Alignment.TopCenter)
            )

            if (!isKeyboardOpen) {
                AuthBottomStepBar(
                    currentIndex = pagerState.currentPage,
                    maxUnlockedIndex = maxUnlockedPage,
                    totalSteps = 6,
                    compact = userCollapsedBar,
                    onSelectStep = { targetIdx ->
                        if (targetIdx <= maxUnlockedPage) {
                            navigateToPageDismissingKeyboard(targetIdx)
                        }
                    },
                    onToggleCompact = { userCollapsedBar = !userCollapsedBar },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .safeNavigationBarPadding()
                        .padding(bottom = 12.dp)
                )
            }
        }
    }
}
