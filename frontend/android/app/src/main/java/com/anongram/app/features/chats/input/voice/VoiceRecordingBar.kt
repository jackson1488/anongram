package com.anongram.app.features.chats.input.voice

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.requiredSize
import com.anongram.app.features.chats.input.recording.RecordingAudioHalo
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.remember
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.features.chats.messages.state.RecordingState
import com.anongram.app.features.chats.input.recording.recordingMatte
import com.anongram.app.features.chats.input.i18n.LocalInputStrings

/**
 * Строка заблокированной записи голосового сообщения.
 */
@Composable
fun VoiceRecordingBar(
    recording: RecordingState,
    onCancel: () -> Unit,
    onSend: () -> Unit,
    modifier: Modifier = Modifier,
    audioLevel: () -> Float = { 0f }
) {
    val scheme = LocalAnonGramScheme.current
    val strings = LocalInputStrings.current

    val infiniteTransition = rememberInfiniteTransition(label = "pulse")
    val pulseAlpha by infiniteTransition.animateFloat(
        initialValue = 0.3f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(tween(500), repeatMode = RepeatMode.Reverse),
        label = "pulseAlpha"
    )

    Row(modifier.fillMaxWidth().padding(horizontal=8.dp,vertical=2.dp),
        verticalAlignment=Alignment.CenterVertically) {
        Row(Modifier.weight(1f).height(42.dp).recordingMatte(RoundedCornerShape(22.dp))
            .padding(horizontal=13.dp),verticalAlignment=Alignment.CenterVertically) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(Color.Red).graphicsLayer { alpha=pulseAlpha })
            Spacer(Modifier.width(8.dp))
            Text(recording.timeLabel,color=scheme.textPrimary,fontFamily=FontFamily.Monospace,
                fontSize=14.sp,fontWeight=FontWeight.SemiBold)
            Spacer(Modifier.weight(1f))
            Text(strings.cancelUpper,color=scheme.accent,fontSize=13.sp,fontWeight=FontWeight.SemiBold,
                modifier=Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick=onCancel)
                    .padding(horizontal=10.dp,vertical=6.dp))
            Spacer(Modifier.weight(1f))
        }
        Spacer(Modifier.width(6.dp))
        Box(Modifier.size(42.dp),contentAlignment=Alignment.Center) {
            RecordingAudioHalo(audioLevel,true,Modifier.requiredSize(110.dp))
            Box(Modifier.size(42.dp).clip(CircleShape).background(scheme.accent).clickable(onClick=onSend),
                contentAlignment=Alignment.Center) {
                Icon(Icons.AutoMirrored.Outlined.Send,strings.send,tint=scheme.onAccent,modifier=Modifier.size(21.dp))
            }
        }
    }
}
