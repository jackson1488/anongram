package com.anongram.app.features.settings.qr.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.StreamConfigurationMap
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.util.Size
import android.view.Surface
import android.view.TextureView
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FlashOff
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.anongram.app.core.i18n.AppLanguage
import com.anongram.app.core.i18n.LanguageSettingsStore
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.AnonGramScreenSurface
import com.anongram.app.core.ui.safeNavigationBarPadding
import com.anongram.app.core.ui.safeStatusBarPadding
import com.anongram.app.features.settings.qr.i18n.QrI18n
import com.anongram.app.features.settings.qr.ui.components.QrPermissionNotice
import com.anongram.app.features.settings.qr.ui.components.QrScannerViewfinder
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min

/**
 * Экран сканирования QR-кода с реальной камерой Camera2 и системным Google Photo Picker (Скриншот 4).
 *
 * - Отображает живой видеопоток задней камеры через `Camera2` + `TextureView`;
 * - Управляет реальным фонариком (`CaptureRequest.FLASH_MODE_TORCH`);
 * - По нажатию на иконку галереи вызывает системную нижнюю панель выбора фото от Google (`PickVisualMedia`);
 * - Защищён от пустого чёрного экрана через `QrPermissionNotice` при отсутствии разрешения `CAMERA`;
 * - Полная поддержка i18n локализации (русский / английский) через существующий LanguageSettingsStore.
 */
@SuppressLint("MissingPermission")
@Composable
fun QrCameraScannerScreen(
    onBack: () -> Unit,
    isScanningPaused: Boolean = false,
    showGalleryButton: Boolean = true,
    onOpenMyQr: (() -> Unit)? = null,
    onQrDetected: (String) -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val currentLanguage by LanguageSettingsStore.language.collectAsState()
    val strings = remember(currentLanguage) { QrI18n.forLanguage(currentLanguage) }
    val isRu = currentLanguage == AppLanguage.RU

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.CAMERA
            ) == PackageManager.PERMISSION_GRANTED
        )
    }
    var isFlashlightOn by remember { mutableStateOf(false) }
    val hasDeliveredResult = remember { AtomicBoolean(false) }

    LaunchedEffect(isScanningPaused) {
        if (!isScanningPaused) {
            hasDeliveredResult.set(false)
        }
    }

    // Camera2 ссылки для живого превью и управления вспышкой
    var textureViewRef by remember { mutableStateOf<TextureView?>(null) }
    var cameraDeviceRef by remember { mutableStateOf<CameraDevice?>(null) }
    var captureSessionRef by remember { mutableStateOf<CameraCaptureSession?>(null) }
    var previewSurfaceRef by remember { mutableStateOf<Surface?>(null) }

    val backgroundThread = remember {
        HandlerThread("AnonGramQrCameraThread").apply { start() }
    }
    val backgroundHandler = remember { Handler(backgroundThread.looper) }

    DisposableEffect(Unit) {
        onDispose {
            try {
                captureSessionRef?.close()
                cameraDeviceRef?.close()
                previewSurfaceRef?.release()
                backgroundThread.quitSafely()
            } catch (_: Exception) {}
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
    }

    // Системная нижняя шторка выбора фотографий от Google (Photo Picker)
    val googlePhotoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                val decoded = withContext(Dispatchers.IO) {
                    decodeQrFromUri(context, uri)
                }
                if (!decoded.isNullOrBlank()) {
                    if (hasDeliveredResult.compareAndSet(false, true)) {
                        Toast.makeText(
                            context,
                            strings.photoQrProcessed,
                            Toast.LENGTH_SHORT
                        ).show()
                        onQrDetected(decoded)
                    }
                } else {
                    Toast.makeText(
                        context,
                        if (isRu) "QR-код на выбранном фото не найден" else "No QR code found in selected photo",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    // Автоматически запрашиваем разрешение на камеру при первом входе
    LaunchedEffect(Unit) {
        if (!hasCameraPermission) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    // Непрерывное фоновое декодирование живых кадров с TextureView через ZXing (~250 мс)
    LaunchedEffect(hasCameraPermission, isScanningPaused) {
        if (!hasCameraPermission || isScanningPaused) return@LaunchedEffect
        while (isActive && !hasDeliveredResult.get()) {
            delay(250L)
            val tv = textureViewRef
            if (tv != null && tv.isAvailable && tv.width > 0 && tv.height > 0) {
                val targetW = min(tv.width, 720)
                val targetH = (targetW.toFloat() * tv.height / tv.width).toInt().coerceAtLeast(1)
                val frameBitmap = tv.getBitmap(targetW, targetH)
                if (frameBitmap != null) {
                    val decoded = withContext(Dispatchers.IO) {
                        try {
                            decodeQrFromBitmap(frameBitmap)
                        } finally {
                            frameBitmap.recycle()
                        }
                    }
                    if (!decoded.isNullOrBlank() && hasDeliveredResult.compareAndSet(false, true)) {
                        onQrDetected(decoded)
                        break
                    }
                }
            }
        }
    }

    fun updateRepeatingPreview(
        camera: CameraDevice,
        session: CameraCaptureSession,
        surface: Surface,
        torchEnabled: Boolean
    ) {
        try {
            val requestBuilder = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(surface)
                set(
                    CaptureRequest.CONTROL_AF_MODE,
                    CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
                )
                set(
                    CaptureRequest.FLASH_MODE,
                    if (torchEnabled) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF
                )
            }
            session.setRepeatingRequest(requestBuilder.build(), null, backgroundHandler)
        } catch (_: Exception) {}
    }

    var previewBufferSize by remember { mutableStateOf(Size(1920, 1080)) }

    fun configureCenterCropTransform(tv: TextureView, viewW: Int, viewH: Int, bufW: Int, bufH: Int) {
        if (viewW <= 0 || viewH <= 0 || bufW <= 0 || bufH <= 0) return
        // На портретном экране буфер камеры часто landscape (bufW > bufH)
        val previewW = min(bufW, bufH).toFloat()
        val previewH = max(bufW, bufH).toFloat()
        val viewAspect = viewW.toFloat() / viewH.toFloat()
        val previewAspect = previewW / previewH
        val scaleX: Float
        val scaleY: Float
        if (previewAspect > viewAspect) {
            scaleX = previewAspect / viewAspect
            scaleY = 1f
        } else {
            scaleX = 1f
            scaleY = viewAspect / previewAspect
        }
        val matrix = Matrix().apply {
            setScale(scaleX, scaleY, viewW / 2f, viewH / 2f)
        }
        tv.setTransform(matrix)
    }

    fun startQrCameraPreview(textureView: TextureView) {
        val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return
        try {
            val cameraId = cameraManager.cameraIdList.firstOrNull { id ->
                val chars = cameraManager.getCameraCharacteristics(id)
                chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            } ?: cameraManager.cameraIdList.firstOrNull() ?: return

            val chars = cameraManager.getCameraCharacteristics(cameraId)
            val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val viewAspect = if (textureView.width > 0 && textureView.height > 0) {
                max(textureView.width, textureView.height).toFloat() / min(textureView.width, textureView.height).toFloat()
            } else {
                16f / 9f
            }
            val candidates = map?.getOutputSizes(SurfaceTexture::class.java)
                ?.filter { it.width in 640..1920 && it.height in 480..1080 }
                .orEmpty()
            val chosenSize = candidates
                .minByOrNull { sz ->
                    val a = max(sz.width, sz.height).toFloat() / min(sz.width, sz.height).toFloat()
                    kotlin.math.abs(a - viewAspect) - (sz.width * sz.height) / 10_000_000f
                }
                ?: Size(1920, 1080)
            previewBufferSize = chosenSize

            captureSessionRef?.close()
            captureSessionRef = null
            cameraDeviceRef?.close()
            cameraDeviceRef = null

            cameraManager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    cameraDeviceRef = camera
                    val surfaceTexture = textureView.surfaceTexture ?: return
                    surfaceTexture.setDefaultBufferSize(chosenSize.width, chosenSize.height)
                    textureView.post {
                        configureCenterCropTransform(
                            textureView,
                            textureView.width,
                            textureView.height,
                            chosenSize.width,
                            chosenSize.height
                        )
                    }
                    val previewSurface = Surface(surfaceTexture)
                    previewSurfaceRef = previewSurface

                    try {
                        camera.createCaptureSession(
                            listOf(previewSurface),
                            object : CameraCaptureSession.StateCallback() {
                                override fun onConfigured(session: CameraCaptureSession) {
                                    captureSessionRef = session
                                    updateRepeatingPreview(
                                        camera = camera,
                                        session = session,
                                        surface = previewSurface,
                                        torchEnabled = isFlashlightOn
                                    )
                                }

                                override fun onConfigureFailed(session: CameraCaptureSession) {}
                            },
                            backgroundHandler
                        )
                    } catch (_: Exception) {}
                }

                override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                    cameraDeviceRef = null
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    cameraDeviceRef = null
                }
            }, backgroundHandler)
        } catch (_: Exception) {}
    }

    // Переключение фонарика на живой сессии камеры
    LaunchedEffect(isFlashlightOn) {
        val camera = cameraDeviceRef
        val session = captureSessionRef
        val surface = previewSurfaceRef
        if (camera != null && session != null && surface != null) {
            updateRepeatingPreview(camera, session, surface, isFlashlightOn)
        }
    }

    val scheme = LocalAnonGramScheme.current

    if (!hasCameraPermission) {
        // Защита от пустого экрана при отсутствии разрешения на камеру — в активной теме приложения
        AnonGramScreenSurface {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = CircleShape,
                        color = scheme.islandBg,
                        modifier = Modifier
                            .size(44.dp)
                            .border(0.8.dp, scheme.islandBorder, CircleShape)
                    ) {
                        IconButton(onClick = onBack) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = strings.close,
                                tint = scheme.textPrimary
                            )
                        }
                    }
                }
                QrPermissionNotice(
                    icon = Icons.Outlined.CameraAlt,
                    title = strings.cameraPermissionRequiredTitle,
                    description = strings.cameraPermissionRequiredDescription,
                    buttonText = strings.allowCameraAccess,
                    onRequestPermission = {
                        permissionLauncher.launch(Manifest.permission.CAMERA)
                    }
                )
            }
        }
    } else {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .background(scheme.background)
        ) {
            val viewfinderSize = minOf(maxWidth * 0.78f, 304.dp)
            // 1. Живое видео с камеры с корректным centerCrop-масштабом без растягивания
            AndroidView(
                factory = { ctx ->
                    TextureView(ctx).apply {
                        surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                                textureViewRef = this@apply
                                configureCenterCropTransform(
                                    this@apply,
                                    w,
                                    h,
                                    previewBufferSize.width,
                                    previewBufferSize.height
                                )
                                startQrCameraPreview(this@apply)
                            }

                            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {
                                configureCenterCropTransform(
                                    this@apply,
                                    w,
                                    h,
                                    previewBufferSize.width,
                                    previewBufferSize.height
                                )
                            }

                            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean = true
                            override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
                        }
                    }
                },
                modifier = Modifier.fillMaxSize()
            )

            // 2. Затемнённая вуаль строго ВОКРУГ центрального квадрата (без BlendMode.Clear)
            Canvas(modifier = Modifier.fillMaxSize()) {
                val boxPx = viewfinderSize.toPx()
                val left = (size.width - boxPx) / 2f
                val top = (size.height - boxPx) / 2f
                val right = left + boxPx
                val bottom = top + boxPx
                val scrim = scheme.overlayScrim

                drawRect(color = scrim, topLeft = Offset.Zero, size = androidx.compose.ui.geometry.Size(size.width, top.coerceAtLeast(0f)))
                drawRect(color = scrim, topLeft = Offset(0f, bottom), size = androidx.compose.ui.geometry.Size(size.width, (size.height - bottom).coerceAtLeast(0f)))
                drawRect(color = scrim, topLeft = Offset(0f, top), size = androidx.compose.ui.geometry.Size(left.coerceAtLeast(0f), boxPx))
                drawRect(color = scrim, topLeft = Offset(right, top), size = androidx.compose.ui.geometry.Size((size.width - right).coerceAtLeast(0f), boxPx))
            }

            // 3. Строго по геометрическому центру экрана — увеличенная рамка видоискателя
            QrScannerViewfinder(
                frameSize = viewfinderSize,
                modifier = Modifier.align(Alignment.Center)
            )

            // 4. Верхняя панель: кнопка X + заголовок сканера
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .safeStatusBarPadding()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(scheme.islandBg.copy(alpha = 0.78f))
                        .border(1.dp, scheme.islandBorder, CircleShape)
                        .clickable(onClick = onBack),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = strings.close,
                        tint = scheme.textPrimary,
                        modifier = Modifier.size(21.dp)
                    )
                }

                Text(
                    text = strings.scanQrCode,
                    color = scheme.textPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f)
                )

                Spacer(modifier = Modifier.size(44.dp))
            }

            // 5. Нижние кнопки управления: Фонарик строго по центру снизу, справа — выбор фото из галереи
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomCenter)
                    .safeNavigationBarPadding()
                    .padding(bottom = 38.dp, start = 20.dp, end = 20.dp)
            ) {
                // Слева — матовая кнопка «Мой QR» (прямо внутри сканера, снизу вверх)
                if (onOpenMyQr != null) {
                    val myQrLabel = com.anongram.app.features.qr.i18n.QrCenterI18n.current.myQrButton
                    Row(
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .height(56.dp)
                            .clip(RoundedCornerShape(28.dp))
                            .background(scheme.islandBg.copy(alpha = 0.85f))
                            .border(1.dp, scheme.islandBorder, RoundedCornerShape(28.dp))
                            .clickable(onClick = onOpenMyQr)
                            .padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.QrCode2,
                            contentDescription = myQrLabel,
                            tint = scheme.textPrimary,
                            modifier = Modifier.size(21.dp)
                        )
                        Text(
                            text = myQrLabel,
                            color = scheme.textPrimary,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1
                        )
                    }
                }

                // Фонарик строго по центру (светится цветом активной темы при включении)
                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(62.dp)
                        .clip(CircleShape)
                        .background(
                            if (isFlashlightOn) scheme.accent
                            else scheme.islandBg.copy(alpha = 0.85f)
                        )
                        .border(
                            1.2.dp,
                            if (isFlashlightOn) scheme.accent else scheme.islandBorder,
                            CircleShape
                        )
                        .clickable {
                            isFlashlightOn = !isFlashlightOn
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (isFlashlightOn) Icons.Default.FlashOn else Icons.Default.FlashOff,
                        contentDescription = strings.flashlightDescription,
                        tint = if (isFlashlightOn) scheme.onAccent else scheme.textPrimary,
                        modifier = Modifier.size(27.dp)
                    )
                }

                // Справа — выбор изображения с QR из галереи (только в Контактах и Настройках)
                if (showGalleryButton) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .padding(end = 18.dp)
                            .size(56.dp)
                            .clip(CircleShape)
                            .background(scheme.islandBg.copy(alpha = 0.85f))
                            .border(1.dp, scheme.islandBorder, CircleShape)
                            .clickable {
                                googlePhotoPickerLauncher.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                )
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.PhotoLibrary,
                            contentDescription = strings.pickPhotoDescription,
                            tint = scheme.textPrimary,
                            modifier = Modifier.size(25.dp)
                        )
                    }
                }
            }
        }
    }
}

private fun decodeQrFromUri(context: Context, uri: Uri): String? {
    return runCatching {
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, boundsOpts)
        }
        val maxDim = max(boundsOpts.outWidth, boundsOpts.outHeight)
        var sampleSize = 1
        while (maxDim / sampleSize > 1600) {
            sampleSize *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bitmap = context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, decodeOpts)
        } ?: return null
        try {
            // 1. Полное изображение
            decodeQrFromBitmap(bitmap)?.let { return it }
            // 2. Кропы для высоких скриншотов телефона (центр, верх-центр, низ-центр)
            val w = bitmap.width
            val h = bitmap.height
            if (w >= 200 && h >= 200) {
                val cropSize = min(w, h)
                val xOff = ((w - cropSize) / 2).coerceAtLeast(0)
                val yOffsets = listOf(
                    ((h - cropSize) / 2).coerceAtLeast(0),
                    ((h - cropSize) * 0.25f).toInt().coerceIn(0, (h - cropSize).coerceAtLeast(0)),
                    ((h - cropSize) * 0.75f).toInt().coerceIn(0, (h - cropSize).coerceAtLeast(0))
                ).distinct()
                for (yOff in yOffsets) {
                    val crop = runCatching {
                        Bitmap.createBitmap(bitmap, xOff, yOff, cropSize, cropSize)
                    }.getOrNull() ?: continue
                    try {
                        decodeQrFromBitmap(crop)?.let { return it }
                    } finally {
                        crop.recycle()
                    }
                }
            }
            null
        } finally {
            bitmap.recycle()
        }
    }.getOrNull()
}

private fun decodeQrFromBitmap(source: Bitmap): String? {
    val maxDim = max(source.width, source.height)
    val working = if (maxDim > 1024) {
        val scale = 1024f / maxDim
        Bitmap.createScaledBitmap(
            source,
            (source.width * scale).toInt().coerceAtLeast(1),
            (source.height * scale).toInt().coerceAtLeast(1),
            true
        )
    } else {
        source
    }
    return try {
        val w = working.width
        val h = working.height
        if (w <= 0 || h <= 0) return null
        val pixels = IntArray(w * h)
        working.getPixels(pixels, 0, w, 0, 0, w, h)
        val lumSource = RGBLuminanceSource(w, h, pixels)
        val hints = mapOf(
            DecodeHintType.TRY_HARDER to true,
            DecodeHintType.CHARACTER_SET to "UTF-8"
        )
        val reader = QRCodeReader()
        runCatching {
            reader.decode(BinaryBitmap(HybridBinarizer(lumSource)), hints)?.text
        }.getOrNull() ?: run {
            reader.reset()
            runCatching {
                reader.decode(BinaryBitmap(GlobalHistogramBinarizer(lumSource)), hints)?.text
            }.getOrNull()
        } ?: run {
            reader.reset()
            runCatching {
                reader.decode(BinaryBitmap(HybridBinarizer(lumSource.invert())), hints)?.text
            }.getOrNull()
        }
    } finally {
        if (working !== source) {
            working.recycle()
        }
    }
}
