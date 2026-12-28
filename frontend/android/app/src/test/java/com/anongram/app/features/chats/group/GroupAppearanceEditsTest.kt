package com.anongram.app.features.chats.group

import com.anongram.app.features.chats.group.domain.GroupAppearanceEdits
import com.anongram.app.features.chats.group.domain.GroupAppearanceUi
import org.junit.Assert.*
import org.junit.Test

class GroupAppearanceEditsTest {
    @Test fun previewDoesNotChangePersistedAppearanceAndPreservesOtherFields() {
        val current = GroupAppearanceUi(profileColorIndex = 1, emojiPackName = "existing",
            emojiStatus = "status", wallpaperId = "forest", backgroundEmoji = "✨")
        val edits = GroupAppearanceEdits(profileColorIndex = 4, backgroundEmoji = "🔥", chatTheme = "blue")
        val preview = edits.applyTo(current)
        assertEquals(1, current.profileColorIndex)
        assertEquals("✨", current.backgroundEmoji)
        assertEquals(4, preview.profileColorIndex)
        assertEquals("🔥", preview.backgroundEmoji)
        assertEquals("blue", preview.chatTheme)
        assertEquals("forest", preview.wallpaperId)
        assertEquals("existing", preview.emojiPackName)
        assertEquals("status", preview.emojiStatus)
        val latest = current.copy(wallpaperId = "sunset", emojiStatus = "new")
        val merged = edits.applyTo(latest)
        assertEquals("sunset", merged.wallpaperId)
        assertEquals("new", merged.emojiStatus)
    }

    @Test fun resetIsExplicitAndUntouchedSettingsArePreserved() {
        val current = GroupAppearanceUi(profileColorIndex = 2, backgroundEmoji = "✨",
            chatTheme = "blue", wallpaperId = "forest", wallpaperBlur = true)
        assertEquals(current, GroupAppearanceEdits().applyTo(current))
        val reset = GroupAppearanceEdits(profileColorIndex = -1, backgroundEmoji = "",
            chatTheme = "", wallpaperId = "", wallpaperBlur = false).applyTo(current)
        assertEquals(GroupAppearanceUi(), reset)
    }
}
