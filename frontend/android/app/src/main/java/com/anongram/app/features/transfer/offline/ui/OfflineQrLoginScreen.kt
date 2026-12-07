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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.AnonGramScreenSurface
import com.anongram.app.core.ui.safeNavigationBarPadding
import com.anongram.app.core.ui.safeStatusBarPadding
import com.anongram.app.features.auth.domain.model.UserIdentity
import com.anongram.app.features.auth.domain.repository.LinkedDeviceBundle
import com.anongram.app.features.auth.ui.components.AuthGlassHeader
import com.anongram.app.features.auth.ui.components.CleanLoginQrCard
import com.anongram.app.features.auth.ui.components.QrShimmerSkeleton
import com.anongram.app.features.transfer.offline.domain.OfflineTransferStage
import com.anongram.app.features.transfer.offline.i18n.OfflineTransferI18n
import com.anongram.app.features.transfer.offline.transport.OfflineTransferCoordinator
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import java.util.Locale

/**
 * Выделенный подэкран «Оффлайн-вход» (`features/transfer/offline/ui/`):
 * - Генерирует локальный QR-код `anongram://p2p-link?...` полностью без интернета;
 * - Поднимает Wi-Fi Direct (`createGroup` / `LocalOnlyHotspot`) + LAN + BLE L2CAP CoC (без сопряжения);
 * - Показывает только чистый QR и живой прогресс-бар при реальном переносе.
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

    val progress by OfflineTransferCoordinator.receiverProgress.collectAsState()
    var localQrUri by remember { mutableStateOf<String?>(null) }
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

    DisposableEffect(Unit) {
        onDispose {
            // НЕ прерываем активный перенос чатов/медиа, когда экран размонтируется сразу после onLoginWithBundle!
            OfflineTransferCoordinator.stopReceiver(force = false)
        }
    }

    LaunchedEffect(permissionsReady, retryNonce) {
        if (!permissionsReady) return@LaunchedEffect
        localQrUri = null
        OfflineTransferCoordinator.startReceiverAsync(
            context = context,
            onUriReady = { uri, _ ->
                localQrUri = uri.toUriString()
            },
            onLoginWithBundle = onLoginWithBundle,
            onCompleted = {
                onSuccess()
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
                    .safeStatusBarPadding()
                    .safeNavigationBarPadding()
                    .padding(horizontal = 24.dp)
                    .padding(top = 84.dp, bottom = 24.dp),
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
                        onClick = { retryNonce++ },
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
            }

            AuthGlassHeader(
                title = strings.offlineLoginTitle,
                hazeState = hazeState,
                scrollFraction = 0.35f,
                onBack = onBack,
                modifier = Modifier.align(Alignment.TopCenter)
            )
        }
    }
}
