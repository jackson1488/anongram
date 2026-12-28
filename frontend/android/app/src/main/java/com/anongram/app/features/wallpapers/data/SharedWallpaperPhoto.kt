package com.anongram.app.features.wallpapers.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest

/** Compact group appearance image: no original EXIF/GPS or local file identifiers.
 * Group appearance metadata is distributed by the existing group snapshot protocol.
 */
internal object SharedWallpaperPhoto {
    const val PREFIX = "img|"
    const val MAX_SPEC_LENGTH = 240_004
    private const val MAX_BYTES = 180_000
    private const val MAX_DIMENSION = 1440

    fun isValidSpec(spec: String): Boolean =
        spec.startsWith(PREFIX) && spec.length in (PREFIX.length + 4)..MAX_SPEC_LENGTH

    fun id(spec: String): String = "photo:" + MessageDigest.getInstance("SHA-256")
        .digest(spec.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 0xff) }

    fun encode(context: Context, uri: Uri): String? = runCatching {
        val source = if (uri.scheme == "file") ImageDecoder.createSource(File(requireNotNull(uri.path)))
        else ImageDecoder.createSource(context.contentResolver, uri)
        val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val w = info.size.width.coerceAtLeast(1)
            val h = info.size.height.coerceAtLeast(1)
            val scale = (MAX_DIMENSION.toFloat() / maxOf(w,h)).coerceAtMost(1f)
            decoder.setTargetSize((w * scale).toInt().coerceAtLeast(1),(h * scale).toInt().coerceAtLeast(1))
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        try {
            var encoded: ByteArray? = null
            for (limit in listOf(MAX_DIMENSION, 1080, 800, 600)) {
                val scale = (limit.toFloat()/maxOf(bitmap.width,bitmap.height)).coerceAtMost(1f)
                val candidate = if (scale < 1f) Bitmap.createScaledBitmap(bitmap,
                    (bitmap.width*scale).toInt().coerceAtLeast(1),(bitmap.height*scale).toInt().coerceAtLeast(1),true) else bitmap
                try {
                    for (quality in listOf(87, 76, 64, 52)) {
                        val out = ByteArrayOutputStream()
                        if (candidate.compress(Bitmap.CompressFormat.JPEG,quality,out) && out.size() in 1..MAX_BYTES) {
                            encoded = out.toByteArray()
                            break
                        }
                    }
                } finally { if (candidate !== bitmap) candidate.recycle() }
                if (encoded != null) break
            }
            encoded?.let { PREFIX + Base64.encodeToString(it, Base64.NO_WRAP) }
        } finally { bitmap.recycle() }
    }.getOrNull()

    fun decode(spec: String): Bitmap? = runCatching {
        if (!isValidSpec(spec)) return null
        val bytes = Base64.decode(spec.removePrefix(PREFIX), Base64.NO_WRAP)
        if (bytes.size !in 1..MAX_BYTES) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes,0,bytes.size,bounds)
        if (bounds.outWidth !in 1..MAX_DIMENSION || bounds.outHeight !in 1..MAX_DIMENSION) return null
        BitmapFactory.decodeByteArray(bytes,0,bytes.size,
            BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 })
    }.getOrNull()
}
