package com.anongram.app.features.chats.input.voice

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.features.chats.input.i18n.LocalInputStrings
import com.anongram.app.features.chats.input.recording.RecordingReviewHintMode
import com.anongram.app.features.chats.input.recording.recordingMatte
import com.anongram.app.features.chats.input.recording.rememberRecordingReviewHint
import com.anongram.app.features.chats.input.voice.tinyasr.liveResumeLabel

/** Same pause/resume button for ordinary and transcribed recordings. */
@Composable
internal fun VoiceReviewAction(
    resume: Boolean,
    onClick: () -> Unit,
    enabled: Boolean = true,
    modifier: Modifier = Modifier
) {
    val scheme = LocalAnonGramScheme.current
    Box(modifier.size(40.dp).recordingMatte(CircleShape).clickable(enabled=enabled,onClick=onClick),
        contentAlignment=Alignment.Center) {
        Icon(if(resume) Icons.Filled.Mic else Icons.Filled.Pause,
            if(resume) liveResumeLabel() else LocalInputStrings.current.pauseOrTrim,
            tint=scheme.textPrimary.copy(alpha=if(enabled)1f else .4f),modifier=Modifier.size(20.dp))
    }
}

@Composable
internal fun VoiceReviewHint(visible: Boolean, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    val scheme=LocalAnonGramScheme.current
    AnimatedVisibility(visible=visible,enter=fadeIn(),exit=fadeOut(),modifier=modifier) {
        Text(LocalInputStrings.current.tapToTrimOrListen,
            color=scheme.textPrimary,fontSize=11.sp,
            modifier=Modifier.recordingMatte(RoundedCornerShape(12.dp)).clickable(onClick=onDismiss)
                .padding(horizontal=10.dp,vertical=6.dp))
    }
}

@Composable
fun VoiceLockedTopControls(
    onPauseReview: () -> Unit,
    modifier: Modifier = Modifier,
    resume: Boolean = false,
    enabled: Boolean = true
) {
    var showTooltip by rememberRecordingReviewHint(RecordingReviewHintMode.VOICE, active=!resume)
    Row(modifier.fillMaxWidth().padding(horizontal=10.dp,vertical=3.dp),
        horizontalArrangement=Arrangement.End,verticalAlignment=Alignment.CenterVertically) {
        VoiceReviewHint(showTooltip&&!resume,{showTooltip=false},Modifier.padding(end=6.dp))
        VoiceReviewAction(resume,{showTooltip=false;onPauseReview()},enabled)
    }
}
