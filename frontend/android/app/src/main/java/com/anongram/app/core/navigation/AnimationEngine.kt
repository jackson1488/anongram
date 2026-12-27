package com.anongram.app.core.navigation

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.anongram.app.core.navigation.transitions.TransitionStyleRegistry
import kotlin.math.abs

/**
 * Фасад движка переходов. Не содержит логики анимаций: делегирует трансформации
 * стратегиям ITransitionStyle через TransitionStyleRegistry (один класс на стиль).
 */
fun Modifier.applyAnonGramTransition(
    progress: Float,
    isExit: Boolean,
    config: NavigationTransitionConfig,
    density: Float
): Modifier {
    if (config.transitionType == TransitionType.INSTANT) return this
    if (isExit && !config.enableExitAnimation) return this
    if (!isExit && (!config.transitionType.isBidirectional || !config.enableEnterAnimation)) {
        if (!config.enableBaseSmoothEnter) return this
        return graphicsLayer {
            translationX = progress * size.width
        }
    }
    val effectiveType = if (
        isExit &&
        config.isSystemGestureActive &&
        (config.transitionType == TransitionType.SPRING_SWIPE || config.transitionType == TransitionType.CUPERTINO_PARALLAX)
    ) {
        when {
            config.enablePredictiveBackCombo -> TransitionType.PREDICTIVE_BACK
            config.enableMiniCardCombo -> TransitionType.CARD_STACK_PEEK
            else -> config.transitionType
        }
    } else {
        config.transitionType
    }
    return graphicsLayer {
        with(TransitionStyleRegistry.resolve(effectiveType)) {
            transform(progress, isExit, config, density)
        }
        val hasCardCombo = config.enableMiniCardCombo || config.enablePredictiveBackCombo
        if (
            hasCardCombo &&
            isExit &&
            effectiveType != TransitionType.SPRING_SWIPE &&
            effectiveType != TransitionType.CARD_STACK_PEEK &&
            effectiveType != TransitionType.PREDICTIVE_BACK &&
            effectiveType != TransitionType.SMOOTH_SLIDE &&
            effectiveType != TransitionType.PARTICLE_DISSOLVE
        ) {
            val safeProgress = progress.coerceAtLeast(0f)
            val cardScale = (1f - safeProgress * 0.14f).coerceIn(0.82f, 1f)
            scaleX *= cardScale
            scaleY *= cardScale
            shape = androidx.compose.foundation.shape.RoundedCornerShape((safeProgress * 28f).dp)
            clip = safeProgress > 0.01f
            shadowElevation = safeProgress * 16.dp.toPx()
        }
    }
}

object SwipeBackGestureLock {
    @Volatile
    var lockCount: Int = 0
    val isLocked: Boolean get() = lockCount > 0
}

/**
 * Жест «назад» 1:1 свайпом слева направо из любой точки экрана.
 * Не перехватывает вертикальный скролл и свайпы справа налево (например, ответ на сообщение).
 */
fun Modifier.swipeBackGesture(
    enabled: Boolean,
    onDragStart: () -> Unit,
    onDragProgress: (Float) -> Unit,
    onDragEnd: (shouldClose: Boolean) -> Unit,
    edgeOnly: Boolean = false,
    captureInitialPass: Boolean = false,
    gestureKey: Any? = null
): Modifier {
    if (!enabled) return this
    return composed {
        val dragStart by rememberUpdatedState(onDragStart)
        val dragProgress by rememberUpdatedState(onDragProgress)
        val dragEnd by rememberUpdatedState(onDragEnd)
        val regions = LocalBackSwipeRegions.current
        val coordinates = remember { arrayOfNulls<LayoutCoordinates>(1) }
        onGloballyPositioned { coordinates[0] = it }.pointerInput(edgeOnly, captureInitialPass, gestureKey, regions) {
            val touchSlop = viewConfiguration.touchSlop
            val edgeLimitPx = 42.dp.toPx()
            val flingMinDistance = 48.dp.toPx()
            val flingMinSpeed = 850.dp.toPx()
            // Initial-pass handling gives back priority over a horizontal pager.
            val pass = if (captureInitialPass) PointerEventPass.Initial else PointerEventPass.Main
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = pass)
                if (SwipeBackGestureLock.isLocked) return@awaitEachGesture
                val layout = coordinates[0]
                if (layout != null && layout.isAttached && regions?.owns(layout.localToRoot(down.position)) == true) {
                    return@awaitEachGesture
                }
                if (edgeOnly && down.position.x > edgeLimitPx) return@awaitEachGesture
                val velocity = VelocityTracker().apply { addPosition(down.uptimeMillis, down.position) }
                var totalDx = 0f
                var totalDy = 0f
                var tracking = false
                var rejected = false

                try {
                    while (true) {
                        val event = awaitPointerEvent(pass)
                        if (SwipeBackGestureLock.isLocked) break
                        if (event.changes.count { it.pressed } > 1) break
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        velocity.addPosition(change.uptimeMillis, change.position)
                        if (!change.pressed) {
                            if (tracking) {
                                val width = size.width.toFloat().coerceAtLeast(1f)
                                if (captureInitialPass) change.consume()
                                tracking = false
                                val fastSwipe = captureInitialPass && totalDx >= flingMinDistance &&
                                    velocity.calculateVelocity().x >= flingMinSpeed
                                dragEnd(totalDx > width * 0.25f || fastSwipe)
                            }
                            break
                        }

                        val delta = change.positionChange()
                        totalDx += delta.x
                        totalDy += delta.y

                        if (!tracking && !rejected) {
                            if (change.isConsumed || SwipeBackGestureLock.isLocked) {
                                rejected = true
                            } else if (abs(totalDy) > touchSlop && abs(totalDy) > abs(totalDx)) {
                                rejected = true
                            } else if (totalDx < -touchSlop) {
                                rejected = true
                            } else if (totalDx > touchSlop && totalDx > abs(totalDy) * 1.15f) {
                                tracking = true
                                dragStart()
                            }
                        }

                        if (tracking) {
                            change.consume()
                            val width = size.width.toFloat().coerceAtLeast(1f)
                            dragProgress((totalDx / width).coerceIn(0f, 1f))
                        }
                    }
                } finally {
                    // Losing the pointer or opening another overlay must not leave
                    // a partially-translated screen in place.
                    if (tracking) dragEnd(false)
                }
            }
        }
    }
}

/**
 * Контейнер перехода: оборачивает экран, применяя активную стратегию,
 * а для PARTICLE_DISSOLVE захватывает реальный снимок экрана для пазлов/частиц в обе стороны.
 */
@Composable
fun AnonGramTransitionScreen(
    progress: Float,
    isExit: Boolean,
    config: NavigationTransitionConfig,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val density = LocalDensity.current.density
    val isParticleActiveForDir = config.transitionType == TransitionType.PARTICLE_DISSOLVE &&
        ((isExit && config.enableExitAnimation) || (!isExit && config.enableEnterAnimation))
    val isTransitionActive = progress > 0.005f

    if (!isParticleActiveForDir) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .applyAnonGramTransition(progress, isExit, config, density)
        ) {
            content()
        }
        return
    }

    val captureLayer = rememberGraphicsLayer()
    var hasRecordedFrame by remember { mutableStateOf(false) }
    var capturedBitmap by remember { mutableStateOf<ImageBitmap?>(null) }

    LaunchedEffect(isTransitionActive, hasRecordedFrame, config.particleStyle) {
        if (!isTransitionActive) {
            capturedBitmap = null
            hasRecordedFrame = false
        } else if (hasRecordedFrame && capturedBitmap == null) {
            repeat(5) {
                if (capturedBitmap != null) return@repeat
                if (captureLayer.size.width > 0 && captureLayer.size.height > 0) {
                    capturedBitmap = runCatching { captureLayer.toImageBitmap() }.getOrNull()
                }
                if (capturedBitmap == null) {
                    withFrameNanos { }
                }
            }
        }
    }

    val showCapturedParticles = isTransitionActive && (capturedBitmap != null || !isExit)

    Box(modifier = modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawWithContent {
                    if (isTransitionActive && capturedBitmap == null) {
                        captureLayer.record {
                            this@drawWithContent.drawContent()
                        }
                        if (isExit) {
                            drawLayer(captureLayer)
                        } else {
                            clipRect(0f, 0f, 1f, 1f) {
                                drawLayer(captureLayer)
                            }
                        }
                        if (!hasRecordedFrame && size.width > 1f && size.height > 1f) {
                            hasRecordedFrame = true
                        }
                    } else if (!showCapturedParticles) {
                        drawContent()
                    }
                }
        ) {
            content()
        }

        if (showCapturedParticles) {
            ParticleOverlay(
                progress = progress,
                isExit = isExit,
                style = config.particleStyle,
                screenBitmap = capturedBitmap,
                denseParticles = config.denseParticles,
                slideCombo = config.particleSlideCombo
            )
        }
    }
}
