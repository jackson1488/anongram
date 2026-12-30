package com.anongram.app.features.push.messages

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.SweepGradient
import androidx.compose.ui.graphics.toArgb
import com.anongram.app.core.theme.AnonGramScheme
import com.anongram.app.core.theme.notificationRainbowColors
import android.util.Base64
import com.anongram.app.features.chats.media.data.MediaVaultManager
import com.anongram.app.features.chats.media.player.AudioMetadataHelper
import com.anongram.app.features.chats.messages.domain.FileKind
import com.anongram.app.features.chats.messages.domain.MessageAttachment
import com.anongram.app.features.profile.avatar.ProfileAvatar
import com.anongram.app.features.profile.avatar.ProfileAvatarStore
import com.anongram.app.features.transfer.EphemeralMediaDescriptor

internal object ChatNotificationImages {
    fun avatar(title: String, spec: String?, theme: AnonGramScheme): Bitmap {
        val avatar = profilePhoto(spec) ?: AudioMetadataHelper.generateAvatarBitmap(title)
        val result = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        val rainbowRing = theme.isRainbow || theme.isRainbowLive
        val radius = if (rainbowRing) 43f else 48f
        if (rainbowRing) {
            val colors = notificationRainbowColors(theme.isDark).map { it.toArgb() }
            val rainbow = SweepGradient(48f, 48f, (colors + colors.first()).toIntArray(), null)
            canvas.drawCircle(48f, 48f, 48f, Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = rainbow })
        }
        val scale = (radius * 2) / minOf(avatar.width, avatar.height)
        val center = BitmapShader(avatar, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        center.setLocalMatrix(Matrix().apply {
            setScale(scale, scale)
            postTranslate(48f - avatar.width * scale / 2, 48f - avatar.height * scale / 2)
        })
        canvas.drawCircle(48f, 48f, radius, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { shader = center })
        return result
    }

    fun profilePhoto(spec: String?): Bitmap? {
        val avatar = spec?.takeIf { it.length <= 768_000 }?.let(ProfileAvatarStore::parseContactAvatarSpec)
        return (avatar as? ProfileAvatar.Photo)?.let { avatarBitmap(it.uriString) }
    }

    private fun avatarBitmap(uri: String): Bitmap? = runCatching {
        val bytes = uri.takeIf { it.startsWith("img|") }
            ?.let { Base64.decode(it.removePrefix("img|"), Base64.DEFAULT) }
        val fileId = MediaVaultManager.extractFileId(uri)
        fun decode(options: BitmapFactory.Options): Bitmap? = if (bytes != null) {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        } else {
            fileId?.let { MediaVaultManager.openDecryptedStream(it) }
                ?.use { BitmapFactory.decodeStream(it, null, options) }
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        decode(bounds)
        if (bounds.outWidth !in 1..4096 || bounds.outHeight !in 1..4096) return@runCatching null
        val options = BitmapFactory.Options().apply { inSampleSize = 1 }
        while (maxOf(bounds.outWidth, bounds.outHeight) / options.inSampleSize > 192) {
            options.inSampleSize *= 2
        }
        decode(options)
    }.getOrNull()

    fun picture(attachment: MessageAttachment?, media: List<EphemeralMediaDescriptor>): Bitmap? {
        val uri = when (attachment) {
            is MessageAttachment.Photo -> attachment.uri.takeUnless { attachment.isVideo || attachment.hasSpoiler }
            is MessageAttachment.MediaAlbum -> attachment.items.firstOrNull {
                !attachment.hasSpoiler && !it.isVideo && !it.hasSpoiler
            }?.uri
            is MessageAttachment.FileGroup -> attachment.items.firstOrNull { it.kind == FileKind.IMAGE }?.uri
            is MessageAttachment.File -> attachment.uri.takeIf { attachment.kind == FileKind.IMAGE || attachment.name.endsWith(".gif", true) }
            else -> null
        }
        val fileId = MediaVaultManager.extractFileId(uri) ?: return null
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            MediaVaultManager.openDecryptedStream(fileId)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth > 0 && bounds.outHeight > 0) {
                val options = BitmapFactory.Options()
                while (maxOf(bounds.outWidth, bounds.outHeight) / options.inSampleSize.coerceAtLeast(1) > 640) {
                    options.inSampleSize = options.inSampleSize.coerceAtLeast(1) * 2
                }
                return@runCatching MediaVaultManager.openDecryptedStream(fileId)
                    ?.use { BitmapFactory.decodeStream(it, null, options) }
            }
            val thumbnail = media.firstOrNull { it.fileId == fileId }?.thumbB64
                ?.takeIf { it.isNotBlank() && it.length <= 16_384 } ?: return@runCatching null
            val bytes = Base64.decode(thumbnail, Base64.DEFAULT)
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            if (options.outWidth !in 1..640 || options.outHeight !in 1..640) return@runCatching null
            options.inJustDecodeBounds = false
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        }.getOrNull()
    }
}
