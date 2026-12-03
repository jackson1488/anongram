package com.anongram.app.features.settings.devices.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.anongram.app.core.theme.LocalAnonGramScheme

/**
 * Анимированная векторная иллюстрация ноутбука с интерфейсом AnonGram в палитре текущей темы.
 */
@Composable
fun AnimatedLaptopIllustration(modifier: Modifier = Modifier) {
    val scheme = LocalAnonGramScheme.current
    val transition = rememberInfiniteTransition(label = "laptop_anim")
    val pulse by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(1900, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulse"
    )

    Canvas(modifier = modifier.size(width = 148.dp, height = 104.dp)) {
        val w = size.width
        val h = size.height

        val screenW = w * 0.72f
        val screenH = h * 0.68f
        val screenLeft = (w - screenW) / 2f
        val screenTop = h * 0.04f

        // Внешний корпус крышки
        drawRoundRect(
            color = scheme.textSecondary.copy(alpha = 0.25f),
            topLeft = Offset(screenLeft - 3.dp.toPx(), screenTop),
            size = Size(screenW + 6.dp.toPx(), screenH + 4.dp.toPx()),
            cornerRadius = CornerRadius(10.dp.toPx(), 10.dp.toPx())
        )
        // Экран
        drawRoundRect(
            color = scheme.surface,
            topLeft = Offset(screenLeft, screenTop + 3.dp.toPx()),
            size = Size(screenW, screenH - 2.dp.toPx()),
            cornerRadius = CornerRadius(7.dp.toPx(), 7.dp.toPx())
        )
        drawRoundRect(
            color = scheme.islandBorder,
            topLeft = Offset(screenLeft, screenTop + 3.dp.toPx()),
            size = Size(screenW, screenH - 2.dp.toPx()),
            cornerRadius = CornerRadius(7.dp.toPx(), 7.dp.toPx()),
            style = Stroke(width = 1.2.dp.toPx())
        )

        // Левый сайдбар чатов на экране
        val sidebarW = screenW * 0.28f
        drawRoundRect(
            color = scheme.card,
            topLeft = Offset(screenLeft + 4.dp.toPx(), screenTop + 7.dp.toPx()),
            size = Size(sidebarW, screenH - 10.dp.toPx()),
            cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
        )
        for (i in 0..3) {
            drawCircle(
                color = if (i == 0) scheme.accent else scheme.textMuted.copy(alpha = 0.4f),
                radius = 3.2.dp.toPx(),
                center = Offset(screenLeft + 12.dp.toPx(), screenTop + 15.dp.toPx() + i * 11.dp.toPx())
            )
            drawRoundRect(
                color = scheme.textMuted.copy(alpha = 0.35f),
                topLeft = Offset(screenLeft + 18.dp.toPx(), screenTop + 13.dp.toPx() + i * 11.dp.toPx()),
                size = Size(12.dp.toPx(), 4.dp.toPx()),
                cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx())
            )
        }

        // Анимированные баблы переписки справа
        val chatLeft = screenLeft + sidebarW + 8.dp.toPx()
        val bubbleSlide = (pulse - 0.5f) * 3.dp.toPx()
        drawRoundRect(
            color = scheme.card,
            topLeft = Offset(chatLeft, screenTop + 12.dp.toPx() + bubbleSlide),
            size = Size(screenW * 0.40f, 10.dp.toPx()),
            cornerRadius = CornerRadius(5.dp.toPx(), 5.dp.toPx())
        )
        drawRoundRect(
            color = scheme.accent.copy(alpha = 0.78f + pulse * 0.22f),
            topLeft = Offset(chatLeft + screenW * 0.16f, screenTop + 27.dp.toPx() - bubbleSlide),
            size = Size(screenW * 0.42f, 11.dp.toPx()),
            cornerRadius = CornerRadius(5.dp.toPx(), 5.dp.toPx())
        )
        drawRoundRect(
            color = scheme.accent.copy(alpha = 0.35f + pulse * 0.25f),
            topLeft = Offset(chatLeft + screenW * 0.22f, screenTop + 43.dp.toPx() + bubbleSlide),
            size = Size(screenW * 0.34f, 9.dp.toPx()),
            cornerRadius = CornerRadius(5.dp.toPx(), 5.dp.toPx())
        )

        // Нижняя палуба / клавиатура ноутбука
        val baseTop = screenTop + screenH + 4.dp.toPx()
        val baseH = h * 0.18f
        drawRoundRect(
            color = scheme.textSecondary.copy(alpha = 0.35f),
            topLeft = Offset(w * 0.06f, baseTop),
            size = Size(w * 0.88f, baseH),
            cornerRadius = CornerRadius(5.dp.toPx(), 5.dp.toPx())
        )
        drawRoundRect(
            color = scheme.card,
            topLeft = Offset(w * 0.38f, baseTop + baseH * 0.28f),
            size = Size(w * 0.24f, baseH * 0.44f),
            cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx())
        )
    }
}
