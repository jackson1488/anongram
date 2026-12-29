package com.anongram.app.features.chats.input.recording

import org.junit.Assert.assertEquals
import org.junit.Test

class TrimTimelineGestureTest {
    @Test fun widenedHandlesOwnEitherDirection() {
        assertEquals(TrimTarget.START,selectTrimTarget(19f,10f,190f,18f))
        assertEquals(TrimTarget.END,selectTrimTarget(177f,10f,190f,18f))
        assertEquals(TrimTarget.SEEK,selectTrimTarget(80f,10f,190f,18f))
    }
    @Test fun overlappingHitTargetsChooseNearest() {
        assertEquals(TrimTarget.START,selectTrimTarget(49f,45f,61f,18f))
        assertEquals(TrimTarget.END,selectTrimTarget(55f,45f,61f,18f))
    }
}
