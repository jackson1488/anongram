package com.anongram.app.features.chats.mainmenu.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.R
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.theme.NeonEmerald
import com.anongram.app.features.chats.common.IChatSession
import com.anongram.app.features.chats.common.SessionGlyph
import com.anongram.app.features.chats.mainmenu.i18n.ChatsMenuI18n

/**
 * Аватар сессии. При выборе чата (`isSelected == true`) в правом нижнем
 * углу появляется маленькая точка-галочка (без пустых кружков у невыбранных).
 */
@Composable
internal fun ChatAvatar(
    session: IChatSession,
    accent: Color,
    modifier: Modifier = Modifier,
    isSelected: Boolean = false
) {
    val scheme = LocalAnonGramScheme.current
    val strings = ChatsMenuI18n.current
    val deletedIds by com.anongram.app.features.chats.direct.DeletedAccountsStore.deletedIds.collectAsState()
    val peerStates by com.anongram.app.features.chats.direct.PeerPresenceStore.peerStates.collectAsState()
    val remotePeer = com.anongram.app.features.chats.direct.PeerPresenceStore.getPeerState(
        rawPeerId = session.id,
        fallbackFingerprint = session.fingerprint,
        snapshot = peerStates
    )
    val isPeerDeleted = com.anongram.app.features.chats.direct.DeletedAccountsStore.normalize(session.id) in deletedIds ||
        com.anongram.app.features.chats.direct.DeletedAccountsStore.normalize(session.fingerprint) in deletedIds ||
        (remotePeer.publicId.isNotBlank() && remotePeer.publicId in deletedIds)
    val deviceNetOnline by com.anongram.app.features.transfer.MultiDeviceChatSyncManager.deviceNetworkOnlineFlow.collectAsState()
    val devState by com.anongram.app.features.settings.dev.data.DevModeStore.state.collectAsState()
    val isLocalOnline = (!devState.enabled || devState.networkEnabled) && deviceNetOnline
    val liveOnline = !isPeerDeleted &&
        isLocalOnline &&
        session.id != "0" &&
        !session.id.startsWith("otp_") &&
        remotePeer.hasServerPresence &&
        !remotePeer.peerHidesLastSeen &&
        remotePeer.isOnline

    Box(modifier = modifier) {
        if (session.id == "0") {
            com.anongram.app.features.chats.saved.ui.SavedAvatar(modifier = Modifier.size(46.dp))
        } else if (isPeerDeleted) {
            com.anongram.app.features.chats.direct.DeletedAccountGhostAvatar(
                modifier = Modifier.size(46.dp)
            )
        } else {
        Box(
            modifier = Modifier
                .size(46.dp)
                .clip(CircleShape)
                .background(accent.copy(alpha = 0.16f))
                .border(1.dp, accent.copy(alpha = 0.75f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            val resId = session.avatarResId
            val groupAvatars by com.anongram.app.features.chats.group.data.GroupAvatarStore.avatarsByGroup.collectAsState()
            val groupPrimary = if (session is com.anongram.app.features.chats.group.GroupChatSession) {
                groupAvatars[session.id]?.firstOrNull()
            } else null
            val avUri = when {
                groupPrimary != null -> null
                session is com.anongram.app.features.chats.group.GroupChatSession -> session.avatarUri
                remotePeer.peerHidesAvatar -> null
                remotePeer.avatarSpec.isNotBlank() -> remotePeer.avatarSpec
                remotePeer.publicId.isNotBlank() -> null
                else -> session.avatarUri
            }
            if (!avUri.isNullOrBlank()) {
                com.anongram.app.features.profile.avatar.AnonPeerAvatarContent(
                    title = session.title,
                    avatarUri = avUri,
                    avatarResId = resId,
                    monogram = session.avatarMonogram,
                    monogramFontSize = 15.sp,
                    emojiFontSize = 22.sp,
                    textColor = scheme.textPrimary,
                    modifier = Modifier.size(46.dp)
                )
            } else if (resId != null) {
                androidx.compose.foundation.Image(
                    painter = painterResource(id = resId),
                    contentDescription = session.title,
                    contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                    modifier = Modifier.size(46.dp)
                )
            } else {
                if (groupPrimary != null && groupPrimary !is com.anongram.app.features.profile.avatar.ProfileAvatar.None) {
                    com.anongram.app.features.profile.avatar.ProfileAvatarView(
                        avatar = groupPrimary,
                        displayName = session.title,
                        modifier = Modifier.size(46.dp)
                    )
                } else when (session.avatarGlyph) {
                SessionGlyph.MONOGRAM -> Text(
                    text = session.avatarMonogram ?: "··",
                    fontWeight = FontWeight.Bold,
                    color = scheme.textPrimary,
                    fontSize = 15.sp
                )

                SessionGlyph.GROUP -> Icon(
                    imageVector = Icons.Outlined.Groups,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(22.dp)
                )

                SessionGlyph.FLAME -> Icon(
                    painter = painterResource(id = R.drawable.ic_flame),
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(22.dp)
                )
            }
            }
        }
        }

        if (liveOnline && !isSelected) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .size(11.dp)
                    .clip(CircleShape)
                    .background(scheme.accent)
                    .border(2.dp, scheme.background, CircleShape)
            )
        }

        AnimatedVisibility(
            visible = isSelected,
            enter = scaleIn(tween(150)) + fadeIn(tween(120)),
            exit = scaleOut(tween(120)) + fadeOut(tween(100)),
            modifier = Modifier.align(Alignment.BottomEnd)
        ) {
            Box(
                modifier = Modifier
                    .size(18.dp)
                    .clip(CircleShape)
                    .background(scheme.accent)
                    .border(2.dp, scheme.background, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = strings.selected,
                    tint = scheme.onAccent,
                    modifier = Modifier.size(11.dp)
                )
            }
        }
    }
}
