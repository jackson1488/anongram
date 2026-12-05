package com.anongram.app.features.contacts.ui

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.zIndex
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import com.anongram.app.features.contacts.common.Contact
import com.anongram.app.features.nearby.ui.NearbyExchangePanel
import com.anongram.app.features.qr.domain.ResolvedQrTarget
import com.anongram.app.features.qr.domain.UniversalQrRouter
import com.anongram.app.features.qr.domain.VerifiedContactProfile
import com.anongram.app.features.qr.ui.UniversalQrResultHost
import com.anongram.app.features.settings.qr.ui.MyQrCodeScreen
import com.anongram.app.features.settings.qr.ui.QrCameraScannerScreen
import kotlinx.coroutines.launch

enum class ContactExchangeTab {
    MY_QR,
    SCANNER,
    NEARBY
}

/**
 * Полноэкранный модульный хаб оффлайн-обмена контактами (`features/contacts/`):
 * - В режиме `NEARBY` разворачивается на весь экран с GLSL-радаром «Двойная Волна» (`NearbyExchangePanel`);
 * - Прямо внутри Bluetooth-экрана доступны мгновенный QR-сканер (фолбэк + галерея) и «Мой оффлайн QR»;
 * - При обнаружении контакта открывается свайпаемая карточка [QrContactPreviewSheet].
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
    val publicKeyHex = identity?.publicId?.takeIf { it.isNotBlank() }
        ?: identity?.masterVkHex?.takeIf { it.isNotBlank() }
        ?: "8f91c2a0b47d12e8903fa12b94c8e391"

    var showFullMyQr by remember(initialTab) { mutableStateOf(initialTab == ContactExchangeTab.MY_QR) }
    var showScanner by remember(initialTab) { mutableStateOf(initialTab == ContactExchangeTab.SCANNER) }
    var isResolvingQr by remember { mutableStateOf(false) }
    var resolvedTarget by remember { mutableStateOf<ResolvedQrTarget?>(null) }

    BackHandler(enabled = true) {
        when {
            resolvedTarget != null -> resolvedTarget = null
            showScanner -> {
                showScanner = false
                if (initialTab == ContactExchangeTab.SCANNER) onDismiss()
            }
            showFullMyQr -> {
                showFullMyQr = false
                if (initialTab == ContactExchangeTab.MY_QR) onDismiss()
            }
            else -> onDismiss()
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

    Box(modifier = modifier.fillMaxSize().zIndex(40f)) {
        // 1. Полноэкранный радар Bluetooth / Wi-Fi с волной и встроенным фолбэком на QR-сканер
        NearbyExchangePanel(
            onContactConfirmed = { profile ->
                resolvedTarget = ResolvedQrTarget.ContactProfile(profile)
            },
            onClose = onDismiss,
            onOpenQrScanner = { showScanner = true },
            onOpenMyQr = { showFullMyQr = true },
            modifier = Modifier.fillMaxSize()
        )

        // 2. Полноэкранный Мой оффлайн QR (вызывается из кнопки фолбэка или при initialTab = MY_QR)
        if (showFullMyQr) {
            MyQrCodeScreen(
                handle = cleanHandle,
                publicKeyHex = publicKeyHex,
                onClose = {
                    showFullMyQr = false
                    if (initialTab == ContactExchangeTab.MY_QR) onDismiss()
                },
                onOpenScanner = {
                    showFullMyQr = false
                    showScanner = true
                }
            )
        }

        // 3. Полноэкранный сканер QR + Галерея (фолбэк в разделе контактов и при initialTab = SCANNER)
        if (showScanner) {
            QrCameraScannerScreen(
                onBack = {
                    showScanner = false
                    if (initialTab == ContactExchangeTab.SCANNER) onDismiss()
                },
                isScanningPaused = isResolvingQr || resolvedTarget != null,
                showGalleryButton = true,
                onQrDetected = ::handleQrRaw
            )
        }

        // 4. Результат оффлайн-QR или Bluetooth обмена -> карточка предпросмотра контакта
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
                showFullMyQr = true
            }
        )
    }
}
