package com.anongram.app.features.chats.messages.state

internal fun mergeVoiceTranscriptIntoComposer(existing:String, transcript:String):String {
    if(transcript.isBlank()) return existing
    if(existing.isBlank()) return transcript
    return existing + (if(existing.last().isWhitespace()) "" else "\n") + transcript
}

internal fun shouldShowVoiceTranscriptPanel(
    searching:Boolean, lockedVoice:Boolean, liveEnabled:Boolean,
    pausedDraft:Boolean, transcript:String, editorActive:Boolean
):Boolean = !searching && ((lockedVoice && liveEnabled) ||
    (pausedDraft && (transcript.isNotBlank() || editorActive)))
