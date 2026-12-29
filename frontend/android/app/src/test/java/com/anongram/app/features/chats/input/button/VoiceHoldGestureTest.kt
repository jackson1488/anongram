package com.anongram.app.features.chats.input.button

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceHoldGestureTest {
    @Test fun ordinaryHoldShowsNoTrashAndReleaseSends() {
        assertEquals(0f,cancelSwipeProgress(0f,0f))
        assertEquals(VoiceHoldDecision.NONE,voiceHoldDecision(0f,0f,false))
        assertEquals(VoiceHoldDecision.SEND,voiceHoldDecision(0f,0f,true))
    }
    @Test fun shortLeftSwipeRevealsTrashAndReleaseCancels() {
        assertTrue(cancelSwipeProgress(-24f,1f)>0f)
        assertEquals(VoiceHoldDecision.NONE,voiceHoldDecision(-50f,1f,false))
        assertEquals(VoiceHoldDecision.CANCEL,voiceHoldDecision(-65f,1f,true))
        assertEquals(VoiceHoldDecision.CANCEL,voiceHoldDecision(-97f,1f,false))
    }
    @Test fun thumbFollowsFingerWithinComposerAndFastSwipeStillCancels() {
        assertEquals(-100f,boundedCancelOffset(-100f,0f,300f),0.001f)
        assertEquals(-300f,boundedCancelOffset(-400f,0f,300f),0.001f)
        assertEquals(VoiceHoldDecision.NONE,voiceHoldDecision(-100f,0f,false,300f))
        assertEquals(VoiceHoldDecision.CANCEL,voiceHoldDecision(-300f,0f,false,300f))
        assertEquals(VoiceHoldDecision.CANCEL,voiceHoldDecision(-70f,0f,true,300f,-1100f))
    }
    @Test fun verticalSwipeLocksWithoutTrash() {
        assertEquals(0f,cancelSwipeProgress(-10f,-80f))
        assertEquals(VoiceHoldDecision.LOCK,voiceHoldDecision(-10f,-80f,false))
    }
}
