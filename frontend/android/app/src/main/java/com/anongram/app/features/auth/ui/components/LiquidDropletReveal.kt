package com.anongram.app.features.auth.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import kotlin.math.hypot
import kotlin.math.max

/**
 * Анимация появления и исчезновения экрана «через каплю» (Liquid Droplet Morph):
 * - Открытие: экран буквально выстраивается на глазах из капли прямо в точке нажатия иконки QR;
 * - Закрытие: экран плавно собирается обратно каплей в точку иконки перед вызовом [onExitComplete].
 */
@Composable
fun LiquidDropletReveal(
    visible: Boolean,
    originInRoot: Offset,
    onExitComplete: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val progress = remember { Animatable(if (visible) 0f else 1f) }
    val dropletEasing = remember { CubicBezierEasing(0.22f, 1.0f, 0.36f, 1.0f) }

    LaunchedEffect(visible) {
        if (visible) {
            progress.snapTo(0f)
            progress.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 520, easing = dropletEasing)
            )
        } else {
            progress.animateTo(
                targetValue = 0f,
                animationSpec = tween(durationMillis = 400, easing = dropletEasing)
            )
            onExitComplete()
        }
    }

    val p = progress.value
    val clipShape = remember(p, originInRoot) {
        GenericShape { size, _ ->
            if (p >= 0.995f) {
                addRect(androidx.compose.ui.geometry.Rect(0f, 0f, size.width, size.height))
            } else {
                val ox = if (originInRoot == Offset.Zero) size.width * 0.88f else originInRoot.x
                val oy = if (originInRoot == Offset.Zero) size.height * 0.08f else originInRoot.y

                val dTopLeft = hypot(ox, oy)
                val dTopRight = hypot(size.width - ox, oy)
                val dBottomLeft = hypot(ox, size.height - oy)
                val dBottomRight = hypot(size.width - ox, size.height - oy)
                val maxRadius = max(max(dTopLeft, dTopRight), max(dBottomLeft, dBottomRight)) * 1.08f

                // Эффект бегущей капли: лёгкое вытягивание к центру экрана в середине полёта
                val stretch = 4f * p * (1f - p)
                val centerShiftX = (size.width * 0.42f - ox) * (p * 0.25f)
                val centerShiftY = (size.height * 0.35f - oy) * (p * 0.25f)
                val cx = ox + centerShiftX
                val cy = oy + centerShiftY

                val rx = max(21f, maxRadius * p * (1f + 0.08f * stretch))
                val ry = max(21f, maxRadius * p * (1f + 0.22f * stretch))

                val dropletPath = Path().apply {
                    addOval(
                        androidx.compose.ui.geometry.Rect(
                            left = cx - rx,
                            top = cy - ry,
                            right = cx + rx,
                            bottom = cy + ry
                        )
                    )
                }
                addPath(dropletPath)
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .graphicsLayer {
                shape = clipShape
                clip = true
                alpha = (p * 2.2f).coerceIn(0f, 1f)
            }
    ) {
        content()
    }
}
