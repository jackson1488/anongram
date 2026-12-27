package com.anongram.app.core.theme

import com.anongram.app.core.db.AnonGramEncryptedDb.DbScopeEvent
import org.junit.Assert.*
import org.junit.Test

class PerChatThemeSnapshotTest {
    @Test fun lateDiskReadCannotReplaceNewSelectionOrReviveResetTheme() {
        val old = ThemeSpec(hue = 265f)
        val changed = ThemeSpec(hue = 210f)
        val disk = mapOf("0" to old, "reset" to old, "other" to old)
        assertEquals(mapOf("0" to changed, "other" to old),
            mergePerChatThemes(disk, mapOf("0" to changed), setOf("reset")))
    }

    @Test fun readinessAndPaletteBelongToOneDatabaseEpoch() {
        val active = DbScopeEvent(4, "one", true)
        val loaded = PerChatThemeSnapshot("one", 4, true)
        assertTrue(loaded.isReadyFor(active))
        assertFalse(loaded.isReadyFor(DbScopeEvent(5, "one", true)))
        assertFalse(loaded.isReadyFor(DbScopeEvent(4, "two", true)))
        assertFalse(loaded.copy(ready = false).isReadyFor(active))
    }
}
