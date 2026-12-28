package com.anongram.app.features.chats.group.profile

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.i18n.LanguageSettingsStore
import com.anongram.app.core.navigation.deferBackSwipeWhile
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.AnonGramIslandCard
import com.anongram.app.core.ui.AnonGramScreenSurface
import com.anongram.app.core.ui.safeStatusBarPadding
import com.anongram.app.core.ui.safeNavigationBarPadding
import com.anongram.app.features.chats.common.IChatSession
import com.anongram.app.features.chats.direct.PeerPresenceStore
import com.anongram.app.features.chats.group.domain.GroupMemberUi
import com.anongram.app.features.chats.group.i18n.GroupI18n
import com.anongram.app.features.chats.user_profile.i18n.UserProfileI18n
import com.anongram.app.features.chats.user_profile.ui.UserProfileHeroHeader
import com.anongram.app.features.chats.user_profile.ui.UserProfileAvatarFullscreenOverlay
import com.anongram.app.features.settings.animations.data.AnimationsSettingsStore
import com.anongram.app.features.settings.common.ui.settingsGlassPill
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.delay

/** Read-only member profile uses the same hero as a 1:1 chat. No chat is created until Chat is pressed. */
@Composable
internal fun GroupMemberProfileScreen(
    member: GroupMemberUi,
    session: IChatSession,
    onBack: () -> Unit,
    onOpenChat: (() -> Unit)?,
    onInnerScreenActiveChange: (Boolean) -> Unit = {}
) {
    val scheme=LocalAnonGramScheme.current
    val strings=GroupI18n.current
    val lang by LanguageSettingsStore.language.collectAsState()
    val profileStrings=remember(lang){UserProfileI18n.forLanguage(lang)}
    val context=LocalContext.current
    val peers by PeerPresenceStore.peerStates.collectAsState()
    val peer=PeerPresenceStore.getPeerState(session.id,session.fingerprint,peers)
    var expanded by remember(session.id){mutableStateOf(false)}
    var fullscreen by remember(session.id){mutableStateOf(false)}
    var avatarIndex by remember(session.id){mutableIntStateOf(0)}
    val haze=remember{HazeState()}
    val animations by AnimationsSettingsStore.state.collectAsState()
    LaunchedEffect(session.id) {
        val id=session.id.removePrefix("dm_")
        while(true) {
            com.anongram.app.features.transfer.MultiDeviceChatSyncManager.refreshSinglePeerProfileFromServer(context,id)
            delay(4500)
        }
    }
    SideEffect { onInnerScreenActiveChange(fullscreen) }
    DisposableEffect(Unit) { onDispose { onInnerScreenActiveChange(false) } }
    BackHandler(fullscreen){fullscreen=false}
    val actions: (@Composable (HazeState) -> Unit)? = if(onOpenChat!=null && !peer.isDeleted) {
        { actionHaze ->
            Row(Modifier.padding(horizontal=14.dp).fillMaxWidth().height(56.dp)
                .settingsGlassPill(actionHaze,RoundedCornerShape(20.dp),animations.glassBlurEnabled)
                .clickable(onClick=onOpenChat),horizontalArrangement=Arrangement.Center,verticalAlignment=Alignment.CenterVertically) {
                Icon(Icons.Outlined.ChatBubbleOutline,null,tint=scheme.textPrimary)
                Spacer(Modifier.width(8.dp))
                Text(strings.actionChat,color=scheme.textPrimary,fontWeight=FontWeight.SemiBold)
            }
        }
    } else null
    val fullscreenAvatarUri=when {
        peer.isDeleted || peer.peerHidesAvatar -> null
        peer.avatarSpec.isNotBlank() -> peer.avatarSpec
        peer.publicId.isNotBlank() -> null
        else -> session.avatarUri
    }
    val fullscreenAvatars=if(peer.isDeleted || peer.peerHidesAvatar)emptyList() else session.avatarResIds
    LaunchedEffect(fullscreenAvatarUri,fullscreenAvatars) {
        if(fullscreenAvatarUri==null && fullscreenAvatars.isEmpty())fullscreen=false
    }
    AnonGramScreenSurface(applySystemBarsPadding=false,modifier=Modifier.deferBackSwipeWhile{fullscreen}) {
        Column(Modifier.fillMaxSize().hazeSource(haze).verticalScroll(rememberScrollState()).safeNavigationBarPadding()) {
            UserProfileHeroHeader(session=session,isExpandedHero=expanded,strings=profileStrings,
                currentAvatarIndex=avatarIndex,onSelectAvatarIndex={avatarIndex=it},
                onToggleExpand={expanded=true},onOpenFullscreen={fullscreen=true},
                overlayActions=actions)
            val handle=if(peer.isDeleted || peer.isBlockedByPeer) null else
                (if(peer.publicId.isNotBlank())peer.handle else member.handle)?.takeIf{it.isNotBlank()}
            val bio=peer.bio.takeIf{!peer.peerHidesBio && !peer.isDeleted && !peer.isBlockedByPeer && it.isNotBlank()}
            if(handle!=null || bio!=null) AnonGramIslandCard(Modifier.padding(horizontal=14.dp)) {
                Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                    if(handle!=null) {
                        Text("@"+handle.removePrefix("@"),color=scheme.textPrimary,fontSize=16.sp)
                        Text(profileStrings.labelUsername,color=scheme.textSecondary,fontSize=12.sp)
                    }
                    if(bio!=null) {
                        Text(bio,color=scheme.textPrimary,fontSize=15.sp)
                        Text(profileStrings.labelBio,color=scheme.textSecondary,fontSize=12.sp)
                    }
                }
            }
        }
        Box(Modifier.align(Alignment.TopStart).safeStatusBarPadding().padding(12.dp)
            .size(42.dp).settingsGlassPill(haze,CircleShape,animations.glassBlurEnabled).clickable(onClick=onBack),
            contentAlignment=Alignment.Center) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack,strings.back,tint=scheme.textPrimary)
        }
        if(fullscreen) {
            UserProfileAvatarFullscreenOverlay(avatarResIds=fullscreenAvatars,title=session.title,
                strings=profileStrings,onClose={fullscreen=false},initialPage=avatarIndex,avatarUri=fullscreenAvatarUri)
        }
    }
}
