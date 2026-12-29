package com.anongram.app.features.chats.input.voice.tinyasr

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.i18n.AppLanguage
import com.anongram.app.core.i18n.LanguageSettingsStore
import com.anongram.app.features.chats.media.voice.stt.tinyasr.LiveTranscriptionState
import com.anongram.app.features.chats.media.voice.stt.tinyasr.TinyAsrAssets
import com.anongram.app.features.settings.modules.data.TinyAsrSettingsStore

/** Localized quick controls shared in private, group and Saved chat composers. */
private data class Copy(
    val auto:String,val send:String,val improve:String,val resume:String,val gear:String,
    val preparing:String,val listen:String,val missing:String,val finishing:String,val failed:String,
    val autoDownload:String,val autoLanguage:String,val punctuation:String,val improveOnStop:String,
    val live:String,val recordingFailed:String,val draftFailed:String,val mergeFailed:String
)
@Composable
private fun strings():Copy {
    val lang by LanguageSettingsStore.language.collectAsState()
    return if(lang==AppLanguage.RU) Copy(
        "Автоопределение","Отправить текст","Улучшить","Продолжить","Настройки",
        "Подготовка модели…","Говорите…","Нужен языковой пакет. Откройте настройки модулей.",
        "Завершение расшифровки…","Расшифровка недоступна. Голосовое сохранено.",
        "Автозагрузка моделей","Автоопределение","Пунктуация","Улучшать после остановки",
        "Живая расшифровка","Не удалось записать звук","Не удалось сохранить черновик","Не удалось объединить части записи"
    ) else Copy(
        "Auto detect","Send text","Improve","Resume","Settings",
        "Preparing model…","Speak…","Language pack needed. Open module settings.",
        "Finalizing transcript…","Transcription unavailable. Voice is retained.",
        "Auto-download models","Auto detect","Punctuation","Improve after stopping",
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

@Composable
internal fun LiveTranscriptionPanel(
    state:LiveTranscriptionState,
    recording:Boolean,
    busy:Boolean,
    error:String?,
    allowText:Boolean,
    allowVoice:Boolean,
    onLanguage:(String?)->Unit,
    onEdit:(String)->Unit,
    onSendText:()->Unit,
    onImprove:()->Unit,
    onResume:()->Unit,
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
    val scroll=rememberScrollState()
    LaunchedEffect(state.text,recording){if(recording)scroll.animateScrollTo(scroll.maxValue)}
    val maxH=(LocalConfiguration.current.screenHeightDp*.36f).coerceIn(110f,280f).dp
    val shape=RoundedCornerShape(23.dp)
    Column(modifier.fillMaxWidth().padding(horizontal=8.dp,vertical=4.dp).animateContentSize(),
        verticalArrangement=Arrangement.spacedBy(5.dp)) {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(5.dp)) {
            Box {
                FilledTonalIconButton(onClick={quickMenu=true},modifier=Modifier.size(40.dp),
                    colors=IconButtonDefaults.filledTonalIconButtonColors(containerColor=s.islandBg,contentColor=s.textPrimary)) {
                    Icon(Icons.Filled.Settings,t.gear,modifier=Modifier.size(20.dp))
                }
                DropdownMenu(expanded=quickMenu,onDismissRequest={quickMenu=false},containerColor=s.card) {
                    QuickSwitchRow(t.live,prefs.liveEnabled){TinyAsrSettingsStore.setLiveEnabled(context,it)}
                    QuickSwitchRow(t.autoLanguage,prefs.autoLanguage){
                        TinyAsrSettingsStore.setAutoLanguage(context,it);onLanguage(if(it)null else prefs.language);quickMenu=false
                    }
                    QuickSwitchRow(t.autoDownload,prefs.autoDownload){TinyAsrSettingsStore.setAutoDownload(context,it)}
                    QuickSwitchRow(t.punctuation,prefs.punctuation){TinyAsrSettingsStore.setPunctuation(context,it)}
                    QuickSwitchRow(t.improveOnStop,prefs.improveOnStop){TinyAsrSettingsStore.setImproveOnStop(context,it)}
                }
            }
            Box(Modifier.weight(1f)) {
                FilledTonalButton(onClick={languageMenu=true},modifier=Modifier.fillMaxWidth().height(40.dp),
                    colors=ButtonDefaults.filledTonalButtonColors(containerColor=s.islandBg,contentColor=s.textPrimary),
                    contentPadding=PaddingValues(horizontal=12.dp)) {
                    Text(visibleLanguage,modifier=Modifier.weight(1f),maxLines=1,fontSize=13.sp)
                    Icon(Icons.Filled.ExpandMore,null,modifier=Modifier.size(18.dp))
                }
                DropdownMenu(expanded=languageMenu,onDismissRequest={languageMenu=false},containerColor=s.card,
                    modifier=Modifier.heightIn(max=360.dp)) {
                    DropdownMenuItem(text={Text(t.auto,color=s.textPrimary)},onClick={
                        TinyAsrSettingsStore.setAutoLanguage(context,true);onLanguage(null);languageMenu=false
                    })
                    TinyAsrAssets.languages.forEach { code ->
                        DropdownMenuItem(text={Text(TinyAsrAssets.languageLabel(code,ru),color=s.textPrimary)},onClick={
                            TinyAsrSettingsStore.setLanguage(context,code)
                            TinyAsrSettingsStore.setAutoLanguage(context,false)
                            onLanguage(code);languageMenu=false
                        })
                    }
                }
            }
            FilledTonalButton(onClick=onSendText,enabled=allowText&&!busy&&state.text.isNotBlank(),
                modifier=Modifier.height(40.dp),
                colors=ButtonDefaults.filledTonalButtonColors(containerColor=s.islandBg,contentColor=s.textPrimary),
                contentPadding=PaddingValues(horizontal=10.dp)) {
                Icon(Icons.AutoMirrored.Filled.Send,null,modifier=Modifier.size(17.dp))
                Spacer(Modifier.width(5.dp));Text(t.send,fontSize=12.sp,maxLines=1)
            }
        }
        Box(Modifier.fillMaxWidth().clip(shape).background(s.card.copy(alpha=.94f))
            .border(1.dp,s.accent.copy(alpha=.65f),shape).heightIn(min=60.dp,max=maxH)
            .verticalScroll(scroll).padding(13.dp)) {
            val phase=state.phase.name
            val hint=when(phase){
                "PREPARING"->t.preparing
                "MODEL_MISSING"->t.missing
                "ERROR"->t.failed
                "FINISHING"->t.finishing
                else->t.listen
            }
            if(recording||busy) {
                if(state.text.isEmpty())Text(hint,color=s.textMuted,fontSize=15.sp)
                else Text(buildAnnotatedString{
                    withStyle(SpanStyle(color=s.textPrimary)){append(state.confirmedText)}
                    if(state.confirmedText.isNotBlank()&&state.partialText.isNotBlank())append(" ")
                    withStyle(SpanStyle(color=s.textSecondary)){append(state.partialText)}
                },fontSize=16.sp,lineHeight=23.sp)
            } else {
                BasicTextField(value=state.text,onValueChange=onEdit,
                    textStyle=TextStyle(color=s.textPrimary,fontSize=16.sp,lineHeight=23.sp),
                    cursorBrush=SolidColor(s.accent),modifier=Modifier.fillMaxWidth(),
                    decorationBox={inner->Box { if(state.text.isEmpty())Text(hint,color=s.textMuted,fontSize=15.sp);inner() }})
            }
        }
        if(error!=null) Text(when(error){
            "recording_failed"->t.recordingFailed
            "merge_failed"->t.mergeFailed
            else->t.draftFailed
        },color=s.textSecondary,fontSize=12.sp,modifier=Modifier.padding(horizontal=12.dp))
        if(!recording&&!busy) Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
            OutlinedButton(onClick=onImprove,modifier=Modifier.weight(1f),enabled=state.phase.name!="FINISHING"){
                Icon(Icons.Filled.AutoAwesome,null,modifier=Modifier.size(17.dp),tint=s.textPrimary)
                Spacer(Modifier.width(5.dp));Text(t.improve,color=s.textPrimary,fontSize=13.sp)
            }
            if(allowVoice) FilledTonalButton(onClick=onResume,modifier=Modifier.weight(1f),
                colors=ButtonDefaults.filledTonalButtonColors(containerColor=s.islandBg,contentColor=s.textPrimary)){
                Icon(Icons.Filled.Mic,null,modifier=Modifier.size(17.dp))
                Spacer(Modifier.width(5.dp));Text(t.resume,fontSize=13.sp)
            }
        }
    }
}
