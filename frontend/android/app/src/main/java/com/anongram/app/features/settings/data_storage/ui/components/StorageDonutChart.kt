package com.anongram.app.features.settings.data_storage.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
 * Кольцевая диаграмма для экранов «Использование памяти» и «Использование трафика».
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
    val total = segments.sumOf { it.value.coerceAtLeast(0L) }

    Box(
        modifier = modifier.size(size),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.size(size)) {
            val strokePx = strokeWidth.toPx()
            val inset = strokePx / 2f
            val arcSize = Size(this.size.width - strokePx, this.size.height - strokePx)
            val topLeft = Offset(inset, inset)

            if (total <= 0L) {
                drawArc(
                    color = scheme.surface,
                    startAngle = 0f,
                    sweepAngle = 360f,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = strokePx)
                )
            } else {
                var startAngle = -90f
                val nonZero = segments.filter { it.value > 0L }
                val gap = if (nonZero.size > 1) 2.2f else 0f
                for (seg in nonZero) {
                    val rawSweep = (seg.value.toFloat() / total.toFloat()) * 360f
                    val sweep = (rawSweep - gap).coerceAtLeast(3f)
                    drawArc(
                        color = seg.color,
                        startAngle = startAngle,
                        sweepAngle = sweep,
                        useCenter = false,
                        topLeft = topLeft,
                        size = arcSize,
                        style = Stroke(width = strokePx, cap = StrokeCap.Butt)
                    )
                    startAngle += rawSweep
                }
            }
        }

        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = centerValue,
                color = scheme.textPrimary,
                fontSize = 26.sp,
                fontWeight = FontWeight.Bold
            )
            if (centerUnit.isNotBlank()) {
                Text(
                    text = centerUnit,
                    color = scheme.textSecondary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}
