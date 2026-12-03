package com.anongram.app.core.permissions

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.BluetoothSearching
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.Contacts
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.ActivityCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.anongram.app.core.i18n.AppLanguage
import com.anongram.app.core.i18n.LanguageSettingsStore
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.SwipeDismissBottomSheetContainer

enum class AppPermissionDomain {
    GALLERY_FULL,
    MUSIC_AUDIO,
    CAMERA,
    MICROPHONE,
    LOCATION,
    CONTACTS,
    NEARBY_BLUETOOTH
}

fun permissionDomainForAttachTab(tabName: String): AppPermissionDomain? = when (tabName.uppercase()) {
    "MUSIC" -> AppPermissionDomain.MUSIC_AUDIO
    // Контакты строго локальны внутри AnonGram (без READ_CONTACTS);
    // Геолокация опциональна — обрабатывается мягкой карточкой внутри LocationTab.
    "LOCATION", "CONTACTS" -> null
    else -> AppPermissionDomain.GALLERY_FULL
}

@Stable
class PermissionGateController(private val context: Context) {
    internal var activeDomain by mutableStateOf<AppPermissionDomain?>(null)
    private var pendingOnGranted: (() -> Unit)? = null

    fun isGranted(domain: AppPermissionDomain): Boolean = when (domain) {
        AppPermissionDomain.GALLERY_FULL -> PermissionUtils.hasFullGalleryPermission(context)
        AppPermissionDomain.MUSIC_AUDIO -> PermissionUtils.hasMusicPermission(context)
        AppPermissionDomain.CAMERA -> PermissionUtils.hasCameraPermission(context)
        AppPermissionDomain.MICROPHONE -> PermissionUtils.hasRecordAudioPermission(context)
        AppPermissionDomain.LOCATION -> PermissionUtils.hasLocationPermission(context)
        AppPermissionDomain.CONTACTS -> PermissionUtils.hasContactsPermission(context)
        AppPermissionDomain.NEARBY_BLUETOOTH -> PermissionUtils.hasNearbyBluetoothPermissions(context)
    }

    fun permissionsFor(domain: AppPermissionDomain): Array<String> = when (domain) {
        AppPermissionDomain.GALLERY_FULL -> PermissionUtils.getFullGalleryRequestPermissions()
        AppPermissionDomain.MUSIC_AUDIO -> PermissionUtils.getMusicPermissions()
        AppPermissionDomain.CAMERA -> PermissionUtils.getCameraPermissions()
        AppPermissionDomain.MICROPHONE -> PermissionUtils.getRecordAudioPermissions()
        AppPermissionDomain.LOCATION -> PermissionUtils.getLocationPermissions()
        AppPermissionDomain.CONTACTS -> PermissionUtils.getContactsPermissions()
        AppPermissionDomain.NEARBY_BLUETOOTH -> PermissionUtils.getNearbyBluetoothPermissions()
    }

    fun require(domain: AppPermissionDomain, onGranted: () -> Unit) {
        if (isGranted(domain)) {
            onGranted()
        } else {
            pendingOnGranted = onGranted
            activeDomain = domain
        }
    }

    internal fun dismiss() {
        activeDomain = null
        pendingOnGranted = null
    }

    internal fun recheckAndDeliverIfGranted(): Boolean {
        val domain = activeDomain ?: return false
        if (isGranted(domain)) {
            val cb = pendingOnGranted
            activeDomain = null
            pendingOnGranted = null
            cb?.invoke()
            return true
        }
        return false
    }
}

@Composable
fun rememberPermissionGateController(): PermissionGateController {
    val context = LocalContext.current
    val controller = remember(context) { PermissionGateController(context) }
    PermissionGateHost(controller = controller)
    return controller
}

/**
 * Единая кастомная шторка запроса разрешений ПЕРЕД открытием экранов вложений, галереи,
 * музыки, аватарки, камеры, геолокации и локального обмена (BLE):
 * - Не пускает в целевой экран, пока не выдан полный доступ (для галереи — строго Full Access);
 * - Автоматически проверяет статус после возврата из системных настроек (`ON_RESUME`);
 * - Поддерживает плавный свайп вниз и переведена на RU + EN.
 */
@Composable
fun PermissionGateHost(controller: PermissionGateController) {
    val domain = controller.activeDomain ?: return
    val context = LocalContext.current
    val scheme = LocalAnonGramScheme.current
    val lang by LanguageSettingsStore.language.collectAsState()
    val isRu = lang == AppLanguage.RU
    val lifecycleOwner = LocalLifecycleOwner.current

    var requestAttempted by remember(domain) { mutableIntStateOf(0) }
    val isPartialGallery = domain == AppPermissionDomain.GALLERY_FULL &&
        PermissionUtils.isGalleryPartialAccess(context)

    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        requestAttempted++
        controller.recheckAndDeliverIfGranted()
    }

    DisposableEffect(lifecycleOwner, domain) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                controller.recheckAndDeliverIfGranted()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val activity = remember(context) { context.findActivity() }
    val perms = remember(domain) { controller.permissionsFor(domain) }
    val shouldOpenSettingsInstead = remember(domain, requestAttempted, isPartialGallery) {
        if (isPartialGallery) {
            // На Android 14+ при частичном выборе повторный диалог не даёт сразу переключиться в "Разрешить всё" на некоторых прошивках,
            // но системные настройки открывают точный переключатель "Разрешить всё" / "Allow all".
            requestAttempted > 0
        } else if (requestAttempted > 0 && activity != null) {
            perms.any { !PermissionUtils.hasPermission(context, it) } &&
                perms.none { ActivityCompat.shouldShowRequestPermissionRationale(activity, it) }
        } else {
            false
        }
    }

    val copy = permissionCopy(domain = domain, isRu = isRu, isPartialGallery = isPartialGallery)

    SwipeDismissBottomSheetContainer(
        onDismiss = { controller.dismiss() },
        maxHeight = 460.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .clip(CircleShape)
                    .background(scheme.accent.copy(alpha = 0.16f))
                    .border(1.5.dp, scheme.accent, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = copy.icon,
                    contentDescription = copy.title,
                    tint = scheme.accent,
                    modifier = Modifier.size(30.dp)
                )
            }

            Text(
                text = copy.title,
                color = scheme.textPrimary,
                fontSize = 19.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )

            Text(
                text = copy.description,
                color = scheme.textSecondary,
                fontSize = 13.5.sp,
                lineHeight = 19.sp,
                textAlign = TextAlign.Center
            )

            if (isPartialGallery) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(scheme.accent.copy(alpha = 0.12f))
                        .border(1.dp, scheme.accent.copy(alpha = 0.4f), RoundedCornerShape(16.dp))
                        .padding(horizontal = 14.dp, vertical = 10.dp)
                ) {
                    Text(
                        text = if (isRu) {
                            "Сейчас выдан только ограниченный доступ к выбранным фото. Чтобы открыть галерею, выберите «Разрешить всё»."
                        } else {
                            "Only limited photo access is currently granted. Select \"Allow all\" to open the gallery."
                        },
                        color = scheme.accent,
                        fontSize = 12.5.sp,
                        lineHeight = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            Spacer(modifier = Modifier.height(2.dp))

            Button(
                onClick = {
                    if (shouldOpenSettingsInstead) {
                        PermissionUtils.openAppSettings(context)
                    } else {
                        launcher.launch(perms)
                    }
                },
                shape = RoundedCornerShape(24.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = scheme.accent,
                    contentColor = scheme.onAccent
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
            ) {
                Text(
                    text = if (shouldOpenSettingsInstead) {
                        if (isRu) "Открыть настройки" else "Open settings"
                    } else {
                        copy.actionLabel
                    },
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp
                )
            }

            if (!shouldOpenSettingsInstead && isPartialGallery) {
                OutlinedButton(
                    onClick = { PermissionUtils.openAppSettings(context) },
                    shape = RoundedCornerShape(24.dp),
                    border = BorderStroke(1.dp, scheme.islandBorder),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                ) {
                    Text(
                        text = if (isRu) "Открыть настройки вручную" else "Open app settings",
                        color = scheme.textPrimary,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp
                    )
                }
            }

            OutlinedButton(
                onClick = { controller.dismiss() },
                shape = RoundedCornerShape(24.dp),
                border = BorderStroke(1.dp, scheme.islandBorder),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp)
            ) {
                Text(
                    text = if (isRu) "Не сейчас" else "Not now",
                    color = scheme.textSecondary,
                    fontWeight = FontWeight.Medium,
                    fontSize = 14.sp
                )
            }
        }
    }
}

private data class PermissionCopy(
    val icon: ImageVector,
    val title: String,
    val description: String,
    val actionLabel: String
)

private fun permissionCopy(
    domain: AppPermissionDomain,
    isRu: Boolean,
    isPartialGallery: Boolean
): PermissionCopy = when (domain) {
    AppPermissionDomain.GALLERY_FULL -> PermissionCopy(
        icon = Icons.Outlined.PhotoLibrary,
        title = if (isRu) "Полный доступ к галерее" else "Full gallery access",
        description = if (isRu) {
            "Чтобы отобразить альбомы, фото и видео перед отправкой или сменой аватара, нужен полный доступ к медиафайлам устройства."
        } else {
            "Full photo and video access is required to browse your albums before sending media or changing your avatar."
        },
        actionLabel = if (isRu) {
            if (isPartialGallery) "Разрешить доступ ко всем фото" else "Выдать полный доступ"
        } else {
            if (isPartialGallery) "Allow access to all photos" else "Grant full access"
        }
    )

    AppPermissionDomain.MUSIC_AUDIO -> PermissionCopy(
        icon = Icons.Outlined.MusicNote,
        title = if (isRu) "Доступ к музыке и аудио" else "Music & audio access",
        description = if (isRu) {
            "Разрешите чтение аудиофайлов на устройстве, чтобы открывать и отправлять музыкальные треки."
        } else {
            "Allow audio library access to browse and send music tracks from your device."
        },
        actionLabel = if (isRu) "Разрешить доступ к аудио" else "Allow audio access"
    )

    AppPermissionDomain.CAMERA -> PermissionCopy(
        icon = Icons.Outlined.CameraAlt,
        title = if (isRu) "Доступ к камере" else "Camera access",
        description = if (isRu) {
            "Камера нужна для сканирования QR-кодов, съёмки фото и видеосообщений. Видеопоток обрабатывается только локально."
        } else {
            "Camera access is required for QR scanning, photos, and video messages. All camera streams stay strictly local."
        },
        actionLabel = if (isRu) "Включить камеру" else "Allow camera"
    )

    AppPermissionDomain.MICROPHONE -> PermissionCopy(
        icon = Icons.Outlined.Mic,
        title = if (isRu) "Доступ к микрофону" else "Microphone access",
        description = if (isRu) {
            "Разрешите доступ к микрофону для записи голосовых и видеосообщений с последующим E2EE-шифрованием."
        } else {
            "Microphone access is needed to record encrypted voice and video messages."
        },
        actionLabel = if (isRu) "Разрешить микрофон" else "Allow microphone"
    )

    AppPermissionDomain.LOCATION -> PermissionCopy(
        icon = Icons.Outlined.LocationOn,
        title = if (isRu) "Доступ к геолокации" else "Location access",
        description = if (isRu) {
            "Разрешите доступ к геолокации при использовании приложения, чтобы показать вашу точку на карте OpenStreetMap."
        } else {
            "Allow location access while using the app to show your point on the OpenStreetMap picker."
        },
        actionLabel = if (isRu) "Разрешить при использовании" else "Allow while using app"
    )

    AppPermissionDomain.CONTACTS -> PermissionCopy(
        icon = Icons.Outlined.Contacts,
        title = if (isRu) "Доступ к контактам" else "Contacts access",
        description = if (isRu) {
            "Нужен для выбора карточки контакта из адресной книги устройства."
        } else {
            "Required to select a contact card from your local address book."
        },
        actionLabel = if (isRu) "Разрешить контакты" else "Allow contacts"
    )

    AppPermissionDomain.NEARBY_BLUETOOTH -> PermissionCopy(
        icon = Icons.AutoMirrored.Outlined.BluetoothSearching,
        title = if (isRu) "Поиск устройств поблизости" else "Nearby Bluetooth access",
        description = if (isRu) {
            "Разрешите Bluetooth LE, чтобы находить пользователей AnonGram рядом и обмениваться ключами по эфемерному каналу без интернета."
        } else {
            "Allow Bluetooth LE to discover nearby AnonGram users and exchange keys locally without internet."
        },
        actionLabel = if (isRu) "Включить Bluetooth-поиск" else "Allow Bluetooth"
    )
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
