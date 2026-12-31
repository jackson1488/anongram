package com.anongram.app.features.push.messages

import com.anongram.app.features.chats.messages.domain.ChatMessage
import com.anongram.app.features.chats.messages.domain.FileKind
import com.anongram.app.features.chats.messages.domain.MessageAttachment
import com.anongram.app.features.chats.messages.domain.MessageDirection
import com.anongram.app.features.chats.messages.domain.MessageStatus
import com.anongram.app.features.settings.notifications.i18n.NotificationSettingsStrings

internal object ChatNotificationContent {
    fun line(message: ChatMessage, strings: NotificationSettingsStrings, group: Boolean, hasPicture: Boolean): String {
        val body = text(message, strings, hasPicture)
        if (!group || message.direction != MessageDirection.OUTGOING) return body
        return when (message.status) {
            MessageStatus.SENT -> "$body  ✓"
            MessageStatus.READ -> "$body  ✓✓"
            else -> body
        }
    }

    fun text(message: ChatMessage, strings: NotificationSettingsStrings, hasPicture: Boolean = false): String {
        val caption = message.text.take(2500)
        val label = when (val attachment = message.attachment) {
            null -> return caption
            is MessageAttachment.Photo -> {
                if (hasPicture && caption.isNotBlank()) return caption
                if (attachment.isVideo) strings.video else strings.photo
            }
            is MessageAttachment.MediaAlbum ->
                "${strings.photoAlbum} · ${strings.albumItems(attachment.items.size, attachment.items.none { it.isVideo })}"
            is MessageAttachment.File -> when {
                attachment.name.endsWith(".gif", true) -> strings.gif
                attachment.kind == FileKind.IMAGE -> strings.photo
                attachment.kind == FileKind.VIDEO -> strings.video
                else -> "${strings.file} · ${attachment.name.take(140)}"
            }
            is MessageAttachment.FileGroup -> strings.fileCount(attachment.items.size)
            is MessageAttachment.Music -> listOf(strings.music, attachment.title, attachment.artist)
                .filter { it.isNotBlank() }.joinToString(" · ")
            is MessageAttachment.MusicGroup -> "${strings.music} · ${strings.trackCount(attachment.items.size)}"
            is MessageAttachment.Voice -> "${strings.voiceMessage} · ${attachment.durationLabel}"
            is MessageAttachment.VideoCircle -> "${strings.videoCircle} · ${attachment.durationLabel}"
            is MessageAttachment.Contact -> "${strings.contact} · ${attachment.name.take(120)}"
            is MessageAttachment.Geo -> attachment.address.takeIf { it.isNotBlank() && it != caption }
                ?.let { "${strings.location} · ${it.take(140)}" } ?: strings.location
            is MessageAttachment.Sticker -> "${strings.sticker} ${attachment.symbol.take(24)}"
        }
        return if (caption.isBlank()) label else "$label\n$caption"
    }
}
