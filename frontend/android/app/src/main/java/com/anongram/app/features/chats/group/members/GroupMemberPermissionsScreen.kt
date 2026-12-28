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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material3.DropdownMenu
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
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
import com.anongram.app.features.chats.group.domain.GroupPermissionsUi
import com.anongram.app.features.chats.group.domain.PendingGroupAdminPermission
import com.anongram.app.features.chats.group.i18n.GroupI18n
import com.anongram.app.features.profile.avatar.ProfileAvatar
import com.anongram.app.features.profile.avatar.ProfileAvatarView
import com.anongram.app.features.settings.animations.data.AnimationsSettingsStore
import com.anongram.app.features.settings.common.ui.settingsGlassPill
import com.anongram.app.features.wallpapers.ui.WallpaperBackground
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.launch

/**
 * Экран прав и тега конкретного участника группы:
 * - Карточка участника сверху;
 * - Переключатели «Пользователю разрешено:»;
 * - Живое превью сообщения с тегом поверх актуальных обоев группы [WallpaperBackground] + поле ввода тега;
 * - Кнопка «Удалить из группы» (если не владелец).
 */
@Composable
fun GroupMemberPermissionsScreen(
    group: GroupDetailsUi,
    member: GroupMemberUi,
    isViewerOwner: Boolean = false,
    promoteToAdminMode: Boolean = false,
    actingAdminGrants: GroupPermissionsUi? = null,
    editingOwnTag: Boolean = false,
    editRestrictionsOnly: Boolean = false,
    onSave: suspend (permissions: GroupPermissionsUi?, customTag: String?, tagColor: Int) -> Result<Unit>,
    onBan: (() -> Unit)? = null,
    onTransferOwnership: () -> Unit = {},
    onDemote: (() -> Unit)? = null,
    onRemoveFromGroup: () -> Unit,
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

    val editingAdmin = !editRestrictionsOnly && (promoteToAdminMode || member.role != GroupMemberRole.MEMBER)
    val canEditTag = editingOwnTag || isViewerOwner && (editRestrictionsOnly || promoteToAdminMode)
    val defaultAdminRights = actingAdminGrants?.copy(pendingAdminPermissions = emptySet())
        ?: GroupPermissionsUi(removeMembers = true, moderateMessages = true, editGreeting = true,
            banMembers = true, appointAdmins = true)
    val canSave = isViewerOwner || actingAdminGrants != null || editingOwnTag
    val saveScope = androidx.compose.runtime.rememberCoroutineScope()
    var saving by remember(member.id) { mutableStateOf(false) }
    var perms by remember(member.id, editingAdmin) {
        mutableStateOf(if (promoteToAdminMode) defaultAdminRights else if (editingAdmin) member.adminPermissions
            ?: GroupPermissionsUi(addMembers = false, changeGroupInfo = false, pinMessages = false)
        else member.customPermissions ?: group.permissions)
    }
    var hasCustomPerms by remember(member.id, editingAdmin) {
        mutableStateOf(editingAdmin || member.customPermissions != null)
    }
    var mediaExpanded by remember { mutableStateOf(true) }
    var tag by remember(member.id, promoteToAdminMode) {
        mutableStateOf(member.customTag.orEmpty())
    }
    var tagColor by remember(member.id) { mutableStateOf(member.tagColor) }
    var showTransferConfirm by remember { mutableStateOf(false) }
    var showInheritedPermission by remember { mutableStateOf(false) }
    var showPalette by remember(member.id) { mutableStateOf(false) }
    val defaultRoleTag = when {
        promoteToAdminMode -> strings.roleAdmin.lowercase()
        member.role == GroupMemberRole.OWNER -> strings.roleOwner.lowercase()
        member.role == GroupMemberRole.ADMIN -> strings.roleAdmin.lowercase()
        else -> ""
    }
    val previewTag = tag.trim().ifBlank { defaultRoleTag }
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()

    AnonGramScreenSurface(applySystemBarsPadding = false, modifier = modifier.fillMaxSize()) {
        Box(modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .hazeSource(hazeState),
                contentPadding = PaddingValues(top = statusBarTop + 88.dp, bottom = 44.dp, start = 14.dp, end = 14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // Карточка участника
                item(key = "member_card") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(20.dp))
                            .background(scheme.card)
                            .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .background(scheme.accent.copy(alpha = 0.22f)),
                            contentAlignment = Alignment.Center
                        ) {
                            if (!member.avatarUri.isNullOrBlank()) {
                                ProfileAvatarView(
                                    avatar = ProfileAvatar.Photo(uriString = member.avatarUri),
                                    displayName = member.name,
                                    modifier = Modifier.fillMaxSize()
                                )
                            } else {
                                Text(
                                    text = member.name.take(1).uppercase(),
                                    color = scheme.accent,
                                    fontSize = 18.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                        Spacer(Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = member.name,
                                color = scheme.textPrimary,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = if (member.isOnline) strings.online else strings.lastSeenRecently,
                                color = if (member.isOnline) scheme.accent else scheme.textSecondary,
                                fontSize = 13.sp
                            )
                        }
                    }
                }

                // Превью сообщения с тегом на актуальных обоях группы + ввод тега
                // Переключатели прав
                item(key = "perms_card") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(20.dp))
                            .background(scheme.card)
                            .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                    ) {
                        Text(
                            text = if (editingAdmin) strings.adminPermissionsHeader else strings.memberPermissionsHeader,
                            color = scheme.accent,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(start = 16.dp, top = 14.dp, bottom = 4.dp)
                        )
                        if (editingAdmin) {
                            AdminPermissionRows(
                                permissions = if (member.role == GroupMemberRole.OWNER) {
                                    GroupPermissionsUi(removeMembers = true, moderateMessages = true, editGreeting = true, banMembers = true, appointAdmins = true)
                                } else perms,
                                inheritedPermissions = member.customPermissions ?: group.permissions,
                                enabled = !saving && (!editingOwnTag || isViewerOwner && member.role != GroupMemberRole.OWNER),
                                viewerGrants = actingAdminGrants,
                                onInherited = { showInheritedPermission = true },
                                onChange = { perms = it }
                            )
                        } else {
                        MemberPermSwitch(strings.permSendText, perms.sendText) {
                            hasCustomPerms = true
                            perms = perms.copy(sendText = it)
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { mediaExpanded = !mediaExpanded }
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = strings.permSendMedia,
                                color = scheme.textPrimary,
                                fontSize = 15.sp
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "${perms.mediaEnabledCount}/10",
                                color = scheme.textSecondary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Icon(
                                imageVector = if (mediaExpanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                                contentDescription = null,
                                tint = scheme.textSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.weight(1f))
                            Switch(
                                checked = perms.mediaEnabledCount > 0,
                                onCheckedChange = {
                                    hasCustomPerms = true
                                    perms = perms.withAllMedia(it)
                                },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = scheme.onAccent,
                                    checkedTrackColor = scheme.accent,
                                    uncheckedThumbColor = scheme.textSecondary,
                                    uncheckedTrackColor = scheme.surface
                                )
                            )
                        }
                        AnimatedVisibility(visible = mediaExpanded) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(scheme.surface.copy(alpha = 0.45f))
                                    .padding(start = 16.dp)
                            ) {
                                MemberPermSwitch(strings.permPhotos, perms.sendPhotos) { hasCustomPerms = true; perms = perms.copy(sendPhotos = it) }
                                MemberPermSwitch(strings.permVideos, perms.sendVideos) { hasCustomPerms = true; perms = perms.copy(sendVideos = it) }
                                MemberPermSwitch(strings.permStickersGifs, perms.sendStickersAndGifs) { hasCustomPerms = true; perms = perms.copy(sendStickersAndGifs = it) }
                                MemberPermSwitch(strings.permMusic, perms.sendMusic) { hasCustomPerms = true; perms = perms.copy(sendMusic = it) }
                                MemberPermSwitch(strings.permFiles, perms.sendFiles) { hasCustomPerms = true; perms = perms.copy(sendFiles = it) }
                                MemberPermSwitch(strings.permVoice, perms.sendVoiceMessages) { hasCustomPerms = true; perms = perms.copy(sendVoiceMessages = it) }
                                MemberPermSwitch(strings.permVideoMessages, perms.sendVideoMessages) { hasCustomPerms = true; perms = perms.copy(sendVideoMessages = it) }
                                MemberPermSwitch(strings.permEmbedLinks, perms.embedLinks) { hasCustomPerms = true; perms = perms.copy(embedLinks = it) }
                                MemberPermSwitch(strings.permPolls, perms.sendPolls) { hasCustomPerms = true; perms = perms.copy(sendPolls = it) }
                                MemberPermSwitch(strings.permContactsGeo, perms.sendContactsAndGeo) { hasCustomPerms = true; perms = perms.copy(sendContactsAndGeo = it) }
                            }
                        }
                        MemberPermSwitch(strings.permAddMembers, perms.addMembers) { hasCustomPerms = true; perms = perms.copy(addMembers = it) }
                        MemberPermSwitch(strings.permPinMessages, perms.pinMessages) { hasCustomPerms = true; perms = perms.copy(pinMessages = it) }
                        MemberPermSwitch(strings.permChangeOwnTag, perms.changeOwnTag) { hasCustomPerms = true; perms = perms.copy(changeOwnTag = it) }
                        MemberPermSwitch(strings.permChangeGroupInfo, perms.changeGroupInfo) { hasCustomPerms = true; perms = perms.copy(changeGroupInfo = it) }
                        MemberPermSwitch(strings.permRestrictCopyForward, perms.restrictCopyForward) { hasCustomPerms = true; perms = perms.copy(restrictCopyForward = it) }
                        MemberPermSwitch(strings.permBlockScreenshots, perms.blockScreenshots) { hasCustomPerms = true; perms = perms.copy(blockScreenshots = it) }
                        if (hasCustomPerms) {
                            HorizontalDivider(color = scheme.divider, thickness = 0.5.dp, modifier = Modifier.padding(horizontal = 16.dp))
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        hasCustomPerms = false
                                        perms = group.permissions
                                    }
                                    .padding(horizontal = 16.dp, vertical = 14.dp)
                            ) {
                                Text(
                                    text = strings.resetCustomPermissions,
                                    color = scheme.accent,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }
                        }
                    }
                }

                if (canEditTag) item(key = "tag_preview_card") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(20.dp))
                                .background(scheme.card)
                                .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                        ) {
                            // Превью поверх актуальных обоев группы
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(106.dp)
                            ) {
                                WallpaperBackground(
                                    chatId = group.groupId,
                                    modifier = Modifier.matchParentSize()
                                )
                                Row(
                                    modifier = Modifier
                                        .align(Alignment.CenterStart)
                                        .padding(horizontal = 14.dp),
                                    verticalAlignment = Alignment.Top
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .padding(top = 2.dp)
                                            .size(34.dp)
                                            .clip(CircleShape)
                                            .background(scheme.accent.copy(alpha = 0.26f)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        if (!member.avatarUri.isNullOrBlank()) {
                                            ProfileAvatarView(
                                                avatar = ProfileAvatar.Photo(uriString = member.avatarUri),
                                                displayName = member.name,
                                                modifier = Modifier.fillMaxSize()
                                            )
                                        } else {
                                            Text(
                                                text = member.name.take(1).uppercase(),
                                                color = scheme.accent,
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    Column(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(16.dp))
                                            .background(scheme.incomingBubbleBg)
                                            .border(0.6.dp, scheme.incomingBubbleBorder, RoundedCornerShape(16.dp))
                                            .padding(horizontal = 12.dp, vertical = 8.dp)
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(
                                                text = member.name,
                                                color = scheme.accent,
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                            if (previewTag.isNotBlank()) {
                                                Spacer(Modifier.width(12.dp))
                                                Text(
                                                    text = previewTag,
                                                    color = groupTagColor(tagColor),
                                                    fontSize = 12.sp,
                                                    fontWeight = FontWeight.Medium
                                                )
                                            }
                                        }
                                        Spacer(Modifier.height(2.dp))
                                        Text(
                                            text = strings.memberTagPreviewSample,
                                            color = scheme.incomingText,
                                            fontSize = 13.sp
                                        )
                                    }
                                }
                            }

                            HorizontalDivider(color = scheme.divider, thickness = 0.6.dp)

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(modifier = Modifier.weight(1f)) {
                                    if (tag.isEmpty()) {
                                        Text(
                                            text = strings.memberTagPlaceholder,
                                            color = scheme.textMuted,
                                            fontSize = 15.sp
                                        )
                                    }
                                    BasicTextField(
                                        value = tag,
                                        readOnly = !canEditTag,
                                        onValueChange = {
                                            val count = it.codePointCount(0, it.length).coerceAtMost(24)
                                            tag = it.substring(0, it.offsetByCodePoints(0, count))
                                        },
                                        singleLine = true,
                                        textStyle = TextStyle(color = scheme.textPrimary, fontSize = 15.sp),
                                        cursorBrush = SolidColor(scheme.accent),
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                                if (canEditTag && tag.isNotEmpty()) {
                                    Icon(
                                        imageVector = Icons.Outlined.DeleteOutline,
                                        contentDescription = null,
                                        tint = scheme.textSecondary,
                                        modifier = Modifier
                                            .size(20.dp)
                                            .clickable { tag = "" }
                                    )
                                }
                            }
                        }

                        Text(
                            text = strings.memberTagFooter,
                            color = scheme.textSecondary,
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                            modifier = Modifier.padding(horizontal = 10.dp)
                        )
                    }
                }

                if (onBan != null && !promoteToAdminMode) {
                    item(key = "ban_btn") {
                        MemberPermissionAction(strings.banFromGroup, MaterialTheme.colorScheme.error, onBan)
                    }
                }
                if (isViewerOwner && member.role != GroupMemberRole.OWNER && !promoteToAdminMode && !editRestrictionsOnly) {
                    if (onDemote != null) {
                        item(key = "demote_btn") {
                            MemberPermissionAction(strings.revokeAdmin, MaterialTheme.colorScheme.error) {
                                onDemote()
                                onBack()
                            }
                        }
                    }
                    item(key = "remove_btn") {
                        MemberPermissionAction(strings.removeFromGroup, MaterialTheme.colorScheme.error) {
                            onRemoveFromGroup()
                            onBack()
                        }
                    }
                    item(key = "transfer_ownership_btn") {
                        MemberPermissionAction(strings.transferOwnership, scheme.accent) {
                            showTransferConfirm = true
                        }
                    }
                }
            }

            // Топбар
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
                    if (canEditTag && canSave) {
                        Box {
                            androidx.compose.material3.IconButton(onClick = { showPalette = !showPalette }) {
                                Icon(Icons.Outlined.Palette, strings.adminPaletteDescription, tint = groupTagColor(tagColor))
                            }
                            AdminTagPalette(
                                expanded = showPalette,
                                selectedColor = tagColor,
                                onDismiss = { showPalette = false },
                                onSelect = { selected ->
                                    tagColor = selected
                                    showPalette = false
                                }
                            )
                        }
                    }
                    Text(
                        text = when {
                            member.role == GroupMemberRole.OWNER -> strings.ownerPermissionsTitle
                            editingAdmin -> strings.adminPermissionsTitle
                            else -> strings.memberPermissionsTitle
                        },
                        color = scheme.textPrimary,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 12.dp)
                    )
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(22.dp))
                            .background(scheme.accent)
                            .clickable(enabled = canSave && !saving) {
                                val resolvedTag = tag.trim().takeIf { it.isNotBlank() }
                                saving = true
                                saveScope.launch {
                                    val result = onSave(if (hasCustomPerms && !editingOwnTag) perms else null, resolvedTag, tagColor)
                                    saving = false
                                    if (result.isSuccess) {
                                        if (!promoteToAdminMode) onBack()
                                    } else {
                                        com.anongram.app.core.ui.AnonToastController.show(strings.groupMemberUpdateFailed)
                                    }
                                }
                            }
                            .padding(horizontal = 18.dp, vertical = 9.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = strings.save,
                            color = scheme.onAccent,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
    }

    if (showInheritedPermission) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { showInheritedPermission = false },
            containerColor = scheme.card,
            titleContentColor = scheme.textPrimary,
            textContentColor = scheme.textSecondary,
            title = { Text(strings.adminInheritedRightTitle) },
            text = { Text(strings.adminInheritedRightMessage) },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = { showInheritedPermission = false }) {
                    Text(strings.cancel, color = scheme.accent)
                }
            }
        )
    }

    if (showTransferConfirm) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { showTransferConfirm = false },
            containerColor = scheme.card,
            titleContentColor = scheme.textPrimary,
            textContentColor = scheme.textSecondary,
            title = { Text(strings.transferOwnershipConfirmTitle) },
            text = { Text(strings.transferOwnershipConfirmMsg) },
            confirmButton = {
                androidx.compose.material3.TextButton(
                    onClick = {
                        showTransferConfirm = false
                        onTransferOwnership()
                        onBack()
                    }
                ) {
                    Text(strings.transferOwnership, color = scheme.accent)
                }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { showTransferConfirm = false }) {
                    Text(strings.cancel, color = scheme.textSecondary)
                }
            }
        )
    }
}

@Composable
private fun AdminPermissionRows(
    permissions: GroupPermissionsUi,
    inheritedPermissions: GroupPermissionsUi,
    enabled: Boolean,
    viewerGrants: GroupPermissionsUi?,
    onInherited: () -> Unit,
    onChange: (GroupPermissionsUi) -> Unit
) {
    val strings = GroupI18n.current
    MemberPermSwitch(strings.permChangeGroupInfo, permissions.changeGroupInfo || inheritedPermissions.changeGroupInfo,
        enabled = enabled && !inheritedPermissions.changeGroupInfo && viewerGrants?.changeGroupInfo != false,
        onInherited = onInherited.takeIf { enabled && inheritedPermissions.changeGroupInfo }
    ) { onChange(permissions.copy(changeGroupInfo = it)) }
    MemberPermSwitch(strings.adminDeleteMessagesRight, permissions.moderateMessages, enabled = enabled && viewerGrants?.moderateMessages != false) {
        onChange(permissions.copy(moderateMessages = it))
    }
    MemberPermSwitch(strings.adminBanMembersRight, permissions.banMembers, enabled = enabled && viewerGrants?.banMembers != false) {
        onChange(permissions.copy(banMembers = it))
    }
    MemberPermSwitch(strings.adminRemoveMembersRight, permissions.removeMembers, enabled = enabled && viewerGrants?.removeMembers != false) {
        onChange(permissions.copy(removeMembers = it))
    }
    MemberPermSwitch(strings.adminInviteLinksRight, permissions.addMembers, enabled = enabled && viewerGrants?.addMembers != false) {
        onChange(permissions.copy(addMembers = it))
    }
    MemberPermSwitch(strings.permPinMessages, permissions.pinMessages || inheritedPermissions.pinMessages,
        enabled = enabled && !inheritedPermissions.pinMessages && viewerGrants?.pinMessages != false,
        onInherited = onInherited.takeIf { enabled && inheritedPermissions.pinMessages }
    ) { onChange(permissions.copy(pinMessages = it)) }
    PendingAdminPermissionRow(PendingGroupAdminPermission.EDIT_MEMBER_TAGS, strings.adminEditTagsRight, permissions, false, onChange)
    MemberPermSwitch(strings.adminGreetingsRight, permissions.editGreeting, enabled = enabled && viewerGrants?.editGreeting != false) {
        onChange(permissions.copy(editGreeting = it))
    }
    PendingAdminPermissionRow(PendingGroupAdminPermission.MANAGE_BROADCASTS, strings.adminBroadcastsRight, permissions, false, onChange)
    MemberPermSwitch(strings.adminAppointRight, permissions.appointAdmins, enabled = enabled && viewerGrants?.appointAdmins != false) {
        onChange(permissions.copy(appointAdmins = it))
    }
    PendingAdminPermissionRow(PendingGroupAdminPermission.ANONYMOUS_ADMIN, strings.adminAnonymousRight, permissions, false, onChange)
}

@Composable
private fun PendingAdminPermissionRow(
    permission: PendingGroupAdminPermission,
    label: String,
    permissions: GroupPermissionsUi,
    enabled: Boolean,
    onChange: (GroupPermissionsUi) -> Unit
) {
    val pending = permissions.pendingAdminPermissions
    MemberPermSwitch(label, permission in pending, enabled = enabled, subtitle = GroupI18n.current.adminFutureRight) {
        onChange(permissions.copy(pendingAdminPermissions = if (it) pending + permission else pending - permission))
    }
}

@Composable
private fun AdminTagPalette(
    expanded: Boolean,
    selectedColor: Int,
    onDismiss: () -> Unit,
    onSelect: (Int) -> Unit
) {
    val scheme = LocalAnonGramScheme.current
    val strings = GroupI18n.current
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(24.dp),
        containerColor = scheme.card
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(strings.memberTagColor, color = scheme.textPrimary, fontWeight = FontWeight.SemiBold)
            for (choices in (-1..5).chunked(4)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (choice in choices) {
                        val tone = groupTagColor(choice)
                        Box(
                            modifier = Modifier.size(44.dp).clip(CircleShape)
                                .background(tone.copy(alpha = 0.84f))
                                .border(if (choice == selectedColor) 2.dp else 0.5.dp, scheme.textPrimary, CircleShape)
                                .clickable(onClickLabel = if (choice == -1) strings.adminTagUseThemeColor else strings.memberTagColor) {
                                    onSelect(choice)
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            if (choice == selectedColor) {
                                Icon(Icons.Rounded.Check, null, tint = scheme.textPrimary, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MemberPermSwitch(
    label: String,
    checked: Boolean,
    enabled: Boolean = true,
    subtitle: String? = null,
    onInherited: (() -> Unit)? = null,
    onCheckedChange: (Boolean) -> Unit
) {
    val scheme = LocalAnonGramScheme.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled || onInherited != null) {
                if (enabled) onCheckedChange(!checked) else onInherited?.invoke()
            }
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(label, color = if (enabled) scheme.textPrimary else scheme.textSecondary, fontSize = 15.sp)
            if (subtitle != null) Text(subtitle, color = scheme.textMuted, fontSize = 12.sp)
        }
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = scheme.onAccent,
                checkedTrackColor = scheme.accent,
                uncheckedThumbColor = scheme.textSecondary,
                uncheckedTrackColor = scheme.surface
            )
        )
    }
}


@Composable
private fun MemberPermissionAction(
    label: String,
    color: androidx.compose.ui.graphics.Color,
    onClick: () -> Unit
) {
    val scheme = LocalAnonGramScheme.current
    val shape = RoundedCornerShape(20.dp)
    Box(
        modifier = Modifier.fillMaxWidth().clip(shape).background(scheme.card)
            .border(0.6.dp, scheme.cardBorder, shape)
            .clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 15.dp)
    ) {
        Text(label, color = color, fontSize = 15.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
internal fun groupTagColor(index: Int): androidx.compose.ui.graphics.Color {
    val scheme = LocalAnonGramScheme.current
    return if (index in 0..5) {
        com.anongram.app.core.theme.AnonGramThemes.rainbowColors.getOrNull(index) ?: scheme.accent
    } else scheme.accent
}
