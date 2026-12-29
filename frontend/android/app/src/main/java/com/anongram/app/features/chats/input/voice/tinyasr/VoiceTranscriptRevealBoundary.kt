package com.anongram.app.features.chats.input.voice.tinyasr

/** Only the color visibility changes; the full decoder string is laid out.
 * Surrogate pairs must never straddle the visible/transparent spans. */
internal fun voiceTranscriptRevealBoundary(text:String,visible:String,animate:Boolean):Int {
    if(!animate)return text.length
    var boundary=visible.commonPrefixWith(text).length
    if(boundary>0 && boundary<text.length && Character.isLowSurrogate(text[boundary])) boundary--
    return boundary
}
