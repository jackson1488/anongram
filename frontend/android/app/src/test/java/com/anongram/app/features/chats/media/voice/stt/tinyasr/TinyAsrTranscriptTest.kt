package com.anongram.app.features.chats.media.voice.stt.tinyasr

import org.junit.Assert.assertEquals
import org.junit.Test

class TinyAsrTranscriptTest {
    private fun word(text: String, start: Double, join: Boolean = false) =
        TinyWord(text, start, start + 0.5, join)

    @Test fun partialIsReplacedAndCommittedWithoutDoubling() {
        val acc = TinyTranscriptAccumulator()
        val one = word("Привет,", 0.0)
        val two = word("мир!", 0.6)
        acc.apply(TinyEvent.Partial(listOf(one, two)))
        assertEquals("Привет, мир!", acc.text)
        acc.apply(TinyEvent.Commit(listOf(one)))
        assertEquals("Привет,", acc.confirmedText)
        assertEquals("мир!", acc.partialText)
        acc.apply(TinyEvent.Commit(listOf(one, two)))
        assertEquals("Привет, мир!", acc.text)
    }

    @Test fun repeatedWordsWithDifferentTimestampsAreNotDropped() {
        val acc = TinyTranscriptAccumulator()
        acc.apply(TinyEvent.Commit(listOf(word("да", 0.0), word("да", 0.8))))
        assertEquals("да да", acc.text)
    }

    @Test fun finalReplacementDoesNotEraseEarlierPausedSegment() {
        val acc = TinyTranscriptAccumulator("Первый сегмент.")
        acc.apply(TinyEvent.Commit(listOf(word("Второй", 0.0))))
        acc.apply(TinyEvent.Partial(listOf(word("сегмент", 0.8))))
        acc.apply(TinyEvent.Replace(listOf(word("Второй", 0.0), word("сегмент.", 0.8))))
        assertEquals("Первый сегмент. Второй сегмент.", acc.text)
        assertEquals("", acc.partialText)
    }

    @Test fun rendersParagraphJoinAndNativePunctuation() {
        val words = listOf(word("Hello", 0.0), word(",", 0.5, true),
            word("world!", 1.0), word("\n\n", 1.6, true), word("Next.", 2.0, true))
        assertEquals("Hello, world!\n\nNext.", renderTinyWords(words))
    }

    @Test fun resumedManualDraftPreservesWhitespaceExactly() {
        val prefix = "  Ручной текст  \n"
        val acc = TinyTranscriptAccumulator(prefix)
        assertEquals(prefix, acc.text)
        acc.apply(TinyEvent.Commit(listOf(word("Продолжение.", 0.0))))
        assertEquals(prefix + "Продолжение.", acc.text)
    }

    @Test fun disabledPunctuationDoesNotChangeManualPrefix() {
        val acc = TinyTranscriptAccumulator("Ручной!", punctuation = false)
        acc.apply(TinyEvent.Commit(listOf(word("да,", 0.0), word("нет!", 0.8))))
        assertEquals("Ручной! да нет", acc.text)
    }

    @Test fun parsesActualNativeEventsAndReplacement() {
        val acc = TinyTranscriptAccumulator()
        val initial = """[
            {"type":"commit","words":[{"text":"Привет,","start":0.52,"end":0.9}]},
            {"type":"partial","open":[{"text":"как","start":0.95,"end":1.2}],
                "tail":[{"text":"дела?","start":1.25,"end":1.6}]},
            {"type":"eou","at":1.7,"p":0.93}
        ]""".trimIndent()
        TinyAsrTranscriptJson.events(initial).forEach(acc::apply)
        assertEquals("Привет,", acc.confirmedText)
        assertEquals("как дела?", acc.partialText)
        val finalJson = """[{"type":"replace","words":[
            {"text":"Привет!","start":0.52,"end":0.9},
            {"text":"Как","start":0.95,"end":1.2},
            {"text":"дела?","start":1.25,"end":1.6}
        ]}]""".trimIndent()
        TinyAsrTranscriptJson.events(finalJson).forEach(acc::apply)
        assertEquals("Привет! Как дела?", acc.text)
        assertEquals("", acc.partialText)
    }

    @Test fun parsesNativeFileWordsAndExplicitJoinFlag() {
        val output = """[
            {"text":"Hello","start":0.1,"end":0.5},
            {"text":"!","start":0.5,"end":0.55,"join":true},
            {"text":"world","start":0.71,"end":1.1}
        ]"""
        assertEquals("Hello! world", renderTinyWords(TinyAsrTranscriptJson.words(output)))
        assertEquals(emptyList<TinyWord>(), TinyAsrTranscriptJson.words("[]"))
    }

    @Test fun emptyPartialClearsProvisionalWords() {
        val acc = TinyTranscriptAccumulator()
        acc.apply(TinyEvent.Partial(listOf(word("test", 0.0))))
        acc.apply(TinyEvent.Partial(emptyList()))
        assertEquals("", acc.text)
    }
}
