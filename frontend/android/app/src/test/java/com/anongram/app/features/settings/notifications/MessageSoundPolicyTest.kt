package com.anongram.app.features.settings.notifications

import com.anongram.app.features.settings.notifications.data.MessageSoundGlobalSettings
import com.anongram.app.features.settings.notifications.data.MessageSoundOverride
import com.anongram.app.features.settings.notifications.sound.MessageSoundPolicy
import org.junit.Assert.*
import org.junit.Test

class MessageSoundPolicyTest {
    @Test fun separateDefaultsAndChatOverrides() {
        val config=MessageSoundGlobalSettings(sendEnabled=false,receiveEnabled=true,sendVolume=35,receiveVolume=80)
        assertEquals(0f,MessageSoundPolicy.volume(config,MessageSoundOverride.INHERIT,true,false,true),0.001f)
        assertEquals(.8f,MessageSoundPolicy.volume(config,MessageSoundOverride.INHERIT,false,false,true),0.001f)
        assertEquals(.35f,MessageSoundPolicy.volume(config,MessageSoundOverride.SOUND,true,false,true),0.001f)
        assertEquals(0f,MessageSoundPolicy.volume(config,MessageSoundOverride.SILENT,false,false,true),0.001f)
    }
    @Test fun androidAndChatMuteAlwaysWin() {
        val config=MessageSoundGlobalSettings()
        assertEquals(0f,MessageSoundPolicy.volume(config,MessageSoundOverride.SOUND,true,true,true),0.001f)
        assertEquals(0f,MessageSoundPolicy.volume(config,MessageSoundOverride.SOUND,false,false,false),0.001f)
        assertEquals(0f,MessageSoundPolicy.volume(config.copy(receiveVolume=0),MessageSoundOverride.SOUND,false,false,true),0.001f)
    }
    @Test fun foreverAndTimedMute() {
        assertTrue(MessageSoundPolicy.isMuted(0L,1000L))
        assertTrue(MessageSoundPolicy.isMuted(1001L,1000L))
        assertTrue(MessageSoundPolicy.isMuted(Long.MAX_VALUE,1000L))
        assertFalse(MessageSoundPolicy.isMuted(1000L,1000L))
        assertFalse(MessageSoundPolicy.isMuted(null,1000L))
    }
}
