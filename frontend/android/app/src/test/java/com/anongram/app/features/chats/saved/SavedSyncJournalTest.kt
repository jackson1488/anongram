package com.anongram.app.features.chats.saved

import com.anongram.app.features.chats.saved.data.SavedSyncEvent
import org.junit.Assert.*
import org.junit.Test

class SavedSyncJournalTest {
    @Test fun tenDevicesRequireNineDistinctReceiptsAndIgnoreAnOlderRevision() {
        val revision = SavedSyncEvent("message:id","12|new")
        val previous = SavedSyncEvent("message:id","11|old")
        val pending = (1..9).associateWith { revision }.toMutableMap()
        fun receipt(device: Int, event: SavedSyncEvent) {
            val expected = pending[device] ?: return
            if (SavedSyncEvent.acceptsReceipt(expected,event)) pending.remove(device)
        }
        receipt(1,previous)
        assertEquals(9,pending.size)
        receipt(1,revision)
        receipt(1,revision)
        assertEquals(8,pending.size)
        (2..8).forEach { receipt(it,revision) }
        assertEquals(setOf(9),pending.keys)
        receipt(9,revision)
        assertTrue(pending.isEmpty())
    }

    @Test fun deletionAndNewerEditsAreDistinctOperations() {
        val deletion = SavedSyncEvent("message:id","deleted")
        assertFalse(SavedSyncEvent.acceptsReceipt(deletion,SavedSyncEvent("message:id","12|edit")))
        assertFalse(SavedSyncEvent.acceptsReceipt(deletion,SavedSyncEvent("message:other","deleted")))
        assertTrue(SavedSyncEvent.isAtLeast(12L to "b",12L to "a"))
        assertFalse(SavedSyncEvent.isAtLeast(12L to "a",12L to "b"))
        assertTrue(SavedSyncEvent.isAtLeast(13L to "a",12L to "z"))
    }

    @Test fun retriesHaveBoundedBackoffNotAnEvictionLimit() {
        assertEquals(30_000L,SavedSyncEvent.retryDelay(1))
        assertEquals(60_000L,SavedSyncEvent.retryDelay(2))
        assertTrue(SavedSyncEvent.retryDelay(500) <= 6 * 60 * 60 * 1000L)
        assertTrue(SavedSyncEvent.retryDelay(500) >= SavedSyncEvent.retryDelay(2))
    }
}
