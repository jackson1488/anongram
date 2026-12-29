package com.anongram.app.features.chats.input.voice.tinyasr

import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceTranscriptRevealBoundaryTest {
    @Test fun decoderCorrectionOnlyRevealsMatchingPrefix() {
        assertEquals(6,voiceTranscriptRevealBoundary("hello there","hello world",true))
        assertEquals(11,voiceTranscriptRevealBoundary("hello there","hello world",false))
    }
    @Test fun neverSplitsEmojiAcrossColorSpans() {
        val text="a😀b"
        assertEquals(1,voiceTranscriptRevealBoundary(text,text.substring(0,2),true))
        assertEquals(3,voiceTranscriptRevealBoundary(text,"a😀",true))
    }
}
