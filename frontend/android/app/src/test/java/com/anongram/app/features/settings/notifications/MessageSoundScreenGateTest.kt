package com.anongram.app.features.settings.notifications

import com.anongram.app.features.settings.notifications.sound.MessageSoundScreenGate
import org.junit.Assert.*
import org.junit.Test

class MessageSoundScreenGateTest {
    @Test fun onlyOpenConversationCanPlay() {
        val gate=MessageSoundScreenGate()
        val owner=Any()
        assertNull(gate.capture("chat"))
        gate.update(owner,"chat")
        val visit=gate.capture("chat")!!
        assertNull(gate.capture("other"))
        assertTrue(gate.stillVisible("chat",visit))
        gate.update(owner,null)
        assertFalse(gate.stillVisible("chat",visit))
        assertNull(gate.capture("chat"))
    }
    @Test fun returningFromProfileCannotReplayOldQueuedClick() {
        val gate=MessageSoundScreenGate()
        val owner=Any()
        gate.update(owner,"chat")
        val visit=gate.capture("chat")!!
        gate.update(owner,null)
        gate.update(owner,"chat")
        assertFalse(gate.stillVisible("chat",visit))
        assertTrue(gate.stillVisible("chat",gate.capture("chat")!!))
    }
    @Test fun nestedHiddenProfileDoesNotBecomeVisible() {
        val gate=MessageSoundScreenGate()
        val owner=Any();val profile=Any()
        gate.update(owner,"chat")
        gate.update(owner,null)
        gate.update(profile,null)
        assertNull(gate.capture("chat"))
        assertNull(gate.capture("peer"))
        gate.update(profile,"peer")
        assertNotNull(gate.capture("peer"))
        assertNull(gate.capture("chat"))
    }
}
