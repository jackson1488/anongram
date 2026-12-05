package com.anongram.app.features.settings.qr.ui

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.security.MessageDigest
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.i18n.LanguageSettingsStore
import com.anongram.app.core.ui.safeNavigationBarPadding
import com.anongram.app.core.ui.safeStatusBarPadding
import com.anongram.app.features.settings.animations.data.AnimationsSettingsStore
import com.anongram.app.features.qr.domain.UniversalQrRouter
import com.anongram.app.features.settings.qr.i18n.QrI18n
import com.anongram.app.features.settings.qr.ui.components.FullscreenQrCodeDialog
import com.anongram.app.features.settings.qr.ui.components.QrCodeCard
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect
import dev.chrisbanes.haze.hazeSource
import com.anongram.app.features.settings.qr.ui.components.QrColorPaletteSheet
import com.anongram.app.features.settings.qr.ui.components.QrImageRenderer
import com.anongram.app.features.settings.qr.ui.components.QrThemeItem
import com.anongram.app.features.settings.qr.ui.components.QrThemePalette

/**
 * Экран собственного QR-кода профиля AnonGram (Скриншот 3).
 *
 * Особенности:
 * - По умолчанию палитры нет, крупный QR-код расположен строго в центре экрана;
 * - При открытии палитры карточка плавно сдвигается вверх к шапке, а палитра выезжает точно под карточкой (как на фото);
 * - Сохранение выбранного цвета в SharedPreferences — цвет сохраняется при перезаходе и не сбрасывается на дефолт;
 * - При системном жесте «Назад» — закрывается открытая палитра вместо закрытия экрана;
 * - Кнопка «Поделиться» отправляет ИСКЛЮЧИТЕЛЬНО текущий PNG-файл без текста и водяных знаков;
 * - Реальная генерация QR-кода ZXing со стелс-иконкой приложения (щит + самолётик) в центре;
 * - Премиальный iPhone Glass стиль оформления кнопок;
 * - Полная поддержка i18n локализации (русский / английский) через существующий LanguageSettingsStore.
 */
@Composable
fun MyQrCodeScreen(
    handle: String,
    publicKeyHex: String,
    onClose: () -> Unit,
    onOpenScanner: () -> Unit
) {
    val context = LocalContext.current
    val scheme = com.anongram.app.core.theme.LocalAnonGramScheme.current
    val currentLanguage by LanguageSettingsStore.language.collectAsState()
    val strings = remember(currentLanguage) { QrI18n.forLanguage(currentLanguage) }

    val vault = remember { com.anongram.app.features.auth.data.crypto.KeystoreVault(context) }
    val myIdentity = remember { vault.loadIdentity() }
    val isOwnQr = remember(myIdentity, publicKeyHex) {
        val raw = publicKeyHex.trim().removePrefix("dm_").removePrefix("0x")
        myIdentity != null && (
            raw.equals(myIdentity.publicId, ignoreCase = true) ||
                raw.equals(myIdentity.masterVkHex, ignoreCase = true)
            )
    }
    val effectivePublicId = remember(myIdentity, publicKeyHex, isOwnQr) {
        if (isOwnQr && !myIdentity?.publicId.isNullOrBlank()) {
            myIdentity!!.publicId
        } else {
            publicKeyHex.trim().removePrefix("dm_").removePrefix("0x")
        }
    }
    val cleanHandle = handle.removePrefix("@").trim()
        .takeIf { it.isNotBlank() && !it.equals("ANONGRAM", true) && !it.equals("ANON", true) && !it.equals("ПОЛЬЗОВАТЕЛЬ", true) }
        .orEmpty()
    var rotSlot by remember { mutableLongStateOf(System.currentTimeMillis() / 10_000L) }
    LaunchedEffect(Unit) {
        while (isActive) {
            delay(1_000L)
            val next = System.currentTimeMillis() / 10_000L
            if (next != rotSlot) rotSlot = next
        }
    }
    val ownDeviceSeed = remember(isOwnQr) { if (isOwnQr) vault.resolveMasterSigningSeedHex() else null }
    LaunchedEffect(Unit) {
        com.anongram.app.features.settings.privacy.data.PrivacyPolicyStore.load(context)
        com.anongram.app.features.profile.data.ProfileMetaStore.ensureLoaded(context)
    }
    val btHintPair = remember(isOwnQr) {
        if (!isOwnQr || !com.anongram.app.core.permissions.PermissionUtils.hasNearbyBluetoothPermissions(context)) {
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
    val metaProfile by com.anongram.app.features.profile.data.ProfileMetaStore.profileFlow.collectAsState()
    val ownBio = remember(metaProfile, isOwnQr) {
        if (isOwnQr) {
            val prefs = context.getSharedPreferences("anongram_account_settings", android.content.Context.MODE_PRIVATE)
            (metaProfile?.bio?.takeIf { it.isNotBlank() } ?: prefs.getString("bio", null))
                ?.trim()?.takeIf { it.isNotBlank() }
        } else null
    }
    val ownBirthday = remember(metaProfile, isOwnQr) {
        if (isOwnQr) {
            val prefs = context.getSharedPreferences("anongram_account_settings", android.content.Context.MODE_PRIVATE)
            (metaProfile?.birthday?.takeIf { it.isNotBlank() } ?: prefs.getString("birthday", null))
                ?.trim()?.takeIf { it.isNotBlank() && !it.equals("null", true) }
        } else null
    }
    val privacyPolicy by com.anongram.app.features.settings.privacy.data.PrivacyPolicyStore.state.collectAsState()
    val hideOwnAvatar = privacyPolicy.ruleOf(com.anongram.app.features.settings.privacy.data.PrivacyRuleKey.PROFILE_PHOTOS).audience ==
        com.anongram.app.features.settings.privacy.data.PrivacyAudience.NOBODY
    val hideOwnBio = privacyPolicy.ruleOf(com.anongram.app.features.settings.privacy.data.PrivacyRuleKey.BIO).audience ==
        com.anongram.app.features.settings.privacy.data.PrivacyAudience.NOBODY
    val hideOwnBirthday = privacyPolicy.ruleOf(com.anongram.app.features.settings.privacy.data.PrivacyRuleKey.BIRTHDAY).audience ==
        com.anongram.app.features.settings.privacy.data.PrivacyAudience.NOBODY
    val activeAvatarSpec = if (isOwnQr && !hideOwnAvatar) {
        val av = com.anongram.app.features.profile.avatar.ProfileAvatarStore.avatar.value
        com.anongram.app.features.profile.avatar.ProfileAvatarStore.encodeContactAvatarSpec(av)
            ?.takeIf { it.length <= 400 }
    } else null
    val ownDisplayName = if (isOwnQr) myIdentity?.nickname?.trim()?.takeIf { it.isNotBlank() } else null
    val qrPayload = remember(
        effectivePublicId,
        cleanHandle,
        ownDisplayName,
        rotSlot,
        activeAvatarSpec,
        hideOwnBio,
        ownBio,
        hideOwnBirthday,
        ownBirthday
    ) {
        UniversalQrRouter.buildUserQrPayload(
            publicKeyHex = effectivePublicId,
            handle = cleanHandle.takeIf { it.isNotBlank() },
            slot10s = rotSlot,
            avatarSpec = activeAvatarSpec,
            displayName = ownDisplayName,
            masterVkHex = if (isOwnQr) myIdentity?.masterVkHex else null,
            bio = if (hideOwnBio) null else ownBio,
            offlineSignSeedHex = ownDeviceSeed,
            respectLocalPrivacy = true,
            btBeaconCode = btHintPair?.first,
            btMacHint = btHintPair?.second,
            birthday = if (hideOwnBirthday) null else ownBirthday
        )
    }
    var isFullscreenQr by remember { mutableStateOf(false) }

    // Загрузка сохранённого пользователем цвета из хранилища (не сбрасывается при перезаходе)
    var selectedTheme by remember { mutableStateOf<QrThemeItem>(QrThemePalette.getSavedTheme(context)) }

    // По умолчанию палитра скрыта! (На чужом QR палитры вообще нет)
    var isPaletteVisible by remember { mutableStateOf(false) }

    val activeGradient = if (isOwnQr) {
        selectedTheme.gradient
    } else {
        listOf(
            scheme.surface,
            scheme.background,
            scheme.accent.copy(alpha = 0.24f)
        )
    }
    val activeQrColor = if (isOwnQr) selectedTheme.color else scheme.accent
    val pillForeground = if (isOwnQr) Color.White else scheme.textPrimary

    // При системном жесте "Назад" — закрываем палитру, не выходя из экрана
    BackHandler(enabled = isOwnQr && isPaletteVisible) {
        isPaletteVisible = false
    }

    // Плавное масштабирование карточки при открытии палитры
    val cardScale by animateFloatAsState(
        targetValue = if (isPaletteVisible) 0.94f else 1.0f,
        animationSpec = tween(durationMillis = 250),
        label = "QrCardScale"
    )
    val animState by AnimationsSettingsStore.state.collectAsState()
    val hazeState = remember { HazeState() }

    fun Modifier.qrGlassPill(shape: Shape): Modifier {
        val base = if (animState.glassBlurEnabled) {
            Modifier
                .clip(shape)
                .hazeEffect(
                    state = hazeState,
                    style = HazeStyle(
                        backgroundColor = selectedTheme.color,
                        tint = HazeTint(Color.White.copy(alpha = 0.16f)),
                        blurRadius = 18.dp,
                        noiseFactor = 0.02f
                    )
                )
        } else {
            Modifier
                .clip(shape)
                .background(Color.White.copy(alpha = 0.18f))
        }
        return this.then(base).border(1.2.dp, Color.White.copy(alpha = 0.24f), shape)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) {
                // Тап по фону закрывает открытую палитру и возвращает QR в центр
                if (isPaletteVisible) {
                    isPaletteVisible = false
                }
            }
    ) {
        // Фоновый градиент как источник для живого матового стекла кнопок
        Box(
            modifier = Modifier
                .fillMaxSize()
                .hazeSource(state = hazeState)
                .background(brush = Brush.verticalGradient(activeGradient))
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .safeStatusBarPadding()
                .padding(horizontal = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // 1. Верхняя плашка действий (iPhone Glass): Закрыть (X) слева, Сканировать QR справа
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                // Кнопка (X) слева (iPhone Glass Circle)
                // Если открыта палитра — нажатие закрывает палитру, иначе закрывает экран
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .qrGlassPill(CircleShape)
                        .clickable {
                            if (isPaletteVisible) {
                                isPaletteVisible = false
                            } else {
                                onClose()
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = strings.close,
                        tint = Color.White,
                        modifier = Modifier.size(20.dp)
                    )
                }

                // Кнопка «Сканировать QR-код» справа (iPhone Glass Capsule)
                Box(
                    modifier = Modifier
                        .qrGlassPill(RoundedCornerShape(24.dp))
                        .clickable(onClick = onOpenScanner)
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.QrCodeScanner,
                            contentDescription = strings.scanQrCode,
                            tint = Color.White,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = strings.scanQrCode,
                            color = Color.White,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }

            if (!isPaletteVisible) {
                // 2А. РЕЖИМ ПО УМОЛЧАНИЮ (палитра закрыта):
                // Очень крупный QR-код центрирован строго посередине экрана
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    QrCodeCard(
                        handleText = if (cleanHandle.isNotBlank()) "@$cleanHandle" else "",
                        publicKeyHex = publicKeyHex,
                        qrPayload = qrPayload,
                        qrColor = activeQrColor,
                        onClick = { isFullscreenQr = true },
                        modifier = Modifier.scale(cardScale)
                    )
                }

                // 3. Нижняя панель действий (iPhone Glass): для чужого QR — без палитры (только Поделиться, Копировать PK, Скачать)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .safeNavigationBarPadding()
                        .padding(vertical = 12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = if (isOwnQr) Arrangement.SpaceBetween else Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // 1. Кнопка «Поделиться» (ТОЛЬКО ЧИСТЫЙ PNG-ФАЙЛ БЕЗ ТЕКСТА)
                        Box(
                            modifier = Modifier
                                .size(52.dp)
                                .qrGlassPill(CircleShape)
                            .clickable {
                                QrImageRenderer.shareQrImage(
                                    context = context,
                                    handle = cleanHandle,
                                    qrColor = activeQrColor,
                                    gradientColors = activeGradient,
                                    qrPayload = qrPayload,
                                    chooserTitle = strings.shareChooserTitle
                                )
                            },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Share,
                                contentDescription = strings.shareQrDescription,
                                tint = pillForeground,
                                modifier = Modifier.size(22.dp)
                            )
                        }

                        if (isOwnQr) {
                            // 2. В ЦЕНТРЕ — ЕДИНАЯ КНОПКА «КИСТОЧКА» (открытие палитры, только для своего QR)
                            Box(
                                modifier = Modifier
                                    .size(52.dp)
                                    .qrGlassPill(CircleShape)
                                    .clickable {
                                        isPaletteVisible = true
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Brush,
                                    contentDescription = strings.changeStyle,
                                    tint = Color.White,
                                    modifier = Modifier.size(24.dp)
                                )
                            }
                        } else {
                            // Для чужого QR — копирование ключа/юзернейма без палитры
                            Box(
                                modifier = Modifier
                                    .size(52.dp)
                                    .qrGlassPill(CircleShape)
                                    .clickable {
                                        val copyVal = if (cleanHandle.isNotBlank()) "@$cleanHandle" else effectivePublicId
                                        val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                                        cm.setPrimaryClip(android.content.ClipData.newPlainText("AnonGram", copyVal))
                                        Toast.makeText(context, copyVal, Toast.LENGTH_SHORT).show()
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = androidx.compose.material.icons.Icons.Default.ContentCopy,
                                    contentDescription = null,
                                    tint = pillForeground,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }

                        // 3. Кнопка «Скачать» (сохранение HD PNG в Галерею)
                        Box(
                            modifier = Modifier
                                .size(52.dp)
                                .qrGlassPill(CircleShape)
                            .clickable {
                                val saved = QrImageRenderer.saveQrImageToGallery(
                                    context = context,
                                    handle = cleanHandle,
                                    qrColor = activeQrColor,
                                    gradientColors = activeGradient,
                                    qrPayload = qrPayload
                                )
                                val message = if (saved) {
                                    strings.savedToGallery(cleanHandle)
                                } else {
                                    strings.saveError
                                }
                                Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                            },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Download,
                                contentDescription = strings.downloadQrDescription,
                                tint = pillForeground,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                }
            } else {
                // 2Б. РЕЖИМ ОТКРЫТОЙ ПАЛИТРЫ (в точности как на скриншоте 3):
                // - Крупный QR-код сразу под верхней шапкой;
                // - Нижней панели навигации НЕТ («нету ангив»);
                // - Палитра занимает ВСЁ оставшееся пространство экрана внизу («фулл окна берет внизу»);
                // - 84 цвета листаются вертикальным скроллом.
                Spacer(modifier = Modifier.height(4.dp))

                QrCodeCard(
                    handleText = if (cleanHandle.isNotBlank()) "@$cleanHandle" else "",
                    publicKeyHex = publicKeyHex,
                    qrPayload = qrPayload,
                    qrColor = selectedTheme.color,
                    modifier = Modifier
                        .scale(cardScale)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) {
                            // Клик по QR-коду закрывает палитру
                            isPaletteVisible = false
                        }
                )

                Spacer(modifier = Modifier.height(10.dp))

                QrColorPaletteSheet(
                    selectedTheme = selectedTheme,
                    onSelectTheme = { theme ->
                        selectedTheme = theme
                        QrThemePalette.saveTheme(context, theme)
                    },
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .safeNavigationBarPadding()
                        .padding(bottom = 6.dp)
                )
            }
        }

        if (isFullscreenQr) {
            FullscreenQrCodeDialog(
                qrPayload = qrPayload,
                primaryLabel = if (cleanHandle.isNotBlank()) "@$cleanHandle" else UniversalQrRouter.formatShortFingerprint(publicKeyHex),
                secondaryLabel = if (cleanHandle.isNotBlank()) "PK ${UniversalQrRouter.formatShortFingerprint(publicKeyHex)}" else "",
                qrColor = activeQrColor,
                onDismiss = { isFullscreenQr = false }
            )
        }
    }
}
