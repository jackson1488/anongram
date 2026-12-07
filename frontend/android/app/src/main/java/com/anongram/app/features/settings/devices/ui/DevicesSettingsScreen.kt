package com.anongram.app.features.settings.devices.ui

import android.os.Build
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.PanTool
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.WifiTethering
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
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
import com.anongram.app.core.navigation.AnonGramSubScreenTransitionHost
import com.anongram.app.core.theme.CrimsonKillSwitch
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.AnonToastController
import com.anongram.app.core.ui.safeNavigationBarPadding
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import com.anongram.app.features.auth.data.remote.AuthRemoteApi
import com.anongram.app.features.auth.data.transfer.DeviceLinkCoordinator
import com.anongram.app.features.qr.ui.QrDeviceDetailSheet
import com.anongram.app.features.qr.ui.platformIcon
import com.anongram.app.features.settings.common.ui.SettingsGlassScaffold
import com.anongram.app.features.settings.common.ui.settingsGlassPill
import com.anongram.app.features.settings.devices.i18n.AUTO_TERMINATE_OPTIONS
import com.anongram.app.features.settings.devices.i18n.DevicesI18n
import com.anongram.app.features.settings.devices.i18n.closestTtlOption
import com.anongram.app.features.settings.devices.remote.data.LocalDevicePermissionsStore
import com.anongram.app.features.settings.devices.remote.data.PendingDevicePolicyQueue
import com.anongram.app.features.settings.devices.remote.domain.DeviceRemotePolicy
import com.anongram.app.features.settings.devices.remote.i18n.RemoteControlI18n
import com.anongram.app.features.settings.devices.remote.ui.DeviceRemoteControlScreen
import com.anongram.app.features.settings.devices.ui.components.AnimatedLaptopIllustration
import com.anongram.app.features.settings.devices.ui.components.DeviceLinkingRestrictedSheet
import com.anongram.app.features.settings.devices.ui.components.SessionHistoryDetailSheet
import com.anongram.app.features.settings.devices.ui.components.SessionHistorySection
import com.anongram.app.features.transfer.offline.data.OfflineIssuedDevicesStore
import com.anongram.app.features.transfer.offline.domain.SessionHistoryEntry
import com.anongram.app.features.transfer.offline.i18n.OfflineTransferI18n
import com.anongram.app.features.transfer.offline.ui.OfflineMasterHostSheet
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

private enum class DevicesSubScreen {
    MAIN,
    REMOTE_CONTROL
}

/**
 * Модуль «Устройства» (`features/settings/devices/`):
 * - Подключение устройств (на не-мастер устройстве без права `canManageDevices` открывает карточку [DeviceLinkingRestrictedSheet]);
 * - «Это устройство» + «Активные сеансы» (объединённые серверные + оффлайн-выданные);
 * - Компактная шторка деталей (2 базовых тумблера + кнопка перехода «Управление устройством →»);
 * - Полноэкранный подэкран [DeviceRemoteControlScreen] через [AnonGramSubScreenTransitionHost];
 * - Оффлайн-отзыв и «История сеансов» с анализом (начало/конец/длительность) и множественным выбором.
 */
@Composable
fun DevicesSettingsScreen(
    onOpenQrScanner: () -> Unit,
    onBack: () -> Unit,
    onInnerScreenActiveChange: (Boolean) -> Unit = {}
) {
    val context = LocalContext.current
    val scheme = LocalAnonGramScheme.current
    val strings = DevicesI18n.current
    val remoteStrings = RemoteControlI18n.current
    val offlineStrings = OfflineTransferI18n.current
    val lang by LanguageSettingsStore.language.collectAsState()
    val scope = rememberCoroutineScope()

    val activeAccountId by com.anongram.app.features.auth.data.MultiAccountStore.activeAccountId.collectAsState()
    val localPerms by LocalDevicePermissionsStore.state.collectAsState()
    val pendingPolicyIds by PendingDevicePolicyQueue.pendingDeviceIds.collectAsState()
    val vault = remember { KeystoreVault(context) }
    val isMasterDevice = remember(activeAccountId) { vault.isMasterDevice() }
    val canLinkDevices = remember(activeAccountId, localPerms.canManageDevices) {
        vault.isMasterDevice() || vault.loadDelegationCert() != null || localPerms.canManageDevices
    }
    val currentDeviceIdHex = remember(activeAccountId) { vault.loadDeviceIdHex() }
    val currentDeviceName = remember {
        "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}"
    }

    val locallyIssued by OfflineIssuedDevicesStore.issuedDevices.collectAsState()
    val sessionHistory by OfflineIssuedDevicesStore.sessionHistory.collectAsState()
    val pendingRevocations by OfflineIssuedDevicesStore.pendingRevocations.collectAsState()

    var devices by remember { mutableStateOf<List<DeviceLinkCoordinator.RemoteDeviceItem>>(emptyList()) }
    var sessionTtlSecs by remember { mutableLongStateOf(15_552_000L) }
    var isLoading by remember { mutableStateOf(true) }
    var loadError by remember { mutableStateOf<String?>(null) }

    var selectedSessionDetail by remember { mutableStateOf<DeviceLinkCoordinator.RemoteDeviceItem?>(null) }
    var remoteControlDevice by remember { mutableStateOf<DeviceLinkCoordinator.RemoteDeviceItem?>(null) }
    var selectedHistoryDetail by remember { mutableStateOf<SessionHistoryEntry?>(null) }
    var selectedHistoryIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var showRestrictedSheet by remember { mutableStateOf(false) }
    var showMasterOfflineHostSheet by remember { mutableStateOf(false) }

    LaunchedEffect(remoteControlDevice) {
        onInnerScreenActiveChange(remoteControlDevice != null)
    }
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose { onInnerScreenActiveChange(false) }
    }

    var showTerminateOthersDialog by remember { mutableStateOf(false) }
    var isTerminatingOthers by remember { mutableStateOf(false) }
    var pendingRevokeSingle by remember { mutableStateOf<DeviceLinkCoordinator.RemoteDeviceItem?>(null) }
    var isRevokingSingle by remember { mutableStateOf(false) }
    var showAutoTerminateWheel by remember { mutableStateOf(false) }

    val isHistorySelectionMode = selectedHistoryIds.isNotEmpty()

    fun reloadDevices() {
        scope.launch {
            isLoading = true
            loadError = null
            OfflineIssuedDevicesStore.reloadForActiveAccount(context)
            PendingDevicePolicyQueue.reloadForActiveAccount(context)
            if (isMasterDevice) {
                PendingDevicePolicyQueue.flushIfNeeded(context)
            }
            DeviceLinkCoordinator.fetchDevicesSnapshot(context)
                .onSuccess { snapshot ->
                    devices = snapshot.devices
                    sessionTtlSecs = snapshot.sessionAutoTerminateSecs
                    // Синхронизируем отозванные с сервера устройства в локальную историю сеансов
                    // с точными метками начала (`addedAtSec`) и конца (`revokedAtSec`).
                    val existingIds = OfflineIssuedDevicesStore.sessionHistory.value
                        .map { it.deviceIdHex.lowercase() }
                        .toSet()
                    val allRevoked = (snapshot.revokedDevices + snapshot.devices.filter { it.revoked })
                        .distinctBy { it.deviceIdHex.lowercase() }
                    allRevoked.forEach { rev ->
                        if (rev.deviceIdHex.lowercase() !in existingIds) {
                            val startTs = if (rev.addedAtSec > 0L) rev.addedAtSec else rev.lastSeenAtSec
                            val endTs = when {
                                rev.revokedAtSec > 0L -> rev.revokedAtSec
                                rev.lastSeenAtSec > 0L -> rev.lastSeenAtSec
                                else -> startTs
                            }.coerceAtLeast(startTs)
                            OfflineIssuedDevicesStore.recordRevokedSession(
                                context = context,
                                deviceIdHex = rev.deviceIdHex,
                                deviceName = rev.deviceName,
                                platform = rev.platform,
                                appVersion = rev.appVersion,
                                startedAtSec = startTs,
                                endedAtSec = endTs,
                                linkMethod = rev.linkMethod.ifBlank { "qr" },
                                addedByDeviceName = if (rev.addedByDeviceId.isBlank()) strings.masterDeviceLabel else rev.addedByDeviceId.take(10)
                            )
                        }
                    }
                }
                .onFailure { err ->
                    loadError = err.message?.takeIf { it.isNotBlank() } ?: strings.loadErrorFallback
                }
            isLoading = false
        }
    }

    LaunchedEffect(activeAccountId) {
        reloadDevices()
    }

    BackHandler(
        enabled = isHistorySelectionMode ||
            selectedSessionDetail != null ||
            selectedHistoryDetail != null ||
            showAutoTerminateWheel ||
            showRestrictedSheet ||
            showMasterOfflineHostSheet
    ) {
        when {
            isHistorySelectionMode -> selectedHistoryIds = emptySet()
            selectedSessionDetail != null -> selectedSessionDetail = null
            selectedHistoryDetail != null -> selectedHistoryDetail = null
            showAutoTerminateWheel -> showAutoTerminateWheel = false
            showRestrictedSheet -> showRestrictedSheet = false
            showMasterOfflineHostSheet -> showMasterOfflineHostSheet = false
        }
    }

    fun launchConnectDevice() {
        val allowedNow = vault.isMasterDevice() || vault.loadDelegationCert() != null ||
            localPerms.canManageDevices ||
            devices.any { it.deviceIdHex.equals(currentDeviceIdHex, true) && it.canManageDevices }
        if (!allowedNow) {
            showRestrictedSheet = true
        } else {
            onOpenQrScanner()
        }
    }

    fun applyDevicePolicy(
        target: DeviceLinkCoordinator.RemoteDeviceItem,
        newPolicy: DeviceRemotePolicy
    ) {
        val updated = target.copy(
            canManageDevices = newPolicy.canManageDevices,
            acceptCalls = newPolicy.acceptCalls,
            canSend = newPolicy.canSend,
            canDeleteEveryone = newPolicy.canDeleteMessages,
            policy = newPolicy
        )
        if (selectedSessionDetail?.deviceIdHex.equals(target.deviceIdHex, ignoreCase = true)) {
            selectedSessionDetail = updated
        }
        if (remoteControlDevice?.deviceIdHex.equals(target.deviceIdHex, ignoreCase = true)) {
            remoteControlDevice = updated
        }
        devices = devices.map {
            if (it.deviceIdHex.equals(target.deviceIdHex, ignoreCase = true)) updated else it
        }

        scope.launch {
            DeviceLinkCoordinator.updateDeviceRemotePolicy(
                context = context,
                deviceIdHex = target.deviceIdHex,
                policy = newPolicy,
                targetDevicePkHex = target.ed25519VkHex
            ).onSuccess { syncedOnline ->
                if (syncedOnline) {
                    val masterSeed = vault.loadSeedPhrase()
                    val masterIdentity = vault.loadIdentity()
                    if (masterSeed != null && masterIdentity != null) {
                        val certJson = if (newPolicy.canManageDevices && target.ed25519VkHex.isNotBlank()) {
                            runCatching {
                                com.anongram.app.features.transfer.offline.crypto.OfflineCertSigner
                                    .signDelegationCert(
                                        seedPhrase = masterSeed,
                                        publicId = masterIdentity.publicId,
                                        targetDeviceIdHex = target.deviceIdHex,
                                        targetDevicePkHex = target.ed25519VkHex
                                    ).toJson().toString()
                            }.getOrNull()
                        } else null
                        com.anongram.app.features.transfer.MultiDeviceChatSyncManager
                            .sendDeviceDelegationUpdate(context, target.deviceIdHex, certJson)
                    }
                    AnonToastController.show(remoteStrings.policyUpdatedToast)
                } else {
                    AnonToastController.show(remoteStrings.offlineSavedToast)
                }
            }.onFailure { err ->
                AnonToastController.show(err.localizedMessage ?: remoteStrings.policyUpdateFailedToast)
                reloadDevices()
            }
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
        appVersion = "AnonGram Android 1.0",
        canManageDevices = canLinkDevices
    )

    // Объединяем серверные активные устройства + локально выданные оффлайн-устройства (до их выхода в сеть)
    val serverActiveIds = devices.map { it.deviceIdHex.lowercase() }.toSet()
    val mergedLocalOffline = locallyIssued
        .filter { it.deviceIdHex.lowercase() !in serverActiveIds && it.deviceIdHex.lowercase() !in pendingRevocations }
        .map { local ->
            DeviceLinkCoordinator.RemoteDeviceItem(
                deviceIdHex = local.deviceIdHex,
                deviceName = local.deviceName,
                role = "linked",
                addedAtSec = local.issuedAtSec,
                revoked = false,
                ed25519VkHex = local.devicePkHex,
                platform = local.platform,
                appVersion = local.appVersion,
                lastSeenAtSec = local.issuedAtSec,
                canManageDevices = local.canManageDevices,
                linkMethod = local.linkMethod,
                isLocallyIssuedOffline = true
            )
        }

    val otherActiveSessions = (devices.filter {
        !it.revoked &&
            it.deviceIdHex.lowercase() !in pendingRevocations &&
            !it.deviceIdHex.equals(currentDevice.deviceIdHex, ignoreCase = true)
    } + mergedLocalOffline)

    val selectedTtlOption = closestTtlOption(sessionTtlSecs)
    val activeSubScreen = if (remoteControlDevice != null) DevicesSubScreen.REMOTE_CONTROL else DevicesSubScreen.MAIN

    AnonGramSubScreenTransitionHost(
        targetState = activeSubScreen,
        depthOf = { if (it == DevicesSubScreen.MAIN) 0 else 1 },
        canGoBack = remoteControlDevice != null,
        onBack = { remoteControlDevice = null }
    ) { screen ->
        if (screen == DevicesSubScreen.REMOTE_CONTROL) {
            val targetDev = remoteControlDevice ?: selectedSessionDetail
            if (targetDev != null) {
                DeviceRemoteControlScreen(
                    device = targetDev,
                    policy = targetDev.policy,
                    canEdit = isMasterDevice,
                    hasPendingOfflineSync = targetDev.deviceIdHex.lowercase() in pendingPolicyIds,
                    onPolicyChange = { newPol -> applyDevicePolicy(targetDev, newPol) },
                    onBack = { remoteControlDevice = null }
                )
            }
        } else {
    Box(modifier = Modifier.fillMaxSize()) {
        SettingsGlassScaffold(
            title = if (isHistorySelectionMode) {
                strings.sessionHistorySelectedCount(selectedHistoryIds.size)
            } else {
                strings.title
            },
            backContentDescription = if (isHistorySelectionMode) {
                strings.sessionHistoryCloseSelectionDesc
            } else {
                strings.back
            },
            leadingIcon = if (isHistorySelectionMode) Icons.Rounded.Close else Icons.AutoMirrored.Filled.ArrowBack,
            onBack = {
                if (isHistorySelectionMode) {
                    selectedHistoryIds = emptySet()
                } else {
                    onBack()
                }
            },
            trailingAction = if (isHistorySelectionMode) {
                { hazeState ->
                    // Иконка мусорки строго в цвете активной темы (scheme.accent), НЕ красная!
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .settingsGlassPill(hazeState = hazeState, shape = CircleShape)
                            .clickable {
                                val count = selectedHistoryIds.size
                                OfflineIssuedDevicesStore.deleteHistoryEntries(context, selectedHistoryIds)
                                selectedHistoryIds = emptySet()
                                AnonToastController.show(strings.sessionHistoryDeletedToast(count))
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Delete,
                            contentDescription = strings.sessionHistoryDeleteContentDesc,
                            tint = scheme.accent,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            } else null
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
                Spacer(modifier = Modifier.height(10.dp))
                OutlinedButton(
                    onClick = {
                        val allowedNow = vault.isMasterDevice() || vault.loadDelegationCert() != null ||
                            localPerms.canManageDevices ||
                            devices.any { it.deviceIdHex.equals(currentDeviceIdHex, true) && it.canManageDevices }
                        if (!allowedNow) {
                            showRestrictedSheet = true
                        } else {
                            showMasterOfflineHostSheet = true
                        }
                    },
                    shape = RoundedCornerShape(24.dp),
                    border = BorderStroke(1.dp, scheme.accent.copy(alpha = 0.45f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(46.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.WifiTethering,
                        contentDescription = null,
                        tint = scheme.accent,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = offlineStrings.shareOfflineButton,
                        color = scheme.accent,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.5.sp
                    )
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

                var currentNowSec by remember(currentDevice.deviceIdHex) {
                    mutableLongStateOf(System.currentTimeMillis() / 1000L)
                }
                LaunchedEffect(currentDevice.deviceIdHex, currentDevice.addedAtSec) {
                    while (true) {
                        currentNowSec = System.currentTimeMillis() / 1000L
                        kotlinx.coroutines.delay(1_000L)
                    }
                }
                val currentStartEpoch = if (currentDevice.addedAtSec > 0L) currentDevice.addedAtSec else currentDevice.lastSeenAtSec
                val currentElapsedSec = if (currentStartEpoch > 0L) (currentNowSec - currentStartEpoch).coerceAtLeast(0L) else 0L

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .clickable { selectedSessionDetail = currentDevice }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(modifier = Modifier.size(44.dp)) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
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
                        if (currentDevice.isMaster) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .size(18.dp)
                                    .clip(CircleShape)
                                    .background(scheme.accent)
                                    .border(1.5.dp, scheme.card, CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.VerifiedUser,
                                    contentDescription = strings.masterDeviceBadge,
                                    tint = scheme.onAccent,
                                    modifier = Modifier.size(11.dp)
                                )
                            }
                        }
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = currentDevice.deviceName,
                                color = scheme.textPrimary,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            if (currentDevice.isMaster) {
                                Row(
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(scheme.accent.copy(alpha = 0.16f))
                                        .border(0.7.dp, scheme.accent.copy(alpha = 0.45f), CircleShape)
                                        .padding(horizontal = 7.dp, vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.VerifiedUser,
                                        contentDescription = null,
                                        tint = scheme.accent,
                                        modifier = Modifier.size(11.dp)
                                    )
                                    Text(
                                        text = strings.masterDeviceBadge,
                                        color = scheme.accent,
                                        fontSize = 10.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                        Text(
                            text = currentDevice.appVersion.ifBlank { "AnonGram Android 1.0" },
                            color = scheme.textPrimary.copy(alpha = 0.85f),
                            fontSize = 13.sp
                        )
                        Text(
                            text = if (currentStartEpoch > 0L) {
                                "${strings.onlineLabel} • ${formatLiveSessionTimer(currentElapsedSec, lang)}"
                            } else {
                                "AnonGram E2EE • ${strings.onlineLabel}"
                            },
                            color = scheme.accent,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }

                if (!isMasterDevice) {
                    Spacer(modifier = Modifier.height(12.dp))
                    HorizontalDivider(color = scheme.divider, thickness = 0.6.dp)
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(20.dp))
                            .clickable {
                                com.anongram.app.features.transfer.MultiDeviceChatSyncManager.triggerForegroundCatchUp(context)
                                com.anongram.app.features.transfer.MultiDeviceChatSyncManager.requestHistoryCatchUpFromMaster(context)
                                AnonToastController.show(strings.syncHistoryFromMasterToast)
                            }
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Refresh,
                            contentDescription = null,
                            tint = scheme.accent,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = strings.syncHistoryFromMasterButton,
                            color = scheme.accent,
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.SemiBold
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
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(16.dp))
                                    .clickable { selectedSessionDetail = session }
                                    .padding(vertical = 8.dp, horizontal = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Box(modifier = Modifier.size(44.dp)) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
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
                                    if (session.isMaster) {
                                        Box(
                                            modifier = Modifier
                                                .align(Alignment.BottomEnd)
                                                .size(18.dp)
                                                .clip(CircleShape)
                                                .background(scheme.accent)
                                                .border(1.5.dp, scheme.card, CircleShape),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.VerifiedUser,
                                                contentDescription = strings.masterDeviceBadge,
                                                tint = scheme.onAccent,
                                                modifier = Modifier.size(11.dp)
                                            )
                                        }
                                    }
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            text = session.deviceName,
                                            color = scheme.textPrimary,
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false)
                                        )
                                        if (session.isMaster) {
                                            Row(
                                                modifier = Modifier
                                                    .clip(CircleShape)
                                                    .background(scheme.accent.copy(alpha = 0.16f))
                                                    .border(0.7.dp, scheme.accent.copy(alpha = 0.45f), CircleShape)
                                                    .padding(horizontal = 7.dp, vertical = 2.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(3.dp)
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Rounded.VerifiedUser,
                                                    contentDescription = null,
                                                    tint = scheme.accent,
                                                    modifier = Modifier.size(11.dp)
                                                )
                                                Text(
                                                    text = strings.masterDeviceBadge,
                                                    color = scheme.accent,
                                                    fontSize = 10.5.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    maxLines = 1
                                                )
                                            }
                                        }
                                    }
                                    val ver = session.appVersion.ifBlank {
                                        "AnonGram ${session.platform.replaceFirstChar { it.uppercase() }}"
                                    }
                                    Text(
                                        text = if (session.isLocallyIssuedOffline) {
                                            strings.detailOfflinePendingBadge
                                        } else {
                                            ver
                                        },
                                        color = if (session.isLocallyIssuedOffline) scheme.accent else scheme.textPrimary.copy(alpha = 0.85f),
                                        fontSize = 13.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "AnonGram E2EE • ${formatSessionTime(session.lastSeenAtSec)}",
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

            Spacer(modifier = Modifier.height(14.dp))

            // 4. Секция «История сеансов» (отозванные + ожидающие оффлайн-отзыва, долгий тап -> выбор)
            SessionHistorySection(
                entries = sessionHistory,
                selectedIds = selectedHistoryIds,
                onToggleSelect = { id ->
                    selectedHistoryIds = if (id in selectedHistoryIds) {
                        selectedHistoryIds - id
                    } else {
                        selectedHistoryIds + id
                    }
                },
                onOpenDetail = { entry -> selectedHistoryDetail = entry }
            )

            Text(
                text = strings.officialAppsFooter,
                color = scheme.textMuted,
                fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
            )

            Spacer(modifier = Modifier.height(6.dp))

            // 5. Блок «Автоматически завершать сеансы» (самый нижний блок раздела) -> открывает барабан на 15 интервалов
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(scheme.card)
                    .border(1.dp, scheme.cardBorder, RoundedCornerShape(22.dp))
                    .clickable(enabled = isMasterDevice) { showAutoTerminateWheel = true }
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

        // Шторка «Подключение устройств ограничено» для не-мастер устройств без права canManageDevices
        AnimatedVisibility(
            visible = showRestrictedSheet,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
            modifier = Modifier.zIndex(40f)
        ) {
            if (showRestrictedSheet) {
                DeviceLinkingRestrictedSheet(
                    onDismiss = { showRestrictedSheet = false }
                )
            }
        }

        // Шторка SHAREit-хоста Master (передача аккаунта без интернета по Wi-Fi Direct / LAN / BLE L2CAP)
        AnimatedVisibility(
            visible = showMasterOfflineHostSheet,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
            modifier = Modifier.zIndex(42f)
        ) {
            if (showMasterOfflineHostSheet) {
                OfflineMasterHostSheet(
                    isMasterDevice = isMasterDevice,
                    onCompleted = {
                        showMasterOfflineHostSheet = false
                        AnonToastController.show(offlineStrings.masterHostSuccessToast)
                        reloadDevices()
                    },
                    onDismiss = { showMasterOfflineHostSheet = false }
                )
            }
        }

        // Компактная шторка деталей активного сеанса (2 базовых тумблера + «Управление устройством →»)
        val activeDetail = selectedSessionDetail
        AnimatedVisibility(
            visible = activeDetail != null,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
            modifier = Modifier.zIndex(35f)
        ) {
            if (activeDetail != null) {
                QrDeviceDetailSheet(
                    device = activeDetail,
                    canManageCapabilities = isMasterDevice,
                    hasPendingOfflineSync = activeDetail.deviceIdHex.lowercase() in pendingPolicyIds,
                    onToggleCanManageDevices = { checked ->
                        applyDevicePolicy(activeDetail, activeDetail.policy.copy(canManageDevices = checked))
                    },
                    onToggleAcceptCalls = { calls ->
                        applyDevicePolicy(activeDetail, activeDetail.policy.copy(acceptCalls = calls))
                    },
                    onOpenRemoteControl = {
                        selectedSessionDetail = null
                        remoteControlDevice = activeDetail
                    },
                    onTerminateSession = { pendingRevokeSingle = activeDetail },
                    onDismiss = { selectedSessionDetail = null }
                )
            }
        }

        // Шторка деталей записи из «Истории сеансов» (анализ начала/конца/длительности)
        val histDetail = selectedHistoryDetail
        AnimatedVisibility(
            visible = histDetail != null,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
            modifier = Modifier.zIndex(36f)
        ) {
            if (histDetail != null) {
                SessionHistoryDetailSheet(
                    entry = histDetail,
                    onDismiss = { selectedHistoryDetail = null }
                )
            }
        }

        // Шторка-барабан таймера автозавершения сеансов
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
                                AnonToastController.show(strings.autoTerminateSavedToast)
                            }
                            .onFailure { err ->
                                AnonToastController.show(err.localizedMessage ?: strings.loadErrorFallback)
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
                                val targets = otherActiveSessions.toList()
                                val res = DeviceLinkCoordinator.revokeOtherDevices(context)
                                isTerminatingOthers = false
                                showTerminateOthersDialog = false
                                res.onSuccess {
                                    targets.forEach { t ->
                                        OfflineIssuedDevicesStore.recordRevokedSession(
                                            context = context,
                                            deviceIdHex = t.deviceIdHex,
                                            deviceName = t.deviceName,
                                            platform = t.platform,
                                            appVersion = t.appVersion,
                                            startedAtSec = t.addedAtSec,
                                            linkMethod = t.linkMethod.ifBlank { "qr" },
                                            addedByDeviceName = strings.masterDeviceLabel
                                        )
                                    }
                                    AnonToastController.show(strings.terminateOtherSuccess)
                                    reloadDevices()
                                }.onFailure { err ->
                                    if (AuthRemoteApi.isNetworkFailure(err)) {
                                        targets.forEach { t ->
                                            OfflineIssuedDevicesStore.enqueueOfflineRevocation(
                                                context = context,
                                                deviceIdHex = t.deviceIdHex,
                                                deviceName = t.deviceName,
                                                platform = t.platform,
                                                appVersion = t.appVersion,
                                                startedAtSec = t.addedAtSec,
                                                linkMethod = t.linkMethod.ifBlank { "qr" },
                                                addedByDeviceName = strings.masterDeviceLabel
                                            )
                                        }
                                        AnonToastController.show(strings.revokeOfflineQueued)
                                    } else {
                                        AnonToastController.show(err.localizedMessage ?: strings.revokeFailed)
                                    }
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

        // Подтверждение завершения одного сеанса (с поддержкой оффлайн-очереди PendingRevocations)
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
                                    OfflineIssuedDevicesStore.recordRevokedSession(
                                        context = context,
                                        deviceIdHex = revokeTarget.deviceIdHex,
                                        deviceName = revokeTarget.deviceName,
                                        platform = revokeTarget.platform,
                                        appVersion = revokeTarget.appVersion,
                                        startedAtSec = revokeTarget.addedAtSec,
                                        linkMethod = revokeTarget.linkMethod.ifBlank { "qr" },
                                        addedByDeviceName = if (revokeTarget.addedByDeviceId.isBlank()) {
                                            strings.masterDeviceLabel
                                        } else {
                                            revokeTarget.addedByDeviceId.take(10)
                                        }
                                    )
                                    selectedSessionDetail = null
                                    AnonToastController.show(strings.revokeSuccess)
                                    reloadDevices()
                                }.onFailure { err ->
                                    if (AuthRemoteApi.isNetworkFailure(err)) {
                                        OfflineIssuedDevicesStore.enqueueOfflineRevocation(
                                            context = context,
                                            deviceIdHex = revokeTarget.deviceIdHex,
                                            deviceName = revokeTarget.deviceName,
                                            platform = revokeTarget.platform,
                                            appVersion = revokeTarget.appVersion,
                                            startedAtSec = revokeTarget.addedAtSec,
                                            linkMethod = revokeTarget.linkMethod.ifBlank { "qr" },
                                            addedByDeviceName = strings.masterDeviceLabel
                                        )
                                        selectedSessionDetail = null
                                        AnonToastController.show(strings.revokeOfflineQueued)
                                    } else {
                                        AnonToastController.show(err.localizedMessage ?: strings.revokeFailed)
                                    }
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

private fun formatLiveSessionTimer(
    durationSec: Long,
    lang: com.anongram.app.core.i18n.AppLanguage
): String {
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
