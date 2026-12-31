package com.anongram.app.features.settings.notifications

import com.anongram.app.core.i18n.AppLanguage
import com.anongram.app.features.chats.messages.domain.ChatMessage
import com.anongram.app.features.chats.messages.domain.FileKind
import com.anongram.app.features.chats.messages.domain.MessageAttachment
import com.anongram.app.features.chats.messages.domain.MessageDirection
import com.anongram.app.features.chats.messages.domain.MessageStatus
import com.anongram.app.features.push.messages.ChatNotificationContent
import com.anongram.app.features.settings.notifications.i18n.NotificationsI18n
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatNotificationContentTest {
    private val en = NotificationsI18n.forLanguage(AppLanguage.EN)
    private val ru = NotificationsI18n.forLanguage(AppLanguage.RU)

    @Test
    fun photoCaptionReplacesLabelOnlyWhenPictureIsAvailable() {
        val photo = message(MessageAttachment.Photo("IMG", 0), "Sunset")
        assertEquals("Photo\nSunset", ChatNotificationContent.text(photo, en))
        assertEquals("Sunset", ChatNotificationContent.text(photo, en, hasPicture = true))
    }

    @Test
    fun photoAlbumKeepsItsCountWhenShowingAPicture() {
        val photos = List(3) { MessageAttachment.AlbumMediaItem("photo-$it") }
        val album = message(MessageAttachment.MediaAlbum(photos), "Trip")
        assertEquals("Photo album · 3 photos\nTrip", ChatNotificationContent.text(album, en, hasPicture = true))
        assertEquals("Фотоальбом · 3 фото\nTrip", ChatNotificationContent.text(album, ru, hasPicture = true))
    }

    @Test
    fun fileGroupsHaveLocalizedCounts() {
        val file = MessageAttachment.File("document.pdf", "12 KB", FileKind.PDF)
        assertEquals("3 файла", ChatNotificationContent.text(message(MessageAttachment.FileGroup(List(3) { file })), ru))
        assertEquals("12 файлов", ChatNotificationContent.text(message(MessageAttachment.FileGroup(List(12) { file })), ru))
        assertEquals("3 files", ChatNotificationContent.text(message(MessageAttachment.FileGroup(List(3) { file })), en))
    }

    @Test
    fun groupReplyShowsOnlyTheActualDeliveryStatus() {
        val reply = ChatMessage("reply", MessageDirection.OUTGOING, "Hi", 1L, MessageStatus.SENDING)
        assertEquals("Hi", ChatNotificationContent.line(reply, en, group = true, hasPicture = false))
        assertEquals("Hi  ✓", ChatNotificationContent.line(reply.copy(status = MessageStatus.SENT), en, group = true, hasPicture = false))
        assertEquals("Hi  ✓✓", ChatNotificationContent.line(reply.copy(status = MessageStatus.READ), en, group = true, hasPicture = false))
    }

    private fun message(attachment: MessageAttachment, text: String = "") =
        ChatMessage(id = "test", direction = MessageDirection.INCOMING, text = text, epochMs = 1L, attachment = attachment)
}
