package com.anongram.app.features.chats.group.profile

import android.net.Uri
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.QrCode2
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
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
import com.anongram.app.features.chats.group.profile.components.GroupVideoChatOverlay
import com.anongram.app.features.chats.messages.domain.ChatMessage
import com.anongram.app.features.chats.user_profile.api.extractProfileBuckets
import com.anongram.app.features.chats.user_profile.i18n.UserProfileI18n
import com.anongram.app.features.chats.user_profile.ui.UserProfileAudioRow
import com.anongram.app.features.chats.user_profile.ui.UserProfileFileRow
import com.anongram.app.features.chats.user_profile.ui.UserProfileLinkRow
import com.anongram.app.features.chats.user_profile.ui.UserProfileMediaGridRow
import com.anongram.app.features.profile.avatar.ProfileAvatar
import com.anongram.app.features.profile.avatar.ProfileAvatarEditorScreen
import com.anongram.app.features.profile.avatar.ProfileAvatarPickerScreen
import com.anongram.app.features.settings.animations.data.AnimationsSettingsStore
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.launch

private enum class GroupProfileTab {
    MEMBERS,
    MEDIA,
    FILES,
    LINKS,
    MUSIC,
    VOICE,
    GIF
}

/**
 * Экран профиля группы:
 * - 3-стадийный [GroupProfileHeader] с растягиванием фото по свайпу вниз и мульти-аватарами;
 * - 4 стеклянные плитки действий (`Чат`, `Звук`, `Видеочат`, `Покинуть`), ложащиеся матово поверх Hero-фото;
 * - Свайпаемый [HorizontalPager] вкладок (`Участники • Медиа • Избранное • Файлы • Ссылки • Музыка • Голосовые`)
 *   с прилипающей матовой панелью и гарантированной прокруткой до низа экрана даже при 1 элементе.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun GroupProfileScreen(
    group: GroupDetailsUi,
    messages: List<ChatMessage>,
    sourceSession: com.anongram.app.features.chats.common.IChatSession? = null,
    activeSessions: List<com.anongram.app.features.chats.common.IChatSession> = emptyList(),
    onOpenTargetSession: (com.anongram.app.features.chats.common.IChatSession) -> Unit = {},
    onBack: () -> Unit,
    onOpenChat: () -> Unit,
    onOpenEdit: () -> Unit,
    onOpenAddMembers: () -> Unit,
    onOpenInviteLinks: () -> Unit,
    onOpenJoinRequests: () -> Unit = {},
    onOpenRecentActions: () -> Unit = {},
    onOpenMemberPermissions: ((com.anongram.app.features.chats.group.domain.GroupMemberUi) -> Unit)? = null,
    onToggleMute: () -> Unit,
    onMuteForever: () -> Unit,
    onSetMemberRole: (memberId: String, role: GroupMemberRole) -> Unit,
    onRemoveMember: (memberId: String) -> Unit,
    onLeaveGroup: () -> Unit,
    modifier: Modifier = Modifier,
    onCreateShortcut: (() -> Unit)? = null,
    onOpenMemberProfile: ((com.anongram.app.features.chats.group.domain.GroupMemberUi) -> Unit)? = null
) {
    val scheme = LocalAnonGramScheme.current
    val strings = GroupI18n.current
    val appLang by LanguageSettingsStore.language.collectAsState()
    val userProfileStrings = UserProfileI18n.forLanguage(appLang)
    val animState by AnimationsSettingsStore.state.collectAsState()
    val glassBlurEnabled = animState.glassBlurEnabled
    val hazeState = remember { HazeState() }

    val allGroupAvatarsMap by GroupAvatarStore.avatarsByGroup.collectAsState()
    val avatars = remember(allGroupAvatarsMap, group.groupId) {
        GroupAvatarStore.avatarsFor(group.groupId)
    }
    val viewerCtx = androidx.compose.ui.platform.LocalContext.current
    val myViewerId = remember {
        com.anongram.app.features.auth.data.crypto.KeystoreVault(viewerCtx).loadIdentity()?.publicId?.trim()?.lowercase().orEmpty()
    }
    val myViewerRole = remember(group.members, myViewerId) {
        group.members.firstOrNull {
            it.id.trim().lowercase().removePrefix("dm_") == myViewerId
        }?.role ?: if (group.members.firstOrNull()?.id == "self_owner") GroupMemberRole.OWNER else GroupMemberRole.MEMBER
    }
    val isViewerOwner = myViewerRole == GroupMemberRole.OWNER
    val isViewerPrivileged = isViewerOwner || myViewerRole == GroupMemberRole.ADMIN
    val adminPermissions = group.members.firstOrNull { it.id.equals(myViewerId, ignoreCase = true) }?.adminPermissions
    val canEditGroupInfo = isViewerOwner || (group.members.any { it.id.equals(myViewerId, ignoreCase = true) } &&
        com.anongram.app.features.chats.group.data.DbGroupRepository.effectivePermissionsFor(group, myViewerId).changeGroupInfo)
    val canManageInviteLinks = isViewerOwner || (myViewerRole == GroupMemberRole.ADMIN && adminPermissions?.addMembers == true)
    val canAddGroupMembers = canManageInviteLinks || (myViewerRole == GroupMemberRole.MEMBER &&
        group.members.any { it.id.equals(myViewerId, ignoreCase = true) } &&
        com.anongram.app.features.chats.group.data.DbGroupRepository.effectivePermissionsFor(group, myViewerId).addMembers)
    val canViewRecentActions = isViewerPrivileged || group.recentActionsPublic

    var isHeroExpanded by remember { mutableStateOf(false) }
    var fullscreenIndex by remember { mutableStateOf<Int?>(null) }
    var showLeaveDialog by remember { mutableStateOf(false) }
    var showVideoChat by remember { mutableStateOf(false) }
    var showAvatarPicker by remember { mutableStateOf(false) }
    var showQrModal by remember { mutableStateOf(false) }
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
            if (buckets.media.isNotEmpty()) add(GroupProfileTab.MEDIA)
            if (buckets.files.isNotEmpty()) add(GroupProfileTab.FILES)
            if (buckets.links.isNotEmpty()) add(GroupProfileTab.LINKS)
            if (buckets.audio.isNotEmpty()) add(GroupProfileTab.MUSIC)
            if (buckets.voice.isNotEmpty()) add(GroupProfileTab.VOICE)
            if (buckets.gifs.isNotEmpty()) add(GroupProfileTab.GIF)
        }
    }
    val pagerState = rememberPagerState(initialPage = 0, pageCount = { tabs.size })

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
                            canEditGroupInfo = canEditGroupInfo,
                            canInviteLinks = canManageInviteLinks,
                            canViewRecentActions = canViewRecentActions,
                            isOwner = isViewerOwner,
                            profileColorIndex = group.appearance.profileColorIndex,
                            hazeState = hazeState,
                            onToggleHero = { isHeroExpanded = !isHeroExpanded },
                            onOpenFullscreen = { idx -> fullscreenIndex = idx },
                            onBack = onBack,
                            onEditClick = onOpenEdit,
                            onAddAvatarClick = { showAvatarPicker = true },
                            onOpenInviteLinks = onOpenInviteLinks,
                            onOpenRecentActions = onOpenRecentActions,
                            onOpenQrCode = { showQrModal = true },
                            onLeaveClick = { showLeaveDialog = true },
                            onCreateShortcut = onCreateShortcut
                        )
                        if (heroVisible) {
                            GroupProfileActionsRow(
                                isMuted = group.isMuted,
                                hazeState = hazeState,
                                overlayOnHero = true,
                                onChatClick = onOpenChat,
                                onToggleMute = onToggleMute,
                                onMuteForever = onMuteForever,
                                onVideoChatClick = { showVideoChat = true },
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
                            onVideoChatClick = { showVideoChat = true },
                            onLeaveClick = { showLeaveDialog = true }
                        )
                    }
                }

                val displayGroupUrl = when {
                    group.groupType == com.anongram.app.features.chats.group.domain.GroupType.PUBLIC &&
                        group.publicHandle.isNotBlank() ->
                        "https://api.anongram.kairat.engineer/${group.publicHandle.trim().removePrefix("@")}"
                    !group.primaryInviteLink?.url.isNullOrBlank() ->
                        group.primaryInviteLink!!.url
                    else -> ""
                }
                if (displayGroupUrl.isNotBlank()) {
                    item(key = "public_link_profile_card") {
                        val ctx = androidx.compose.ui.platform.LocalContext.current
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp)
                                .clip(RoundedCornerShape(20.dp))
                                .background(scheme.card)
                                .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                                .clickable {
                                    val cm = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                                    cm?.setPrimaryClip(android.content.ClipData.newPlainText("group_link", displayGroupUrl))
                                    android.widget.Toast.makeText(ctx, strings.copiedToast, android.widget.Toast.LENGTH_SHORT).show()
                                }
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = if (group.groupType == com.anongram.app.features.chats.group.domain.GroupType.PUBLIC) {
                                        strings.publicGroupLinkLabel
                                    } else {
                                        strings.inviteLinkCardTitle
                                    },
                                    color = scheme.textSecondary,
                                    fontSize = 12.sp
                                )
                                Text(
                                    text = displayGroupUrl,
                                    color = scheme.accent,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Spacer(Modifier.width(10.dp))
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(CircleShape)
                                    .background(scheme.accent.copy(alpha = 0.14f))
                                    .clickable { showQrModal = true },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.QrCode2,
                                    contentDescription = strings.qrCodeTitle,
                                    tint = scheme.accent,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }

                if (isViewerPrivileged && group.joinApprovalRequired && group.pendingJoinRequests.isNotEmpty()) {
                    item(key = "pending_join_requests_card") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp)
                                .clip(RoundedCornerShape(20.dp))
                                .background(scheme.card)
                                .border(0.6.dp, scheme.accent.copy(alpha = 0.45f), RoundedCornerShape(20.dp))
                                .clickable(onClick = onOpenJoinRequests)
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.PersonAdd,
                                contentDescription = null,
                                tint = scheme.accent,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(Modifier.width(12.dp))
                            Text(
                                text = if (appLang != com.anongram.app.core.i18n.AppLanguage.EN) "Заявки на вступление" else "Join Requests",
                                color = scheme.textPrimary,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.weight(1f)
                            )
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(scheme.accent)
                                    .padding(horizontal = 9.dp, vertical = 3.dp)
                            ) {
                                Text(
                                    text = group.pendingJoinRequests.size.toString(),
                                    color = scheme.onAccent,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }

                // Прилипающая матовая панель вкладок (свайпаемая)
                stickyHeader(key = "profile_tabs_sticky") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        val barModifier = if (glassBlurEnabled) {
                            Modifier
                                .clip(RoundedCornerShape(24.dp))
                                .hazeEffect(
                                    state = hazeState,
                                    style = HazeStyle(
                                        backgroundColor = scheme.card.copy(alpha = 0.45f),
                                        tint = HazeTint(color = scheme.surface.copy(alpha = 0.48f)),
                                        blurRadius = 22.dp,
                                        noiseFactor = 0.02f
                                    )
                                )
                        } else {
                            Modifier
                                .clip(RoundedCornerShape(24.dp))
                                .background(scheme.card.copy(alpha = 0.92f))
                        }

                        Row(
                            modifier = barModifier
                                .border(0.6.dp, scheme.islandBorder, RoundedCornerShape(24.dp))
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 6.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            tabs.forEachIndexed { idx, tab ->
                                val isSelected = idx == pagerState.currentPage
                                val label = when (tab) {
                                    GroupProfileTab.MEMBERS -> strings.members
                                    GroupProfileTab.MEDIA -> userProfileStrings.tabMedia
                                    GroupProfileTab.FILES -> userProfileStrings.tabFiles
                                    GroupProfileTab.LINKS -> userProfileStrings.tabLinks
                                    GroupProfileTab.MUSIC -> userProfileStrings.tabAudio
                                    GroupProfileTab.VOICE -> userProfileStrings.tabVoice
                                    GroupProfileTab.GIF -> userProfileStrings.tabGif
                                }
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(20.dp))
                                        .background(if (isSelected) scheme.accentSoft else Color.Transparent)
                                        .clickable {
                                            scope.launch { pagerState.animateScrollToPage(idx) }
                                        }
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

                // Свайпаемый HorizontalPager между разделами + минимальная высота для скролла до конца при 1 медиа
                item(key = "tabs_pager") {
                    HorizontalPager(
                        state = pagerState,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 520.dp),
                        verticalAlignment = Alignment.Top
                    ) { pageIdx ->
                        val pageTab = tabs[pageIdx]
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            when (pageTab) {
                                GroupProfileTab.MEMBERS -> {
                                    if (group.members.isEmpty()) {
                                        GroupEmptyTabCard(strings.emptySectionLabel)
                                    } else {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 14.dp)
                                                .clip(RoundedCornerShape(20.dp))
                                                .background(scheme.card)
                                                .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                                        ) {
                                            val viewerId = remember {
                                                val ctx = com.anongram.app.core.db.AnonGramEncryptedDb.getAppContextOrNull()
                                                if (ctx != null) com.anongram.app.features.auth.data.crypto.KeystoreVault(ctx).loadIdentity()?.publicId?.trim()?.lowercase().orEmpty() else ""
                                            }
                                            val canManageMembers = remember(group.members, viewerId) {
                                                group.members.any {
                                                    it.id.trim().lowercase().removePrefix("dm_") == viewerId &&
                                                        (it.role == GroupMemberRole.OWNER || it.role == GroupMemberRole.ADMIN)
                                                } || group.members.firstOrNull()?.id == "self_owner"
                                            }
                                            group.members.forEachIndexed { idx, member ->
                                                GroupMemberRow(
                                                    member = member,
                                                    canManage = canManageMembers,
                                                    onSetRole = { role -> onSetMemberRole(member.id, role) },
                                                    onRemove = { onRemoveMember(member.id) },
                                                    onClick = if (canManageMembers && member.role != GroupMemberRole.OWNER && onOpenMemberPermissions != null) {
                                                        { onOpenMemberPermissions(member) }
                                                    } else null,
                                                    onOpenProfile = onOpenMemberProfile?.let { open -> { open(member) } }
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

                                GroupProfileTab.MEDIA -> {
                                    buckets.media.chunked(3).forEach { rowItems ->
                                        UserProfileMediaGridRow(
                                            rowItems = rowItems,
                                            columns = 3,
                                            selectedKeys = emptySet(),
                                            onMediaClick = {},
                                            onMediaLongClick = {}
                                        )
                                    }
                                }

                                GroupProfileTab.FILES -> {
                                    buckets.files.forEach { fileItem ->
                                        UserProfileFileRow(item = fileItem)
                                    }
                                }

                                GroupProfileTab.LINKS -> {
                                    buckets.links.forEach { linkItem ->
                                        UserProfileLinkRow(item = linkItem)
                                    }
                                }

                                GroupProfileTab.MUSIC -> {
                                    buckets.audio.forEach { audioItem ->
                                        UserProfileAudioRow(item = audioItem, onAudioClick = {})
                                    }
                                }

                                GroupProfileTab.VOICE -> {
                                    buckets.voice.forEach { voiceItem ->
                                        UserProfileAudioRow(item = voiceItem, onAudioClick = {})
                                    }
                                }

                                GroupProfileTab.GIF -> {
                                    buckets.gifs.chunked(3).forEach { rowItems ->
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

                if (canAddGroupMembers) {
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
                }
            }

            if (showVideoChat) {
                Box(modifier = Modifier.fillMaxSize().zIndex(35f)) {
                    GroupVideoChatOverlay(
                        groupTitle = group.title,
                        membersCountText = strings.membersCount(group.members.size),
                        primaryAvatar = avatars.firstOrNull() ?: ProfileAvatar.None,
                        onClose = { showVideoChat = false }
                    )
                }
            }

            // Полноэкранный просмотр мульти-аватаров группы (Стадия 3)
            androidx.compose.animation.AnimatedVisibility(
                visible = fullscreenIndex != null && avatars.isNotEmpty(),
                enter = androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(200)),
                exit = androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(170)),
                modifier = Modifier.fillMaxSize().zIndex(30f)
            ) {
                GroupAvatarFullscreenViewer(
                    title = group.title,
                    avatars = avatars,
                    initialIndex = fullscreenIndex ?: 0,
                    onSetPrimary = { idx -> GroupAvatarStore.setPrimaryAvatar(group.groupId, idx) },
                    onDeleteAt = { idx -> GroupAvatarStore.removeAvatarAt(group.groupId, idx) },
                    onAddAvatar = {
                        fullscreenIndex = null
                        showAvatarPicker = true
                    },
                    onClose = { fullscreenIndex = null }
                )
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
                            text = if (isViewerOwner) strings.deleteAndLeaveGroup else strings.leaveGroupConfirmTitle,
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
                                text = if (isViewerOwner) strings.deleteAndLeaveGroup else strings.leaveConfirmBtn,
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

            if (showQrModal) {
                com.anongram.app.features.chats.group.invites.GroupQrModal(
                    group = group,
                    sourceSession = sourceSession,
                    activeSessions = activeSessions,
                    onOpenTargetSession = onOpenTargetSession,
                    onDismiss = { showQrModal = false }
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
