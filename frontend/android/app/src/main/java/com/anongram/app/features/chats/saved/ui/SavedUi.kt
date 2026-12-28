@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.anongram.app.features.chats.saved.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.positionChange
import kotlin.math.abs
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import com.anongram.app.core.navigation.deferBackSwipeWhile
import kotlinx.coroutines.launch
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.AddToHomeScreen
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.List
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Wallpaper
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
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
import com.anongram.app.features.chats.group.GroupChatSession
import com.anongram.app.features.chats.group.api.GroupProfileHost
import com.anongram.app.features.contacts.data.InMemoryContactRepository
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

/**
 * Keep the entire chat interactive: only consume a deliberate leftward swipe
 * beginning near the right edge. Ordinary taps (including source arrows) and
 * vertical scrolling still reach their children.
 */
fun Modifier.savedSidebarOpenGesture(ui: SavedUiState, enabled: Boolean): Modifier =
    if(!enabled) this else pointerInput(ui) {
        awaitEachGesture {
            val down=awaitFirstDown(requireUnconsumed=false,pass=PointerEventPass.Initial)
            if(down.position.x < size.width-64.dp.toPx()) return@awaitEachGesture
            var dx=0f
            var dy=0f
            var dragging=false
            try {
                while(true) {
                    val event=awaitPointerEvent(PointerEventPass.Initial)
                    val change=event.changes.firstOrNull{it.id==down.id} ?: break
                    if(!change.pressed) {
                        if(dragging) { change.consume();ui.finishSidebarDrag();dragging=false }
                        break
                    }
                    val delta=change.positionChange()
                    dx+=delta.x;dy+=delta.y
                    if(!dragging) {
                        val slop=viewConfiguration.touchSlop
                        if(abs(dx)<=slop && abs(dy)<=slop)continue
                        if(dx>=-slop || abs(dx)<abs(dy)*1.5f)break
                        dragging=true
                        ui.startSidebarDrag(false)
                        ui.dragSidebar(dx,size.width*.62f)
                    } else ui.dragSidebar(delta.x,size.width*.62f)
                    change.consume()
                }
            } finally {
                if(dragging)ui.finishSidebarDrag(cancelled=true)
            }
        }
    }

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
    val collection=sources.firstOrNull{it.key==key}
    val sourceSession=collection?.let{c->sessions.firstOrNull{it.id==c.sourceId}}
    val origin=collection?.latest?.savedOrigin
    val snapshot=origin?.chatAvatarSpec
    if(sourceSession!=null) ChatAvatar(sourceSession,s.accent,modifier)
    else if(snapshot!=null && origin!=null) Box(modifier.clip(CircleShape).background(s.accent.copy(alpha=.15f)),contentAlignment=Alignment.Center) {
        com.anongram.app.features.profile.avatar.AnonPeerAvatarContent(title=origin.chatTitle,avatarUri=snapshot,
            monogram=origin.chatTitle.take(1).uppercase(),textColor=s.textPrimary,modifier=Modifier.fillMaxSize())
    } else SavedAvatar(key==SAVED_NOTES,modifier)
}

@Composable
private fun SavedBackButton(onBack: () -> Unit) {
    val s = LocalAnonGramScheme.current
    val t = SavedI18n.current
    IconButton(onClick = onBack, modifier = Modifier.size(50.dp).clip(CircleShape)
        .background(s.islandBg).border(1.dp, s.islandBorder, CircleShape)) {
        Icon(Icons.AutoMirrored.Filled.ArrowBack,t.back,tint=s.textPrimary,modifier=Modifier.size(24.dp))
    }
}

@Composable
private fun AnimatedSavedHeader(
    searching: Boolean, query: String, onQuery: (String) -> Unit, onBack: () -> Unit,
    normal: @Composable () -> Unit
) {
    Row(Modifier.fillMaxWidth().padding(horizontal=8.dp,vertical=6.dp), verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        SavedBackButton(onBack)
        AnimatedContent(
            targetState=searching, modifier=Modifier.weight(1f).height(50.dp),
            transitionSpec={
                (slideInHorizontally { if(targetState) it/2 else -it/2 } + fadeIn()) togetherWith
                    (slideOutHorizontally { if(targetState) -it/2 else it/2 } + fadeOut())
            }, label="savedSearchHeader"
        ) { isSearching ->
            if (isSearching) SearchBox(query,onQuery,true,Modifier.fillMaxSize(),showLeadingIcon=false)
            else normal()
        }
    }
}

@Composable
fun SavedHeader(
    ui: SavedUiState, messages: List<ChatMessage>, sessions: List<IChatSession>,
    searching: Boolean, query: String, onQuery: (String) -> Unit, onSearch: () -> Unit,
    onCloseSearch: () -> Unit, onBack: () -> Unit,
    collectionKey: String = ui.scope
) {
    val s = LocalAnonGramScheme.current
    val t = SavedI18n.current
    val collections = remember(messages) { savedCollections(messages) }
    AnimatedSavedHeader(searching,query,onQuery,if(searching)onCloseSearch else onBack) {
        Row(Modifier.fillMaxSize(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            Row(Modifier.weight(1f).height(50.dp).clip(RoundedCornerShape(26.dp)).background(s.islandBg)
                .border(1.dp,s.islandBorder,RoundedCornerShape(26.dp)).clickable { ui.catalog() }.padding(horizontal=8.dp),
                verticalAlignment=Alignment.CenterVertically, horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                CollectionAvatar(collectionKey, collections, sessions, Modifier.size(38.dp))
                Text(savedTitle(collectionKey,collections,sessions,t),color=s.textPrimary,fontWeight=FontWeight.SemiBold,
                    maxLines=1,overflow=TextOverflow.Ellipsis,fontSize=16.sp)
            }
            Row(Modifier.height(50.dp).clip(RoundedCornerShape(26.dp)).background(s.islandBg)
                .border(1.dp,s.islandBorder,RoundedCornerShape(26.dp)),verticalAlignment=Alignment.CenterVertically) {
                IconButton(onClick=onSearch,modifier=Modifier.size(46.dp)) { Icon(Icons.Outlined.Search,t.search,tint=s.textPrimary) }
                IconButton(onClick={ui.sidebarOpen=!ui.sidebarOpen},modifier=Modifier.size(46.dp)) { Icon(Icons.Outlined.List,t.panel,tint=s.textPrimary) }
            }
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
/** Only the current Saved page's wallpaper is sampled, never message content. */
val LocalSavedArrowHaze = compositionLocalOf<HazeState?> { null }

@Composable
fun SavedOriginHeader(origin: SavedOrigin) {
    val actions=LocalSavedOriginActions.current ?: return
    val t=SavedI18n.current
    val s=LocalAnonGramScheme.current
    Text(if(origin.wasMine)t.you else actions.title(origin),color=s.accent,fontWeight=FontWeight.SemiBold,
        fontSize=12.sp,maxLines=1,overflow=TextOverflow.Ellipsis,
        modifier=Modifier.padding(vertical=2.dp).clickable(enabled=!origin.wasMine){actions.openProfile(origin)})
}

/** Avatar is outside the bubble, just like the profile affordance on a group message. */
@Composable
fun SavedOriginAvatar(origin: SavedOrigin, modifier: Modifier=Modifier) {
    val actions=LocalSavedOriginActions.current ?: return
    val s=LocalAnonGramScheme.current
    val peer=actions.sourceAvatar(origin)
    Box(modifier.size(34.dp).clip(CircleShape).background(s.accent.copy(alpha=.18f))
        .clickable{actions.openProfile(origin)},contentAlignment=Alignment.Center) {
        val snapshot=origin.authorAvatarSpec ?: origin.chatAvatarSpec
        val title=actions.title(origin)
        if(snapshot!=null && (peer==null || peer.avatarUri==snapshot)) {
            com.anongram.app.features.profile.avatar.AnonPeerAvatarContent(title=title,avatarUri=snapshot,
                monogram=title.take(1).uppercase(),textColor=s.textPrimary,modifier=Modifier.fillMaxSize())
        } else if(peer!=null) ChatAvatar(peer,s.accent,Modifier.fillMaxSize())
        else Text(title.trim().take(1).uppercase(),color=s.accent,fontWeight=FontWeight.Bold)
    }
}

/** Keep visible for unavailable originals too: tapping gives the standard bottom toast. */
@Composable
fun SavedSourceButton(origin: SavedOrigin, modifier: Modifier=Modifier) {
    val actions=LocalSavedOriginActions.current ?: return
    val t=SavedI18n.current
    val s=LocalAnonGramScheme.current
    val haze=LocalSavedArrowHaze.current
    val matte=if(haze!=null)Modifier.hazeEffect(
        state=haze,
        style=HazeStyle(
            backgroundColor=s.card.copy(alpha=.28f),
            tint=HazeTint(color=s.surface.copy(alpha=.35f)),
            blurRadius=12.dp,
            noiseFactor=.01f
        )
    ) else Modifier.background(s.surface.copy(alpha=.56f))
    // Both placements point toward the right: the own-message button sits
    // to the left of its bubble, and the source arrow for other authors is at right.
    Box(modifier.size(24.dp).clip(CircleShape).then(matte)
        .clickable{actions.openOriginal(origin)},contentAlignment=Alignment.Center) {
        Icon(Icons.AutoMirrored.Filled.ArrowForward,t.source,tint=s.textPrimary,modifier=Modifier.size(13.dp))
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
private fun SearchBox(
    value:String,onChange:(String)->Unit,autoFocus:Boolean=false,
    modifier:Modifier=Modifier.fillMaxWidth().height(50.dp),showLeadingIcon:Boolean=true
) {
    val t=SavedI18n.current; val s=LocalAnonGramScheme.current
    val focus=remember { FocusRequester() }
    val keyboard=LocalSoftwareKeyboardController.current
    Row(modifier.clip(RoundedCornerShape(25.dp)).background(s.islandBg).border(1.dp,s.islandBorder,RoundedCornerShape(25.dp))
        .padding(horizontal=14.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        if(showLeadingIcon) Icon(Icons.Outlined.Search,t.search,tint=s.textSecondary)
        BasicTextField(value,onChange,modifier=Modifier.weight(1f).focusRequester(focus),
            textStyle=TextStyle(color=s.textPrimary,fontSize=15.sp),singleLine=true,
            cursorBrush=androidx.compose.ui.graphics.SolidColor(s.accent),
            decorationBox={inner -> Box { if(value.isEmpty()) Text(t.searchPlaceholder,color=s.textSecondary,fontSize=15.sp); inner() } })
        if(value.isNotEmpty()) IconButton(onClick={onChange("")},modifier=Modifier.size(28.dp)) {
            Icon(Icons.Outlined.Close,t.cancel,tint=s.textSecondary,modifier=Modifier.size(18.dp))
        }
    }
    LaunchedEffect(autoFocus) {
        if(autoFocus) {
            withFrameNanos {}
            runCatching { focus.requestFocus() }
            keyboard?.show()
        }
    }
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
private fun SavedMenu(
    ui: SavedUiState, catalog: Boolean, onClear: (Boolean) -> Unit, onShortcut: () -> Unit,
    onWallpaper: () -> Unit
) {
    val s=LocalAnonGramScheme.current; val t=SavedI18n.current
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick={open=true},modifier=Modifier.size(44.dp).clip(CircleShape)
            .background(s.islandBg).border(1.dp,s.islandBorder,CircleShape)) {
            Icon(Icons.Outlined.MoreVert,t.more,tint=s.textPrimary)
        }
        DropdownMenu(expanded=open,onDismissRequest={open=false},modifier=Modifier.widthIn(max=230.dp).background(s.card)) {
            DropdownMenuItem(
                text={Text(if(catalog)t.messageMode else t.chatMode,color=s.textPrimary,fontSize=14.sp)},
                leadingIcon={Icon(if(catalog)Icons.Outlined.List else Icons.Outlined.Forum,null,tint=s.textPrimary)},
                onClick={open=false;ui.switchViewMode(!catalog)})
            if(!catalog) DropdownMenuItem(
                text={Text(t.wallpaper,color=s.textPrimary,fontSize=14.sp)},
                leadingIcon={Icon(Icons.Outlined.Wallpaper,null,tint=s.textPrimary)},
                onClick={open=false;ui.sidebarOpen=false;onWallpaper()})
            DropdownMenuItem(text={Text(t.shortcut,color=s.textPrimary,fontSize=14.sp)},
                leadingIcon={Icon(Icons.Outlined.AddToHomeScreen,null,tint=s.textPrimary)},
                onClick={open=false;ui.sidebarOpen=false;onShortcut()})
            DropdownMenuItem(text={Text(if(catalog)t.delete else t.clear,color=s.textPrimary,fontSize=14.sp)},
                leadingIcon={Icon(if(catalog)Icons.Outlined.DeleteOutline else Icons.Outlined.DeleteSweep,null,tint=s.textPrimary)},
                onClick={open=false;onClear(catalog)})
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
    sidebarProgress: Float,
    onExit: () -> Unit, onJump: (ChatMessage) -> Unit,
    onClear: (Boolean) -> Unit, onShortcut: () -> Unit, onTags: (String,Set<String>) -> Unit,
    onOpenTargetSession: (IChatSession) -> Unit, onWallpaper: () -> Unit,
    canNavigateBack: Boolean = true,
    onOpenDirectPeer: ((String,String,(IChatSession)->Unit)->Unit)? = null,
    modifier: Modifier = Modifier,
    chatContent: @Composable (String) -> Unit
) {
    val s=LocalAnonGramScheme.current; val t=SavedI18n.current
    val collections=remember(messages) { savedCollections(messages) }
    val notes=collections.firstOrNull{it.key==SAVED_NOTES} ?: SavedCollection(SAVED_NOTES,null,"",emptyList())
    val ordered=listOf(notes)+collections.filterNot{it.key==SAVED_NOTES}
    val tabs=remember(messages) { availableSavedTabs(messages) }
    val pagerState=rememberPagerState(pageCount={tabs.size})
    val tab=tabs.getOrNull(pagerState.currentPage) ?: SavedMediaTab.CHATS
    val tabsScroll=rememberLazyListState()
    LaunchedEffect(tab,tabs) {
        val index=tabs.indexOf(tab)
        if(index>=0 && tabsScroll.layoutInfo.visibleItemsInfo.none { it.index==index }) {
            tabsScroll.animateScrollToItem(index)
        }
    }
    val catalogSearchListState=rememberLazyListState()
    val scope=rememberCoroutineScope()
    var profileInnerBack by remember { mutableStateOf(false) }
    LaunchedEffect(ui.route) { if(ui.route!=SavedRoute.PROFILE) profileInnerBack=false }
    var sidebarQuery by remember { mutableStateOf("") }
    var confirmClear by remember { mutableStateOf<Boolean?>(null) }
    var tagMessage by remember { mutableStateOf<ChatMessage?>(null) }
    var tagsInput by remember { mutableStateOf("") }
    val keyboard=LocalSoftwareKeyboardController.current
    val closeCatalogSearch={keyboard?.hide();ui.setCatalogSearch(false)}
    val back={if(ui.route==SavedRoute.CATALOG&&ui.catalogSearching)closeCatalogSearch() else ui.back(onExit)}
    val requestClear: (Boolean)->Unit = { deleteChat -> ui.sidebarOpen=false;confirmClear=deleteChat }
    val select: (ChatMessage)->Unit = { m -> keyboard?.hide();ui.select(m.savedCollectionKey());onJump(m) }
    Box(modifier.fillMaxSize()) {
        AnonGramSubScreenTransitionHost(
            targetState=ui.route, depthOf=ui::depthOf,
            canGoBack=ui.hasInnerRoute && !ui.catalogSearching && !ui.sidebarOpen && canNavigateBack && !profileInnerBack,
            onBack=back, previousState=ui.previousRoute,
            enableSwipeBack=ui.hasInnerRoute,
            swipeEdgeOnly=false,
            captureSwipeInitialPass=true,
            gestureBackState=ui.gestureBackRoute,
            keepSwipeBackAvailable=true
        ) { route ->
            when(route) {
                SavedRoute.CHAT -> chatContent(SAVED_ALL)
                SavedRoute.COLLECTION -> chatContent(ui.collectionScope)
                SavedRoute.CATALOG -> AnonGramScreenSurface {
                    Column(Modifier.fillMaxSize().padding(horizontal=6.dp)) {
                        AnimatedSavedHeader(ui.catalogSearching,ui.catalogQuery,ui::updateCatalogQuery,back) {
                            Row(Modifier.fillMaxSize(),verticalAlignment=Alignment.CenterVertically) {
                                Column(Modifier.weight(1f),horizontalAlignment=Alignment.CenterHorizontally) {
                                    Text(t.title,color=s.textPrimary,fontWeight=FontWeight.SemiBold,fontSize=19.sp)
                                    Text(t.count(collections.count{it.sourceId!=null}),color=s.textSecondary,fontSize=12.sp)
                                }
                                Row(horizontalArrangement=Arrangement.spacedBy(6.dp),verticalAlignment=Alignment.CenterVertically) {
                                    IconButton(onClick={ui.setCatalogSearch(true)},modifier=Modifier.size(44.dp).clip(CircleShape)
                                        .background(s.islandBg).border(1.dp,s.islandBorder,CircleShape)){
                                        Icon(Icons.Outlined.Search,t.search,tint=s.textPrimary)}
                                    SavedMenu(ui,true,requestClear,onShortcut,onWallpaper)
                                }
                            }
                        }
                        if(!ui.catalogSearching) LazyRow(Modifier.fillMaxWidth().padding(horizontal=6.dp)
                            .clip(RoundedCornerShape(24.dp)).background(s.card).padding(4.dp)
                            .deferBackSwipeWhile { tabsScroll.canScrollBackward },
                            state=tabsScroll,horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                            items(tabs,key={it}){ item ->
                                Text(t.tab(item),color=if(tab==item)s.accent else s.textSecondary,
                                    modifier=Modifier.clip(RoundedCornerShape(20.dp)).then(if(tab==item)Modifier.background(s.accent.copy(alpha=.14f))else Modifier)
                                        .clickable{scope.launch { val index=tabs.indexOf(item); if(index>=0)pagerState.animateScrollToPage(index) }}.padding(horizontal=12.dp,vertical=10.dp))
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        val q=ui.catalogQuery.trim()
                        if(ui.catalogSearching&&q.isNotBlank()) {
                            val sources=ordered.filter{savedTitle(it.key,collections,sessions,t).contains(q,true)}
                            val matches=messages.asReversed().filter{it.matchesSavedQuery(q)}
                            LazyColumn(Modifier.fillMaxSize().padding(horizontal=6.dp),state=catalogSearchListState) {
                                items(sources,key={"c:"+it.key}){ c ->
                                    SourceRow(c,collections,sessions,false){keyboard?.hide();ui.select(c.key)}
                                }
                                items(matches,key={"m:"+it.id}){m->
                                    MessageRow(m,collections,sessions,{select(m)},{tagMessage=m;tagsInput=m.savedTags.joinToString(", ")})
                                }
                                if(sources.isEmpty()&&matches.isEmpty()) item {
                                    Text(t.noResults,color=s.textSecondary,modifier=Modifier.padding(16.dp))
                                }
                            }
                        } else if(ui.catalogSearching) {
                            LazyColumn(Modifier.fillMaxSize().padding(horizontal=6.dp),state=catalogSearchListState) {
                                items(ordered,key={it.key}){c->SourceRow(c,collections,sessions,false){keyboard?.hide();ui.select(c.key)}}
                            }
                        } else {
                            HorizontalPager(
                                state=pagerState,key={tabs[it]},
                                modifier=Modifier.fillMaxSize().deferBackSwipeWhile { pagerState.currentPage > 0 || pagerState.canScrollBackward }
                            ) { page ->
                                val pageTab=tabs.getOrNull(page) ?: return@HorizontalPager
                                val pageMessages=remember(messages,pageTab) { messages.asReversed().filter { it.matchesSavedTab(pageTab) } }
                                LazyColumn(Modifier.fillMaxSize().padding(horizontal=6.dp)) {
                                    if(pageTab==SavedMediaTab.CHATS) {
                                        items(ordered,key={it.key}){c->SourceRow(c,collections,sessions,false){keyboard?.hide();ui.select(c.key)}}
                                    } else {
                                        items(pageMessages,key={it.id}){m->
                                            MessageRow(m,collections,sessions,{select(m)},{tagMessage=m;tagsInput=m.savedTags.joinToString(", ")})
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                SavedRoute.PROFILE -> ui.profileSession?.let { peer ->
                    if(peer is GroupChatSession) {
                        val contacts by InMemoryContactRepository.contactsFlow.collectAsState()
                        GroupProfileHost(session=peer,messages=emptyList(),contacts=contacts,activeSessions=sessions,
                            onOpenTargetSession=onOpenTargetSession,onLeaveGroup=back,onClose=back,
                            onInnerScreenActiveChange={profileInnerBack=it},onOpenDirectPeer=onOpenDirectPeer,
                            onOpenChat={back();onOpenTargetSession(peer)})
                    } else UserProfileScreen(session=peer,messages=emptyList(),selfDestruct=SelfDestruct.OFF,onBack=back,
                        onToggleMute={},onSetSelfDestruct={},onOpenKeyVerification={},onOpenMediaMessage={_,_->},
                        activeSessions=sessions,onInnerModalOpenChange={profileInnerBack=it})
                }
            }
        }
        if(ui.isMessageRoute && sidebarProgress>.001f) {
            Box(Modifier.fillMaxSize().clickable{ui.sidebarOpen=false})
            Column(Modifier.align(Alignment.CenterEnd).fillMaxHeight().fillMaxWidth(.62f)
                .graphicsLayer { translationX=size.width*(1f-sidebarProgress) }
                .clip(RoundedCornerShape(topStart=22.dp,bottomStart=22.dp)).background(s.background)
                .safeStatusBarPadding().safeNavigationBarPadding().padding(10.dp)
                .pointerInput(Unit){
                    detectHorizontalDragGestures(
                        onDragStart={ui.startSidebarDrag(true)},
                        onDragCancel={ui.finishSidebarDrag(cancelled=true)},
                        onDragEnd={ui.finishSidebarDrag()}
                    ){_,dx->ui.dragSidebar(dx,size.width.toFloat())}
                }) {
                Row(verticalAlignment=Alignment.CenterVertically) {
                    SavedAvatar(modifier=Modifier.size(40.dp)); Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)){Text(t.title,color=s.textPrimary,fontWeight=FontWeight.Bold);Text(t.count(collections.count{it.sourceId!=null}),color=s.textSecondary,fontSize=12.sp)}
                    SavedMenu(ui,false,requestClear,onShortcut,onWallpaper)
                }
                Spacer(Modifier.height(10.dp));SearchBox(sidebarQuery,{sidebarQuery=it})
                Spacer(Modifier.height(8.dp))
                val all=SavedCollection(SAVED_ALL,null,"",messages)
                val entries=(listOf(all)+ordered).filter{c->sidebarQuery.isBlank()||savedTitle(c.key,collections,sessions,t).contains(sidebarQuery,true)||c.messages.any{it.matchesSavedQuery(sidebarQuery)}}
                LazyColumn { items(entries,key={it.key}){c->SourceRow(c,collections,sessions,ui.scope==c.key,true){ui.select(c.key)}} }
            }
        }
        confirmClear?.let { deleteChat ->
            SavedDeleteConfirmation(
                kind=if(deleteChat)SavedDeleteKind.DELETE_CHAT else SavedDeleteKind.CLEAR_HISTORY,
                count=messages.size,
                onConfirm={confirmClear=null;onClear(deleteChat)},
                onDismiss={confirmClear=null}
            )
        }
        tagMessage?.let { m ->
            AlertDialog(onDismissRequest={tagMessage=null},title={Text(t.tags)},text={OutlinedTextField(tagsInput,{tagsInput=it},label={Text(t.tagHint)})},
                confirmButton={TextButton(onClick={onTags(m.id,tagsInput.split(',').map{it.trim()}.filter{it.isNotBlank()}.toSet());tagMessage=null}){Text(t.confirm)}},
                dismissButton={TextButton(onClick={tagMessage=null}){Text(t.cancel)}})
        }
    }
}
