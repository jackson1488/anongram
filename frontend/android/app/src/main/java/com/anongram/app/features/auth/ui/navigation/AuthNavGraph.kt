package com.anongram.app.features.auth.ui.navigation

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import com.anongram.app.features.auth.registration.OrbCeremonyStatus
import com.anongram.app.features.auth.registration.RegistrationFlowScreen
import com.anongram.app.features.auth.ui.components.LiquidDropletReveal
import com.anongram.app.features.auth.ui.login.LoginScreen
import com.anongram.app.features.auth.ui.login.LoginSeedRecoveryScreen
import com.anongram.app.features.auth.ui.login.QrLoginScreen
import com.anongram.app.features.auth.ui.registration.RegAppLockPinStepScreen
import com.anongram.app.features.auth.ui.registration.RegOrbCreationScreen
import com.anongram.app.features.auth.ui.state.AuthViewModel
import com.anongram.app.features.auth.ui.welcome.WelcomeScreen

private sealed interface AuthRoute {
    data object Welcome : AuthRoute
    data object RegistrationPager : AuthRoute
    data object RegAppLockPin : AuthRoute
    data object RegOrbCreation : AuthRoute
    data object Login : AuthRoute
    data object LoginSeedRecovery : AuthRoute
}

/**
 * Модульный координатор навигации авторизации:
 * - Приветствие -> Шаги 1..4 Регистрации -> Унаследованный экран ПИН-кода приложения -> Финальный Шейдерный Орб;
 * - Приветствие / Регистрация -> Вход (снизу вверх) -> Восстановление по фразе / QR-вход («через каплю»).
 */
@Composable
fun AuthNavGraph(
    viewModel: AuthViewModel,
    onAuthSuccess: () -> Unit,
    isAddAccountMode: Boolean = false,
    onCancelAddAccount: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val regState by viewModel.registration.state.collectAsState()

    var route by remember { mutableStateOf<AuthRoute>(AuthRoute.Welcome) }
    var isQrMounted by remember { mutableStateOf(false) }
    var isQrVisible by remember { mutableStateOf(false) }
    var qrAnchorOffset by remember { mutableStateOf(Offset.Zero) }

    fun openQrViaDroplet() {
        isQrMounted = true
        isQrVisible = true
    }

    fun closeQrViaDroplet() {
        isQrVisible = false
    }

    BackHandler(enabled = isQrMounted || route != AuthRoute.Welcome || isAddAccountMode) {
        when {
            isQrMounted -> closeQrViaDroplet()
            route == AuthRoute.LoginSeedRecovery -> route = AuthRoute.Login
            route == AuthRoute.RegOrbCreation -> {
                if (regState.orbStatus !is OrbCeremonyStatus.Running) {
                    viewModel.registration.dismissOrbSheetToEdit()
                    route = AuthRoute.RegAppLockPin
                }
            }
            route == AuthRoute.RegAppLockPin -> route = AuthRoute.RegistrationPager
            route == AuthRoute.Login -> {
                viewModel.login.reset()
                route = AuthRoute.Welcome
            }
            route == AuthRoute.RegistrationPager -> {
                viewModel.registration.reset()
                route = AuthRoute.Welcome
            }
            route == AuthRoute.Welcome && isAddAccountMode -> onCancelAddAccount()
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        AnimatedContent(
            targetState = route,
            transitionSpec = {
                when {
                    targetState == AuthRoute.Login && initialState != AuthRoute.LoginSeedRecovery -> {
                        (slideInVertically(tween(380)) { it } + fadeIn(tween(280))) togetherWith
                            fadeOut(tween(200))
                    }
                    initialState == AuthRoute.Login && targetState == AuthRoute.Welcome -> {
                        fadeIn(tween(240)) togetherWith
                            (slideOutVertically(tween(340)) { it } + fadeOut(tween(240)))
                    }
                    else -> {
                        (slideInHorizontally(tween(300)) { it / 3 } + fadeIn(tween(240))) togetherWith
                            (slideOutHorizontally(tween(240)) { -it / 4 } + fadeOut(tween(200)))
                    }
                }
            },
            label = "auth_module_nav",
            modifier = Modifier.fillMaxSize()
        ) { current ->
            when (current) {
                AuthRoute.Welcome -> WelcomeScreen(
                    onStartRegistration = {
                        viewModel.registration.reset()
                        route = AuthRoute.RegistrationPager
                    },
                    onOpenLogin = {
                        viewModel.login.reset()
                        route = AuthRoute.Login
                    },
                    onCancelAddAccount = if (isAddAccountMode) onCancelAddAccount else null
                )

                AuthRoute.RegistrationPager -> RegistrationFlowScreen(
                    viewModel = viewModel.registration,
                    onExitToWelcome = {
                        viewModel.registration.reset()
                        route = AuthRoute.Welcome
                    },
                    onGoToLogin = {
                        viewModel.login.reset()
                        route = AuthRoute.Login
                    },
                    onProceedToAppPin = {
                        route = AuthRoute.RegAppLockPin
                    }
                )

                AuthRoute.RegAppLockPin -> RegAppLockPinStepScreen(
                    onPinCreated = {
                        route = AuthRoute.RegOrbCreation
                    },
                    onSkip = {
                        viewModel.registration.skipAppLockPin()
                        route = AuthRoute.RegOrbCreation
                    },
                    onBack = {
                        route = AuthRoute.RegistrationPager
                    }
                )

                AuthRoute.RegOrbCreation -> RegOrbCreationScreen(
                    progress = regState.orbProgress,
                    status = regState.orbStatus,
                    onStartOrRetry = {
                        viewModel.registration.startOrbCeremonyAndRegister(
                            context = context,
                            onActivated = {
                                viewModel.markRegistrationActivated()
                                onAuthSuccess()
                            }
                        )
                    },
                    onContinueOffline = {
                        viewModel.registration.continueLocallyAfterOffline(
                            context = context,
                            onActivated = {
                                viewModel.markRegistrationActivated()
                                onAuthSuccess()
                            }
                        )
                    },
                    onBackToEditHandle = {
                        viewModel.registration.dismissOrbSheetToEdit()
                        route = AuthRoute.RegistrationPager
                    },
                    onBack = {
                        if (regState.orbStatus !is OrbCeremonyStatus.Running) {
                            viewModel.registration.dismissOrbSheetToEdit()
                            route = AuthRoute.RegAppLockPin
                        }
                    }
                )

                AuthRoute.Login -> LoginScreen(
                    loginViewModel = viewModel.login,
                    onOpenQrLogin = ::openQrViaDroplet,
                    onQrAnchorPositioned = { qrAnchorOffset = it },
                    onOpenSeedRecovery = { route = AuthRoute.LoginSeedRecovery },
                    onSuccess = onAuthSuccess,
                    onBack = {
                        viewModel.login.reset()
                        route = AuthRoute.Welcome
                    }
                )

                AuthRoute.LoginSeedRecovery -> LoginSeedRecoveryScreen(
                    loginViewModel = viewModel.login,
                    onOpenQrLogin = ::openQrViaDroplet,
                    onQrAnchorPositioned = { qrAnchorOffset = it },
                    onSuccess = onAuthSuccess,
                    onBack = { route = AuthRoute.Login }
                )
            }
        }

        if (isQrMounted) {
            LiquidDropletReveal(
                visible = isQrVisible,
                originInRoot = qrAnchorOffset,
                onExitComplete = {
                    if (!isQrVisible) isQrMounted = false
                }
            ) {
                QrLoginScreen(
                    onLoginWithBundle = { bundle -> viewModel.loginWithLinkedBundle(bundle) },
                    onSuccess = {
                        isQrMounted = false
                        isQrVisible = false
                        onAuthSuccess()
                    },
                    onBack = ::closeQrViaDroplet
                )
            }
        }
    }
}
