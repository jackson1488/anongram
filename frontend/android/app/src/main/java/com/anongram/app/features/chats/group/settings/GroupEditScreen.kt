package com.anongram.app.features.chats.group.settings

import android.net.Uri
import android.widget.Toast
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
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.AddAPhoto
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Mood
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.WavingHand
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.AnonGramGlassHeaderColumn
import com.anongram.app.core.ui.AnonGramScreenSurface
import com.anongram.app.core.ui.safeStatusBarPadding
import com.anongram.app.features.chats.group.data.GroupAvatarStore
import com.anongram.app.features.chats.group.domain.ChatHistoryVisibility
import com.anongram.app.features.chats.group.domain.GroupDetailsUi
import com.anongram.app.features.chats.group.domain.GroupMemberRole
import com.anongram.app.features.chats.group.domain.GroupReactionsMode
import com.anongram.app.features.chats.group.domain.GroupType
import com.anongram.app.features.chats.group.i18n.GroupI18n
import com.anongram.app.features.profile.avatar.ProfileAvatar
import com.anongram.app.features.profile.avatar.ProfileAvatarEditorScreen
import com.anongram.app.features.profile.avatar.ProfileAvatarPickerScreen
import com.anongram.app.features.profile.avatar.ProfileAvatarView
import com.anongram.app.features.settings.animations.data.AnimationsSettingsStore
import com.anongram.app.features.settings.common.ui.settingsGlassPill
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource

/**
 * Экран редактирования группы «Изменить» (по референсу).
 */
@Composable
fun GroupEditScreen(
    group: GroupDetailsUi,
    onSaveInfo: (title: String, description: String) -> Unit,
    onToggleHistoryVisibility: () -> Unit,
    onToggleTopics: (Boolean) -> Unit,
    onCycleReactions: () -> Unit,
    onToggleGreeting: () -> Unit,
    onOpenChatEvents: () -> Unit = {},
    onOpenGroupType: () -> Unit,
    onOpenEncryption: () -> Unit,
    onOpenPermissions: () -> Unit,
    onOpenAppearance: () -> Unit = {},
    onOpenInviteLinks: () -> Unit,
    onOpenAdmins: () -> Unit,
    onOpenMembers: () -> Unit,
    onOpenRecentActions: () -> Unit = {},
    onOpenJoinRequests: () -> Unit = {},
    onDeleteAndLeave: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scheme = LocalAnonGramScheme.current
    val strings = GroupI18n.current
    val animState by AnimationsSettingsStore.state.collectAsState()
    val glassBlurEnabled = animState.glassBlurEnabled
    val hazeState = remember { HazeState() }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    val headerScrollFraction by remember {
        androidx.compose.runtime.derivedStateOf {
            if (listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 8) 1f else 0f
        }
    }

    val allAvatars by GroupAvatarStore.avatarsByGroup.collectAsState()
    val primaryAvatar = remember(allAvatars, group.groupId) {
        GroupAvatarStore.primaryAvatarFor(group.groupId)
    }

    var title by remember(group.groupId) { mutableStateOf(group.title) }
    var description by remember(group.groupId) { mutableStateOf(group.description) }
    var showAvatarPicker by remember { mutableStateOf(false) }
    var pendingMedia by remember { mutableStateOf<Triple<Uri, Boolean, Long>?>(null) }

    val adminCount = remember(group.members) {
        group.members.count { it.role == GroupMemberRole.OWNER || it.role == GroupMemberRole.ADMIN }
    }
    val myPublicId = remember {
        com.anongram.app.features.auth.data.crypto.KeystoreVault(context).loadIdentity()?.publicId?.trim()?.lowercase().orEmpty()
    }
    val myRole = remember(group.members, myPublicId) {
        group.members.firstOrNull {
            it.id.trim().lowercase().removePrefix("dm_") == myPublicId
        }?.role ?: if (group.members.firstOrNull()?.id == "self_owner") GroupMemberRole.OWNER else GroupMemberRole.MEMBER
    }
    val isViewerOwner = myRole == GroupMemberRole.OWNER
    val canEditInfo = isViewerOwner || (group.members.any { it.id.equals(myPublicId, ignoreCase = true) } &&
        com.anongram.app.features.chats.group.data.DbGroupRepository.effectivePermissionsFor(group, myPublicId).changeGroupInfo)
    val reactionsLabel = when (group.reactionsMode) {
        GroupReactionsMode.ALL -> strings.reactionsAll
        GroupReactionsMode.SOME -> strings.reactionsSome
        GroupReactionsMode.OFF -> strings.reactionsOff
    }

    val statusBarTop = androidx.compose.foundation.layout.WindowInsets.safeDrawing
        .only(androidx.compose.foundation.layout.WindowInsetsSides.Top)
        .asPaddingValues()
        .calculateTopPadding()
    AnonGramScreenSurface(applySystemBarsPadding = false, modifier = modifier.fillMaxSize()) {
        Box(modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .hazeSource(hazeState),
                contentPadding = PaddingValues(top = statusBarTop + 82.dp, bottom = 44.dp, start = 14.dp, end = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (canEditInfo) {
                // Карточка 1: Аватар + Название + Выбрать фото + Описание
                item(key = "card_identity") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(20.dp))
                            .background(scheme.card)
                            .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(56.dp)
                                    .clip(CircleShape)
                                    .background(scheme.accent)
                                    .then(if (canEditInfo) Modifier.clickable { showAvatarPicker = true } else Modifier),
                                contentAlignment = Alignment.Center
                            ) {
                                if (primaryAvatar !is ProfileAvatar.None) {
                                    ProfileAvatarView(
                                        avatar = primaryAvatar,
                                        displayName = title.ifBlank { "G" },
                                        modifier = Modifier.size(56.dp)
                                    )
                                } else {
                                    Text(
                                        text = title.take(1).uppercase().ifBlank { "G" },
                                        color = scheme.onAccent,
                                        fontSize = 24.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                            Spacer(Modifier.width(14.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box(modifier = Modifier.weight(1f)) {
                                        if (title.isEmpty()) {
                                            Text(
                                                text = strings.groupNamePlaceholder,
                                                color = scheme.textMuted,
                                                fontSize = 16.sp
                                            )
                                        }
                                        BasicTextField(
                                            value = title,
                                            onValueChange = { if (canEditInfo) title = it.take(128) },
                                            readOnly = !canEditInfo,
                                            singleLine = true,
                                            textStyle = TextStyle(
                                                color = scheme.textPrimary,
                                                fontSize = 16.sp,
                                                fontWeight = FontWeight.Medium
                                            ),
                                            cursorBrush = SolidColor(scheme.accent),
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    Icon(
                                        imageVector = Icons.Outlined.Mood,
                                        contentDescription = null,
                                        tint = scheme.textSecondary,
                                        modifier = Modifier.size(21.dp)
                                    )
                                }
                                Spacer(Modifier.height(6.dp))
                                HorizontalDivider(color = scheme.accent, thickness = 1.2.dp)
                            }
                        }

                        if (canEditInfo) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { showAvatarPicker = true }
                                    .padding(horizontal = 16.dp, vertical = 13.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.AddAPhoto,
                                    contentDescription = strings.selectPhoto,
                                    tint = scheme.accent,
                                    modifier = Modifier.size(22.dp)
                                )
                                Spacer(Modifier.width(14.dp))
                                Text(
                                    text = strings.selectPhoto,
                                    color = scheme.accent,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }

                            HorizontalDivider(color = scheme.divider, thickness = 0.6.dp)
                        }

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 14.dp)
                        ) {
                            if (description.isEmpty()) {
                                Text(
                                    text = strings.descriptionOptional,
                                    color = scheme.textMuted,
                                    fontSize = 15.sp
                                )
                            }
                            BasicTextField(
                                value = description,
                                onValueChange = { if (canEditInfo) description = it.take(255) },
                                readOnly = !canEditInfo,
                                textStyle = TextStyle(color = scheme.textPrimary, fontSize = 15.sp),
                                cursorBrush = SolidColor(scheme.accent),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
                }

                if (isViewerOwner) {
                    // Карточка 2: Тип группы, История чата, Темы
                    item(key = "card_type_history") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(20.dp))
                                .background(scheme.card)
                                .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                        ) {
                            GroupSettingRow(
                                icon = Icons.Outlined.Group,
                                title = strings.groupType,
                                trailingValue = if (group.groupType == GroupType.PUBLIC) strings.groupTypePublic else strings.groupTypePrivate,
                                onClick = onOpenGroupType
                            )
                            HorizontalDivider(color = scheme.divider, thickness = 0.5.dp, modifier = Modifier.padding(start = 52.dp))
                            GroupSettingRow(
                                icon = Icons.Outlined.Group,
                                title = strings.encryptionSettings,
                                trailingValue = if (group.encryptionMode == "SENDER_KEYS") strings.senderKeysMode else strings.pairwiseMode,
                                onClick = onOpenEncryption
                            )
                            HorizontalDivider(color = scheme.divider, thickness = 0.5.dp, modifier = Modifier.padding(start = 52.dp))
                            GroupSettingRow(
                                icon = Icons.Outlined.ChatBubbleOutline,
                                title = strings.chatHistory,
                                trailingValue = if (group.historyVisibility == ChatHistoryVisibility.VISIBLE) strings.historyVisible else strings.historyHidden,
                                onClick = onToggleHistoryVisibility
                            )
                            HorizontalDivider(color = scheme.divider, thickness = 0.5.dp, modifier = Modifier.padding(start = 52.dp))
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onToggleTopics(!group.topicsEnabled) }
                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Forum,
                                    contentDescription = null,
                                    tint = scheme.textSecondary,
                                    modifier = Modifier.size(22.dp)
                                )
                                Spacer(Modifier.width(14.dp))
                                Text(
                                    text = strings.topics,
                                    color = scheme.textPrimary,
                                    fontSize = 15.sp,
                                    modifier = Modifier.weight(1f)
                                )
                                Switch(
                                    checked = group.topicsEnabled,
                                    onCheckedChange = onToggleTopics,
                                    colors = SwitchDefaults.colors(
                                        checkedThumbColor = scheme.onAccent,
                                        checkedTrackColor = scheme.accent,
                                        uncheckedThumbColor = scheme.textSecondary,
                                        uncheckedTrackColor = scheme.surface
                                    )
                                )
                            }
                        }

                        Text(
                            text = strings.topicsFooter,
                            color = scheme.textSecondary,
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                            modifier = Modifier.padding(horizontal = 10.dp)
                        )
                    }
                }

                // Карточка 3: Реакции, Приветствие, Разрешения, Пригласительные ссылки, Админы, Участники
                item(key = "card_management") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(20.dp))
                            .background(scheme.card)
                            .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                    ) {
                        GroupSettingRow(
                            icon = Icons.Outlined.FavoriteBorder,
                            title = strings.reactions,
                            trailingValue = reactionsLabel,
                            onClick = onCycleReactions
                        )
                        HorizontalDivider(color = scheme.divider, thickness = 0.5.dp, modifier = Modifier.padding(start = 52.dp))
                        GroupSettingRow(
                            icon = Icons.Outlined.WavingHand,
                            title = strings.greeting,
                            trailingValue = if (group.greetingEnabled) strings.greetingOn else strings.greetingOff,
                            onClick = onToggleGreeting
                        )
                        HorizontalDivider(color = scheme.divider, thickness = 0.5.dp, modifier = Modifier.padding(start = 52.dp))
                        GroupSettingRow(
                            icon = Icons.Outlined.Forum,
                            title = strings.groupChatEventSettings,
                            trailingValue = "",
                            onClick = onOpenChatEvents
                        )
                        HorizontalDivider(color = scheme.divider, thickness = 0.5.dp, modifier = Modifier.padding(start = 52.dp))
                        GroupSettingRow(
                            icon = Icons.Outlined.Key,
                            title = strings.permissions,
                            trailingValue = "${group.permissions.totalEnabledCount}/${group.permissions.totalRulesCount}",
                            onClick = onOpenPermissions
                        )
                        HorizontalDivider(color = scheme.divider, thickness = 0.5.dp, modifier = Modifier.padding(start = 52.dp))
                        GroupSettingRow(
                            icon = Icons.Outlined.Forum,
                            title = strings.appearance,
                            trailingValue = "",
                            onClick = onOpenAppearance
                        )
                        HorizontalDivider(color = scheme.divider, thickness = 0.5.dp, modifier = Modifier.padding(start = 52.dp))
                        GroupSettingRow(
                            icon = Icons.Outlined.Link,
                            title = strings.inviteLinks,
                            trailingValue = group.inviteLinks.size.toString(),
                            onClick = onOpenInviteLinks
                        )
                        HorizontalDivider(color = scheme.divider, thickness = 0.5.dp, modifier = Modifier.padding(start = 52.dp))
                        GroupSettingRow(
                            icon = Icons.Outlined.Shield,
                            title = strings.administrators,
                            trailingValue = adminCount.toString(),
                            onClick = onOpenAdmins
                        )
                        HorizontalDivider(color = scheme.divider, thickness = 0.5.dp, modifier = Modifier.padding(start = 52.dp))
                        GroupSettingRow(
                            icon = Icons.Outlined.Group,
                            title = strings.members,
                            trailingValue = group.members.size.toString(),
                            onClick = onOpenMembers
                        )
                        HorizontalDivider(color = scheme.divider, thickness = 0.5.dp, modifier = Modifier.padding(start = 52.dp))
                        GroupSettingRow(
                            icon = Icons.Outlined.History,
                            title = strings.recentActions,
                            trailingValue = "",
                            onClick = onOpenRecentActions
                        )
                        if (group.joinApprovalRequired || group.pendingJoinRequests.isNotEmpty()) {
                            HorizontalDivider(color = scheme.divider, thickness = 0.5.dp, modifier = Modifier.padding(start = 52.dp))
                            GroupSettingRow(
                                icon = Icons.Outlined.PersonAdd,
                                title = if (com.anongram.app.core.i18n.LanguageSettingsStore.language.collectAsState().value != com.anongram.app.core.i18n.AppLanguage.EN) "Заявки на вступление" else "Join Requests",
                                trailingValue = group.pendingJoinRequests.size.takeIf { it > 0 }?.toString().orEmpty(),
                                onClick = onOpenJoinRequests
                            )
                        }
                    }
                }

                // Карточка 4: Добавить группу в сообщество
                item(key = "card_community") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(20.dp))
                                .background(scheme.card)
                                .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                                .clickable {
                                    Toast.makeText(context, strings.videoChatSoonToast, Toast.LENGTH_SHORT).show()
                                }
                                .padding(horizontal = 16.dp, vertical = 15.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Group,
                                contentDescription = null,
                                tint = scheme.accent,
                                modifier = Modifier.size(22.dp)
                            )
                            Spacer(Modifier.width(14.dp))
                            Text(
                                text = strings.addToCommunity,
                                color = scheme.accent,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                        Text(
                            text = strings.addToCommunityFooter,
                            color = scheme.textSecondary,
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                            modifier = Modifier.padding(horizontal = 10.dp)
                        )
                    }
                }
                } else if (group.recentActionsPublic) {
                    item(key = "card_public_recent") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(20.dp))
                                .background(scheme.card)
                                .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                        ) {
                            GroupSettingRow(
                                icon = Icons.Outlined.History,
                                title = strings.recentActions,
                                trailingValue = "",
                                onClick = onOpenRecentActions
                            )
                        }
                    }
                }

                // Карточка выхода / расформирования: Владелец — «Удалить и покинуть», Админ/Участник — только «Покинуть группу»
                item(key = "card_leave") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(20.dp))
                            .background(scheme.card)
                            .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                            .clickable(onClick = onDeleteAndLeave)
                            .padding(horizontal = 16.dp, vertical = 15.dp)
                    ) {
                        Text(
                            text = if (isViewerOwner) strings.deleteAndLeaveGroup else strings.leaveGroupOnly,
                            color = MaterialTheme.colorScheme.error,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }

            // Топбар: ← | Изменить | Сохранить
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
                    Text(
                        text = strings.editTitle,
                        color = scheme.textPrimary,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 12.dp)
                    )
                    if (canEditInfo) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(22.dp))
                                .background(scheme.accent)
                                .clickable {
                                    onSaveInfo(title.trim().ifBlank { group.title }, description.trim())
                                    onBack()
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

            if (showAvatarPicker) {
                Box(modifier = Modifier.fillMaxSize().zIndex(40f)) {
                    ProfileAvatarPickerScreen(
                        displayName = title.ifBlank { group.title },
                        subtitleText = strings.selectPhoto,
                        onPickMedia = { uri, isVideo, durationMs ->
                            showAvatarPicker = false
                            pendingMedia = Triple(uri, isVideo, durationMs)
                        },
                        onBack = { showAvatarPicker = false }
                    )
                }
            }

            pendingMedia?.let { (uri, isVideo, durationMs) ->
                Box(modifier = Modifier.fillMaxSize().zIndex(50f)) {
                    ProfileAvatarEditorScreen(
                        uri = uri,
                        isVideo = isVideo,
                        initialDurationMs = durationMs,
                        onSaved = { pendingMedia = null },
                        onBack = { pendingMedia = null },
                        onSaveAvatar = { avatar ->
                            GroupAvatarStore.addAvatar(group.groupId, avatar)
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun GroupSettingRow(
    icon: ImageVector,
    title: String,
    trailingValue: String,
    onClick: () -> Unit
) {
    val scheme = LocalAnonGramScheme.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = scheme.textSecondary,
            modifier = Modifier.size(22.dp)
        )
        Spacer(Modifier.width(14.dp))
        Text(
            text = title,
            color = scheme.textPrimary,
            fontSize = 15.sp,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = trailingValue,
            color = scheme.accent,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium
        )
    }
}
