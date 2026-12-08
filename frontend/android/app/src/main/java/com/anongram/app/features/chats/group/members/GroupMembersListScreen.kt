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
    onOpenInviteLinks: () -> Unit = {},
    onOpenMemberPermissions: (GroupMemberUi) -> Unit = {},
    onSetMemberRole: (memberId: String, role: GroupMemberRole) -> Unit,
    onRemoveMember: (memberId: String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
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

    var showPickAdminDialog by remember { mutableStateOf(false) }

    val list = remember(group.members, adminsOnly) {
        if (adminsOnly) group.members.filter { it.role != GroupMemberRole.MEMBER }
        else group.members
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
                contentPadding = PaddingValues(top = statusBarTop + 72.dp, bottom = 36.dp, start = 14.dp, end = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item(key = "list_card") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(20.dp))
                            .background(scheme.card)
                            .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                    ) {
                        if (adminsOnly) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        if (nonAdmins.isNotEmpty()) showPickAdminDialog = true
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
                        } else {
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

                        list.forEachIndexed { idx, member ->
                            GroupMemberRow(
                                member = member,
                                canManage = false,
                                onClick = { onOpenMemberPermissions(member) },
                                onSetRole = { role -> onSetMemberRole(member.id, role) },
                                onRemove = { onRemoveMember(member.id) }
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
                            .clickable(onClick = onBack),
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
                    Text(
                        text = if (adminsOnly) strings.administrators else strings.members,
                        color = scheme.textPrimary,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            if (showPickAdminDialog) {
                AlertDialog(
                    onDismissRequest = { showPickAdminDialog = false },
                    containerColor = scheme.card,
                    shape = RoundedCornerShape(22.dp),
                    title = {
                        Text(
                            text = strings.addAdminTitle,
                            color = scheme.textPrimary,
                            fontWeight = FontWeight.Bold
                        )
                    },
                    text = {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            nonAdmins.forEach { m ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(14.dp))
                                        .clickable {
                                            showPickAdminDialog = false
                                            onSetMemberRole(m.id, GroupMemberRole.ADMIN)
                                        }
                                        .padding(horizontal = 10.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = m.name,
                                        color = scheme.textPrimary,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                }
                            }
                        }
                    },
                    confirmButton = {},
                    dismissButton = {
                        TextButton(onClick = { showPickAdminDialog = false }) {
                            Text(text = strings.cancel, color = scheme.textSecondary)
                        }
                    }
                )
            }
        }
    }
}
