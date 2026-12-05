package com.anongram.app.features.nearby.ui

import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bluetooth
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.anongram.app.core.i18n.AppLanguage
import com.anongram.app.core.i18n.LanguageSettingsStore
import com.anongram.app.core.permissions.PermissionUtils
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.safeNavigationBarPadding
import com.anongram.app.core.ui.safeStatusBarPadding
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import com.anongram.app.features.nearby.data.BleNearbyTransport
import com.anongram.app.features.nearby.data.WifiLanNearbyTransport
import com.anongram.app.features.nearby.domain.NearbyContactPacket
import com.anongram.app.features.nearby.domain.NearbyDiscoveredPeer
import com.anongram.app.features.nearby.domain.NearbyTransportKind
import com.anongram.app.features.nearby.domain.PendingNearbyVerification
import com.anongram.app.features.nearby.i18n.NearbyI18n
import com.anongram.app.features.profile.avatar.AnonPeerAvatarContent
import com.anongram.app.features.profile.avatar.ProfileAvatar
import com.anongram.app.features.profile.avatar.ProfileAvatarStore
import com.anongram.app.features.profile.avatar.ProfileAvatarView
import com.anongram.app.features.qr.domain.QrScanPayload
import com.anongram.app.features.qr.domain.ResolvedQrTarget
import com.anongram.app.features.qr.domain.UniversalQrRouter
import com.anongram.app.features.qr.domain.VerifiedContactProfile
import com.anongram.app.features.settings.privacy.data.PrivacyAudience
import com.anongram.app.features.settings.privacy.data.PrivacyPolicyStore
import com.anongram.app.features.settings.privacy.data.PrivacyRuleKey
import com.anongram.app.features.settings.qr.ui.QrCameraScannerScreen
import com.anongram.app.features.settings.qr.ui.components.QrCodeCard
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Полноэкранный шейдерный радар Bluetooth / Wi-Fi («Двойная Волна» без жёстких границ):
 * - Построен на GLSL `NearbyRadarShaderView` в цветах активной темы (`LocalAnonGramScheme.current`);
 * - В центре — ваш реальный аватар или монограмма (с соблюдением локальных настроек приватности);
 * - Вокруг — обнаруженные пользователи поблизости (с их реальной аватаркой, именем / @handle или «Анон»);
 * - Встроены быстрые кнопки фолбэка на оффлайн QR-сканер и свой оффлайн-QR.
 */
@Composable
fun NearbyExchangePanel(
    onContactConfirmed: (VerifiedContactProfile) -> Unit,
    onClose: (() -> Unit)? = null,
    onOpenQrScanner: (() -> Unit)? = null,
    onOpenMyQr: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scheme = LocalAnonGramScheme.current
    val strings = NearbyI18n.current
    val appLang by LanguageSettingsStore.language.collectAsState()
    val isRu = appLang == AppLanguage.RU
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    val density = LocalDensity.current
    var permRequestedCount by remember { mutableIntStateOf(0) }
    var hasLocalPerms by remember { mutableStateOf(PermissionUtils.hasNearbyBluetoothPermissions(context)) }
    val nearbyPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        permRequestedCount++
        hasLocalPerms = PermissionUtils.hasNearbyBluetoothPermissions(context)
    }

    val privacyState by PrivacyPolicyStore.state.collectAsState()
    val ownAvatar by ProfileAvatarStore.avatar.collectAsState()
    val sessionNonce = remember { NearbyContactPacket.randomNonce() }
    val vault = remember { KeystoreVault(context) }
    val identity = remember { vault.loadIdentity() }

    val hideOwnPhoto = privacyState.ruleOf(PrivacyRuleKey.PROFILE_PHOTOS).audience == PrivacyAudience.NOBODY
    val hideOwnBio = privacyState.ruleOf(PrivacyRuleKey.BIO).audience == PrivacyAudience.NOBODY

    val localPacket = remember(privacyState, ownAvatar, sessionNonce) {
        NearbyContactPacket.buildLocal(
            context = context,
            sessionNonce = sessionNonce,
            respectPrivacy = true
        )
    }

    var isScanningActive by remember { mutableStateOf(true) }
    var isConnecting by remember { mutableStateOf(false) }
    var isBtQrConnecting by remember { mutableStateOf(false) }
    var showBtQrSheet by remember { mutableStateOf(false) }
    var showBtQrScanner by remember { mutableStateOf(false) }
    var burstCount by remember { mutableIntStateOf(0) }
    var selectedPeerId by remember { mutableStateOf<String?>(null) }
    var pendingVerification by remember { mutableStateOf<PendingNearbyVerification?>(null) }
    var allowWifiOnlyBypass by remember { mutableStateOf(false) }

    val wifiTransport = remember {
        WifiLanNearbyTransport(
            context = context,
            initialLocalPacket = localPacket,
            onIncomingPacket = { peer, remote ->
                val sas = NearbyContactPacket.computeSasCode(
                    localNonce = localPacket.sessionNonce,
                    localPkHex = localPacket.pkHex,
                    remoteNonce = remote.sessionNonce,
                    remotePkHex = remote.pkHex
                )
                pendingVerification = PendingNearbyVerification(peer, remote, sas)
            }
        )
    }

    val bleTransport = remember {
        BleNearbyTransport(
            context = context,
            initialLocalPacket = localPacket,
            onIncomingPacket = { peer, remote ->
                val sas = NearbyContactPacket.computeSasCode(
                    localNonce = localPacket.sessionNonce,
                    localPkHex = localPacket.pkHex,
                    remoteNonce = remote.sessionNonce,
                    remotePkHex = remote.pkHex
                )
                pendingVerification = PendingNearbyVerification(peer, remote, sas)
            }
        )
    }

    LaunchedEffect(localPacket) {
        wifiTransport.updateLocalPacket(localPacket)
        bleTransport.updateLocalPacket(localPacket)
    }

    val wifiPeers by wifiTransport.peers.collectAsState()
    val blePeers by bleTransport.peers.collectAsState()
    val isBtEnabled by bleTransport.isBluetoothEnabled.collectAsState()
    val needsPermGate = !hasLocalPerms || (!isBtEnabled && !allowWifiOnlyBypass)

    DisposableEffect(lifecycleOwner, isScanningActive, needsPermGate) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasLocalPerms = PermissionUtils.hasNearbyBluetoothPermissions(context)
                bleTransport.refreshAdapterState()
                if (hasLocalPerms && isScanningActive && (!needsPermGate || isBtEnabled)) {
                    bleTransport.start()
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Непрерывный активный поиск (без 180-секундного таймера) после выдачи локальных прав
    LaunchedEffect(isScanningActive, hasLocalPerms, isBtEnabled, needsPermGate) {
        if (isScanningActive && !needsPermGate) {
            wifiTransport.start()
            if (hasLocalPerms && isBtEnabled) bleTransport.start()
        } else {
            wifiTransport.stop()
            bleTransport.stop()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            wifiTransport.stop()
            bleTransport.stop()
        }
    }

    // Дедупликация пиров BLE + Wi-Fi NSD по эфемерному beaconCode с сохранением превью аватара/имени
    val mergedPeers = remember(blePeers, wifiPeers) {
        val byBeacon = LinkedHashMap<String, NearbyDiscoveredPeer>()
        (blePeers + wifiPeers).forEach { candidate ->
            val key = candidate.beaconCode.uppercase().ifBlank { candidate.id }
            val existing = byBeacon[key]
            if (existing == null) {
                byBeacon[key] = candidate
            } else {
                // Объединяем превью и предпочтение отдаём Wi-Fi TCP если оба канала активны, либо BLE с более свежим превью
                val bestPreviewName = candidate.previewName ?: existing.previewName
                val bestPreviewHandle = candidate.previewHandle ?: existing.previewHandle
                val bestPreviewAv = candidate.previewAvatarSpec ?: existing.previewAvatarSpec
                val bestPreviewBio = candidate.previewBio ?: existing.previewBio
                val bestPreviewPk = candidate.previewPkHex ?: existing.previewPkHex
                val chosen = if (candidate.transport == NearbyTransportKind.WIFI) candidate else existing
                byBeacon[key] = chosen.copy(
                    signalDbm = existing.signalDbm ?: candidate.signalDbm,
                    previewName = bestPreviewName,
                    previewHandle = bestPreviewHandle,
                    previewAvatarSpec = bestPreviewAv,
                    previewBio = bestPreviewBio,
                    previewPkHex = bestPreviewPk
                )
            }
        }
        byBeacon.values.toList()
    }

    LaunchedEffect(mergedPeers) {
        if (selectedPeerId != null && mergedPeers.none { it.id == selectedPeerId }) {
            selectedPeerId = mergedPeers.firstOrNull()?.id
        } else if (selectedPeerId == null && mergedPeers.isNotEmpty()) {
            selectedPeerId = mergedPeers.first().id
        }
    }

    val selectedPeer = mergedPeers.firstOrNull { it.id == selectedPeerId }
    // Авто-направление волны: поиск -> ОТ центра, обнаружен пир или обмен -> К центру
    val waveDirection = if (mergedPeers.isNotEmpty() || isConnecting) {
        NearbyWaveDirection.INCOMING
    } else {
        NearbyWaveDirection.OUTGOING
    }

    fun triggerExchange(peer: NearbyDiscoveredPeer) {
        if (isConnecting) return
        isConnecting = true
        burstCount++
        scope.launch {
            val primaryRes = if (peer.transport == NearbyTransportKind.BLUETOOTH) {
                bleTransport.connectAndExchange(peer)
            } else {
                wifiTransport.connectAndExchange(peer)
            }
            val res = if (primaryRes.isFailure) {
                val altPeer = if (peer.transport == NearbyTransportKind.WIFI) {
                    blePeers.firstOrNull { it.beaconCode.equals(peer.beaconCode, ignoreCase = true) }
                } else {
                    wifiPeers.firstOrNull { it.beaconCode.equals(peer.beaconCode, ignoreCase = true) }
                }
                if (altPeer != null) {
                    if (altPeer.transport == NearbyTransportKind.BLUETOOTH) {
                        bleTransport.connectAndExchange(altPeer)
                    } else {
                        wifiTransport.connectAndExchange(altPeer)
                    }
                } else {
                    primaryRes
                }
            } else {
                primaryRes
            }
            isConnecting = false
            res.onSuccess { remote ->
                val sas = NearbyContactPacket.computeSasCode(
                    localNonce = localPacket.sessionNonce,
                    localPkHex = localPacket.pkHex,
                    remoteNonce = remote.sessionNonce,
                    remotePkHex = remote.pkHex
                )
                pendingVerification = PendingNearbyVerification(peer, remote, sas)
            }.onFailure { err ->
                Toast.makeText(context, err.localizedMessage ?: "Connection failed", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun handleBtQrScanned(rawQr: String) {
        showBtQrScanner = false
        if (isBtQrConnecting) return
        scope.launch {
            val parsed = UniversalQrRouter.parse(rawQr)
            if (parsed is QrScanPayload.NearbyBtOffer) {
                val canTryBt = PermissionUtils.hasNearbyBluetoothPermissions(context) &&
                    bleTransport.isBluetoothEnabled.value
                if (canTryBt) {
                    isBtQrConnecting = true
                    val btRes = bleTransport.connectByBeaconOrMac(
                        beaconCode = parsed.beaconCode,
                        btMac = parsed.btMac.takeIf { it.isNotBlank() }
                    )
                    isBtQrConnecting = false
                    val remotePacket = btRes.getOrNull()
                    if (remotePacket != null) {
                        val btPeer = NearbyDiscoveredPeer(
                            id = "ble_qr_${parsed.beaconCode}",
                            beaconCode = parsed.beaconCode,
                            label = remotePacket.displayName.ifBlank { "Bluetooth • ${parsed.beaconCode}" },
                            transport = NearbyTransportKind.BLUETOOTH,
                            bleAddress = parsed.btMac.takeIf { it.isNotBlank() },
                            previewName = remotePacket.displayName.takeIf { it.isNotBlank() },
                            previewHandle = remotePacket.handle,
                            previewAvatarSpec = remotePacket.avatarSpec,
                            previewBio = remotePacket.bio,
                            previewPkHex = remotePacket.pkHex
                        )
                        val sas = NearbyContactPacket.computeSasCode(
                            localNonce = localPacket.sessionNonce,
                            localPkHex = localPacket.pkHex,
                            remoteNonce = remotePacket.sessionNonce,
                            remotePkHex = remotePacket.pkHex
                        )
                        pendingVerification = PendingNearbyVerification(btPeer, remotePacket, sas)
                        return@launch
                    }
                }
                Toast.makeText(context, strings.btQrFallbackOfflineNotice, Toast.LENGTH_SHORT).show()
            }

            when (val resolved = UniversalQrRouter.verifyAndResolve(context, rawQr)) {
                is ResolvedQrTarget.ContactProfile -> onContactConfirmed(resolved.profile)
                is ResolvedQrTarget.Error -> Toast.makeText(context, resolved.message, Toast.LENGTH_LONG).show()
                else -> Unit
            }
        }
    }

    val myRawName = identity?.nickname?.trim()?.takeIf {
        it.isNotBlank() && !it.equals("Anonymous", true) && !it.equals("null", true)
    } ?: identity?.handle?.removePrefix("@")?.trim()?.takeIf { it.isNotBlank() }
        ?: strings.anonLabel
    val myMonogram = remember(myRawName) {
        myRawName.split(" ")
            .filter { it.isNotBlank() }
            .take(2)
            .joinToString("") { it.first().uppercaseChar().toString() }
            .ifBlank { if (isRu) "Я" else "ME" }
    }

    val centerFractionY = 0.42f

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(scheme.background)
    ) {
        val screenW = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val screenH = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val minDim = minOf(screenW, screenH)
        val centerPxX = screenW * 0.5f
        val centerPxY = screenH * centerFractionY

        // Вычисляем координаты узлов на радаре вокруг центра
        val peerLayouts = remember(mergedPeers, screenW, screenH) {
            mergedPeers.mapIndexed { idx, peer ->
                val baseAngle = ((abs(peer.beaconCode.hashCode()) % 360) * PI / 180.0) + idx * 0.72
                val rssiNorm = when (val rssi = peer.signalDbm) {
                    null -> 0.28f + (idx % 3) * 0.05f
                    else -> ((abs(rssi).coerceIn(42, 92) - 42) / 50f) * 0.20f + 0.21f
                }
                val radiusPx = minDim * rssiNorm
                val px = (centerPxX + cos(baseAngle).toFloat() * radiusPx)
                    .coerceIn(screenW * 0.14f, screenW * 0.86f)
                val py = (centerPxY + sin(baseAngle).toFloat() * radiusPx * 0.85f)
                    .coerceIn(screenH * 0.18f, screenH * 0.64f)
                Triple(peer, Offset(px, py), Offset(px / screenW, py / screenH))
            }
        }
        val selectedNormalizedOffset = peerLayouts
            .firstOrNull { it.first.id == selectedPeerId }
            ?.third

        // 1. Полноэкранный безрамочный GLSL-шейдер (Orb-волны в палитре активной темы)
        NearbyRadarShaderView(
            centerFractionY = centerFractionY,
            selectedPeerGlOffset = selectedNormalizedOffset,
            waveDirection = waveDirection,
            isScanning = isScanningActive,
            burstTriggerCount = burstCount,
            modifier = Modifier.fillMaxSize()
        )

        // 2. Узел пользователя строго по центру волны (аватар или монограмма + соблюдение приватности)
        val myNodeSizeDp = 82.dp
        val myNodeHalfPx = with(density) { (myNodeSizeDp / 2).toPx() }
        Box(
            modifier = Modifier
                .offset {
                    IntOffset(
                        (centerPxX - myNodeHalfPx).roundToInt(),
                        (centerPxY - myNodeHalfPx).roundToInt()
                    )
                }
                .size(myNodeSizeDp)
                .shadow(18.dp, CircleShape)
                .clip(CircleShape)
                .background(
                    Brush.linearGradient(listOf(scheme.accent, scheme.accent.copy(alpha = 0.72f)))
                )
                .border(2.dp, scheme.onAccent.copy(alpha = 0.85f), CircleShape)
                .clickable {
                    isScanningActive = !isScanningActive
                },
            contentAlignment = Alignment.Center
        ) {
            if (!hideOwnPhoto && ownAvatar !is ProfileAvatar.None) {
                ProfileAvatarView(
                    avatar = ownAvatar,
                    displayName = myRawName,
                    monogramFontSize = 26.sp,
                    emojiFontSize = 36.sp,
                    playVideo = false,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Text(
                    text = myMonogram,
                    color = scheme.onAccent,
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Black
                )
            }
        }

        val myLabelTopPx = centerPxY + myNodeHalfPx + with(density) { 8.dp.toPx() }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .offset { IntOffset(0, myLabelTopPx.roundToInt()) },
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(scheme.card.copy(alpha = 0.76f))
                    .border(0.8.dp, scheme.islandBorder, RoundedCornerShape(999.dp))
                    .padding(horizontal = 11.dp, vertical = 4.dp)
            ) {
                Text(
                    text = if (isScanningActive && !needsPermGate) strings.youVisibleLabel else strings.youHiddenLabel,
                    color = scheme.textPrimary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
            }
        }

        // 3. Обнаруженные пользователи вокруг центра (реальная аватарка или монограмма + имя или «Анон»)
        val peerAvatarSizeDp = 52.dp
        val peerNodeHalfPx = with(density) { (peerAvatarSizeDp / 2).toPx() }
        peerLayouts.forEach { (peer, posPx, _) ->
            val isSelected = peer.id == selectedPeerId
            val displayName = peer.effectiveDisplayName(isRu)
            val distLabel = estimateDistanceLabel(peer, isRu)
            Column(
                modifier = Modifier
                    .offset {
                        IntOffset(
                            (posPx.x - peerNodeHalfPx * 1.45f).roundToInt(),
                            (posPx.y - peerNodeHalfPx).roundToInt()
                        )
                    }
                    .width(peerAvatarSizeDp * 2.9f)
                    .clickable {
                        if (isSelected) {
                            triggerExchange(peer)
                        } else {
                            selectedPeerId = peer.id
                            burstCount++
                        }
                    },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(peerAvatarSizeDp)
                        .shadow(if (isSelected) 16.dp else 8.dp, CircleShape)
                        .clip(CircleShape)
                        .background(scheme.surface)
                        .border(
                            width = if (isSelected) 2.2.dp else 1.4.dp,
                            color = if (isSelected) scheme.accent else scheme.islandBorder,
                            shape = CircleShape
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    val peerAv = peer.previewAvatarSpec
                    if (!peerAv.isNullOrBlank()) {
                        AnonPeerAvatarContent(
                            title = displayName,
                            avatarUri = peerAv,
                            monogram = displayName.take(1).uppercase(),
                            monogramFontSize = 17.sp,
                            emojiFontSize = 24.sp,
                            textColor = scheme.textPrimary,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Text(
                            text = displayName.take(1).uppercase().ifBlank { if (isRu) "А" else "A" },
                            color = scheme.textPrimary,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(scheme.card.copy(alpha = 0.84f))
                        .border(
                            width = 0.8.dp,
                            color = if (isSelected) scheme.accent.copy(alpha = 0.7f) else scheme.islandBorder,
                            shape = RoundedCornerShape(999.dp)
                        )
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = "$displayName • $distLabel",
                        color = scheme.textPrimary,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        // 4. Верхняя парящая шапка (прозрачная кнопка X слева + статус локального радара справа)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .safeStatusBarPadding()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(Color.Transparent)
                    .border(0.9.dp, scheme.islandBorder.copy(alpha = 0.65f), CircleShape)
                    .clickable(enabled = onClose != null) { onClose?.invoke() },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = if (isRu) "Закрыть" else "Close",
                    tint = scheme.textPrimary,
                    modifier = Modifier.size(20.dp)
                )
            }

            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(
                        if (isScanningActive && !needsPermGate) scheme.accent.copy(alpha = 0.16f)
                        else scheme.card.copy(alpha = 0.52f)
                    )
                    .border(
                        0.8.dp,
                        if (isScanningActive && !needsPermGate) scheme.accent.copy(alpha = 0.50f) else scheme.islandBorder,
                        RoundedCornerShape(999.dp)
                    )
                    .clickable(enabled = !needsPermGate) {
                        isScanningActive = !isScanningActive
                    }
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Text(
                    text = if (isScanningActive && !needsPermGate) strings.bleStatusScanning else strings.bleStatusPaused,
                    color = if (isScanningActive && !needsPermGate) scheme.accent else scheme.textSecondary,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
            }
        }

        // 5. Минималистичная нижняя карточка обмена (без ручного переключателя волн и лишнего текста)
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .safeNavigationBarPadding()
                .padding(horizontal = 14.dp, vertical = 12.dp)
                .clip(RoundedCornerShape(26.dp))
                .background(scheme.card.copy(alpha = 0.84f))
                .border(0.8.dp, scheme.islandBorder, RoundedCornerShape(26.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (isBtQrConnecting) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = scheme.accent
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = strings.btQrConnectingStatus,
                        color = scheme.accent,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            // Выбранный собеседник или статус поиска + Bluetooth-QR фолбэк
            if (selectedPeer != null) {
                val selName = selectedPeer.effectiveDisplayName(isRu)
                val selDist = estimateDistanceLabel(selectedPeer, isRu)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(scheme.surface)
                            .border(1.dp, scheme.accent.copy(alpha = 0.55f), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        val av = selectedPeer.previewAvatarSpec
                        if (!av.isNullOrBlank()) {
                            AnonPeerAvatarContent(
                                title = selName,
                                avatarUri = av,
                                monogram = selName.take(1).uppercase(),
                                monogramFontSize = 15.sp,
                                emojiFontSize = 21.sp,
                                textColor = scheme.textPrimary,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            Text(
                                text = selName.take(1).uppercase().ifBlank { if (isRu) "А" else "A" },
                                color = scheme.textPrimary,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = selName,
                            color = scheme.textPrimary,
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = listOfNotNull(
                                selectedPeer.previewHandle?.takeIf { it.isNotBlank() },
                                selDist,
                                strings.peerReadyToAdd
                            ).joinToString(" • "),
                            color = scheme.textSecondary,
                            fontSize = 11.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = { triggerExchange(selectedPeer) },
                        enabled = !isConnecting,
                        shape = RoundedCornerShape(22.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = scheme.accent,
                            contentColor = scheme.onAccent
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .height(42.dp)
                    ) {
                        if (isConnecting) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = scheme.onAccent
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(strings.connectingPeer, fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                        } else {
                            Text(strings.connectAndAddButton, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                    OutlinedButton(
                        onClick = { showBtQrSheet = true },
                        shape = RoundedCornerShape(22.dp),
                        border = BorderStroke(0.9.dp, scheme.islandBorder),
                        modifier = Modifier.height(42.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.QrCode2,
                            contentDescription = strings.btQrButton,
                            tint = scheme.textPrimary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            } else {
                Text(
                    text = if (mergedPeers.isEmpty()) strings.activeRadarStatusSearching else strings.activeRadarStatusReceiving,
                    color = scheme.textSecondary,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { showBtQrSheet = true },
                        shape = RoundedCornerShape(22.dp),
                        border = BorderStroke(0.9.dp, scheme.islandBorder),
                        modifier = Modifier
                            .weight(1f)
                            .height(42.dp)
                    ) {
                        Icon(Icons.Outlined.QrCode2, contentDescription = null, tint = scheme.textPrimary, modifier = Modifier.size(17.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(strings.btQrButton, color = scheme.textPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    }
                    Button(
                        onClick = { showBtQrScanner = true },
                        shape = RoundedCornerShape(22.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = scheme.accent,
                            contentColor = scheme.onAccent
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .height(42.dp)
                    ) {
                        Icon(Icons.Outlined.QrCodeScanner, contentDescription = null, modifier = Modifier.size(17.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(strings.btQrScanButton, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                    }
                }
            }

            // Плашка локального соблюдения конфиденциальности (фото / биография)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = Icons.Outlined.Lock,
                    contentDescription = null,
                    tint = scheme.textMuted,
                    modifier = Modifier.size(12.dp)
                )
                Spacer(modifier = Modifier.width(5.dp))
                Text(
                    text = if (hideOwnPhoto || hideOwnBio) strings.privacyLocalBadgeHidden else strings.privacyLocalBadgeVisible,
                    color = scheme.textMuted,
                    fontSize = 10.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        // 5.5 Пре-входной нижний запрос локальных разрешений Wi-Fi / Bluetooth до старта радара
        AnimatedVisibility(
            visible = needsPermGate,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(scheme.background.copy(alpha = 0.56f))
                    .clickable(enabled = false) {},
                contentAlignment = Alignment.BottomCenter
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .safeNavigationBarPadding()
                        .padding(horizontal = 14.dp, vertical = 14.dp)
                        .clip(RoundedCornerShape(26.dp))
                        .background(scheme.card)
                        .border(1.dp, scheme.islandBorder, RoundedCornerShape(26.dp))
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(scheme.accent.copy(alpha = 0.16f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (!hasLocalPerms) Icons.Outlined.Wifi else Icons.Outlined.Bluetooth,
                                contentDescription = null,
                                tint = scheme.accent,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Text(
                            text = strings.permGateTitle,
                            color = scheme.textPrimary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Text(
                        text = strings.permGateSubtitle,
                        color = scheme.textSecondary,
                        fontSize = 12.5.sp,
                        lineHeight = 18.sp
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                if (hasLocalPerms && !isBtEnabled) {
                                    allowWifiOnlyBypass = true
                                } else {
                                    onClose?.invoke()
                                }
                            },
                            shape = RoundedCornerShape(22.dp),
                            border = BorderStroke(0.9.dp, scheme.islandBorder),
                            modifier = Modifier
                                .weight(0.42f)
                                .height(46.dp)
                        ) {
                            Text(
                                text = if (hasLocalPerms && !isBtEnabled) strings.filterWifi else strings.permGateNotNowButton,
                                color = scheme.textPrimary,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1
                            )
                        }
                        Button(
                            onClick = {
                                if (!hasLocalPerms) {
                                    if (permRequestedCount >= 2 && !PermissionUtils.hasNearbyBluetoothPermissions(context)) {
                                        PermissionUtils.openAppSettings(context)
                                    } else {
                                        nearbyPermLauncher.launch(PermissionUtils.getNearbyBluetoothPermissions())
                                    }
                                } else if (!isBtEnabled) {
                                    runCatching {
                                        context.startActivity(
                                            Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        )
                                    }
                                }
                            },
                            shape = RoundedCornerShape(22.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = scheme.accent,
                                contentColor = scheme.onAccent
                            ),
                            modifier = Modifier
                                .weight(0.58f)
                                .height(46.dp)
                        ) {
                            Text(
                                text = if (!hasLocalPerms) strings.permGateAllowButton else strings.permGateEnableBtButton,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }

        // 5.6 Оффлайн Bluetooth-Connect QR модалка внутри экрана «Рядом»
        if (showBtQrSheet) {
            var rotSlot by remember { mutableLongStateOf(System.currentTimeMillis() / 10_000L) }
            LaunchedEffect(Unit) {
                while (isActive) {
                    delay(1_000L)
                    val next = System.currentTimeMillis() / 10_000L
                    if (next != rotSlot) rotSlot = next
                }
            }
            val seedHex = remember { vault.loadDeviceSeedHex() }
            val btQrPayload = remember(rotSlot, localPacket, identity, wifiPeers, blePeers) {
                UniversalQrRouter.buildNearbyBtQrPayload(
                    publicKeyHex = localPacket.pkHex,
                    beaconCode = bleTransport.currentBeaconCode(),
                    btMacHint = bleTransport.getLocalBtMacHint(),
                    wifiIp4 = wifiTransport.getLocalIpv4(),
                    wifiPort = wifiTransport.getLocalTcpPort(),
                    handle = localPacket.handle,
                    slot10s = rotSlot,
                    avatarSpec = localPacket.avatarSpec,
                    displayName = localPacket.displayName,
                    masterVkHex = identity?.masterVkHex,
                    bio = localPacket.bio,
                    offlineSignSeedHex = seedHex,
                    respectLocalPrivacy = true
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(scheme.background.copy(alpha = 0.78f))
                    .clickable { showBtQrSheet = false }
                    .padding(horizontal = 20.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(26.dp))
                        .background(scheme.card)
                        .border(1.dp, scheme.islandBorder, RoundedCornerShape(26.dp))
                        .clickable(enabled = false) {}
                        .padding(18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = strings.btQrSheetTitle,
                            color = scheme.textPrimary,
                            fontSize = 15.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(scheme.surface)
                                .clickable { showBtQrSheet = false },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = null,
                                tint = scheme.textPrimary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    Text(
                        text = strings.btQrSheetSubtitle,
                        color = scheme.textSecondary,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        textAlign = TextAlign.Center
                    )
                    QrCodeCard(
                        handleText = identity?.handle.orEmpty(),
                        qrPayload = btQrPayload,
                        publicKeyHex = localPacket.pkHex
                    )
                    OutlinedButton(
                        onClick = {
                            showBtQrSheet = false
                            showBtQrScanner = true
                        },
                        shape = RoundedCornerShape(22.dp),
                        border = BorderStroke(0.9.dp, scheme.accent.copy(alpha = 0.6f)),
                        modifier = Modifier.fillMaxWidth().height(44.dp)
                    ) {
                        Icon(Icons.Outlined.QrCodeScanner, contentDescription = null, tint = scheme.accent, modifier = Modifier.size(17.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(strings.btQrScanButton, color = scheme.accent, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        // 5.7 Встроенный BT-QR сканер (сначала BT коннект, при отказе — обычный оффлайн контакт)
        if (showBtQrScanner) {
            QrCameraScannerScreen(
                onBack = { showBtQrScanner = false },
                isScanningPaused = isBtQrConnecting || pendingVerification != null,
                showGalleryButton = true,
                onQrDetected = ::handleBtQrScanned
            )
        }

        // 6. Модальное окно взаимного подтверждения 4-значного SAS-кода поверх радара
        val pending = pendingVerification
        if (pending != null) {
            val remoteProfile = remember(pending, isRu) { pending.remotePacket.toVerifiedProfile(isRu) }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(scheme.background.copy(alpha = 0.72f))
                    .clickable(enabled = false) {}
                    .padding(horizontal = 20.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(26.dp))
                        .background(scheme.card)
                        .border(1.2.dp, scheme.accent.copy(alpha = 0.55f), RoundedCornerShape(26.dp))
                        .padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(64.dp)
                            .clip(CircleShape)
                            .background(scheme.surface)
                            .border(1.4.dp, scheme.accent, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        if (!remoteProfile.avatarUri.isNullOrBlank()) {
                            AnonPeerAvatarContent(
                                title = remoteProfile.displayName,
                                avatarUri = remoteProfile.avatarUri,
                                monogram = remoteProfile.displayName.take(1).uppercase(),
                                monogramFontSize = 20.sp,
                                emojiFontSize = 28.sp,
                                textColor = scheme.textPrimary,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.VerifiedUser,
                                contentDescription = null,
                                tint = scheme.accent,
                                modifier = Modifier.size(32.dp)
                            )
                        }
                    }
                    Text(
                        text = strings.sasTitle,
                        color = scheme.textPrimary,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center
                    )
                    Text(
                        text = strings.sasSubtitle,
                        color = scheme.textSecondary,
                        fontSize = 12.5.sp,
                        textAlign = TextAlign.Center
                    )
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(18.dp))
                            .background(scheme.accent.copy(alpha = 0.14f))
                            .border(1.dp, scheme.accent, RoundedCornerShape(18.dp))
                            .padding(horizontal = 26.dp, vertical = 12.dp)
                    ) {
                        Text(
                            text = pending.sasCode,
                            color = scheme.accent,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 30.sp,
                            fontWeight = FontWeight.Black,
                            letterSpacing = 6.sp
                        )
                    }
                    Text(
                        text = listOfNotNull(
                            remoteProfile.displayName,
                            remoteProfile.handle,
                            UniversalQrRouter.formatShortFingerprint(pending.remotePacket.pkHex)
                        ).joinToString(" • "),
                        color = scheme.textSecondary,
                        fontSize = 12.sp,
                        textAlign = TextAlign.Center
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedButton(
                            onClick = { pendingVerification = null },
                            shape = RoundedCornerShape(22.dp),
                            border = BorderStroke(1.dp, scheme.islandBorder),
                            modifier = Modifier
                                .weight(0.42f)
                                .height(46.dp)
                        ) {
                            Text(strings.sasRejectBtn, color = scheme.textPrimary, fontWeight = FontWeight.Medium)
                        }
                        Button(
                            onClick = {
                                val confirmed = pending.remotePacket.toVerifiedProfile(isRu)
                                pendingVerification = null
                                onContactConfirmed(confirmed)
                            },
                            shape = RoundedCornerShape(22.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = scheme.accent,
                                contentColor = scheme.onAccent
                            ),
                            modifier = Modifier
                                .weight(0.58f)
                                .height(46.dp)
                        ) {
                            Text(strings.sasConfirmBtn, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
}

private fun estimateDistanceLabel(peer: NearbyDiscoveredPeer, isRu: Boolean): String {
    if (peer.transport == NearbyTransportKind.WIFI && peer.signalDbm == null) {
        return "Wi-Fi"
    }
    val rssi = peer.signalDbm ?: return if (isRu) "рядом" else "nearby"
    val meters = 10.0.pow((-55.0 - rssi) / 22.0).coerceIn(0.4, 25.0)
    return if (isRu) "~%.1f м".format(meters) else "~%.1f m".format(meters)
}
