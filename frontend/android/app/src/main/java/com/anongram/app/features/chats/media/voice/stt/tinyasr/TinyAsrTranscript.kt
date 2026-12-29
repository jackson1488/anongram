package com.anongram.app.features.chats.media.voice.stt.tinyasr

import org.json.JSONArray
import org.json.JSONObject

/** Native ASR timestamps distinguish repeated words from duplicate delivery. */
internal data class TinyWord(val text: String, val start: Double, val end: Double, val join: Boolean = false)

internal sealed interface TinyEvent {
    data class Commit(val words: List<TinyWord>) : TinyEvent
    data class Replace(val words: List<TinyWord>) : TinyEvent
    data class Partial(val words: List<TinyWord>) : TinyEvent
}

internal object TinyAsrTranscriptJson {
    fun words(json: String): List<TinyWord> = words(JSONArray(json))
    fun events(json: String): List<TinyEvent> {
        val array = JSONArray(json)
        return buildList {
            for (i in 0 until array.length()) {
                val item = array.getJSONObject(i)
                when (item.optString("type")) {
                    "commit" -> add(TinyEvent.Commit(words(item.optJSONArray("words"))))
                    "replace" -> add(TinyEvent.Replace(words(item.optJSONArray("words"))))
                    "partial" -> add(TinyEvent.Partial(
                        words(item.optJSONArray("open")) + words(item.optJSONArray("tail"))
                    ))
                }
            }
        }
    }

    private fun words(array: JSONArray?): List<TinyWord> {
        if (array == null) return emptyList()
        return buildList {
            for (i in 0 until array.length()) {
                val word: JSONObject = array.getJSONObject(i)
                val text = word.optString("text")
                if (text.isNotEmpty()) {
                    add(TinyWord(text, word.optDouble("start", -1.0), word.optDouble("end", -1.0),
                        word.optBoolean("join", false)))
                }
            }
        }
    }
}

internal fun joinTranscript(first: String, next: String): String =
    when {
        first.isEmpty() -> next
        next.isEmpty() -> first
        first.last().isWhitespace() || next.first().isWhitespace() -> first + next
        else -> first + " " + next
    }

internal fun renderTinyWords(words: List<TinyWord>): String = buildString {
    for (word in words) {
        if (isNotEmpty() && !word.join && !last().isWhitespace() && !word.text.first().isWhitespace()) append(' ')
        append(word.text)
    }
}.trim()

internal class TinyTranscriptAccumulator(private val prefix: String = "", private val punctuation: Boolean = true) {
    // Native ASR always predicts punctuation. Honor the user's switch while keeping lexical
    // apostrophes/hyphens (e.g. don't, экс-президент) and preserving the prior manual draft.
    private fun render(words: List<TinyWord>): String {
        val text = renderTinyWords(words)
        return if (punctuation) text else text.replace(Regex("[.,!?;:…。，！？、；：¿¡«»“”„]"), "")
            .replace(Regex(" +"), " ").trim()
    }
    private val committed = mutableListOf<TinyWord>()
    private val seen = mutableSetOf<TinyWord>()
    private var provisional = emptyList<TinyWord>()

    private fun alreadyCommitted(word: TinyWord): Boolean =
        word.start >= 0 && (word in seen ||
            (word.end >= 0 && word.end <= (committed.lastOrNull()?.end ?: -1.0)))

    fun apply(event: TinyEvent) {
        when (event) {
            is TinyEvent.Commit -> {
                for (word in event.words) {
                    if (word.start < 0 || seen.add(word)) committed.add(word)
                }
                provisional = provisional.filterNot(::alreadyCommitted)
            }
            is TinyEvent.Replace -> {
                committed.clear()
                committed.addAll(event.words)
                seen.clear()
                seen.addAll(event.words)
                provisional = emptyList()
            }
            is TinyEvent.Partial -> provisional = event.words.filterNot(::alreadyCommitted)
        }
    }

    fun finish() {
        if (provisional.isNotEmpty()) apply(TinyEvent.Commit(provisional))
        provisional = emptyList()
    }

    val confirmedText: String get() = joinTranscript(prefix, render(committed))
    val partialText: String get() = render(provisional)
    val text: String get() = joinTranscript(confirmedText, partialText)
}
