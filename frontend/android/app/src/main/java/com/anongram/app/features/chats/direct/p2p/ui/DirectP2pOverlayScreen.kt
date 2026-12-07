package com.anongram.app.features.chats.direct.p2p.ui

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material.icons.outlined.WifiTethering
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.anongram.app.core.db.schema.p2p.P2pDbDao
import com.anongram.app.core.db.schema.p2p.P2pMessageRow
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.AnonGramScreenSurface
import com.anongram.app.core.ui.safeNavigationBarPadding
import com.anongram.app.core.ui.safeStatusBarPadding
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import com.anongram.app.features.chats.direct.p2p.DirectP2pTransport
import com.anongram.app.features.chats.direct.p2p.P2pConnectionState
import com.anongram.app.features.chats.direct.p2p.i18n.DirectP2pI18n
import com.anongram.app.features.chats.direct.verification.SafetyNumberGenerator
import com.anongram.app.features.qr.domain.QrScanPayload
import com.anongram.app.features.qr.domain.UniversalQrRouter
import com.anongram.app.features.settings.qr.ui.QrCameraScannerScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Полноэкранный Direct P2P-чат (открывается снизу-вверх и закрывается сверху-вниз из обычного чата).
 * - Работает напрямую без сервера (LAN TCP + E2EE AES-256-GCM);
 * - Изолированная БД (`p2p_messages`) — не смешивается с обычным Direct-чатом;
 * - Явная пометка `P2P` на клиенте;
 * - Подключение через универсальный QR-сканер (камера + галерея).
 */
@Composable
fun DirectP2pOverlayScreen(
    peerPublicId: String,
    peerName: String,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scheme = LocalAnonGramScheme.current
    val strings = DirectP2pI18n.current
    val scope = rememberCoroutineScope()

    val myPublicId = remember {
        KeystoreVault(context).loadIdentity()?.publicId?.trim()?.lowercase().orEmpty()
    }
    val p2pChatId = remember(peerPublicId) { P2pDbDao.p2pChatIdForPeer(peerPublicId) }
    val transport = remember(peerPublicId, myPublicId) {
        DirectP2pTransport(
            myPublicIdHex = myPublicId,
            peerPublicIdHex = peerPublicId,
            peerTitle = peerName
        )
    }

    val p2pStatus by transport.status.collectAsState()
    var messages by remember(p2pChatId) { mutableStateOf<List<P2pMessageRow>>(emptyList()) }
    var inputText by remember { mutableStateOf("") }
    var showQrDialog by remember { mutableStateOf(false) }
    var showScanner by remember { mutableStateOf(false) }

    val listState = rememberLazyListState()

    DisposableEffect(transport) {
        transport.startListening()
        onDispose { transport.close() }
    }

    LaunchedEffect(p2pChatId) {
        messages = withContext(Dispatchers.IO) { P2pDbDao.loadMessages(p2pChatId) }
        P2pDbDao.updates.collect { updatedId ->
            if (updatedId == p2pChatId) {
                messages = withContext(Dispatchers.IO) { P2pDbDao.loadMessages(p2pChatId) }
            }
        }
    }

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.lastIndex)
        }
    }

    BackHandler {
        if (showScanner) showScanner = false
        else if (showQrDialog) showQrDialog = false
        else onClose()
    }

    AnonGramScreenSurface(modifier = modifier.fillMaxSize()) {
        Box(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .imePadding()
            ) {
                // Шапка Direct P2P с явным бейджем `P2P`
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .clip(CircleShape)
                            .background(scheme.card)
                            .border(0.6.dp, scheme.islandBorder, CircleShape)
                            .clickable(onClick = onClose),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Filled.KeyboardArrowDown,
                            contentDescription = strings.back,
                            tint = scheme.textPrimary,
                            modifier = Modifier.size(24.dp)
                        )
                    }

                    Spacer(modifier = Modifier.width(10.dp))

                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = peerName,
                                color = scheme.textPrimary,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(scheme.accent.copy(alpha = 0.18f))
                                    .border(0.6.dp, scheme.accent.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
                                    .padding(horizontal = 7.dp, vertical = 2.dp)
                            ) {
                                Text(
                                    text = strings.badgeP2p,
                                    color = scheme.accent,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                        val sub = when (p2pStatus.state) {
                            P2pConnectionState.CONNECTED -> strings.subtitleConnected(p2pStatus.remoteEndpoint)
                            P2pConnectionState.LISTENING -> strings.subtitleListening(p2pStatus.localEndpoint)
                            P2pConnectionState.IDLE -> strings.subtitleWaiting
                        }
                        Text(
                            text = sub,
                            color = if (p2pStatus.state == P2pConnectionState.CONNECTED) scheme.accent else scheme.textSecondary,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    IconButton(onClick = { showQrDialog = true }) {
                        Icon(
                            imageVector = Icons.Outlined.QrCode2,
                            contentDescription = strings.showMyQr,
                            tint = scheme.textPrimary
                        )
                    }
                    IconButton(onClick = { showScanner = true }) {
                        Icon(
                            imageVector = Icons.Outlined.QrCodeScanner,
                            contentDescription = strings.scanPeerQr,
                            tint = scheme.textPrimary
                        )
                    }
                    if (messages.isNotEmpty()) {
                        IconButton(
                            onClick = {
                                scope.launch(Dispatchers.IO) {
                                    P2pDbDao.clearHistory(p2pChatId)
                                }
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.DeleteSweep,
                                contentDescription = strings.clearHistory,
                                tint = scheme.textSecondary
                            )
                        }
                    }
                }

                // Список P2P-сообщений или пустое состояние
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    if (messages.isEmpty()) {
                        Column(
                            modifier = Modifier
                                .align(Alignment.Center)
                                .padding(horizontal = 28.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(72.dp)
                                    .clip(CircleShape)
                                    .background(scheme.card)
                                    .border(0.7.dp, scheme.islandBorder, CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.WifiTethering,
                                    contentDescription = null,
                                    tint = scheme.accent,
                                    modifier = Modifier.size(34.dp)
                                )
                            }
                            Spacer(modifier = Modifier.height(14.dp))
                            Text(
                                text = strings.emptyTitle,
                                color = scheme.textPrimary,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = strings.emptySubtitle,
                                color = scheme.textSecondary,
                                fontSize = 13.sp,
                                lineHeight = 19.sp,
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(18.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(22.dp))
                                        .background(scheme.card)
                                        .border(0.7.dp, scheme.islandBorder, RoundedCornerShape(22.dp))
                                        .clickable { showQrDialog = true }
                                        .padding(horizontal = 16.dp, vertical = 10.dp)
                                ) {
                                    Text(strings.showMyQr, color = scheme.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                                }
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(22.dp))
                                        .background(scheme.accent)
                                        .clickable { showScanner = true }
                                        .padding(horizontal = 16.dp, vertical = 10.dp)
                                ) {
                                    Text(strings.scanPeerQr, color = scheme.onAccent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    } else {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            items(messages, key = { it.messageId }) { msg ->
                                P2pMessageBubble(msg = msg)
                            }
                        }
                    }
                }

                // Нижняя капсульная панель ввода P2P
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(24.dp))
                            .background(scheme.card)
                            .border(0.7.dp, scheme.islandBorder, RoundedCornerShape(24.dp))
                            .padding(horizontal = 16.dp, vertical = 12.dp)
                    ) {
                        if (inputText.isEmpty()) {
                            Text(
                                text = strings.inputPlaceholder,
                                color = scheme.textMuted,
                                fontSize = 15.sp
                            )
                        }
                        BasicTextField(
                            value = inputText,
                            onValueChange = { inputText = it },
                            textStyle = TextStyle(
                                color = scheme.textPrimary,
                                fontSize = 15.sp
                            ),
                            cursorBrush = SolidColor(scheme.accent),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Box(
                        modifier = Modifier
                            .size(46.dp)
                            .clip(CircleShape)
                            .background(if (inputText.isNotBlank()) scheme.accent else scheme.card)
                            .border(0.7.dp, scheme.islandBorder, CircleShape)
                            .clickable(enabled = inputText.isNotBlank()) {
                                val toSend = inputText
                                inputText = ""
                                transport.sendMessage(toSend)
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Send,
                            contentDescription = "Send",
                            tint = if (inputText.isNotBlank()) scheme.onAccent else scheme.textMuted,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            var universalQrTarget by remember { mutableStateOf<com.anongram.app.features.qr.domain.ResolvedQrTarget?>(null) }
            var universalQrResolving by remember { mutableStateOf(false) }

            if (showScanner) {
                Box(modifier = Modifier.fillMaxSize().zIndex(20f)) {
                    QrCameraScannerScreen(
                        onBack = { showScanner = false },
                        showGalleryButton = true,
                        onQrDetected = { rawQr ->
                            showScanner = false
                            val parsed = UniversalQrRouter.parse(rawQr)
                            if (parsed is QrScanPayload.DirectP2pOffer) {
                                transport.connectToPeer(parsed.host, parsed.port) { ok ->
                                    scope.launch(Dispatchers.Main) {
                                        com.anongram.app.core.ui.AnonToastController.show(if (ok) strings.connectedToast else strings.connectFailedToast)
                                    }
                                }
                            } else {
                                // Любой другой QR AnonGram (локальный оффлайн-вход, онлайн-вход устройства, контакт)
                                // идёт через единый UniversalQrRouter!
                                universalQrResolving = true
                                scope.launch {
                                    val res = UniversalQrRouter.verifyAndResolve(context, rawQr)
                                    universalQrResolving = false
                                    when (res) {
                                        is com.anongram.app.features.qr.domain.ResolvedQrTarget.Error ->
                                            com.anongram.app.core.ui.AnonToastController.show(res.message, isLong = true)
                                        else -> universalQrTarget = res
                                    }
                                }
                            }
                        }
                    )
                }
            }

            if (universalQrResolving || universalQrTarget != null) {
                com.anongram.app.features.qr.ui.UniversalQrResultHost(
                    isResolving = universalQrResolving,
                    resolvedTarget = universalQrTarget,
                    onDismissTarget = { universalQrTarget = null },
                    modifier = Modifier.zIndex(30f)
                )
            }
        }
    }

    if (showQrDialog) {
        val qrBmp = remember(p2pStatus.qrUri) {
            if (p2pStatus.qrUri.isNotBlank()) {
                SafetyNumberGenerator.renderVerificationQrBitmap(p2pStatus.qrUri, 512)
            } else null
        }
        AlertDialog(
            onDismissRequest = { showQrDialog = false },
            containerColor = scheme.surface,
            title = {
                Text(strings.qrSheetTitle, color = scheme.textPrimary, fontWeight = FontWeight.Bold)
            },
            text = {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    if (qrBmp != null) {
                        Image(
                            bitmap = qrBmp.asImageBitmap(),
                            contentDescription = "P2P QR",
                            modifier = Modifier
                                .size(210.dp)
                                .clip(RoundedCornerShape(16.dp))
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                    }
                    if (p2pStatus.localEndpoint.isNotBlank()) {
                        Text(
                            text = p2pStatus.localEndpoint,
                            color = scheme.accent,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                    }
                    Text(
                        text = strings.qrSheetHint,
                        color = scheme.textSecondary,
                        fontSize = 12.sp,
                        textAlign = TextAlign.Center
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showQrDialog = false }) {
                    Text(strings.close, color = scheme.accent, fontWeight = FontWeight.SemiBold)
                }
            }
        )
    }
}

@Composable
private fun P2pMessageBubble(msg: P2pMessageRow) {
    val scheme = LocalAnonGramScheme.current
    val timeText = remember(msg.createdAt) {
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(msg.createdAt))
    }
    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = if (msg.isOutgoing) Alignment.CenterEnd else Alignment.CenterStart
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 290.dp)
                .clip(
                    RoundedCornerShape(
                        topStart = 18.dp,
                        topEnd = 18.dp,
                        bottomStart = if (msg.isOutgoing) 18.dp else 5.dp,
                        bottomEnd = if (msg.isOutgoing) 5.dp else 18.dp
                    )
                )
                .background(if (msg.isOutgoing) scheme.accent else scheme.card)
                .padding(horizontal = 13.dp, vertical = 8.dp)
        ) {
            Text(
                text = msg.body,
                color = if (msg.isOutgoing) scheme.onAccent else scheme.textPrimary,
                fontSize = 15.sp
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = if (msg.isOutgoing && msg.isDelivered) "$timeText ✓✓" else timeText,
                color = (if (msg.isOutgoing) scheme.onAccent else scheme.textSecondary).copy(alpha = 0.72f),
                fontSize = 10.sp,
                modifier = Modifier.align(Alignment.End)
            )
        }
    }
}
