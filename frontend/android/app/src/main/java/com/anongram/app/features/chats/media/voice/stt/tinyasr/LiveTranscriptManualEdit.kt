package com.anongram.app.features.chats.media.voice.stt.tinyasr

private val wordPattern=Regex("\\S+")

internal data class LiveTranscriptManualEdit(val prefix:String,val consumedWords:Int) {
    fun apply(raw:LiveTranscriptionState):LiveTranscriptionState {
        val confirmedCount=countWords(raw.confirmedText)
        val confirmedTail=afterWords(raw.confirmedText,consumedWords)
        val partialTail=afterWords(raw.partialText,(consumedWords-confirmedCount).coerceAtLeast(0))
        return raw.copy(confirmedText=joinTranscript(prefix,confirmedTail),partialText=partialTail)
    }
    companion object {
        fun capture(edited:String,previous:String,visible:String,raw:LiveTranscriptionState):LiveTranscriptManualEdit {
            // Retain decoder words published between the UI frame and the edit.
            val late=if(visible.startsWith(previous)) visible.substring(previous.length).trim() else ""
            return LiveTranscriptManualEdit(joinTranscript(edited,late),countWords(raw.text))
        }
    }
}
internal fun countWords(value:String):Int=wordPattern.findAll(value).count()
private fun afterWords(value:String,count:Int):String {
    if(count<=0)return value
    val start=wordPattern.findAll(value).drop(count).firstOrNull()?.range?.first ?: return ""
    return value.substring(start)
}
