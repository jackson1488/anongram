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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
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
    content: @Composable (T) -> Unit
) {
    val animState by AnimationsSettingsStore.state.collectAsState()
    val navConfig = remember(animState) { resolveNavigationConfig(animState) }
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
            if (previousState != null) {
                underlayState = previousState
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

    if (animationsEnabled) {
        PredictiveBackHandler(enabled = canGoBack) { backEvents ->
            try {
                if (previousState != null) {
                    underlayState = previousState
                }
                isExitAnim = true
                backEvents.collect { event ->
                    progress.snapTo(event.progress.coerceIn(0f, 1f))
                }
                val spec = if (navConfig.transitionType == TransitionType.SPRING_SWIPE) {
                    PhysicsSprings.screenSpringSpec(navConfig.springDamping, navConfig.springStiffness * navConfig.speedMultiplier)
                } else {
                    tween<Float>(navConfig.effectiveDurationMs)
                }
                progress.animateTo(1f, spec)
                onBack()
            } catch (_: CancellationException) {
                val spec = if (navConfig.transitionType == TransitionType.SPRING_SWIPE) {
                    PhysicsSprings.screenSpringSpec(navConfig.springDamping, navConfig.springStiffness * navConfig.speedMultiplier)
                } else {
                    tween<Float>(navConfig.effectiveDurationMs)
                }
                progress.animateTo(0f, spec)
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
                onDragStart = {
                    if (previousState != null) {
                        underlayState = previousState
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
