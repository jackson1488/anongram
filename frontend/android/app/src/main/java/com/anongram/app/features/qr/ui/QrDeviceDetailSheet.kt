package com.anongram.app.features.qr.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.theme.CrimsonKillSwitch
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.SwipeDismissBottomSheetContainer
import com.anongram.app.features.auth.data.transfer.DeviceLinkCoordinator
import com.anongram.app.features.chats.attach.tabs.location.MapLayerMode
import com.anongram.app.features.chats.attach.tabs.location.OsmMapView
import com.anongram.app.features.settings.devices.i18n.DevicesI18n
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/**
 * Единая шторка подробностей связанного устройства в модуле `features/qr/`
 * (наследуется экраном «Устройства» и другими точками входа без геолокации и карт).
 */
@Composable
fun QrDeviceDetailSheet(
    device: DeviceLinkCoordinator.RemoteDeviceItem,
    canManageCapabilities: Boolean,
    onToggleCapabilities: (secretChats: Boolean, calls: Boolean) -> Unit,
    onTerminateSession: () -> Unit,
    onDismiss: () -> Unit
) {
    val scheme = LocalAnonGramScheme.current
    val strings = DevicesI18n.current

    val switchColors = SwitchDefaults.colors(
        checkedThumbColor = scheme.onAccent,
        checkedTrackColor = scheme.accent,
        uncheckedThumbColor = scheme.textSecondary,
        uncheckedTrackColor = scheme.card
    )

    SwipeDismissBottomSheetContainer(
        onDismiss = onDismiss,
        maxHeight = 580.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(58.dp)
                    .clip(CircleShape)
                    .background(scheme.accent.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = platformIcon(device.platform),
                    contentDescription = device.platform,
                    tint = scheme.accent,
                    modifier = Modifier.size(30.dp)
                )
            }

            Text(
                text = device.deviceName,
                color = scheme.textPrimary,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )
            Text(
                text = formatQrDeviceDateTimeFull(device.lastSeenAtSec),
                color = scheme.textSecondary,
                fontSize = 13.sp
            )

            val context = androidx.compose.ui.platform.LocalContext.current
            val localRegion = androidx.compose.runtime.remember(device.deviceIdHex) {
                com.anongram.app.features.auth.data.transfer.LocalDeviceGeoStore.getRegion(context, device.deviceIdHex)
            }

            // Метаданные приложения, опциональный локальный регион (без сервера) и тумблеры разрешений
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .background(scheme.card)
                    .border(1.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Devices,
                        contentDescription = null,
                        tint = scheme.textSecondary,
                        modifier = Modifier.size(20.dp)
                    )
                    Column {
                        Text(
                            text = device.appVersion.ifBlank {
                                "AnonGram ${device.platform.replaceFirstChar { it.uppercase() }}"
                            },
                            color = scheme.textPrimary,
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = strings.detailAppLabel,
                            color = scheme.textMuted,
                            fontSize = 12.sp
                        )
                    }
                }

                if (localRegion.label.isNotBlank()) {
                    HorizontalDivider(color = scheme.divider, thickness = 0.5.dp)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .border(1.dp, scheme.cardBorder, RoundedCornerShape(16.dp))
                    ) {
                        if (localRegion.lat != 0.0 || localRegion.lon != 0.0) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(116.dp)
                                    .clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp))
                            ) {
                                OsmMapView(
                                    centerLat = localRegion.lat,
                                    centerLon = localRegion.lon,
                                    recenterNonce = 0,
                                    userLat = null,
                                    userLon = null,
                                    layerMode = MapLayerMode.STANDARD,
                                    targetPinLat = localRegion.lat,
                                    targetPinLon = localRegion.lon,
                                    initialZoom = 11.5,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.LocationOn,
                                contentDescription = null,
                                tint = scheme.accent,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = localRegion.label,
                                color = scheme.textPrimary,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                HorizontalDivider(color = scheme.divider, thickness = 0.5.dp)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Lock,
                        contentDescription = null,
                        tint = scheme.textSecondary,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = strings.detailAcceptSecretChats,
                            color = scheme.textPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = strings.detailAcceptSecretChatsDesc,
                            color = scheme.textMuted,
                            fontSize = 11.5.sp
                        )
                    }
                    Switch(
                        checked = device.acceptSecretChats,
                        enabled = canManageCapabilities,
                        onCheckedChange = { checked ->
                            onToggleCapabilities(checked, device.acceptCalls)
                        },
                        colors = switchColors
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Call,
                        contentDescription = null,
                        tint = scheme.textSecondary,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = strings.detailAcceptCalls,
                            color = scheme.textPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = strings.detailAcceptCallsDesc,
                            color = scheme.textMuted,
                            fontSize = 11.5.sp
                        )
                    }
                    Switch(
                        checked = device.acceptCalls,
                        enabled = canManageCapabilities,
                        onCheckedChange = { checked ->
                            onToggleCapabilities(device.acceptSecretChats, checked)
                        },
                        colors = switchColors
                    )
                }
            }

            if (canManageCapabilities && !device.isMaster) {
                Button(
                    onClick = onTerminateSession,
                    shape = RoundedCornerShape(24.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = CrimsonKillSwitch.copy(alpha = 0.92f),
                        contentColor = scheme.onAccent
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                ) {
                    Text(
                        text = strings.terminateSessionButton,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp
                    )
                }
            }
        }
    }
}

private fun formatQrDeviceDateTimeFull(epochSec: Long): String {
    if (epochSec <= 0L) return "—"
    return DateFormat.getDateTimeInstance(DateFormat.LONG, DateFormat.SHORT, Locale.getDefault())
        .format(Date(epochSec * 1000L))
}
