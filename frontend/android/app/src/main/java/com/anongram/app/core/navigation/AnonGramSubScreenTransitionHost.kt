package com.anongram.app.core.navigation

import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.key
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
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
    swipeEdgeOnly: Boolean = false,
    captureSwipeInitialPass: Boolean = false,
    gestureBackState: T? = previousState,
    keepSwipeBackAvailable: Boolean = false,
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
    val trackFinger = animationsEnabled && navConfig.enableExitAnimation && animState.enableGesturePullCombo
    val scope = rememberCoroutineScope()
    val latestOnBack by rememberUpdatedState(onBack)
    var backInProgress by remember { mutableStateOf(false) }
    var dragProgress by remember { mutableFloatStateOf(0f) }
    var dragging by remember { mutableStateOf(false) }

    var displayedState by remember { mutableStateOf(targetState) }
    var underlayState by remember { mutableStateOf(previousState) }
    var isExitAnim by remember { mutableStateOf(false) }
    val progress = remember { Animatable(0f) }
    val routeState = rememberSaveableStateHolder()

    LaunchedEffect(targetState, previousState) {
        val prevDisplayed = displayedState
        if (contentKey(targetState) == contentKey(prevDisplayed)) {
            displayedState = targetState
            underlayState = previousState
            return@LaunchedEffect
        }
        backInProgress = false
        dragging = false
        isSystemGestureActive = false
        isPredictiveHolding = false
        predictiveReleaseProgress = 0f
        predictiveSwipeEdge = 0
        predictiveTouchYFraction = 0.5f
        val returnsToUnderlay = underlayState?.let { contentKey(it) == contentKey(targetState) } == true
        val isForward = !returnsToUnderlay && depthOf(targetState) >= depthOf(prevDisplayed)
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
            if (navConfig.enableExitAnimation && progress.value < 0.99f) {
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

    fun finishFingerBack(shouldClose: Boolean) {
        if (backInProgress) return
        backInProgress = true
        val startProgress = if (trackFinger) dragProgress else progress.value
        scope.launch {
            if (animationsEnabled && navConfig.enableExitAnimation) {
                progress.snapTo(startProgress)
                dragging = false
                val spec = if (navConfig.transitionType == TransitionType.SPRING_SWIPE) {
                    PhysicsSprings.screenSpringSpec(navConfig.springDamping, navConfig.springStiffness * navConfig.speedMultiplier)
                } else {
                    tween<Float>(navConfig.effectiveDurationMs)
                }
                progress.animateTo(if (shouldClose) 1f else 0f, spec)
            } else {
                dragging = false
            }
            if (shouldClose) {
                latestOnBack()
                backInProgress = false
            } else {
                isExitAnim = false
                backInProgress = false
            }
        }
    }

    val isPureSwipeOrParallax = (navConfig.transitionType == TransitionType.SPRING_SWIPE ||
        navConfig.transitionType == TransitionType.CUPERTINO_PARALLAX) &&
        !navConfig.enableMiniCardCombo &&
        !navConfig.enablePredictiveBackCombo
    if (animationsEnabled) {
        PredictiveBackHandler(enabled = canGoBack && (isSystemGestureActive || (!backInProgress && !dragging))) { backEvents ->
            try {
                if (gestureBackState != null) {
                    underlayState = gestureBackState
                }
                backInProgress = true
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
                latestOnBack()
                backInProgress = false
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
                backInProgress = false
            }
        }
    } else {
        BackHandler(enabled = canGoBack && !backInProgress && !dragging) {
            latestOnBack()
        }
    }

    val swipeEnabled = enableSwipeBack && canGoBack &&
        (navConfig.allowFullWidthSwipe || keepSwipeBackAvailable)
    val visibleProgress = if (dragging && trackFinger) dragProgress else progress.value
    val parentRegions = LocalBackSwipeRegions.current
    val ownRegions = remember(parentRegions) { BackSwipeRegions(parentRegions) }
    Box(modifier.fillMaxSize().deferBackSwipeWhile { canGoBack }) {
    CompositionLocalProvider(LocalBackSwipeRegions provides ownRegions) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .swipeBackGesture(
                enabled = swipeEnabled,
                edgeOnly = swipeEdgeOnly,
                captureInitialPass = captureSwipeInitialPass,
                gestureKey = targetState.takeIf { captureSwipeInitialPass },
                onDragStart = start@{
                    if (backInProgress || isSystemGestureActive) return@start
                    if (gestureBackState != null) underlayState = gestureBackState
                    dragProgress = 0f
                    dragging = true
                    isExitAnim = true
                },
                onDragProgress = { if (dragging && !backInProgress) dragProgress = it.coerceIn(0f, 1f) },
                onDragEnd = { if (dragging) finishFingerBack(it) }
            )
    ) {
        val bgState = underlayState ?: previousState
        if (bgState != null && contentKey(bgState) != contentKey(displayedState) && visibleProgress > 0.001f) {
            Box(modifier = Modifier.fillMaxSize()) {
                key(contentKey(bgState)) {
                    if (keepSwipeBackAvailable) {
                        routeState.SaveableStateProvider(contentKey(bgState)) { content(bgState) }
                    } else {
                        content(bgState)
                    }
                }
            }
        }

        AnonGramTransitionScreen(
            progress = visibleProgress,
            isExit = isExitAnim,
            config = navConfig,
            modifier = Modifier.fillMaxSize()
        ) {
            val route = displayedState
            key(contentKey(route)) {
                if (keepSwipeBackAvailable) {
                    routeState.SaveableStateProvider(contentKey(route)) { content(route) }
                } else {
                    content(route)
                }
            }
        }
    }
    }
    }
}
