package com.anongram.app.features.chats.group.members

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.AdminPanelSettings
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.AnonGramGlassHeaderColumn
import com.anongram.app.core.ui.AnonGramScreenSurface
import com.anongram.app.core.ui.safeStatusBarPadding
import com.anongram.app.features.chats.group.domain.GroupDetailsUi
import com.anongram.app.features.chats.group.domain.GroupMemberRole
import com.anongram.app.features.chats.group.domain.GroupMemberUi
import com.anongram.app.features.chats.group.i18n.GroupI18n
import com.anongram.app.features.chats.group.profile.components.GroupMemberRow
import com.anongram.app.features.settings.animations.data.AnimationsSettingsStore
import com.anongram.app.features.settings.common.ui.settingsGlassPill
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource

/**
 * Экран списка «Участники» или «Администраторы» (без лишних тумблеров):
 * - В «Участники»: «Добавить участников» + «Пригласить по ссылке» + список;
 * - В «Администраторы»: «Добавить» (выбор участника для назначения админом) + список админов;
 * - Тап по участнику открывает экран индивидуальных прав и тега.
 */
@Composable
fun GroupMembersListScreen(
    group: GroupDetailsUi,
    adminsOnly: Boolean,
    onOpenAddMembers: () -> Unit,
    onOpenAddAdmin: () -> Unit = {},
    onOpenInviteLinks: () -> Unit = {},
    onOpenMemberPermissions: (GroupMemberUi) -> Unit = {},
    onSetMemberRole: (memberId: String, role: GroupMemberRole) -> Unit,
    onRemoveMember: (memberId: String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    canManageMembers: Boolean = false,
    viewerId: String? = null,
    canAppointAdmins: Boolean = canManageMembers,
    canEditMember: (GroupMemberUi) -> Boolean = { canManageMembers && it.role != GroupMemberRole.OWNER },
    canBanMember: (GroupMemberUi) -> Boolean = { false },
    onBanMember: (GroupMemberUi) -> Unit = {},
    canRemoveMembers: Boolean = false,
    canAddMembers: Boolean = false,
    canManageInviteLinks: Boolean = false,
    onOpenMemberProfile: ((GroupMemberUi) -> Unit)? = null,
    onPromoteMember: ((GroupMemberUi) -> Unit)? = null,
    onEditRestrictions: (GroupMemberUi) -> Unit = {},
    canEditRestrictions: (GroupMemberUi) -> Boolean = { false },
    onOpenBannedMembers: (() -> Unit)? = null,
    onHideMembersChange: ((Boolean) -> Unit)? = null,
    onUnbanMember: ((GroupMemberUi) -> Unit)? = null
) {
    val scheme = LocalAnonGramScheme.current
    val strings = GroupI18n.current
    val animState by AnimationsSettingsStore.state.collectAsState()
    val glassBlurEnabled = animState.glassBlurEnabled
    val hazeState = remember { HazeState() }
    val listState = rememberLazyListState()
    val headerScrollFraction by remember {
        derivedStateOf {
            if (listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 8) 1f else 0f
        }
    }

    var isSearchOpen by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }

    val bannedOnly = onUnbanMember != null
    val list = remember(group, adminsOnly, bannedOnly, searchQuery) {
        val base = when {
            bannedOnly -> group.bannedMembers
            adminsOnly -> group.visibleMembers.filter { it.role != GroupMemberRole.MEMBER }
            else -> group.visibleMembers
        }
        val q = searchQuery.trim().lowercase()
        if (q.isEmpty()) base else base.filter { it.name.lowercase().contains(q) || (it.customTag?.lowercase()?.contains(q) == true) }
    }
    val nonAdmins = remember(group.members) {
        group.members.filter { it.role == GroupMemberRole.MEMBER }
    }
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()

    AnonGramScreenSurface(applySystemBarsPadding = false, modifier = modifier.fillMaxSize()) {
        Box(modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .hazeSource(hazeState),
                contentPadding = PaddingValues(top = statusBarTop + 88.dp, bottom = 36.dp, start = 14.dp, end = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (!adminsOnly && !bannedOnly && onHideMembersChange != null) {
                    item(key = "hide_members") {
                        Column(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(scheme.card)
                                .padding(horizontal = 16.dp, vertical = 10.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(strings.groupHideMembers, color = scheme.textPrimary, modifier = Modifier.weight(1f))
                                androidx.compose.material3.Switch(
                                    checked = group.hideMembers, onCheckedChange = onHideMembersChange,
                                    colors = androidx.compose.material3.SwitchDefaults.colors(
                                        checkedThumbColor = scheme.onAccent, checkedTrackColor = scheme.accent
                                    )
                                )
                            }
                            Text(strings.groupHideMembersHint, color = scheme.textSecondary, fontSize = 13.sp)
                        }
                    }
                }
                item(key = "list_card") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(20.dp))
                            .background(scheme.card)
                            .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                    ) {
                        if (!bannedOnly && adminsOnly && canAppointAdmins) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        if (nonAdmins.isNotEmpty()) onOpenAddAdmin()
                                        else onOpenAddMembers()
                                    }
                                    .padding(horizontal = 16.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.AdminPanelSettings,
                                    contentDescription = strings.addAdminTitle,
                                    tint = scheme.accent,
                                    modifier = Modifier.size(22.dp)
                                )
                                Spacer(Modifier.width(14.dp))
                                Text(
                                    text = strings.addAdminTitle,
                                    color = scheme.accent,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                            if (list.isNotEmpty()) {
                                HorizontalDivider(color = scheme.divider, thickness = 0.5.dp)
                            }
                        } else if (!bannedOnly && !adminsOnly && canAddMembers) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(onClick = onOpenAddMembers)
                                    .padding(horizontal = 16.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.PersonAdd,
                                    contentDescription = strings.addMembers,
                                    tint = scheme.accent,
                                    modifier = Modifier.size(22.dp)
                                )
                                Spacer(Modifier.width(14.dp))
                                Text(
                                    text = strings.addMembers,
                                    color = scheme.accent,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }
                        if (!bannedOnly && !adminsOnly && canManageInviteLinks) {
                            HorizontalDivider(color = scheme.divider, thickness = 0.5.dp, modifier = Modifier.padding(start = 52.dp))
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(onClick = onOpenInviteLinks)
                                    .padding(horizontal = 16.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Link,
                                    contentDescription = strings.inviteViaLink,
                                    tint = scheme.accent,
                                    modifier = Modifier.size(22.dp)
                                )
                                Spacer(Modifier.width(14.dp))
                                Text(
                                    text = strings.inviteViaLink,
                                    color = scheme.accent,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                            if (list.isNotEmpty()) {
                                HorizontalDivider(color = scheme.divider, thickness = 0.5.dp)
                            }
                        }

                        if (!bannedOnly && onOpenBannedMembers != null) {
                            Text(
                                strings.groupBannedMembers, color = scheme.accent,
                                modifier = Modifier.fillMaxWidth().clickable(onClick = onOpenBannedMembers)
                                    .padding(horizontal = 16.dp, vertical = 15.dp)
                            )
                            if (list.isNotEmpty()) HorizontalDivider(color = scheme.divider)
                        }
                        if (bannedOnly && list.isEmpty()) {
                            Text(strings.groupBannedMembersEmpty, color = scheme.textSecondary, modifier = Modifier.padding(16.dp))
                        }
                        list.forEachIndexed { idx, member ->
                            val canEdit = !bannedOnly && canEditMember(member)
                            val canBan = !bannedOnly && canBanMember(member)
                            val canRestrict = !bannedOnly && !adminsOnly && canEditRestrictions(member)
                            val promote = onPromoteMember?.takeIf { !bannedOnly && !adminsOnly && member.role == GroupMemberRole.MEMBER }
                            val canRemove = !bannedOnly && !adminsOnly && canRemoveMembers &&
                                (canManageMembers && member.role != GroupMemberRole.OWNER || member.role == GroupMemberRole.MEMBER)
                            GroupMemberRow(
                                member = member,
                                canManage = canEdit || canRemove || canBan || canRestrict || promote != null,
                                onPromote = promote?.let { action -> { action(member) } },
                                onEditRestrictions = if (canRestrict) ({ onEditRestrictions(member) }) else null,
                                onBan = if (canBan) ({ onBanMember(member) }) else null,
                                onClick = if (canEdit && member.role != GroupMemberRole.MEMBER) ({ onOpenMemberPermissions(member) }) else null,
                                onSetRole = if (canManageMembers && canEdit && member.role == GroupMemberRole.ADMIN) ({ role -> onSetMemberRole(member.id, role) }) else null,
                                onRemove = if (canRemove) ({ onRemoveMember(member.id) }) else null,
                                onOpenProfile = when {
                                    onUnbanMember != null -> { { onUnbanMember(member) } }
                                    canEdit && (adminsOnly || member.id == viewerId) -> { { onOpenMemberPermissions(member) } }
                                    else -> onOpenMemberProfile?.let { open -> { open(member) } }
                                }
                            )
                            if (idx < list.lastIndex) {
                                HorizontalDivider(
                                    color = scheme.divider,
                                    thickness = 0.5.dp,
                                    modifier = Modifier.padding(start = 72.dp)
                                )
                            }
                        }
                    }
                }
            }

            AnonGramGlassHeaderColumn(
                hazeState = hazeState,
                glassBlurEnabled = glassBlurEnabled,
                scrollFraction = headerScrollFraction,
                modifier = Modifier.align(Alignment.TopCenter)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .safeStatusBarPadding()
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .settingsGlassPill(hazeState, CircleShape, glassBlurEnabled)
                            .clickable {
                                if (isSearchOpen) {
                                    isSearchOpen = false
                                    searchQuery = ""
                                } else {
                                    onBack()
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = strings.back,
                            tint = scheme.textPrimary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        androidx.compose.animation.AnimatedVisibility(
                            visible = !isSearchOpen,
                            enter = androidx.compose.animation.fadeIn(),
                            exit = androidx.compose.animation.fadeOut()
                        ) {
                            Text(
                                text = when { bannedOnly -> strings.groupBannedMembers; adminsOnly -> strings.administrators; else -> strings.members },
                                color = scheme.textPrimary,
                                fontSize = 19.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        androidx.compose.animation.AnimatedVisibility(
                            visible = isSearchOpen,
                            enter = androidx.compose.animation.expandHorizontally(expandFrom = Alignment.End) + androidx.compose.animation.fadeIn(),
                            exit = androidx.compose.animation.shrinkHorizontally(shrinkTowards = Alignment.End) + androidx.compose.animation.fadeOut()
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(40.dp)
                                    .clip(RoundedCornerShape(20.dp))
                                    .background(scheme.surface.copy(alpha = 0.9f))
                                    .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                                    .padding(horizontal = 14.dp),
                                contentAlignment = Alignment.CenterStart
                            ) {
                                if (searchQuery.isEmpty()) {
                                    Text(text = strings.search, color = scheme.textMuted, fontSize = 14.sp)
                                }
                                androidx.compose.foundation.text.BasicTextField(
                                    value = searchQuery,
                                    onValueChange = { searchQuery = it },
                                    singleLine = true,
                                    textStyle = androidx.compose.ui.text.TextStyle(color = scheme.textPrimary, fontSize = 14.sp),
                                    cursorBrush = androidx.compose.ui.graphics.SolidColor(scheme.accent),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    if (!isSearchOpen) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .settingsGlassPill(hazeState, CircleShape, glassBlurEnabled)
                                .clickable { isSearchOpen = true },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Search,
                                contentDescription = strings.search,
                                tint = scheme.textPrimary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    } else if (searchQuery.isNotEmpty()) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .settingsGlassPill(hazeState, CircleShape, glassBlurEnabled)
                                .clickable { searchQuery = "" },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = null,
                                tint = scheme.textPrimary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}
