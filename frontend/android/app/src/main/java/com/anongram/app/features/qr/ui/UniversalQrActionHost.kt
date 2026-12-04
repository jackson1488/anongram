package com.anongram.app.features.qr.ui

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.draw.clip
import com.anongram.app.core.ui.safeNavigationBarPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.features.auth.data.transfer.DeviceLinkCoordinator
import com.anongram.app.features.contacts.common.Contact
import com.anongram.app.features.qr.domain.ResolvedQrTarget
import com.anongram.app.features.qr.domain.UniversalQrRouter
import com.anongram.app.features.qr.domain.VerifiedContactProfile
import com.anongram.app.features.qr.domain.VerifiedDeviceSession
import com.anongram.app.features.qr.i18n.QrCenterI18n
import com.anongram.app.features.settings.security.data.PasscodeStore
import com.anongram.app.features.settings.security.ui.components.PasscodeLockOverlay
import com.anongram.app.features.settings.security.ui.components.PasscodeScreenMode
import kotlinx.coroutines.launch

/**
 * Централизованный хост обработки отсканированных QR-кодов (`features/qr/`):
 * Единая точка для сканера камеры и выбора фото из галереи (Настройки, Устройства, Главная, Контакты).
 */
@Composable
fun UniversalQrResultHost(
    isResolving: Boolean,
    resolvedTarget: ResolvedQrTarget?,
    onDismissTarget: () -> Unit,
    onAddContact: (Contact) -> Unit = {},
    onOpenChatWithContact: (VerifiedContactProfile) -> Unit = {},
    onShowContactQr: (VerifiedContactProfile) -> Unit = {},
    onDeviceLinkedSuccess: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scheme = LocalAnonGramScheme.current
    val strings = QrCenterI18n.current
    val scope = rememberCoroutineScope()

    var pinVerifiedForSessionId by remember { mutableStateOf<String?>(null) }
    var isLinkingBusy by remember { mutableStateOf(false) }

    Box(modifier = modifier.fillMaxSize().zIndex(90f)) {
        AnimatedVisibility(
            visible = isResolving,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.Center)
        ) {
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = scheme.surface,
                shadowElevation = 14.dp
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    CircularProgressIndicator(color = scheme.accent)
                    Text(strings.checkingQr, color = scheme.textPrimary, fontSize = 13.5.sp)
                }
            }
        }

        val verifyTarget = resolvedTarget as? ResolvedQrTarget.EncryptionVerification
        AnimatedVisibility(
            visible = verifyTarget != null,
            enter = slideInVertically(
                animationSpec = androidx.compose.animation.core.spring(
                    dampingRatio = 0.78f,
                    stiffness = androidx.compose.animation.core.Spring.StiffnessMediumLow
                )
            ) { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter)
        ) {
            if (verifyTarget != null) {
                com.anongram.app.features.chats.direct.verification.ui.QrVerificationResultSheet(
                    peerPublicId = verifyTarget.peerPublicId,
                    peerName = verifyTarget.peerName,
                    peerAvatarUri = verifyTarget.peerAvatarUri,
                    safetyNumber60 = verifyTarget.safetyNumber60,
                    isMatched = verifyTarget.isMatched,
                    onDismiss = onDismissTarget
                )
            }
        }

        val contactTarget = resolvedTarget as? ResolvedQrTarget.ContactProfile
        AnimatedVisibility(
            visible = contactTarget != null,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut()
        ) {
            if (contactTarget != null) {
                QrContactPreviewSheet(
                    profile = contactTarget.profile,
                    onAddToContacts = onAddContact,
                    onWriteMessage = { profile ->
                        onDismissTarget()
                        onOpenChatWithContact(profile)
                    },
                    onShowQrCode = { profile ->
                        onDismissTarget()
                        onShowContactQr(profile)
                    },
                    onDismiss = onDismissTarget
                )
            }
        }

        val deviceTarget = resolvedTarget as? ResolvedQrTarget.DeviceLink
        val needsPin = deviceTarget != null &&
            PasscodeStore.isPasscodeEnabled(context) &&
            PasscodeStore.isQrPinCheckEnabled(context) &&
            pinVerifiedForSessionId != deviceTarget.session.parsed.sessionId

        AnimatedVisibility(
            visible = deviceTarget != null && needsPin,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
            modifier = Modifier.zIndex(90f)
        ) {
            if (deviceTarget != null) {
                PasscodeLockOverlay(
                    mode = PasscodeScreenMode.UNLOCK,
                    subtitleOverride = strings.qrPinPromptTitle,
                    allowBack = true,
                    onSuccess = {
                        pinVerifiedForSessionId = deviceTarget.session.parsed.sessionId
                    },
                    onBack = {
                        scope.launch {
                            DeviceLinkCoordinator.rejectQrLink(context, deviceTarget.session.parsed.sessionId)
                        }
                        onDismissTarget()
                    }
                )
            }
        }

        AnimatedVisibility(
            visible = deviceTarget != null && !needsPin,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut()
        ) {
            if (deviceTarget != null) {
                val sess: VerifiedDeviceSession = deviceTarget.session
                QrDeviceConfirmSheet(
                    session = sess,
                    isBusy = isLinkingBusy,
                    onApprove = { includeChats, acceptSecretChats, acceptCalls ->
                        isLinkingBusy = true
                        scope.launch {
                            val res = DeviceLinkCoordinator.approveQrLink(
                                context = context,
                                parsed = sess.parsed,
                                includeChatsHistory = includeChats,
                                acceptSecretChats = acceptSecretChats,
                                acceptCalls = acceptCalls,
                                localRegionLabel = sess.approxLocationLabel,
                                localLat = sess.approxLat,
                                localLon = sess.approxLon
                            )
                            isLinkingBusy = false
                            res.fold(
                                onSuccess = {
                                    pinVerifiedForSessionId = null
                                    onDismissTarget()
                                    Toast.makeText(context, strings.linkSuccessToast, Toast.LENGTH_SHORT).show()
                                    onDeviceLinkedSuccess()
                                },
                                onFailure = { err ->
                                    Toast.makeText(
                                        context,
                                        err.localizedMessage ?: "QR link failed",
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                            )
                        }
                    },
                    onReject = {
                        scope.launch {
                            DeviceLinkCoordinator.rejectQrLink(context, sess.parsed.sessionId)
                            pinVerifiedForSessionId = null
                            onDismissTarget()
                            Toast.makeText(context, strings.linkRejectedToast, Toast.LENGTH_SHORT).show()
                        }
                    }
                )
            }
        }
    }
}
