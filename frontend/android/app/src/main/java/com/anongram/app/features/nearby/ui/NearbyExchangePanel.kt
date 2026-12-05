package com.anongram.app.features.nearby.ui

import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.widget.Toast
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
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Bluetooth
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.outlined.QrCodeScanner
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
import com.anongram.app.core.permissions.AppPermissionDomain
import com.anongram.app.core.permissions.PermissionUtils
import com.anongram.app.core.permissions.rememberPermissionGateController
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
import com.anongram.app.features.qr.domain.UniversalQrRouter
import com.anongram.app.features.qr.domain.VerifiedContactProfile
import com.anongram.app.features.settings.privacy.data.PrivacyAudience
import com.anongram.app.features.settings.privacy.data.PrivacyPolicyStore
import com.anongram.app.features.settings.privacy.data.PrivacyRuleKey
import kotlinx.coroutines.delay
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
    val gate = rememberPermissionGateController()
    val lifecycleOwner = LocalLifecycleOwner.current
    val density = LocalDensity.current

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
    var waveDirection by remember { mutableStateOf(NearbyWaveDirection.OUTGOING) }
    var secondsLeft by remember { mutableIntStateOf(180) }
    var isConnecting by remember { mutableStateOf(false) }
    var burstCount by remember { mutableIntStateOf(0) }
    var selectedPeerId by remember { mutableStateOf<String?>(null) }
    var pendingVerification by remember { mutableStateOf<PendingNearbyVerification?>(null) }
    var hasBlePerm by remember { mutableStateOf(PermissionUtils.hasNearbyBluetoothPermissions(context)) }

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

    // Автозапрос разрешения Bluetooth при открытии экрана (чтобы оба телефона дали доступ)
    LaunchedEffect(Unit) {
        if (!hasBlePerm) {
            gate.require(AppPermissionDomain.NEARBY_BLUETOOTH) {
                hasBlePerm = true
                if (isScanningActive) bleTransport.start()
            }
        }
    }

    DisposableEffect(lifecycleOwner, isScanningActive) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasBlePerm = PermissionUtils.hasNearbyBluetoothPermissions(context)
                bleTransport.refreshAdapterState()
                if (hasBlePerm && isScanningActive) {
                    bleTransport.start()
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(isScanningActive, hasBlePerm) {
        if (isScanningActive) {
            wifiTransport.start()
            if (hasBlePerm) bleTransport.start()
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

    LaunchedEffect(isScanningActive) {
        while (isScanningActive && secondsLeft > 0) {
            delay(1_000L)
            secondsLeft--
        }
        if (secondsLeft <= 0) {
            isScanningActive = false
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

    fun triggerExchange(peer: NearbyDiscoveredPeer) {
        if (isConnecting) return
        isConnecting = true
        burstCount++
        scope.launch {
            val res = if (peer.transport == NearbyTransportKind.BLUETOOTH) {
                bleTransport.connectAndExchange(peer)
            } else {
                wifiTransport.connectAndExchange(peer)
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
                    if (isScanningActive && secondsLeft <= 0) secondsLeft = 180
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
                    text = if (isScanningActive) "${strings.youVisibleLabel} (${secondsLeft}s)" else strings.youHiddenLabel,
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

        // 4. Верхняя парящая шапка (Назад + QR Сканер фолбэк + Статус BLE)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .safeStatusBarPadding()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(scheme.card.copy(alpha = 0.74f))
                    .border(0.8.dp, scheme.islandBorder, RoundedCornerShape(999.dp))
                    .clickable(enabled = onClose != null) { onClose?.invoke() }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (onClose != null) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = null,
                        tint = scheme.textPrimary,
                        modifier = Modifier.size(16.dp)
                    )
                }
                Text(
                    text = strings.waveHeaderTitle,
                    color = scheme.textPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (onOpenQrScanner != null) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(scheme.card.copy(alpha = 0.74f))
                            .border(0.8.dp, scheme.islandBorder, RoundedCornerShape(999.dp))
                            .clickable(onClick = onOpenQrScanner)
                            .padding(horizontal = 11.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.QrCodeScanner,
                            contentDescription = strings.qrFallbackButton,
                            tint = scheme.accent,
                            modifier = Modifier.size(15.dp)
                        )
                        Text(
                            text = strings.qrFallbackButton,
                            color = scheme.textPrimary,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(
                            if (isScanningActive) scheme.accent.copy(alpha = 0.18f) else scheme.card.copy(alpha = 0.74f)
                        )
                        .border(
                            0.8.dp,
                            if (isScanningActive) scheme.accent.copy(alpha = 0.55f) else scheme.islandBorder,
                            RoundedCornerShape(999.dp)
                        )
                        .clickable {
                            isScanningActive = !isScanningActive
                            if (isScanningActive && secondsLeft <= 0) secondsLeft = 180
                        }
                        .padding(horizontal = 11.dp, vertical = 8.dp)
                ) {
                    Text(
                        text = if (isScanningActive) strings.bleStatusScanning else strings.bleStatusPaused,
                        color = if (isScanningActive) scheme.accent else scheme.textSecondary,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }
            }
        }

        // 5. Нижняя стеклянная карточка управления, приватности и быстрого обмена / QR-фолбэка
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .safeNavigationBarPadding()
                .padding(horizontal = 14.dp, vertical = 12.dp)
                .clip(RoundedCornerShape(26.dp))
                .background(scheme.card.copy(alpha = 0.86f))
                .border(0.8.dp, scheme.islandBorder, RoundedCornerShape(26.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Выбор направления волны (Поиск / Приём / Дуплекс)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                listOf(
                    NearbyWaveDirection.OUTGOING to strings.waveOutLabel,
                    NearbyWaveDirection.INCOMING to strings.waveInLabel,
                    NearbyWaveDirection.DUPLEX to strings.waveDuplexLabel
                ).forEach { (dir, label) ->
                    val active = waveDirection == dir
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(20.dp))
                            .background(if (active) scheme.accent.copy(alpha = 0.18f) else scheme.surface.copy(alpha = 0.65f))
                            .border(
                                0.8.dp,
                                if (active) scheme.accent else scheme.islandBorder,
                                RoundedCornerShape(20.dp)
                            )
                            .clickable { waveDirection = dir }
                            .padding(vertical = 7.dp, horizontal = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = label,
                            color = if (active) scheme.accent else scheme.textPrimary,
                            fontSize = 11.5.sp,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            // Баннер доступа Bluetooth (если ещё не разрешён или выключен)
            if (!hasBlePerm || !isBtEnabled) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(scheme.accent.copy(alpha = 0.12f))
                        .border(0.8.dp, scheme.accent.copy(alpha = 0.45f), RoundedCornerShape(18.dp))
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Bluetooth,
                        contentDescription = null,
                        tint = scheme.accent,
                        modifier = Modifier.size(19.dp)
                    )
                    Text(
                        text = strings.bluetoothOffBanner,
                        color = scheme.textPrimary,
                        fontSize = 11.5.sp,
                        lineHeight = 15.sp,
                        modifier = Modifier.weight(1f)
                    )
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(18.dp))
                            .background(scheme.accent)
                            .clickable {
                                if (!hasBlePerm) {
                                    gate.require(AppPermissionDomain.NEARBY_BLUETOOTH) {
                                        hasBlePerm = true
                                        if (isScanningActive) bleTransport.start()
                                    }
                                } else if (!isBtEnabled) {
                                    runCatching {
                                        context.startActivity(
                                            Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        )
                                    }
                                }
                            }
                            .padding(horizontal = 12.dp, vertical = 7.dp)
                    ) {
                        Text(
                            text = strings.enableBluetoothPermBtn,
                            color = scheme.onAccent,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            // Выбранный собеседник или подсказка + фолбэк на QR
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
                    if (onOpenMyQr != null) {
                        OutlinedButton(
                            onClick = onOpenMyQr,
                            shape = RoundedCornerShape(22.dp),
                            border = BorderStroke(0.9.dp, scheme.islandBorder),
                            modifier = Modifier.height(42.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.QrCode2,
                                contentDescription = strings.myOfflineQrButton,
                                tint = scheme.textPrimary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            } else {
                Text(
                    text = strings.noPeersYet,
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
                    if (onOpenQrScanner != null) {
                        Button(
                            onClick = onOpenQrScanner,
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
                            Text(strings.qrFallbackButton, fontSize = 12.5.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                        }
                    }
                    if (onOpenMyQr != null) {
                        OutlinedButton(
                            onClick = onOpenMyQr,
                            shape = RoundedCornerShape(22.dp),
                            border = BorderStroke(0.9.dp, scheme.islandBorder),
                            modifier = Modifier
                                .weight(1f)
                                .height(42.dp)
                        ) {
                            Icon(Icons.Outlined.QrCode2, contentDescription = null, tint = scheme.textPrimary, modifier = Modifier.size(17.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(strings.myOfflineQrButton, color = scheme.textPrimary, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        }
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
