package com.anongram.app.features.profile.avatar

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.net.Uri
import android.view.TextureView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.features.chats.media.data.MediaVaultManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import android.util.Base64
import android.util.LruCache
import java.io.ByteArrayInputStream

/**
 * Универсальный рендерер аватара профиля (фото, зацикленное видео до 20с,
 * эмодзи на градиенте или монограмма).
 */
@Composable
fun ProfileAvatarView(
    avatar: ProfileAvatar,
    displayName: String,
    modifier: Modifier = Modifier,
    monogramFontSize: TextUnit = 32.sp,
    emojiFontSize: TextUnit = 40.sp,
    playVideo: Boolean = true,
    fitInside: Boolean = false
) {
    val scheme = LocalAnonGramScheme.current
    val context = LocalContext.current

    Box(
        modifier = modifier.clipToBounds(),
        contentAlignment = Alignment.Center
    ) {
        when (avatar) {
            is ProfileAvatar.None -> {
                MonogramFallback(
                    displayName = displayName,
                    monogramFontSize = monogramFontSize
                )
            }

            is ProfileAvatar.Emoji -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Brush.linearGradient(colors = listOf(avatar.bgStart, avatar.bgEnd))),
                    contentAlignment = Alignment.Center
                ) {
                    Text(text = avatar.emoji, fontSize = emojiFontSize)
                }
            }

            is ProfileAvatar.Photo -> {
                var bitmap by remember(avatar.uriString) {
                    mutableStateOf(getCachedAvatarPhotoImage(avatar.uriString))
                }
                var loadAttempted by remember(avatar.uriString) { mutableStateOf(bitmap != null) }
                LaunchedEffect(avatar.uriString) {
                    if (bitmap == null) {
                        var loaded = loadAvatarPhotoBitmap(context, avatar.uriString, avatar.uri)
                        if (loaded == null) {
                            delay(120L)
                            loaded = loadAvatarPhotoBitmap(context, avatar.uriString, avatar.uri)
                        }
                        if (loaded != null) bitmap = loaded
                        loadAttempted = true
                    }
                }
                val bmp = bitmap
                if (bmp != null) {
                    Image(
                        bitmap = bmp,
                        contentDescription = null,
                        contentScale = if (fitInside) ContentScale.Fit else ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                if (!fitInside) {
                                    scaleX = avatar.zoom * if (avatar.mirrorHorizontal) -1f else 1f
                                    scaleY = avatar.zoom
                                    translationX = avatar.panX * size.width
                                    translationY = avatar.panY * size.height
                                    rotationZ = avatar.rotationDegrees.toFloat()
                                }
                            }
                    )
                } else if (loadAttempted) {
                    // Если фото не декодировалось (повреждённый/устаревший vault URI) — мягкий фолбэк вместо чёрного квадрата
                    MonogramFallback(displayName = displayName, monogramFontSize = monogramFontSize)
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(scheme.surface)
                    )
                }
            }

            is ProfileAvatar.Video -> {
                var thumbBitmap by remember(avatar.uriString, avatar.thumbnailFrameMs) {
                    mutableStateOf(getCachedAvatarVideoImage(avatar.uriString, avatar.thumbnailFrameMs))
                }
                LaunchedEffect(avatar.uriString, avatar.thumbnailFrameMs) {
                    if (thumbBitmap == null) {
                        var loaded = loadAvatarVideoFrame(context, avatar.uriString, avatar.uri, avatar.thumbnailFrameMs)
                        if (loaded == null) {
                            delay(180L)
                            loaded = loadAvatarVideoFrame(context, avatar.uriString, avatar.uri, avatar.thumbnailFrameMs)
                        }
                        if (loaded != null) thumbBitmap = loaded
                    }
                }

                val bmp = thumbBitmap
                if (bmp != null) {
                    Image(
                        bitmap = bmp,
                        contentDescription = null,
                        contentScale = if (fitInside) ContentScale.Fit else ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                if (!fitInside) {
                                    scaleX = avatar.zoom * if (avatar.mirrorHorizontal) -1f else 1f
                                    scaleY = avatar.zoom
                                    translationX = avatar.panX * size.width
                                    translationY = avatar.panY * size.height
                                    rotationZ = avatar.rotationDegrees.toFloat()
                                }
                            }
                    )
                } else {
                    // Никогда не мигаем монограммой, если у профиля установлено видео!
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(if (fitInside) androidx.compose.ui.graphics.Color.Black else scheme.surface)
                    )
                }

                if (playVideo) {
                    var playablePath by remember(avatar.uriString) { mutableStateOf<String?>(null) }
                    LaunchedEffect(avatar.uriString) {
                        playablePath = withContext(Dispatchers.IO) {
                            resolvePlayableAvatarVideoFile(context, avatar.uriString, avatar.uri)?.absolutePath
                        }
                    }

                    val localVideoPath = playablePath
                    if (localVideoPath != null) {
                        var player by remember(localVideoPath, fitInside) { mutableStateOf<MediaPlayer?>(null) }
                        var surfaceRef by remember(localVideoPath, fitInside) { mutableStateOf<android.view.Surface?>(null) }
                        AndroidView(
                            factory = { ctx ->
                                var videoW = 0f
                                var videoH = 0f
                                fun TextureView.applyAspectMatrix(viewW: Int, viewH: Int) {
                                    if (videoW <= 0f || videoH <= 0f || viewW <= 0 || viewH <= 0) return
                                    val viewRatio = viewW.toFloat() / viewH.toFloat()
                                    val videoRatio = videoW / videoH
                                    val sx: Float
                                    val sy: Float
                                    if (fitInside) {
                                        // Полный экран: оригинальные пропорции видео (Fit / Letterbox) без растяжения
                                        sx = if (videoRatio < viewRatio) videoRatio / viewRatio else 1f
                                        sy = if (videoRatio > viewRatio) viewRatio / videoRatio else 1f
                                    } else {
                                        // Шапка профиля: аккуратный Center-Crop без растягивания
                                        sx = if (videoRatio > viewRatio) videoRatio / viewRatio else 1f
                                        sy = if (videoRatio < viewRatio) viewRatio / videoRatio else 1f
                                    }
                                    val m = Matrix()
                                    m.setScale(sx, sy, viewW / 2f, viewH / 2f)
                                    setTransform(m)
                                }
                                TextureView(ctx).apply {
                                    isOpaque = false
                                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                                        override fun onSurfaceTextureAvailable(
                                            st: android.graphics.SurfaceTexture,
                                            w: Int,
                                            h: Int
                                        ) {
                                            val surf = android.view.Surface(st)
                                            surfaceRef = surf
                                            val mp = MediaPlayer().apply {
                                                runCatching {
                                                    setDataSource(localVideoPath)
                                                    setSurface(surf)
                                                    setVolume(0f, 0f)
                                                    isLooping = true
                                                    setOnErrorListener { _, _, _ -> true }
                                                    setOnPreparedListener { prepared ->
                                                        videoW = prepared.videoWidth.toFloat()
                                                        videoH = prepared.videoHeight.toFloat()
                                                        applyAspectMatrix(width.takeIf { it > 0 } ?: w, height.takeIf { it > 0 } ?: h)
                                                        if (avatar.trimStartMs > 0L) {
                                                            prepared.seekTo(avatar.trimStartMs.toInt())
                                                        }
                                                        prepared.start()
                                                    }
                                                    prepareAsync()
                                                }
                                            }
                                            player = mp
                                        }

                                        override fun onSurfaceTextureSizeChanged(
                                            st: android.graphics.SurfaceTexture,
                                            w: Int,
                                            h: Int
                                        ) {
                                            applyAspectMatrix(w, h)
                                        }

                                        override fun onSurfaceTextureDestroyed(st: android.graphics.SurfaceTexture): Boolean {
                                            runCatching { player?.release() }
                                            runCatching { surfaceRef?.release() }
                                            player = null
                                            surfaceRef = null
                                            return true
                                        }

                                        override fun onSurfaceTextureUpdated(st: android.graphics.SurfaceTexture) = Unit
                                    }
                                }
                            },
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    if (!fitInside) {
                                        scaleX = avatar.zoom * if (avatar.mirrorHorizontal) -1f else 1f
                                        scaleY = avatar.zoom
                                        translationX = avatar.panX * size.width
                                        translationY = avatar.panY * size.height
                                        rotationZ = avatar.rotationDegrees.toFloat()
                                    }
                                }
                        )

                        LaunchedEffect(player, avatar.trimStartMs, avatar.trimEndMs) {
                            val mp = player ?: return@LaunchedEffect
                            val start = avatar.trimStartMs.toInt()
                            val end = avatar.trimEndMs.coerceAtLeast(avatar.trimStartMs + 500L).toInt()
                            while (true) {
                                delay(150)
                                runCatching {
                                    if (mp.isPlaying && mp.currentPosition >= end) {
                                        mp.seekTo(start)
                                    }
                                }
                            }
                        }

                        DisposableEffect(localVideoPath, fitInside) {
                            onDispose {
                                runCatching { player?.release() }
                                runCatching { surfaceRef?.release() }
                                player = null
                                surfaceRef = null
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MonogramFallback(
    displayName: String,
    monogramFontSize: TextUnit
) {
    val scheme = LocalAnonGramScheme.current
    val initial = remember(displayName) {
        displayName.trim()
            .firstOrNull { it.isLetterOrDigit() }
            ?.uppercaseChar()
            ?.toString()
            ?: "A"
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.linearGradient(colors = listOf(scheme.islandBg, scheme.card))
            ),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = initial,
            color = scheme.accent,
            fontSize = monogramFontSize,
            fontWeight = FontWeight.Bold
        )
    }
}

private val inlineAvatarBitmapCache = LruCache<String, Bitmap>(96)
private val avatarImageBitmapCache = LruCache<String, ImageBitmap>(128)

private fun photoCacheKey(uriString: String): String =
    "p:${uriString.length}:${uriString.hashCode()}"

private fun videoThumbCacheKey(uriString: String, frameMs: Long): String =
    "v:${uriString.length}:${uriString.hashCode()}:$frameMs"

internal fun getCachedAvatarPhotoImage(uriString: String): ImageBitmap? =
    avatarImageBitmapCache.get(photoCacheKey(uriString))

internal fun getCachedAvatarVideoImage(uriString: String, frameMs: Long): ImageBitmap? =
    avatarImageBitmapCache.get(videoThumbCacheKey(uriString, frameMs))

private suspend fun loadAvatarPhotoBitmap(
    context: Context,
    uriString: String,
    uri: Uri
): ImageBitmap? {
    val key = photoCacheKey(uriString)
    avatarImageBitmapCache.get(key)?.let { return it }
    return withContext(Dispatchers.IO) {
        decodeAvatarBitmap(context, uriString)?.asImageBitmap()?.also { img ->
            avatarImageBitmapCache.put(key, img)
        }
    }
}

internal fun decodeAvatarBitmap(
    context: Context,
    uriString: String
): Bitmap? = runCatching {
    if (uriString.startsWith("img|")) {
        val cacheKey = "${uriString.length}:${uriString.hashCode()}"
        inlineAvatarBitmapCache.get(cacheKey)?.let { if (!it.isRecycled) return it }
        val b64 = uriString.removePrefix("img|").trim()
        val raw = Base64.decode(b64, Base64.NO_WRAP)
        val bmp = BitmapFactory.decodeByteArray(raw, 0, raw.size)
        if (bmp != null) inlineAvatarBitmapCache.put(cacheKey, bmp)
        return bmp
    }
    val vaultId = MediaVaultManager.extractFileId(uriString)
    val rawBytes = if (vaultId != null) {
        MediaVaultManager.decryptToBytes(vaultId, cacheInRam = true)
    } else {
        context.contentResolver.openInputStream(Uri.parse(uriString))?.use { it.readBytes() }
    } ?: return@runCatching null
    decodeRotatedBitmap(rawBytes)
}.getOrNull()

private fun decodeRotatedBitmap(bytes: ByteArray): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
    var sample = 1
    while (maxDim / sample > 1600) {
        sample *= 2
    }
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
    val orientation = runCatching {
        ExifInterface(ByteArrayInputStream(bytes))
            .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

    val matrix = Matrix()
    var needsTransform = false
    when (orientation) {
        ExifInterface.ORIENTATION_ROTATE_90 -> { matrix.postRotate(90f); needsTransform = true }
        ExifInterface.ORIENTATION_ROTATE_180 -> { matrix.postRotate(180f); needsTransform = true }
        ExifInterface.ORIENTATION_ROTATE_270 -> { matrix.postRotate(270f); needsTransform = true }
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> { matrix.postScale(-1f, 1f); needsTransform = true }
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> { matrix.postScale(1f, -1f); needsTransform = true }
    }
    return if (needsTransform) {
        runCatching {
            val rotated = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
            if (rotated !== decoded) decoded.recycle()
            rotated
        }.getOrDefault(decoded)
    } else {
        decoded
    }
}

private suspend fun loadAvatarVideoFrame(
    context: Context,
    uriString: String,
    uri: Uri,
    frameMs: Long
): ImageBitmap? {
    val key = videoThumbCacheKey(uriString, frameMs)
    avatarImageBitmapCache.get(key)?.let { return it }
    return withContext(Dispatchers.IO) {
        extractAvatarVideoFrameBitmap(context, uriString, uri, frameMs)?.asImageBitmap()?.also { img ->
            avatarImageBitmapCache.put(key, img)
        }
    }
}

internal fun extractAvatarVideoFrameBitmap(
    context: Context,
    uriString: String,
    uri: Uri,
    frameMs: Long
): Bitmap? {
    val retriever = MediaMetadataRetriever()
    val vaultDs = MediaVaultManager.openMediaDataSource(uriString)
    return runCatching {
        if (vaultDs != null) {
            retriever.setDataSource(vaultDs)
        } else {
            retriever.setDataSource(context, uri)
        }
        retriever.getFrameAtTime(
            frameMs * 1000L,
            MediaMetadataRetriever.OPTION_CLOSEST_SYNC
        ) ?: retriever.frameAtTime
    }.getOrNull().also {
        runCatching { vaultDs?.close() }
        runCatching { retriever.release() }
    }
}

private fun resolvePlayableAvatarVideoFile(
    context: Context,
    uriString: String,
    uri: Uri
): java.io.File? = runCatching {
    val cacheFile = java.io.File(context.cacheDir, "avatar_vid_${uriString.hashCode().toUInt()}.mp4")
    if (cacheFile.exists() && cacheFile.length() > 1024L) {
        return@runCatching cacheFile
    }
    val vaultId = MediaVaultManager.extractFileId(uriString)
    if (vaultId != null) {
        val bytes = MediaVaultManager.decryptToBytes(vaultId, cacheInRam = false, maxBytes = 64 * 1024 * 1024)
            ?: return@runCatching null
        cacheFile.writeBytes(bytes)
        return@runCatching cacheFile
    }
    if (uri.scheme == "file" || uri.scheme == null) {
        val f = java.io.File(uri.path ?: return@runCatching null)
        if (f.exists() && f.length() > 0L) return@runCatching f
    }
    context.contentResolver.openInputStream(uri)?.use { inp ->
        cacheFile.outputStream().use { out -> inp.copyTo(out) }
    }
    if (cacheFile.exists() && cacheFile.length() > 0L) cacheFile else null
}.getOrNull()
