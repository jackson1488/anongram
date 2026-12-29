package com.anongram.app.features.settings.modules.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TinyAsrDefaultsTest {
    @Test fun liveAndAutomaticLanguageAreDefault() {
        assertTrue(TinyAsrSettings().liveEnabled)
        assertTrue(TinyAsrSettings().autoLanguage)
        assertTrue(TinyAsrSettings().punctuation)
    }
    @Test fun recordedVoiceDefaultsToTinyWhileExplicitChoicesRemain() {
        assertEquals(VoiceSttEngine.TINY_ASR,VoiceSttEngine.fromId(null))
        assertEquals(VoiceSttEngine.WHISPER,VoiceSttEngine.fromId("whisper"))
        assertEquals(VoiceSttEngine.VOSK,VoiceSttEngine.fromId("vosk"))
    }
}
