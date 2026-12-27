@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.anongram.app.features.chats.saved.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.List
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.navigation.AnonGramSubScreenTransitionHost
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.AnonGramScreenSurface
import com.anongram.app.core.ui.safeStatusBarPadding
import com.anongram.app.core.ui.safeNavigationBarPadding
import com.anongram.app.features.chats.common.IChatSession
import com.anongram.app.features.chats.mainmenu.components.ChatAvatar
import com.anongram.app.features.chats.messages.domain.ChatMessage
import com.anongram.app.features.chats.messages.domain.MessageAttachment
import com.anongram.app.features.chats.messages.domain.timeLabel
import com.anongram.app.features.chats.messages.state.SelfDestruct
import com.anongram.app.features.chats.saved.domain.*
import com.anongram.app.features.chats.saved.i18n.SavedI18n
import com.anongram.app.features.chats.saved.i18n.SavedStrings
import com.anongram.app.features.chats.saved.state.SavedRoute
import com.anongram.app.features.chats.saved.state.SavedUiState
import com.anongram.app.features.chats.user_profile.api.UserProfileScreen

@Composable
fun SavedAvatar(notes: Boolean = false, modifier: Modifier = Modifier.size(46.dp)) {
    val s = LocalAnonGramScheme.current
    val t = SavedI18n.current
    Box(modifier.clip(CircleShape).background(s.accent), contentAlignment = Alignment.Center) {
        Icon(if (notes) Icons.Outlined.Description else Icons.Outlined.BookmarkBorder,
            if (notes) t.notes else t.title, tint = s.onAccent, modifier = Modifier.fillMaxSize(.55f))
    }
}

fun savedTitle(key: String, collections: List<SavedCollection>, sessions: List<IChatSession>, t: SavedStrings): String =
    when(key) {
        SAVED_ALL -> t.title
        SAVED_NOTES -> t.notes
        SAVED_UNKNOWN -> t.unknown
        else -> collections.firstOrNull { it.key == key }?.let { c ->
            sessions.firstOrNull { it.id == c.sourceId }?.title ?: c.fallbackTitle.ifBlank { t.unknown }
        } ?: t.unknown
    }

@Composable
private fun CollectionAvatar(key: String, sources: List<SavedCollection>, sessions: List<IChatSession>, modifier: Modifier) {
    val s = LocalAnonGramScheme.current
    val sourceSession = sources.firstOrNull { it.key == key }?.let { c -> sessions.firstOrNull { it.id == c.sourceId } }
    if (sourceSession != null) ChatAvatar(sourceSession, s.accent, modifier)
    else SavedAvatar(key == SAVED_NOTES, modifier)
}

@Composable
fun SavedHeader(ui: SavedUiState, messages: List<ChatMessage>, sessions: List<IChatSession>, onBack: () -> Unit) {
    val s = LocalAnonGramScheme.current
    val t = SavedI18n.current
    val collections = remember(messages) { savedCollections(messages) }
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        IconButton(onClick = onBack, modifier = Modifier.size(50.dp).clip(CircleShape).background(s.card)) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack,t.back,tint=s.textPrimary)
        }
        Row(Modifier.weight(1f).height(50.dp).clip(RoundedCornerShape(26.dp)).background(s.card).clickable { ui.catalog() }.padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CollectionAvatar(ui.scope, collections, sessions, Modifier.size(38.dp))
            Text(savedTitle(ui.scope,collections,sessions,t), color=s.textPrimary, fontWeight=FontWeight.SemiBold,
                maxLines=1, overflow=TextOverflow.Ellipsis, fontSize=16.sp)
        }
        Row(Modifier.height(50.dp).clip(RoundedCornerShape(26.dp)).background(s.card)) {
            IconButton(onClick = { ui.search() }) { Icon(Icons.Outlined.Search,t.search,tint=s.textPrimary) }
            IconButton(onClick = { ui.sidebarOpen = !ui.sidebarOpen }) { Icon(Icons.Outlined.List,t.panel,tint=s.textPrimary) }
        }
    }
}

data class SavedOriginActions(
    val openProfile: (SavedOrigin) -> Unit,
    val openOriginal: (SavedOrigin) -> Unit,
    val title: (SavedOrigin) -> String,
    val sourceAvatar: (SavedOrigin) -> IChatSession? = { null },
    val canOpenOriginal: (SavedOrigin) -> Boolean
)
val LocalSavedOriginActions = compositionLocalOf<SavedOriginActions?> { null }

@Composable
fun SavedOriginHeader(origin: SavedOrigin) {
    val actions = LocalSavedOriginActions.current ?: return
    val t = SavedI18n.current
    val s = LocalAnonGramScheme.current
    val canOpen by produceState(false,origin,actions) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { actions.canOpenOriginal(origin) }
    }
    Row(Modifier.padding(vertical=3.dp), verticalAlignment=Alignment.CenterVertically) {
        if (!origin.wasMine) {
            val peer = actions.sourceAvatar(origin)
            Box(Modifier.size(24.dp).clip(CircleShape).clickable { actions.openProfile(origin) }) {
                if(peer != null) ChatAvatar(peer,s.accent,Modifier.fillMaxSize()) else SavedAvatar(modifier=Modifier.fillMaxSize())
            }
            Spacer(Modifier.width(6.dp))
        }
        Text(if(origin.wasMine) t.you else actions.title(origin),
            color=s.accent, fontWeight=FontWeight.SemiBold, fontSize=12.sp,
            maxLines=1, overflow=TextOverflow.Ellipsis,
            modifier=Modifier.weight(1f,fill=false).clickable(enabled=!origin.wasMine) { actions.openProfile(origin) })
        if(canOpen) {
            IconButton(onClick={actions.openOriginal(origin)},modifier=Modifier.size(30.dp)) {
                Icon(Icons.AutoMirrored.Filled.ArrowForward,t.source,tint=s.accent,modifier=Modifier.size(18.dp))
            }
        }
    }
}

@Composable
fun SavedEmptyHint() {
    val t=SavedI18n.current; val s=LocalAnonGramScheme.current
    Box(Modifier.fillMaxSize().padding(32.dp),contentAlignment=Alignment.Center) {
        Column(horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(10.dp)) {
            SavedAvatar(modifier=Modifier.size(56.dp))
            Text(t.empty,color=s.textPrimary,fontWeight=FontWeight.Bold)
            Text(t.emptyHint,color=s.textSecondary,fontSize=13.sp)
        }
    }
}

@Composable
private fun SearchBox(value:String,onChange:(String)->Unit,autoFocus:Boolean=false) {
    val t=SavedI18n.current; val s=LocalAnonGramScheme.current
    val focus=remember { FocusRequester() }
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(s.card).padding(12.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        Icon(Icons.Outlined.Search,t.search,tint=s.textSecondary)
        BasicTextField(value,onChange,modifier=Modifier.weight(1f).focusRequester(focus),
            textStyle=TextStyle(color=s.textPrimary,fontSize=15.sp),singleLine=true,
            cursorBrush=androidx.compose.ui.graphics.SolidColor(s.accent),
            decorationBox={inner -> Box { if(value.isEmpty()) Text(t.search,color=s.textSecondary,fontSize=14.sp); inner() } })
    }
    LaunchedEffect(autoFocus) { if(autoFocus) runCatching { focus.requestFocus() } }
}

@Composable
private fun Preview(message: ChatMessage?): String {
    val t=SavedI18n.current
    return message?.text?.takeIf { it.isNotBlank() } ?: when(val a=message?.attachment) {
        is MessageAttachment.Photo,is MessageAttachment.MediaAlbum -> t.tab(SavedMediaTab.MEDIA)
        is MessageAttachment.File -> a.name
        is MessageAttachment.FileGroup -> t.tab(SavedMediaTab.FILES)
        is MessageAttachment.Music -> a.title
        is MessageAttachment.MusicGroup -> t.tab(SavedMediaTab.MUSIC)
        is MessageAttachment.Voice,is MessageAttachment.VideoCircle -> t.tab(SavedMediaTab.VOICE)
        else -> ""
    }
}

@Composable
private fun SourceRow(c: SavedCollection, collections:List<SavedCollection>, sessions:List<IChatSession>,
    selected:Boolean, compact:Boolean=false,onClick:()->Unit) {
    val s=LocalAnonGramScheme.current; val t=SavedI18n.current
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
        .then(if(selected) Modifier.background(s.accent.copy(alpha=.13f)) else Modifier)
        .clickable(onClick=onClick).padding(horizontal=10.dp,vertical=10.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
        CollectionAvatar(c.key,collections,sessions,Modifier.size(if(compact) 32.dp else 46.dp))
        Column(Modifier.weight(1f)) {
            Text(savedTitle(c.key,collections,sessions,t),color=s.textPrimary,fontWeight=FontWeight.SemiBold,maxLines=1,overflow=TextOverflow.Ellipsis)
            Text(Preview(c.latest),color=s.textSecondary,fontSize=13.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
        }
        c.latest?.let { Text(it.timeLabel(),color=s.textSecondary,fontSize=11.sp) }
    }
}

@Composable
private fun SavedMenu(ui:SavedUiState,onWallpaper:()->Unit,onClear:()->Unit,onDelete:()->Unit,onShortcut:()->Unit) {
    val s=LocalAnonGramScheme.current; val t=SavedI18n.current; var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick={open=true}) { Icon(Icons.Outlined.MoreVert,t.more,tint=s.textPrimary) }
        DropdownMenu(expanded=open,onDismissRequest={open=false},modifier=Modifier.background(s.card)) {
            DropdownMenuItem(text={Text(if(ui.chatsMode)t.messageMode else t.chatMode)},onClick={open=false;ui.switchViewMode(!ui.chatsMode)})
            DropdownMenuItem(text={Text(t.wallpaper)},onClick={open=false;ui.sidebarOpen=false;onWallpaper()})
            DropdownMenuItem(text={Text(t.shortcut)},onClick={open=false;onShortcut()})
            DropdownMenuItem(text={Text(t.clear)},onClick={open=false;onClear()})
            DropdownMenuItem(text={Text(t.delete)},onClick={open=false;onDelete()})
        }
    }
}

@Composable
private fun MessageRow(m:ChatMessage,collections:List<SavedCollection>,sessions:List<IChatSession>,onClick:()->Unit,onTags:()->Unit) {
    val s=LocalAnonGramScheme.current;val t=SavedI18n.current
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).combinedClickable(onClick=onClick,onLongClick=onTags)
        .padding(12.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        CollectionAvatar(m.savedCollectionKey(),collections,sessions,Modifier.size(32.dp))
        Column(Modifier.weight(1f)) {
            Text(savedTitle(m.savedCollectionKey(),collections,sessions,t),color=s.accent,fontSize=12.sp,fontWeight=FontWeight.Medium)
            Text(Preview(m),color=s.textPrimary,maxLines=3,overflow=TextOverflow.Ellipsis)
            if(m.savedTags.isNotEmpty()) Text(m.savedTags.joinToString("  "),color=s.accent,fontSize=12.sp)
        }
        Text(m.timeLabel(),color=s.textSecondary,fontSize=11.sp)
    }
}

@Composable
fun SavedOverlayHost(
    ui: SavedUiState, messages: List<ChatMessage>, sessions: List<IChatSession>,
    onExit: () -> Unit, onJump: (ChatMessage) -> Unit, onWallpaper: () -> Unit,
    onClear: (String) -> Unit, onShortcut: () -> Unit, onTags: (String,Set<String>) -> Unit,
    onOpenOriginal: (SavedOrigin) -> Unit,
    modifier: Modifier = Modifier
) {
    val s=LocalAnonGramScheme.current; val t=SavedI18n.current
    val collections=remember(messages) { savedCollections(messages) }
    val notes=collections.firstOrNull{it.key==SAVED_NOTES} ?: SavedCollection(SAVED_NOTES,null,"",emptyList())
    val ordered=listOf(notes)+collections.filterNot{it.key==SAVED_NOTES}
    var tab by remember { mutableStateOf(SavedMediaTab.CHATS) }
    var query by remember(ui.route) { mutableStateOf("") }
    var sidebarQuery by remember { mutableStateOf("") }
    var confirmClear by remember { mutableStateOf(false) }
    var tagMessage by remember { mutableStateOf<ChatMessage?>(null) }
    var tagsInput by remember { mutableStateOf("") }
    val back={ui.back(onExit)}
    val requestClear={ui.sidebarOpen=false;confirmClear=true}
    val select: (ChatMessage)->Unit = { m -> ui.select(m.savedCollectionKey()); onJump(m) }
    Box(modifier.fillMaxSize()) {
        AnonGramSubScreenTransitionHost(
            targetState=ui.route, depthOf={ if(it==SavedRoute.CHAT)0 else if(it==SavedRoute.CATALOG)1 else 2 },
            canGoBack=ui.route!=SavedRoute.CHAT, onBack=back, previousState=ui.previousRoute,
            enableSwipeBack=ui.route!=SavedRoute.CHAT
        ) { route ->
            when(route) {
                SavedRoute.CHAT -> Box(Modifier.fillMaxSize())
                SavedRoute.CATALOG -> AnonGramScreenSurface {
                    Column(Modifier.fillMaxSize().padding(horizontal=12.dp)) {
                        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                            IconButton(onClick=back){Icon(Icons.AutoMirrored.Filled.ArrowBack,t.back,tint=s.textPrimary)}
                            Column(Modifier.weight(1f),horizontalAlignment=Alignment.CenterHorizontally) {
                                Text(t.title,color=s.textPrimary,fontWeight=FontWeight.SemiBold,fontSize=19.sp)
                                Text(t.count(collections.count{it.sourceId!=null}),color=s.textSecondary,fontSize=12.sp)
                            }
                            IconButton(onClick={ui.search()}){Icon(Icons.Outlined.Search,t.search,tint=s.textPrimary)}
                            SavedMenu(ui,onWallpaper,requestClear,requestClear,onShortcut)
                        }
                        LazyRow(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(s.card).padding(4.dp),
                            horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                            items(SavedMediaTab.entries){ item ->
                                Text(t.tab(item),color=if(tab==item)s.accent else s.textSecondary,
                                    modifier=Modifier.clip(RoundedCornerShape(20.dp)).then(if(tab==item)Modifier.background(s.accent.copy(alpha=.14f))else Modifier)
                                        .clickable{tab=item}.padding(horizontal=12.dp,vertical=10.dp))
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        if(tab==SavedMediaTab.CHATS) LazyColumn {
                            items(ordered,key={it.key}){c->SourceRow(c,collections,sessions,false){ui.select(c.key)}}
                        } else LazyColumn {
                            items(messages.asReversed().filter{it.matchesSavedTab(tab)},key={it.id}){m->
                                MessageRow(m,collections,sessions,{select(m)},{tagMessage=m;tagsInput=m.savedTags.joinToString(", ")})
                            }
                        }
                    }
                }
                SavedRoute.SEARCH -> AnonGramScreenSurface {
                    Column(Modifier.fillMaxSize().padding(12.dp)) {
                        Row(verticalAlignment=Alignment.CenterVertically) {
                            IconButton(onClick=back){Icon(Icons.AutoMirrored.Filled.ArrowBack,t.back,tint=s.textPrimary)}
                            Box(Modifier.weight(1f)){SearchBox(query,{query=it},true)}
                        }
                        val scopeMessages = if(ui.previousRoute==SavedRoute.CATALOG) messages else savedMessagesFor(messages,ui.scope)
                        val allTags=remember(scopeMessages){scopeMessages.flatMap{it.savedTags}.distinct()}
                        LazyRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                            items(allTags){ tag -> Text(tag,color=s.accent,modifier=Modifier.clip(RoundedCornerShape(20.dp)).background(s.card).clickable{query=tag}.padding(10.dp)) }
                        }
                        if(query.isBlank() && ui.previousRoute==SavedRoute.CATALOG) LazyColumn {
                            items(ordered,key={it.key}){c->SourceRow(c,collections,sessions,false){ui.select(c.key)}}
                        } else LazyColumn {
                            items(scopeMessages.asReversed().filter{it.matchesSavedQuery(query.trim())},key={it.id}){m->
                                MessageRow(m,collections,sessions,{select(m)},{tagMessage=m;tagsInput=m.savedTags.joinToString(", ")})
                            }
                        }
                    }
                }
                SavedRoute.PROFILE -> ui.profileSession?.let { peer ->
                    UserProfileScreen(session=peer,messages=emptyList(),selfDestruct=SelfDestruct.OFF,onBack=back,
                        onToggleMute={},onSetSelfDestruct={},onOpenKeyVerification={},onOpenMediaMessage={_,_->},
                        activeSessions=sessions)
                }
            }
        }
        if(ui.sidebarOpen) Box(Modifier.fillMaxSize().clickable{ui.sidebarOpen=false})
        AnimatedVisibility(visible=ui.sidebarOpen,
            enter=slideInHorizontally(spring()){it},exit=slideOutHorizontally(spring()){it},
            modifier=Modifier.align(Alignment.CenterEnd).fillMaxHeight().fillMaxWidth(.62f)) {
            Column(Modifier.fillMaxSize().clip(RoundedCornerShape(topStart=22.dp,bottomStart=22.dp)).background(s.background)
                .safeStatusBarPadding().safeNavigationBarPadding().padding(10.dp)
                .pointerInput(Unit){var drag=0f;detectHorizontalDragGestures(onDragStart={drag=0f},onDragEnd={if(drag>60)ui.sidebarOpen=false}){_,dx->drag+=dx}}) {
                Row(verticalAlignment=Alignment.CenterVertically) {
                    SavedAvatar(modifier=Modifier.size(40.dp)); Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)){Text(t.title,color=s.textPrimary,fontWeight=FontWeight.Bold);Text(t.count(collections.count{it.sourceId!=null}),color=s.textSecondary,fontSize=12.sp)}
                    SavedMenu(ui,onWallpaper,requestClear,requestClear,onShortcut)
                }
                Spacer(Modifier.height(10.dp));SearchBox(sidebarQuery,{sidebarQuery=it})
                Spacer(Modifier.height(8.dp))
                val all=SavedCollection(SAVED_ALL,null,"",messages)
                val entries=(listOf(all)+ordered).filter{c->sidebarQuery.isBlank()||savedTitle(c.key,collections,sessions,t).contains(sidebarQuery,true)||c.messages.any{it.matchesSavedQuery(sidebarQuery)}}
                LazyColumn { items(entries,key={it.key}){c->SourceRow(c,collections,sessions,ui.scope==c.key,true){ui.select(c.key)}} }
            }
        }
        if(confirmClear) AlertDialog(onDismissRequest={confirmClear=false},title={Text(t.clear)},text={Text(t.confirm)},
            confirmButton={TextButton(onClick={confirmClear=false;onClear(ui.scope)}){Text(t.confirm)}},
            dismissButton={TextButton(onClick={confirmClear=false}){Text(t.cancel)}})
        tagMessage?.let { m ->
            AlertDialog(onDismissRequest={tagMessage=null},title={Text(t.tags)},text={OutlinedTextField(tagsInput,{tagsInput=it},label={Text(t.tagHint)})},
                confirmButton={TextButton(onClick={onTags(m.id,tagsInput.split(',').map{it.trim()}.filter{it.isNotBlank()}.toSet());tagMessage=null}){Text(t.confirm)}},
                dismissButton={TextButton(onClick={tagMessage=null}){Text(t.cancel)}})
        }
    }
}
