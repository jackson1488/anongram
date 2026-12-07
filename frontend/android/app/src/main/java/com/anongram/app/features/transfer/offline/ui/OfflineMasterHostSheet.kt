package com.anongram.app.features.transfer.offline.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DevicesOther
import androidx.compose.material.icons.rounded.WifiTethering
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.SwipeDismissBottomSheetContainer
import com.anongram.app.features.auth.ui.components.CleanLoginQrCard
import com.anongram.app.features.auth.ui.components.QrShimmerSkeleton
import com.anongram.app.features.qr.i18n.QrCenterI18n
import com.anongram.app.features.settings.devices.i18n.DevicesI18n
import com.anongram.app.features.transfer.offline.domain.OfflineLinkUri
import com.anongram.app.features.transfer.offline.domain.OfflineTransferStage
import com.anongram.app.features.transfer.offline.i18n.OfflineTransferI18n
import com.anongram.app.features.transfer.offline.transport.OfflineTransferCoordinator
import java.util.Locale

/**
 * Шторка SHAREit-хоста на Master-устройстве:
 * поднимает локальную точку Wi-Fi Direct / LAN TCP / BLE L2CAP CoC и показывает QR + IP:порт + 4-значный PIN,
 * чтобы новое устройство (телефон или WayDroid за NAT) подключилось исходящим соединением и мгновенно забрало аккаунт.
 */
@Composable
fun OfflineMasterHostSheet(
    isMasterDevice: Boolean,
    onCompleted: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scheme = LocalAnonGramScheme.current
    val offlineStrings = OfflineTransferI18n.current
    val qrStrings = QrCenterI18n.current
    val devStrings = DevicesI18n.current

    val progress by OfflineTransferCoordinator.senderProgress.collectAsState()
    var includeChats by remember { mutableStateOf(true) }
    var allowManageDevices by remember { mutableStateOf(false) }
    var hostUri by remember { mutableStateOf<OfflineLinkUri?>(null) }
    var hostPin by remember { mutableStateOf("") }
    var retryNonce by remember { mutableIntStateOf(0) }

    val requiredPermissions = remember {
        buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.NEARBY_WIFI_DEVICES)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(Manifest.permission.BLUETOOTH_SCAN)
                add(Manifest.permission.BLUETOOTH_CONNECT)
                add(Manifest.permission.BLUETOOTH_ADVERTISE)
            }
            add(Manifest.permission.ACCESS_FINE_LOCATION)
        }.toTypedArray()
    }
    var permissionsReady by remember {
        mutableStateOf(
            requiredPermissions.all { perm ->
                ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
            }
        )
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        permissionsReady = true
    }

    LaunchedEffect(Unit) {
        if (!permissionsReady) {
            permissionLauncher.launch(requiredPermissions)
        }
    }

    val latestIncludeChats by androidx.compose.runtime.rememberUpdatedState(includeChats)
    val latestAllowManage by androidx.compose.runtime.rememberUpdatedState(isMasterDevice && allowManageDevices)

    DisposableEffect(Unit) {
        onDispose {
            OfflineTransferCoordinator.stopMasterHost(force = false)
        }
    }

    LaunchedEffect(permissionsReady, retryNonce) {
        if (!permissionsReady) return@LaunchedEffect
        hostUri = null
        hostPin = ""
        OfflineTransferCoordinator.hostMasterAndSendToPeerAsync(
            context = context,
            includeChatsHistoryProvider = { latestIncludeChats },
            allowManageDevicesProvider = { latestAllowManage },
            onUriReady = { uri, _, pin ->
                hostUri = uri
                hostPin = pin
            },
            onCompleted = {
                onCompleted()
            }
        )
    }

    val isTransferBusy = progress.stage == OfflineTransferStage.TRANSFERRING ||
        progress.stage == OfflineTransferStage.IMPORTING

    val switchColors = SwitchDefaults.colors(
        checkedThumbColor = scheme.onAccent,
        checkedTrackColor = scheme.accent,
        uncheckedThumbColor = scheme.textSecondary,
        uncheckedTrackColor = scheme.surface
    )

    SwipeDismissBottomSheetContainer(
        onDismiss = onDismiss,
        canDismiss = !isTransferBusy,
        maxHeight = 720.dp,
        modifier = modifier
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(scheme.accent.copy(alpha = 0.16f))
                        .border(1.dp, scheme.accent.copy(alpha = 0.45f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.WifiTethering,
                        contentDescription = null,
                        tint = scheme.accent,
                        modifier = Modifier.size(22.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = offlineStrings.masterHostTitle,
                        color = scheme.textPrimary,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = offlineStrings.masterHostSubtitle,
                        color = scheme.textSecondary,
                        fontSize = 12.sp,
                        lineHeight = 16.sp
                    )
                }
            }

            AnimatedContent(
                targetState = hostUri?.toUriString(),
                transitionSpec = { fadeIn() togetherWith fadeOut() },
                label = "master_host_qr"
            ) { uriStr ->
                if (uriStr.isNullOrBlank()) {
                    QrShimmerSkeleton()
                } else {
                    CleanLoginQrCard(payload = uriStr)
                }
            }

            // Локальный адрес IP:порт + 4-значный PIN для мгновенного подключения без камеры (WayDroid / ПК)
            val currentHost = hostUri
            if (currentHost != null && hostPin.isNotBlank()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .background(scheme.card)
                        .border(1.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (currentHost.lanHost.isNotBlank() && currentHost.lanPort > 0) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = offlineStrings.masterHostLanLabel,
                                color = scheme.textMuted,
                                fontSize = 11.sp
                            )
                            Text(
                                text = "${currentHost.lanHost}:${currentHost.lanPort}",
                                color = scheme.textPrimary,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(
                            text = offlineStrings.masterHostPinLabel,
                            color = scheme.textMuted,
                            fontSize = 11.sp
                        )
                        Text(
                            text = hostPin,
                            color = scheme.accent,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.ExtraBold,
                            letterSpacing = 2.sp
                        )
                    }
                }
            }

            // Настройки переноса (чаты и право подключения новых устройств)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .background(scheme.card)
                    .border(1.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = qrStrings.transferChatsTitle,
                            color = scheme.textPrimary,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = qrStrings.transferChatsSubtitle,
                            color = scheme.textSecondary,
                            fontSize = 11.sp
                        )
                    }
                    Switch(
                        checked = includeChats,
                        onCheckedChange = { if (!isTransferBusy) includeChats = it },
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
                        Spacer(modifier = Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = devStrings.detailCanManageDevices,
                                color = scheme.textPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = devStrings.detailCanManageDevicesDesc,
                                color = scheme.textMuted,
                                fontSize = 10.5.sp
                            )
                        }
                        Switch(
                            checked = allowManageDevices,
                            onCheckedChange = { if (!isTransferBusy) allowManageDevices = it },
                            colors = switchColors
                        )
                    }
                }
            }

            // Статус / прогресс передачи
            val statusText = when (progress.stage) {
                OfflineTransferStage.PREPARING_HOTSPOT -> offlineStrings.offlineStagePreparing
                OfflineTransferStage.WAITING_FOR_PEER -> offlineStrings.masterHostWaitingHint
                OfflineTransferStage.CONNECTING -> offlineStrings.offlineStageConnecting
                OfflineTransferStage.TRANSFERRING -> {
                    val sp = if (progress.mbPerSec > 0.05f) {
                        String.format(Locale.US, " (%.1f MB/s)", progress.mbPerSec)
                    } else ""
                    "${offlineStrings.offlineStageTransferring}$sp"
                }
                OfflineTransferStage.IMPORTING -> offlineStrings.offlineStageImporting
                OfflineTransferStage.DONE -> offlineStrings.offlineStageDone
                OfflineTransferStage.ERROR -> "${offlineStrings.offlineStageErrorPrefix}${progress.errorMessage.orEmpty()}"
                OfflineTransferStage.IDLE -> null
            }

            if (statusText != null) {
                Text(
                    text = statusText,
                    color = if (progress.stage == OfflineTransferStage.ERROR) scheme.textSecondary else scheme.accent,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Center
                )
            }

            if (isTransferBusy) {
                LinearProgressIndicator(
                    progress = { progress.fraction.coerceIn(0.05f, 1f) },
                    color = scheme.accent,
                    trackColor = scheme.divider,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(CircleShape)
                )
            }

            if (progress.stage == OfflineTransferStage.ERROR) {
                Button(
                    onClick = { retryNonce++ },
                    shape = RoundedCornerShape(24.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = scheme.accent,
                        contentColor = scheme.onAccent
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(46.dp)
                ) {
                    Text(offlineStrings.offlineRetryButton, fontWeight = FontWeight.SemiBold)
                }
            }

            Spacer(modifier = Modifier.height(4.dp))
        }
    }
}
