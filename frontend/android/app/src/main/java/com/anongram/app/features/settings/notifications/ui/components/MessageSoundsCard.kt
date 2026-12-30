package com.anongram.app.features.settings.notifications.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.VolumeUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.AnonGramIslandCard
import com.anongram.app.features.settings.notifications.data.MessageSoundSettingsStore
import com.anongram.app.features.settings.notifications.i18n.NotificationsI18n
import com.anongram.app.features.settings.notifications.sound.MessageSoundPlayer
import kotlin.math.roundToInt

/** Compact, expandable sound block. Directional preferences stay independent. */
@Composable
internal fun MessageSoundsCard(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val strings = NotificationsI18n.current
    val scheme = LocalAnonGramScheme.current
    val stateFlow = remember(context) { MessageSoundSettingsStore.observeGlobal(context) }
    val state by stateFlow.collectAsState()
    var expanded by rememberSaveable { mutableStateOf(false) }
    val enabledCount=listOf(state.sendEnabled && state.sendVolume>0,state.receiveEnabled && state.receiveVolume>0).count{it}
    val angle by animateFloatAsState(if(expanded)180f else 0f,label="soundExpand")

    Column(modifier.fillMaxWidth()) {
        AnonGramIslandCard {
            Row(Modifier.fillMaxWidth().clickable(role=Role.Button){expanded=!expanded}
                .padding(horizontal=16.dp,vertical=12.dp),
                verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                Box(Modifier.size(42.dp).clip(RoundedCornerShape(15.dp))
                    .background(scheme.accent.copy(alpha=.13f)),contentAlignment=Alignment.Center) {
                    Icon(Icons.Outlined.VolumeUp,null,tint=scheme.accent,modifier=Modifier.size(23.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(strings.inAppSounds,fontSize=15.5.sp,fontWeight=FontWeight.SemiBold,color=scheme.textPrimary)
                    Text(if(enabledCount==0)strings.allSoundsOff else strings.soundEnabledCount(enabledCount),
                        fontSize=12.5.sp,color=scheme.textSecondary)
                }
                Icon(Icons.Outlined.KeyboardArrowDown,null,tint=scheme.textMuted,modifier=Modifier.size(24.dp).rotate(angle))
            }
            AnimatedVisibility(visible=expanded,enter=expandVertically()+fadeIn(),exit=shrinkVertically()+fadeOut()) {
                Column(Modifier.fillMaxWidth().padding(horizontal=12.dp,vertical=4.dp),
                    verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    MessageSoundRow(
                        icon=Icons.AutoMirrored.Outlined.Send,title=strings.sendSound,
                        enabled=state.sendEnabled,volume=state.sendVolume,
                        onEnabledChange={ enabled -> MessageSoundSettingsStore.updateGlobal(context){it.copy(sendEnabled=enabled)} },
                        onVolumeChange={ volume -> MessageSoundSettingsStore.updateGlobal(context){it.copy(sendVolume=volume)} },
                        onPreview={MessageSoundPlayer.preview(context,outgoing=true)}
                    )
                    MessageSoundRow(
                        icon=Icons.Outlined.ArrowDownward,title=strings.receiveSound,
                        enabled=state.receiveEnabled,volume=state.receiveVolume,
                        onEnabledChange={ enabled -> MessageSoundSettingsStore.updateGlobal(context){it.copy(receiveEnabled=enabled)} },
                        onVolumeChange={ volume -> MessageSoundSettingsStore.updateGlobal(context){it.copy(receiveVolume=volume)} },
                        onPreview={MessageSoundPlayer.preview(context,outgoing=false)}
                    )
                    Text(strings.soundHint,color=scheme.textSecondary,fontSize=12.sp,lineHeight=17.sp,
                        modifier=Modifier.padding(horizontal=4.dp,vertical=6.dp))
                }
            }
        }
    }
}

@Composable
private fun MessageSoundRow(
    icon:ImageVector,
    title:String,
    enabled:Boolean,
    volume:Int,
    onEnabledChange:(Boolean)->Unit,
    onVolumeChange:(Int)->Unit,
    onPreview:()->Unit
) {
    val scheme=LocalAnonGramScheme.current
    val strings=NotificationsI18n.current
    var sliderValue by remember(volume){mutableFloatStateOf(volume.coerceIn(0,100).toFloat())}
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(19.dp))
        .background(scheme.surface).padding(horizontal=12.dp,vertical=8.dp)) {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(10.dp)) {
            Box(Modifier.size(35.dp).clip(CircleShape).background(scheme.accent.copy(alpha=.11f)),
                contentAlignment=Alignment.Center) {
                Icon(icon,null,tint=scheme.accent,modifier=Modifier.size(19.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(title,fontSize=14.5.sp,fontWeight=FontWeight.Medium,color=scheme.textPrimary)
                Text(if(enabled)"${sliderValue.roundToInt()}%" else strings.silent,
                    fontSize=12.sp,color=scheme.textSecondary)
            }
            Switch(checked=enabled,onCheckedChange=onEnabledChange,modifier=Modifier.scale(.88f),
                colors=SwitchDefaults.colors(
                    checkedThumbColor=scheme.onAccent,checkedTrackColor=scheme.accent,
                    uncheckedThumbColor=scheme.textMuted,uncheckedTrackColor=scheme.card,
                    uncheckedBorderColor=scheme.cardBorder))
        }
        AnimatedVisibility(visible=enabled,enter=expandVertically()+fadeIn(),exit=shrinkVertically()+fadeOut()) {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                Icon(Icons.Outlined.VolumeUp,strings.volume,tint=scheme.textMuted,modifier=Modifier.size(20.dp))
                Slider(value=sliderValue,onValueChange={sliderValue=it},
                    onValueChangeFinished={onVolumeChange(sliderValue.roundToInt().coerceIn(0,100))},
                    valueRange=0f..100f,modifier=Modifier.weight(1f).height(40.dp),
                    colors=SliderDefaults.colors(thumbColor=scheme.accent,activeTrackColor=scheme.accent,
                        inactiveTrackColor=scheme.divider))
                Box(Modifier.size(36.dp).clip(CircleShape).background(scheme.accent.copy(alpha=.13f))
                    .clickable(enabled=volume>0,role=Role.Button,onClick=onPreview),
                    contentAlignment=Alignment.Center) {
                    Icon(Icons.Outlined.PlayArrow,strings.preview,tint=if(volume>0)scheme.accent else scheme.textMuted,
                        modifier=Modifier.size(22.dp))
                }
            }
        }
    }
}
