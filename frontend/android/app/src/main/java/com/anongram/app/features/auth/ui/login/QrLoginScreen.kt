package com.anongram.app.features.auth.ui.login

import android.os.Build
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.navigation.AnonGramSubScreenTransitionHost
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.AnonGramScreenSurface
import com.anongram.app.core.ui.safeNavigationBarPadding
import com.anongram.app.core.ui.safeStatusBarPadding
import com.anongram.app.features.auth.data.crypto.NativeAuthBridgeAdapter
import com.anongram.app.features.auth.data.remote.AuthRemoteApi
import com.anongram.app.features.auth.data.transfer.DeviceLinkCoordinator
import com.anongram.app.features.auth.data.transfer.TransferCipher
import com.anongram.app.features.auth.domain.model.UserIdentity
import com.anongram.app.features.auth.domain.repository.LinkedDeviceBundle
import com.anongram.app.features.auth.i18n.AuthI18n
import com.anongram.app.features.auth.ui.components.AuthGlassHeader
import com.anongram.app.features.auth.ui.components.CleanLoginQrCard
import com.anongram.app.features.auth.ui.components.QrShimmerSkeleton
import com.anongram.app.features.transfer.StreamedTransferManager
import com.anongram.app.features.transfer.TransferArchiveSerializer
import com.anongram.app.features.transfer.offline.i18n.OfflineTransferI18n
import com.anongram.app.features.transfer.offline.ui.OfflineNoInternetCard
import com.anongram.app.features.transfer.offline.ui.OfflineQrLoginScreen
import com.anongram.app.features.transfer.offline.ui.OfflineTransferPermissionSheet
import com.anongram.app.features.transfer.offline.ui.hasOfflineTransferPermissions
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.util.Base64

private enum class QrLoginSubRoute {
    ONLINE_QR,
    OFFLINE_QR
}

/**
 * Экран QR-входа, открывающийся из угловой кнопки «через каплю»:
 * - Справа сверху в шапке всегда доступна кнопка Bluetooth → оффлайн-вход по Wi-Fi Direct / Bluetooth;
 * - При отсутствии сети показывает силуэтный QR с Орбом и карточку-ссылку [OfflineNoInternetCard];
 * - Перед открытием «Оффлайн-входа» запрашивает разрешения через [OfflineTransferPermissionSheet];
 * - Переход в [OfflineQrLoginScreen] анимируется через [AnonGramSubScreenTransitionHost] с Predictive Back.
 */
@Composable
fun QrLoginScreen(
    onLoginWithBundle: suspend (LinkedDeviceBundle) -> Result<UserIdentity>,
    onSuccess: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scheme = LocalAnonGramScheme.current
    val strings = AuthI18n.current
    val offlineStrings = OfflineTransferI18n.current

    var subRoute by remember { mutableStateOf(QrLoginSubRoute.ONLINE_QR) }
    var showOfflinePermissionSheet by remember { mutableStateOf(false) }

    fun openOfflineFlow() {
        if (hasOfflineTransferPermissions(context)) {
            subRoute = QrLoginSubRoute.OFFLINE_QR
        } else {
            showOfflinePermissionSheet = true
        }
    }

    AnonGramSubScreenTransitionHost(
        targetState = subRoute,
        depthOf = { if (it == QrLoginSubRoute.OFFLINE_QR) 1 else 0 },
        canGoBack = subRoute == QrLoginSubRoute.OFFLINE_QR,
        previousState = if (subRoute == QrLoginSubRoute.OFFLINE_QR) QrLoginSubRoute.ONLINE_QR else null,
        onBack = { subRoute = QrLoginSubRoute.ONLINE_QR },
        modifier = modifier
    ) { route ->
        when (route) {
            QrLoginSubRoute.ONLINE_QR -> {
                val hazeState = remember { HazeState() }
                var qrPayload by remember { mutableStateOf<String?>(null) }
                var transferStageLabel by remember { mutableStateOf<String?>(null) }
                var serverOffline by remember { mutableStateOf(false) }
                var sessionErrorTitle by remember { mutableStateOf<String?>(null) }
                var sessionErrorSubtitle by remember { mutableStateOf<String?>(null) }
                var retryNonce by remember { mutableStateOf(0) }

                LaunchedEffect(retryNonce) {
                    sessionErrorTitle = null
                    sessionErrorSubtitle = null
                    transferStageLabel = null
                    qrPayload = null
                    val activeSessions = ArrayDeque<Pair<String, String>>() // sessionId to kemSkB64
                    var lastInitMs = 0L

                    while (isActive) {
                        val nowMs = System.currentTimeMillis()
                        if (qrPayload == null || nowMs - lastInitMs >= 10_000L) {
                            val nativeKem = NativeAuthBridgeAdapter.generateLinkKemKeypairJson()?.let {
                                runCatching { JSONObject(it) }.getOrNull()
                            }
                            val kemPkB64: String
                            val kemSkB64: String
                            if (nativeKem != null &&
                                nativeKem.optString("publicKeyBase64").isNotBlank() &&
                                nativeKem.optString("secretKeyBase64").isNotBlank()
                            ) {
                                kemPkB64 = nativeKem.getString("publicKeyBase64")
                                kemSkB64 = nativeKem.getString("secretKeyBase64")
                            } else {
                                val fallback = TransferCipher.generateEphemeralKeyPair()
                                kemPkB64 = fallback.publicKeyB64
                                kemSkB64 = fallback.privateKeyB64
                            }

                            val deviceName = "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}"
                            val initRes = AuthRemoteApi.initDeviceLink(
                                context = context,
                                ephemeralKemPkB64 = kemPkB64,
                                deviceName = deviceName,
                                platform = "android"
                            )

                            val initJson = initRes.getOrNull()
                            val sessionId = initJson?.optString("sessionId", "").orEmpty()
                            val fpHex = initJson?.optString("fingerprintHex", "").orEmpty()
                            if (initJson != null && sessionId.isNotBlank()) {
                                val serverUri = initJson.optString("qrUri", "").ifBlank {
                                    DeviceLinkCoordinator.buildQrLinkUri(sessionId, fpHex)
                                }
                                qrPayload = serverUri
                                serverOffline = false
                                lastInitMs = System.currentTimeMillis()
                                activeSessions.addLast(sessionId to kemSkB64)
                                while (activeSessions.size > 3) {
                                    activeSessions.removeFirst()
                                }
                            } else {
                                // Нет связи с сервером — показываем силуэт QR + карточку оффлайн-входа
                                qrPayload = null
                                serverOffline = true
                                lastInitMs = 0L
                                delay(2_500L)
                                continue
                            }
                        }

                        var loggedIn = false
                        var terminalFailure = false
                        val toRemove = mutableListOf<String>()
                        for ((sid, skB64) in activeSessions.toList()) {
                            val pollJson = AuthRemoteApi.pollDeviceLink(context, sid).getOrNull() ?: continue
                            val status = pollJson.optString("status", "")
                            val sealedB64 = pollJson.optString(
                                "encryptedArchiveB64",
                                pollJson.optString("sealedBundleB64", "")
                            )
                            if (status == "approved" && sealedB64.isNotBlank()) {
                                var importSuccess = false
                                var lastErr: Throwable? = null
                                for (attempt in 1..3) {
                                    transferStageLabel = if (attempt == 1) {
                                        strings.qrLoginStageTransferring
                                    } else {
                                        "${strings.qrLoginStageRetrying} ($attempt/3)"
                                    }
                                    val importRes = runCatching {
                                        val sealedBytes = Base64.getDecoder().decode(sealedB64)
                                        val plainBytes = NativeAuthBridgeAdapter.openTransferArchive(skB64, sealedBytes)
                                            ?: TransferCipher.openWithEphemeralPrivateKey(skB64, sealedBytes)
                                        transferStageLabel = strings.qrLoginStageImporting
                                        val bootstrap = TransferArchiveSerializer.deserializeBootstrap(
                                            String(plainBytes, StandardCharsets.UTF_8)
                                        )
                                        onLoginWithBundle(bootstrap.bundle).getOrThrow()
                                        StreamedTransferManager.applyBootstrapImmediate(context, bootstrap)
                                        StreamedTransferManager.startReceiverLoop(context, sid, bootstrap)
                                    }
                                    if (importRes.isSuccess) {
                                        importSuccess = true
                                        break
                                    }
                                    lastErr = importRes.exceptionOrNull()
                                    delay(500L * attempt)
                                }
                                if (importSuccess) {
                                    transferStageLabel = strings.qrLoginStageDone
                                    loggedIn = true
                                    onSuccess()
                                    break
                                } else {
                                    transferStageLabel = null
                                    sessionErrorTitle = strings.qrLoginFailedTitle
                                    sessionErrorSubtitle = lastErr?.localizedMessage?.takeIf { it.isNotBlank() }
                                        ?.let { "${strings.qrLoginFailedSubtitle}\n($it)" }
                                        ?: strings.qrLoginFailedSubtitle
                                    terminalFailure = true
                                    toRemove += sid
                                    break
                                }
                            } else if (status == "rejected") {
                                transferStageLabel = null
                                sessionErrorTitle = strings.qrLoginCancelledTitle
                                sessionErrorSubtitle = strings.qrLoginCancelledSubtitle
                                terminalFailure = true
                                toRemove += sid
                                break
                            } else if (status == "expired") {
                                toRemove += sid
                            }
                        }
                        if (loggedIn || terminalFailure) break
                        if (toRemove.isNotEmpty()) {
                            activeSessions.removeAll { it.first in toRemove }
                        }

                        delay(1_400L)
                    }
                }

                AnonGramScreenSurface(
                    applySystemBarsPadding = false,
                    modifier = Modifier.fillMaxSize()
                ) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .hazeSource(state = hazeState)
                                .safeStatusBarPadding()
                                .safeNavigationBarPadding()
                                .padding(horizontal = 24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Text(
                                text = strings.qrLoginScanCaption,
                                color = scheme.textPrimary,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.SemiBold,
                                textAlign = TextAlign.Center
                            )

                            Spacer(modifier = Modifier.height(22.dp))

                            AnimatedContent(
                                targetState = qrPayload,
                                transitionSpec = { fadeIn() togetherWith fadeOut() },
                                label = "qr_skeleton_to_code"
                            ) { payload ->
                                if (payload == null) {
                                    QrShimmerSkeleton()
                                } else {
                                    CleanLoginQrCard(payload = payload)
                                }
                            }

                            if (!transferStageLabel.isNullOrBlank()) {
                                Spacer(modifier = Modifier.height(16.dp))
                                Text(
                                    text = transferStageLabel.orEmpty(),
                                    color = scheme.accent,
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    textAlign = TextAlign.Center
                                )
                            }

                            AnimatedVisibility(
                                visible = sessionErrorTitle != null,
                                enter = fadeIn() + slideInVertically { it / 3 },
                                exit = fadeOut() + slideOutVertically { it / 3 }
                            ) {
                                Column(
                                    modifier = Modifier
                                        .padding(top = 18.dp)
                                        .clip(androidx.compose.foundation.shape.RoundedCornerShape(22.dp))
                                        .background(scheme.card)
                                        .border(1.dp, scheme.islandBorder, androidx.compose.foundation.shape.RoundedCornerShape(22.dp))
                                        .padding(16.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        text = sessionErrorTitle.orEmpty(),
                                        color = scheme.textPrimary,
                                        fontSize = 15.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        textAlign = TextAlign.Center
                                    )
                                    Text(
                                        text = sessionErrorSubtitle.orEmpty(),
                                        color = scheme.textSecondary,
                                        fontSize = 13.sp,
                                        textAlign = TextAlign.Center
                                    )
                                    androidx.compose.material3.Button(
                                        onClick = { retryNonce++ },
                                        shape = androidx.compose.foundation.shape.RoundedCornerShape(22.dp),
                                        colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                                            containerColor = scheme.accent,
                                            contentColor = scheme.onAccent
                                        )
                                    ) {
                                        Text(
                                            text = strings.qrLoginRetryButton,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                }
                            }

                            AnimatedVisibility(
                                visible = serverOffline && qrPayload == null && sessionErrorTitle == null,
                                enter = fadeIn() + slideInVertically { it / 3 },
                                exit = fadeOut() + slideOutVertically { it / 3 }
                            ) {
                                Column {
                                    Spacer(modifier = Modifier.height(20.dp))
                                    OfflineNoInternetCard(
                                        onOpenOfflineLogin = ::openOfflineFlow
                                    )
                                }
                            }
                        }

                        AuthGlassHeader(
                            title = strings.loginQrHoldPill,
                            hazeState = hazeState,
                            scrollFraction = 0.35f,
                            onBack = onBack,
                            trailing = {
                                IconButton(
                                    onClick = ::openOfflineFlow,
                                    modifier = Modifier
                                        .size(42.dp)
                                        .clip(CircleShape)
                                        .background(scheme.card.copy(alpha = 0.85f))
                                        .border(1.dp, scheme.islandBorder, CircleShape)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Bluetooth,
                                        contentDescription = offlineStrings.btIconContentDesc,
                                        tint = scheme.accent,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            },
                            modifier = Modifier.align(Alignment.TopCenter)
                        )

                        AnimatedVisibility(
                            visible = showOfflinePermissionSheet,
                            enter = fadeIn(),
                            exit = fadeOut(),
                            modifier = Modifier.align(Alignment.BottomCenter)
                        ) {
                            OfflineTransferPermissionSheet(
                                onGranted = {
                                    showOfflinePermissionSheet = false
                                    subRoute = QrLoginSubRoute.OFFLINE_QR
                                },
                                onDismiss = { showOfflinePermissionSheet = false }
                            )
                        }
                    }
                }
            }

            QrLoginSubRoute.OFFLINE_QR -> {
                OfflineQrLoginScreen(
                    onLoginWithBundle = onLoginWithBundle,
                    onSuccess = onSuccess,
                    onBack = { subRoute = QrLoginSubRoute.ONLINE_QR }
                )
            }
        }
    }
}
