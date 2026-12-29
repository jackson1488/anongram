package com.anongram.app.features.chats.messages.state

import org.junit.Assert.*
import org.junit.Test

class VoiceCaptureDraftTextTest {
    @Test fun deletingAudioRetainsBothTextDrafts() {
        assertEquals("typed\nrecognized",mergeVoiceTranscriptIntoComposer("typed","recognized"))
        assertEquals("recognized",mergeVoiceTranscriptIntoComposer("","recognized"))
        assertEquals("typed",mergeVoiceTranscriptIntoComposer("typed","  "))
        assertEquals("typed\nrecognized",mergeVoiceTranscriptIntoComposer("typed\n","recognized"))
    }

    @Test fun emptyPausedCaptureIsAnOrdinaryVoiceDraft() {
        assertFalse(shouldShowVoiceTranscriptPanel(false,false,true,true,false,false))
        assertTrue(shouldShowVoiceTranscriptPanel(false,true,true,false,false,false))
        assertTrue(shouldShowVoiceTranscriptPanel(false,false,true,true,true,false))
        assertTrue(shouldShowVoiceTranscriptPanel(false,false,true,true,false,true))
        assertFalse(shouldShowVoiceTranscriptPanel(false,true,false,false,false,false))
        assertFalse(shouldShowVoiceTranscriptPanel(true,true,true,false,true,false))
    }
}
