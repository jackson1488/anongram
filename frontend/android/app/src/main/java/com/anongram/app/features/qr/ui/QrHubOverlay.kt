package com.anongram.app.features.qr.ui

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.People
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.security.MessageDigest
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.safeNavigationBarPadding
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import com.anongram.app.features.contacts.common.Contact
import com.anongram.app.features.qr.domain.ResolvedQrTarget
import com.anongram.app.features.qr.domain.UniversalQrRouter
import com.anongram.app.features.qr.domain.VerifiedContactProfile
import com.anongram.app.features.qr.i18n.QrCenterI18n
import com.anongram.app.features.settings.qr.i18n.QrI18n
import com.anongram.app.features.settings.qr.ui.QrCameraScannerScreen
import com.anongram.app.features.settings.qr.ui.components.FullscreenQrCodeDialog
import com.anongram.app.features.settings.qr.ui.components.QrCodeCard
import com.anongram.app.features.settings.qr.ui.components.QrThemePalette
import kotlinx.coroutines.launch

/**
 * Центральный минималистичный QR-хаб Главного меню (`features/qr/`):
 * - Открывается плавно снизу вверх и закрывается сверху вниз;
 * - Показывает чистый безупречный QR профиля пользователя без лишнего визуального шума;
 * - Кнопка «Сканировать QR» открывает единый универсальный сканер [QrCameraScannerScreen] + [UniversalQrRouter].
 */
@Composable
fun QrHubOverlay(
    onClose: () -> Unit,
    onOpenContacts: () -> Unit,
    onAddContact: (Contact) -> Unit = {},
    onOpenChatWithContact: (VerifiedContactProfile) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scheme = LocalAnonGramScheme.current
    val centerStrings = QrCenterI18n.current
    val qrStrings = QrI18n.current
    val scope = rememberCoroutineScope()

    val vault = remember { KeystoreVault(context) }
    val identity = remember { vault.loadIdentity() }
    val handle = remember(identity) {
        (identity?.handle?.removePrefix("@")?.trim()
            ?.takeIf { it.isNotBlank() && !it.equals("ANONGRAM", true) && !it.equals("ANON", true) }
            ?: vault.loadHandle()?.removePrefix("@")?.trim()
                ?.takeIf { it.isNotBlank() && !it.equals("ANONGRAM", true) && !it.equals("ANON", true) })
            .orEmpty()
    }
    val publicKeyHex = identity?.publicId?.takeIf { it.isNotBlank() }
        ?: identity?.masterVkHex?.takeIf { it.isNotBlank() }
        ?: "8f91c2a0b47d12e8903fa12b94c8e391"
    val myDisplayName = remember(identity) {
        identity?.nickname?.trim()?.takeIf { it.isNotBlank() }.orEmpty()
    }
    val qrTheme = remember { QrThemePalette.getSavedTheme(context) }

    var showScanner by remember { mutableStateOf(false) }
    var isFullscreenQr by remember { mutableStateOf(false) }
    var isResolving by remember { mutableStateOf(false) }
    var resolvedTarget by remember { mutableStateOf<ResolvedQrTarget?>(null) }

    fun handleQrRaw(rawQr: String) {
        if (isResolving) return
        showScanner = false
        isResolving = true
        scope.launch {
            val res = UniversalQrRouter.verifyAndResolve(context, rawQr)
            isResolving = false
            when (res) {
                is ResolvedQrTarget.Error -> {
                    com.anongram.app.core.ui.AnonToastController.show(res.message, isLong = true)
                }
                else -> resolvedTarget = res
            }
        }
    }

    BackHandler {
        when {
            resolvedTarget != null -> resolvedTarget = null
            showScanner -> showScanner = false
            else -> onClose()
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        // Чистая главная карточка QR
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(scheme.overlayScrim)
                .clickable(onClick = onClose),
            contentAlignment = Alignment.BottomCenter
        ) {
            Surface(
                shape = RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp),
                color = scheme.surface,
                border = BorderStroke(1.dp, scheme.islandBorder),
                shadowElevation = 22.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = false, onClick = {})
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .safeNavigationBarPadding()
                        .padding(horizontal = 22.dp, vertical = 18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(
                        modifier = Modifier
                            .width(44.dp)
                            .height(4.dp)
                            .clip(CircleShape)
                            .background(scheme.divider)
                    )

                    Spacer(modifier = Modifier.height(14.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = qrStrings.myQrCode,
                            fontWeight = FontWeight.Bold,
                            color = scheme.textPrimary,
                            fontSize = 18.sp
                        )
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(scheme.card)
                                .clickable(onClick = onClose),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = qrStrings.close,
                                tint = scheme.textSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(18.dp))

                    val pid = publicKeyHex
                    LaunchedEffect(Unit) {
                        com.anongram.app.features.settings.privacy.data.PrivacyPolicyStore.load(context)
                        com.anongram.app.features.profile.data.ProfileMetaStore.ensureLoaded(context)
                    }
                    val metaProfile by com.anongram.app.features.profile.data.ProfileMetaStore.profileFlow.collectAsState()
                    val activeAvatarSpec = com.anongram.app.features.profile.avatar.ProfileAvatarStore
                        .encodeContactAvatarSpec(
                            com.anongram.app.features.profile.avatar.ProfileAvatarStore.avatar.value
                        )
                    val ownBio = remember(metaProfile) {
                        val prefs = context.getSharedPreferences("anongram_account_settings", android.content.Context.MODE_PRIVATE)
                        (metaProfile?.bio?.takeIf { it.isNotBlank() } ?: prefs.getString("bio", null))
                            ?.trim()?.takeIf { it.isNotBlank() }
                    }
                    val ownBirthday = remember(metaProfile) {
                        val prefs = context.getSharedPreferences("anongram_account_settings", android.content.Context.MODE_PRIVATE)
                        (metaProfile?.birthday?.takeIf { it.isNotBlank() } ?: prefs.getString("birthday", null))
                            ?.trim()?.takeIf { it.isNotBlank() && !it.equals("null", true) }
                    }
                    val ownMasterSeed = remember { vault.resolveMasterSigningSeedHex() }
                    val btHintPair = remember {
                        if (!com.anongram.app.core.permissions.PermissionUtils.hasNearbyBluetoothPermissions(context)) {
                            null
                        } else {
                            runCatching {
                                val bm = context.applicationContext.getSystemService(android.content.Context.BLUETOOTH_SERVICE)
                                    as? android.bluetooth.BluetoothManager
                                val adapter = bm?.adapter
                                if (adapter?.isEnabled == true) {
                                    val mac = runCatching {
                                        adapter.address?.trim()?.takeIf {
                                            it.isNotBlank() && it != "02:00:00:00:00:00" &&
                                                android.bluetooth.BluetoothAdapter.checkBluetoothAddress(it)
                                        }
                                    }.getOrNull()
                                    "BT" to mac
                                } else null
                            }.getOrNull()
                        }
                    }
                    var rotSlot by remember { mutableLongStateOf(System.currentTimeMillis() / 10_000L) }
                    LaunchedEffect(Unit) {
                        while (isActive) {
                            delay(1_000L)
                            val next = System.currentTimeMillis() / 10_000L
                            if (next != rotSlot) rotSlot = next
                        }
                    }
                    val currentPayload = remember(pid, handle, myDisplayName, rotSlot, activeAvatarSpec, ownBio, ownBirthday, ownMasterSeed, btHintPair) {
                        UniversalQrRouter.buildUserQrPayload(
                            publicKeyHex = pid,
                            handle = handle.takeIf { it.isNotBlank() },
                            slot10s = rotSlot,
                            avatarSpec = activeAvatarSpec,
                            displayName = myDisplayName.takeIf { it.isNotBlank() },
                            masterVkHex = identity?.masterVkHex,
                            bio = ownBio,
                            offlineSignSeedHex = ownMasterSeed,
                            respectLocalPrivacy = true,
                            btBeaconCode = btHintPair?.first,
                            btMacHint = btHintPair?.second,
                            birthday = ownBirthday
                        )
                    }
                    QrCodeCard(
                        handleText = if (handle.isNotBlank()) "@$handle" else "",
                        publicKeyHex = pid,
                        qrPayload = currentPayload,
                        qrColor = qrTheme.color,
                        onClick = { isFullscreenQr = true }
                    )

                    Spacer(modifier = Modifier.height(20.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = { showScanner = true },
                            shape = RoundedCornerShape(24.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = scheme.accent,
                                contentColor = scheme.onAccent
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                        ) {
                            Icon(Icons.Outlined.QrCodeScanner, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(centerStrings.scanQrButton, fontWeight = FontWeight.Bold)
                        }

                        OutlinedButton(
                            onClick = onOpenContacts,
                            shape = RoundedCornerShape(24.dp),
                            border = BorderStroke(1.dp, scheme.islandBorder),
                            modifier = Modifier.height(48.dp)
                        ) {
                            Icon(Icons.Outlined.People, contentDescription = null, tint = scheme.accent, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(centerStrings.openContactsButton, color = scheme.textPrimary, fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }
        }

        // Единый сканер камеры (снизу вверх)
        AnimatedVisibility(
            visible = showScanner,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
            modifier = Modifier.zIndex(20f)
        ) {
            QrCameraScannerScreen(
                onBack = { showScanner = false },
                onOpenMyQr = { showScanner = false },
                onQrDetected = ::handleQrRaw
            )
        }

        if (isFullscreenQr) {
            val pid = identity?.publicId ?: publicKeyHex
            val fullScreenBio = remember {
                context.getSharedPreferences("anongram_account_settings", android.content.Context.MODE_PRIVATE)
                    .getString("bio", null)?.trim()?.takeIf { it.isNotBlank() }
            }
            val fullScreenSeed = remember { vault.resolveMasterSigningSeedHex() }
            val currentPayload = UniversalQrRouter.buildUserQrPayload(
                publicKeyHex = pid,
                handle = handle.takeIf { it.isNotBlank() },
                displayName = myDisplayName.takeIf { it.isNotBlank() },
                masterVkHex = identity?.masterVkHex,
                bio = fullScreenBio,
                offlineSignSeedHex = fullScreenSeed,
                respectLocalPrivacy = true
            )
            FullscreenQrCodeDialog(
                qrPayload = currentPayload,
                primaryLabel = if (handle.isNotBlank()) "@${handle.uppercase()}" else UniversalQrRouter.formatShortFingerprint(pid),
                secondaryLabel = if (handle.isNotBlank()) "PK ${UniversalQrRouter.formatShortFingerprint(pid)}" else "",
                qrColor = qrTheme.color,
                onDismiss = { isFullscreenQr = false }
            )
        }

        // Единый хост обработки результата (Контакты / Привязка устройств)
        UniversalQrResultHost(
            isResolving = isResolving,
            resolvedTarget = resolvedTarget,
            onDismissTarget = { resolvedTarget = null },
            onAddContact = onAddContact,
            onOpenChatWithContact = { profile ->
                onClose()
                onOpenChatWithContact(profile)
            },
            onShowContactQr = {
                resolvedTarget = null
            }
        )
    }
}
