package com.anongram.app.features.chats.group

import com.anongram.app.features.chats.group.domain.GroupAppearanceEdits
import com.anongram.app.features.chats.group.domain.GroupAppearanceUi
import com.anongram.app.features.chats.group.settings.resolveGroupWallpaper
import com.anongram.app.features.chats.group.settings.withEditedWallpaper
import com.anongram.app.features.chats.group.domain.isOwnGroupMember
import com.anongram.app.features.wallpapers.model.ResolvedWallpaper
import com.anongram.app.features.wallpapers.data.SharedWallpaperPhoto
import com.anongram.app.features.wallpapers.model.WallpaperSource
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
    @Test fun groupWallpaperIsResolvedFromSharedPhotoRatherThanLocalPath() {
        val spec = "img|AAAA"
        val id = SharedWallpaperPhoto.id(spec)
        val appearance = GroupAppearanceUi(wallpaperId=id,wallpaperPhotoSpec=spec,
            wallpaperBlur=true,wallpaperMotion=true,wallpaperDim=37)
        val photo=resolveGroupWallpaper(appearance)!!
        assertEquals(WallpaperSource.SharedPhoto(spec),photo.source)
        assertEquals(37,photo.dim)
        assertTrue(photo.blur)
        assertTrue(photo.motion)
        assertTrue(resolveGroupWallpaper(appearance.copy(wallpaperPhotoSpec="img|BBBB"))!!.isNone)
        assertTrue(resolveGroupWallpaper(appearance.copy(wallpaperPhotoSpec="/private/local.jpg"))!!.isNone)
        val preset=GroupAppearanceEdits(wallpaperId="forest",wallpaperPhotoSpec="").applyTo(appearance)
        assertEquals("",preset.wallpaperPhotoSpec)
        assertEquals(WallpaperSource.Theme("forest"),resolveGroupWallpaper(preset)!!.source)
        assertEquals(37,resolveGroupWallpaper(preset)!!.dim)
    }

    @Test fun groupEditorUpdatesDraftOnlyAndRejectsLocalPhotoPaths() {
        val original=GroupAppearanceUi(wallpaperId="forest")
        val initial=GroupAppearanceEdits()
        val preview=ResolvedWallpaper(WallpaperSource.SharedPhoto("img|AAAA"),dim=56,blur=true,motion=true)
        assertNull(initial.withEditedWallpaper(preview.copy(source=WallpaperSource.Photo("/local/private.jpg"))))
        val edited=initial.withEditedWallpaper(preview)!!
        assertEquals("forest",initial.applyTo(original).wallpaperId)
        assertEquals(preview,resolveGroupWallpaper(edited.applyTo(original)))
        assertEquals("forest",original.wallpaperId)
    }

    @Test fun profileRowsIdentifySelfByAccountIdNotRoleOrName() {
        assertTrue(isOwnGroupMember(" dm_ABC ","abc"))
        assertTrue(isOwnGroupMember("abc","0xABC"))
        assertTrue(isOwnGroupMember("self_owner","abc"))
        assertFalse(isOwnGroupMember("member-2","abc"))
        assertFalse(isOwnGroupMember("member-2",null))
    }

}
