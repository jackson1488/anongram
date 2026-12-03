package com.anongram.app.core.navigation

import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import com.anongram.app.features.settings.animations.data.AnimationsSettingsStore
import kotlinx.coroutines.CancellationException

/**
 * Универсальный контейнер анимированных переходов между подэкранами с поддержкой
 * Predictive Back Gesture и всех стилей из [AnimationsSettingsStore].
 *
 * Всегда использовать при создании новых экранов/подэкранов вместо голого `when (route)`.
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
    content: @Composable (T) -> Unit
) {
    val animState by AnimationsSettingsStore.state.collectAsState()
    val animationsEnabled = animState.screenTransitionsEnabled &&
        !animState.reduceMotionEnabled &&
        animState.screenTransitionType != TransitionType.INSTANT

    var predictiveProgress by remember { mutableFloatStateOf(0f) }
    var predictiveEdgeSign by remember { mutableIntStateOf(1) }

    if (animationsEnabled) {
        PredictiveBackHandler(enabled = canGoBack) { backEvents ->
            try {
                backEvents.collect { event ->
                    predictiveProgress = event.progress.coerceIn(0f, 1f)
                    predictiveEdgeSign = if (event.swipeEdge == 1) -1 else 1
                }
                predictiveProgress = 0f
                onBack()
            } catch (_: CancellationException) {
                predictiveProgress = 0f
            }
        }
    } else {
        BackHandler(enabled = canGoBack) {
            onBack()
        }
    }

    val cornerDp = (predictiveProgress * 28f).dp
    Box(modifier = modifier.fillMaxSize()) {
        // Во время Predictive Back жеста рендерим реальный предыдущий экран снизу (без чёрного фона!)
        if (predictiveProgress > 0.005f && previousState != null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        translationX = -predictiveEdgeSign * (1f - predictiveProgress) * size.width * 0.12f
                    }
            ) {
                content(previousState)
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = ((1f - predictiveProgress) * 0.28f).coerceIn(0f, 0.35f)))
                )
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(
                    if (predictiveProgress > 0.005f) {
                        Modifier
                            .graphicsLayer {
                                val s = 1f - predictiveProgress * 0.08f
                                scaleX = s
                                scaleY = s
                                translationX = predictiveEdgeSign * predictiveProgress * size.width * 0.14f
                            }
                            .clip(RoundedCornerShape(cornerDp))
                    } else Modifier
                )
        ) {
            AnimatedContent(
            targetState = targetState,
            contentKey = contentKey,
            transitionSpec = {
                if (!animationsEnabled) {
                    fadeIn(tween(0)) togetherWith fadeOut(tween(0))
                } else {
                    val isForward = depthOf(targetState) >= depthOf(initialState)
                    val duration = 260
                    when (animState.screenTransitionType) {
                        TransitionType.SPRING_SWIPE,
                        TransitionType.CUPERTINO_PARALLAX -> {
                            if (isForward) {
                                (slideInHorizontally(tween(duration, easing = FastOutSlowInEasing)) { it } +
                                    fadeIn(tween(duration / 2))) togetherWith
                                    (slideOutHorizontally(tween(duration, easing = FastOutSlowInEasing)) { -it / 4 } +
                                        fadeOut(tween(duration)))
                            } else {
                                (slideInHorizontally(tween(duration, easing = FastOutSlowInEasing)) { -it / 4 } +
                                    fadeIn(tween(duration))) togetherWith
                                    (slideOutHorizontally(tween(duration, easing = FastOutSlowInEasing)) { it } +
                                        fadeOut(tween(duration / 2)))
                            }
                        }
                        else -> {
                            if (isForward) {
                                (fadeIn(tween(duration)) + scaleIn(tween(duration), initialScale = 0.94f)) togetherWith
                                    (fadeOut(tween(duration)) + scaleOut(tween(duration), targetScale = 1.03f))
                            } else {
                                (fadeIn(tween(duration)) + scaleIn(tween(duration), initialScale = 1.03f)) togetherWith
                                    (fadeOut(tween(duration)) + scaleOut(tween(duration), targetScale = 0.94f))
                            }
                        }
                    }
                }
            },
            label = "anongramSubScreenTransition"
        ) { state ->
            content(state)
        }
        }
    }
}
