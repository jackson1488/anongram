package com.anongram.app.features.auth.ui.login

import android.os.Build
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import com.anongram.app.features.transfer.StreamedTransferManager
import com.anongram.app.features.transfer.TransferArchiveSerializer
import com.anongram.app.features.auth.i18n.AuthI18n
import com.anongram.app.features.auth.ui.components.AuthGlassHeader
import com.anongram.app.features.auth.ui.components.CleanLoginQrCard
import com.anongram.app.features.auth.ui.components.QrShimmerSkeleton
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.util.Base64

/**
 * Экран QR-входа, открывающийся из угловой кнопки «через каплю»:
 * - При отсутствии сети / ожидании сервера показывает силуэтный QR с сияющим Орбом внутри (без текста ошибок);
 * - Анти-абуз ротация QR каждые 10 секунд с плавным перехлёстом опроса последних сессий;
 * - Щит расположен строго по центру активного QR-кода, раздвигая модули ([CleanLoginQrCard]).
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
    val hazeState = remember { HazeState() }

    var qrPayload by remember { mutableStateOf<String?>(null) }
    var transferStageLabel by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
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
                    lastInitMs = System.currentTimeMillis()
                    activeSessions.addLast(sessionId to kemSkB64)
                    while (activeSessions.size > 3) {
                        activeSessions.removeFirst()
                    }
                } else {
                    // Нет связи с сервером — скрываем QR, показывая силуэт с Орбом
                    qrPayload = null
                    lastInitMs = 0L
                    delay(2_500L)
                    continue
                }
            }

            // Опрос последних сгенерированных сессий (плавный overlap при 10s ротации)
            var loggedIn = false
            val toRemove = mutableListOf<String>()
            for ((sid, skB64) in activeSessions.toList()) {
                val pollJson = AuthRemoteApi.pollDeviceLink(context, sid).getOrNull() ?: continue
                val status = pollJson.optString("status", "")
                val sealedB64 = pollJson.optString(
                    "encryptedArchiveB64",
                    pollJson.optString("sealedBundleB64", "")
                )
                if (status == "approved" && sealedB64.isNotBlank()) {
                    transferStageLabel = strings.qrLoginStageTransferring
                    val importRes = runCatching {
                        val sealedBytes = Base64.getDecoder().decode(sealedB64)
                        val plainBytes = NativeAuthBridgeAdapter.openTransferArchive(skB64, sealedBytes)
                            ?: TransferCipher.openWithEphemeralPrivateKey(skB64, sealedBytes)
                        transferStageLabel = strings.qrLoginStageImporting
                        val bootstrap = TransferArchiveSerializer.deserializeBootstrap(
                            String(plainBytes, StandardCharsets.UTF_8)
                        )
                        // Сначала переключаем DB-scope и хранилище на новый аккаунт, потом импортируем архив!
                        onLoginWithBundle(bootstrap.bundle).getOrThrow()
                        StreamedTransferManager.applyBootstrapImmediate(context, bootstrap)
                        StreamedTransferManager.startReceiverLoop(context, sid, bootstrap)
                    }
                    if (importRes.isSuccess) {
                        transferStageLabel = strings.qrLoginStageDone
                        loggedIn = true
                        onSuccess()
                        break
                    } else {
                        transferStageLabel = null
                        toRemove += sid
                    }
                } else if (status == "expired" || status == "rejected") {
                    toRemove += sid
                }
            }
            if (loggedIn) break
            if (toRemove.isNotEmpty()) {
                activeSessions.removeAll { it.first in toRemove }
            }

            delay(1_400L)
        }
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
            }

            AuthGlassHeader(
                title = strings.loginQrHoldPill,
                hazeState = hazeState,
                scrollFraction = 0.35f,
                onBack = onBack,
                modifier = Modifier.align(Alignment.TopCenter)
            )
        }
    }
}
