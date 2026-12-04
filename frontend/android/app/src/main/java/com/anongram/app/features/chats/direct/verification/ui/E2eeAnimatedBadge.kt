package com.anongram.app.features.chats.direct.verification.ui

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.anongram.app.core.theme.LocalAnonGramScheme

/**
 * Нативная Compose Canvas-реализация SVG-анимации `E2EE` (1-в-1 из `gemini-svg(2).svg`),
 * полностью адаптированная под палитру текущей темы `LocalAnonGramScheme.current`:
 *
 * 1. `0.00s–0.44s` — прорисовка кольца (начиная сверху `-90°`) + плавный фон (`0.14s–0.46s`);
 * 2. `0.44s–0.68s` — появление корпуса замка (`translateY + scale`);
 * 3. `0.66s–0.84s` — раскрытие прорези скважины (`scaleY`);
 * 4. `0.82s–1.24s` — прорисовка открытой дужки и её щелчок вниз;
 * 5. `1.24s–1.46s` — микроотдача замка в момент защёлкивания;
 * 6. `1.34s–1.62s` — появление моноширинной надписи `E2EE`.
 */
@Composable
fun E2eeAnimatedBadge(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 36.dp,
    playKey: Any = Unit,
    contentDescriptionText: String = "End-to-End Encrypted"
) {
    val scheme = LocalAnonGramScheme.current
    val timelineMs = remember(playKey) { Animatable(0f) }

    LaunchedEffect(playKey) {
        timelineMs.snapTo(0f)
        timelineMs.animateTo(
            targetValue = 1650f,
            animationSpec = tween(durationMillis = 1650, easing = LinearEasing)
        )
    }

    val bgTop = scheme.card
    val bgBottom = scheme.surface
    val ringTop = scheme.textPrimary.copy(alpha = 0.72f)
    val ringBottom = scheme.islandBorder.copy(alpha = 0.45f)
    val metalTop = scheme.textPrimary
    val metalBottom = scheme.textSecondary
    val slotColor = scheme.background
    val labelColor = scheme.textPrimary.copy(alpha = 0.90f)

    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .semantics { contentDescription = contentDescriptionText }
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.size(size)) {
            val s = this.size.minDimension / 96f
            val t = timelineMs.value

            fun progress(startMs: Float, durMs: Float): Float =
                ((t - startMs) / durMs).coerceIn(0f, 1f)

            fun easeOutCubic(x: Float): Float = 1f - (1f - x) * (1f - x) * (1f - x)
            fun easeInOutCubic(x: Float): Float =
                if (x < 0.5f) 4f * x * x * x else 1f - (-2f * x + 2f) * (-2f * x + 2f) * (-2f * x + 2f) / 2f

            // 1. Фон круга (0.14s – 0.46s)
            val bgAlpha = easeOutCubic(progress(140f, 320f))
            if (bgAlpha > 0f) {
                drawCircle(
                    brush = Brush.verticalGradient(
                        listOf(bgTop.copy(alpha = bgAlpha), bgBottom.copy(alpha = bgAlpha))
                    ),
                    radius = 44f * s,
                    center = Offset(48f * s, 48f * s)
                )
            }

            // 1b. Кольцо-контур (0.00s – 0.44s)
            val ringP = easeInOutCubic(progress(0f, 440f))
            if (ringP > 0f) {
                val r = 44f * s
                drawArc(
                    brush = Brush.verticalGradient(listOf(ringTop, ringBottom)),
                    startAngle = -90f,
                    sweepAngle = 360f * ringP,
                    useCenter = false,
                    topLeft = Offset((48f - 44f) * s, (48f - 44f) * s),
                    size = Size(r * 2f, r * 2f),
                    style = Stroke(width = 1.6f * s, cap = StrokeCap.Round),
                    alpha = (ringP * 10f).coerceAtMost(1f)
                )
            }

            // 5. Микроотдача всего замка (1.24s – 1.46s)
            val recoilP = progress(1240f, 220f)
            val recoilDy = when {
                recoilP <= 0f || recoilP >= 1f -> 0f
                recoilP < 0.35f -> (recoilP / 0.35f) * 1.6f
                recoilP < 0.72f -> 1.6f + ((recoilP - 0.35f) / 0.37f) * (-1.9f)
                else -> -0.3f + ((recoilP - 0.72f) / 0.28f) * 0.3f
            } * s

            withTransform({ translate(top = recoilDy) }) {
                // 4. Дужка замка (0.82s – 1.24s): рисуется приподнятой (-5px), затем защёлкивается вниз
                val shackleP = progress(820f, 420f)
                if (shackleP > 0f) {
                    val drawFrac = ((shackleP - 0.12f) / 0.46f).coerceIn(0f, 1f)
                    val dropFrac = easeOutCubic(((shackleP - 0.72f) / 0.28f).coerceIn(0f, 1f))
                    val shackleDy = (-5f * (1f - dropFrac)) * s
                    val shackleAlpha = (shackleP / 0.12f).coerceIn(0f, 1f)

                    val fullPath = Path().apply {
                        moveTo(42f * s, 44f * s)
                        lineTo(42f * s, 31.5f * s)
                        arcTo(
                            rect = Rect(42f * s, 25.5f * s, 54f * s, 37.5f * s),
                            startAngleDegrees = 180f,
                            sweepAngleDegrees = 180f,
                            forceMoveTo = false
                        )
                        lineTo(54f * s, 39.2f * s)
                    }
                    val partialPath = Path()
                    val pm = PathMeasure()
                    pm.setPath(fullPath, false)
                    pm.getSegment(0f, pm.length * drawFrac, partialPath, true)

                    withTransform({ translate(top = shackleDy) }) {
                        drawPath(
                            path = partialPath,
                            color = metalBottom.copy(alpha = shackleAlpha),
                            style = Stroke(width = 2.4f * s, cap = StrokeCap.Round)
                        )
                    }
                }

                // 2. Корпус замка (0.44s – 0.68s)
                val bodyP = easeOutCubic(progress(440f, 240f))
                if (bodyP > 0f) {
                    val bodyScale = 0.94f + 0.06f * bodyP
                    val bodyDy = (4f * (1f - bodyP)) * s
                    withTransform({
                        translate(top = bodyDy)
                        scale(bodyScale, bodyScale, pivot = Offset(48f * s, 46.5f * s))
                    }) {
                        drawRoundRect(
                            brush = Brush.verticalGradient(
                                listOf(metalTop.copy(alpha = bodyP), metalBottom.copy(alpha = bodyP))
                            ),
                            topLeft = Offset(36.5f * s, 37.5f * s),
                            size = Size(23f * s, 18f * s),
                            cornerRadius = CornerRadius(4.5f * s, 4.5f * s)
                        )
                    }
                }

                // 3. Прорезь скважины (0.66s – 0.84s)
                val slotP = easeOutCubic(progress(660f, 180f))
                if (slotP > 0f) {
                    withTransform({
                        scale(1f, slotP, pivot = Offset(48f * s, 46.5f * s))
                    }) {
                        drawRoundRect(
                            color = slotColor.copy(alpha = slotP),
                            topLeft = Offset(46.9f * s, 43.5f * s),
                            size = Size(2.2f * s, 6f * s),
                            cornerRadius = CornerRadius(1.1f * s, 1.1f * s)
                        )
                    }
                }
            }

            // 6. Надпись E2EE (1.34s – 1.62s)
            val labelP = easeOutCubic(progress(1340f, 280f))
            if (labelP > 0f) {
                val labelDy = (3f * (1f - labelP)) * s
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = labelColor.copy(alpha = labelColor.alpha * labelP).toArgb()
                    textSize = 9.5f * s
                    typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                    textAlign = Paint.Align.CENTER
                    letterSpacing = 0.22f
                }
                drawContext.canvas.nativeCanvas.drawText(
                    "E2EE",
                    48f * s,
                    70.5f * s + labelDy,
                    paint
                )
            }
        }
    }
}
