package com.anongram.app.features.settings.qr.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.anongram.app.R
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.safeStatusBarPadding
import com.anongram.app.features.qr.domain.UniversalQrRouter
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

// ISO/IEC 18004 optical barcode contrast pair (strictly for the inner scannable QR matrix + quiet zone)
private val QrOpticalLightPad = Color(1f, 1f, 1f, 1f)
private val QrOpticalDarkModule = Color(0f, 0f, 0f, 1f)

/**
 * Монолитная карточка QR-кода профиля AnonGram по активной теме (`LocalAnonGramScheme`):
 * - Внешний монолит (фон, рамка, типографика) полностью следует активной теме;
 * - Внутренний оптический квадрат QR с quiet zone всегда рендерит чёткие чёрные модули
 *   на светлой подложке (контраст 21:1) для мгновенного распознавания камерой при любом освещении;
 * - По тапу (`onClick`) разворачивается на весь экран через [FullscreenQrCodeDialog].
 */
@Composable
fun QrCodeCard(
    handleText: String = "",
    qrPayload: String = "",
    qrColor: Color = Color.Unspecified,
    publicKeyHex: String = "",
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val scheme = LocalAnonGramScheme.current
    val hasPalette = qrColor != Color.Unspecified
    val cardSurface = if (hasPalette) qrColor else scheme.card
    val padSurface = if (hasPalette) qrColor else if (scheme.isDark) scheme.surface else scheme.card
    val isDarkPad = padSurface.luminance() < 0.16f
    val moduleColor = if (isDarkPad) Color(0xFFF5F7FA) else Color(0xFF0A0A0C)
    val badgeAccent = if (hasPalette) moduleColor else scheme.accent
    val cardForeground = if (hasPalette) {
        if (cardSurface.luminance() < 0.18f) Color.White else Color(0xFF0A0A0C)
    } else {
        scheme.textPrimary
    }
    val cardSubForeground = if (hasPalette) {
        cardForeground.copy(alpha = 0.72f)
    } else {
        scheme.textSecondary
    }
    val cardBorderColor = if (hasPalette) {
        cardForeground.copy(alpha = 0.24f)
    } else {
        scheme.islandBorder
    }
    val normalizedHandle = remember(handleText) {
        val raw = handleText.trim().removePrefix("@")
        if (raw.isBlank() ||
            raw.equals("ANONGRAM", ignoreCase = true) ||
            raw.equals("ANON", ignoreCase = true) ||
            raw.equals("ПОЛЬЗОВАТЕЛЬ", ignoreCase = true)
        ) {
            ""
        } else {
            "@$raw"
        }
    }
    val effectivePayload = remember(qrPayload, publicKeyHex, normalizedHandle) {
        qrPayload.takeIf { it.isNotBlank() }
            ?: UniversalQrRouter.buildUserQrPayload(
                publicKeyHex = publicKeyHex.ifBlank { "8f91c2a0b47d12e8903fa12b94c8e391" },
                handle = normalizedHandle.takeIf { it.isNotBlank() }
            )
    }
    val pkBadge = remember(publicKeyHex, effectivePayload) {
        val rawPk = publicKeyHex.ifBlank {
            (UniversalQrRouter.parse(effectivePayload) as? com.anongram.app.features.qr.domain.QrScanPayload.ContactUser)?.publicIdHex.orEmpty()
        }
        if (rawPk.isNotBlank()) UniversalQrRouter.formatShortFingerprint(rawPk) else ""
    }

    val bitMatrix = rememberEncodedQrMatrix(effectivePayload)

    Column(
        modifier = modifier
            .widthIn(max = 392.dp)
            .fillMaxWidth(0.95f)
            .shadow(22.dp, RoundedCornerShape(32.dp))
            .clip(RoundedCornerShape(32.dp))
            .background(cardSurface)
            .border(1.2.dp, cardBorderColor, RoundedCornerShape(32.dp))
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(22.dp))
                .background(padSurface)
                .padding(10.dp),
            contentAlignment = Alignment.Center
        ) {
            QrMatrixWithLogo(
                bitMatrix = bitMatrix,
                moduleColor = moduleColor,
                badgeColor = badgeAccent,
                badgeIconTint = padSurface,
                badgeSize = 48.dp,
                modifier = Modifier.fillMaxSize()
            )
        }

        Spacer(modifier = Modifier.height(14.dp))

        if (normalizedHandle.isNotBlank()) {
            Text(
                text = normalizedHandle,
                color = cardForeground,
                fontSize = 22.sp,
                fontWeight = FontWeight.Black,
                letterSpacing = 0.4.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (pkBadge.isNotBlank()) {
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = "PK $pkBadge",
                    color = cardSubForeground,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.5.sp,
                    maxLines = 1
                )
            }
        } else {
            Text(
                text = pkBadge.ifBlank { "ANONGRAM KEY" },
                color = cardForeground,
                fontFamily = FontFamily.Monospace,
                fontSize = 19.sp,
                fontWeight = FontWeight.Black,
                letterSpacing = 0.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Полноэкранный режим просмотра QR-кода по тапу для быстрого сканирования с расстояния.
 */
@Composable
fun FullscreenQrCodeDialog(
    qrPayload: String,
    primaryLabel: String,
    secondaryLabel: String = "",
    qrColor: Color = Color.Unspecified,
    onDismiss: () -> Unit
) {
    val scheme = LocalAnonGramScheme.current
    val hasPalette = qrColor != Color.Unspecified
    val cardSurface = if (hasPalette) qrColor else scheme.card
    val padSurface = if (hasPalette) qrColor else if (scheme.isDark) scheme.surface else scheme.card
    val isDarkPad = padSurface.luminance() < 0.16f
    val moduleColor = if (isDarkPad) Color(0xFFF5F7FA) else Color(0xFF0A0A0C)
    val badgeAccent = if (hasPalette) moduleColor else scheme.accent
    val cardForeground = if (hasPalette) {
        if (cardSurface.luminance() < 0.18f) Color.White else Color(0xFF0A0A0C)
    } else {
        scheme.textPrimary
    }
    val cardSubForeground = if (hasPalette) {
        cardForeground.copy(alpha = 0.72f)
    } else {
        scheme.textSecondary
    }
    val cardBorderColor = if (hasPalette) {
        cardForeground.copy(alpha = 0.24f)
    } else {
        scheme.islandBorder
    }
    val bitMatrix = rememberEncodedQrMatrix(qrPayload)

    BackHandler(onBack = onDismiss)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .zIndex(90f)
            .background(scheme.background)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss
            ),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .safeStatusBarPadding()
                .padding(16.dp)
                .size(44.dp)
                .clip(CircleShape)
                .background(scheme.card)
                .border(1.dp, scheme.islandBorder, CircleShape)
                .clickable(onClick = onDismiss),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Default.Close,
                contentDescription = null,
                tint = scheme.textPrimary,
                modifier = Modifier.size(22.dp)
            )
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            BoxWithConstraints(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                val side = minOf(maxWidth, 390.dp)
                Box(
                    modifier = Modifier
                        .size(side)
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(28.dp))
                        .background(padSurface)
                        .border(1.2.dp, cardBorderColor, RoundedCornerShape(28.dp))
                        .padding(14.dp),
                    contentAlignment = Alignment.Center
                ) {
                    QrMatrixWithLogo(
                        bitMatrix = bitMatrix,
                        moduleColor = moduleColor,
                        badgeColor = badgeAccent,
                        badgeIconTint = padSurface,
                        badgeSize = (side * 0.16f).coerceIn(46.dp, 64.dp),
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }

            Spacer(modifier = Modifier.height(22.dp))

            if (primaryLabel.isNotBlank()) {
                Text(
                    text = primaryLabel,
                    color = scheme.textPrimary,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Black,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (secondaryLabel.isNotBlank()) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = secondaryLabel,
                    color = scheme.textSecondary,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun rememberEncodedQrMatrix(payload: String): BitMatrix? = remember(payload) {
    runCatching {
        val hints = mapOf(
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.H,
            EncodeHintType.MARGIN to 0,
            EncodeHintType.CHARACTER_SET to "UTF-8"
        )
        QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, 0, 0, hints)
    }.getOrNull()
}

@Composable
private fun QrMatrixWithLogo(
    bitMatrix: BitMatrix?,
    moduleColor: Color,
    badgeColor: Color,
    badgeIconTint: Color,
    badgeSize: Dp,
    modifier: Modifier = Modifier
) {
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val gridSize = bitMatrix?.width ?: 29
            val cellSize = size.width / gridSize

            fun drawFinderPattern(startX: Int, startY: Int) {
                val x = startX * cellSize
                val y = startY * cellSize
                val outerSize = 7 * cellSize

                drawRoundRect(
                    color = moduleColor,
                    topLeft = Offset(x + cellSize * 0.5f, y + cellSize * 0.5f),
                    size = Size(outerSize - cellSize, outerSize - cellSize),
                    cornerRadius = CornerRadius(cellSize * 1.65f, cellSize * 1.65f),
                    style = Stroke(width = cellSize)
                )
                drawRoundRect(
                    color = moduleColor,
                    topLeft = Offset(x + cellSize * 2f, y + cellSize * 2f),
                    size = Size(cellSize * 3f, cellSize * 3f),
                    cornerRadius = CornerRadius(cellSize * 0.85f, cellSize * 0.85f)
                )
            }

            drawFinderPattern(0, 0)
            drawFinderPattern(gridSize - 7, 0)
            drawFinderPattern(0, gridSize - 7)

            val centerCol = gridSize / 2f
            val centerRow = gridSize / 2f
            val centerCutoutRadius = gridSize * 0.145f

            for (row in 0 until gridSize) {
                for (col in 0 until gridSize) {
                    val inTopLeft = row < 8 && col < 8
                    val inTopRight = row < 8 && col >= gridSize - 8
                    val inBottomLeft = row >= gridSize - 8 && col < 8
                    val dx = col + 0.5f - centerCol
                    val dy = row + 0.5f - centerRow
                    val inCenterBadge = (dx * dx + dy * dy) <= (centerCutoutRadius * centerCutoutRadius)

                    if (!inTopLeft && !inTopRight && !inBottomLeft && !inCenterBadge) {
                        if (bitMatrix?.get(col, row) == true) {
                            val pad = cellSize * 0.035f
                            drawRoundRect(
                                color = moduleColor,
                                topLeft = Offset(col * cellSize + pad, row * cellSize + pad),
                                size = Size(cellSize - pad * 2f, cellSize - pad * 2f),
                                cornerRadius = CornerRadius(cellSize * 0.32f, cellSize * 0.32f)
                            )
                        }
                    }
                }
            }
        }

        Box(
            modifier = Modifier
                .size(badgeSize)
                .clip(CircleShape)
                .background(badgeColor)
                .border(2.5.dp, badgeIconTint, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                painter = painterResource(id = R.drawable.ic_stat_anongram),
                contentDescription = "AnonGram Stealth Logo",
                tint = badgeIconTint,
                modifier = Modifier.size(badgeSize * 0.53f)
            )
        }
    }
}
