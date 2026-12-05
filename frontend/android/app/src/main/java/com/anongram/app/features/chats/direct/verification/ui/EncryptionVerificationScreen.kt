package com.anongram.app.features.chats.direct.verification.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.AccessTime
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Pin
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.anongram.app.core.db.schema.verification.KeyVerificationRecord
import com.anongram.app.core.db.schema.verification.VerificationDbDao
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.AnonGramScreenSurface
import com.anongram.app.core.ui.safeNavigationBarPadding
import com.anongram.app.core.ui.safeStatusBarPadding
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import com.anongram.app.features.auth.data.remote.AuthRemoteApi
import com.anongram.app.features.chats.direct.verification.SafetyNumberGenerator
import com.anongram.app.features.chats.direct.verification.i18n.VerificationI18n
import com.anongram.app.features.qr.domain.QrScanPayload
import com.anongram.app.features.qr.domain.UniversalQrRouter
import com.anongram.app.features.settings.qr.ui.QrCameraScannerScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

enum class VerificationUiStatus {
    VERIFYING,
    VERIFIED,
    PENDING,
    FAILED,
    KEY_CHANGED
}

/**
 * Модульный экран «Проверка шифрования» (`features/chats/direct/verification/`).
 * Наследуется и серверным Direct-чатом, и экраном Профиля собеседника:
 * - 4 живых состояния серверной проверки (`VERIFYING`, `VERIFIED`, `PENDING`, `FAILED`/`KEY_CHANGED`);
 * - Кнопка «Поделиться» (справа сверху) генерирует чёткий PNG QR-код (`1024×1024`) + 60 цифр
 *   и открывает системный диалог Android;
 * - Универсальный QR-сканер (камера + галерея);
 * - Шторка «Сравнить 60-значное число» (3 строки × 4 группы по 5 цифр) + показ своего QR.
 */
@Composable
fun EncryptionVerificationScreen(
    peerPublicId: String,
    peerName: String,
    peerFingerprintFallback: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scheme = LocalAnonGramScheme.current
    val strings = VerificationI18n.current
    val scope = rememberCoroutineScope()

    val vault = remember { KeystoreVault(context) }
    val myIdentity = remember { vault.loadIdentity() }
    val myPublicId = remember(myIdentity) {
        myIdentity?.publicId?.trim()?.lowercase().orEmpty()
    }
    val myMasterVk = remember(myIdentity) {
        (myIdentity?.masterVkHex?.takeIf { it.isNotBlank() } ?: myPublicId).trim().lowercase()
    }
    val cleanPeerId = remember(peerPublicId, peerFingerprintFallback) {
        val rawId = peerPublicId.trim().lowercase().removePrefix("dm_").removePrefix("p2p_")
        val rawFp = peerFingerprintFallback.trim().lowercase().removePrefix("dm_").removePrefix("0x")
            .filter { it in '0'..'9' || it in 'a'..'f' }
        val idIsHex = rawId.length >= 16 && rawId.all { it in '0'..'9' || it in 'a'..'f' }
        when {
            idIsHex -> rawId
            rawFp.length >= 16 -> rawFp
            else -> rawId
        }
    }

    var resolvedPeerVk by remember(cleanPeerId) {
        mutableStateOf("")
    }
    // Симметричный расчёт: если есть оба 64-hex masterVk — хешируем их; иначе симметрично пару publicId!
    var safetyNumber60 by remember(myMasterVk, myPublicId, cleanPeerId, resolvedPeerVk) {
        mutableStateOf(
            if (resolvedPeerVk.length >= 64 && myMasterVk.length >= 64) {
                SafetyNumberGenerator.compute60Digits(myMasterVk, resolvedPeerVk)
            } else {
                SafetyNumberGenerator.compute60Digits(myPublicId.ifBlank { myMasterVk }, cleanPeerId)
            }
        )
    }
    var status by remember { mutableStateOf(VerificationUiStatus.VERIFYING) }
    var verifiedAtMs by remember { mutableLongStateOf(0L) }
    var retryTrigger by remember { mutableIntStateOf(0) }

    var showScanner by remember { mutableStateOf(false) }
    var showMyQrScreen by remember { mutableStateOf(false) }
    var show60Sheet by remember { mutableStateOf(false) }
    var showQrInSheet by remember { mutableStateOf(false) }
    var showLearnMore by remember { mutableStateOf(false) }
    var qrScanResultMatched by remember { mutableStateOf<Boolean?>(null) }
    var isUniversalResolving by remember { mutableStateOf(false) }
    var universalQrTarget by remember { mutableStateOf<com.anongram.app.features.qr.domain.ResolvedQrTarget?>(null) }

    LaunchedEffect(cleanPeerId, retryTrigger) {
        status = VerificationUiStatus.VERIFYING
        val prevRecord = withContext(Dispatchers.IO) { VerificationDbDao.getRecord(cleanPeerId) }
        if (prevRecord != null && prevRecord.verifiedMasterVk.length >= 64) {
            resolvedPeerVk = prevRecord.verifiedMasterVk
            safetyNumber60 = SafetyNumberGenerator.compute60Digits(myMasterVk, prevRecord.verifiedMasterVk)
        }
        delay(450)

        if (cleanPeerId.isBlank() || cleanPeerId == myPublicId) {
            val now = System.currentTimeMillis()
            resolvedPeerVk = myMasterVk
            safetyNumber60 = SafetyNumberGenerator.compute60Digits(myMasterVk, myMasterVk)
            verifiedAtMs = now
            status = VerificationUiStatus.VERIFIED
            return@LaunchedEffect
        }

        val res = AuthRemoteApi.fetchKeyProof(context, cleanPeerId)
        val json = res.getOrNull()
        if (json == null) {
            status = if (prevRecord != null && prevRecord.autoVerifiedAt > 0L) {
                verifiedAtMs = prevRecord.autoVerifiedAt
                VerificationUiStatus.PENDING
            } else {
                VerificationUiStatus.FAILED
            }
            return@LaunchedEffect
        }

        val serverStatus = json.optString("status", "active").trim().lowercase()
        if (serverStatus == "burned") {
            com.anongram.app.features.chats.direct.DeletedAccountsStore.markDeleted(context, cleanPeerId)
        }

        val serverVk = json.optString("masterVkHex", "").trim().lowercase()
        val proofHash = json.optString("proofHashHex", "").trim()
        val keyVersion = json.optInt("keyVersion", 1)
        val now = System.currentTimeMillis()

        if (serverVk.isBlank()) {
            status = VerificationUiStatus.PENDING
            return@LaunchedEffect
        }

        resolvedPeerVk = serverVk
        val computed60 = SafetyNumberGenerator.compute60Digits(myMasterVk, serverVk)
        safetyNumber60 = computed60

        val keyChanged = prevRecord != null &&
            prevRecord.verifiedMasterVk.isNotBlank() &&
            !prevRecord.verifiedMasterVk.equals(serverVk, ignoreCase = true)

        withContext(Dispatchers.IO) {
            VerificationDbDao.upsertRecord(
                KeyVerificationRecord(
                    peerPublicId = cleanPeerId,
                    verifiedMasterVk = serverVk,
                    safetyNumber60 = computed60,
                    serverProofHash = proofHash,
                    autoVerifiedAt = if (keyChanged) 0L else now,
                    qrVerifiedAt = if (keyChanged) 0L else (prevRecord?.qrVerifiedAt ?: 0L),
                    keyVersion = keyVersion,
                    updatedAt = now
                )
            )
        }

        if (keyChanged) {
            status = VerificationUiStatus.KEY_CHANGED
        } else {
            verifiedAtMs = now
            status = VerificationUiStatus.VERIFIED
        }
    }

    BackHandler(enabled = showScanner || showMyQrScreen || show60Sheet || qrScanResultMatched != null || universalQrTarget != null) {
        when {
            universalQrTarget != null -> universalQrTarget = null
            qrScanResultMatched != null -> qrScanResultMatched = null
            showScanner -> showScanner = false
            showMyQrScreen -> showMyQrScreen = false
            show60Sheet -> show60Sheet = false
        }
    }

    AnonGramScreenSurface(
        modifier = modifier.fillMaxSize(),
        applySystemBarsPadding = false
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .safeStatusBarPadding()
                    .safeNavigationBarPadding()
            ) {
                // Шапка экрана (без двойного отступа)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = strings.back,
                            tint = scheme.textPrimary
                        )
                    }
                    Column(modifier = Modifier.weight(1f).padding(horizontal = 6.dp)) {
                        Text(
                            text = strings.title,
                            color = scheme.textPrimary,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = strings.subtitleYouAndPeer(peerName),
                            color = scheme.textSecondary,
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(
                        onClick = {
                            scope.launch(Dispatchers.IO) {
                                val ok = SafetyNumberGenerator.shareVerificationQr(
                                    context = context,
                                    myPublicIdHex = myPublicId.ifBlank { myMasterVk },
                                    peerName = peerName,
                                    safetyNumber60 = safetyNumber60,
                                    chooserTitle = strings.share
                                )
                                if (!ok) {
                                    withContext(Dispatchers.Main) {
                                        com.anongram.app.core.ui.AnonToastController.show(strings.shareErrorToast)
                                    }
                                }
                            }
                        }
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Share,
                            contentDescription = strings.share,
                            tint = scheme.textPrimary
                        )
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(bottom = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Spacer(modifier = Modifier.height(12.dp))

                    // Центральный анимированный блок статуса
                    AnimatedContent(
                        targetState = status,
                        transitionSpec = { fadeIn(tween(260)) togetherWith fadeOut(tween(180)) },
                        label = "verificationStatusContent"
                    ) { st ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 28.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            VerificationStatusHero(status = st)

                            Spacer(modifier = Modifier.height(22.dp))

                            when (st) {
                                VerificationUiStatus.VERIFYING -> {
                                    Text(
                                        text = strings.statusVerifying,
                                        color = scheme.textSecondary,
                                        fontSize = 19.sp,
                                        fontWeight = FontWeight.Medium,
                                        textAlign = TextAlign.Center
                                    )
                                }
                                VerificationUiStatus.VERIFIED -> {
                                    Text(
                                        text = strings.statusVerifiedTitle,
                                        color = scheme.textPrimary,
                                        fontSize = 19.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        textAlign = TextAlign.Center,
                                        lineHeight = 26.sp
                                    )
                                    Spacer(modifier = Modifier.height(8.dp))
                                    val timeStr = remember(verifiedAtMs) {
                                        val ts = if (verifiedAtMs > 0L) verifiedAtMs else System.currentTimeMillis()
                                        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ts))
                                    }
                                    Text(
                                        text = strings.statusVerifiedTodayAt(timeStr),
                                        color = scheme.textSecondary,
                                        fontSize = 14.sp
                                    )
                                }
                                VerificationUiStatus.PENDING -> {
                                    Text(
                                        text = strings.statusPendingTitle,
                                        color = scheme.textPrimary,
                                        fontSize = 19.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        textAlign = TextAlign.Center
                                    )
                                    Spacer(modifier = Modifier.height(8.dp))
                                    Text(
                                        text = strings.statusPendingSubtitle,
                                        color = scheme.textSecondary,
                                        fontSize = 14.sp,
                                        textAlign = TextAlign.Center
                                    )
                                }
                                VerificationUiStatus.FAILED -> {
                                    Text(
                                        text = strings.statusFailedTitle,
                                        color = scheme.textPrimary,
                                        fontSize = 19.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        textAlign = TextAlign.Center
                                    )
                                    Spacer(modifier = Modifier.height(8.dp))
                                    Text(
                                        text = strings.statusFailedSubtitle,
                                        color = scheme.textSecondary,
                                        fontSize = 13.sp,
                                        textAlign = TextAlign.Center,
                                        lineHeight = 19.sp
                                    )
                                    Spacer(modifier = Modifier.height(14.dp))
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(22.dp))
                                            .background(scheme.accent)
                                            .clickable { retryTrigger++ }
                                            .padding(horizontal = 20.dp, vertical = 10.dp)
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Icon(
                                                imageVector = Icons.Outlined.Refresh,
                                                contentDescription = null,
                                                tint = scheme.onAccent,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text(
                                                text = strings.retryButton,
                                                color = scheme.onAccent,
                                                fontSize = 14.sp,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                        }
                                    }
                                }
                                VerificationUiStatus.KEY_CHANGED -> {
                                    Text(
                                        text = strings.statusKeyChangedTitle,
                                        color = scheme.textPrimary,
                                        fontSize = 19.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        textAlign = TextAlign.Center
                                    )
                                    Spacer(modifier = Modifier.height(8.dp))
                                    Text(
                                        text = strings.statusKeyChangedSubtitle,
                                        color = scheme.textSecondary,
                                        fontSize = 13.sp,
                                        textAlign = TextAlign.Center,
                                        lineHeight = 19.sp
                                    )
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(34.dp))
                    HorizontalDivider(color = scheme.divider, thickness = 0.6.dp)
                    Spacer(modifier = Modifier.height(18.dp))

                    // Блок «Другие способы проверки шифрования»
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp)
                    ) {
                        Text(
                            text = strings.otherWaysHeader,
                            color = scheme.textSecondary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Spacer(modifier = Modifier.height(12.dp))

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .clickable { showScanner = true }
                                .padding(vertical = 14.dp, horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.QrCodeScanner,
                                contentDescription = null,
                                tint = scheme.textSecondary,
                                modifier = Modifier.size(24.dp)
                            )
                            Spacer(modifier = Modifier.width(18.dp))
                            Text(
                                text = strings.scanQrAction,
                                color = scheme.textPrimary,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .clickable { showMyQrScreen = true }
                                .padding(vertical = 13.dp, horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.QrCode2,
                                contentDescription = null,
                                tint = scheme.textSecondary,
                                modifier = Modifier.size(24.dp)
                            )
                            Spacer(modifier = Modifier.width(18.dp))
                            Text(
                                text = strings.showMyQrAction,
                                color = scheme.textPrimary,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .clickable {
                                    showQrInSheet = false
                                    show60Sheet = true
                                }
                                .padding(vertical = 13.dp, horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Pin,
                                contentDescription = null,
                                tint = scheme.textSecondary,
                                modifier = Modifier.size(24.dp)
                            )
                            Spacer(modifier = Modifier.width(18.dp))
                            Text(
                                text = strings.compare60Action,
                                color = scheme.textPrimary,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(22.dp))
                    HorizontalDivider(color = scheme.divider, thickness = 0.6.dp)
                    Spacer(modifier = Modifier.height(22.dp))

                    Text(
                        text = strings.learnMoreAction,
                        color = scheme.accent,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(16.dp))
                            .clickable { showLearnMore = true }
                            .padding(horizontal = 16.dp, vertical = 10.dp)
                    )
                }
            }

            // Нижняя шторка «Сравните этот 60-значный код» (как на 3-м референсе)
            AnimatedVisibility(
                visible = show60Sheet,
                enter = fadeIn(tween(180)) + slideInVertically(tween(240)) { it },
                exit = fadeOut(tween(160)) + slideOutVertically(tween(220)) { it },
                modifier = Modifier.align(Alignment.BottomCenter).zIndex(10f)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(scheme.background.copy(alpha = 0.55f))
                        .clickable { show60Sheet = false },
                    contentAlignment = Alignment.BottomCenter
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
                            .background(scheme.card)
                            .border(
                                0.7.dp,
                                scheme.islandBorder,
                                RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
                            )
                            .clickable(enabled = false) {}
                            .safeNavigationBarPadding()
                            .padding(horizontal = 20.dp, vertical = 14.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Box(
                            modifier = Modifier
                                .width(36.dp)
                                .height(4.dp)
                                .clip(CircleShape)
                                .background(scheme.divider)
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            text = strings.sheet60Title,
                            color = scheme.textSecondary,
                            fontSize = 13.sp,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(18.dp))

                        if (showQrInSheet) {
                            val payload = remember(myPublicId, myMasterVk, safetyNumber60) {
                                SafetyNumberGenerator.buildVerifyQrUri(
                                    myPublicId.ifBlank { myMasterVk },
                                    safetyNumber60
                                )
                            }
                            com.anongram.app.features.settings.qr.ui.components.QrCodeCard(
                                handleText = peerName,
                                qrPayload = payload,
                                qrColor = scheme.accent,
                                publicKeyHex = myPublicId.ifBlank { myMasterVk },
                                modifier = Modifier.width(230.dp)
                            )
                        } else {
                            val rows = remember(safetyNumber60) {
                                SafetyNumberGenerator.formatRows(safetyNumber60)
                            }
                            Column(
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                rows.forEach { row ->
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        row.forEach { group ->
                                            Text(
                                                text = group,
                                                color = scheme.textPrimary,
                                                fontSize = 16.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                fontFamily = FontFamily.Monospace
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(20.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(22.dp))
                                    .background(scheme.surface)
                                    .border(0.6.dp, scheme.islandBorder, RoundedCornerShape(22.dp))
                                    .clickable { showQrInSheet = !showQrInSheet }
                                    .padding(vertical = 11.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = if (showQrInSheet) Icons.Outlined.Pin else Icons.Outlined.QrCode2,
                                        contentDescription = null,
                                        tint = scheme.textPrimary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = if (showQrInSheet) strings.show60Digits else strings.showMyQr,
                                        color = scheme.textPrimary,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                }
                            }

                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(22.dp))
                                    .background(scheme.accent)
                                    .clickable {
                                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                        cm.setPrimaryClip(
                                            ClipData.newPlainText(
                                                "AnonGram E2EE",
                                                SafetyNumberGenerator.formatMultiline(safetyNumber60)
                                            )
                                        )
                                        com.anongram.app.core.ui.AnonToastController.show(strings.copiedToast)
                                    }
                                    .padding(vertical = 11.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = Icons.Outlined.ContentCopy,
                                        contentDescription = null,
                                        tint = scheme.onAccent,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = strings.copyCode,
                                        color = scheme.onAccent,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Подэкран «Показать мой QR-код» (общий генератор QrCodeCard, по теме, без двойного отступа)
            AnimatedVisibility(
                visible = showMyQrScreen,
                enter = fadeIn(tween(180)) + slideInVertically(tween(240)) { it / 6 },
                exit = fadeOut(tween(160)) + slideOutVertically(tween(200)) { it / 6 },
                modifier = Modifier.fillMaxSize().zIndex(18f)
            ) {
                val qrPayload = remember(myPublicId, myMasterVk, safetyNumber60) {
                    SafetyNumberGenerator.buildVerifyQrUri(
                        myPublicId.ifBlank { myMasterVk },
                        safetyNumber60
                    )
                }
                AnonGramScreenSurface(
                    modifier = Modifier.fillMaxSize(),
                    applySystemBarsPadding = false
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .safeStatusBarPadding()
                            .safeNavigationBarPadding()
                            .padding(horizontal = 18.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(onClick = { showMyQrScreen = false }) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = strings.back,
                                    tint = scheme.textPrimary
                                )
                            }
                            Text(
                                text = strings.showMyQrAction,
                                color = scheme.textPrimary,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f).padding(start = 6.dp)
                            )
                            IconButton(
                                onClick = {
                                    scope.launch(Dispatchers.IO) {
                                        SafetyNumberGenerator.shareVerificationQr(
                                            context = context,
                                            myPublicIdHex = myPublicId.ifBlank { myMasterVk },
                                            peerName = peerName,
                                            safetyNumber60 = safetyNumber60,
                                            chooserTitle = strings.share
                                        )
                                    }
                                }
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Share,
                                    contentDescription = strings.share,
                                    tint = scheme.textPrimary
                                )
                            }
                        }

                        Spacer(modifier = Modifier.weight(1f))

                        com.anongram.app.features.settings.qr.ui.components.QrCodeCard(
                            handleText = peerName,
                            qrPayload = qrPayload,
                            qrColor = scheme.accent,
                            publicKeyHex = myPublicId.ifBlank { myMasterVk },
                            modifier = Modifier.fillMaxWidth(0.84f)
                        )

                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            text = strings.subtitleYouAndPeer(peerName),
                            color = scheme.textPrimary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = strings.sheet60Title,
                            color = scheme.textSecondary,
                            fontSize = 13.sp,
                            textAlign = TextAlign.Center
                        )

                        Spacer(modifier = Modifier.weight(1f))

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 18.dp)
                                .clip(RoundedCornerShape(22.dp))
                                .background(scheme.accent)
                                .clickable {
                                    showMyQrScreen = false
                                    showScanner = true
                                }
                                .padding(vertical = 13.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Outlined.QrCodeScanner,
                                    contentDescription = null,
                                    tint = scheme.onAccent,
                                    modifier = Modifier.size(19.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = strings.scanQrAction,
                                    color = scheme.onAccent,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }
            }

            // Универсальный QR-сканер (поддерживает И проверку шифрования, И контакты, И привязку устройств!)
            if (showScanner) {
                Box(modifier = Modifier.fillMaxSize().zIndex(20f)) {
                    QrCameraScannerScreen(
                        onBack = { showScanner = false },
                        isScanningPaused = isUniversalResolving || universalQrTarget != null,
                        showGalleryButton = true,
                        onQrDetected = { rawQr ->
                            val parsed = UniversalQrRouter.parse(rawQr)
                            val rawDigits = rawQr.filter { it.isDigit() }
                            if (parsed is QrScanPayload.EncryptionVerify || rawDigits.length == 60) {
                                showScanner = false
                                val scannedSn = when (parsed) {
                                    is QrScanPayload.EncryptionVerify -> parsed.safetyNumber60.filter { it.isDigit() }
                                    else -> rawDigits
                                }
                                val expectedSn = safetyNumber60.filter { it.isDigit() }
                                if (scannedSn.isNotBlank() && scannedSn == expectedSn) {
                                    val now = System.currentTimeMillis()
                                    verifiedAtMs = now
                                    status = VerificationUiStatus.VERIFIED
                                    scope.launch(Dispatchers.IO) {
                                        VerificationDbDao.upsertRecord(
                                            KeyVerificationRecord(
                                                peerPublicId = cleanPeerId,
                                                verifiedMasterVk = resolvedPeerVk,
                                                safetyNumber60 = expectedSn,
                                                serverProofHash = "",
                                                autoVerifiedAt = now,
                                                qrVerifiedAt = now,
                                                keyVersion = 1,
                                                updatedAt = now
                                            )
                                        )
                                    }
                                    qrScanResultMatched = true
                                } else {
                                    qrScanResultMatched = false
                                }
                            } else {
                                // Любой другой QR (Контакт / Привязка устройства / @username) идёт через единый UniversalQrRouter!
                                if (!isUniversalResolving) {
                                    showScanner = false
                                    isUniversalResolving = true
                                    scope.launch {
                                        val res = UniversalQrRouter.verifyAndResolve(context, rawQr)
                                        isUniversalResolving = false
                                        when (res) {
                                            is com.anongram.app.features.qr.domain.ResolvedQrTarget.Error -> {
                                                com.anongram.app.core.ui.AnonToastController.show(res.message, isLong = true)
                                            }
                                            else -> universalQrTarget = res
                                        }
                                    }
                                }
                            }
                        }
                    )
                }
            }

            com.anongram.app.features.qr.ui.UniversalQrResultHost(
                isResolving = isUniversalResolving,
                resolvedTarget = universalQrTarget,
                onDismissTarget = { universalQrTarget = null },
                onAddContact = { contact ->
                    com.anongram.app.features.contacts.data.InMemoryContactRepository.upsertSavedContact(contact)
                },
                onOpenChatWithContact = { profile ->
                    scope.launch(Dispatchers.IO) {
                        com.anongram.app.features.chats.data.InMemoryChatListRepository().findOrCreateDirectChat(
                            name = profile.displayName,
                            fingerprint = profile.publicIdHex.ifBlank { profile.fingerprintHex }
                        )
                    }
                    universalQrTarget = null
                    onBack()
                },
                onShowContactQr = {
                    universalQrTarget = null
                    showMyQrScreen = true
                },
                modifier = Modifier.zIndex(30f)
            )

            // Нижняя 50% пружинная карточка результата сканирования QR с аватаркой и анимацией
            AnimatedVisibility(
                visible = qrScanResultMatched != null,
                enter = slideInVertically(
                    animationSpec = androidx.compose.animation.core.spring(
                        dampingRatio = 0.78f,
                        stiffness = androidx.compose.animation.core.Spring.StiffnessMediumLow
                    )
                ) { it } + fadeIn(),
                exit = slideOutVertically { it } + fadeOut(),
                modifier = Modifier.align(Alignment.BottomCenter).zIndex(25f)
            ) {
                val matched = qrScanResultMatched == true
                val contactAvatar = remember(cleanPeerId) {
                    com.anongram.app.features.contacts.data.InMemoryContactRepository.contactsFlow.value
                        .firstOrNull {
                            it.publicIdHex.equals(cleanPeerId, ignoreCase = true) ||
                                it.id.equals(cleanPeerId, ignoreCase = true)
                        }?.avatarUri
                }
                QrVerificationResultSheet(
                    peerPublicId = cleanPeerId,
                    peerName = peerName,
                    peerAvatarUri = contactAvatar,
                    safetyNumber60 = safetyNumber60,
                    isMatched = matched,
                    onDismiss = { qrScanResultMatched = null }
                )
            }
        }
    }

    if (showLearnMore) {
        AlertDialog(
            onDismissRequest = { showLearnMore = false },
            containerColor = scheme.surface,
            title = {
                Text(strings.learnMoreTitle, color = scheme.textPrimary, fontWeight = FontWeight.Bold)
            },
            text = {
                Text(
                    text = strings.learnMoreBody,
                    color = scheme.textSecondary,
                    fontSize = 14.sp,
                    lineHeight = 20.sp
                )
            },
            confirmButton = {
                TextButton(onClick = { showLearnMore = false }) {
                    Text(strings.close, color = scheme.accent, fontWeight = FontWeight.SemiBold)
                }
            }
        )
    }
}

@Composable
private fun VerificationStatusHero(status: VerificationUiStatus) {
    val scheme = LocalAnonGramScheme.current

    when (status) {
        VerificationUiStatus.VERIFYING -> {
            val inf = rememberInfiniteTransition(label = "verifyRing")
            val angle by inf.animateFloat(
                initialValue = 0f,
                targetValue = 360f,
                animationSpec = infiniteRepeatable(tween(2400, easing = LinearEasing), RepeatMode.Restart),
                label = "verifyDotAngle"
            )
            Box(modifier = Modifier.size(128.dp), contentAlignment = Alignment.Center) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val r = size.minDimension / 2f - 6.dp.toPx()
                    val cx = size.width / 2f
                    val cy = size.height / 2f
                    drawCircle(
                        color = scheme.textSecondary.copy(alpha = 0.45f),
                        radius = r,
                        style = Stroke(
                            width = 1.6.dp.toPx(),
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 12f), 0f)
                        )
                    )
                    // Бегущая точка по окружности
                    val rad = (angle - 90f) * (PI / 180.0)
                    val dx = cx + (r * cos(rad)).toFloat()
                    val dy = cy + (r * sin(rad)).toFloat()
                    drawCircle(
                        color = scheme.accent,
                        radius = 4.5.dp.toPx(),
                        center = Offset(dx, dy)
                    )
                    // Два минималистичных телефона в центре
                    val pw = 24.dp.toPx()
                    val ph = 42.dp.toPx()
                    val gap = 6.dp.toPx()
                    val leftX = cx - pw - gap / 2f
                    val rightX = cx + gap / 2f
                    val topY = cy - ph / 2f
                    drawRoundRect(
                        color = scheme.textPrimary,
                        topLeft = Offset(leftX, topY),
                        size = Size(pw, ph),
                        cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
                    )
                    drawRoundRect(
                        color = scheme.textPrimary,
                        topLeft = Offset(rightX, topY),
                        size = Size(pw, ph),
                        cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
                    )
                    drawRoundRect(
                        color = scheme.surface,
                        topLeft = Offset(leftX + 3.dp.toPx(), topY + 12.dp.toPx()),
                        size = Size(12.dp.toPx(), 6.dp.toPx()),
                        cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx())
                    )
                    drawRoundRect(
                        color = scheme.surface,
                        topLeft = Offset(rightX + 9.dp.toPx(), topY + 20.dp.toPx()),
                        size = Size(12.dp.toPx(), 6.dp.toPx()),
                        cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx())
                    )
                }
            }
        }

        VerificationUiStatus.VERIFIED -> {
            Box(modifier = Modifier.size(120.dp), contentAlignment = Alignment.Center) {
                Box(
                    modifier = Modifier
                        .size(108.dp)
                        .clip(CircleShape)
                        .background(scheme.accent.copy(alpha = 0.18f)),
                    contentAlignment = Alignment.Center
                ) {
                    Canvas(modifier = Modifier.size(72.dp)) {
                        val pw = 26.dp.toPx()
                        val ph = 46.dp.toPx()
                        val cx = size.width / 2f
                        val cy = size.height / 2f
                        drawRoundRect(
                            color = scheme.textPrimary,
                            topLeft = Offset(cx - pw * 0.85f, cy - ph * 0.42f),
                            size = Size(pw, ph),
                            cornerRadius = CornerRadius(5.dp.toPx(), 5.dp.toPx())
                        )
                        drawRoundRect(
                            color = scheme.card,
                            topLeft = Offset(cx - pw * 0.85f + 2.dp.toPx(), cy - ph * 0.42f + 2.dp.toPx()),
                            size = Size(pw - 4.dp.toPx(), ph - 4.dp.toPx()),
                            cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
                        )
                        drawRoundRect(
                            color = scheme.accent,
                            topLeft = Offset(cx - pw * 0.55f, cy - 6.dp.toPx()),
                            size = Size(14.dp.toPx(), 7.dp.toPx()),
                            cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx())
                        )
                        drawRoundRect(
                            color = scheme.textPrimary,
                            topLeft = Offset(cx - pw * 0.15f, cy - ph * 0.56f),
                            size = Size(pw, ph),
                            cornerRadius = CornerRadius(5.dp.toPx(), 5.dp.toPx())
                        )
                        drawRoundRect(
                            color = scheme.card,
                            topLeft = Offset(cx - pw * 0.15f + 2.dp.toPx(), cy - ph * 0.56f + 2.dp.toPx()),
                            size = Size(pw - 4.dp.toPx(), ph - 4.dp.toPx()),
                            cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
                        )
                        drawRoundRect(
                            color = scheme.accent,
                            topLeft = Offset(cx + 4.dp.toPx(), cy - 12.dp.toPx()),
                            size = Size(13.dp.toPx(), 7.dp.toPx()),
                            cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx())
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(6.dp)
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(scheme.accent)
                        .border(2.5.dp, scheme.background, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Lock,
                        contentDescription = null,
                        tint = scheme.onAccent,
                        modifier = Modifier.size(19.dp)
                    )
                }
            }
        }

        VerificationUiStatus.PENDING -> {
            Box(
                modifier = Modifier
                    .size(92.dp)
                    .clip(CircleShape)
                    .background(scheme.card),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Outlined.AccessTime,
                    contentDescription = null,
                    tint = scheme.textSecondary,
                    modifier = Modifier.size(54.dp)
                )
            }
        }

        VerificationUiStatus.FAILED, VerificationUiStatus.KEY_CHANGED -> {
            Box(
                modifier = Modifier
                    .size(92.dp)
                    .clip(CircleShape)
                    .background(scheme.card)
                    .border(1.5.dp, scheme.accent.copy(alpha = 0.5f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Outlined.WarningAmber,
                    contentDescription = null,
                    tint = scheme.accent,
                    modifier = Modifier.size(48.dp)
                )
            }
        }
    }
}
