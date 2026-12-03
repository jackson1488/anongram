package com.anongram.app.features.qr.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.GppMaybe
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.LaptopMac
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PhoneIphone
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.theme.CrimsonKillSwitch
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.safeNavigationBarPadding
import com.anongram.app.features.chats.attach.tabs.location.MapLayerMode
import com.anongram.app.features.chats.attach.tabs.location.OsmMapView
import com.anongram.app.features.qr.domain.MitmStatus
import com.anongram.app.features.qr.domain.VerifiedDeviceSession
import com.anongram.app.features.qr.i18n.QrCenterI18n

/**
 * Единая непрозрачная шторка подтверждения входа нового устройства по QR-коду:
 * - Иконка платформы, название и версия клиента;
 * - Сверка anti-MITM fingerprint сеанса;
 * - Скроллируемая мини-карта (только локальный контекст на устройствах пользователя);
 * - Переключатель «Перенести чаты и переписки» + права «Секретные чаты» / «Звонки»;
 * - «Подтвердить вход» или «Отклонить» (мгновенное локальное удаление).
 */
@Composable
fun QrDeviceConfirmSheet(
    session: VerifiedDeviceSession,
    isBusy: Boolean,
    onApprove: (includeChats: Boolean, acceptSecretChats: Boolean, acceptCalls: Boolean) -> Unit,
    onReject: () -> Unit,
    modifier: Modifier = Modifier
) {
    val scheme = LocalAnonGramScheme.current
    val strings = QrCenterI18n.current

    var includeChats by remember(session.parsed.sessionId) { mutableStateOf(true) }
    var acceptSecretChats by remember(session.parsed.sessionId) { mutableStateOf(true) }
    var acceptCalls by remember(session.parsed.sessionId) { mutableStateOf(true) }

    val switchColors = SwitchDefaults.colors(
        checkedThumbColor = scheme.onAccent,
        checkedTrackColor = scheme.accent,
        uncheckedThumbColor = scheme.textSecondary,
        uncheckedTrackColor = scheme.surface
    )

    val mitmColor = if (session.mitmStatus == MitmStatus.MISMATCH) CrimsonKillSwitch else scheme.accent

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(scheme.overlayScrim)
            .clickable(enabled = !isBusy, onClick = onReject),
        contentAlignment = Alignment.BottomCenter
    ) {
        Surface(
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            color = scheme.surface,
            border = BorderStroke(1.dp, scheme.islandBorder),
            shadowElevation = 22.dp,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 680.dp)
                .clickable(enabled = false, onClick = {})
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .safeNavigationBarPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Ручка + закрытие
                Box(modifier = Modifier.fillMaxWidth()) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .width(44.dp)
                            .height(4.dp)
                            .clip(CircleShape)
                            .background(scheme.divider)
                    )
                    if (!isBusy) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.CenterEnd)
                                .size(32.dp)
                                .clip(CircleShape)
                                .background(scheme.card)
                                .clickable(onClick = onReject),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = null,
                                tint = scheme.textSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }

                // Заголовок устройства с иконкой платформы
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(58.dp)
                            .clip(CircleShape)
                            .background(scheme.accent.copy(alpha = 0.16f))
                            .border(1.4.dp, scheme.accent, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = platformIcon(session.platform),
                            contentDescription = session.platform,
                            tint = scheme.accent,
                            modifier = Modifier.size(28.dp)
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = session.deviceName,
                            color = scheme.textPrimary,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val clientLine = listOfNotNull(
                            session.platform.uppercase().takeIf { it.isNotBlank() },
                            session.appVersion.takeIf { it.isNotBlank() }
                        ).joinToString(" • ")
                        Text(
                            text = clientLine.ifBlank { strings.deviceConfirmTitle },
                            color = scheme.textSecondary,
                            fontSize = 13.sp
                        )
                    }
                }

                // Анти-MITM отпечаток
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(mitmColor.copy(alpha = 0.12f))
                        .border(1.dp, mitmColor.copy(alpha = 0.45f), RoundedCornerShape(18.dp))
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = if (session.mitmStatus == MitmStatus.MISMATCH) Icons.Rounded.GppMaybe else Icons.Rounded.VerifiedUser,
                        contentDescription = null,
                        tint = mitmColor,
                        modifier = Modifier.size(18.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (session.mitmStatus == MitmStatus.MISMATCH) strings.mitmMismatchWarning else strings.mitmVerifiedBadge,
                            color = mitmColor,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = session.parsed.fingerprintHex,
                            color = scheme.textPrimary,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp
                        )
                    }
                }

                // Мини-карта (скроллируемая внутри окна, хранение ТОЛЬКО на устройствах)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .background(scheme.card)
                        .border(1.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(132.dp)
                            .clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
                    ) {
                        OsmMapView(
                            centerLat = session.approxLat,
                            centerLon = session.approxLon,
                            recenterNonce = 0,
                            userLat = null,
                            userLon = null,
                            layerMode = MapLayerMode.STANDARD,
                            targetPinLat = session.approxLat,
                            targetPinLon = session.approxLon,
                            initialZoom = 11.5,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                    Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                        Text(
                            text = session.approxLocationLabel,
                            color = scheme.textPrimary,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = strings.deviceLocationPrivacyNote,
                            color = scheme.textMuted,
                            fontSize = 11.5.sp
                        )
                    }
                }

                // Переключатели переноса и прав нового сеанса
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .background(scheme.card)
                        .border(1.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                        .padding(horizontal = 14.dp, vertical = 6.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = strings.transferChatsTitle,
                                color = scheme.textPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = strings.transferChatsSubtitle,
                                color = scheme.textSecondary,
                                fontSize = 11.5.sp
                            )
                        }
                        Switch(
                            checked = includeChats,
                            onCheckedChange = { if (!isBusy) includeChats = it },
                            colors = switchColors
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Rounded.Lock, contentDescription = null, tint = scheme.accent, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = strings.acceptSecretChatsTitle,
                            color = scheme.textPrimary,
                            fontSize = 13.5.sp,
                            modifier = Modifier.weight(1f)
                        )
                        Switch(
                            checked = acceptSecretChats,
                            onCheckedChange = { if (!isBusy) acceptSecretChats = it },
                            colors = switchColors
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Rounded.Call, contentDescription = null, tint = scheme.accent, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = strings.acceptCallsTitle,
                            color = scheme.textPrimary,
                            fontSize = 13.5.sp,
                            modifier = Modifier.weight(1f)
                        )
                        Switch(
                            checked = acceptCalls,
                            onCheckedChange = { if (!isBusy) acceptCalls = it },
                            colors = switchColors
                        )
                    }
                }

                // Кнопки подтверждения и отклонения
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = { if (!isBusy) onReject() },
                        enabled = !isBusy,
                        shape = RoundedCornerShape(24.dp),
                        border = BorderStroke(1.dp, scheme.islandBorder),
                        modifier = Modifier
                            .weight(0.42f)
                            .height(50.dp)
                    ) {
                        Text(strings.rejectLoginButton, color = scheme.textPrimary, fontWeight = FontWeight.Medium)
                    }

                    Button(
                        onClick = {
                            if (!isBusy && session.mitmStatus != MitmStatus.MISMATCH) {
                                onApprove(includeChats, acceptSecretChats, acceptCalls)
                            }
                        },
                        enabled = !isBusy && session.mitmStatus != MitmStatus.MISMATCH,
                        shape = RoundedCornerShape(24.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = scheme.accent,
                            contentColor = scheme.onAccent
                        ),
                        modifier = Modifier
                            .weight(0.58f)
                            .height(50.dp)
                    ) {
                        if (isBusy) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = scheme.onAccent
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(strings.linkingProgress, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        } else {
                            Text(strings.confirmLoginButton, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        }
                    }
                }
            }
        }
    }
}

fun platformIcon(platform: String): ImageVector {
    return when (platform.trim().lowercase()) {
        "android" -> Icons.Rounded.Android
        "ios", "iphone", "ipad" -> Icons.Rounded.PhoneIphone
        "macos", "mac", "darwin" -> Icons.Rounded.LaptopMac
        "chrome", "firefox", "web", "browser" -> Icons.Rounded.Language
        else -> Icons.Rounded.Computer
    }
}
