package com.anongram.app.features.nearby.ui

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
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
import com.anongram.app.features.nearby.i18n.NearbyI18n
import com.anongram.app.features.profile.avatar.AnonPeerAvatarContent
import com.anongram.app.features.profile.avatar.ProfileAvatar
import com.anongram.app.features.profile.avatar.ProfileAvatarStore
import com.anongram.app.features.profile.avatar.ProfileAvatarView
import com.anongram.app.features.qr.domain.VerifiedContactProfile
import com.anongram.app.features.settings.privacy.data.PrivacyAudience
import com.anongram.app.features.settings.privacy.data.PrivacyPolicyStore
import com.anongram.app.features.settings.privacy.data.PrivacyRuleKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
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
    var hasLocalPerms by remember { mutableStateOf(PermissionUtils.hasNearbyBluetoothPermissions(context)) }

    val privacyState by PrivacyPolicyStore.state.collectAsState()
    val ownAvatar by ProfileAvatarStore.avatar.collectAsState()
    val ownMeta by com.anongram.app.features.profile.data.ProfileMetaStore.profileFlow.collectAsState()
    val sessionNonce = remember { NearbyContactPacket.randomNonce() }
    val vault = remember { KeystoreVault(context) }
    val identity = remember { vault.loadIdentity() }

    LaunchedEffect(Unit) {
        com.anongram.app.features.profile.data.ProfileMetaStore.ensureLoaded(context)
        ProfileAvatarStore.ensureLoaded(context)
    }

    val hideOwnPhoto = privacyState.ruleOf(PrivacyRuleKey.PROFILE_PHOTOS).audience == PrivacyAudience.NOBODY
    val hideOwnBio = privacyState.ruleOf(PrivacyRuleKey.BIO).audience == PrivacyAudience.NOBODY
    val hideOwnBirthday = privacyState.ruleOf(PrivacyRuleKey.BIRTHDAY).audience == PrivacyAudience.NOBODY

    val localPacket = remember(privacyState, ownAvatar, ownMeta, sessionNonce) {
        NearbyContactPacket.buildLocal(
            context = context,
            sessionNonce = sessionNonce,
            respectPrivacy = true
        )
    }

    var isScanningActive by remember { mutableStateOf(true) }
    var isConnecting by remember { mutableStateOf(false) }
    var burstCount by remember { mutableIntStateOf(0) }
    var selectedPeerId by remember { mutableStateOf<String?>(null) }
    val lastDeliveredByPk = remember { ConcurrentHashMap<String, Long>() }
    val lastDeliveryTime = remember { AtomicLong(0L) }
    val deliveryLock = remember { Any() }
    var pendingExchangeSignal by remember { mutableStateOf<CompletableDeferred<Unit>?>(null) }
    var pendingExchangeBeacon by remember { mutableStateOf<String?>(null) }
    var pendingExchangePk by remember { mutableStateOf<String?>(null) }

    fun deliverConfirmedContact(
        profile: VerifiedContactProfile,
        peerBeacon: String? = null,
        bypassCooldown: Boolean = false
    ) {
        val matchesPending = pendingExchangeSignal != null && (
            peerBeacon == null ||
                pendingExchangeBeacon == null ||
                peerBeacon.equals(pendingExchangeBeacon, ignoreCase = true) ||
                (!pendingExchangePk.isNullOrBlank() && profile.publicIdHex.equals(pendingExchangePk, ignoreCase = true))
            )
        val shouldDeliver = synchronized(deliveryLock) {
            val now = System.currentTimeMillis()
            val key = profile.publicIdHex
                .ifBlank { profile.masterVkHex.ifBlank { profile.handle.orEmpty() } }
                .lowercase()
            val prev = lastDeliveredByPk[key]
            if (!bypassCooldown && prev != null && now - prev < 4_000L) {
                false
            } else {
                lastDeliveredByPk[key] = now
                lastDeliveryTime.set(now)
                true
            }
        }
        if (matchesPending) {
            isConnecting = false
            selectedPeerId = null
            pendingExchangeSignal?.complete(Unit)
        }
        if (!shouldDeliver) return
        isConnecting = false
        selectedPeerId = null
        pendingExchangeSignal?.complete(Unit)
        onContactConfirmed(profile)
    }

    val bleTransport = remember {
        BleNearbyTransport(
            context = context,
            initialLocalPacket = localPacket,
            onIncomingPacket = { peer, remote ->
                scope.launch {
                    val hasPending = pendingExchangeSignal != null && (
                        pendingExchangeBeacon == null ||
                            peer.beaconCode.equals(pendingExchangeBeacon, ignoreCase = true)
                        )
                    if (hasPending) {
                        val verifiedProfile = remote.toVerifiedProfile(isRu)
                        deliverConfirmedContact(verifiedProfile, peer.beaconCode)
                    }
                }
            }
        )
    }

    val wifiTransport = remember {
        WifiLanNearbyTransport(
            context = context,
            initialLocalPacket = localPacket,
            onIncomingPacket = { peer, remote ->
                scope.launch {
                    val hasPending = pendingExchangeSignal != null && (
                        pendingExchangeBeacon == null ||
                            peer.beaconCode.equals(pendingExchangeBeacon, ignoreCase = true)
                        )
                    if (hasPending) {
                        val verifiedProfile = remote.toVerifiedProfile(isRu)
                        deliverConfirmedContact(verifiedProfile, peer.beaconCode)
                    }
                }
            },
            onPeerLost = { beacon ->
                bleTransport.evictPeerByBeacon(beacon)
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

    DisposableEffect(lifecycleOwner, isScanningActive) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasLocalPerms = PermissionUtils.hasNearbyBluetoothPermissions(context)
                bleTransport.refreshAdapterState()
                if (hasLocalPerms && isScanningActive && bleTransport.isBluetoothEnabled.value) {
                    bleTransport.start()
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Непрерывный поиск без таймера: под капотом работают и Bluetooth, и быстрый локальный Wi-Fi (кто быстрее)
    LaunchedEffect(isScanningActive, hasLocalPerms, isBtEnabled) {
        if (isScanningActive) {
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

    // Дедупликация пиров BLE + Wi-Fi NSD: Bluetooth — основной канал, Wi-Fi — фолбэк (без чёрных «Анон» без превью)
    val mergedPeers = remember(blePeers, wifiPeers, localPacket.pkHex) {
        val localPk = localPacket.pkHex.trim()
        val byKey = LinkedHashMap<String, NearbyDiscoveredPeer>()
        val visibleWifiFallback = wifiPeers.filter {
            !it.previewName.isNullOrBlank() ||
                !it.previewPkHex.isNullOrBlank() ||
                !it.previewAvatarSpec.isNullOrBlank()
        }
        (blePeers + visibleWifiFallback).forEach { candidate ->
            val candidatePk = candidate.previewPkHex?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
            if (candidatePk != null && localPk.isNotBlank() && candidatePk.equals(localPk, ignoreCase = true)) {
                return@forEach
            }
            val beaconKey = candidate.beaconCode.uppercase().ifBlank { candidate.id }
            val key = if (candidatePk != null) "pk_$candidatePk" else "b_$beaconKey"
            val existing = byKey[key]
                ?: (if (candidatePk != null) byKey.remove("b_$beaconKey") else byKey.values.firstOrNull { it.beaconCode.equals(beaconKey, ignoreCase = true) })
            if (existing == null) {
                byKey[key] = candidate
            } else {
                val bestPreviewName = candidate.previewName ?: existing.previewName
                val bestPreviewHandle = candidate.previewHandle ?: existing.previewHandle
                val bestPreviewAv = candidate.previewAvatarSpec ?: existing.previewAvatarSpec
                val bestPreviewBio = candidate.previewBio ?: existing.previewBio
                val bestPreviewPk = candidate.previewPkHex ?: existing.previewPkHex
                val bestEphemeralX25519 = candidate.ephemeralX25519Hex ?: existing.ephemeralX25519Hex
                val chosen = if (existing.transport == NearbyTransportKind.BLUETOOTH) existing
                    else if (candidate.transport == NearbyTransportKind.BLUETOOTH) candidate
                    else existing
                byKey[key] = chosen.copy(
                    bleAddress = candidate.bleAddress ?: existing.bleAddress,
                    host = candidate.host ?: existing.host,
                    port = if (candidate.port > 0) candidate.port else existing.port,
                    signalDbm = existing.signalDbm ?: candidate.signalDbm,
                    previewName = bestPreviewName,
                    previewHandle = bestPreviewHandle,
                    previewAvatarSpec = bestPreviewAv,
                    previewBio = bestPreviewBio,
                    previewPkHex = bestPreviewPk,
                    ephemeralX25519Hex = bestEphemeralX25519
                )
            }
        }
        byKey.values.toList()
    }

    LaunchedEffect(mergedPeers, isConnecting) {
        if (selectedPeerId != null && mergedPeers.none { it.id == selectedPeerId }) {
            selectedPeerId = null
        } else if (!isConnecting) {
            selectedPeerId = null
        }
    }

    // Авто-направление волны: поиск -> ОТ центра, обнаружен пир или обмен -> К центру
    val waveDirection = if (mergedPeers.isNotEmpty() || isConnecting) {
        NearbyWaveDirection.INCOMING
    } else {
        NearbyWaveDirection.OUTGOING
    }

    fun triggerExchange(peer: NearbyDiscoveredPeer) {
        if (isConnecting) return
        selectedPeerId = peer.id
        isConnecting = true
        burstCount++
        val startedAt = System.currentTimeMillis()
        val signal = CompletableDeferred<Unit>()
        pendingExchangeSignal = signal
        pendingExchangeBeacon = peer.beaconCode
        pendingExchangePk = peer.previewPkHex
        scope.launch {
            val candidates = buildList {
                blePeers.firstOrNull { it.beaconCode.equals(peer.beaconCode, ignoreCase = true) }?.let { add(it) }
                wifiPeers.firstOrNull { it.beaconCode.equals(peer.beaconCode, ignoreCase = true) }?.let { add(it) }
                if (isEmpty()) add(peer)
            }
            val winner = CompletableDeferred<Result<NearbyContactPacket>>()
            val remaining = AtomicInteger(candidates.size)
            val jobs = candidates.map { candidate ->
                launch(Dispatchers.IO) {
                    val attempt = if (candidate.transport == NearbyTransportKind.BLUETOOTH) {
                        bleTransport.connectAndExchange(candidate)
                    } else {
                        wifiTransport.connectAndExchange(candidate)
                    }
                    if (attempt.isSuccess) {
                        winner.complete(attempt)
                    } else if (remaining.decrementAndGet() == 0 && !winner.isCompleted) {
                        winner.complete(attempt)
                    }
                }
            }
            val signalWatcher = launch {
                signal.await()
                jobs.forEach { it.cancel() }
                if (!winner.isCompleted) {
                    winner.complete(Result.failure(CancellationException("Completed via incoming peer packet")))
                }
            }
            val res = winner.await()
            signalWatcher.cancel()
            if (pendingExchangeSignal === signal) {
                pendingExchangeSignal = null
                pendingExchangeBeacon = null
                pendingExchangePk = null
            }
            isConnecting = false
            selectedPeerId = null
            res.onSuccess { remote ->
                jobs.forEach { it.cancel() }
                val verifiedProfile = remote.toVerifiedProfile(isRu)
                deliverConfirmedContact(verifiedProfile, peer.beaconCode, bypassCooldown = true)
            }.onFailure { err ->
                if (lastDeliveryTime.get() < startedAt - 500L && err !is CancellationException) {
                    com.anongram.app.core.ui.AnonToastController.show(err.localizedMessage ?: "Connection failed")
                }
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
        val centerPxX = screenW * 0.5f
        val centerPxY = screenH * centerFractionY

        // Вычисляем координаты узлов на радаре вокруг центра с гарантированным буфером,
        // чтобы обнаруженный пользователь и его плашка никогда не перекрывали центральный круг
        val minSafeRadiusPx = with(density) { 124.dp.toPx() }
        val maxOrbitRadiusPx = minOf(screenW * 0.36f, screenH * 0.27f)
            .coerceAtLeast(minSafeRadiusPx + with(density) { 26.dp.toPx() })
        val marginX = with(density) { 80.dp.toPx() }.coerceAtMost(screenW * 0.28f)
        val marginTop = with(density) { 96.dp.toPx() }
        val marginBottom = with(density) { 116.dp.toPx() }

        val peerLayouts = remember(mergedPeers, screenW, screenH) {
            mergedPeers.mapIndexed { idx, peer ->
                val spreadStep = if (mergedPeers.size > 1) (2.0 * PI / mergedPeers.size) * idx else 0.0
                val baseAngle = ((abs(peer.beaconCode.hashCode()) % 360) * PI / 180.0) + spreadStep
                val rssiNorm = when (val rssi = peer.signalDbm) {
                    null -> ((idx % 3) * 0.32f + 0.28f).coerceIn(0f, 1f)
                    else -> ((abs(rssi).coerceIn(42, 92) - 42) / 50f).coerceIn(0f, 1f)
                }
                val radiusPx = minSafeRadiusPx + (maxOrbitRadiusPx - minSafeRadiusPx) * rssiNorm
                var px = (centerPxX + cos(baseAngle).toFloat() * radiusPx)
                    .coerceIn(marginX, (screenW - marginX).coerceAtLeast(marginX))
                var py = (centerPxY + sin(baseAngle).toFloat() * radiusPx)
                    .coerceIn(marginTop, (screenH - marginBottom).coerceAtLeast(marginTop))

                val dx = px - centerPxX
                val dy = py - centerPxY
                val dist = hypot(dx, dy)
                if (dist < minSafeRadiusPx) {
                    val pushAngle = if (dist > 1f) atan2(dy, dx) else baseAngle.toFloat()
                    px = (centerPxX + cos(pushAngle) * minSafeRadiusPx)
                        .coerceIn(marginX, (screenW - marginX).coerceAtLeast(marginX))
                    py = (centerPxY + sin(pushAngle) * minSafeRadiusPx)
                        .coerceIn(marginTop, (screenH - marginBottom).coerceAtLeast(marginTop))
                }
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

        // 2. Компактный узел пользователя по центру волны (мягкое радиальное свечение без квадратного RenderNode-тени)
        val myNodeSizeDp = 68.dp
        val myNodeHalfPx = with(density) { (myNodeSizeDp / 2).toPx() }
        val centerGlowColor = scheme.accent.copy(alpha = 0.28f)
        Box(
            modifier = Modifier
                .offset {
                    IntOffset(
                        (centerPxX - myNodeHalfPx).roundToInt(),
                        (centerPxY - myNodeHalfPx).roundToInt()
                    )
                }
                .drawBehind {
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(centerGlowColor, Color.Transparent),
                            center = center,
                            radius = size.minDimension * 0.85f
                        ),
                        radius = size.minDimension * 0.85f
                    )
                }
                .size(myNodeSizeDp)
                .clip(CircleShape)
                .background(
                    Brush.linearGradient(listOf(scheme.accent, scheme.accent.copy(alpha = 0.72f)))
                )
                .border(1.8.dp, scheme.onAccent.copy(alpha = 0.85f), CircleShape)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) {
                    isScanningActive = !isScanningActive
                },
            contentAlignment = Alignment.Center
        ) {
            if (!hideOwnPhoto && ownAvatar !is ProfileAvatar.None) {
                ProfileAvatarView(
                    avatar = ownAvatar,
                    displayName = myRawName,
                    monogramFontSize = 22.sp,
                    emojiFontSize = 30.sp,
                    playVideo = false,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Text(
                    text = myMonogram,
                    color = scheme.onAccent,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Black
                )
            }
        }

        // 3. Обнаруженные пользователи вокруг центра (без теневого прямоугольника поверх TextureView)
        val peerAvatarSizeDp = 52.dp
        val peerNodeHalfPx = with(density) { (peerAvatarSizeDp / 2).toPx() }
        val peerColWidthDp = peerAvatarSizeDp * 2.9f
        val peerColHalfWidthPx = with(density) { (peerColWidthDp / 2).toPx() }
        val peerGlowColor = scheme.accent.copy(alpha = 0.24f)
        peerLayouts.forEach { (peer, posPx, _) ->
            val isSelected = peer.id == selectedPeerId
            val savedContact = remember(peer.previewPkHex) {
                peer.previewPkHex?.takeIf { it.isNotBlank() }?.let { pk ->
                    com.anongram.app.features.contacts.data.InMemoryContactRepository.findByKeyOrId(pk)
                }
            }
            val displayName = savedContact?.name?.takeIf { it.isNotBlank() } ?: peer.effectiveDisplayName(isRu)
            val distLabel = estimateDistanceLabel(peer, isRu)
            Column(
                modifier = Modifier
                    .offset {
                        IntOffset(
                            (posPx.x - peerColHalfWidthPx).roundToInt(),
                            (posPx.y - peerNodeHalfPx).roundToInt()
                        )
                    }
                    .width(peerColWidthDp)
                    .clickable(
                        interactionSource = remember(peer.id) { MutableInteractionSource() },
                        indication = null
                    ) {
                        triggerExchange(peer)
                    },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(peerAvatarSizeDp)
                        .drawBehind {
                            if (isSelected) {
                                drawCircle(
                                    brush = Brush.radialGradient(
                                        colors = listOf(peerGlowColor, Color.Transparent),
                                        center = center,
                                        radius = size.minDimension * 0.9f
                                    ),
                                    radius = size.minDimension * 0.9f
                                )
                            }
                        }
                        .clip(CircleShape)
                        .background(scheme.surface)
                        .border(
                            width = if (isSelected) 2.2.dp else 1.4.dp,
                            color = if (isSelected) scheme.accent else scheme.islandBorder,
                            shape = CircleShape
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    val peerAv = peer.previewAvatarSpec?.takeIf { it.isNotBlank() } ?: savedContact?.avatarUri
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
                        .background(scheme.card.copy(alpha = 0.86f))
                        .border(
                            width = 0.8.dp,
                            color = if (isSelected) scheme.accent.copy(alpha = 0.75f) else scheme.islandBorder,
                            shape = RoundedCornerShape(999.dp)
                        )
                        .padding(horizontal = 9.dp, vertical = 2.dp)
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

        // 4. Чистая верхняя шапка: только прозрачная кнопка X слева (без плашек «Bluetooth • Активен»)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .safeStatusBarPadding()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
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
        }

        // 5. Чистая нижняя область: только компактный статус поиска ИЛИ плашка проверки шифрования при нажатии на контакт
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .safeNavigationBarPadding()
                .padding(horizontal = 24.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (isConnecting) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(scheme.card.copy(alpha = 0.88f))
                        .border(0.8.dp, scheme.accent.copy(alpha = 0.55f), RoundedCornerShape(999.dp))
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp,
                        color = scheme.accent
                    )
                    Text(
                        text = strings.connectingPeer,
                        color = scheme.textPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            } else {
                Text(
                    text = if (mergedPeers.isEmpty()) {
                        strings.activeRadarStatusSearching
                    } else {
                        strings.activeRadarStatusReceiving
                    },
                    color = scheme.textSecondary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Center
                )
            }
            Row(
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
                    text = if (hideOwnPhoto || hideOwnBio || hideOwnBirthday) {
                        strings.privacyLocalBadgeHidden
                    } else {
                        strings.privacyLocalBadgeVisible
                    },
                    color = scheme.textMuted,
                    fontSize = 10.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

private fun estimateDistanceLabel(peer: NearbyDiscoveredPeer, isRu: Boolean): String {
    if (peer.transport == NearbyTransportKind.WIFI && peer.signalDbm == null) {
        return if (isRu) "рядом" else "nearby"
    }
    val rssi = peer.signalDbm ?: return if (isRu) "рядом" else "nearby"
    val meters = 10.0.pow((-55.0 - rssi) / 22.0).coerceIn(0.4, 25.0)
    return if (isRu) "~%.1f м".format(meters) else "~%.1f m".format(meters)
}
