package com.anongram.app.features.auth.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.dp
import com.anongram.app.core.theme.LocalAnonGramScheme
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Стелс-Орб регистрации по точной геометрии фирменной иконки AnonGram (`ic_launcher_foreground`).
 * Все цвета берутся исключительно из [LocalAnonGramScheme.current].
 */
@Composable
fun StealthShieldOrbCanvas(
    progress: Float,
    modifier: Modifier = Modifier
) {
    val scheme = LocalAnonGramScheme.current
    val inf = rememberInfiniteTransition(label = "stealth_orb")

    val orbitDeg by inf.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 7200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "orb_rotate"
    )
    val pulse by inf.animateFloat(
        initialValue = 0.96f,
        targetValue = 1.045f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "orb_pulse"
    )

    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val cx = w * 0.5f
            val cy = h * 0.5f
            val dim = minOf(w, h)
            val baseR = dim * 0.44f

            // Широкое радиальное свечение на весь канвас
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        scheme.accent.copy(alpha = 0.28f + 0.16f * progress),
                        scheme.accentDim.copy(alpha = 0.10f),
                        Color.Transparent
                    ),
                    center = Offset(cx, cy),
                    radius = baseR * 1.18f * pulse
                ),
                radius = baseR * 1.18f * pulse,
                center = Offset(cx, cy)
            )

            // Вращающиеся орбитальные дуги энергии
            rotate(degrees = orbitDeg, pivot = Offset(cx, cy)) {
                drawArc(
                    brush = Brush.sweepGradient(
                        colors = listOf(
                            Color.Transparent,
                            scheme.accent.copy(alpha = 0.65f),
                            scheme.accentDim.copy(alpha = 0.9f),
                            Color.Transparent
                        ),
                        center = Offset(cx, cy)
                    ),
                    startAngle = 0f,
                    sweepAngle = 210f,
                    useCenter = false,
                    topLeft = Offset(cx - baseR * 0.96f, cy - baseR * 0.96f),
                    size = androidx.compose.ui.geometry.Size(baseR * 1.92f, baseR * 1.92f),
                    style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round)
                )
            }

            rotate(degrees = -orbitDeg * 0.65f, pivot = Offset(cx, cy)) {
                drawArc(
                    color = scheme.accent.copy(alpha = 0.34f),
                    startAngle = 45f,
                    sweepAngle = 150f,
                    useCenter = false,
                    topLeft = Offset(cx - baseR * 0.84f, cy - baseR * 0.84f),
                    size = androidx.compose.ui.geometry.Size(baseR * 1.68f, baseR * 1.68f),
                    style = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round)
                )
            }

            // Орбитальные частицы
            for (i in 0 until 6) {
                val rad = ((orbitDeg + i * 60f) * PI / 180.0).toFloat()
                val orbitDist = baseR * (0.86f + 0.08f * ((i % 2)))
                val px = cx + cos(rad) * orbitDist
                val py = cy + sin(rad) * orbitDist
                drawCircle(
                    color = if (i % 2 == 0) scheme.accent else scheme.textPrimary.copy(alpha = 0.7f),
                    radius = (2.4f + (i % 3)).dp.toPx(),
                    center = Offset(px, py)
                )
            }

            // Проекция векторной сетки 24x24 из ic_launcher_foreground.xml в центр Орба
            val shieldBox = dim * 0.72f * pulse
            val left = cx - shieldBox * 0.5f
            val top = cy - shieldBox * 0.5f
            val s = shieldBox / 24f

            fun px(x: Float) = left + x * s
            fun py(y: Float) = top + y * s

            // Внешний контур Стелс-Щита (M12,22 C12,22 20,18 20,12 V5 L12,2 L4,5 V12 C4,18 12,22 12,22 Z)
            val outerShield = Path().apply {
                moveTo(px(12f), py(22f))
                cubicTo(px(12f), py(22f), px(20f), py(18f), px(20f), py(12f))
                lineTo(px(20f), py(5f))
                lineTo(px(12f), py(2f))
                lineTo(px(4f), py(5f))
                lineTo(px(4f), py(12f))
                cubicTo(px(4f), py(18f), px(12f), py(22f), px(12f), py(22f))
                close()
            }

            drawPath(
                path = outerShield,
                brush = Brush.verticalGradient(
                    colors = listOf(
                        scheme.card,
                        scheme.surface
                    ),
                    startY = top,
                    endY = top + shieldBox
                )
            )
            drawPath(
                path = outerShield,
                brush = Brush.linearGradient(
                    colors = listOf(scheme.accent, scheme.accentDim)
                ),
                style = Stroke(width = 3.2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
            )

            // Внутренний контур свечения (M12,20 C12,20 18.5,16.5 18.5,11.5 V5.8 L12,3.3 L5.5,5.8 V11.5 C5.5,16.5 12,20 12,20 Z)
            val innerShield = Path().apply {
                moveTo(px(12f), py(20f))
                cubicTo(px(12f), py(20f), px(18.5f), py(16.5f), px(18.5f), py(11.5f))
                lineTo(px(18.5f), py(5.8f))
                lineTo(px(12f), py(3.3f))
                lineTo(px(5.5f), py(5.8f))
                lineTo(px(5.5f), py(11.5f))
                cubicTo(px(5.5f), py(16.5f), px(12f), py(20f), px(12f), py(20f))
                close()
            }
            drawPath(
                path = innerShield,
                color = scheme.accent.copy(alpha = 0.55f),
                style = Stroke(width = 1.4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
            )

            // Оригами-самолёт (левое крыло, тело, центр) из ic_launcher_foreground.xml
            val leftWing = Path().apply {
                moveTo(px(16.5f), py(7.5f))
                lineTo(px(7f), py(12f))
                lineTo(px(11.5f), py(11.8f))
                close()
            }
            drawPath(leftWing, color = scheme.accentDim)

            val mainBody = Path().apply {
                moveTo(px(16.5f), py(7.5f))
                lineTo(px(17.2f), py(8.2f))
                lineTo(px(13f), py(16.5f))
                lineTo(px(11.5f), py(11.8f))
                close()
            }
            drawPath(mainBody, color = scheme.textPrimary)

            val centerFold = Path().apply {
                moveTo(px(11.5f), py(11.8f))
                lineTo(px(13f), py(16.5f))
                lineTo(px(10.5f), py(13f))
                close()
            }
            drawPath(centerFold, color = scheme.accent.copy(alpha = 0.72f))

            val outlinePlane = Path().apply {
                moveTo(px(7f), py(12f))
                lineTo(px(17f), py(7.2f))
                lineTo(px(13f), py(16.8f))
                lineTo(px(11.5f), py(12f))
                close()
            }
            drawPath(
                path = outlinePlane,
                color = scheme.accent,
                style = Stroke(width = 1.2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
            )
        }
    }
}
