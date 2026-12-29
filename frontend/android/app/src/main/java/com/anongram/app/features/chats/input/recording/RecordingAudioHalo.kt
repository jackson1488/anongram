package com.anongram.app.features.chats.input.recording

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.getValue
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.features.settings.animations.data.AnimationsSettingsStore

/** Actual microphone peak, independent of speech recognition. */
@Composable
internal fun RecordingAudioHalo(level: () -> Float, active: Boolean, modifier: Modifier = Modifier,
    visualDiameter: Dp? = null) {
    val motion by AnimationsSettingsStore.state.collectAsState()
    val strength by animateFloatAsState(
        targetValue = if (active) level().coerceIn(0f, 1f) else 0f,
        animationSpec = tween(if (motion.reduceMotionEnabled) 0 else 100),
        label = "recordingAudioHalo"
    )
    val color = LocalAnonGramScheme.current.accent
    Canvas(modifier) {
        val radius = (visualDiameter?.toPx() ?: size.minDimension) / 2f * (0.52f + 0.48f * strength)
        if (strength > 0.01f && radius > 0f) {
            drawCircle(brush = Brush.radialGradient(
                colors = listOf(color.copy(alpha = 0.92f * strength),
                    color.copy(alpha = 0.64f * strength), color.copy(alpha = 0f)),
                center = center, radius = radius
            ), radius = radius)
        }
    }
}
