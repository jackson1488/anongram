package com.anongram.app.features.wallpapers.shaders

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShaderWallpaperDnaTest {

    @Test
    fun keyWallpaperDna_isStrictlySymmetricForAliceAndBob() {
        val alice = "a1b2c3d4e5f60718293a4b5c6d7e8f90a1b2c3d4e5f60718293a4b5c6d7e8f90"
        val bob = "9f8e7d6c5b4a39281706f5e4d3c2b1a09f8e7d6c5b4a39281706f5e4d3c2b1a0"

        val dnaAB = KeyWallpaperDna.derive(alice, bob)
        val dnaBA = KeyWallpaperDna.derive(bob, alice)
        assertEquals("Alice->Bob and Bob->Alice MUST generate identical DNA", dnaAB, dnaBA)

        // Format-invariant normalization (dm_ / 0x / uppercase)
        val dnaPrefixed = KeyWallpaperDna.derive("DM_${bob.uppercase()}", "0x$alice")
        assertEquals(dnaAB, dnaPrefixed)
    }

    @Test
    fun keyWallpaperDna_changesVisuallyOnSingleByteChange() {
        val alice = "a1b2c3d4e5f60718293a4b5c6d7e8f90a1b2c3d4e5f60718293a4b5c6d7e8f90"
        val bob = "9f8e7d6c5b4a39281706f5e4d3c2b1a09f8e7d6c5b4a39281706f5e4d3c2b1a0"
        val bobTampered = "9f8e7d6c5b4a39281706f5e4d3c2b1a09f8e7d6c5b4a39281706f5e4d3c2b1a1"

        val dnaOriginal = KeyWallpaperDna.derive(alice, bob)
        val dnaTampered = KeyWallpaperDna.derive(alice, bobTampered)
        assertNotEquals(dnaOriginal, dnaTampered)
    }

    @Test
    fun shaderWallpaperConfig_roundTripsAllSettingsCleanly() {
        val original = ShaderWallpaperConfig(
            styleId = ShaderWallpaperStyle.FERROFLUID_SILK.id,
            motionMode = ShaderMotionMode.LIVE,
            paletteMode = ShaderPaletteMode.APP_THEME,
            reactToTyping = false,
            speed = 1.45f,
            intensity = 0.85f
        )
        val encoded = original.encode()
        val decoded = ShaderWallpaperConfig.decode(encoded)

        assertEquals(original.styleId, decoded.styleId)
        assertEquals(original.motionMode, decoded.motionMode)
        assertEquals(original.paletteMode, decoded.paletteMode)
        assertEquals(original.reactToTyping, decoded.reactToTyping)
        assertTrue(kotlin.math.abs(original.speed - decoded.speed) < 0.02f)
        assertTrue(kotlin.math.abs(original.intensity - decoded.intensity) < 0.02f)
    }
}
