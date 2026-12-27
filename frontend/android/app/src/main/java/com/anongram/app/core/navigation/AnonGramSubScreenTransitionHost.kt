package com.anongram.app.core.navigation

import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.anongram.app.features.settings.animations.data.AnimationsSettingsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Универсальный контейнер анимированных переходов между подэкранами с поддержкой:
 * - ВСЕХ 12 стилей из [AnimationsSettingsStore] через [AnonGramTransitionScreen] (3D Cube, Book, Windmill, Card Stack, Cupertino, Spring и т.д.);
 * - 1:1 свайпа назад по экрану ([swipeBackGesture]) и системного Predictive Back Gesture;
 * - Рендера реального [previousState] под верхним экраном без чёрного фона.
 */
@Composable
fun <T : Any> AnonGramSubScreenTransitionHost(
    targetState: T,
    depthOf: (T) -> Int,
    canGoBack: Boolean,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    previousState: T? = null,
    contentKey: (T) -> Any = { it },
    enableSwipeBack: Boolean = true,
    swipeEdgeOnly: Boolean = true,
    captureSwipeInitialPass: Boolean = false,
    gestureBackState: T? = previousState,
    content: @Composable (T) -> Unit
) {
    val animState by AnimationsSettingsStore.state.collectAsState()
    val density = LocalDensity.current
    val screenHeightPx = with(density) { LocalConfiguration.current.screenHeightDp.dp.toPx() }.coerceAtLeast(1f)
    var predictiveSwipeEdge by remember { mutableIntStateOf(0) }
    var predictiveTouchYFraction by remember { mutableFloatStateOf(0.5f) }
    var isPredictiveHolding by remember { mutableStateOf(false) }
    var predictiveReleaseProgress by remember { mutableFloatStateOf(0f) }
    var isSystemGestureActive by remember { mutableStateOf(false) }

    val navConfig = remember(
        animState,
        predictiveSwipeEdge,
        predictiveTouchYFraction,
        isPredictiveHolding,
        predictiveReleaseProgress,
        isSystemGestureActive
    ) {
        animState.toNavigationTransitionConfig().copy(
            swipeEdge = predictiveSwipeEdge,
            touchYFraction = predictiveTouchYFraction,
            isPredictiveHolding = isPredictiveHolding,
            predictiveReleaseProgress = predictiveReleaseProgress,
            isSystemGestureActive = isSystemGestureActive
        )
    }
    val animationsEnabled = navConfig.transitionType != TransitionType.INSTANT
    val scope = rememberCoroutineScope()

    var displayedState by remember { mutableStateOf(targetState) }
    var underlayState by remember { mutableStateOf(previousState) }
    var isExitAnim by remember { mutableStateOf(false) }
    val progress = remember { Animatable(0f) }

    LaunchedEffect(targetState, previousState) {
        val prevDisplayed = displayedState
        if (contentKey(targetState) == contentKey(prevDisplayed)) {
            underlayState = previousState
            return@LaunchedEffect
        }
        val isForward = depthOf(targetState) >= depthOf(prevDisplayed)
        if (!animationsEnabled) {
            displayedState = targetState
            underlayState = previousState
            isExitAnim = false
            progress.snapTo(0f)
            return@LaunchedEffect
        }

        if (isForward) {
            underlayState = previousState ?: prevDisplayed
            displayedState = targetState
            isExitAnim = false
            progress.snapTo(1f)
            withFrameNanos { }
            if (navConfig.transitionType == TransitionType.PARTICLE_DISSOLVE) {
                withFrameNanos { }
            }
            val spec = if (navConfig.transitionType == TransitionType.SPRING_SWIPE) {
                PhysicsSprings.screenSpringSpec(navConfig.springDamping, navConfig.springStiffness * navConfig.speedMultiplier)
            } else {
                tween<Float>(navConfig.effectiveDurationMs)
            }
            progress.animateTo(0f, spec)
        } else {
            // Возврат назад по кнопке ← или смене targetState
            if (progress.value < 0.99f) {
                underlayState = targetState
                isExitAnim = true
                val spec = if (navConfig.transitionType == TransitionType.SPRING_SWIPE) {
                    PhysicsSprings.screenSpringSpec(navConfig.springDamping, navConfig.springStiffness * navConfig.speedMultiplier)
                } else {
                    tween<Float>(navConfig.effectiveDurationMs)
                }
                progress.animateTo(1f, spec)
            }
            displayedState = targetState
            underlayState = previousState
            isExitAnim = false
            progress.snapTo(0f)
        }
    }

    fun triggerAnimatedBack() {
        if (!animationsEnabled) {
            onBack()
            return
        }
        scope.launch {
            if (gestureBackState != null) {
                underlayState = gestureBackState
            }
            isExitAnim = true
            val spec = if (navConfig.transitionType == TransitionType.SPRING_SWIPE) {
                PhysicsSprings.screenSpringSpec(navConfig.springDamping, navConfig.springStiffness * navConfig.speedMultiplier)
            } else {
                tween<Float>(navConfig.effectiveDurationMs)
            }
            progress.animateTo(1f, spec)
            onBack()
        }
    }

    val isPureSwipeOrParallax = (navConfig.transitionType == TransitionType.SPRING_SWIPE ||
        navConfig.transitionType == TransitionType.CUPERTINO_PARALLAX) &&
        !navConfig.enableMiniCardCombo &&
        !navConfig.enablePredictiveBackCombo
    if (animationsEnabled) {
        PredictiveBackHandler(enabled = canGoBack) { backEvents ->
            try {
                if (gestureBackState != null) {
                    underlayState = gestureBackState
                }
                isExitAnim = true
                isSystemGestureActive = true
                isPredictiveHolding = true
                predictiveReleaseProgress = 0f
                val progressScale = if (isPureSwipeOrParallax) 0.42f else 0.34f
                backEvents.collect { event ->
                    predictiveSwipeEdge = if (event.swipeEdge == 1) 1 else 0
                    predictiveTouchYFraction = (event.touchY / screenHeightPx).coerceIn(0f, 1f)
                    progress.snapTo(event.progress.coerceIn(0f, 1f) * progressScale)
                }
                predictiveReleaseProgress = progress.value
                isPredictiveHolding = false
                val spec = if (navConfig.transitionType == TransitionType.SPRING_SWIPE) {
                    PhysicsSprings.screenSpringSpec(navConfig.springDamping, navConfig.springStiffness * navConfig.speedMultiplier)
                } else {
                    tween<Float>(navConfig.effectiveDurationMs)
                }
                progress.animateTo(1f, spec)
                isSystemGestureActive = false
                predictiveReleaseProgress = 0f
                predictiveSwipeEdge = 0
                predictiveTouchYFraction = 0.5f
                onBack()
            } catch (_: CancellationException) {
                predictiveReleaseProgress = progress.value
                isPredictiveHolding = false
                val spec = if (navConfig.transitionType == TransitionType.SPRING_SWIPE) {
                    PhysicsSprings.screenSpringSpec(navConfig.springDamping, navConfig.springStiffness * navConfig.speedMultiplier)
                } else {
                    tween<Float>(navConfig.effectiveDurationMs)
                }
                progress.animateTo(0f, spec)
                isSystemGestureActive = false
                predictiveReleaseProgress = 0f
                predictiveSwipeEdge = 0
                predictiveTouchYFraction = 0.5f
                isExitAnim = false
            }
        }
    } else {
        BackHandler(enabled = canGoBack) {
            onBack()
        }
    }

    val swipeEnabled = enableSwipeBack && canGoBack && navConfig.allowFullWidthSwipe
    Box(
        modifier = modifier
            .fillMaxSize()
            .swipeBackGesture(
                enabled = swipeEnabled,
                edgeOnly = swipeEdgeOnly,
                captureInitialPass = captureSwipeInitialPass,
                gestureKey = targetState.takeIf { captureSwipeInitialPass },
                onDragStart = {
                    if (gestureBackState != null) {
                        underlayState = gestureBackState
                    }
                    isExitAnim = true
                },
                onDragProgress = { p ->
                    scope.launch { progress.snapTo(p.coerceIn(0f, 1f)) }
                },
                onDragEnd = { shouldClose ->
                    if (shouldClose) {
                        triggerAnimatedBack()
                    } else {
                        scope.launch {
                            val spec = if (navConfig.transitionType == TransitionType.SPRING_SWIPE) {
                                PhysicsSprings.screenSpringSpec(navConfig.springDamping, navConfig.springStiffness * navConfig.speedMultiplier)
                            } else {
                                tween<Float>(navConfig.effectiveDurationMs)
                            }
                            progress.animateTo(0f, spec)
                            isExitAnim = false
                        }
                    }
                }
            )
    ) {
        val bgState = underlayState ?: previousState
        if (bgState != null && contentKey(bgState) != contentKey(displayedState) && progress.value > 0.001f) {
            Box(modifier = Modifier.fillMaxSize()) {
                content(bgState)
            }
        }

        if (progress.value > 0.001f && animationsEnabled) {
            AnonGramTransitionScreen(
                progress = progress.value,
                isExit = isExitAnim,
                config = navConfig,
                modifier = Modifier.fillMaxSize()
            ) {
                content(displayedState)
            }
        } else {
            Box(modifier = Modifier.fillMaxSize()) {
                content(displayedState)
            }
        }
    }
}
