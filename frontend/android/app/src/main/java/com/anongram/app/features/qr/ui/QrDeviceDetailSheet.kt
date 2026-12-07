package com.anongram.app.features.qr.ui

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.DevicesOther
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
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
import com.anongram.app.features.settings.devices.remote.i18n.RemoteControlI18n
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/**
 * Компактная шторка подробностей связанного устройства в модуле `features/qr/`:
 * - Версия клиента, начало сеанса + живой таймер, локальная геолокация;
 * - ТОЛЬКО 2 базовых тумблера:
 *   1) «Подключать новые устройства» (`canManageDevices`, по умолчанию ВЫКЛ)
 *   2) «Принимать звонки» (`acceptCalls`, по умолчанию ВКЛ)
 * - 1 кнопка перехода в модуль удалённого управления: «Управление устройством →»;
 * - Кнопка «Завершить сеанс» (онлайн и оффлайн-очередь).
 */
@Composable
fun QrDeviceDetailSheet(
    device: DeviceLinkCoordinator.RemoteDeviceItem,
    canManageCapabilities: Boolean,
    hasPendingOfflineSync: Boolean = false,
    onToggleCanManageDevices: (Boolean) -> Unit,
    onToggleAcceptCalls: (Boolean) -> Unit,
    onOpenRemoteControl: () -> Unit,
    onTerminateSession: () -> Unit,
    onDismiss: () -> Unit
) {
    val scheme = LocalAnonGramScheme.current
    val strings = DevicesI18n.current
    val remoteStrings = RemoteControlI18n.current

    val switchColors = SwitchDefaults.colors(
        checkedThumbColor = scheme.onAccent,
        checkedTrackColor = scheme.accent,
        uncheckedThumbColor = scheme.textSecondary,
        uncheckedTrackColor = scheme.surface
    )

    SwipeDismissBottomSheetContainer(
        onDismiss = onDismiss,
        maxHeight = 650.dp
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

            if (device.isMaster) {
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(scheme.accent.copy(alpha = 0.16f))
                        .border(0.8.dp, scheme.accent.copy(alpha = 0.45f), CircleShape)
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.VerifiedUser,
                        contentDescription = null,
                        tint = scheme.accent,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = strings.masterDeviceBadge,
                        color = scheme.accent,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            Text(
                text = if (device.isLocallyIssuedOffline) {
                    strings.detailOfflinePendingBadge
                } else {
                    formatQrDeviceDateTimeFull(device.lastSeenAtSec)
                },
                color = if (device.isLocallyIssuedOffline) scheme.accent else scheme.textSecondary,
                fontSize = 13.sp,
                fontWeight = if (device.isLocallyIssuedOffline) FontWeight.SemiBold else FontWeight.Normal
            )

            val context = androidx.compose.ui.platform.LocalContext.current
            val localRegion = androidx.compose.runtime.remember(device.deviceIdHex) {
                com.anongram.app.features.auth.data.transfer.LocalDeviceGeoStore.getRegion(context, device.deviceIdHex)
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .background(scheme.card)
                    .border(1.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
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

                HorizontalDivider(color = scheme.divider, thickness = 0.5.dp)

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Schedule,
                        contentDescription = null,
                        tint = scheme.textSecondary,
                        modifier = Modifier.size(20.dp)
                    )
                    val lang by com.anongram.app.core.i18n.LanguageSettingsStore.language.collectAsState()
                    var nowSec by androidx.compose.runtime.remember(device.deviceIdHex) {
                        androidx.compose.runtime.mutableLongStateOf(System.currentTimeMillis() / 1000L)
                    }
                    androidx.compose.runtime.LaunchedEffect(device.deviceIdHex, device.addedAtSec) {
                        while (true) {
                            nowSec = System.currentTimeMillis() / 1000L
                            kotlinx.coroutines.delay(1_000L)
                        }
                    }
                    val startEpoch = if (device.addedAtSec > 0L) device.addedAtSec else device.lastSeenAtSec
                    val elapsedSec = if (startEpoch > 0L) (nowSec - startEpoch).coerceAtLeast(0L) else 0L
                    Column {
                        Text(
                            text = formatQrDeviceDateTimeFull(startEpoch),
                            color = scheme.textPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = "${strings.detailSessionStartedLabel} • ${strings.detailSessionActiveTimerLabel}: ${formatLiveElapsed(elapsedSec, lang)}",
                            color = scheme.accent,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                        if (!device.isMaster && device.policy.sessionExpiresAtSec > nowSec) {
                            val remSec = (device.policy.sessionExpiresAtSec - nowSec).coerceAtLeast(0L)
                            Text(
                                text = "${remoteStrings.timerRemainingPrefix}${formatLiveElapsed(remSec, lang)}",
                                color = CrimsonKillSwitch,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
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
                                    .height(110.dp)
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

                if (!device.isMaster) {
                    HorizontalDivider(color = scheme.divider, thickness = 0.5.dp)

                    DevicePermissionSwitchRow(
                        icon = Icons.Rounded.DevicesOther,
                        title = strings.detailCanManageDevices,
                        subtitle = strings.detailCanManageDevicesDesc,
                        checked = device.policy.canManageDevices,
                        enabled = canManageCapabilities,
                        switchColors = switchColors,
                        onCheckedChange = onToggleCanManageDevices
                    )

                    HorizontalDivider(color = scheme.divider, thickness = 0.5.dp)

                    DevicePermissionSwitchRow(
                        icon = Icons.Rounded.Call,
                        title = strings.detailAcceptCalls,
                        subtitle = strings.detailAcceptCallsDesc,
                        checked = device.policy.acceptCalls,
                        enabled = canManageCapabilities,
                        switchColors = switchColors,
                        onCheckedChange = onToggleAcceptCalls
                    )

                    HorizontalDivider(color = scheme.divider, thickness = 0.5.dp)

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .clickable(onClick = onOpenRemoteControl)
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(scheme.accent.copy(alpha = 0.14f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Tune,
                                contentDescription = null,
                                tint = scheme.accent,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = remoteStrings.manageDeviceRowTitle,
                                    color = scheme.textPrimary,
                                    fontSize = 14.5.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                if (hasPendingOfflineSync) {
                                    Icon(
                                        imageVector = Icons.Outlined.CloudOff,
                                        contentDescription = null,
                                        tint = scheme.accent,
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                            }
                            Text(
                                text = remoteStrings.manageDeviceRowSubtitle,
                                color = scheme.textMuted,
                                fontSize = 11.5.sp,
                                lineHeight = 15.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = null,
                            tint = scheme.textSecondary,
                            modifier = Modifier.size(22.dp)
                        )
                    }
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

@Composable
private fun DevicePermissionSwitchRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    switchColors: androidx.compose.material3.SwitchColors,
    onCheckedChange: (Boolean) -> Unit
) {
    val scheme = LocalAnonGramScheme.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = scheme.textSecondary,
            modifier = Modifier.size(20.dp)
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = scheme.textPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = subtitle,
                color = scheme.textMuted,
                fontSize = 11.5.sp,
                lineHeight = 15.sp
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
            colors = switchColors
        )
    }
}

private fun formatQrDeviceDateTimeFull(epochSec: Long): String {
    if (epochSec <= 0L) return "—"
    return DateFormat.getDateTimeInstance(DateFormat.LONG, DateFormat.SHORT, Locale.getDefault())
        .format(Date(epochSec * 1000L))
}

private fun formatLiveElapsed(durationSec: Long, lang: com.anongram.app.core.i18n.AppLanguage): String {
    val sec = durationSec.coerceAtLeast(0L)
    val days = sec / 86_400L
    val hours = (sec % 86_400L) / 3_600L
    val mins = (sec % 3_600L) / 60L
    val remSec = sec % 60L
    val isRu = lang == com.anongram.app.core.i18n.AppLanguage.RU
    return buildString {
        if (days > 0L) append(if (isRu) "${days} д. " else "${days}d ")
        if (hours > 0L) append(if (isRu) "${hours} ч. " else "${hours}h ")
        if (mins > 0L) append(if (isRu) "${mins} мин. " else "${mins}m ")
        if (days == 0L) append(if (isRu) "${remSec} сек." else "${remSec}s")
    }.trim()
}
