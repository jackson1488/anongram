package com.anongram.app.features.chats.input.recording

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.getValue
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.features.settings.animations.data.AnimationsSettingsStore

/** Actual microphone peak, independent of speech recognition. */
@Composable
internal fun RecordingAudioHalo(level: Float, active: Boolean, modifier: Modifier = Modifier) {
    val motion by AnimationsSettingsStore.state.collectAsState()
    val strength by animateFloatAsState(
        targetValue = if (active) level.coerceIn(0f, 1f) else 0f,
        animationSpec = tween(if (motion.reduceMotionEnabled) 0 else 100),
        label = "recordingAudioHalo"
    )
    val color = LocalAnonGramScheme.current.accent
    Canvas(modifier) {
        val radius = size.minDimension / 2f * (0.60f + 0.40f * strength)
        if (strength > 0.01f && radius > 0f) {
            drawCircle(brush = Brush.radialGradient(
                colors = listOf(color.copy(alpha = 0.66f * strength),
                    color.copy(alpha = 0.42f * strength), color.copy(alpha = 0f)),
                center = center, radius = radius
            ), radius = radius)
        }
    }
}
