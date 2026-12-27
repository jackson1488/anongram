package com.anongram.app.features.chats.group.profile.components

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.features.chats.group.domain.GroupMemberRole
import com.anongram.app.features.chats.group.domain.GroupMemberUi
import com.anongram.app.features.chats.group.i18n.GroupI18n
import com.anongram.app.features.profile.avatar.ProfileAvatar
import com.anongram.app.features.profile.avatar.ProfileAvatarView

/**
 * Строка участника группы (по референсу):
 * круглый аватар, имя, статус «в сети» / «был(а) недавно»,
 * и капсульный бейдж «Владелец» / «Админ».
 */
@Composable
fun GroupMemberRow(
    member: GroupMemberUi,
    canManage: Boolean,
    onSetRole: ((GroupMemberRole) -> Unit)? = null,
    onRemove: (() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    onOpenProfile: (() -> Unit)? = null
) {
    val scheme = LocalAnonGramScheme.current
    val strings = GroupI18n.current
    var menuExpanded by remember { mutableStateOf(false) }
    val showManagement = canManage && member.role != GroupMemberRole.OWNER &&
        (onSetRole != null || onRemove != null || onClick != null)

    val roleLabel = when (member.role) {
        GroupMemberRole.OWNER -> strings.roleOwner
        GroupMemberRole.ADMIN -> strings.roleAdmin
        GroupMemberRole.MEMBER -> null
    }

    Box(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    when {
                        onOpenProfile != null -> Modifier.clickable(onClick = onOpenProfile)
                        showManagement -> Modifier.clickable { menuExpanded = true }
                        onClick != null -> Modifier.clickable(onClick = onClick)
                        else -> Modifier
                    }
                )
                .padding(horizontal = 16.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val peerStates by com.anongram.app.features.chats.direct.PeerPresenceStore.peerStates.collectAsState()
            val selfAvatar by com.anongram.app.features.profile.avatar.ProfileAvatarStore.avatar.collectAsState()
            val myPublicId = remember {
                val ctx = com.anongram.app.core.db.AnonGramEncryptedDb.getAppContextOrNull()
                if (ctx != null) com.anongram.app.features.auth.data.crypto.KeystoreVault(ctx).loadIdentity()?.publicId?.trim()?.lowercase().orEmpty() else ""
            }
            val isSelf = myPublicId.isNotBlank() && member.id.trim().lowercase().removePrefix("dm_") == myPublicId
            val liveSpec = peerStates[member.id.lowercase()]?.avatarSpec?.takeIf { it.isNotBlank() }
                ?: member.avatarUri?.takeIf { it.isNotBlank() }
            val resolvedAvatar: ProfileAvatar? = remember(liveSpec, isSelf, selfAvatar) {
                if (isSelf && selfAvatar !is ProfileAvatar.None) {
                    selfAvatar
                } else {
                    liveSpec?.let { com.anongram.app.features.profile.avatar.ProfileAvatarStore.parseContactAvatarSpec(it) }
                        ?.takeIf { it !is ProfileAvatar.None }
                }
            }
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(scheme.accent.copy(alpha = 0.22f)),
                contentAlignment = Alignment.Center
            ) {
                if (resolvedAvatar != null) {
                    ProfileAvatarView(
                        avatar = resolvedAvatar,
                        displayName = member.name,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Text(
                        text = member.name.take(1).uppercase(),
                        color = scheme.accent,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            Spacer(Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = member.name,
                    color = scheme.textPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = if (member.isOnline) strings.online else strings.lastSeenRecently,
                    color = if (member.isOnline) scheme.accent else scheme.textSecondary,
                    fontSize = 13.sp,
                    maxLines = 1
                )
            }

            if (roleLabel != null || !member.customTag.isNullOrBlank()) {
                Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp)) {
                    if (!member.customTag.isNullOrBlank()) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .background(scheme.surface)
                                .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(14.dp))
                                .padding(horizontal = 9.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = member.customTag,
                                color = com.anongram.app.features.chats.group.members.groupTagColor(member.tagColor),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                    if (roleLabel != null && member.customTag.isNullOrBlank()) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .background(scheme.accent.copy(alpha = 0.16f))
                                .border(0.6.dp, scheme.accent.copy(alpha = 0.32f), RoundedCornerShape(14.dp))
                                .padding(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = roleLabel,
                                color = scheme.accent,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }
            }
            if (showManagement && onOpenProfile != null) {
                IconButton(onClick = { menuExpanded = true }) {
                    Icon(Icons.Filled.MoreVert, contentDescription = strings.permissions, tint = scheme.textSecondary)
                }
            }
        }

        if (showManagement) {
            DropdownMenu(
                expanded = menuExpanded,
                onDismissRequest = { menuExpanded = false },
                containerColor = scheme.card,
                shape = RoundedCornerShape(16.dp)
            ) {
                onClick?.let { openPerms ->
                    DropdownMenuItem(
                        text = { Text(strings.permissions, color = scheme.textPrimary) },
                        onClick = {
                            menuExpanded = false
                            openPerms()
                        }
                    )
                }
                onSetRole?.let { setRole ->
                    if (member.role == GroupMemberRole.ADMIN) {
                        DropdownMenuItem(
                            text = { Text(strings.revokeAdmin, color = scheme.textPrimary) },
                            onClick = {
                                menuExpanded = false
                                setRole(GroupMemberRole.MEMBER)
                            }
                        )
                    } else {
                        DropdownMenuItem(
                            text = { Text(strings.makeAdmin, color = scheme.textPrimary) },
                            onClick = {
                                menuExpanded = false
                                setRole(GroupMemberRole.ADMIN)
                            }
                        )
                    }
                }
                onRemove?.let { remove ->
                    DropdownMenuItem(
                        text = { Text(strings.removeFromGroup, color = MaterialTheme.colorScheme.error) },
                        onClick = {
                            menuExpanded = false
                            remove()
                        }
                    )
                }
            }
        }
    }
}
