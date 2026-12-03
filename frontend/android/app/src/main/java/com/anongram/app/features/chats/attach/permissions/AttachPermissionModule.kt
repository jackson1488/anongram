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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.platform.LocalConfiguration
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
 * Шаги модульного разрешения для шторки вложений, обоев и аватара (`features/chats/attach/permissions/`).
 * Контакты сугубо локальные внутри AnonGram — системный доступ `READ_CONTACTS` никогда не требуется.
 */
enum class AttachPermissionStep {
    GALLERY,
    CAMERA,
    MUSIC,
    LOCATION
}

enum class AttachPermissionFlowMode {
    NONE,
    ATTACH_FULL,
    WALLPAPER_MEDIA
}

internal object AttachPermissionPrefs {
    private const val PREFS = "anongram_attach_permissions"
    private const val KEY_CAMERA_SKIPPED = "camera_skipped"
    private const val KEY_MUSIC_SKIPPED = "music_skipped"
    private const val KEY_LOCATION_SKIPPED = "location_skipped"

    fun isCameraSkipped(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_CAMERA_SKIPPED, false)

    fun setCameraSkipped(context: Context, skipped: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_CAMERA_SKIPPED, skipped).apply()
    }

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
    internal var flowMode by mutableStateOf(AttachPermissionFlowMode.NONE)
    internal var pendingSystemStep by mutableStateOf<AttachPermissionStep?>(null)
    internal var refreshNonce by mutableIntStateOf(0)
    private var pendingCallback: (() -> Unit)? = null

    internal val isOverviewFlow: Boolean
        get() = flowMode != AttachPermissionFlowMode.NONE

    fun openAttachFlow(onReady: () -> Unit) {
        flowMode = AttachPermissionFlowMode.ATTACH_FULL
        pendingCallback = onReady
        val next = nextRequiredStep(after = null)
        if (next == null) {
            dismiss()
            onReady()
        } else {
            activeStep = next
        }
    }

    /**
     * Обзорная проверка медиа-доступов (Галерея + Камера) перед открытием экрана или меню обоев.
     * Уже выданные разрешения автоматически пропускаются.
     */
    fun openWallpaperFlow(onReady: () -> Unit) {
        flowMode = AttachPermissionFlowMode.WALLPAPER_MEDIA
        pendingCallback = onReady
        val next = nextRequiredStep(after = null)
        if (next == null) {
            dismiss()
            onReady()
        } else {
            activeStep = next
        }
    }

    fun requestSingle(step: AttachPermissionStep, onReady: () -> Unit) {
        if (isGranted(step)) {
            onReady()
            return
        }
        flowMode = AttachPermissionFlowMode.NONE
        pendingCallback = onReady
        activeStep = step
    }

    internal fun isGranted(step: AttachPermissionStep): Boolean = when (step) {
        AttachPermissionStep.GALLERY -> PermissionUtils.hasFullGalleryPermission(context)
        AttachPermissionStep.CAMERA -> PermissionUtils.hasCameraPermission(context)
        AttachPermissionStep.MUSIC -> PermissionUtils.hasMusicPermission(context)
        AttachPermissionStep.LOCATION -> PermissionUtils.hasLocationPermission(context)
    }

    internal fun permissionsFor(step: AttachPermissionStep): Array<String> = when (step) {
        AttachPermissionStep.GALLERY -> PermissionUtils.getFullGalleryRequestPermissions()
        AttachPermissionStep.CAMERA -> PermissionUtils.getCameraPermissions()
        AttachPermissionStep.MUSIC -> PermissionUtils.getMusicPermissions()
        AttachPermissionStep.LOCATION -> PermissionUtils.getLocationPermissions()
    }

    internal fun firstPendingSequentialStep(): AttachPermissionStep? =
        nextRequiredStep(after = null)

    internal fun skipAllOptionalAndContinue() {
        AttachPermissionPrefs.setCameraSkipped(context, true)
        if (flowMode == AttachPermissionFlowMode.ATTACH_FULL) {
            AttachPermissionPrefs.setMusicSkipped(context, true)
            AttachPermissionPrefs.setLocationSkipped(context, true)
        }
        if (isGranted(AttachPermissionStep.GALLERY)) {
            val cb = pendingCallback
            dismiss()
            cb?.invoke()
        } else {
            activeStep = AttachPermissionStep.GALLERY
            refreshNonce++
        }
    }

    internal fun skipCurrentOptional() {
        val current = activeStep ?: return
        when (current) {
            AttachPermissionStep.CAMERA -> AttachPermissionPrefs.setCameraSkipped(context, true)
            AttachPermissionStep.MUSIC -> AttachPermissionPrefs.setMusicSkipped(context, true)
            AttachPermissionStep.LOCATION -> AttachPermissionPrefs.setLocationSkipped(context, true)
            AttachPermissionStep.GALLERY -> Unit
        }
        if (isOverviewFlow) {
            val next = nextRequiredStep(after = current)
            if (next == null) {
                val cb = pendingCallback
                dismiss()
                cb?.invoke()
            } else {
                activeStep = next
                refreshNonce++
            }
        } else {
            val cb = pendingCallback
            dismiss()
            if (current == AttachPermissionStep.LOCATION) {
                cb?.invoke()
            }
        }
    }

    internal fun finishIfReadyOrUpdate() {
        refreshNonce++
        if (isOverviewFlow) {
            val next = nextRequiredStep(after = null)
            if (next == null) {
                val cb = pendingCallback
                dismiss()
                cb?.invoke()
            } else {
                activeStep = next
            }
        } else {
            val current = activeStep ?: return
            if (isGranted(current)) {
                val cb = pendingCallback
                dismiss()
                cb?.invoke()
            }
        }
    }

    internal fun handleSequentialResult(
        step: AttachPermissionStep,
        launchNextSystemDialog: (AttachPermissionStep) -> Unit
    ) {
        refreshNonce++
        val granted = isGranted(step)
        if (!granted && step != AttachPermissionStep.GALLERY) {
            when (step) {
                AttachPermissionStep.CAMERA -> AttachPermissionPrefs.setCameraSkipped(context, true)
                AttachPermissionStep.MUSIC -> AttachPermissionPrefs.setMusicSkipped(context, true)
                AttachPermissionStep.LOCATION -> AttachPermissionPrefs.setLocationSkipped(context, true)
                AttachPermissionStep.GALLERY -> Unit
            }
        }
        if (granted || step != AttachPermissionStep.GALLERY) {
            val next = nextRequiredStep(after = step)
            if (next == null) {
                if (isGranted(AttachPermissionStep.GALLERY)) {
                    val cb = pendingCallback
                    dismiss()
                    cb?.invoke()
                } else {
                    activeStep = AttachPermissionStep.GALLERY
                }
            } else {
                activeStep = next
                launchNextSystemDialog(next)
            }
        }
    }

    internal fun handleSingleResult(step: AttachPermissionStep) {
        refreshNonce++
        if (isGranted(step)) {
            val cb = pendingCallback
            dismiss()
            cb?.invoke()
        }
    }

    internal fun dismiss() {
        activeStep = null
        pendingSystemStep = null
        pendingCallback = null
        flowMode = AttachPermissionFlowMode.NONE
    }

    private fun nextRequiredStep(after: AttachPermissionStep?): AttachPermissionStep? {
        val order = when (flowMode) {
            AttachPermissionFlowMode.WALLPAPER_MEDIA -> listOf(
                AttachPermissionStep.GALLERY,
                AttachPermissionStep.CAMERA
            )
            AttachPermissionFlowMode.ATTACH_FULL,
            AttachPermissionFlowMode.NONE -> listOf(
                AttachPermissionStep.GALLERY,
                AttachPermissionStep.CAMERA,
                AttachPermissionStep.MUSIC,
                AttachPermissionStep.LOCATION
            )
        }
        val startIdx = if (after == null) 0 else (order.indexOf(after) + 1)
        for (i in startIdx until order.size) {
            val step = order[i]
            if (isGranted(step)) continue
            if (step == AttachPermissionStep.CAMERA && AttachPermissionPrefs.isCameraSkipped(context)) continue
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
 * Единая матовая карточка разрешений (`features/chats/attach/permissions/`):
 * - Для шторки вложений показывает одну карточку (>50% высоты экрана) для Фото/Видео, Камеры, Музыки и Геолокации.
 * - Перед открытием обоев (из шапки чата и из настроек) показывает ту же карточку для Галереи и Камеры.
 * - Уже выданные разрешения отмечены «Разрешено» и автоматически пропускаются при выдаче.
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
    val screenHeight = LocalConfiguration.current.screenHeightDp.dp

    val refreshTick = coordinator.refreshNonce
    val mode = coordinator.flowMode
    var attemptCount by remember(mode, step) { mutableIntStateOf(0) }
    val isPartialGallery = remember(refreshTick) { PermissionUtils.isGalleryPartialAccess(context) }

    val activity = remember(context) { context.findActivity() }
    val galleryGranted = remember(refreshTick) { coordinator.isGranted(AttachPermissionStep.GALLERY) }
    val cameraGranted = remember(refreshTick) { coordinator.isGranted(AttachPermissionStep.CAMERA) }
    val musicGranted = remember(refreshTick) { coordinator.isGranted(AttachPermissionStep.MUSIC) }
    val locationGranted = remember(refreshTick) { coordinator.isGranted(AttachPermissionStep.LOCATION) }

    lateinit var launchSystemForStep: (AttachPermissionStep) -> Unit

    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        attemptCount++
        val launchedStep = coordinator.pendingSystemStep ?: step
        coordinator.pendingSystemStep = null
        if (coordinator.isOverviewFlow) {
            coordinator.handleSequentialResult(launchedStep) { nextStep ->
                launchSystemForStep(nextStep)
            }
        } else {
            coordinator.handleSingleResult(launchedStep)
        }
    }

    launchSystemForStep = { targetStep ->
        coordinator.pendingSystemStep = targetStep
        launcher.launch(coordinator.permissionsFor(targetStep))
    }

    DisposableEffect(lifecycleOwner, step) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                coordinator.finishIfReadyOrUpdate()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val targetForSettingsCheck = if (coordinator.isOverviewFlow) {
        coordinator.firstPendingSequentialStep() ?: step
    } else {
        step
    }
    val targetPerms = remember(targetForSettingsCheck) { coordinator.permissionsFor(targetForSettingsCheck) }
    val openSettings = remember(targetForSettingsCheck, attemptCount, isPartialGallery, refreshTick) {
        if (targetForSettingsCheck == AttachPermissionStep.GALLERY && isPartialGallery) {
            attemptCount > 0
        } else if (attemptCount > 0 && activity != null && !coordinator.isGranted(targetForSettingsCheck)) {
            targetPerms.any { !PermissionUtils.hasPermission(context, it) } &&
                targetPerms.none { ActivityCompat.shouldShowRequestPermissionRationale(activity, it) }
        } else {
            false
        }
    }

    val hazeState = remember { HazeState() }
    val sheetMinHeight = (screenHeight * 0.56f).coerceAtLeast(420.dp)
    val sheetMaxHeight = (screenHeight * 0.88f).coerceAtLeast(sheetMinHeight)

    SwipeDismissBottomSheetContainer(
        onDismiss = { coordinator.dismiss() },
        maxHeight = sheetMaxHeight
    ) {
        val matteModifier = if (animState.glassBlurEnabled) {
            Modifier
                .fillMaxWidth()
                .heightIn(min = if (coordinator.isOverviewFlow) sheetMinHeight else 320.dp)
                .hazeSource(state = hazeState)
                .hazeEffect(
                    state = hazeState,
                    style = HazeStyle(
                        backgroundColor = scheme.surface,
                        tint = HazeTint(scheme.surface.copy(alpha = 0.78f)),
                        blurRadius = 26.dp,
                        noiseFactor = 0.03f
                    )
                )
        } else {
            Modifier
                .fillMaxWidth()
                .heightIn(min = if (coordinator.isOverviewFlow) sheetMinHeight else 320.dp)
                .background(scheme.surface.copy(alpha = 0.97f))
        }

        Column(
            modifier = matteModifier
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 22.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            if (coordinator.isOverviewFlow) {
                val isWallpaperMode = mode == AttachPermissionFlowMode.WALLPAPER_MEDIA
                Box(
                    modifier = Modifier
                        .size(60.dp)
                        .clip(CircleShape)
                        .background(scheme.accent.copy(alpha = 0.16f))
                        .border(1.4.dp, scheme.accent, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Shield,
                        contentDescription = null,
                        tint = scheme.accent,
                        modifier = Modifier.size(28.dp)
                    )
                }

                Text(
                    text = if (isWallpaperMode) {
                        if (isRu) "Доступ для выбора обоев" else "Permissions for wallpapers"
                    } else {
                        if (isRu) "Нужен доступ к разделам" else "Access needed for attachments"
                    },
                    color = scheme.textPrimary,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                )

                Text(
                    text = if (isWallpaperMode) {
                        if (isRu) {
                            "Перед открытием обоев проверьте доступ к галерее и камере. Уже выданные разрешения пропускаются."
                        } else {
                            "Before opening wallpapers, check access to your gallery and camera. Already granted items are skipped."
                        }
                    } else {
                        if (isRu) {
                            "Чтобы шторка вложений сразу открывала альбомы, камеру, музыку и карту, выдайте недостающие разрешения. Уже выданные будут пропущены."
                        } else {
                            "Grant missing permissions so albums, camera, audio tracks, and the map work seamlessly inside attachments. Already granted items are skipped."
                        }
                    },
                    color = scheme.textSecondary,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    textAlign = TextAlign.Center
                )

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(22.dp))
                        .background(scheme.card.copy(alpha = 0.88f))
                        .border(1.dp, scheme.cardBorder, RoundedCornerShape(22.dp))
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    PermissionOverviewRow(
                        icon = Icons.Outlined.PhotoLibrary,
                        title = if (isRu) "Фото и видео (Галерея)" else "Photos & Videos (Gallery)",
                        subtitle = if (isRu) {
                            if (isPartialGallery) "Выдан частичный доступ — выберите «Разрешить всё»"
                            else "Полный доступ к альбомам и медиа"
                        } else {
                            if (isPartialGallery) "Limited access active — choose \"Allow all\""
                            else "Full access to albums and media"
                        },
                        statusText = when {
                            galleryGranted -> if (isRu) "Разрешено" else "Allowed"
                            isPartialGallery -> if (isRu) "Частично" else "Limited"
                            else -> if (isRu) "Нужно" else "Required"
                        },
                        isGranted = galleryGranted
                    )

                    HorizontalDivider(color = scheme.divider, thickness = 0.5.dp)

                    PermissionOverviewRow(
                        icon = Icons.Outlined.CameraAlt,
                        title = if (isRu) "Камера" else "Camera",
                        subtitle = if (isRu) "Быстрые фото и видео прямо в приложении" else "Capture photos and videos inside the app",
                        statusText = when {
                            cameraGranted -> if (isRu) "Разрешено" else "Allowed"
                            AttachPermissionPrefs.isCameraSkipped(context) -> if (isRu) "Пропущено" else "Skipped"
                            else -> if (isRu) "Опционально" else "Optional"
                        },
                        isGranted = cameraGranted
                    )

                    if (!isWallpaperMode) {
                        HorizontalDivider(color = scheme.divider, thickness = 0.5.dp)

                        PermissionOverviewRow(
                            icon = Icons.Outlined.MusicNote,
                            title = if (isRu) "Музыка и аудио" else "Music & Audio",
                            subtitle = if (isRu) "Аудиофайлы устройства для отправки" else "Device audio tracks for sharing",
                            statusText = when {
                                musicGranted -> if (isRu) "Разрешено" else "Allowed"
                                AttachPermissionPrefs.isMusicSkipped(context) -> if (isRu) "Пропущено" else "Skipped"
                                else -> if (isRu) "Опционально" else "Optional"
                            },
                            isGranted = musicGranted
                        )

                        HorizontalDivider(color = scheme.divider, thickness = 0.5.dp)

                        PermissionOverviewRow(
                            icon = Icons.Outlined.LocationOn,
                            title = if (isRu) "Геолокация" else "Location",
                            subtitle = if (isRu) "При использовании приложения" else "While using the app",
                            statusText = when {
                                locationGranted -> if (isRu) "Разрешено" else "Allowed"
                                AttachPermissionPrefs.isLocationSkipped(context) -> if (isRu) "Пропущено" else "Skipped"
                                else -> if (isRu) "Опционально" else "Optional"
                            },
                            isGranted = locationGranted
                        )
                    }
                }

                Spacer(modifier = Modifier.weight(1f, fill = false))

                Button(
                    onClick = {
                        val firstMissing = coordinator.firstPendingSequentialStep()
                        if (firstMissing == null) {
                            coordinator.finishIfReadyOrUpdate()
                        } else if (openSettings) {
                            PermissionUtils.openAppSettings(context)
                        } else {
                            launchSystemForStep(firstMissing)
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
                        text = when {
                            openSettings -> if (isRu) "Открыть настройки" else "Open settings"
                            !galleryGranted && isPartialGallery -> if (isRu) "Разрешить всё" else "Allow all"
                            else -> if (isRu) "Разрешить доступ" else "Allow access"
                        },
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp
                    )
                }

                val hasPendingOptional = if (isWallpaperMode) {
                    galleryGranted && !cameraGranted
                } else {
                    galleryGranted && (!cameraGranted || !musicGranted || !locationGranted)
                }

                if (hasPendingOptional) {
                    OutlinedButton(
                        onClick = { coordinator.skipAllOptionalAndContinue() },
                        shape = RoundedCornerShape(24.dp),
                        border = BorderStroke(1.dp, scheme.islandBorder),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp)
                    ) {
                        Text(
                            text = if (isRu) "Продолжить без необязательных" else "Continue without optional",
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
            } else {
                val copy = attachCopy(step = step, isRu = isRu, isPartialGallery = isPartialGallery)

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

                Spacer(modifier = Modifier.height(4.dp))

                Button(
                    onClick = {
                        if (openSettings) {
                            PermissionUtils.openAppSettings(context)
                        } else {
                            launchSystemForStep(step)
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

                if (step == AttachPermissionStep.MUSIC || step == AttachPermissionStep.LOCATION) {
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
}

@Composable
private fun PermissionOverviewRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    statusText: String,
    isGranted: Boolean
) {
    val scheme = LocalAnonGramScheme.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(scheme.accent.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = title,
                tint = scheme.accent,
                modifier = Modifier.size(20.dp)
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = scheme.textPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = subtitle,
                color = scheme.textMuted,
                fontSize = 11.5.sp,
                lineHeight = 15.sp
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier
                .clip(RoundedCornerShape(16.dp))
                .background(
                    if (isGranted) scheme.accent.copy(alpha = 0.16f)
                    else scheme.surface.copy(alpha = 0.85f)
                )
                .padding(horizontal = 10.dp, vertical = 5.dp)
        ) {
            if (isGranted) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = null,
                    tint = scheme.accent,
                    modifier = Modifier.size(14.dp)
                )
            }
            Text(
                text = statusText,
                color = if (isGranted) scheme.accent else scheme.textSecondary,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold
            )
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

    AttachPermissionStep.CAMERA -> AttachPermCopy(
        icon = Icons.Outlined.CameraAlt,
        title = if (isRu) "Шторка вложений · Камера" else "Attachments · Camera",
        description = if (isRu) {
            "Разрешите доступ к камере, чтобы делать фото и видео прямо в приложении."
        } else {
            "Allow camera access to capture photos and videos directly in the app."
        },
        actionLabel = if (isRu) "Включить камеру" else "Allow camera"
    )

    AttachPermissionStep.MUSIC -> AttachPermCopy(
        icon = Icons.Outlined.MusicNote,
        title = if (isRu) "Шторка вложений · Музыка" else "Attachments · Music",
        description = if (isRu) {
            "Разрешите доступ к аудиофайлам на устройстве, чтобы открывать и отправлять музыку в шторке вложений."
        } else {
            "Allow audio access to browse and send music tracks in the attachment sheet."
        },
        actionLabel = if (isRu) "Разрешить музыку" else "Allow audio access"
    )

    AttachPermissionStep.LOCATION -> AttachPermCopy(
        icon = Icons.Outlined.LocationOn,
        title = if (isRu) "Шторка вложений · Геолокация" else "Attachments · Location",
        description = if (isRu) {
            "Разрешите доступ к геолокации при использовании приложения (можно отклонить — карту всё равно можно открыть и выбрать точку вручную)."
        } else {
            "Allow location access while using the app (optional — you can still open the map and pick a spot manually)."
        },
        actionLabel = if (isRu) "Разрешить при использовании" else "Allow while using app"
    )
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
