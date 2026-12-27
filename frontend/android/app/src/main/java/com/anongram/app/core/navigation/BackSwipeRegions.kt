package com.anongram.app.core.navigation

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned

/** Regions whose horizontal content owns a rightward drag while it can scroll back.
 * Ownership is sampled on DOWN, never transferred halfway through the same gesture.
 * A nested screen registers with its ancestors, so only the closest back host can close.
 */
internal class BackSwipeRegions(private val parent: BackSwipeRegions? = null) {
    private val regions = mutableMapOf<Any, (Offset) -> Boolean>()

    fun register(key: Any, contains: (Offset) -> Boolean) {
        regions[key] = contains
        parent?.register(key, contains)
    }

    fun remove(key: Any) {
        regions.remove(key)
        parent?.remove(key)
    }

    fun owns(point: Offset): Boolean = regions.values.any { it(point) }
}

internal val LocalBackSwipeRegions = staticCompositionLocalOf<BackSwipeRegions?> { null }

internal fun Modifier.deferBackSwipeWhile(canScrollBack: () -> Boolean): Modifier = composed {
    val registry = LocalBackSwipeRegions.current ?: return@composed this
    val enabled by rememberUpdatedState(canScrollBack)
    val token = remember { Any() }
    val region = remember { arrayOfNulls<LayoutCoordinates>(1) }
    DisposableEffect(registry, token) {
        registry.register(token) { point ->
            val coordinates = region[0]
            enabled() && coordinates != null && coordinates.isAttached &&
                coordinates.boundsInRoot().contains(point)
        }
        onDispose { registry.remove(token) }
    }
    onGloballyPositioned { region[0] = it }
}
