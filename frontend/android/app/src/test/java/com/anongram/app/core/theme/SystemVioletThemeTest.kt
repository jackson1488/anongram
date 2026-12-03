package com.anongram.app.core.theme

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemVioletThemeTest {

    private class FakeThemeRepository(initialId: String) : ThemeRepository {
        var savedId: String = initialId
        var savedCustom: List<SavedCustomTheme> = emptyList()

        override fun loadThemeId(): String = savedId
        override fun saveThemeId(id: String) {
            savedId = id
        }

        override fun loadCustomThemes(): List<SavedCustomTheme> = savedCustom
        override fun saveCustomThemes(themes: List<SavedCustomTheme>) {
            savedCustom = themes
        }
    }

    @Test
    fun systemVioletResolvesDarkAndLightBySystemFlag() {
        assertEquals("system_violet", AnonGramThemes.SYSTEM_VIOLET_THEME_ID)

        val dark = AnonGramThemes.byId(AnonGramThemes.SYSTEM_VIOLET_THEME_ID, isSystemDark = true)
        assertEquals(AnonGramThemes.AnonVioletDark, dark)
        assertTrue(dark.isDark)
        assertEquals(Color(0xFF08070E), dark.background)
        assertEquals(Color(0xFF8B5CF6), dark.accent)

        val light = AnonGramThemes.byId(AnonGramThemes.SYSTEM_VIOLET_THEME_ID, isSystemDark = false)
        assertEquals(AnonGramThemes.AnonVioletLight, light)
        assertFalse(light.isDark)
        assertEquals(Color(0xFFFFFFFF), light.background)
        assertEquals(Color(0xFF7C3AED), light.accent)
    }

    @Test
    fun themeControllerTracksSystemDarkWhileFollowingSystem() {
        val repo = FakeThemeRepository(AnonGramThemes.SYSTEM_VIOLET_THEME_ID)
        val controller = ThemeController(repo, initialSystemDark = true)

        assertTrue(repo.isUsingSystemTheme())
        assertTrue(controller.isFollowingSystem())
        assertEquals(AnonGramThemes.AnonVioletDark, controller.scheme.value)
        assertEquals(AnonGramThemes.AnonVioletDark, controller.resolveEffectiveScheme(isSystemDark = true))
        assertEquals(AnonGramThemes.AnonVioletLight, controller.resolveEffectiveScheme(isSystemDark = false))

        controller.updateSystemDark(false)
        assertEquals(AnonGramThemes.AnonVioletLight, controller.scheme.value)

        controller.updateSystemDark(true)
        assertEquals(AnonGramThemes.AnonVioletDark, controller.scheme.value)

        controller.selectTheme(AnonGramThemes.CyberStealth.id)
        assertFalse(controller.isFollowingSystem())
        assertFalse(repo.isUsingSystemTheme())
        controller.updateSystemDark(false)
        assertEquals(AnonGramThemes.CyberStealth, controller.scheme.value)
    }

    @Test
    fun deleteActiveCustomThemeFallsBackToSystemViolet() {
        val repo = FakeThemeRepository(AnonGramThemes.SYSTEM_VIOLET_THEME_ID)
        val controller = ThemeController(repo, initialSystemDark = false)

        val saved = controller.saveCustomTheme("My Violet", ThemeSpec())
        assertFalse(controller.isFollowingSystem())
        assertEquals(saved.id, controller.scheme.value.id)

        controller.deleteCustomTheme(saved.id)
        assertTrue(controller.isFollowingSystem())
        assertEquals(AnonGramThemes.SYSTEM_VIOLET_THEME_ID, repo.savedId)
        assertEquals(AnonGramThemes.AnonVioletLight, controller.scheme.value)
    }
}
