package com.anongram.app.features.chats.input.voice.tinyasr

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.window.PopupProperties
import androidx.compose.material.icons.filled.Check
import com.anongram.app.features.chats.input.recording.RecordingAudioHalo
import kotlinx.coroutines.delay
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Language
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.window.Popup
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.i18n.AppLanguage
import com.anongram.app.core.i18n.LanguageSettingsStore
import com.anongram.app.features.chats.media.voice.stt.tinyasr.LiveTranscriptionState
import com.anongram.app.features.chats.media.voice.stt.tinyasr.TinyAsrAssets
import com.anongram.app.features.chats.input.recording.RecordingReviewHintMode
import com.anongram.app.features.chats.input.recording.recordingMatte
import com.anongram.app.features.chats.input.recording.rememberRecordingReviewHint
import com.anongram.app.features.chats.input.voice.VoiceReviewAction
import com.anongram.app.features.chats.input.voice.VoiceReviewHint
import com.anongram.app.features.settings.modules.data.TinyAsrSettingsStore

private data class Copy(
    val auto:String,val send:String,val resume:String,val gear:String,
    val preparing:String,val listen:String,val missing:String,val finishing:String,val failed:String,
    val autoDownload:String,val autoLanguage:String,val punctuation:String,
    val live:String,val recordingFailed:String,val draftFailed:String,val mergeFailed:String
)
@Composable
private fun strings():Copy {
    val lang by LanguageSettingsStore.language.collectAsState()
    return if(lang==AppLanguage.RU) Copy(
        "Автоопределение","Отправить","Продолжить запись","Настройки",
        "Подготовка модели…","Говорите…","Нужен языковой пакет. Откройте настройки модулей.",
        "Завершение расшифровки…","Расшифровка недоступна. Голосовое сохранено.",
        "Автозагрузка моделей","Автоопределение","Пунктуация",
        "Живая расшифровка","Не удалось записать звук","Не удалось сохранить черновик","Не удалось объединить части записи"
    ) else Copy(
        "Auto detect","Send","Resume recording","Settings",
        "Preparing model…","Speak…","Language pack needed. Open module settings.",
        "Finalizing transcript…","Transcription unavailable. Voice is retained.",
        "Auto-download models","Auto detect","Punctuation",
        "Live transcription","Couldn't record audio","Couldn't save draft","Couldn't combine recording segments"
    )
}

@Composable
internal fun liveResumeLabel():String = strings().resume

@Composable
private fun QuickSwitchRow(label:String,checked:Boolean,onSet:(Boolean)->Unit) {
    val scheme=LocalAnonGramScheme.current
    DropdownMenuItem(text={Text(label,color=scheme.textPrimary)},trailingIcon={
        Switch(checked=checked,onCheckedChange=null)
    },onClick={onSet(!checked)})
}

/** Compact two-state overlay: locked recording and an editable paused draft. */
@Composable
internal fun LiveTranscriptionPanel(
    state:LiveTranscriptionState,
    recording:Boolean,
    busy:Boolean,
    audioLevel:Float=0f,
    error:String?,
    allowText:Boolean,
    allowVoice:Boolean,
    onLanguage:(String?)->Unit,
    onEdit:(String,String)->Unit,
    onSendText:()->Unit,
    onPause:()->Unit,
    onResume:()->Unit,
    onEditorActiveChange:(Boolean)->Unit,
    modifier:Modifier=Modifier
) {
    val s=LocalAnonGramScheme.current
    val t=strings()
    val context=LocalContext.current
    val prefs by TinyAsrSettingsStore.state.collectAsState()
    val lang by LanguageSettingsStore.language.collectAsState()
    val ru=lang==AppLanguage.RU
    val visibleLanguage=state.language?.let{TinyAsrAssets.languageLabel(it,ru)}
        ?: if(prefs.autoLanguage)t.auto else TinyAsrAssets.languageLabel(prefs.language,ru)
    var languageMenu by remember{mutableStateOf(false)}
    var quickMenu by remember{mutableStateOf(false)}
    var textFocused by remember{mutableStateOf(false)}
    var fieldValue by remember { mutableStateOf(TextFieldValue(state.text,TextRange(state.text.length))) }
    LaunchedEffect(state.text) {
        if(fieldValue.text!=state.text) {
            val old=fieldValue
            val n=state.text.length
            val selection=if(old.selection.collapsed && old.selection.end==old.text.length) TextRange(n)
                else TextRange(old.selection.start.coerceIn(0,n),old.selection.end.coerceIn(0,n))
            fieldValue=old.copy(text=state.text,selection=selection,
                composition=old.composition?.takeIf { it.max<=n && state.text.startsWith(old.text.substring(0,it.max)) })
        }
    }
    val reportEditorActive by rememberUpdatedState(onEditorActiveChange)
    SideEffect { reportEditorActive(textFocused || quickMenu || languageMenu) }
    DisposableEffect(Unit) { onDispose { reportEditorActive(false) } }
    BackHandler(quickMenu || languageMenu) { quickMenu=false;languageMenu=false }
    var hintVisible by rememberRecordingReviewHint(RecordingReviewHintMode.VOICE,active=recording)
    val scroll=rememberScrollState()
    LaunchedEffect(scroll.maxValue,recording,textFocused){if(recording&&!textFocused)scroll.scrollTo(scroll.maxValue)}
    val maxH=(LocalConfiguration.current.screenHeightDp*.30f).coerceIn(100f,224f).dp
    val sendEnabled=allowText&&!busy&&state.text.isNotBlank()
    val motion by com.anongram.app.features.settings.animations.data.AnimationsSettingsStore.state.collectAsState()
    val resizeDuration=if(motion.reduceMotionEnabled)0 else (120*motion.speedMultiplier).toInt()
    Column(modifier.fillMaxWidth().padding(horizontal=10.dp,vertical=3.dp),
        verticalArrangement=Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth().height(40.dp),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            Box {
                Box(Modifier.size(36.dp).recordingMatte(CircleShape).clickable { quickMenu=true },
                    contentAlignment=Alignment.Center) {
                    Icon(Icons.Filled.Settings,t.gear,tint=s.textPrimary,modifier=Modifier.size(19.dp))
                }
                DropdownMenu(expanded=quickMenu,onDismissRequest={quickMenu=false},containerColor=s.card,shape=RoundedCornerShape(20.dp),
                    properties=PopupProperties(focusable=false)) {
                    QuickSwitchRow(t.live,prefs.liveEnabled){TinyAsrSettingsStore.setLiveEnabled(context,it)}
                    QuickSwitchRow(t.autoLanguage,prefs.autoLanguage){
                        TinyAsrSettingsStore.setAutoLanguage(context,it);onLanguage(if(it)null else prefs.language);quickMenu=false
                    }
                    QuickSwitchRow(t.autoDownload,prefs.autoDownload){TinyAsrSettingsStore.setAutoDownload(context,it)}
                    QuickSwitchRow(t.punctuation,prefs.punctuation){TinyAsrSettingsStore.setPunctuation(context,it)}
                }
            }
            Box(Modifier.widthIn(max=156.dp)) {
                Row(Modifier.height(36.dp).recordingMatte(CircleShape).clickable { languageMenu=true }
                    .padding(horizontal=10.dp),verticalAlignment=Alignment.CenterVertically) {
                    Icon(Icons.Filled.Language,null,tint=s.textPrimary,modifier=Modifier.size(17.dp))
                    Spacer(Modifier.width(5.dp))
                    Text(visibleLanguage,modifier=Modifier.weight(1f,fill=false),maxLines=1,
                        overflow=TextOverflow.Ellipsis,fontSize=12.sp,color=s.textPrimary)
                    Icon(Icons.Filled.ExpandMore,null,tint=s.textPrimary,modifier=Modifier.size(16.dp))
                }
                DropdownMenu(expanded=languageMenu,onDismissRequest={languageMenu=false},containerColor=s.card,shape=RoundedCornerShape(20.dp),
                    properties=PopupProperties(focusable=false),modifier=Modifier.heightIn(max=360.dp)) {
                    DropdownMenuItem(text={Text(t.auto,color=s.textPrimary)},trailingIcon={
                        if(prefs.autoLanguage) Icon(Icons.Filled.Check,null,tint=s.accent)
                    },onClick={
                        TinyAsrSettingsStore.setAutoLanguage(context,true);onLanguage(null);languageMenu=false
                    })
                    val pinned = listOf("ru", "en").filter { it in TinyAsrAssets.languages }
                    val ordered = pinned + TinyAsrAssets.languages.filterNot { it in pinned }
                        .sortedBy { TinyAsrAssets.languageLabel(it,ru).lowercase() }
                    ordered.forEach { code ->
                        if(code == ordered.getOrNull(pinned.size)) HorizontalDivider(color=s.divider)
                        DropdownMenuItem(text={Text(TinyAsrAssets.languageLabel(code,ru),color=s.textPrimary)},trailingIcon={
                            if(!prefs.autoLanguage && prefs.language==code) Icon(Icons.Filled.Check,null,tint=s.accent)
                        },onClick={
                            TinyAsrSettingsStore.setLanguage(context,code)
                            TinyAsrSettingsStore.setAutoLanguage(context,false)
                            onLanguage(code);languageMenu=false
                        })
                    }
                }
            }
            if(recording) {
                if(state.text.isNotBlank() && allowText) {
                    Box(Modifier.height(36.dp),contentAlignment=Alignment.Center) {
                        // Match parent size: glow is visual overflow only. It must
                        // never increase the measured toolbar height.
                        RecordingAudioHalo(audioLevel,true,Modifier.matchParentSize(),visualDiameter=100.dp)
                        Row(Modifier.height(36.dp).recordingMatte(CircleShape)
                            .clickable(enabled=sendEnabled,onClick=onSendText).padding(horizontal=9.dp),
                            verticalAlignment=Alignment.CenterVertically) {
                            val tint=s.textPrimary.copy(alpha=if(sendEnabled)1f else .45f)
                            Icon(Icons.Outlined.ChatBubbleOutline,null,tint=tint,modifier=Modifier.size(17.dp))
                            Spacer(Modifier.width(5.dp));Text(t.send,fontSize=12.sp,color=tint,maxLines=1)
                        }
                    }
                }
                Spacer(Modifier.weight(1f))
            } else {
                Spacer(Modifier.weight(1f))
                if(allowVoice) VoiceReviewAction(true,onResume,enabled=!busy)
            }
        }

        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            Box(Modifier.weight(1f).recordingMatte(RoundedCornerShape(19.dp))
                .heightIn(min=44.dp,max=maxH).animateContentSize(tween(resizeDuration))
                .verticalScroll(scroll).padding(horizontal=12.dp,vertical=9.dp)) {
                val hint=when(state.phase.name){
                    "PREPARING"->t.preparing
                    "MODEL_MISSING"->t.missing
                    "ERROR"->t.failed
                    "FINISHING"->t.finishing
                    else->t.listen
                }
                // One permanent text field for active, paused, and resumed
                // recording. No mode-dependent replacement/readOnly toggles;
                // these restart Android's input session and collapse the IME.
                val streamOverlay=recording&&!textFocused
                BasicTextField(value=fieldValue,onValueChange={ next ->
                    val previous=fieldValue.text
                    fieldValue=next
                    if(next.text!=previous) onEdit(next.text,previous)
                },
                    textStyle=TextStyle(color=s.textPrimary,fontSize=15.sp,lineHeight=21.sp),
                    cursorBrush=SolidColor(s.accent),
                    modifier=Modifier.fillMaxWidth().onFocusChanged { textFocused=it.isFocused },
                    decorationBox={ inner ->
                        Box(Modifier.fillMaxWidth()) {
                            Box(Modifier.alpha(if(streamOverlay)0f else 1f)) { inner() }
                            if(streamOverlay && state.text.isNotBlank()) {
                                StreamingTranscriptText(state.confirmedText,state.partialText)
                            } else if(fieldValue.text.isBlank()) {
                                Text(hint,color=s.textMuted,fontSize=14.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                            }
                        }
                    })
            }
            if(recording) {
                Box(Modifier.size(40.dp)) {
                    VoiceReviewAction(false,{hintVisible=false;onPause()},enabled=!busy)
                    if(hintVisible) {
                        val density=LocalDensity.current
                        Popup(alignment=Alignment.TopEnd,
                            offset=IntOffset(0,with(density){(-42).dp.roundToPx()}),
                            properties=PopupProperties(focusable=false),
                            onDismissRequest={hintVisible=false}) {
                            VoiceReviewHint(true,{hintVisible=false})
                        }
                    }
                }
            } else Box(Modifier.size(40.dp).clip(CircleShape)
                .background(s.accent.copy(alpha=if(sendEnabled)1f else .45f))
                .clickable(enabled=sendEnabled,onClick=onSendText),contentAlignment=Alignment.Center) {
                Icon(Icons.AutoMirrored.Filled.Send,t.send,tint=s.onAccent,modifier=Modifier.size(20.dp))
            }
        }
        if(error!=null) Text(when(error){
            "recording_failed"->t.recordingFailed
            "merge_failed"->t.mergeFailed
            else->t.draftFailed
        },color=s.textSecondary,fontSize=12.sp,modifier=Modifier.padding(horizontal=5.dp))
    }
}


/** Reveal only real decoder tokens, preserving the already visible common
 * prefix if the decoder corrects its suffix. Timing comes from the existing
 * message animation settings; disabling animations reveals all text instantly. */
@Composable
private fun StreamingTranscriptText(confirmed:String,partial:String) {
    val scheme=LocalAnonGramScheme.current
    val text=if(confirmed.isNotBlank()&&partial.isNotBlank()) "$confirmed $partial" else confirmed+partial
    var visible by remember { mutableStateOf("") }
    val motion by com.anongram.app.features.settings.animations.data.AnimationsSettingsStore.state.collectAsState()
    val animate = !motion.reduceMotionEnabled && motion.messageAppearEnabled
    val stepDelay=(motion.tokenStreamSpeed.tokenDelayMs*motion.speedMultiplier).toLong().coerceIn(5L,220L)
    LaunchedEffect(text,animate,stepDelay) {
        if(!animate) { visible=text; return@LaunchedEffect }
        var prefix=visible.commonPrefixWith(text).length
        if(prefix>0 && prefix<text.length && Character.isLowSurrogate(text[prefix])) prefix--
        visible=text.substring(0,prefix)
        val tokens=com.anongram.app.features.chats.ui.animations.splitIntoStreamTokens(text.substring(prefix))
        for(token in tokens) {
            visible += token
            delay(stepDelay)
        }
    }
    val revealedLength=voiceTranscriptRevealBoundary(text,visible,animate)
    val confirmedEnd=confirmed.length.coerceAtMost(text.length)
    Text(buildAnnotatedString {
        fun appendRange(start:Int,end:Int,color:androidx.compose.ui.graphics.Color) {
            val revealEnd=revealedLength.coerceIn(start,end)
            if(revealEnd>start) withStyle(SpanStyle(color=color)) { append(text.substring(start,revealEnd)) }
            if(end>revealEnd) withStyle(SpanStyle(color=color.copy(alpha=0f))) { append(text.substring(revealEnd,end)) }
        }
        appendRange(0,confirmedEnd,scheme.textPrimary)
        appendRange(confirmedEnd,text.length,scheme.textSecondary)
    },style=TextStyle(fontSize=15.sp,lineHeight=21.sp))
}
