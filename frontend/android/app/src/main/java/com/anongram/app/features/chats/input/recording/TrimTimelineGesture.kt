package com.anongram.app.features.chats.input.recording

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import kotlin.math.abs

internal enum class TrimTarget { START, END, SEEK }

internal fun selectTrimTarget(x: Float, start: Float, end: Float, touchRadius: Float): TrimTarget {
    val left = abs(x-start)
    val right = abs(x-end)
    return when {
        minOf(left,right)>touchRadius -> TrimTarget.SEEK
        left<=right -> TrimTarget.START
        else -> TrimTarget.END
    }
}

/** Coordinates remain attached to the stationary timeline, not moving handles.
 * Wider invisible targets make even 7dp handles comfortable to grab. */
internal fun Modifier.trimTimelineGesture(
    start: Float, end: Float, enabled: Boolean = true, handleWidthDp: Int = 7,
    onStart: (Float)->Unit, onEnd:(Float)->Unit,onSeek:(Float)->Unit
): Modifier = composed {
    val latestStart by rememberUpdatedState(start)
    val latestEnd by rememberUpdatedState(end)
    val updateStart by rememberUpdatedState(onStart)
    val updateEnd by rememberUpdatedState(onEnd)
    val seek by rememberUpdatedState(onSeek)
    pointerInput(enabled,handleWidthDp) {
        if(!enabled) return@pointerInput
        awaitEachGesture {
            val down = awaitFirstDown()
            val handle = handleWidthDp.dp.toPx()
            val usable = (size.width-2*handle).coerceAtLeast(1f)
            val originalStart=latestStart
            val originalEnd=latestEnd
            val startX=handle/2f+originalStart*usable
            val endX=handle*1.5f+originalEnd*usable
            val target=selectTrimTarget(down.position.x,startX,endX,18.dp.toPx())
            down.consume()
            while(true) {
                val event=awaitPointerEvent()
                val change=event.changes.firstOrNull { it.id==down.id } ?: break
                val delta=(change.position.x-down.position.x)/usable
                when(target) {
                    TrimTarget.START -> updateStart((originalStart+delta).coerceIn(0f,(latestEnd-0.08f).coerceAtLeast(0f)))
                    TrimTarget.END -> updateEnd((originalEnd+delta).coerceIn((latestStart+0.08f).coerceAtMost(1f),1f))
                    TrimTarget.SEEK -> seek(((change.position.x-handle)/usable).coerceIn(latestStart,latestEnd))
                }
                change.consume()
                if(!change.pressed) break
            }
        }
    }
}
