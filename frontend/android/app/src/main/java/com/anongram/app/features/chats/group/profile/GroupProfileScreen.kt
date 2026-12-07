package com.anongram.app.features.chats.group.profile

import android.net.Uri
import android.widget.Toast
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.anongram.app.core.i18n.LanguageSettingsStore
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.AnonGramScreenSurface
import com.anongram.app.features.chats.group.data.GroupAvatarStore
import com.anongram.app.features.chats.group.domain.GroupDetailsUi
import com.anongram.app.features.chats.group.domain.GroupMemberRole
import com.anongram.app.features.chats.group.i18n.GroupI18n
import com.anongram.app.features.chats.group.profile.components.GroupAvatarFullscreenViewer
import com.anongram.app.features.chats.group.profile.components.GroupMemberRow
import com.anongram.app.features.chats.group.profile.components.GroupProfileActionsRow
import com.anongram.app.features.chats.group.profile.components.GroupProfileHeader
import com.anongram.app.features.chats.messages.domain.ChatMessage
import com.anongram.app.features.chats.user_profile.api.extractProfileBuckets
import com.anongram.app.features.chats.user_profile.i18n.UserProfileI18n
import com.anongram.app.features.chats.user_profile.ui.UserProfileAudioRow
import com.anongram.app.features.chats.user_profile.ui.UserProfileFileRow
import com.anongram.app.features.chats.user_profile.ui.UserProfileLinkRow
import com.anongram.app.features.chats.user_profile.ui.UserProfileMediaGridRow
import com.anongram.app.features.profile.avatar.ProfileAvatarEditorScreen
import com.anongram.app.features.profile.avatar.ProfileAvatarPickerScreen
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.launch

private enum class GroupProfileTab {
    MEMBERS,
    MEDIA,
    SAVED,
    FILES,
    LINKS,
    AUDIO,
    VOICE,
    GIF
}

/**
 * Экран профиля группы:
 * - 3-стадийный [GroupProfileHeader] с растягиванием фото по свайпу вниз и мульти-аватарами;
 * - 4 стеклянные плитки действий (`Чат`, `Звук`, `Видеочат`, `Покинуть`);
 * - Базовая панель вкладок в порядке: Участники -> Медиа -> Файлы -> Ссылки -> Музыка -> Голосовые (+ GIF),
 *   где все базовые разделы всегда доступны, даже если медиа ещё нет.
 */
@Composable
fun GroupProfileScreen(
    group: GroupDetailsUi,
    messages: List<ChatMessage>,
    onBack: () -> Unit,
    onOpenChat: () -> Unit,
    onOpenEdit: () -> Unit,
    onOpenAddMembers: () -> Unit,
    onOpenInviteLinks: () -> Unit,
    onToggleMute: () -> Unit,
    onMuteForever: () -> Unit,
    onSetMemberRole: (memberId: String, role: GroupMemberRole) -> Unit,
    onRemoveMember: (memberId: String) -> Unit,
    onLeaveGroup: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scheme = LocalAnonGramScheme.current
    val strings = GroupI18n.current
    val appLang by LanguageSettingsStore.language.collectAsState()
    val userProfileStrings = UserProfileI18n.forLanguage(appLang)
    val hazeState = remember { HazeState() }

    val allGroupAvatarsMap by GroupAvatarStore.avatarsByGroup.collectAsState()
    val avatars = remember(allGroupAvatarsMap, group.groupId) {
        GroupAvatarStore.avatarsFor(group.groupId)
    }

    var isHeroExpanded by remember { mutableStateOf(false) }
    var fullscreenIndex by remember { mutableStateOf<Int?>(null) }
    var showLeaveDialog by remember { mutableStateOf(false) }
    var showAvatarPicker by remember { mutableStateOf(false) }
    var pendingMedia by remember { mutableStateOf<Triple<Uri, Boolean, Long>?>(null) }

    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val pullProgress = remember { Animatable(0f) }
    val density = LocalDensity.current
    val pullThresholdPx = with(density) { 120.dp.toPx() }
    var lockPullUntilRelease by remember { mutableStateOf(false) }
    val hasRealAvatar by rememberUpdatedState(avatars.isNotEmpty())
    val currentHeroExpanded by rememberUpdatedState(isHeroExpanded)
    val currentFullscreen by rememberUpdatedState(fullscreenIndex != null)

    val pullDownNestedScroll = remember(pullThresholdPx) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput || currentFullscreen) return Offset.Zero
                val atTop = listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0
                if (hasRealAvatar && currentHeroExpanded && available.y < -12f && !lockPullUntilRelease) {
                    isHeroExpanded = false
                    lockPullUntilRelease = true
                    scope.launch { pullProgress.snapTo(0f) }
                    return Offset.Zero
                }
                if (hasRealAvatar && atTop && available.y > 0f && !lockPullUntilRelease) {
                    val next = (pullProgress.value + available.y / pullThresholdPx).coerceIn(0f, 1.2f)
                    scope.launch { pullProgress.snapTo(next) }
                    if (!currentHeroExpanded && next >= 0.65f) {
                        isHeroExpanded = true
                        lockPullUntilRelease = true
                        scope.launch { pullProgress.animateTo(0f, spring(dampingRatio = 0.88f, stiffness = 260f)) }
                    } else if (currentHeroExpanded && next >= 0.55f) {
                        fullscreenIndex = 0
                        lockPullUntilRelease = true
                        scope.launch { pullProgress.animateTo(0f, spring(dampingRatio = 0.88f, stiffness = 260f)) }
                    }
                    return Offset(0f, available.y)
                }
                return Offset.Zero
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                lockPullUntilRelease = false
                if (pullProgress.value > 0f) {
                    scope.launch { pullProgress.animateTo(0f, spring(dampingRatio = 0.88f, stiffness = 260f)) }
                }
                return Velocity.Zero
            }
        }
    }

    val buckets = remember(messages) { extractProfileBuckets(messages) }
    val tabs = remember(buckets) {
        buildList {
            add(GroupProfileTab.MEMBERS)
            add(GroupProfileTab.MEDIA)
            add(GroupProfileTab.SAVED)
            add(GroupProfileTab.FILES)
            add(GroupProfileTab.LINKS)
            add(GroupProfileTab.AUDIO)
            add(GroupProfileTab.VOICE)
            if (buckets.gifs.isNotEmpty()) add(GroupProfileTab.GIF)
        }
    }
    var selectedTab by remember { mutableStateOf(GroupProfileTab.MEMBERS) }

    AnonGramScreenSurface(applySystemBarsPadding = false, modifier = modifier.fillMaxSize()) {
        Box(modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .nestedScroll(pullDownNestedScroll)
                    .hazeSource(hazeState),
                contentPadding = PaddingValues(bottom = 48.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item(key = "header") {
                    val heroVisible = (isHeroExpanded || pullProgress.value > 0.35f) && avatars.isNotEmpty()
                    Box(modifier = Modifier.fillMaxWidth()) {
                        GroupProfileHeader(
                            title = group.title,
                            membersCountText = strings.membersCount(group.members.size),
                            avatars = avatars,
                            isHeroExpanded = isHeroExpanded,
                            expandProgress = pullProgress.value,
                            hazeState = hazeState,
                            onToggleHero = { isHeroExpanded = !isHeroExpanded },
                            onOpenFullscreen = { idx -> fullscreenIndex = idx },
                            onBack = onBack,
                            onEditClick = onOpenEdit,
                            onAddAvatarClick = { showAvatarPicker = true },
                            onOpenInviteLinks = onOpenInviteLinks,
                            onLeaveClick = { showLeaveDialog = true }
                        )
                        if (heroVisible) {
                            GroupProfileActionsRow(
                                isMuted = group.isMuted,
                                hazeState = hazeState,
                                overlayOnHero = true,
                                onChatClick = onOpenChat,
                                onToggleMute = onToggleMute,
                                onMuteForever = onMuteForever,
                                onLeaveClick = { showLeaveDialog = true },
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .padding(bottom = 12.dp)
                            )
                        }
                    }
                }

                if (!(isHeroExpanded || pullProgress.value > 0.35f) || avatars.isEmpty()) {
                    item(key = "actions") {
                        GroupProfileActionsRow(
                            isMuted = group.isMuted,
                            hazeState = hazeState,
                            overlayOnHero = false,
                            onChatClick = onOpenChat,
                            onToggleMute = onToggleMute,
                            onMuteForever = onMuteForever,
                            onLeaveClick = { showLeaveDialog = true }
                        )
                    }
                }

                // Карточка «Добавить участников» сразу под действиями и над таблеткой табов (как на скрине)
                item(key = "add_members_card") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp)
                            .clip(RoundedCornerShape(20.dp))
                            .background(scheme.card)
                            .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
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
                            color = scheme.textPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }

                if (group.description.isNotBlank()) {
                    item(key = "description") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp)
                                .clip(RoundedCornerShape(20.dp))
                                .background(scheme.card)
                                .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                                .padding(horizontal = 16.dp, vertical = 14.dp)
                        ) {
                            Text(
                                text = group.description,
                                color = scheme.textPrimary,
                                fontSize = 14.sp,
                                lineHeight = 19.sp
                            )
                        }
                    }
                }

                // Горизонтальная стеклянная панель вкладок: Участники -> Медиа -> Файлы -> Ссылки -> Музыка -> Голосовые
                item(key = "profile_tabs") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 2.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(24.dp))
                                .hazeEffect(
                                    state = hazeState,
                                    style = HazeStyle(
                                        backgroundColor = scheme.card.copy(alpha = 0.50f),
                                        tint = HazeTint(color = scheme.surface.copy(alpha = 0.45f)),
                                        blurRadius = 20.dp,
                                        noiseFactor = 0.02f
                                    )
                                )
                                .border(0.6.dp, scheme.islandBorder, RoundedCornerShape(24.dp))
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 6.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            tabs.forEach { tab ->
                                val isSelected = tab == selectedTab
                                val label = when (tab) {
                                    GroupProfileTab.MEMBERS -> strings.members
                                    GroupProfileTab.MEDIA -> userProfileStrings.tabMedia
                                    GroupProfileTab.SAVED -> strings.tabSaved
                                    GroupProfileTab.FILES -> userProfileStrings.tabFiles
                                    GroupProfileTab.LINKS -> userProfileStrings.tabLinks
                                    GroupProfileTab.AUDIO -> userProfileStrings.tabAudio
                                    GroupProfileTab.VOICE -> userProfileStrings.tabVoice
                                    GroupProfileTab.GIF -> userProfileStrings.tabGif
                                }
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(20.dp))
                                        .background(if (isSelected) scheme.accentSoft else Color.Transparent)
                                        .clickable { selectedTab = tab }
                                        .padding(horizontal = 14.dp, vertical = 6.dp)
                                ) {
                                    Text(
                                        text = label,
                                        color = if (isSelected) scheme.accent else scheme.textSecondary,
                                        fontSize = 13.sp,
                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium
                                    )
                                }
                            }
                        }
                    }
                }

                when (selectedTab) {
                    GroupProfileTab.MEMBERS -> {
                        if (group.members.isNotEmpty()) {
                            item(key = "members_card") {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp)
                                        .clip(RoundedCornerShape(20.dp))
                                        .background(scheme.card)
                                        .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                                ) {
                                    group.members.forEachIndexed { idx, member ->
                                        GroupMemberRow(
                                            member = member,
                                            canManage = true,
                                            onSetRole = { role -> onSetMemberRole(member.id, role) },
                                            onRemove = { onRemoveMember(member.id) }
                                        )
                                        if (idx < group.members.lastIndex) {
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
                    }

                    GroupProfileTab.SAVED -> {
                        item(key = "empty_saved") { GroupEmptyTabCard(strings.emptySectionLabel) }
                    }

                    GroupProfileTab.MEDIA -> {
                        if (buckets.media.isEmpty()) {
                            item(key = "empty_media") { GroupEmptyTabCard(strings.emptySectionLabel) }
                        } else {
                            val rows = buckets.media.chunked(3)
                            items(rows, key = { row -> row.first().itemKey }) { rowItems ->
                                UserProfileMediaGridRow(
                                    rowItems = rowItems,
                                    columns = 3,
                                    selectedKeys = emptySet(),
                                    onMediaClick = {},
                                    onMediaLongClick = {}
                                )
                            }
                        }
                    }

                    GroupProfileTab.FILES -> {
                        if (buckets.files.isEmpty()) {
                            item(key = "empty_files") { GroupEmptyTabCard(strings.emptySectionLabel) }
                        } else {
                            items(buckets.files, key = { "file_${it.message.id}_${it.file.name}" }) { fileItem ->
                                UserProfileFileRow(item = fileItem)
                            }
                        }
                    }

                    GroupProfileTab.LINKS -> {
                        if (buckets.links.isEmpty()) {
                            item(key = "empty_links") { GroupEmptyTabCard(strings.emptySectionLabel) }
                        } else {
                            items(buckets.links, key = { "link_${it.message.id}_${it.url}" }) { linkItem ->
                                UserProfileLinkRow(item = linkItem)
                            }
                        }
                    }

                    GroupProfileTab.AUDIO -> {
                        if (buckets.audio.isEmpty()) {
                            item(key = "empty_audio") { GroupEmptyTabCard(strings.emptySectionLabel) }
                        } else {
                            items(buckets.audio, key = { "audio_${it.message.id}_${it.title}" }) { audioItem ->
                                UserProfileAudioRow(item = audioItem, onAudioClick = {})
                            }
                        }
                    }

                    GroupProfileTab.VOICE -> {
                        if (buckets.voice.isEmpty()) {
                            item(key = "empty_voice") { GroupEmptyTabCard(strings.emptySectionLabel) }
                        } else {
                            items(buckets.voice, key = { "voice_${it.message.id}_${it.uri}" }) { voiceItem ->
                                UserProfileAudioRow(item = voiceItem, onAudioClick = {})
                            }
                        }
                    }

                    GroupProfileTab.GIF -> {
                        if (buckets.gifs.isEmpty()) {
                            item(key = "empty_gif") { GroupEmptyTabCard(strings.emptySectionLabel) }
                        } else {
                            val rows = buckets.gifs.chunked(3)
                            items(rows, key = { row -> row.first().itemKey }) { rowItems ->
                                UserProfileMediaGridRow(
                                    rowItems = rowItems,
                                    columns = 3,
                                    selectedKeys = emptySet(),
                                    onMediaClick = {},
                                    onMediaLongClick = {}
                                )
                            }
                        }
                    }
                }
            }

            // Полноэкранный просмотр мульти-аватаров группы (Стадия 3)
            fullscreenIndex?.let { startIdx ->
                Box(modifier = Modifier.fillMaxSize().zIndex(30f)) {
                    GroupAvatarFullscreenViewer(
                        title = group.title,
                        avatars = avatars,
                        initialIndex = startIdx,
                        onSetPrimary = { idx -> GroupAvatarStore.setPrimaryAvatar(group.groupId, idx) },
                        onDeleteAt = { idx -> GroupAvatarStore.removeAvatarAt(group.groupId, idx) },
                        onAddAvatar = {
                            fullscreenIndex = null
                            showAvatarPicker = true
                        },
                        onClose = { fullscreenIndex = null }
                    )
                }
            }

            if (showAvatarPicker) {
                Box(modifier = Modifier.fillMaxSize().zIndex(40f)) {
                    ProfileAvatarPickerScreen(
                        displayName = group.title,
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

            if (showLeaveDialog) {
                AlertDialog(
                    onDismissRequest = { showLeaveDialog = false },
                    containerColor = scheme.card,
                    shape = RoundedCornerShape(22.dp),
                    title = {
                        Text(
                            text = strings.leaveGroupConfirmTitle,
                            color = scheme.textPrimary,
                            fontWeight = FontWeight.Bold
                        )
                    },
                    text = {
                        Text(
                            text = strings.leaveGroupConfirmMsg,
                            color = scheme.textSecondary,
                            fontSize = 14.sp
                        )
                    },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                showLeaveDialog = false
                                onLeaveGroup()
                            }
                        ) {
                            Text(
                                text = strings.leaveConfirmBtn,
                                color = MaterialTheme.colorScheme.error,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { showLeaveDialog = false }) {
                            Text(text = strings.cancel, color = scheme.textSecondary)
                        }
                    }
                )
            }
        }
    }
}

@Composable
private fun GroupEmptyTabCard(label: String) {
    val scheme = LocalAnonGramScheme.current
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(scheme.card.copy(alpha = 0.7f))
            .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
            .padding(vertical = 36.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = scheme.textSecondary,
            fontSize = 14.sp
        )
    }
}
