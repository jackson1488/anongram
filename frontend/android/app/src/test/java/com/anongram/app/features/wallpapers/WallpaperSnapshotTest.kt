package com.anongram.app.features.wallpapers

import com.anongram.app.features.wallpapers.data.WallpaperSnapshot
import com.anongram.app.features.wallpapers.model.ResolvedWallpaper
import com.anongram.app.features.wallpapers.model.Wallpaper
import com.anongram.app.features.wallpapers.model.WallpaperSource
import org.junit.Assert.*
import org.junit.Test

class WallpaperSnapshotTest {
    private val old = Wallpaper(chatId = "0", source = WallpaperSource.Theme("default"))
    private val new = Wallpaper(chatId = "0", source = WallpaperSource.Theme("aurora"))

    @Test fun aNewlyComposedCollectionStartsFromItsSavedWallpaperNotDefault() {
        assertNull(WallpaperSnapshot().resolve("0"))
        val loaded = WallpaperSnapshot(wallpapers = mapOf("0" to new), loaded = true)
        repeat(10) { assertEquals(new.toResolved(), loaded.resolve("0")) }
    }

    @Test fun savingAndRemovingPreviewNeverRevealsTheOldWallpaper() {
        val snapshot = WallpaperSnapshot(wallpapers = mapOf("0" to old), loaded = true)
        val preview = snapshot.copy(previews = mapOf("0" to new.toResolved()))
        val persisted = preview.copy(wallpapers = mapOf("0" to new))
        val dismissed = persisted.copy(previews = emptyMap())
        listOf(preview, persisted, dismissed).forEach {
            assertEquals(new.toResolved(), it.resolve("0"))
        }
    }

    @Test fun noneContinuesToOverrideCommonWallpaper() {
        val common = Wallpaper(source = WallpaperSource.Theme("aurora"))
        val noWallpaper = Wallpaper(chatId = "0", source = WallpaperSource.None)
        val snapshot = WallpaperSnapshot(mapOf(WallpaperSnapshot.COMMON to common, "0" to noWallpaper), loaded = true)
        assertEquals(ResolvedWallpaper.Empty, snapshot.resolve("0"))
        assertEquals(common.toResolved(), snapshot.resolve("peer"))
    }
}
