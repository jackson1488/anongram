package com.anongram.app.features.settings.notifications.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.AnonGramIslandCard
import com.anongram.app.features.settings.notifications.data.MessageSoundSettingsStore
import com.anongram.app.features.settings.notifications.i18n.NotificationsI18n
import com.anongram.app.features.settings.notifications.sound.MessageSoundPlayer
import kotlin.math.roundToInt

@Composable
internal fun MessageSoundsCard(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val strings = NotificationsI18n.current
    val scheme = LocalAnonGramScheme.current
    val stateFlow = remember(context) { MessageSoundSettingsStore.observeGlobal(context) }
    val state by stateFlow.collectAsState()
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(strings.inAppSounds, color = scheme.accent, fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 12.dp))
        AnonGramIslandCard {
            MessageSoundRow(
                title = strings.sendSound,
                enabled = state.sendEnabled,
                volume = state.sendVolume,
                onEnabledChange = { enabled -> MessageSoundSettingsStore.updateGlobal(context) { it.copy(sendEnabled = enabled) } },
                onVolumeChange = { volume -> MessageSoundSettingsStore.updateGlobal(context) { it.copy(sendVolume = volume) } },
                onPreview = { MessageSoundPlayer.preview(context, outgoing = true) }
            )
            HorizontalDivider(color = scheme.divider, modifier = Modifier.padding(horizontal = 14.dp))
            MessageSoundRow(
                title = strings.receiveSound,
                enabled = state.receiveEnabled,
                volume = state.receiveVolume,
                onEnabledChange = { enabled -> MessageSoundSettingsStore.updateGlobal(context) { it.copy(receiveEnabled = enabled) } },
                onVolumeChange = { volume -> MessageSoundSettingsStore.updateGlobal(context) { it.copy(receiveVolume = volume) } },
                onPreview = { MessageSoundPlayer.preview(context, outgoing = false) }
            )
        }
        Text(strings.soundHint, color = scheme.textSecondary, fontSize = 12.sp,
            lineHeight = 17.sp, modifier = Modifier.padding(horizontal = 12.dp))
    }
}

@Composable
private fun MessageSoundRow(
    title: String,
    enabled: Boolean,
    volume: Int,
    onEnabledChange: (Boolean) -> Unit,
    onVolumeChange: (Int) -> Unit,
    onPreview: () -> Unit,
) {
    val scheme = LocalAnonGramScheme.current
    val strings = NotificationsI18n.current
    // Do not persist every intermediate slider frame.
    var sliderValue by remember(volume) { mutableFloatStateOf(volume.coerceIn(0, 100).toFloat()) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.Medium,
                color = scheme.textPrimary, modifier = Modifier.weight(1f))
            Switch(
                checked = enabled,
                onCheckedChange = onEnabledChange,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = scheme.onAccent, checkedTrackColor = scheme.accent,
                    uncheckedThumbColor = scheme.textMuted, uncheckedTrackColor = scheme.surface,
                    uncheckedBorderColor = scheme.cardBorder
                )
            )
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(strings.volume, color = scheme.textSecondary, fontSize = 13.sp,
                modifier = Modifier.weight(1f))
            Text("${sliderValue.roundToInt()}%", color = scheme.textSecondary, fontSize = 13.sp)
        }
        Slider(
            value = sliderValue,
            onValueChange = { sliderValue = it },
            onValueChangeFinished = { onVolumeChange(sliderValue.roundToInt().coerceIn(0, 100)) },
            valueRange = 0f..100f,
            colors = SliderDefaults.colors(
                thumbColor = scheme.accent,
                activeTrackColor = scheme.accent,
                inactiveTrackColor = scheme.divider
            ),
            modifier = Modifier.fillMaxWidth()
        )
        TextButton(
            onClick = onPreview,
            enabled = enabled && volume > 0,
            modifier = Modifier.align(Alignment.End)
        ) {
            Text(strings.preview, color = if (enabled && volume > 0) scheme.accent else scheme.textMuted)
        }
    }
}
