package com.anongram.app.features.transfer.offline.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.WifiTethering
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.core.content.ContextCompat
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.AnonGramScreenSurface
import com.anongram.app.core.ui.AnonToastController
import com.anongram.app.core.ui.SwipeDismissBottomSheetContainer
import com.anongram.app.core.ui.safeNavigationBarPadding
import com.anongram.app.core.ui.safeStatusBarPadding
import com.anongram.app.features.auth.domain.model.UserIdentity
import com.anongram.app.features.auth.domain.repository.LinkedDeviceBundle
import com.anongram.app.features.auth.ui.components.AuthGlassHeader
import com.anongram.app.features.auth.ui.components.CleanLoginQrCard
import com.anongram.app.features.auth.ui.components.QrShimmerSkeleton
import com.anongram.app.features.qr.domain.UniversalQrRouter
import com.anongram.app.features.settings.qr.ui.QrCameraScannerScreen
import com.anongram.app.features.transfer.offline.domain.OfflineChannelKind
import com.anongram.app.features.transfer.offline.domain.OfflineLinkUri
import com.anongram.app.features.transfer.offline.domain.OfflineTransferStage
import com.anongram.app.features.transfer.offline.i18n.OfflineTransferI18n
import com.anongram.app.features.transfer.offline.transport.LocalHotspotP2pTransport
import com.anongram.app.features.transfer.offline.transport.OfflineTransferCoordinator
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Выделенный подэкран «Оффлайн-вход» (`features/transfer/offline/ui/`):
 * - Генерирует локальный QR-код `anongram://p2p-link?...` полностью без интернета;
 * - Поднимает Wi-Fi Direct (`createGroup` / `LocalOnlyHotspot`) + LAN + BLE L2CAP CoC (без сопряжения);
 * - Поддерживает обратный SHAREit-режим «Подключиться к Master» (сканирование QR с Master ИЛИ локальный IP:порт + PIN),
 *   благодаря чему оффлайн-перенос работает и между двумя телефонами, и на WayDroid / устройствах за NAT!
 */
@Composable
fun OfflineQrLoginScreen(
    onLoginWithBundle: suspend (LinkedDeviceBundle) -> Result<UserIdentity>,
    onSuccess: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scheme = LocalAnonGramScheme.current
    val strings = OfflineTransferI18n.current
    val hazeState = remember { HazeState() }
    val scope = rememberCoroutineScope()

    val progress by OfflineTransferCoordinator.receiverProgress.collectAsState()
    var localQrUri by remember { mutableStateOf<String?>(null) }
    var activeChannel by remember { mutableStateOf(OfflineChannelKind.WIFI_DIRECT) }
    var retryNonce by remember { mutableIntStateOf(0) }

    var showConnectMasterSheet by remember { mutableStateOf(false) }
    var showMasterQrScanner by remember { mutableStateOf(false) }
    var isOutboundConnecting by remember { mutableStateOf(false) }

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

    DisposableEffect(Unit) {
        onDispose {
            // НЕ прерываем активный перенос чатов/медиа, когда экран размонтируется сразу после onLoginWithBundle!
            OfflineTransferCoordinator.stopReceiver(force = false)
        }
    }

    LaunchedEffect(permissionsReady, retryNonce) {
        if (!permissionsReady || isOutboundConnecting) return@LaunchedEffect
        localQrUri = null
        OfflineTransferCoordinator.startReceiverAsync(
            context = context,
            onUriReady = { uri, ch ->
                localQrUri = uri.toUriString()
                activeChannel = ch
            },
            onLoginWithBundle = onLoginWithBundle,
            onCompleted = {
                onSuccess()
            }
        )
    }

    BackHandler(enabled = showMasterQrScanner || showConnectMasterSheet) {
        when {
            showMasterQrScanner -> showMasterQrScanner = false
            showConnectMasterSheet -> showConnectMasterSheet = false
        }
    }

    fun startOutboundConnect(hostTarget: OfflineLinkUri, pin: String = "") {
        showConnectMasterSheet = false
        showMasterQrScanner = false
        isOutboundConnecting = true
        OfflineTransferCoordinator.connectToMasterHostAndReceiveAsync(
            context = context,
            hostTarget = hostTarget,
            manualPin = pin,
            onLoginWithBundle = onLoginWithBundle,
            onCompleted = {
                isOutboundConnecting = false
                onSuccess()
            },
            onError = {
                isOutboundConnecting = false
            }
        )
    }

    AnonGramScreenSurface(
        applySystemBarsPadding = false,
        modifier = modifier
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .hazeSource(state = hazeState)
                    .verticalScroll(rememberScrollState())
                    .safeStatusBarPadding()
                    .safeNavigationBarPadding()
                    .padding(horizontal = 24.dp)
                    .padding(top = 84.dp, bottom = 28.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Top
            ) {
                Text(
                    text = strings.offlineLoginSubtitle,
                    color = scheme.textPrimary,
                    fontSize = 15.5.sp,
                    lineHeight = 21.sp,
                    fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(22.dp))

                AnimatedContent(
                    targetState = localQrUri,
                    transitionSpec = { fadeIn() togetherWith fadeOut() },
                    label = "offline_qr_card"
                ) { uriStr ->
                    if (uriStr.isNullOrBlank()) {
                        QrShimmerSkeleton()
                    } else {
                        CleanLoginQrCard(payload = uriStr)
                    }
                }

                // Статус и прогресс-бар показываем ТОЛЬКО во время реального подключения/переноса или ошибки
                val stageText = when (progress.stage) {
                    OfflineTransferStage.IDLE,
                    OfflineTransferStage.PREPARING_HOTSPOT,
                    OfflineTransferStage.WAITING_FOR_PEER -> null
                    OfflineTransferStage.CONNECTING -> strings.offlineStageConnecting
                    OfflineTransferStage.TRANSFERRING -> {
                        val speedStr = if (progress.mbPerSec > 0.05f) {
                            String.format(Locale.US, " (%.1f MB/s)", progress.mbPerSec)
                        } else ""
                        "${strings.offlineStageTransferring}$speedStr"
                    }
                    OfflineTransferStage.IMPORTING -> strings.offlineStageImporting
                    OfflineTransferStage.DONE -> strings.offlineStageDone
                    OfflineTransferStage.ERROR -> "${strings.offlineStageErrorPrefix}${progress.errorMessage.orEmpty()}"
                }

                if (stageText != null) {
                    Spacer(modifier = Modifier.height(18.dp))
                    Text(
                        text = stageText,
                        color = if (progress.stage == OfflineTransferStage.ERROR) scheme.textSecondary else scheme.accent,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Medium,
                        textAlign = TextAlign.Center
                    )
                }

                if (progress.stage == OfflineTransferStage.TRANSFERRING ||
                    progress.stage == OfflineTransferStage.IMPORTING ||
                    progress.stage == OfflineTransferStage.CONNECTING
                ) {
                    Spacer(modifier = Modifier.height(10.dp))
                    LinearProgressIndicator(
                        progress = { progress.fraction.coerceIn(0.05f, 1f) },
                        color = scheme.accent,
                        trackColor = scheme.divider,
                        modifier = Modifier
                            .fillMaxWidth(0.76f)
                            .height(6.dp)
                            .clip(CircleShape)
                    )
                }

                if (progress.stage == OfflineTransferStage.ERROR) {
                    Spacer(modifier = Modifier.height(14.dp))
                    Button(
                        onClick = {
                            isOutboundConnecting = false
                            retryNonce++
                        },
                        shape = RoundedCornerShape(22.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = scheme.accent,
                            contentColor = scheme.onAccent
                        ),
                        modifier = Modifier.height(44.dp)
                    ) {
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(strings.offlineRetryButton, fontWeight = FontWeight.SemiBold)
                        Spacer(modifier = Modifier.width(8.dp))
                    }
                }

                val transferInFlight = progress.stage == OfflineTransferStage.CONNECTING ||
                    progress.stage == OfflineTransferStage.TRANSFERRING ||
                    progress.stage == OfflineTransferStage.IMPORTING

                if (!transferInFlight) {
                    Spacer(modifier = Modifier.height(22.dp))
                    OutlinedButton(
                        onClick = { showConnectMasterSheet = true },
                        shape = RoundedCornerShape(24.dp),
                        border = BorderStroke(1.dp, scheme.accent.copy(alpha = 0.5f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.WifiTethering,
                            contentDescription = null,
                            tint = scheme.accent,
                            modifier = Modifier.size(19.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = strings.connectToMasterButton,
                            color = scheme.accent,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.5.sp
                        )
                    }
                }
            }

            AuthGlassHeader(
                title = strings.offlineLoginTitle,
                hazeState = hazeState,
                scrollFraction = 0.35f,
                onBack = onBack,
                modifier = Modifier.align(Alignment.TopCenter)
            )

            // Шторка «Подключиться к Master (SHAREit)»: QR-сканер ИЛИ локальный LAN IP:порт + 4-значный PIN
            AnimatedVisibility(
                visible = showConnectMasterSheet,
                enter = slideInVertically { it } + fadeIn(),
                exit = slideOutVertically { it } + fadeOut(),
                modifier = Modifier.zIndex(30f)
            ) {
                if (showConnectMasterSheet) {
                    ConnectToMasterHostSheet(
                        onOpenQrScanner = {
                            showConnectMasterSheet = false
                            showMasterQrScanner = true
                        },
                        onConnectByLan = { host, port, pin ->
                            val target = OfflineLinkUri(
                                fingerprintHex = "",
                                deviceName = "Master",
                                lanHost = host,
                                lanPort = port,
                                role = OfflineLinkUri.ROLE_MASTER_HOST
                            )
                            startOutboundConnect(target, pin = pin)
                        },
                        onDismiss = { showConnectMasterSheet = false }
                    )
                }
            }

            // Полноэкранный сканер QR-кода Master-хоста (`role=host`)
            AnimatedVisibility(
                visible = showMasterQrScanner,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.zIndex(40f)
            ) {
                if (showMasterQrScanner) {
                    QrCameraScannerScreen(
                        onBack = { showMasterQrScanner = false },
                        showGalleryButton = true,
                        onQrDetected = { raw ->
                            val normalized = UniversalQrRouter.normalizeAppLinkToScheme(raw)
                            val parsed = OfflineLinkUri.parse(normalized)
                            if (parsed != null && parsed.isMasterHost) {
                                startOutboundConnect(parsed)
                            } else {
                                AnonToastController.show(strings.qrNotMasterHostToast)
                                showMasterQrScanner = false
                            }
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun ConnectToMasterHostSheet(
    onOpenQrScanner: () -> Unit,
    onConnectByLan: (host: String, port: Int, pin: String) -> Unit,
    onDismiss: () -> Unit
) {
    val scheme = LocalAnonGramScheme.current
    val strings = OfflineTransferI18n.current

    var hostPortInput by remember { mutableStateOf("") }
    var pinInput by remember { mutableStateOf("") }
    var discoveredName by remember { mutableStateOf<String?>(null) }
    var isSearching by remember { mutableStateOf(true) }

    LaunchedEffect(Unit) {
        isSearching = true
        val found = LocalHotspotP2pTransport.discoverLanMasterHost(timeoutMs = 900)
        if (found != null) {
            hostPortInput = "${found.first}:${found.second}"
            discoveredName = found.third
        }
        isSearching = false
    }

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = scheme.accent,
        unfocusedBorderColor = scheme.islandBorder,
        focusedTextColor = scheme.textPrimary,
        unfocusedTextColor = scheme.textPrimary,
        cursorColor = scheme.accent
    )

    SwipeDismissBottomSheetContainer(
        onDismiss = onDismiss,
        maxHeight = 560.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = strings.connectToMasterSheetTitle,
                color = scheme.textPrimary,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = strings.connectToMasterSheetSubtitle,
                color = scheme.textSecondary,
                fontSize = 13.sp,
                lineHeight = 18.sp
            )

            Button(
                onClick = onOpenQrScanner,
                shape = RoundedCornerShape(24.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = scheme.accent,
                    contentColor = scheme.onAccent
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
            ) {
                Icon(Icons.Rounded.QrCodeScanner, contentDescription = null, modifier = Modifier.size(19.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(strings.scanMasterQrButton, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            }

            Text(
                text = strings.lanDirectDivider,
                color = scheme.textMuted,
                fontSize = 12.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )

            if (isSearching) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp,
                        color = scheme.accent
                    )
                    Text(
                        text = strings.lanSearchingMaster,
                        color = scheme.textSecondary,
                        fontSize = 12.sp
                    )
                }
            } else if (!discoveredName.isNullOrBlank()) {
                Text(
                    text = "${strings.lanFoundMasterPrefix}$discoveredName",
                    color = scheme.accent,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }

            OutlinedTextField(
                value = hostPortInput,
                onValueChange = { hostPortInput = it.trim() },
                singleLine = true,
                placeholder = {
                    Text(strings.lanHostPlaceholder, color = scheme.textMuted, fontSize = 13.sp)
                },
                shape = RoundedCornerShape(20.dp),
                colors = fieldColors,
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = pinInput,
                onValueChange = { next -> pinInput = next.filter { it.isDigit() }.take(4) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                placeholder = {
                    Text(strings.lanPinPlaceholder, color = scheme.textMuted, fontSize = 13.sp)
                },
                shape = RoundedCornerShape(20.dp),
                colors = fieldColors,
                modifier = Modifier.fillMaxWidth()
            )

            Button(
                onClick = {
                    val parts = hostPortInput.trim().split(":")
                    val host = parts.getOrNull(0)?.trim().orEmpty()
                    val port = parts.getOrNull(1)?.trim()?.toIntOrNull() ?: 0
                    if (host.isBlank() || port !in 1..65535 || pinInput.length != 4) {
                        AnonToastController.show(strings.lanInvalidInputToast)
                    } else {
                        onConnectByLan(host, port, pinInput)
                    }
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
                Text(strings.lanConnectButton, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            }

            Spacer(modifier = Modifier.height(6.dp))
        }
    }
}
