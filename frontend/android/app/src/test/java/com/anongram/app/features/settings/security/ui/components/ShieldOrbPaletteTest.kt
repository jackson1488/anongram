package com.anongram.app.features.settings.security.ui.components

import com.anongram.app.core.theme.AnonGramThemes
import com.anongram.app.core.theme.BubbleColorStyle
import com.anongram.app.core.theme.ThemePaletteEngine
import com.anongram.app.core.theme.ThemePolarity
import com.anongram.app.core.theme.ThemeSpec
import com.anongram.app.core.theme.ThemeTintMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ShieldOrbPaletteTest {

    @Test
    fun allThemePresetsProduceSixLayerColorsAndDistinctTwoTonePair() {
        for (scheme in AnonGramThemes.all) {
            val palette = ShieldOrbPaletteResolver.resolve(scheme)
            assertEquals("Scheme ${scheme.id} must supply 6 shader colors", 6, palette.layerColors.size)
            assertEquals("Light flag mismatch for ${scheme.id}", !scheme.isDark, palette.isLight)
            assertNotEquals("Primary and secondary should contrast for ${scheme.id}", palette.pairPrimary, palette.pairSecondary)
        }
    }

    @Test
    fun monochromeNoirUsesPureBlackAndWhiteYinYangKungFuPalette() {
        val palette = ShieldOrbPaletteResolver.resolve(AnonGramThemes.MonochromeNoir)
        assertTrue(palette.isMonochromeYinYang)
        assertFalse(palette.isLight)
        assertFalse(palette.isRainbow)
        // Pure neutral grayscale (R == G == B) across all 6 slots
        palette.layerColors.forEach { c ->
            assertTrue(abs(c.red - c.green) < 0.03f && abs(c.green - c.blue) < 0.03f)
        }
        assertTrue(palette.pairPrimary.red > 0.95f)
        assertTrue(palette.pairSecondary.red < 0.05f)
    }

    @Test
    fun monochromePaperUsesLightYinYangPalette() {
        val palette = ShieldOrbPaletteResolver.resolve(AnonGramThemes.MonochromePaper)
        assertTrue(palette.isMonochromeYinYang)
        assertTrue(palette.isLight)
        assertFalse(palette.isRainbow)
        assertTrue(palette.pairPrimary.red < 0.10f)
        assertTrue(palette.pairSecondary.red > 0.95f)
    }

    @Test
    fun allRainbowThemesUseFullSpectrumAnimatedOrb() {
        val rainbows = listOf(
            AnonGramThemes.RainbowStaticDark,
            AnonGramThemes.RainbowLiveDark,
            AnonGramThemes.RainbowStaticLight,
            AnonGramThemes.RainbowLiveLight
        )
        for (scheme in rainbows) {
            val palette = ShieldOrbPaletteResolver.resolve(scheme)
            assertTrue("Expected rainbow mode for ${scheme.id}", palette.isRainbow)
            assertEquals(scheme.isDark.not(), palette.isLight)
            val t0 = ShieldOrbPaletteResolver.computeAnimatedColors(palette, 0.0f)
            val t1 = ShieldOrbPaletteResolver.computeAnimatedColors(palette, 3.0f)
            assertEquals(18, t0.size)
            assertFalse("Rainbow orb colors must shift over time", t0.contentEquals(t1))
        }
    }

    @Test
    fun customCircleThemesProduceTwoToneOrYinYangBasedOnSaturation() {
        val neonCustom = ThemePaletteEngine.buildScheme(
            id = "custom:neon",
            displayName = "Custom Neon",
            spec = ThemeSpec(ThemePolarity.DARK, ThemeTintMode.FULL_OS, BubbleColorStyle.GRADIENT, hue = 120f, saturation = 0.9f)
        )
        val neonPalette = ShieldOrbPaletteResolver.resolve(neonCustom)
        assertFalse(neonPalette.isMonochromeYinYang)
        assertNotEquals(neonPalette.pairPrimary, neonPalette.pairSecondary)

        val monoCustom = ThemePaletteEngine.buildScheme(
            id = "custom:bw",
            displayName = "Custom BW",
            spec = ThemeSpec(ThemePolarity.DARK, ThemeTintMode.MONOCHROME, BubbleColorStyle.OUTLINE, hue = 200f, saturation = 0f)
        )
        assertTrue(ShieldOrbPaletteResolver.resolve(monoCustom).isMonochromeYinYang)
    }
}
