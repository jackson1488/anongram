package com.anongram.app.features.settings.devices.ui

import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.PanTool
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.anongram.app.core.i18n.LanguageSettingsStore
import com.anongram.app.core.theme.CrimsonKillSwitch
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.safeNavigationBarPadding
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import com.anongram.app.features.auth.data.transfer.DeviceLinkCoordinator
import com.anongram.app.features.auth.data.transfer.LocalDeviceGeoStore
import com.anongram.app.features.chats.attach.tabs.location.MapLayerMode
import com.anongram.app.features.chats.attach.tabs.location.OsmMapView
import com.anongram.app.features.qr.ui.platformIcon
import com.anongram.app.features.settings.common.ui.SettingsGlassScaffold
import com.anongram.app.features.settings.devices.i18n.AUTO_TERMINATE_OPTIONS
import com.anongram.app.features.settings.devices.i18n.DevicesI18n
import com.anongram.app.features.settings.devices.i18n.closestTtlOption
import com.anongram.app.features.settings.devices.ui.components.AnimatedLaptopIllustration
import com.anongram.app.features.settings.security.data.PasscodeStore
import com.anongram.app.features.settings.security.ui.components.PasscodeLockOverlay
import com.anongram.app.features.settings.security.ui.components.PasscodeScreenMode
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/**
 * Модуль «Устройства» (`features/settings/devices/`):
 * - Анимированная иллюстрация ноутбука + кнопка «Подключить устройство» (с PIN-проверкой);
 * - Секция «Это устройство» и кнопка «Завершить все другие сеансы»;
 * - «Активные сеансы» с иконками платформ;
 * - Непрозрачная шторка деталей сеанса («Принимать секретные чаты», «Принимать звонки», «Завершить сеанс»);
 * - Барабан автозавершения неактивных сеансов на 15 точных интервалов (1 день … 1 год ровно).
 */
@Composable
fun DevicesSettingsScreen(
    onOpenQrScanner: () -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scheme = LocalAnonGramScheme.current
    val strings = DevicesI18n.current
    val lang by LanguageSettingsStore.language.collectAsState()
    val scope = rememberCoroutineScope()

    val vault = remember { KeystoreVault(context) }
    val isMasterDevice = remember { vault.isMasterDevice() }
    val currentDeviceIdHex = remember { vault.loadDeviceIdHex() }
    val currentDeviceName = remember {
        "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}"
    }

    var devices by remember { mutableStateOf<List<DeviceLinkCoordinator.RemoteDeviceItem>>(emptyList()) }
    var sessionTtlSecs by remember { mutableLongStateOf(15_552_000L) }
    var isLoading by remember { mutableStateOf(true) }
    var loadError by remember { mutableStateOf<String?>(null) }

    var showConnectPinPrompt by remember { mutableStateOf(false) }
    var selectedSessionDetail by remember { mutableStateOf<DeviceLinkCoordinator.RemoteDeviceItem?>(null) }
    var showTerminateOthersDialog by remember { mutableStateOf(false) }
    var isTerminatingOthers by remember { mutableStateOf(false) }
    var pendingRevokeSingle by remember { mutableStateOf<DeviceLinkCoordinator.RemoteDeviceItem?>(null) }
    var isRevokingSingle by remember { mutableStateOf(false) }
    var showAutoTerminateWheel by remember { mutableStateOf(false) }

    fun reloadDevices() {
        scope.launch {
            isLoading = true
            loadError = null
            DeviceLinkCoordinator.fetchDevicesSnapshot(context)
                .onSuccess { snapshot ->
                    devices = snapshot.devices
                    sessionTtlSecs = snapshot.sessionAutoTerminateSecs
                }
                .onFailure { err ->
                    loadError = err.message?.takeIf { it.isNotBlank() } ?: strings.loadErrorFallback
                }
            isLoading = false
        }
    }

    LaunchedEffect(Unit) {
        reloadDevices()
    }

    BackHandler(enabled = showConnectPinPrompt || selectedSessionDetail != null || showAutoTerminateWheel) {
        when {
            showConnectPinPrompt -> showConnectPinPrompt = false
            selectedSessionDetail != null -> selectedSessionDetail = null
            showAutoTerminateWheel -> showAutoTerminateWheel = false
        }
    }

    fun launchConnectDevice() {
        if (PasscodeStore.isPasscodeEnabled(context) && PasscodeStore.isQrPinCheckEnabled(context)) {
            showConnectPinPrompt = true
        } else {
            onOpenQrScanner()
        }
    }

    val currentDevice = devices.firstOrNull {
        (currentDeviceIdHex.isNotBlank() && it.deviceIdHex.equals(currentDeviceIdHex, true)) ||
            (isMasterDevice && it.isMaster)
    } ?: DeviceLinkCoordinator.RemoteDeviceItem(
        deviceIdHex = currentDeviceIdHex.ifBlank { "current" },
        deviceName = currentDeviceName,
        role = if (isMasterDevice) "master" else "linked",
        addedAtSec = System.currentTimeMillis() / 1000L,
        revoked = false,
        platform = "android",
        appVersion = "AnonGram Android 1.0"
    )

    val otherActiveSessions = devices.filter { !it.revoked && it.deviceIdHex != currentDevice.deviceIdHex }
    val selectedTtlOption = closestTtlOption(sessionTtlSecs)

    Box(modifier = Modifier.fillMaxSize()) {
        SettingsGlassScaffold(
            title = strings.title,
            backContentDescription = strings.back,
            onBack = onBack
        ) {
            // 1. Hero-карточка: анимированный ноутбук + описание + Подключить устройство
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(scheme.card)
                    .border(1.dp, scheme.cardBorder, RoundedCornerShape(22.dp))
                    .padding(horizontal = 18.dp, vertical = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                AnimatedLaptopIllustration()
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = strings.heroDescription,
                    color = scheme.textSecondary,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(14.dp))
                Button(
                    onClick = ::launchConnectDevice,
                    shape = RoundedCornerShape(24.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = scheme.accent,
                        contentColor = scheme.onAccent
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                ) {
                    Icon(Icons.Outlined.QrCode2, contentDescription = null, modifier = Modifier.size(19.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(strings.connectDeviceButton, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // 2. Карточка «Это устройство» + «Завершить все другие сеансы»
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(scheme.card)
                    .border(1.dp, scheme.cardBorder, RoundedCornerShape(22.dp))
                    .padding(16.dp)
            ) {
                Text(
                    text = strings.thisDeviceSection,
                    color = scheme.accent,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(modifier = Modifier.height(12.dp))

                val localGeo = remember(currentDevice.deviceIdHex) {
                    LocalDeviceGeoStore.getRegion(context, currentDevice.deviceIdHex)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(scheme.accent.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = platformIcon(currentDevice.platform),
                            contentDescription = null,
                            tint = scheme.accent,
                            modifier = Modifier.size(23.dp)
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = currentDevice.deviceName,
                            color = scheme.textPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = currentDevice.appVersion.ifBlank { "AnonGram Android 1.0" },
                            color = scheme.textPrimary.copy(alpha = 0.85f),
                            fontSize = 13.sp
                        )
                        Text(
                            text = "${localGeo.label} • ${strings.onlineLabel}",
                            color = scheme.textMuted,
                            fontSize = 12.sp
                        )
                    }
                }

                if (isMasterDevice && otherActiveSessions.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(12.dp))
                    HorizontalDivider(color = scheme.divider, thickness = 0.6.dp)
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .clickable { showTerminateOthersDialog = true }
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.PanTool,
                            contentDescription = null,
                            tint = CrimsonKillSwitch,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = strings.terminateOtherSessions,
                            color = CrimsonKillSwitch,
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }

            Text(
                text = strings.terminateOtherSessionsHint,
                color = scheme.textMuted,
                fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
            )

            Spacer(modifier = Modifier.height(6.dp))

            // 3. Карточка «Активные сеансы»
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(scheme.card)
                    .border(1.dp, scheme.cardBorder, RoundedCornerShape(22.dp))
                    .padding(16.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = strings.activeSessionsSection,
                        color = scheme.accent,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Icon(
                        imageVector = Icons.Outlined.Refresh,
                        contentDescription = null,
                        tint = scheme.accent,
                        modifier = Modifier
                            .size(18.dp)
                            .clickable(enabled = !isLoading) { reloadDevices() }
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                when {
                    isLoading -> {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 14.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = scheme.accent)
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(strings.loadingDevices, color = scheme.textSecondary, fontSize = 13.sp)
                        }
                    }

                    otherActiveSessions.isEmpty() -> {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(Icons.Outlined.Devices, contentDescription = null, tint = scheme.textMuted, modifier = Modifier.size(20.dp))
                            Text(
                                text = loadError ?: strings.noOtherDevices,
                                color = scheme.textSecondary,
                                fontSize = 13.sp
                            )
                        }
                    }

                    else -> {
                        otherActiveSessions.forEachIndexed { idx, session ->
                            val devGeo = remember(session.deviceIdHex) {
                                LocalDeviceGeoStore.getRegion(context, session.deviceIdHex)
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(16.dp))
                                    .clickable { selectedSessionDetail = session }
                                    .padding(vertical = 8.dp, horizontal = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(44.dp)
                                        .clip(CircleShape)
                                        .background(scheme.accent.copy(alpha = 0.14f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = platformIcon(session.platform),
                                        contentDescription = session.platform,
                                        tint = scheme.accent,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = session.deviceName,
                                        color = scheme.textPrimary,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    val ver = session.appVersion.ifBlank {
                                        "AnonGram ${session.platform.replaceFirstChar { it.uppercase() }}"
                                    }
                                    Text(
                                        text = ver,
                                        color = scheme.textPrimary.copy(alpha = 0.85f),
                                        fontSize = 13.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${devGeo.label} • ${formatSessionTime(session.lastSeenAtSec)}",
                                        color = scheme.textMuted,
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            if (idx < otherActiveSessions.lastIndex) {
                                HorizontalDivider(
                                    modifier = Modifier.padding(start = 56.dp),
                                    color = scheme.divider,
                                    thickness = 0.5.dp
                                )
                            }
                        }
                    }
                }
            }

            Text(
                text = strings.officialAppsFooter,
                color = scheme.textMuted,
                fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
            )

            Spacer(modifier = Modifier.height(6.dp))

            // 4. Блок «Автоматически завершать сеансы» -> открывает барабан на 15 интервалов
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(scheme.card)
                    .border(1.dp, scheme.cardBorder, RoundedCornerShape(22.dp))
                    .clickable { showAutoTerminateWheel = true }
                    .padding(16.dp)
            ) {
                Text(
                    text = strings.autoTerminateSection,
                    color = scheme.accent,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = strings.autoTerminateIfAwayFor,
                        color = scheme.textPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = selectedTtlOption.label(lang),
                        color = scheme.accent,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        // ПИН перед подключением устройства
        AnimatedVisibility(
            visible = showConnectPinPrompt,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
            modifier = Modifier.zIndex(40f)
        ) {
            PasscodeLockOverlay(
                mode = PasscodeScreenMode.UNLOCK,
                subtitleOverride = strings.connectPinSubtitle,
                allowBack = true,
                onSuccess = {
                    showConnectPinPrompt = false
                    onOpenQrScanner()
                },
                onBack = { showConnectPinPrompt = false }
            )
        }

        // Непрозрачная нижняя шторка деталей активного сеанса
        val activeDetail = selectedSessionDetail
        AnimatedVisibility(
            visible = activeDetail != null,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
            modifier = Modifier.zIndex(35f)
        ) {
            if (activeDetail != null) {
                DeviceDetailBottomSheet(
                    device = activeDetail,
                    canManageCapabilities = isMasterDevice,
                    onToggleCapabilities = { secretChats, calls ->
                        scope.launch {
                            DeviceLinkCoordinator.updateDeviceCapabilities(
                                context = context,
                                deviceIdHex = activeDetail.deviceIdHex,
                                acceptSecretChats = secretChats,
                                acceptCalls = calls
                            ).onSuccess {
                                val updated = activeDetail.copy(
                                    acceptSecretChats = secretChats,
                                    acceptCalls = calls
                                )
                                selectedSessionDetail = updated
                                devices = devices.map {
                                    if (it.deviceIdHex == activeDetail.deviceIdHex) updated else it
                                }
                            }.onFailure { err ->
                                Toast.makeText(context, err.localizedMessage ?: strings.revokeFailed, Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                    onTerminateSession = { pendingRevokeSingle = activeDetail },
                    onDismiss = { selectedSessionDetail = null }
                )
            }
        }

        // Непрозрачная нижняя шторка-барабан таймера автозавершения сеансов
        AnimatedVisibility(
            visible = showAutoTerminateWheel,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
            modifier = Modifier.zIndex(38f)
        ) {
            AutoTerminateDrumSheet(
                currentTtlSecs = sessionTtlSecs,
                onConfirm = { newTtlSecs ->
                    showAutoTerminateWheel = false
                    sessionTtlSecs = newTtlSecs
                    scope.launch {
                        DeviceLinkCoordinator.updateSessionAutoTerminateTtl(context, newTtlSecs)
                            .onSuccess {
                                Toast.makeText(context, strings.autoTerminateSavedToast, Toast.LENGTH_SHORT).show()
                            }
                            .onFailure { err ->
                                Toast.makeText(context, err.localizedMessage ?: strings.loadErrorFallback, Toast.LENGTH_SHORT).show()
                            }
                    }
                },
                onDismiss = { showAutoTerminateWheel = false }
            )
        }

        // Подтверждение «Завершить все другие сеансы»
        if (showTerminateOthersDialog) {
            AlertDialog(
                onDismissRequest = { if (!isTerminatingOthers) showTerminateOthersDialog = false },
                containerColor = scheme.card,
                shape = RoundedCornerShape(24.dp),
                title = {
                    Text(strings.terminateOtherConfirmTitle, color = scheme.textPrimary, fontWeight = FontWeight.Bold)
                },
                text = {
                    Text(strings.terminateOtherConfirmBody, color = scheme.textSecondary, fontSize = 13.5.sp)
                },
                confirmButton = {
                    Button(
                        enabled = !isTerminatingOthers,
                        onClick = {
                            isTerminatingOthers = true
                            scope.launch {
                                val res = DeviceLinkCoordinator.revokeOtherDevices(context)
                                isTerminatingOthers = false
                                showTerminateOthersDialog = false
                                res.onSuccess {
                                    Toast.makeText(context, strings.terminateOtherSuccess, Toast.LENGTH_SHORT).show()
                                    reloadDevices()
                                }.onFailure { err ->
                                    Toast.makeText(context, err.localizedMessage ?: strings.revokeFailed, Toast.LENGTH_SHORT).show()
                                }
                            }
                        },
                        shape = RoundedCornerShape(22.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = CrimsonKillSwitch)
                    ) {
                        Text(strings.terminateSessionButton, color = scheme.onAccent)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showTerminateOthersDialog = false }) {
                        Text(strings.cancel, color = scheme.textPrimary)
                    }
                }
            )
        }

        // Подтверждение завершения одного сеанса
        val revokeTarget = pendingRevokeSingle
        if (revokeTarget != null) {
            AlertDialog(
                onDismissRequest = { if (!isRevokingSingle) pendingRevokeSingle = null },
                containerColor = scheme.card,
                shape = RoundedCornerShape(24.dp),
                title = {
                    Text(strings.revokeConfirmTitle, color = scheme.textPrimary, fontWeight = FontWeight.Bold)
                },
                text = {
                    Text(strings.revokeConfirmBody(revokeTarget.deviceName), color = scheme.textSecondary, fontSize = 13.5.sp)
                },
                confirmButton = {
                    Button(
                        enabled = !isRevokingSingle,
                        onClick = {
                            isRevokingSingle = true
                            scope.launch {
                                val res = DeviceLinkCoordinator.revokeLinkedDevice(context, revokeTarget.deviceIdHex)
                                isRevokingSingle = false
                                pendingRevokeSingle = null
                                res.onSuccess {
                                    LocalDeviceGeoStore.clearDevice(context, revokeTarget.deviceIdHex)
                                    selectedSessionDetail = null
                                    Toast.makeText(context, strings.revokeSuccess, Toast.LENGTH_SHORT).show()
                                    reloadDevices()
                                }.onFailure { err ->
                                    Toast.makeText(context, err.localizedMessage ?: strings.revokeFailed, Toast.LENGTH_SHORT).show()
                                }
                            }
                        },
                        shape = RoundedCornerShape(22.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = CrimsonKillSwitch)
                    ) {
                        Text(strings.terminateSessionButton, color = scheme.onAccent)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { pendingRevokeSingle = null }) {
                        Text(strings.cancel, color = scheme.textPrimary)
                    }
                }
            )
        }
    }
}

@Composable
private fun DeviceDetailBottomSheet(
    device: DeviceLinkCoordinator.RemoteDeviceItem,
    canManageCapabilities: Boolean,
    onToggleCapabilities: (secretChats: Boolean, calls: Boolean) -> Unit,
    onTerminateSession: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scheme = LocalAnonGramScheme.current
    val strings = DevicesI18n.current
    val geo = remember(device.deviceIdHex) { LocalDeviceGeoStore.getRegion(context, device.deviceIdHex) }

    val switchColors = SwitchDefaults.colors(
        checkedThumbColor = scheme.onAccent,
        checkedTrackColor = scheme.accent,
        uncheckedThumbColor = scheme.textSecondary,
        uncheckedTrackColor = scheme.card
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(scheme.overlayScrim)
            .clickable(onClick = onDismiss),
        contentAlignment = Alignment.BottomCenter
    ) {
        Surface(
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            color = scheme.surface,
            border = BorderStroke(1.dp, scheme.islandBorder),
            shadowElevation = 22.dp,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 650.dp)
                .clickable(enabled = false, onClick = {})
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .safeNavigationBarPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(modifier = Modifier.fillMaxWidth()) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .width(44.dp)
                            .height(4.dp)
                            .clip(CircleShape)
                            .background(scheme.divider)
                    )
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .size(32.dp)
                            .clip(CircleShape)
                            .background(scheme.card)
                            .clickable(onClick = onDismiss),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Rounded.Close, contentDescription = null, tint = scheme.textSecondary, modifier = Modifier.size(18.dp))
                    }
                }

                Box(
                    modifier = Modifier
                        .size(66.dp)
                        .clip(CircleShape)
                        .background(scheme.accent.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = platformIcon(device.platform),
                        contentDescription = device.platform,
                        tint = scheme.accent,
                        modifier = Modifier.size(34.dp)
                    )
                }

                Text(
                    text = device.deviceName,
                    color = scheme.textPrimary,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                )
                Text(
                    text = formatSessionDateTimeFull(device.lastSeenAtSec),
                    color = scheme.textSecondary,
                    fontSize = 13.sp
                )

                // Метаданные + мини-карта + тумблеры
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .background(scheme.card)
                        .border(1.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Icon(Icons.Outlined.Devices, contentDescription = null, tint = scheme.textSecondary, modifier = Modifier.size(20.dp))
                        Column {
                            Text(
                                text = device.appVersion.ifBlank { "AnonGram ${device.platform.replaceFirstChar { it.uppercase() }}" },
                                color = scheme.textPrimary,
                                fontSize = 14.5.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Text(strings.detailAppLabel, color = scheme.textMuted, fontSize = 12.sp)
                        }
                    }

                    HorizontalDivider(color = scheme.divider, thickness = 0.5.dp)

                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Icon(Icons.Outlined.Place, contentDescription = null, tint = scheme.textSecondary, modifier = Modifier.size(20.dp))
                        Column {
                            Text(geo.label, color = scheme.textPrimary, fontSize = 14.5.sp, fontWeight = FontWeight.Medium)
                            Text(strings.detailLocationPrivacyLabel, color = scheme.textMuted, fontSize = 11.5.sp)
                        }
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(110.dp)
                            .clip(RoundedCornerShape(14.dp))
                    ) {
                        OsmMapView(
                            centerLat = geo.lat,
                            centerLon = geo.lon,
                            recenterNonce = 0,
                            userLat = null,
                            userLon = null,
                            layerMode = MapLayerMode.STANDARD,
                            targetPinLat = geo.lat,
                            targetPinLon = geo.lon,
                            initialZoom = 11.0,
                            modifier = Modifier.fillMaxSize()
                        )
                    }

                    HorizontalDivider(color = scheme.divider, thickness = 0.5.dp)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Rounded.Lock, contentDescription = null, tint = scheme.textSecondary, modifier = Modifier.size(20.dp))
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(strings.detailAcceptSecretChats, color = scheme.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                            Text(strings.detailAcceptSecretChatsDesc, color = scheme.textMuted, fontSize = 11.5.sp)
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
                        Icon(Icons.Rounded.Call, contentDescription = null, tint = scheme.textSecondary, modifier = Modifier.size(20.dp))
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(strings.detailAcceptCalls, color = scheme.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                            Text(strings.detailAcceptCallsDesc, color = scheme.textMuted, fontSize = 11.5.sp)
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
                        Text(strings.terminateSessionButton, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun AutoTerminateDrumSheet(
    currentTtlSecs: Long,
    onConfirm: (Long) -> Unit,
    onDismiss: () -> Unit
) {
    val scheme = LocalAnonGramScheme.current
    val strings = DevicesI18n.current
    val lang by LanguageSettingsStore.language.collectAsState()
    val haptic = LocalHapticFeedback.current

    val initialIdx = remember(currentTtlSecs) {
        AUTO_TERMINATE_OPTIONS.indexOfFirst { it.seconds == closestTtlOption(currentTtlSecs).seconds }
            .coerceAtLeast(0)
    }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = initialIdx)
    val snapFling = rememberSnapFlingBehavior(lazyListState = listState)
    val itemHeight = 46.dp

    val centerIndex by remember {
        derivedStateOf {
            val layout = listState.layoutInfo
            val centerOffset = (layout.viewportStartOffset + layout.viewportEndOffset) / 2
            layout.visibleItemsInfo.minByOrNull { abs((it.offset + it.size / 2) - centerOffset) }?.index
                ?: initialIdx
        }
    }

    var lastHapticIdx by remember { mutableIntStateOf(initialIdx) }
    LaunchedEffect(centerIndex) {
        if (centerIndex != lastHapticIdx) {
            lastHapticIdx = centerIndex
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(scheme.overlayScrim)
            .clickable(onClick = onDismiss),
        contentAlignment = Alignment.BottomCenter
    ) {
        Surface(
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            color = scheme.surface,
            border = BorderStroke(1.dp, scheme.islandBorder),
            shadowElevation = 22.dp,
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = false, onClick = {})
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .safeNavigationBarPadding()
                    .padding(horizontal = 20.dp, vertical = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    modifier = Modifier
                        .width(44.dp)
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(scheme.divider)
                )
                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    text = strings.autoTerminateTitle,
                    color = scheme.textPrimary,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(14.dp))

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(itemHeight * 5)
                ) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .fillMaxWidth()
                            .height(itemHeight)
                            .clip(RoundedCornerShape(16.dp))
                            .background(scheme.accent.copy(alpha = 0.14f))
                            .border(1.dp, scheme.accent.copy(alpha = 0.45f), RoundedCornerShape(16.dp))
                    )

                    LazyColumn(
                        state = listState,
                        flingBehavior = snapFling,
                        contentPadding = PaddingValues(vertical = itemHeight * 2),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        itemsIndexed(AUTO_TERMINATE_OPTIONS) { index, option ->
                            val isSelected = index == centerIndex
                            val scale = if (isSelected) 1.06f else 0.92f
                            val alpha = if (isSelected) 1f else 0.52f
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(itemHeight)
                                    .graphicsLayer {
                                        scaleX = scale
                                        scaleY = scale
                                        this.alpha = alpha
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = option.label(lang),
                                    color = if (isSelected) scheme.accent else scheme.textPrimary,
                                    fontSize = if (isSelected) 18.sp else 16.sp,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                Button(
                    onClick = {
                        val chosen = AUTO_TERMINATE_OPTIONS.getOrNull(centerIndex)
                            ?: AUTO_TERMINATE_OPTIONS[10]
                        onConfirm(chosen.seconds)
                    },
                    shape = RoundedCornerShape(24.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = scheme.accent,
                        contentColor = scheme.onAccent
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                ) {
                    Text(strings.autoTerminateSave, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                }
            }
        }
    }
}

private fun formatSessionTime(epochSec: Long): String {
    if (epochSec <= 0L) return "—"
    return DateFormat.getDateInstance(DateFormat.MEDIUM, Locale.getDefault())
        .format(Date(epochSec * 1000L))
}

private fun formatSessionDateTimeFull(epochSec: Long): String {
    if (epochSec <= 0L) return "—"
    return DateFormat.getDateTimeInstance(DateFormat.LONG, DateFormat.SHORT, Locale.getDefault())
        .format(Date(epochSec * 1000L))
}
