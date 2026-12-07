package com.anongram.app.features.settings.qr.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.Image
import android.media.ImageReader
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.util.Size
import android.view.Surface
import android.view.TextureView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.anongram.app.core.i18n.AppLanguage
import com.anongram.app.core.i18n.LanguageSettingsStore
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.AnonGramScreenSurface
import com.anongram.app.core.ui.AnonToastController
import com.anongram.app.core.ui.safeNavigationBarPadding
import com.anongram.app.core.ui.safeStatusBarPadding
import com.anongram.app.features.qr.domain.UniversalQrRouter
import com.anongram.app.features.settings.qr.i18n.QrI18n
import com.anongram.app.features.settings.qr.ui.components.QrPermissionNotice
import com.anongram.app.features.settings.qr.ui.components.QrScannerViewfinder
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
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
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max
import kotlin.math.min

/**
 * Улучшенный универсальный QR-сканер AnonGram (`Camera2` + `ImageReader YUV_420_888`):
 * - Декодирует нативную Y-плоскость сенсора без искажений `TextureView` (~8–10 FPS);
 * - 3-ступенчатое распознавание: кроп центра видоискателя → полный кадр → инверсия яркости;
 * - Тап по экрану запускает автофокус, капсула зума `1× / 1.5× / 2×` помогает на мелких экранах;
 * - Строго принимает ТОЛЬКО QR-коды AnonGram (`UniversalQrRouter.isSupportedAnonGramQr`):
 *   сторонние QR не закрывают сканер, а показывают мягкую тематическую подсказку внутри видоискателя.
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
    val haptic = LocalHapticFeedback.current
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
    var zoomRatio by remember { mutableFloatStateOf(1f) }
    var maxDigitalZoom by remember { mutableFloatStateOf(2f) }
    var sensorActiveArray by remember { mutableStateOf<Rect?>(null) }

    var foreignQrBannerVisible by remember { mutableStateOf(false) }
    var foreignQrNonce by remember { mutableLongStateOf(0L) }

    val hasDeliveredResult = remember { AtomicBoolean(false) }
    val isPausedAtomic = remember { AtomicBoolean(isScanningPaused) }
    val lastYuvDecodeMs = remember { AtomicLong(0L) }
    val yuvFramesSeen = remember { AtomicLong(0L) }

    LaunchedEffect(isScanningPaused) {
        isPausedAtomic.set(isScanningPaused)
        if (!isScanningPaused) {
            hasDeliveredResult.set(false)
        }
    }

    LaunchedEffect(foreignQrNonce) {
        if (foreignQrNonce > 0L) {
            foreignQrBannerVisible = true
            delay(2_200L)
            foreignQrBannerVisible = false
        }
    }

    fun deliverDecodedCandidate(raw: String) {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return
        if (!UniversalQrRouter.isSupportedAnonGramQr(trimmed)) {
            scope.launch(Dispatchers.Main) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                foreignQrNonce = System.currentTimeMillis()
            }
            return
        }
        if (hasDeliveredResult.compareAndSet(false, true)) {
            scope.launch(Dispatchers.Main) {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                onQrDetected(trimmed)
            }
        }
    }

    // Camera2 ссылки для живого превью, ImageReader YUV и управления вспышкой/зумом
    var textureViewRef by remember { mutableStateOf<TextureView?>(null) }
    var cameraDeviceRef by remember { mutableStateOf<CameraDevice?>(null) }
    var captureSessionRef by remember { mutableStateOf<CameraCaptureSession?>(null) }
    var previewSurfaceRef by remember { mutableStateOf<Surface?>(null) }
    var imageReaderRef by remember { mutableStateOf<ImageReader?>(null) }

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
                imageReaderRef?.close()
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
                    if (!UniversalQrRouter.isSupportedAnonGramQr(decoded)) {
                        foreignQrNonce = System.currentTimeMillis()
                        AnonToastController.show(
                            if (isRu) "Поддерживаются только QR-коды AnonGram"
                            else "Only AnonGram QR codes are supported"
                        )
                    } else if (hasDeliveredResult.compareAndSet(false, true)) {
                        AnonToastController.show(strings.photoQrProcessed)
                        onQrDetected(decoded)
                    }
                } else {
                    AnonToastController.show(
                        if (isRu) "QR-код на выбранном фото не найден"
                        else "No QR code found in selected photo"
                    )
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        if (!hasCameraPermission) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    // Резервный цикл чтения с TextureView (работает только если виртуальная камера не отдала YUV-кадры)
    LaunchedEffect(hasCameraPermission, isScanningPaused) {
        if (!hasCameraPermission || isScanningPaused) return@LaunchedEffect
        delay(900L)
        while (isActive && !hasDeliveredResult.get()) {
            delay(300L)
            if (yuvFramesSeen.get() > 0L) {
                delay(1_000L)
                continue
            }
            val tv = textureViewRef
            if (tv != null && tv.isAvailable && tv.width > 0 && tv.height > 0) {
                val targetW = min(tv.width, 960)
                val targetH = (targetW.toFloat() * tv.height / tv.width).toInt().coerceAtLeast(1)
                val frameBitmap = tv.getBitmap(targetW, targetH)
                if (frameBitmap != null) {
                    val decoded = withContext(Dispatchers.IO) {
                        try {
                            decodeQrFromBitmapWithCrops(frameBitmap)
                        } finally {
                            frameBitmap.recycle()
                        }
                    }
                    if (!decoded.isNullOrBlank()) {
                        deliverDecodedCandidate(decoded)
                        if (hasDeliveredResult.get()) break
                    }
                }
            }
        }
    }

    fun computeCropRegion(activeRect: Rect?, zoom: Float): Rect? {
        val r = activeRect ?: return null
        val z = zoom.coerceIn(1f, maxDigitalZoom.coerceAtLeast(1f))
        if (z <= 1.01f) return r
        val cropW = (r.width() / z).toInt().coerceAtLeast(1)
        val cropH = (r.height() / z).toInt().coerceAtLeast(1)
        val left = (r.width() - cropW) / 2
        val top = (r.height() - cropH) / 2
        return Rect(left, top, left + cropW, top + cropH)
    }

    fun updateRepeatingPreview(
        camera: CameraDevice,
        session: CameraCaptureSession,
        previewSurface: Surface,
        readerSurface: Surface?,
        torchEnabled: Boolean,
        zoom: Float,
        triggerAf: Boolean = false
    ) {
        try {
            val requestBuilder = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(previewSurface)
                if (readerSurface != null) {
                    addTarget(readerSurface)
                }
                set(
                    CaptureRequest.CONTROL_AF_MODE,
                    CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
                )
                set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                set(
                    CaptureRequest.FLASH_MODE,
                    if (torchEnabled) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF
                )
                computeCropRegion(sensorActiveArray, zoom)?.let { crop ->
                    set(CaptureRequest.SCALER_CROP_REGION, crop)
                }
            }
            session.setRepeatingRequest(requestBuilder.build(), null, backgroundHandler)
            if (triggerAf) {
                requestBuilder.set(
                    CaptureRequest.CONTROL_AF_TRIGGER,
                    CaptureRequest.CONTROL_AF_TRIGGER_START
                )
                session.capture(requestBuilder.build(), null, backgroundHandler)
            }
        } catch (_: Exception) {}
    }

    var previewBufferSize by remember { mutableStateOf(Size(1920, 1080)) }

    fun configureCenterCropTransform(tv: TextureView, viewW: Int, viewH: Int, bufW: Int, bufH: Int) {
        if (viewW <= 0 || viewH <= 0 || bufW <= 0 || bufH <= 0) return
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
            sensorActiveArray = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
            maxDigitalZoom = (chars.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 2f)
                .coerceIn(1f, 4f)
            val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val viewAspect = if (textureView.width > 0 && textureView.height > 0) {
                max(textureView.width, textureView.height).toFloat() / min(textureView.width, textureView.height).toFloat()
            } else {
                16f / 9f
            }
            val previewCandidates = map?.getOutputSizes(SurfaceTexture::class.java)
                ?.filter { it.width in 640..1920 && it.height in 480..1080 }
                .orEmpty()
            val chosenPreview = previewCandidates
                .minByOrNull { sz ->
                    val a = max(sz.width, sz.height).toFloat() / min(sz.width, sz.height).toFloat()
                    kotlin.math.abs(a - viewAspect) - (sz.width * sz.height) / 10_000_000f
                }
                ?: Size(1920, 1080)
            previewBufferSize = chosenPreview

            val yuvCandidates = map?.getOutputSizes(ImageFormat.YUV_420_888)
                ?.filter { it.width in 640..1600 && it.height in 480..1200 }
                .orEmpty()
            val chosenYuv = yuvCandidates
                .minByOrNull { sz -> kotlin.math.abs(sz.width - 1280) + kotlin.math.abs(sz.height - 960) }
                ?: Size(1280, 720)

            captureSessionRef?.close()
            captureSessionRef = null
            cameraDeviceRef?.close()
            cameraDeviceRef = null
            imageReaderRef?.close()
            imageReaderRef = null

            val reader = ImageReader.newInstance(
                chosenYuv.width,
                chosenYuv.height,
                ImageFormat.YUV_420_888,
                2
            ).apply {
                setOnImageAvailableListener({ ir ->
                    val img = runCatching { ir.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
                    try {
                        yuvFramesSeen.incrementAndGet()
                        if (isPausedAtomic.get() || hasDeliveredResult.get()) return@setOnImageAvailableListener
                        val nowMs = System.currentTimeMillis()
                        if (nowMs - lastYuvDecodeMs.get() < 110L) return@setOnImageAvailableListener
                        lastYuvDecodeMs.set(nowMs)

                        val decoded = decodeQrFromYuvImage(img)
                        if (!decoded.isNullOrBlank()) {
                            deliverDecodedCandidate(decoded)
                        }
                    } finally {
                        runCatching { img.close() }
                    }
                }, backgroundHandler)
            }
            imageReaderRef = reader

            cameraManager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    cameraDeviceRef = camera
                    val surfaceTexture = textureView.surfaceTexture ?: return
                    surfaceTexture.setDefaultBufferSize(chosenPreview.width, chosenPreview.height)
                    textureView.post {
                        configureCenterCropTransform(
                            textureView,
                            textureView.width,
                            textureView.height,
                            chosenPreview.width,
                            chosenPreview.height
                        )
                    }
                    val previewSurface = Surface(surfaceTexture)
                    previewSurfaceRef = previewSurface
                    val targets = listOf(previewSurface, reader.surface)

                    try {
                        @Suppress("DEPRECATION")
                        camera.createCaptureSession(
                            targets,
                            object : CameraCaptureSession.StateCallback() {
                                override fun onConfigured(session: CameraCaptureSession) {
                                    captureSessionRef = session
                                    updateRepeatingPreview(
                                        camera = camera,
                                        session = session,
                                        previewSurface = previewSurface,
                                        readerSurface = reader.surface,
                                        torchEnabled = isFlashlightOn,
                                        zoom = zoomRatio
                                    )
                                }

                                override fun onConfigureFailed(session: CameraCaptureSession) {
                                    // Фолбэк: открываем только previewSurface без ImageReader
                                    runCatching {
                                        @Suppress("DEPRECATION")
                                        camera.createCaptureSession(
                                            listOf(previewSurface),
                                            object : CameraCaptureSession.StateCallback() {
                                                override fun onConfigured(fbSession: CameraCaptureSession) {
                                                    captureSessionRef = fbSession
                                                    updateRepeatingPreview(
                                                        camera = camera,
                                                        session = fbSession,
                                                        previewSurface = previewSurface,
                                                        readerSurface = null,
                                                        torchEnabled = isFlashlightOn,
                                                        zoom = zoomRatio
                                                    )
                                                }
                                                override fun onConfigureFailed(fbSession: CameraCaptureSession) {}
                                            },
                                            backgroundHandler
                                        )
                                    }
                                }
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

    // Обновление фонарика и зума на живой сессии камеры
    LaunchedEffect(isFlashlightOn, zoomRatio) {
        val camera = cameraDeviceRef
        val session = captureSessionRef
        val surface = previewSurfaceRef
        val readerSurface = imageReaderRef?.surface
        if (camera != null && session != null && surface != null) {
            updateRepeatingPreview(camera, session, surface, readerSurface, isFlashlightOn, zoomRatio)
        }
    }

    val scheme = LocalAnonGramScheme.current

    if (!hasCameraPermission) {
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
                .pointerInput(Unit) {
                    detectTapGestures {
                        val camera = cameraDeviceRef
                        val session = captureSessionRef
                        val surface = previewSurfaceRef
                        val readerSurface = imageReaderRef?.surface
                        if (camera != null && session != null && surface != null) {
                            updateRepeatingPreview(
                                camera = camera,
                                session = session,
                                previewSurface = surface,
                                readerSurface = readerSurface,
                                torchEnabled = isFlashlightOn,
                                zoom = zoomRatio,
                                triggerAf = true
                            )
                        }
                    }
                }
        ) {
            val viewfinderSize = minOf(maxWidth * 0.78f, 304.dp)

            // 1. Живое видео с камеры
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

            // 2. Затемнённая вуаль строго ВОКРУГ центрального квадрата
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

            // 3. Строго по центру — рамка видоискателя
            QrScannerViewfinder(
                frameSize = viewfinderSize,
                modifier = Modifier.align(Alignment.Center)
            )

            // 3b. Тематическая плашка «Только QR-коды AnonGram» при наведении на чужой QR (без закрытия сканера)
            AnimatedVisibility(
                visible = foreignQrBannerVisible,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(top = viewfinderSize + 28.dp, start = 24.dp, end = 24.dp)
            ) {
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(scheme.card.copy(alpha = 0.94f))
                        .border(1.dp, scheme.accent.copy(alpha = 0.5f), CircleShape)
                        .padding(horizontal = 16.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Block,
                        contentDescription = null,
                        tint = scheme.accent,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = if (isRu) "Поддерживаются только QR-коды AnonGram" else "Only AnonGram QR codes are supported",
                        color = scheme.textPrimary,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            // 4. Верхняя панель: кнопка X + заголовок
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

            // 5. Нижняя панель: капсула зума (1x / 1.5x / 2x) + Мой QR + Фонарик + Галерея
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomCenter)
                    .safeNavigationBarPadding()
                    .padding(bottom = 34.dp, start = 20.dp, end = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                if (maxDigitalZoom >= 1.5f) {
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(scheme.islandBg.copy(alpha = 0.82f))
                            .border(1.dp, scheme.islandBorder, CircleShape)
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val zoomSteps = listOf(1f, 1.5f, 2f).filter { it <= maxDigitalZoom + 0.05f }
                        zoomSteps.forEach { z ->
                            val selected = kotlin.math.abs(zoomRatio - z) < 0.1f
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(if (selected) scheme.accent else androidx.compose.ui.graphics.Color.Transparent)
                                    .clickable { zoomRatio = z }
                                    .padding(horizontal = 12.dp, vertical = 5.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = if (z == 1.5f) "1.5×" else "${z.toInt()}×",
                                    color = if (selected) scheme.onAccent else scheme.textPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }

                Box(modifier = Modifier.fillMaxWidth()) {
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
                            .clickable { isFlashlightOn = !isFlashlightOn },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = if (isFlashlightOn) Icons.Default.FlashOn else Icons.Default.FlashOff,
                            contentDescription = strings.flashlightDescription,
                            tint = if (isFlashlightOn) scheme.onAccent else scheme.textPrimary,
                            modifier = Modifier.size(27.dp)
                        )
                    }

                    if (showGalleryButton) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.CenterEnd)
                                .padding(end = 6.dp)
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
}

private val QR_DECODE_HINTS = mapOf(
    DecodeHintType.TRY_HARDER to true,
    DecodeHintType.CHARACTER_SET to "UTF-8"
)

/**
 * Декодирует QR напрямую из несжатой Y-плоскости кадра Camera2 (`YUV_420_888`):
 * - 0% искажения пропорций (в отличие от `TextureView.getBitmap`),
 * - 3 прохода: центр видоискателя (квадрат 72%) → полный кадр → инверсия яркости для OLED-экранов.
 */
private fun decodeQrFromYuvImage(image: Image): String? {
    val w = image.width
    val h = image.height
    if (w <= 0 || h <= 0) return null
    val yPlane = image.planes.firstOrNull() ?: return null
    val rowStride = yPlane.rowStride
    val buf = yPlane.buffer
    val yBytes = ByteArray(w * h)
    if (rowStride == w) {
        buf.rewind()
        buf.get(yBytes, 0, min(yBytes.size, buf.remaining()))
    } else {
        val rowTmp = ByteArray(rowStride)
        buf.rewind()
        for (row in 0 until h) {
            val remaining = buf.remaining()
            if (remaining <= 0) break
            val toRead = min(if (row == h - 1) w else rowStride, remaining)
            buf.get(rowTmp, 0, toRead)
            System.arraycopy(rowTmp, 0, yBytes, row * w, min(w, toRead))
        }
    }

    val reader = QRCodeReader()

    // 1. Кроп центрального квадрата (область видоискателя) — самый быстрый и точный проход
    val cropSide = (min(w, h) * 0.78f).toInt().coerceAtLeast(160).coerceAtMost(min(w, h))
    val left = ((w - cropSide) / 2).coerceAtLeast(0)
    val top = ((h - cropSide) / 2).coerceAtLeast(0)
    val centerSrc = PlanarYUVLuminanceSource(yBytes, w, h, left, top, cropSide, cropSide, false)
    tryDecodeSource(reader, centerSrc)?.let { return it }

    // 2. Полный кадр (если QR держится чуть ближе/дальше или со смещением)
    val fullSrc = PlanarYUVLuminanceSource(yBytes, w, h, 0, 0, w, h, false)
    tryDecodeSource(reader, fullSrc)?.let { return it }

    // 3. Инвертированная центральная область (тёмная тема / светлые модули на чёрном фоне)
    runCatching {
        reader.reset()
        reader.decode(BinaryBitmap(HybridBinarizer(centerSrc.invert())), QR_DECODE_HINTS)?.text
    }.getOrNull()?.let { return it }

    return null
}

private fun tryDecodeSource(reader: QRCodeReader, source: com.google.zxing.LuminanceSource): String? {
    runCatching {
        reader.reset()
        reader.decode(BinaryBitmap(HybridBinarizer(source)), QR_DECODE_HINTS)?.text
    }.getOrNull()?.let { return it }
    runCatching {
        reader.reset()
        reader.decode(BinaryBitmap(GlobalHistogramBinarizer(source)), QR_DECODE_HINTS)?.text
    }.getOrNull()?.let { return it }
    return null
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
            decodeQrFromBitmapWithCrops(bitmap)
        } finally {
            bitmap.recycle()
        }
    }.getOrNull()
}

private fun decodeQrFromBitmapWithCrops(bitmap: Bitmap): String? {
    decodeQrFromBitmap(bitmap)?.let { return it }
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
    return null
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
        val reader = QRCodeReader()
        tryDecodeSource(reader, lumSource) ?: run {
            reader.reset()
            runCatching {
                reader.decode(BinaryBitmap(HybridBinarizer(lumSource.invert())), QR_DECODE_HINTS)?.text
            }.getOrNull()
        }
    } finally {
        if (working !== source) {
            working.recycle()
        }
    }
}
