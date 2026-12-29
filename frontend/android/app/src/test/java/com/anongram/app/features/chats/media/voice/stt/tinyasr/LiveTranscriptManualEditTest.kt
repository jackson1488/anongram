package com.anongram.app.features.chats.media.voice.stt.tinyasr

import org.junit.Assert.assertEquals
import org.junit.Test

class LiveTranscriptManualEditTest {
    @Test fun correctedWordsAreNotOverwrittenWhenDecoderCommits() {
        val initial=LiveTranscriptionState(confirmedText="привет",partialText="мир")
        val edit=LiveTranscriptManualEdit.capture("Здравствуйте, мир!","привет мир","привет мир",initial)
        val later=LiveTranscriptionState(confirmedText="привет мир",partialText="как дела")
        assertEquals("Здравствуйте, мир! как дела",edit.apply(later).text)
        assertEquals("Здравствуйте, мир! как дела",edit.apply(later.copy(confirmedText="привет мир как дела",partialText="")).text)
    }
    @Test fun typingBeforeAnySpeechKeepsManualPrefix() {
        val edit=LiveTranscriptManualEdit.capture("Заметка:", "", "", LiveTranscriptionState())
        assertEquals("Заметка: проверка",edit.apply(LiveTranscriptionState(partialText="проверка")).text)
    }
    @Test fun lateDecoderWordsAndRepeatedEditingArePreserved() {
        val raw=LiveTranscriptionState(confirmedText="hello world now")
        val edit=LiveTranscriptManualEdit.capture("hello Earth","hello world","hello world now",raw)
        assertEquals("hello Earth now",edit.apply(raw).text)
        val next=raw.copy(partialText="today")
        assertEquals("hello Earth now today",edit.apply(next).text)
        val repeated=LiveTranscriptManualEdit.capture("Hi Earth now today",edit.apply(next).text,edit.apply(next).text,next)
        assertEquals("Hi Earth now today again",repeated.apply(next.copy(partialText="today again")).text)
    }
}
