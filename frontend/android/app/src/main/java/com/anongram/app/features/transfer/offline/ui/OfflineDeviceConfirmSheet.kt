package com.anongram.app.features.transfer.offline.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.DevicesOther
import androidx.compose.material.icons.rounded.WifiTethering
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.SwipeDismissBottomSheetContainer
import com.anongram.app.features.qr.i18n.QrCenterI18n
import com.anongram.app.features.settings.devices.i18n.DevicesI18n
import com.anongram.app.features.transfer.offline.domain.OfflineLinkUri
import com.anongram.app.features.transfer.offline.domain.OfflineTransferStage
import com.anongram.app.features.transfer.offline.i18n.OfflineTransferI18n
import com.anongram.app.features.transfer.offline.transport.OfflineTransferCoordinator
import java.util.Locale

/**
 * Шторка подтверждения оффлайн-подключения нового устройства (когда Master или делегированное устройство
 * отсканировало QR-код `anongram://p2p-link?...`).
 * Тумблер «Подключать новые устройства» виден ТОЛЬКО на Master и по умолчанию ВЫКЛЮЧЕН (`false`).
 */
@Composable
fun OfflineDeviceConfirmSheet(
    target: OfflineLinkUri,
    isMasterDevice: Boolean,
    isBusy: Boolean,
    onApprove: (includeChats: Boolean, allowManageDevices: Boolean) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val scheme = LocalAnonGramScheme.current
    val offlineStrings = OfflineTransferI18n.current
    val qrStrings = QrCenterI18n.current
    val devStrings = DevicesI18n.current
    val senderProgress by OfflineTransferCoordinator.senderProgress.collectAsState()

    var includeChats by remember(target.fingerprintHex) { mutableStateOf(true) }
    var allowManageDevices by remember(target.fingerprintHex) { mutableStateOf(false) }

    val switchColors = SwitchDefaults.colors(
        checkedThumbColor = scheme.onAccent,
        checkedTrackColor = scheme.accent,
        uncheckedThumbColor = scheme.textSecondary,
        uncheckedTrackColor = scheme.surface
    )

    SwipeDismissBottomSheetContainer(
        onDismiss = onDismiss,
        canDismiss = !isBusy,
        maxHeight = 560.dp,
        modifier = modifier
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(50.dp)
                        .clip(CircleShape)
                        .background(scheme.accent.copy(alpha = 0.16f))
                        .border(1.2.dp, scheme.accent.copy(alpha = 0.45f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (target.hotspotSsid.isNotBlank() || target.lanHost.isNotBlank()) {
                            Icons.Rounded.WifiTethering
                        } else {
                            Icons.Rounded.Bluetooth
                        },
                        contentDescription = null,
                        tint = scheme.accent,
                        modifier = Modifier.size(26.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = target.deviceName,
                        color = scheme.textPrimary,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = offlineStrings.offlineLoginTitle,
                        color = scheme.accent,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "FP: ${target.fingerprintHex}",
                        color = scheme.textMuted,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.5.sp
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .background(scheme.card)
                    .border(1.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = qrStrings.transferChatsTitle,
                            color = scheme.textPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = qrStrings.transferChatsSubtitle,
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

                if (isMasterDevice) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DevicesOther,
                            contentDescription = null,
                            tint = scheme.accent,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = devStrings.detailCanManageDevices,
                                color = scheme.textPrimary,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = devStrings.detailCanManageDevicesDesc,
                                color = scheme.textMuted,
                                fontSize = 11.sp
                            )
                        }
                        Switch(
                            checked = allowManageDevices,
                            onCheckedChange = { if (!isBusy) allowManageDevices = it },
                            colors = switchColors
                        )
                    }
                }
            }

            if (isBusy) {
                val stageStr = when (senderProgress.stage) {
                    OfflineTransferStage.CONNECTING -> offlineStrings.offlineStageConnecting
                    OfflineTransferStage.TRANSFERRING -> {
                        val sp = if (senderProgress.mbPerSec > 0.05f) {
                            String.format(Locale.US, " (%.1f MB/s)", senderProgress.mbPerSec)
                        } else ""
                        "${offlineStrings.offlineStageTransferring}$sp"
                    }
                    OfflineTransferStage.DONE -> offlineStrings.offlineStageDone
                    else -> offlineStrings.offlineStageConnecting
                }
                Text(
                    text = stageStr,
                    color = scheme.accent,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium
                )
                LinearProgressIndicator(
                    progress = { senderProgress.fraction.coerceIn(0.05f, 1f) },
                    color = scheme.accent,
                    trackColor = scheme.divider,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(CircleShape)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    enabled = !isBusy,
                    shape = RoundedCornerShape(24.dp),
                    border = BorderStroke(1.dp, scheme.islandBorder),
                    modifier = Modifier
                        .weight(0.42f)
                        .height(50.dp)
                ) {
                    Text(devStrings.cancel, color = scheme.textPrimary, fontWeight = FontWeight.Medium)
                }

                val confirmCtx = androidx.compose.ui.platform.LocalContext.current
                val p2pPermissions = remember {
                    buildList {
                        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                            add(android.Manifest.permission.NEARBY_WIFI_DEVICES)
                        }
                        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                            add(android.Manifest.permission.BLUETOOTH_SCAN)
                            add(android.Manifest.permission.BLUETOOTH_CONNECT)
                        }
                        add(android.Manifest.permission.ACCESS_FINE_LOCATION)
                    }.toTypedArray()
                }
                val p2pPermLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
                    contract = androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()
                ) {
                    onApprove(includeChats, allowManageDevices)
                }

                Button(
                    onClick = {
                        val allGranted = p2pPermissions.all { perm ->
                            androidx.core.content.ContextCompat.checkSelfPermission(
                                confirmCtx,
                                perm
                            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                        }
                        if (allGranted) {
                            onApprove(includeChats, allowManageDevices)
                        } else {
                            p2pPermLauncher.launch(p2pPermissions)
                        }
                    },
                    enabled = !isBusy,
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
                        Text(qrStrings.linkingProgress, fontSize = 13.sp, maxLines = 1)
                    } else {
                        Text(qrStrings.confirmLoginButton, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    }
                }
            }
        }
    }
}
