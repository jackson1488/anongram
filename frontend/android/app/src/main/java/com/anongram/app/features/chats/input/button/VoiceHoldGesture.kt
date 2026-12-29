package com.anongram.app.features.chats.input.button

import kotlin.math.abs

internal enum class VoiceHoldDecision { NONE, LOCK, CANCEL, SEND }

/** Motion is 1:1 and clipped to the distance between the microphone and emoji slots. */
internal fun boundedCancelOffset(dx: Float, dy: Float, travel:Float): Float =
    if(dx<0f && -dx>=abs(dy)) dx.coerceIn(-travel.coerceAtLeast(0f),0f) else 0f

internal fun cancelSwipeProgress(dx: Float, dy: Float, travel:Float=96f): Float =
    ((-boundedCancelOffset(dx,dy,travel)-8f)/(travel-8f).coerceAtLeast(1f)).coerceIn(0f,1f)

internal fun voiceHoldDecision(dx: Float, dy: Float, released: Boolean,
    travel:Float=96f, velocityX:Float=0f): VoiceHoldDecision {
    val horizontal=dx<0f && -dx>=abs(dy)
    val distance=travel.coerceAtLeast(48f)
    // A deliberate fling still cancels; a slow swipe can reach the emoji slot.
    if(horizontal && (-dx>=distance ||
        (released && (-dx>=distance*.65f || (-dx>=58f && velocityX<=-900f)))))
        return VoiceHoldDecision.CANCEL
    if(!released && dy <= -75f && -dy > abs(dx)) return VoiceHoldDecision.LOCK
    return if(released) VoiceHoldDecision.SEND else VoiceHoldDecision.NONE
}
