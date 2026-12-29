package com.anongram.app.features.chats.input.recording

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import com.anongram.app.core.theme.LocalAnonGramScheme
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect

internal val LocalRecordingHaze = staticCompositionLocalOf<HazeState?> { null }

/** Matte glass follows the active chat palette and the user's blur preference. */
@Composable
internal fun Modifier.recordingMatte(shape: Shape): Modifier {
    val scheme = LocalAnonGramScheme.current
    val haze = LocalRecordingHaze.current
    val base = clip(shape)
    return (if (haze != null) base.hazeEffect(
        state = haze,
        style = HazeStyle(
            backgroundColor = scheme.islandBg,
            tint = HazeTint(scheme.islandBg.copy(alpha = 0.76f)),
            blurRadius = 24.dp,
            noiseFactor = 0.025f
        )
    ) else base.background(scheme.islandBg.copy(alpha = 0.96f)))
        .border(0.7.dp, scheme.islandBorder, shape)
}
