package com.anongram.app.features.chats.input.button

import kotlin.math.abs

internal enum class VoiceHoldDecision { NONE, LOCK, CANCEL, SEND }

/** Dp distances independent of screen width or the moving visual button. */
internal fun cancelSwipeProgress(dx: Float, dy: Float): Float =
    if (dx < 0f && -dx >= abs(dy)) ((-dx-8f)/88f).coerceIn(0f,1f) else 0f

internal fun voiceHoldDecision(dx: Float, dy: Float, released: Boolean): VoiceHoldDecision {
    if(dx < 0f && -dx >= abs(dy) && -dx >= (if(released) 58f else 96f))
        return VoiceHoldDecision.CANCEL
    if(!released && dy <= -75f && -dy > abs(dx)) return VoiceHoldDecision.LOCK
    return if(released) VoiceHoldDecision.SEND else VoiceHoldDecision.NONE
}
