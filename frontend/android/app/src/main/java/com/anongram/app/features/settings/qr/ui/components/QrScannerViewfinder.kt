package com.anongram.app.features.settings.qr.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.anongram.app.core.theme.LocalAnonGramScheme

/**
 * Рамка видоискателя сканера QR-кодов строго в цветах активной темы AnonGram
 * со скруглёнными уголками и мягкой внутренней подсветкой.
 */
@Composable
fun QrScannerViewfinder(
    frameSize: Dp = 260.dp,
    modifier: Modifier = Modifier
) {
    val scheme = LocalAnonGramScheme.current

    Box(
        modifier = modifier.size(frameSize),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.size(frameSize)) {
            val w = size.width
            val h = size.height
            val cornerLen = 36.dp.toPx()
            val radius = 22.dp.toPx()
            val strokeW = 4.dp.toPx()

            drawRoundRect(
                color = scheme.accent.copy(alpha = 0.06f),
                topLeft = Offset.Zero,
                size = Size(w, h),
                cornerRadius = CornerRadius(radius, radius)
            )

            val cornersPath = Path().apply {
                // Верхний левый уголок
                moveTo(0f, cornerLen)
                lineTo(0f, radius)
                quadraticTo(0f, 0f, radius, 0f)
                lineTo(cornerLen, 0f)

                // Верхний правый уголок
                moveTo(w - cornerLen, 0f)
                lineTo(w - radius, 0f)
                quadraticTo(w, 0f, w, radius)
                lineTo(w, cornerLen)

                // Нижний правый уголок
                moveTo(w, h - cornerLen)
                lineTo(w, h - radius)
                quadraticTo(w, h, w - radius, h)
                lineTo(w - cornerLen, h)

                // Нижний левый уголок
                moveTo(cornerLen, h)
                lineTo(radius, h)
                quadraticTo(0f, h, 0f, h - radius)
                lineTo(0f, h - cornerLen)
            }

            drawPath(
                path = cornersPath,
                color = scheme.accent,
                style = Stroke(
                    width = strokeW,
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round
                )
            )
        }
    }
}
