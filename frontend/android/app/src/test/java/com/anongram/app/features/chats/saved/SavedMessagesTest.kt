package com.anongram.app.features.chats.saved

import com.anongram.app.features.chats.messages.domain.ChatMessage
import com.anongram.app.features.chats.messages.domain.MessageDirection
import com.anongram.app.features.chats.messages.domain.MessageAttachment
import com.anongram.app.features.chats.user_profile.model.UserProfileBuckets
import com.anongram.app.features.chats.user_profile.model.UserProfileAudioItem
import com.anongram.app.features.chats.user_profile.model.UserProfileTab
import com.anongram.app.features.chats.saved.domain.*
import com.anongram.app.features.transfer.TransferArchiveSerializer
import org.junit.Assert.*
import org.junit.Test

class SavedMessagesTest {
    private val origin = SavedOrigin("dm_example","source-1","Example","peer","Peer",false)

    @Test fun collectionsAreViewsAndDirectionsDoNotChangeTransport() {
        val note=ChatMessage("note",MessageDirection.OUTGOING,"note",1)
        val old=ChatMessage("fwd_legacy",MessageDirection.OUTGOING,"legacy",2)
        val foreign=ChatMessage("saved_a",MessageDirection.OUTGOING,"foreign",3,savedOrigin=origin)
        val own=ChatMessage("saved_b",MessageDirection.OUTGOING,"mine",4,savedOrigin=origin.copy(wasMine=true))
        val all=listOf(note,old,foreign,own)
        assertEquals(listOf(note),savedMessagesFor(all,SAVED_NOTES))
        assertEquals(listOf(foreign,own),savedMessagesFor(all,"source:dm_example"))
        assertEquals(listOf(old),savedMessagesFor(all,SAVED_UNKNOWN))
        assertEquals(3,savedCollections(all).size)
        assertTrue(foreign.savedDisplayIncoming())
        assertFalse(own.savedDisplayIncoming())
        assertEquals(MessageDirection.OUTGOING,foreign.direction)
    }

    @Test fun ownDeviceTransferPreservesPrivateOriginForTenIndependentReceivers() {
        val msg=ChatMessage("saved_a",MessageDirection.OUTGOING,"content",42,
            savedOrigin=origin,savedTags=setOf("work","important"),savedUpdatedAt=43,savedUpdateId="update-a")
        val bytes=TransferArchiveSerializer.serializeChatBatchPayload("0",true,listOf(msg))
        repeat(10) {
            val (chatId,last,restored)=TransferArchiveSerializer.deserializeChatBatchPayload(bytes)
            assertEquals("0",chatId);assertTrue(last);assertEquals(msg,restored.single())
        }
        val external=TransferArchiveSerializer.deserializeChatBatchPayload(
            TransferArchiveSerializer.serializeChatBatchPayload("dm_other",true,listOf(msg))).third.single()
        assertNull(external.savedOrigin)
        assertTrue(external.savedTags.isEmpty())
        assertEquals(0L,external.savedUpdatedAt)
        assertNull(msg.withoutSavedOrigin().savedOrigin)
    }

    @Test fun removingTheLastVoiceMessageRemovesItsTab() {
        val voice=ChatMessage("voice",MessageDirection.OUTGOING,"",1,
            attachment=MessageAttachment.Voice("0:03",listOf(1,2)))
        val note=ChatMessage("note",MessageDirection.OUTGOING,"note",2)
        assertEquals(listOf(SavedMediaTab.CHATS,SavedMediaTab.VOICE),availableSavedTabs(listOf(note,voice)))
        assertEquals(listOf(SavedMediaTab.CHATS),availableSavedTabs(listOf(note)))
        val item=UserProfileAudioItem(voice,"voice","0:03",null,true)
        assertEquals(listOf(UserProfileTab.VOICE),UserProfileBuckets(voice=listOf(item)).availableTabs())
        assertTrue(UserProfileBuckets().availableTabs().isEmpty())
    }

    @Test fun stickersDoNotCreateAGifTab() {
        val sticker=ChatMessage("sticker",MessageDirection.OUTGOING,"",1,
            attachment=MessageAttachment.Sticker("test",1))
        val gif=ChatMessage("gif",MessageDirection.OUTGOING,"",2,
            attachment=MessageAttachment.Photo("gif",1))
        assertEquals(listOf(SavedMediaTab.CHATS),availableSavedTabs(listOf(sticker)))
        assertTrue(SavedMediaTab.GIF in availableSavedTabs(listOf(gif)))
    }

    @Test fun concurrentRevisionOrderingIsDeterministic() {
        val msg=ChatMessage("saved",MessageDirection.OUTGOING,"v1",1,savedUpdatedAt=5,savedUpdateId="a")
        assertTrue(msg.copy(savedUpdateId="b").isNewerSavedRevisionThan(msg))
        assertFalse(msg.copy(savedUpdatedAt=4).isNewerSavedRevisionThan(msg))
        assertTrue(msg.copy(savedUpdatedAt=6).isNewerSavedRevisionThan(msg))
    }
}
