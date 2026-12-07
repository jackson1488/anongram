package com.anongram.app.features.transfer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncEnvelopeDeduplicatorTest {

    @Test
    fun `accepts out-of-order unseen serverSeq and rejects exact duplicates`() {
        val dedup = SyncEnvelopeDeduplicator(initialSeq = 10L)

        // Out-of-order unseen envelopes MUST NOT be dropped (zero-loss guarantee)
        assertTrue(dedup.shouldApply(serverSeq = 5L, clientMsgId = "m5"))
        assertFalse(dedup.shouldApply(serverSeq = 5L, clientMsgId = "m5"))
        assertTrue(dedup.shouldApply(serverSeq = 11L, clientMsgId = "m11"))
        assertEquals(11L, dedup.lastAppliedSeq)

        assertFalse(dedup.shouldApply(serverSeq = 11L, clientMsgId = "m11"))
        assertFalse(dedup.shouldApply(serverSeq = 12L, clientMsgId = "m11"))

        assertTrue(dedup.shouldApply(serverSeq = 15L, clientMsgId = "m15"))
        assertEquals(15L, dedup.lastAppliedSeq)
        // Lower unseen seq arriving after 15 must still be applied!
        assertTrue(dedup.shouldApply(serverSeq = 13L, clientMsgId = "m13"))
        assertFalse(dedup.shouldApply(serverSeq = 13L, clientMsgId = "m13"))
    }

    @Test
    fun `deduplicates by clientMsgId when serverSeq is absent`() {
        val dedup = SyncEnvelopeDeduplicator(initialSeq = 0L, maxRecentIds = 2)

        assertTrue(dedup.shouldApply(serverSeq = 0L, clientMsgId = "id-1"))
        assertFalse(dedup.shouldApply(serverSeq = 0L, clientMsgId = "id-1"))
        assertTrue(dedup.shouldApply(serverSeq = 0L, clientMsgId = "id-2"))
        assertTrue(dedup.shouldApply(serverSeq = 0L, clientMsgId = "id-3"))
        // id-1 was evicted when maxRecentIds=2
        assertTrue(dedup.shouldApply(serverSeq = 0L, clientMsgId = "id-1"))
    }
}
