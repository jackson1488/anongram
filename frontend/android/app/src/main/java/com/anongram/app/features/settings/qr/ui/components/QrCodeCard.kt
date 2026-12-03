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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.anongram.app.features.profile.avatar.ProfileAvatar
import com.anongram.app.features.profile.avatar.ProfileAvatarStore
import com.anongram.app.features.profile.avatar.ProfileAvatarView
import com.anongram.app.features.profile.data.ProfileMetaStore
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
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
import com.anongram.app.core.ui.safeStatusBarPadding
import com.anongram.app.features.qr.domain.UniversalQrRouter
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/**
 * Белая скруглённая карточка QR-кода профиля AnonGram:
 * - Канонически кодирует публичный ключ (`pk`) пользователя; `@handle` — опция;
 * - По тапу (`onClick`) разворачивается на весь экран через [FullscreenQrCodeDialog].
 */
@Composable
fun QrCodeCard(
    handleText: String = "",
    qrPayload: String = "",
    qrColor: Color = Color(0xFF18181B),
    publicKeyHex: String = "",
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val effectiveColor = if (qrColor == Color(0xFF18181B)) Color.Black else qrColor
    val normalizedHandle = remember(handleText) {
        val raw = handleText.trim().removePrefix("@")
        if (raw.isBlank() ||
            raw.equals("ANONGRAM", ignoreCase = true) ||
            raw.equals("ANON", ignoreCase = true) ||
            raw.equals("ПОЛЬЗОВАТЕЛЬ", ignoreCase = true)
        ) {
            ""
        } else {
            "@${raw.uppercase()}"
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
            .widthIn(max = 356.dp)
            .fillMaxWidth(0.92f)
            .shadow(24.dp, RoundedCornerShape(36.dp), spotColor = Color.Black.copy(alpha = 0.35f))
            .clip(RoundedCornerShape(36.dp))
            .background(Color.White)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 22.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        QrMatrixWithLogo(
            bitMatrix = bitMatrix,
            effectiveColor = effectiveColor,
            badgeSize = 60.dp,
            modifier = Modifier.size(276.dp)
        )

        Spacer(modifier = Modifier.height(14.dp))

        if (normalizedHandle.isNotBlank()) {
            Text(
                text = normalizedHandle,
                color = effectiveColor,
                fontSize = 24.sp,
                fontWeight = FontWeight.Black,
                letterSpacing = 0.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (pkBadge.isNotBlank()) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "PK $pkBadge",
                    color = Color(0xFF64748B),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.5.sp,
                    maxLines = 1
                )
            }
        } else {
            Text(
                text = pkBadge.ifBlank { "ANONGRAM KEY" },
                color = effectiveColor,
                fontFamily = FontFamily.Monospace,
                fontSize = 20.sp,
                fontWeight = FontWeight.Black,
                letterSpacing = 0.6.sp,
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
    qrColor: Color = Color.Black,
    onDismiss: () -> Unit
) {
    val effectiveColor = if (qrColor == Color(0xFF18181B)) Color.Black else qrColor
    val bitMatrix = rememberEncodedQrMatrix(qrPayload)

    BackHandler(onBack = onDismiss)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .zIndex(90f)
            .background(Color.White)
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
                .background(Color(0xFFF1F5F9))
                .clickable(onClick = onDismiss),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Default.Close,
                contentDescription = null,
                tint = Color(0xFF0F172A),
                modifier = Modifier.size(22.dp)
            )
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp),
                contentAlignment = Alignment.Center
            ) {
                val side = minOf(maxWidth, 420.dp)
                QrMatrixWithLogo(
                    bitMatrix = bitMatrix,
                    effectiveColor = effectiveColor,
                    badgeSize = (side * 0.21f).coerceIn(56.dp, 84.dp),
                    modifier = Modifier
                        .size(side)
                        .aspectRatio(1f)
                )
            }

            Spacer(modifier = Modifier.height(22.dp))

            if (primaryLabel.isNotBlank()) {
                Text(
                    text = primaryLabel,
                    color = effectiveColor,
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Black,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (secondaryLabel.isNotBlank()) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = secondaryLabel,
                    color = Color(0xFF64748B),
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
    effectiveColor: Color,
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
                    color = effectiveColor,
                    topLeft = Offset(x + cellSize * 0.4f, y + cellSize * 0.4f),
                    size = Size(outerSize - cellSize * 0.8f, outerSize - cellSize * 0.8f),
                    cornerRadius = CornerRadius(cellSize * 1.8f, cellSize * 1.8f),
                    style = Stroke(width = cellSize * 0.95f)
                )
                drawRoundRect(
                    color = effectiveColor,
                    topLeft = Offset(x + cellSize * 2f, y + cellSize * 2f),
                    size = Size(cellSize * 3f, cellSize * 3f),
                    cornerRadius = CornerRadius(cellSize * 0.9f, cellSize * 0.9f)
                )
            }

            drawFinderPattern(0, 0)
            drawFinderPattern(gridSize - 7, 0)
            drawFinderPattern(0, gridSize - 7)

            val centerCol = gridSize / 2f
            val centerRow = gridSize / 2f
            val centerCutoutRadius = gridSize * 0.20f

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
                            drawRoundRect(
                                color = effectiveColor,
                                topLeft = Offset(col * cellSize + 0.8f, row * cellSize + 0.8f),
                                size = Size(cellSize - 1.6f, cellSize - 1.6f),
                                cornerRadius = CornerRadius(cellSize * 0.35f, cellSize * 0.35f)
                            )
                        }
                    }
                }
            }
        }

        val context = LocalContext.current
        LaunchedEffect(Unit) {
            ProfileAvatarStore.ensureLoaded(context)
            ProfileMetaStore.ensureLoaded(context)
        }
        val activeAvatar by ProfileAvatarStore.avatar.collectAsState()
        val profileMeta by ProfileMetaStore.profileFlow.collectAsState()
        val identity = remember {
            runCatching {
                com.anongram.app.features.auth.data.crypto.KeystoreVault(context).loadIdentity()
            }.getOrNull()
        }
        val avatarTitle = profileMeta?.displayName?.takeIf { it.isNotBlank() && !it.equals("null", true) }
            ?: identity?.nickname?.takeIf { it.isNotBlank() && !it.equals("null", true) }
            ?: profileMeta?.username?.removePrefix("@")?.takeIf { it.isNotBlank() }
            ?: identity?.handle?.removePrefix("@")?.takeIf { it.isNotBlank() }
            ?: "Anon"
        val scheme = com.anongram.app.core.theme.LocalAnonGramScheme.current

        Box(
            modifier = Modifier
                .size(badgeSize)
                .clip(CircleShape)
                .background(
                    androidx.compose.ui.graphics.Brush.linearGradient(
                        listOf(scheme.accent, effectiveColor.takeIf { it != Color.Black } ?: scheme.accent.copy(alpha = 0.78f))
                    )
                )
                .border(2.5.dp, Color.White, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            ProfileAvatarView(
                avatar = activeAvatar,
                displayName = avatarTitle,
                monogramFontSize = (badgeSize.value * 0.40f).sp,
                emojiFontSize = (badgeSize.value * 0.50f).sp,
                playVideo = false,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}
