package com.anongram.app.core.navigation

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.*
import org.junit.Test

class BackSwipeRegionsTest {
    @Test fun onlyTheNestedHostOrScrollableRegionOwnsItsDrag() {
        val root = BackSwipeRegions()
        val profile = BackSwipeRegions(root)
        val child = Any()
        var previousTab = true
        profile.register(child) { previousTab && it.y >= 100f }
        assertTrue(root.owns(Offset(50f, 150f)))
        assertTrue(profile.owns(Offset(50f, 150f)))
        assertFalse(root.owns(Offset(50f, 50f)))
        previousTab = false
        assertFalse(root.owns(Offset(50f, 150f)))
        val wholeProfile = Any()
        root.register(wholeProfile) { true }
        assertTrue(root.owns(Offset.Zero))
        assertFalse(profile.owns(Offset.Zero))
        root.remove(wholeProfile)
        profile.remove(child)
        previousTab = true
        assertFalse(root.owns(Offset(50f, 150f)))
    }
}
