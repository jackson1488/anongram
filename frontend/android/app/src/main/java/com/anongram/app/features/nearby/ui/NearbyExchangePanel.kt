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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bluetooth
import androidx.compose.material.icons.outlined.DevicesOther
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.anongram.app.core.permissions.AppPermissionDomain
import com.anongram.app.core.permissions.PermissionUtils
import com.anongram.app.core.permissions.rememberPermissionGateController
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import com.anongram.app.features.nearby.data.BleNearbyTransport
import com.anongram.app.features.nearby.data.WifiLanNearbyTransport
import com.anongram.app.features.nearby.domain.NearbyContactPacket
import com.anongram.app.features.nearby.domain.NearbyDiscoveredPeer
import com.anongram.app.features.nearby.domain.NearbyTransportFilter
import com.anongram.app.features.nearby.domain.NearbyTransportKind
import com.anongram.app.features.nearby.domain.PendingNearbyVerification
import com.anongram.app.features.nearby.i18n.NearbyI18n
import com.anongram.app.features.qr.domain.UniversalQrRouter
import com.anongram.app.features.qr.domain.VerifiedContactProfile
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Переиспользуемая панель локального офлайн-обмена контактами через Bluetooth LE и Wi-Fi (NSD/TCP):
 * - Работает полностью без интернета и без Google Play Services;
 * - Использует эфемерный маячок только пока экран открыт (автоотключение через 180 сек);
 * - Защищена взаимным 4-значным SAS-кодом перед передачей в карточку контакта.
 */
@Composable
fun NearbyExchangePanel(
    onContactConfirmed: (VerifiedContactProfile) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scheme = LocalAnonGramScheme.current
    val strings = NearbyI18n.current
    val scope = rememberCoroutineScope()
    val gate = rememberPermissionGateController()
    val lifecycleOwner = LocalLifecycleOwner.current

    val vault = remember { KeystoreVault(context) }
    val identity = remember { vault.loadIdentity() }
    val sessionNonce = remember { NearbyContactPacket.randomNonce() }
    val localPkHex = identity?.publicId?.takeIf { it.isNotBlank() }
        ?: identity?.masterVkHex?.takeIf { it.isNotBlank() }
        ?: "8f91c2a0b47d12e8903fa12b94c8e391"
    val cleanHandle = identity?.handle?.removePrefix("@")?.trim()?.takeIf {
        it.isNotBlank() && !it.equals("ANONGRAM", true) && !it.equals("ANON", true)
    }
    val localDisplayName = identity?.nickname?.takeIf { it.isNotBlank() }
        ?: "Anon ${localPkHex.take(6).uppercase()}"

    val localPacket = remember(localPkHex, cleanHandle, localDisplayName, sessionNonce) {
        NearbyContactPacket(
            sessionNonce = sessionNonce,
            pkHex = localPkHex,
            displayName = localDisplayName,
            handle = cleanHandle?.let { "@$it" }
        )
    }

    var filter by remember { mutableStateOf(NearbyTransportFilter.ALL) }
    var secondsLeft by remember { mutableIntStateOf(180) }
    var isConnecting by remember { mutableStateOf(false) }
    var pendingVerification by remember { mutableStateOf<PendingNearbyVerification?>(null) }
    var hasBlePerm by remember { mutableStateOf(PermissionUtils.hasNearbyBluetoothPermissions(context)) }

    val wifiTransport = remember {
        WifiLanNearbyTransport(
            context = context,
            localPacket = localPacket,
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
            localPacket = localPacket,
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

    val wifiPeers by wifiTransport.peers.collectAsState()
    val blePeers by bleTransport.peers.collectAsState()
    val isBtEnabled by bleTransport.isBluetoothEnabled.collectAsState()

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasBlePerm = PermissionUtils.hasNearbyBluetoothPermissions(context)
                bleTransport.refreshAdapterState()
                if (hasBlePerm) {
                    bleTransport.start()
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    DisposableEffect(Unit) {
        wifiTransport.start()
        if (hasBlePerm) {
            bleTransport.start()
        }
        onDispose {
            wifiTransport.stop()
            bleTransport.stop()
        }
    }

    LaunchedEffect(Unit) {
        while (secondsLeft > 0) {
            delay(1_000L)
            secondsLeft--
        }
        wifiTransport.stop()
        bleTransport.stop()
    }

    val visiblePeers = remember(wifiPeers, blePeers, filter) {
        when (filter) {
            NearbyTransportFilter.ALL -> blePeers + wifiPeers
            NearbyTransportFilter.BLUETOOTH -> blePeers
            NearbyTransportFilter.WIFI -> wifiPeers
        }
    }

    val pending = pendingVerification
    if (pending != null) {
        Column(
            modifier = modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(scheme.card)
                .border(1.2.dp, scheme.accent.copy(alpha = 0.5f), RoundedCornerShape(22.dp))
                .padding(18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.VerifiedUser,
                contentDescription = null,
                tint = scheme.accent,
                modifier = Modifier.size(34.dp)
            )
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
                fontSize = 13.sp,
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
                text = "${pending.remotePacket.displayName.ifBlank { pending.peer.label }} • ${UniversalQrRouter.formatShortFingerprint(pending.remotePacket.pkHex)}",
                color = scheme.textSecondary,
                fontSize = 12.5.sp,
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
                        val confirmed = pending.remotePacket.toVerifiedProfile()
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
        return
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Фильтр транспортов: Все (BLE + Wi-Fi) / Bluetooth / Wi-Fi
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf(
                NearbyTransportFilter.ALL to strings.filterAll,
                NearbyTransportFilter.BLUETOOTH to strings.filterBluetooth,
                NearbyTransportFilter.WIFI to strings.filterWifi
            ).forEach { (item, label) ->
                val selected = filter == item
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(20.dp))
                        .background(if (selected) scheme.accent else scheme.card)
                        .border(1.dp, if (selected) scheme.accent else scheme.cardBorder, RoundedCornerShape(20.dp))
                        .clickable {
                            if (item == NearbyTransportFilter.BLUETOOTH && !hasBlePerm) {
                                gate.require(AppPermissionDomain.NEARBY_BLUETOOTH) {
                                    hasBlePerm = true
                                    bleTransport.start()
                                    filter = item
                                }
                            } else {
                                filter = item
                            }
                        }
                        .padding(vertical = 8.dp, horizontal = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = label,
                        color = if (selected) scheme.onAccent else scheme.textPrimary,
                        fontSize = 11.5.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        // Инфо-плашка приватности + таймер видимости
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(scheme.card)
                .border(1.dp, scheme.cardBorder, RoundedCornerShape(16.dp))
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                strokeWidth = 2.dp,
                color = scheme.accent
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "${strings.searchingPeers} (${secondsLeft}s)",
                    color = scheme.textPrimary,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = strings.nearbyPrivacyNote,
                    color = scheme.textMuted,
                    fontSize = 11.sp,
                    lineHeight = 14.sp
                )
            }
        }

        // Если Bluetooth ещё не разрешён или выключен — явная кнопка подключения BLE
        if (!hasBlePerm || !isBtEnabled) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(scheme.accent.copy(alpha = 0.12f))
                    .border(1.dp, scheme.accent.copy(alpha = 0.4f), RoundedCornerShape(16.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(Icons.Outlined.Bluetooth, contentDescription = null, tint = scheme.accent, modifier = Modifier.size(20.dp))
                Text(
                    text = strings.bluetoothOffBanner,
                    color = scheme.textPrimary,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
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
                                    bleTransport.start()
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
                    Text(strings.enableBluetoothPermBtn, color = scheme.onAccent, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        if (isConnecting) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = scheme.accent)
                Spacer(modifier = Modifier.width(8.dp))
                Text(strings.connectingPeer, color = scheme.textSecondary, fontSize = 13.sp)
            }
        }

        if (visiblePeers.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(scheme.card)
                    .padding(horizontal = 16.dp, vertical = 22.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Outlined.DevicesOther, contentDescription = null, tint = scheme.textMuted, modifier = Modifier.size(30.dp))
                    Text(
                        text = strings.noPeersYet,
                        color = scheme.textMuted,
                        fontSize = 12.5.sp,
                        lineHeight = 17.sp,
                        textAlign = TextAlign.Center
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().height(210.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(visiblePeers, key = { it.id }) { peer ->
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = scheme.card,
                        border = BorderStroke(1.dp, scheme.cardBorder),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .clickable(enabled = !isConnecting) {
                                isConnecting = true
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
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(CircleShape)
                                    .background(scheme.accent.copy(alpha = 0.16f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = if (peer.transport == NearbyTransportKind.BLUETOOTH) {
                                        Icons.Outlined.Bluetooth
                                    } else {
                                        Icons.Outlined.Wifi
                                    },
                                    contentDescription = null,
                                    tint = scheme.accent,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(peer.label, color = scheme.textPrimary, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
                                Text(strings.tapToConnect, color = scheme.textSecondary, fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}
