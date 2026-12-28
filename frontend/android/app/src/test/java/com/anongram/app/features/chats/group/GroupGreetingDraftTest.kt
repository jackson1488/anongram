package com.anongram.app.features.chats.group

import com.anongram.app.features.chats.group.settings.greetingDraft
import com.anongram.app.features.chats.group.settings.asDraftMessage
import org.junit.Assert.*
import org.junit.Test

class GroupGreetingDraftTest {
    @Test fun acceptsOneTextOrPhotoGreeting() {
        assertNull(greetingDraft("   ", ""))
        assertEquals("Hello", greetingDraft("  Hello  ", "")?.text)
        assertNotNull(greetingDraft("", "img|image"))
    }
    @Test fun boundsUnicodeTextAndRejectsLocalPaths() {
        assertNotNull(greetingDraft("🙂".repeat(1500), ""))
        assertNull(greetingDraft("🙂".repeat(1501), ""))
        assertNull(greetingDraft("Hello", "content://local/photo"))
        assertNull(greetingDraft("Hello", "img|" + "a".repeat(120000)))
    }
    @Test fun forwardProjectionHasNoAuthorOrServiceMetadata() {
        val msg = greetingDraft("Hello", "")!!.asDraftMessage()
        assertNull(msg.forwardedFrom)
        assertNull(msg.senderId)
        assertNull(msg.senderName)
        assertNull(msg.senderAvatarUri)
        assertNull(msg.serviceAction)
        assertFalse(msg.isSystemEvent)
    }
}
