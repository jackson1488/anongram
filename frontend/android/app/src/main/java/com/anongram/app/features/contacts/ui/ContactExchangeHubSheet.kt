package com.anongram.app.features.contacts.ui

import android.widget.Toast
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.BluetoothSearching
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.SwipeDismissBottomSheetContainer
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import com.anongram.app.features.contacts.common.Contact
import com.anongram.app.features.nearby.i18n.NearbyI18n
import com.anongram.app.features.nearby.ui.NearbyExchangePanel
import com.anongram.app.features.qr.domain.ResolvedQrTarget
import com.anongram.app.features.qr.domain.UniversalQrRouter
import com.anongram.app.features.qr.domain.VerifiedContactProfile
import com.anongram.app.features.qr.ui.UniversalQrResultHost
import com.anongram.app.features.settings.qr.ui.MyQrCodeScreen
import com.anongram.app.features.settings.qr.ui.QrCameraScannerScreen
import com.anongram.app.features.settings.qr.ui.components.FullscreenQrCodeDialog
import com.anongram.app.features.settings.qr.ui.components.QrCodeCard
import com.anongram.app.features.settings.qr.ui.components.QrThemePalette
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

enum class ContactExchangeTab {
    MY_QR,
    SCANNER,
    NEARBY
}

/**
 * Автономный модульный хаб обмена контактами (`features/contacts/`):
 * - Переиспользуется и наследуется модулями Контактов, Чатов и Профиля;
 * - Объединяет:
 *   1) Мой QR-код по публичному ключу (тап открывает на весь экран / полный MyQr с палитрой и сохранением);
 *   2) Сканер QR + выбор фото из Галереи (`showGalleryButton = true`);
 *   3) Локальный офлайн-обмен «Устройства поблизости» (BLE + Wi-Fi NSD/TCP с 4-значным SAS);
 * - Результат любого способа сразу открывает свайпаемую карточку [QrContactPreviewSheet]
 *   с мгновенным переходом в чат даже без обязательного сохранения контакта.
 */
@Composable
fun ContactExchangeHubSheet(
    initialTab: ContactExchangeTab = ContactExchangeTab.NEARBY,
    onDismiss: () -> Unit,
    onAddContact: (Contact) -> Unit,
    onOpenChatWithContact: (VerifiedContactProfile) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scheme = LocalAnonGramScheme.current
    val strings = NearbyI18n.current
    val scope = rememberCoroutineScope()

    val vault = remember { KeystoreVault(context) }
    val identity = remember { vault.loadIdentity() }
    val cleanHandle = remember(identity) {
        (identity?.handle?.removePrefix("@")?.trim()
            ?.takeIf { it.isNotBlank() && !it.equals("ANONGRAM", true) && !it.equals("ANON", true) }
            ?: vault.loadHandle()?.removePrefix("@")?.trim()
                ?.takeIf { it.isNotBlank() && !it.equals("ANONGRAM", true) && !it.equals("ANON", true) })
            .orEmpty()
    }
    val publicKeyHex = identity?.masterVkHex ?: identity?.publicId ?: "8f91c2a0b47d12e8903fa12b94c8e391"
    val qrTheme = remember { QrThemePalette.getSavedTheme(context) }

    var activeTab by remember(initialTab) { mutableStateOf(initialTab) }
    var showFullMyQr by remember { mutableStateOf(false) }
    var showScanner by remember { mutableStateOf(initialTab == ContactExchangeTab.SCANNER) }
    var isFullscreenQr by remember { mutableStateOf(false) }
    var isResolvingQr by remember { mutableStateOf(false) }
    var resolvedTarget by remember { mutableStateOf<ResolvedQrTarget?>(null) }

    BackHandler(enabled = showFullMyQr || showScanner || isFullscreenQr || resolvedTarget != null) {
        when {
            resolvedTarget != null -> resolvedTarget = null
            isFullscreenQr -> isFullscreenQr = false
            showScanner -> {
                showScanner = false
                if (initialTab == ContactExchangeTab.SCANNER) onDismiss()
            }
            showFullMyQr -> showFullMyQr = false
        }
    }

    fun handleQrRaw(rawQr: String) {
        if (isResolvingQr) return
        showScanner = false
        isResolvingQr = true
        scope.launch {
            val res = UniversalQrRouter.verifyAndResolve(context, rawQr)
            isResolvingQr = false
            when (res) {
                is ResolvedQrTarget.Error -> {
                    Toast.makeText(context, res.message, Toast.LENGTH_LONG).show()
                }
                else -> resolvedTarget = res
            }
        }
    }

    Box(modifier = modifier.zIndex(40f)) {
        SwipeDismissBottomSheetContainer(
            onDismiss = onDismiss,
            canDismiss = !showScanner && !showFullMyQr && !isFullscreenQr && resolvedTarget == null,
            maxHeight = 650.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = strings.exchangeTitle,
                    color = scheme.textPrimary,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    text = strings.exchangeSubtitle,
                    color = scheme.textSecondary,
                    fontSize = 12.5.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )

                // Переключатель 3 режимов обмена
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val tabs = listOf(
                        Triple(ContactExchangeTab.NEARBY, Icons.AutoMirrored.Outlined.BluetoothSearching, strings.tabNearby),
                        Triple(ContactExchangeTab.MY_QR, Icons.Outlined.QrCode2, strings.tabMyQr),
                        Triple(ContactExchangeTab.SCANNER, Icons.Outlined.QrCodeScanner, strings.tabScanQr)
                    )
                    tabs.forEach { (tab, icon, label) ->
                        val selected = activeTab == tab
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(20.dp))
                                .background(if (selected) scheme.accent else scheme.card)
                                .border(
                                    1.dp,
                                    if (selected) scheme.accent else scheme.cardBorder,
                                    RoundedCornerShape(20.dp)
                                )
                                .clickable {
                                    activeTab = tab
                                    if (tab == ContactExchangeTab.SCANNER) {
                                        showScanner = true
                                    }
                                }
                                .padding(horizontal = 8.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Icon(
                                imageVector = icon,
                                contentDescription = null,
                                tint = if (selected) scheme.onAccent else scheme.accent,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.size(5.dp))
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

                when (activeTab) {
                    ContactExchangeTab.NEARBY -> {
                        NearbyExchangePanel(
                            onContactConfirmed = { profile ->
                                resolvedTarget = ResolvedQrTarget.ContactProfile(profile)
                            }
                        )
                    }

                    ContactExchangeTab.MY_QR -> {
                        var rotSlot by remember { mutableLongStateOf(System.currentTimeMillis() / 10_000L) }
                        LaunchedEffect(Unit) {
                            while (isActive) {
                                delay(1_000L)
                                val next = System.currentTimeMillis() / 10_000L
                                if (next != rotSlot) rotSlot = next
                            }
                        }
                        val payload = remember(publicKeyHex, cleanHandle, rotSlot) {
                            UniversalQrRouter.buildUserQrPayload(
                                publicKeyHex = publicKeyHex,
                                handle = cleanHandle.takeIf { it.isNotBlank() },
                                slot10s = rotSlot
                            )
                        }
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            QrCodeCard(
                                handleText = if (cleanHandle.isNotBlank()) "@${cleanHandle.uppercase()}" else "",
                                publicKeyHex = publicKeyHex,
                                qrPayload = payload,
                                qrColor = qrTheme.color,
                                onClick = { isFullscreenQr = true }
                            )
                            Text(
                                text = strings.openFullscreenQrHint,
                                color = scheme.textMuted,
                                fontSize = 11.5.sp,
                                textAlign = TextAlign.Center
                            )
                            Button(
                                onClick = { showFullMyQr = true },
                                shape = RoundedCornerShape(22.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = scheme.accent,
                                    contentColor = scheme.onAccent
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(46.dp)
                            ) {
                                Text(strings.tabMyQr, fontWeight = FontWeight.Bold)
                            }
                        }
                    }

                    ContactExchangeTab.SCANNER -> {
                        Button(
                            onClick = { showScanner = true },
                            shape = RoundedCornerShape(22.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = scheme.accent,
                                contentColor = scheme.onAccent
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                        ) {
                            Text(strings.tabScanQr, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }

        if (showFullMyQr) {
            MyQrCodeScreen(
                handle = cleanHandle,
                publicKeyHex = publicKeyHex,
                onClose = { showFullMyQr = false },
                onOpenScanner = {
                    showFullMyQr = false
                    showScanner = true
                }
            )
        }

        if (showScanner) {
            QrCameraScannerScreen(
                onBack = {
                    showScanner = false
                    activeTab = ContactExchangeTab.NEARBY
                },
                isScanningPaused = isResolvingQr || resolvedTarget != null,
                showGalleryButton = true,
                onQrDetected = ::handleQrRaw
            )
        }

        if (isFullscreenQr) {
            val payload = UniversalQrRouter.buildUserQrPayload(
                publicKeyHex = publicKeyHex,
                handle = cleanHandle.takeIf { it.isNotBlank() }
            )
            FullscreenQrCodeDialog(
                qrPayload = payload,
                primaryLabel = if (cleanHandle.isNotBlank()) "@${cleanHandle.uppercase()}" else UniversalQrRouter.formatShortFingerprint(publicKeyHex),
                secondaryLabel = if (cleanHandle.isNotBlank()) "PK ${UniversalQrRouter.formatShortFingerprint(publicKeyHex)}" else "",
                qrColor = qrTheme.color,
                onDismiss = { isFullscreenQr = false }
            )
        }

        UniversalQrResultHost(
            isResolving = isResolvingQr,
            resolvedTarget = resolvedTarget,
            onDismissTarget = { resolvedTarget = null },
            onAddContact = onAddContact,
            onOpenChatWithContact = { profile ->
                resolvedTarget = null
                onDismiss()
                onOpenChatWithContact(profile)
            },
            onShowContactQr = {
                resolvedTarget = null
                activeTab = ContactExchangeTab.MY_QR
            }
        )
    }
}
