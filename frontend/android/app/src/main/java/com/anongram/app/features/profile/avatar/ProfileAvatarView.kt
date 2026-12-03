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
    playVideo: Boolean = true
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
                var bitmap by remember(avatar.uriString) { mutableStateOf<ImageBitmap?>(null) }
                LaunchedEffect(avatar.uriString) {
                    bitmap = loadAvatarPhotoBitmap(context, avatar.uriString, avatar.uri)
                    if (bitmap == null) {
                        delay(180L)
                        bitmap = loadAvatarPhotoBitmap(context, avatar.uriString, avatar.uri)
                    }
                }
                val bmp = bitmap
                if (bmp != null) {
                    Image(
                        bitmap = bmp,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                scaleX = avatar.zoom * if (avatar.mirrorHorizontal) -1f else 1f
                                scaleY = avatar.zoom
                                translationX = avatar.panX * size.width
                                translationY = avatar.panY * size.height
                                rotationZ = avatar.rotationDegrees.toFloat()
                            }
                    )
                } else {
                    MonogramFallback(
                        displayName = displayName,
                        monogramFontSize = monogramFontSize
                    )
                }
            }

            is ProfileAvatar.Video -> {
                var thumbBitmap by remember(avatar.uriString, avatar.thumbnailFrameMs) {
                    mutableStateOf<ImageBitmap?>(null)
                }
                LaunchedEffect(avatar.uriString, avatar.thumbnailFrameMs) {
                    thumbBitmap = loadAvatarVideoFrame(context, avatar.uriString, avatar.uri, avatar.thumbnailFrameMs)
                    if (thumbBitmap == null) {
                        delay(180L)
                        thumbBitmap = loadAvatarVideoFrame(context, avatar.uriString, avatar.uri, avatar.thumbnailFrameMs)
                    }
                }

                val bmp = thumbBitmap
                if (bmp != null) {
                    Image(
                        bitmap = bmp,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                scaleX = avatar.zoom * if (avatar.mirrorHorizontal) -1f else 1f
                                scaleY = avatar.zoom
                                translationX = avatar.panX * size.width
                                translationY = avatar.panY * size.height
                                rotationZ = avatar.rotationDegrees.toFloat()
                            }
                    )
                } else {
                    MonogramFallback(
                        displayName = displayName,
                        monogramFontSize = monogramFontSize
                    )
                }

                if (playVideo) {
                    var player by remember(avatar.uriString) { mutableStateOf<MediaPlayer?>(null) }
                    AndroidView(
                        factory = { ctx ->
                            TextureView(ctx).apply {
                                isOpaque = false
                                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                                    override fun onSurfaceTextureAvailable(
                                        st: android.graphics.SurfaceTexture,
                                        w: Int,
                                        h: Int
                                    ) {
                                        val mp = MediaPlayer().apply {
                                            runCatching {
                                                val vaultDs = com.anongram.app.features.transfer.RelayMediaTransferManager
                                                    .openStreamingOrVaultDataSource(ctx, avatar.uriString)
                                                if (vaultDs != null) {
                                                    setDataSource(vaultDs)
                                                } else {
                                                    setDataSource(ctx, avatar.uri)
                                                }
                                                setSurface(android.view.Surface(st))
                                                setVolume(0f, 0f)
                                                isLooping = true
                                                setOnPreparedListener { prepared ->
                                                    // Center-crop матрица без растягивания видео-аватарки
                                                    val vw = prepared.videoWidth.toFloat()
                                                    val vh = prepared.videoHeight.toFloat()
                                                    if (vw > 0f && vh > 0f && w > 0 && h > 0) {
                                                        val viewRatio = w.toFloat() / h.toFloat()
                                                        val videoRatio = vw / vh
                                                        val sx = if (videoRatio > viewRatio) videoRatio / viewRatio else 1f
                                                        val sy = if (videoRatio < viewRatio) viewRatio / videoRatio else 1f
                                                        val m = Matrix()
                                                        m.setScale(sx, sy, w / 2f, h / 2f)
                                                        setTransform(m)
                                                    }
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
                                    ) = Unit

                                    override fun onSurfaceTextureDestroyed(st: android.graphics.SurfaceTexture): Boolean {
                                        runCatching { player?.release() }
                                        player = null
                                        return true
                                    }

                                    override fun onSurfaceTextureUpdated(st: android.graphics.SurfaceTexture) = Unit
                                }
                            }
                        },
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                scaleX = avatar.zoom * if (avatar.mirrorHorizontal) -1f else 1f
                                scaleY = avatar.zoom
                                translationX = avatar.panX * size.width
                                translationY = avatar.panY * size.height
                                rotationZ = avatar.rotationDegrees.toFloat()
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

                    DisposableEffect(avatar.uriString) {
                        onDispose {
                            runCatching { player?.release() }
                            player = null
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

private val inlineAvatarBitmapCache = LruCache<String, Bitmap>(64)

private suspend fun loadAvatarPhotoBitmap(
    context: Context,
    uriString: String,
    uri: Uri
): ImageBitmap? = withContext(Dispatchers.IO) {
    decodeAvatarBitmap(context, uriString)?.asImageBitmap()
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
    while (maxDim / sample > 1024) {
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
): ImageBitmap? = withContext(Dispatchers.IO) {
    extractAvatarVideoFrameBitmap(context, uriString, uri, frameMs)?.asImageBitmap()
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
