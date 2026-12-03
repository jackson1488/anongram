package com.anongram.app.features.chats.attach.permissions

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
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.LocationOn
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
import androidx.compose.ui.graphics.Color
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
import com.anongram.app.core.permissions.PermissionUtils
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.SwipeDismissBottomSheetContainer
import com.anongram.app.features.settings.animations.data.AnimationsSettingsStore
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect
import dev.chrisbanes.haze.hazeSource

/**
 * Шаги модульного разрешения строго для шторки вложений (`features/chats/attach/permissions/`).
 * Контакты сугубо локальные внутри AnonGram — системный доступ `READ_CONTACTS` никогда не требуется.
 */
enum class AttachPermissionStep {
    GALLERY,
    MUSIC,
    LOCATION,
    CAMERA
}

internal object AttachPermissionPrefs {
    private const val PREFS = "anongram_attach_permissions"
    private const val KEY_MUSIC_SKIPPED = "music_skipped"
    private const val KEY_LOCATION_SKIPPED = "location_skipped"

    fun isMusicSkipped(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_MUSIC_SKIPPED, false)

    fun setMusicSkipped(context: Context, skipped: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_MUSIC_SKIPPED, skipped).apply()
    }

    fun isLocationSkipped(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_LOCATION_SKIPPED, false)

    fun setLocationSkipped(context: Context, skipped: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_LOCATION_SKIPPED, skipped).apply()
    }
}

@Stable
class AttachPermissionCoordinator(private val context: Context) {
    internal var activeStep by mutableStateOf<AttachPermissionStep?>(null)
    private var isSequentialFlow by mutableStateOf(false)
    private var pendingCallback: (() -> Unit)? = null

    fun openAttachFlow(onReady: () -> Unit) {
        isSequentialFlow = true
        pendingCallback = onReady
        advanceOrFinish()
    }

    fun requestSingle(step: AttachPermissionStep, onReady: () -> Unit) {
        if (isGranted(step)) {
            onReady()
            return
        }
        isSequentialFlow = false
        pendingCallback = onReady
        activeStep = step
    }

    internal fun isGranted(step: AttachPermissionStep): Boolean = when (step) {
        AttachPermissionStep.GALLERY -> PermissionUtils.hasFullGalleryPermission(context)
        AttachPermissionStep.MUSIC -> PermissionUtils.hasMusicPermission(context)
        AttachPermissionStep.LOCATION -> PermissionUtils.hasLocationPermission(context)
        AttachPermissionStep.CAMERA -> PermissionUtils.hasCameraPermission(context)
    }

    internal fun permissionsFor(step: AttachPermissionStep): Array<String> = when (step) {
        AttachPermissionStep.GALLERY -> PermissionUtils.getFullGalleryRequestPermissions()
        AttachPermissionStep.MUSIC -> PermissionUtils.getMusicPermissions()
        AttachPermissionStep.LOCATION -> PermissionUtils.getLocationPermissions()
        AttachPermissionStep.CAMERA -> PermissionUtils.getCameraPermissions()
    }

    internal fun isOptional(step: AttachPermissionStep): Boolean =
        step == AttachPermissionStep.MUSIC || step == AttachPermissionStep.LOCATION

    internal fun skipCurrentOptional() {
        val current = activeStep ?: return
        if (current == AttachPermissionStep.MUSIC) {
            AttachPermissionPrefs.setMusicSkipped(context, true)
        } else if (current == AttachPermissionStep.LOCATION) {
            AttachPermissionPrefs.setLocationSkipped(context, true)
        }
        if (isSequentialFlow) {
            advanceAfter(current)
        } else {
            val cb = pendingCallback
            dismiss()
            if (current == AttachPermissionStep.LOCATION) {
                cb?.invoke()
            }
        }
    }

    internal fun onSystemPermissionResult() {
        val current = activeStep ?: return
        if (isGranted(current)) {
            if (isSequentialFlow) {
                advanceAfter(current)
            } else {
                val cb = pendingCallback
                dismiss()
                cb?.invoke()
            }
        }
    }

    internal fun dismiss() {
        activeStep = null
        pendingCallback = null
        isSequentialFlow = false
    }

    private fun advanceOrFinish() {
        val next = nextRequiredStep(after = null)
        if (next == null) {
            val cb = pendingCallback
            dismiss()
            cb?.invoke()
        } else {
            activeStep = next
        }
    }

    private fun advanceAfter(done: AttachPermissionStep) {
        val next = nextRequiredStep(after = done)
        if (next == null) {
            val cb = pendingCallback
            dismiss()
            cb?.invoke()
        } else {
            activeStep = next
        }
    }

    private fun nextRequiredStep(after: AttachPermissionStep?): AttachPermissionStep? {
        val order = listOf(
            AttachPermissionStep.GALLERY,
            AttachPermissionStep.MUSIC,
            AttachPermissionStep.LOCATION
        )
        val startIdx = if (after == null) 0 else (order.indexOf(after) + 1)
        for (i in startIdx until order.size) {
            val step = order[i]
            if (isGranted(step)) continue
            if (step == AttachPermissionStep.MUSIC && AttachPermissionPrefs.isMusicSkipped(context)) continue
            if (step == AttachPermissionStep.LOCATION && AttachPermissionPrefs.isLocationSkipped(context)) continue
            return step
        }
        return null
    }
}

@Composable
fun rememberAttachPermissionCoordinator(): AttachPermissionCoordinator {
    val context = LocalContext.current
    val coordinator = remember(context) { AttachPermissionCoordinator(context) }
    AttachPermissionMatteHost(coordinator = coordinator)
    return coordinator
}

/**
 * Матовая модульная карточка разрешений шторки вложений (`features/chats/attach/permissions/`):
 * - Открывается только когда нужные разрешения ещё не выданы (выданные автоматически пропускает);
 * - Поддерживает опциональное отклонение (Геолокация / Музыка), после чего всё равно пускает в шторку вложений.
 */
@Composable
fun AttachPermissionMatteHost(coordinator: AttachPermissionCoordinator) {
    val step = coordinator.activeStep ?: return
    val context = LocalContext.current
    val scheme = LocalAnonGramScheme.current
    val lang by LanguageSettingsStore.language.collectAsState()
    val isRu = lang == AppLanguage.RU
    val animState by AnimationsSettingsStore.state.collectAsState()
    val lifecycleOwner = LocalLifecycleOwner.current

    var attemptCount by remember(step) { mutableIntStateOf(0) }
    val isPartialGallery = step == AttachPermissionStep.GALLERY && PermissionUtils.isGalleryPartialAccess(context)

    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        attemptCount++
        coordinator.onSystemPermissionResult()
    }

    DisposableEffect(lifecycleOwner, step) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                coordinator.onSystemPermissionResult()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val activity = remember(context) { context.findActivity() }
    val perms = remember(step) { coordinator.permissionsFor(step) }
    val openSettings = remember(step, attemptCount, isPartialGallery) {
        if (isPartialGallery) {
            attemptCount > 0
        } else if (attemptCount > 0 && activity != null) {
            perms.any { !PermissionUtils.hasPermission(context, it) } &&
                perms.none { ActivityCompat.shouldShowRequestPermissionRationale(activity, it) }
        } else {
            false
        }
    }

    val copy = attachCopy(step = step, isRu = isRu, isPartialGallery = isPartialGallery)
    val hazeState = remember { HazeState() }

    SwipeDismissBottomSheetContainer(
        onDismiss = { coordinator.dismiss() },
        maxHeight = 460.dp
    ) {
        val matteModifier = if (animState.glassBlurEnabled) {
            Modifier
                .fillMaxWidth()
                .hazeSource(state = hazeState)
                .hazeEffect(
                    state = hazeState,
                    style = HazeStyle(
                        backgroundColor = scheme.surface,
                        tint = HazeTint(scheme.surface.copy(alpha = 0.72f)),
                        blurRadius = 24.dp,
                        noiseFactor = 0.03f
                    )
                )
        } else {
            Modifier
                .fillMaxWidth()
                .background(scheme.surface.copy(alpha = 0.96f))
        }

        Column(
            modifier = matteModifier
                .padding(horizontal = 24.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(62.dp)
                    .clip(CircleShape)
                    .background(scheme.accent.copy(alpha = 0.16f))
                    .border(1.4.dp, scheme.accent, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = copy.icon,
                    contentDescription = copy.title,
                    tint = scheme.accent,
                    modifier = Modifier.size(28.dp)
                )
            }

            Text(
                text = copy.title,
                color = scheme.textPrimary,
                fontSize = 18.5.sp,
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
                        .padding(horizontal = 14.dp, vertical = 9.dp)
                ) {
                    Text(
                        text = if (isRu) {
                            "Сейчас выдан ограниченный доступ. Для отображения всех альбомов в шторке выберите «Разрешить всё»."
                        } else {
                            "Limited photo access is currently active. Choose \"Allow all\" to show all albums."
                        },
                        color = scheme.accent,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            Spacer(modifier = Modifier.height(2.dp))

            Button(
                onClick = {
                    if (openSettings) {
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
                    .height(48.dp)
            ) {
                Text(
                    text = if (openSettings) {
                        if (isRu) "Открыть настройки" else "Open settings"
                    } else {
                        copy.actionLabel
                    },
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp
                )
            }

            if (coordinator.isOptional(step)) {
                OutlinedButton(
                    onClick = { coordinator.skipCurrentOptional() },
                    shape = RoundedCornerShape(24.dp),
                    border = BorderStroke(1.dp, scheme.islandBorder),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                ) {
                    Text(
                        text = if (isRu) "Отклонить (не сейчас)" else "Decline (Not now)",
                        color = scheme.textPrimary,
                        fontWeight = FontWeight.Medium,
                        fontSize = 14.sp
                    )
                }
            } else {
                OutlinedButton(
                    onClick = { coordinator.dismiss() },
                    shape = RoundedCornerShape(24.dp),
                    border = BorderStroke(1.dp, Color.Transparent),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(40.dp)
                ) {
                    Text(
                        text = if (isRu) "Закрыть" else "Close",
                        color = scheme.textMuted,
                        fontWeight = FontWeight.Medium,
                        fontSize = 13.5.sp
                    )
                }
            }
        }
    }
}

private data class AttachPermCopy(
    val icon: ImageVector,
    val title: String,
    val description: String,
    val actionLabel: String
)

private fun attachCopy(
    step: AttachPermissionStep,
    isRu: Boolean,
    isPartialGallery: Boolean
): AttachPermCopy = when (step) {
    AttachPermissionStep.GALLERY -> AttachPermCopy(
        icon = Icons.Outlined.PhotoLibrary,
        title = if (isRu) "Шторка вложений · Фото и видео" else "Attachments · Photos & Videos",
        description = if (isRu) {
            "Разрешите полный доступ к галерее, чтобы в шторке вложений сразу открывались ваши альбомы, фото и видео."
        } else {
            "Allow full gallery access so your albums, photos, and videos open right inside the attachment sheet."
        },
        actionLabel = if (isRu) {
            if (isPartialGallery) "Разрешить всё" else "Разрешить фото и видео"
        } else {
            if (isPartialGallery) "Allow all" else "Allow photos & videos"
        }
    )

    AttachPermissionStep.MUSIC -> AttachPermCopy(
        icon = Icons.Outlined.MusicNote,
        title = if (isRu) "Шторка вложений · Музыка" else "Attachments · Music",
        description = if (isRu) {
            "Разрешите доступ к аудиофайлам на устройстве, чтобы открывать и отправлять музыку в шторке вложений (можно пропустить)."
        } else {
            "Allow audio access to browse and send music tracks in the attachment sheet (optional)."
        },
        actionLabel = if (isRu) "Разрешить музыку" else "Allow audio access"
    )

    AttachPermissionStep.LOCATION -> AttachPermCopy(
        icon = Icons.Outlined.LocationOn,
        title = if (isRu) "Шторка вложений · Геолокация" else "Attachments · Location",
        description = if (isRu) {
            "Разрешите доступ к геолокации при использовании приложения (опционально — без этого карту всё равно можно открыть и выбрать точку вручную)."
        } else {
            "Allow location access while using the app (optional — you can still open the map and pick a spot manually)."
        },
        actionLabel = if (isRu) "Разрешить при использовании" else "Allow while using app"
    )

    AttachPermissionStep.CAMERA -> AttachPermCopy(
        icon = Icons.Outlined.CameraAlt,
        title = if (isRu) "Шторка вложений · Камера" else "Attachments · Camera",
        description = if (isRu) {
            "Разрешите доступ к камере, чтобы делать фото и видео прямо из шторки вложений."
        } else {
            "Allow camera access to capture photos and videos directly from the attachment sheet."
        },
        actionLabel = if (isRu) "Включить камеру" else "Allow camera"
    )
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
