package com.anongram.app.core.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp

/** The profile color index is shared by all clients and must retain its persisted ordering. */
internal object GroupProfilePalette {
    private val solids = listOf(
        Color(0xFF4285F4), Color(0xFF43A047), Color(0xFFD97724), Color(0xFFC65345),
        Color(0xFF8E54E9), Color(0xFF2FA4B8), Color(0xFFB44374), Color(0xFF748494)
    )
    private val pairs = listOf(
        Color(0xFF3E84D6) to Color(0xFF7FD1F5),
        Color(0xFF439A4A) to Color(0xFF9CD454),
        Color(0xFFC87D28) to Color(0xFFF3B340),
        Color(0xFFC45243) to Color(0xFFF4896B),
        Color(0xFF8A4CE2) to Color(0xFFD67CE8),
        Color(0xFF289CB0) to Color(0xFF7BE3C6),
        Color(0xFFBD4775) to Color(0xFFF28B9C),
        Color(0xFF6B7B8C) to Color(0xFFB5C2CF)
    )

    val size: Int get() = solids.size + pairs.size

    fun headerColors(index: Int, scheme: AnonGramScheme): Pair<Color, Color> {
        val palette = colors(index) ?: return scheme.surface to scheme.surface
        val strength = if (scheme.isDark) 0.52f else 0.25f
        return lerp(scheme.surface, palette.first, strength) to lerp(scheme.surface, palette.second, strength)
    }

    fun colors(index: Int): Pair<Color, Color>? =
        if (index in solids.indices) solids[index] to solids[index] else pairs.getOrNull(index - solids.size)
}
