package com.anongram.app.features.settings.data_storage.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.theme.LocalAnonGramScheme

data class DonutSegment(
    val value: Long,
    val color: Color
)

/**
 * Интерактивная анимированная кольцевая диаграмма для экранов «Использование памяти» и «Использование трафика».
 * При снятии/выборе галочек сегменты и центральная цифра плавно анимируются (вверх при росте, вниз при уменьшении).
 */
@Composable
fun StorageDonutChart(
    segments: List<DonutSegment>,
    centerValue: String,
    centerUnit: String,
    size: Dp = 176.dp,
    strokeWidth: Dp = 32.dp,
    modifier: Modifier = Modifier
) {
    val scheme = LocalAnonGramScheme.current
    val targetTotal = segments.sumOf { it.value.coerceAtLeast(0L) }

    // Плавная пружинная анимация веса каждого сегмента при включении/выключении категорий
    val animatedValues = segments.mapIndexed { idx, seg ->
        val anim by animateFloatAsState(
            targetValue = seg.value.coerceAtLeast(0L).toFloat(),
            animationSpec = spring(
                dampingRatio = 0.80f,
                stiffness = Spring.StiffnessLow
            ),
            label = "donutSeg_$idx"
        )
        anim
    }
    val animatedActiveAlpha by animateFloatAsState(
        targetValue = if (targetTotal > 0L) 1f else 0f,
        animationSpec = tween(240),
        label = "donutActiveAlpha"
    )

    var prevTotal by remember { mutableLongStateOf(targetTotal) }
    val isIncreasing = targetTotal >= prevTotal
    prevTotal = targetTotal

    Box(
        modifier = modifier.size(size),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.size(size)) {
            val strokePx = strokeWidth.toPx()
            val inset = strokePx / 2f
            val arcSize = Size(this.size.width - strokePx, this.size.height - strokePx)
            val topLeft = Offset(inset, inset)

            // Базовое пустое кольцо (видно, когда все галочки сняты или между сегментами)
            drawArc(
                color = scheme.surface,
                startAngle = 0f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = strokePx)
            )

            val animSum = animatedValues.sum()
            if (animSum > 0.5f && animatedActiveAlpha > 0.01f) {
                var startAngle = -90f
                val activeIndices = animatedValues.indices.filter { animatedValues[it] > 0.5f }
                val gap = if (activeIndices.size > 1) 2.2f else 0f
                for (i in activeIndices) {
                    val v = animatedValues[i]
                    val rawSweep = (v / animSum) * 360f * animatedActiveAlpha
                    val sweep = (rawSweep - gap).coerceAtLeast(0f)
                    if (sweep > 0.4f) {
                        drawArc(
                            color = segments[i].color.copy(alpha = animatedActiveAlpha),
                            startAngle = startAngle,
                            sweepAngle = sweep,
                            useCenter = false,
                            topLeft = topLeft,
                            size = arcSize,
                            style = Stroke(width = strokePx, cap = StrokeCap.Butt)
                        )
                    }
                    startAngle += rawSweep
                }
            }
        }

        // Плавная вертикальная анимация центральной суммы (вверх при добавлении, вниз при снятии галочки)
        AnimatedContent(
            targetState = centerValue to centerUnit,
            transitionSpec = {
                val dir = if (isIncreasing) 1 else -1
                (slideInVertically(tween(220)) { dir * it / 2 } + fadeIn(tween(200))) togetherWith
                    (slideOutVertically(tween(220)) { -dir * it / 2 } + fadeOut(tween(160)))
            },
            label = "donutCenterValue"
        ) { (valText, unitText) ->
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = valText,
                    color = scheme.textPrimary,
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Bold
                )
                if (unitText.isNotBlank()) {
                    Text(
                        text = unitText,
                        color = scheme.textSecondary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}
