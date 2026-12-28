package com.anongram.app.features.chats.group.settings

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import com.anongram.app.features.chats.group.i18n.GroupStringsRu
import com.anongram.app.features.chats.group.i18n.GroupStringsEn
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.HelpOutline
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.i18n.LanguageSettingsStore
import com.anongram.app.core.i18n.AppLanguage
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.AnonGramGlassHeaderColumn
import com.anongram.app.core.ui.AnonGramScreenSurface
import com.anongram.app.core.ui.safeNavigationBarPadding
import com.anongram.app.core.ui.safeStatusBarPadding
import com.anongram.app.features.chats.direct.PeerPresenceStore
import com.anongram.app.features.chats.group.data.GroupAvatarStore
import com.anongram.app.features.chats.group.data.GroupRemoteApi
import com.anongram.app.features.chats.group.domain.GroupDetailsUi
import com.anongram.app.features.chats.group.domain.GroupMemberRole
import com.anongram.app.features.chats.group.i18n.GroupI18n
import com.anongram.app.features.profile.avatar.ProfileAvatar
import com.anongram.app.features.profile.avatar.ProfileAvatarStore
import com.anongram.app.features.profile.avatar.ProfileAvatarView
import com.anongram.app.features.settings.animations.data.AnimationsSettingsStore
import com.anongram.app.features.settings.common.ui.settingsGlassPill
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val ALL_EVENT_TYPES = setOf(
    "ADMIN_RIGHTS",
    "MEMBER_BANNED",
    "MEMBER_UNBANNED",
    "ADMIN_APPOINTED",
    "ADMIN_REVOKED",
    "MEMBER_REMOVED",
    "MEMBER_JOINED",
    "MEMBER_JOINED_VIA_LINK",
    "MEMBER_JOINED_PUBLIC",
    "MEMBER_ADDED",
    "MEMBER_RIGHTS",
    "JOIN_REQUEST_REJECTED",
    "JOIN_REQUEST_CREATED",
    "JOIN_REQUEST_APPROVED",
    "OWNERSHIP_TRANSFERRED",
    "MEMBER_LEFT",
    "MEMBER_TAG",
    "GROUP_INFO",
    "INVITE_LINKS",
    "GROUP_ENCRYPTION",
    "VIDEO_CHATS",
    "MSG_DELETED",
    "MSG_EDITED",
    "MSG_PINNED", "MSG_MODERATED"
)

/**
 * Экран «Недавние действия» группы (полный журнал событий без 48-часового лимита + фильтр и настройка доступа).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GroupRecentActionsScreen(
    group: GroupDetailsUi,
    onTogglePublicAccess: suspend (Boolean) -> Result<Unit> = { Result.success(Unit) },
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scheme = LocalAnonGramScheme.current
    val strings = GroupI18n.current
    val lang by LanguageSettingsStore.language.collectAsState()
    val isRu = lang != AppLanguage.EN
    val animState by AnimationsSettingsStore.state.collectAsState()
    val glassBlurEnabled = animState.glassBlurEnabled
    val hazeState = remember { HazeState() }
    val listState = rememberLazyListState()
    val headerScrollFraction by remember {
        derivedStateOf {
            if (listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 8) 1f else 0f
        }
    }

    var events by remember(group.groupId) { mutableStateOf<List<GroupRemoteApi.GroupRecentActionDto>>(emptyList()) }
    var isLoading by remember(group.groupId) { mutableStateOf(true) }
    var isSearchOpen by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var showInfoDialog by remember { mutableStateOf(false) }
    var showFilterSheet by remember { mutableStateOf(false) }
    var selectedEventTypes by remember { mutableStateOf(ALL_EVENT_TYPES) }
    val admins = remember(group.members) {
        group.members.filter { it.role == GroupMemberRole.OWNER || it.role == GroupMemberRole.ADMIN }
    }
    var selectedAdminIds by remember(admins) {
        mutableStateOf(admins.map { it.id.trim().lowercase().removePrefix("dm_") }.toSet())
    }
    val liveGroupsMap by com.anongram.app.features.chats.group.data.DbGroupRepository.groupsFlow.collectAsState()
    val liveGroup = liveGroupsMap[group.groupId] ?: group
    val myPublicId = remember(context) {
        com.anongram.app.features.auth.data.crypto.KeystoreVault(context).loadIdentity()?.publicId?.trim()?.lowercase().orEmpty()
    }
    val isViewerPrivileged = remember(liveGroup.members, myPublicId) {
        val role = liveGroup.members.firstOrNull {
            it.id.trim().lowercase().removePrefix("dm_") == myPublicId
        }?.role
        role == GroupMemberRole.OWNER || role == GroupMemberRole.ADMIN || liveGroup.members.firstOrNull()?.id == "self_owner"
    }

    LaunchedEffect(liveGroup.recentActionsPublic, isViewerPrivileged) {
        if (!liveGroup.recentActionsPublic && !isViewerPrivileged) {
            android.widget.Toast.makeText(
                context,
                if (isRu) "Доступ к недавним действиям ограничен" else "Recent actions access restricted",
                android.widget.Toast.LENGTH_SHORT
            ).show()
            onBack()
        }
    }

    val groupWallpaperOverride = remember(liveGroup.appearance) {
        resolveGroupWallpaper(liveGroup.appearance)
    }

    val wsReady by com.anongram.app.features.transfer.MultiDeviceChatSyncManager.wsReadyFlow.collectAsState()
    val online by com.anongram.app.features.transfer.MultiDeviceChatSyncManager.deviceNetworkOnlineFlow.collectAsState()
    LaunchedEffect(group.groupId, liveGroup.recentActionsRevision, isViewerPrivileged, liveGroup.recentActionsPublic, wsReady, online) {
        if (!isViewerPrivileged && !liveGroup.recentActionsPublic) return@LaunchedEffect
        if (!online) return@LaunchedEffect
        isLoading = events.isEmpty()
        GroupRemoteApi.fetchRecentActions(context, group.groupId)
            .onSuccess { events = it }
        isLoading = false
    }

    val filteredEvents = remember(events, selectedEventTypes, selectedAdminIds, searchQuery, admins) {
        val q = searchQuery.trim().lowercase()
        val allAdminsSelected = selectedAdminIds.size >= admins.size
        events.filter { ev ->
            val typeOk = ev.eventType in selectedEventTypes
            val actorNorm = ev.actorId.trim().lowercase().removePrefix("dm_")
            val adminOk = allAdminsSelected || actorNorm in selectedAdminIds
            val queryOk = q.isEmpty() ||
                ev.actorName.lowercase().contains(q) ||
                formatActionSummary(ev, isRu).lowercase().contains(q)
            typeOk && adminOk && queryOk
        }
    }

    val avatarsMap by GroupAvatarStore.avatarsByGroup.collectAsState()
    val primaryAvatar = avatarsMap[group.groupId]?.firstOrNull() ?: ProfileAvatar.None

    val dateFormatter = remember(isRu) {
        SimpleDateFormat("d MMMM", if (isRu) Locale("ru") else Locale.ENGLISH)
    }
    val timeFormatter = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }

    AnonGramScreenSurface(applySystemBarsPadding = false, modifier = modifier.fillMaxSize()) {
        Box(modifier = Modifier.fillMaxSize()) {
            com.anongram.app.features.wallpapers.ui.WallpaperBackground(
                chatId = groupWallpaperChatId(liveGroup.groupId, liveGroup.appearance),
                previewWallpaper = groupWallpaperOverride,
                blurOverride = liveGroup.appearance.wallpaperBlur,
                adaptWallpaperPolarity = false,
                modifier = Modifier
                    .matchParentSize()
                    .hazeSource(hazeState)
            )
            val statusBarTop = androidx.compose.foundation.layout.WindowInsets.safeDrawing
                .only(androidx.compose.foundation.layout.WindowInsetsSides.Top)
                .asPaddingValues()
                .calculateTopPadding()
            if (isLoading) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = scheme.accent)
                }
            } else if (filteredEvents.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = strings.recentActionsEmpty,
                        color = scheme.textSecondary,
                        fontSize = 14.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 32.dp)
                    )
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .hazeSource(hazeState),
                    contentPadding = PaddingValues(
                        top = statusBarTop + 82.dp,
                        bottom = 96.dp,
                        start = 16.dp,
                        end = 16.dp
                    ),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    val grouped = filteredEvents.groupBy { ev ->
                        val ms = if (ev.createdAtSec > 0L) ev.createdAtSec * 1000L else System.currentTimeMillis()
                        dateFormatter.format(Date(ms))
                    }
                    grouped.forEach { (dateLabel, dayEvents) ->
                        item(key = "date_$dateLabel") {
                            Box(
                                modifier = Modifier
                                    .padding(vertical = 4.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(scheme.card.copy(alpha = 0.85f))
                                    .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(14.dp))
                                    .padding(horizontal = 12.dp, vertical = 4.dp)
                            ) {
                                Text(
                                    text = dateLabel,
                                    color = scheme.textSecondary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }
                        items(dayEvents, key = { it.id }) { ev ->
                            val ms = if (ev.createdAtSec > 0L) ev.createdAtSec * 1000L else System.currentTimeMillis()
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(scheme.card.copy(alpha = 0.88f))
                                    .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(16.dp))
                                    .padding(horizontal = 14.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = formatActionSummary(ev, isRu),
                                    color = scheme.textPrimary,
                                    fontSize = 13.sp,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = timeFormatter.format(Date(ms)),
                                    color = scheme.textMuted,
                                    fontSize = 11.sp
                                )
                            }
                        }
                    }
                }
            }

            // Верхний стеклянный хедер: ← + аватар + название группы + «Все действия» + анимированный поиск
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
                        .padding(horizontal = 14.dp, vertical = 10.dp),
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
                    AnimatedContent(
                        targetState = isSearchOpen,
                        transitionSpec = {
                            (slideInHorizontally { it / 2 } + fadeIn()) togetherWith
                                (slideOutHorizontally { it / 2 } + fadeOut())
                        },
                        label = "recent_actions_header_search",
                        modifier = Modifier.weight(1f)
                    ) { searching ->
                        if (searching) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(40.dp)
                                    .clip(RoundedCornerShape(20.dp))
                                    .background(scheme.surface.copy(alpha = 0.85f))
                                    .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                                    .padding(horizontal = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Rounded.Search, null, tint = scheme.textMuted, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Box(modifier = Modifier.weight(1f)) {
                                    if (searchQuery.isEmpty()) {
                                        Text(strings.search, color = scheme.textMuted, fontSize = 14.sp)
                                    }
                                    BasicTextField(
                                        value = searchQuery,
                                        onValueChange = { searchQuery = it },
                                        singleLine = true,
                                        textStyle = TextStyle(color = scheme.textPrimary, fontSize = 14.sp),
                                        cursorBrush = SolidColor(scheme.accent),
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                                if (searchQuery.isNotEmpty()) {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = null,
                                        tint = scheme.textMuted,
                                        modifier = Modifier.size(18.dp).clickable { searchQuery = "" }
                                    )
                                }
                            }
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(38.dp)
                                        .clip(CircleShape)
                                        .background(scheme.accent.copy(alpha = 0.22f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (primaryAvatar !is ProfileAvatar.None) {
                                        ProfileAvatarView(
                                            avatar = primaryAvatar,
                                            displayName = group.title,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    } else {
                                        Text(
                                            text = group.title.take(1).uppercase().ifBlank { "G" },
                                            color = scheme.accent,
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                                Spacer(Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = group.title,
                                        color = scheme.textPrimary,
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = strings.allActions,
                                        color = scheme.textSecondary,
                                        fontSize = 12.sp
                                    )
                                }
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
                            }
                        }
                    }
                }
            }

            // Нижняя панель: кнопка «Настройки» по центру + «?» справа
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .safeNavigationBarPadding()
                    .padding(horizontal = 16.dp, vertical = 14.dp)
            ) {
                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .clip(RoundedCornerShape(22.dp))
                        .background(scheme.card.copy(alpha = 0.94f))
                        .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(22.dp))
                        .clickable { showFilterSheet = true }
                        .padding(horizontal = 28.dp, vertical = 12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = strings.recentActionsSettings,
                        color = scheme.textPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                Box(
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .size(42.dp)
                        .clip(CircleShape)
                        .background(scheme.card.copy(alpha = 0.94f))
                        .border(0.6.dp, scheme.cardBorder, CircleShape)
                        .clickable { showInfoDialog = true },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Outlined.HelpOutline,
                        contentDescription = null,
                        tint = scheme.textPrimary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
    }

    if (showInfoDialog) {
        AlertDialog(
            onDismissRequest = { showInfoDialog = false },
            containerColor = scheme.card,
            shape = RoundedCornerShape(22.dp),
            title = {
                Text(
                    text = strings.recentActionsInfoTitle,
                    color = scheme.textPrimary,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = strings.recentActionsInfoBody,
                    color = scheme.textSecondary,
                    fontSize = 14.sp
                )
            },
            confirmButton = {
                TextButton(onClick = { showInfoDialog = false }) {
                    Text(strings.save.takeIf { !isRu } ?: "ОК", color = scheme.accent, fontWeight = FontWeight.SemiBold)
                }
            }
        )
    }

    if (showFilterSheet) {
        val canConfigureVisibility = liveGroup.members.any {
            it.id.trim().lowercase().removePrefix("dm_") == myPublicId && it.role == GroupMemberRole.OWNER
        }
        RecentActionsFilterSheet(
            admins = admins,
            initialTypes = selectedEventTypes,
            initialAdminIds = selectedAdminIds,
            canConfigureVisibility = canConfigureVisibility,
            recentActionsPublic = liveGroup.recentActionsPublic,
            onTogglePublicAccess = onTogglePublicAccess,
            isRu = isRu,
            onApply = { types, adminIds ->
                selectedEventTypes = types
                selectedAdminIds = adminIds
                showFilterSheet = false
            },
            onDismiss = { showFilterSheet = false }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RecentActionsFilterSheet(
    admins: List<com.anongram.app.features.chats.group.domain.GroupMemberUi>,
    initialTypes: Set<String>,
    initialAdminIds: Set<String>,
    canConfigureVisibility: Boolean,
    recentActionsPublic: Boolean,
    onTogglePublicAccess: suspend (Boolean) -> Result<Unit>,
    isRu: Boolean,
    onApply: (Set<String>, Set<String>) -> Unit,
    onDismiss: () -> Unit
) {
    val scheme = LocalAnonGramScheme.current
    val strings = GroupI18n.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var draftTypes by remember { mutableStateOf(initialTypes) }
    var draftAdmins by remember { mutableStateOf(initialAdminIds) }
    var expandMembers by remember { mutableStateOf(false) }
    var expandSettings by remember { mutableStateOf(false) }
    var expandMessages by remember { mutableStateOf(false) }
    val peerStates by PeerPresenceStore.peerStates.collectAsState()

    val memberSubTypes = remember(isRu) {
        listOf(
            "ADMIN_RIGHTS" to if (isRu) "Новые права админов" else "New admin rights",
            "MEMBER_BANNED" to strings.banFromGroup,
            "MEMBER_UNBANNED" to strings.groupUnbanMember,
            "ADMIN_APPOINTED" to strings.makeAdmin,
            "ADMIN_REVOKED" to strings.revokeAdmin,
            "MEMBER_REMOVED" to strings.removeFromGroup,
            "MEMBER_JOINED_VIA_LINK" to strings.groupInviteJoinFilter,
            "MEMBER_JOINED_PUBLIC" to strings.groupChatEventJoins,
            "MEMBER_ADDED" to strings.groupChatEventAdditions,
            "MEMBER_RIGHTS" to strings.groupMemberRightsChanged,
            "JOIN_REQUEST_REJECTED" to strings.groupJoinRequestRejected,
            "JOIN_REQUEST_CREATED" to strings.joinRequestsTitle,
            "JOIN_REQUEST_APPROVED" to strings.groupJoinRequestApproved,
            "OWNERSHIP_TRANSFERRED" to strings.transferOwnership,
            "MEMBER_JOINED" to if (isRu) "Новые участники" else "New members",
            "MEMBER_LEFT" to if (isRu) "Вышедшие участники" else "Members left",
            "MEMBER_TAG" to if (isRu) "Изменения тегов" else "Tag changes"
        )
    }
    val settingsSubTypes = remember(isRu) {
        listOf(
            "GROUP_INFO" to if (isRu) "Информация о группе" else "Group info",
            "GROUP_ENCRYPTION" to strings.encryptionSettings,
            "MSG_MODERATED" to strings.adminDeleteMessagesRight,
            "INVITE_LINKS" to if (isRu) "Пригласительные ссылки" else "Invite links",
            "VIDEO_CHATS" to if (isRu) "Видеочаты" else "Video chats"
        )
    }
    val messageSubTypes = remember(isRu) {
        listOf(
            "MSG_DELETED" to if (isRu) "Удалённые сообщения" else "Deleted messages",
            "MSG_EDITED" to if (isRu) "Изменённые сообщения" else "Edited messages",
            "MSG_PINNED" to if (isRu) "Закреплённые сообщения" else "Pinned messages"
        )
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = scheme.card,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .safeNavigationBarPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = strings.recentActions,
                color = scheme.textPrimary,
                fontSize = 19.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 4.dp)
            )

            if (canConfigureVisibility) {
                val scope = androidx.compose.runtime.rememberCoroutineScope()
                var saving by remember { mutableStateOf(false) }
                var failed by remember { mutableStateOf(false) }
                fun updateVisibility(next: Boolean) {
                    if (saving) return
                    saving = true
                    scope.launch {
                        failed = onTogglePublicAccess(next).isFailure
                        saving = false
                    }
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(scheme.surface)
                        .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(18.dp))
                        .clickable(enabled = !saving) { updateVisibility(!recentActionsPublic) }
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = strings.recentActionsVisibilityHeader,
                        color = scheme.accent,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = strings.recentActionsForAllLabel,
                                color = scheme.textPrimary,
                                fontSize = 14.5.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = strings.recentActionsForAllFooter,
                                color = scheme.textSecondary,
                                fontSize = 12.sp,
                                lineHeight = 15.sp
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        androidx.compose.material3.Switch(
                            checked = recentActionsPublic,
                            enabled = !saving,
                            onCheckedChange = ::updateVisibility,
                            colors = androidx.compose.material3.SwitchDefaults.colors(
                                checkedThumbColor = scheme.onAccent,
                                checkedTrackColor = scheme.accent,
                                uncheckedThumbColor = scheme.textSecondary,
                                uncheckedTrackColor = scheme.card
                            )
                        )
                    }
                    if (failed) Text(strings.recentActionsVisibilityFailed, color = scheme.textPrimary)
                }
            }

            // Блок «Выбрать виды действий»
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(scheme.surface)
                    .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(18.dp))
            ) {
                Text(
                    text = strings.recentActionsSelectTypes,
                    color = scheme.accent,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 6.dp)
                )

                FilterCategoryBlock(
                    title = strings.recentActionsCatMembers,
                    subTypes = memberSubTypes,
                    selected = draftTypes,
                    expanded = expandMembers,
                    onToggleExpand = { expandMembers = !expandMembers },
                    onToggleCategory = {
                        val keys = memberSubTypes.map { it.first }.toSet()
                        draftTypes = if (keys.all { it in draftTypes }) draftTypes - keys else draftTypes + keys
                    },
                    onToggleItem = { k ->
                        draftTypes = if (k in draftTypes) draftTypes - k else draftTypes + k
                    }
                )
                HorizontalDivider(color = scheme.divider, thickness = 0.5.dp, modifier = Modifier.padding(start = 52.dp))
                FilterCategoryBlock(
                    title = strings.recentActionsCatSettings,
                    subTypes = settingsSubTypes,
                    selected = draftTypes,
                    expanded = expandSettings,
                    onToggleExpand = { expandSettings = !expandSettings },
                    onToggleCategory = {
                        val keys = settingsSubTypes.map { it.first }.toSet()
                        draftTypes = if (keys.all { it in draftTypes }) draftTypes - keys else draftTypes + keys
                    },
                    onToggleItem = { k ->
                        draftTypes = if (k in draftTypes) draftTypes - k else draftTypes + k
                    }
                )
                HorizontalDivider(color = scheme.divider, thickness = 0.5.dp, modifier = Modifier.padding(start = 52.dp))
                FilterCategoryBlock(
                    title = strings.recentActionsCatMessages,
                    subTypes = messageSubTypes,
                    selected = draftTypes,
                    expanded = expandMessages,
                    onToggleExpand = { expandMessages = !expandMessages },
                    onToggleCategory = {
                        val keys = messageSubTypes.map { it.first }.toSet()
                        draftTypes = if (keys.all { it in draftTypes }) draftTypes - keys else draftTypes + keys
                    },
                    onToggleItem = { k ->
                        draftTypes = if (k in draftTypes) draftTypes - k else draftTypes + k
                    }
                )
            }

            // Блок «Выбрать администраторов»
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(scheme.surface)
                    .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(18.dp))
            ) {
                Text(
                    text = strings.recentActionsSelectAdmins,
                    color = scheme.accent,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 6.dp)
                )
                val allNorm = admins.map { it.id.trim().lowercase().removePrefix("dm_") }.toSet()
                val allChecked = allNorm.isNotEmpty() && allNorm.all { it in draftAdmins }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            draftAdmins = if (allChecked) emptySet() else allNorm
                        }
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilterCheckCircle(checked = allChecked)
                    Spacer(Modifier.width(12.dp))
                    Text(
                        text = strings.recentActionsAllAdmins,
                        color = scheme.textPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
                admins.forEach { admin ->
                    val normId = admin.id.trim().lowercase().removePrefix("dm_")
                    val checked = normId in draftAdmins
                    val liveSpec = peerStates[normId]?.avatarSpec?.takeIf { it.isNotBlank() }
                        ?: admin.avatarUri?.takeIf { it.isNotBlank() }
                    val resolvedAvatar = remember(liveSpec) {
                        liveSpec?.let { ProfileAvatarStore.parseContactAvatarSpec(it) }
                            ?.takeIf { it !is ProfileAvatar.None }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                draftAdmins = if (checked) draftAdmins - normId else draftAdmins + normId
                            }
                            .padding(start = 28.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        FilterCheckCircle(checked = checked)
                        Spacer(Modifier.width(10.dp))
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(scheme.accent.copy(alpha = 0.2f)),
                            contentAlignment = Alignment.Center
                        ) {
                            if (resolvedAvatar != null) {
                                ProfileAvatarView(
                                    avatar = resolvedAvatar,
                                    displayName = admin.name,
                                    modifier = Modifier.fillMaxSize()
                                )
                            } else {
                                Text(
                                    text = admin.name.take(1).uppercase(),
                                    color = scheme.accent,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = admin.name,
                            color = scheme.textPrimary,
                            fontSize = 14.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            Button(
                onClick = { onApply(draftTypes, draftAdmins) },
                shape = RoundedCornerShape(24.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = scheme.accent,
                    contentColor = scheme.onAccent
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
            ) {
                Text(
                    text = strings.recentActionsApplyFilter,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

@Composable
private fun FilterCategoryBlock(
    title: String,
    subTypes: List<Pair<String, String>>,
    selected: Set<String>,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    onToggleCategory: () -> Unit,
    onToggleItem: (String) -> Unit
) {
    val scheme = LocalAnonGramScheme.current
    val count = subTypes.count { it.first in selected }
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggleExpand)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(modifier = Modifier.clickable(onClick = onToggleCategory)) {
                FilterCheckCircle(checked = count == subTypes.size)
            }
            Spacer(Modifier.width(12.dp))
            Text(
                text = title,
                color = scheme.textPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = "$count/${subTypes.size}",
                color = scheme.textSecondary,
                fontSize = 13.sp
            )
            Spacer(Modifier.width(4.dp))
            Icon(
                imageVector = if (expanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                contentDescription = null,
                tint = scheme.textSecondary,
                modifier = Modifier.size(18.dp)
            )
        }
        AnimatedVisibility(visible = expanded) {
            Column(modifier = Modifier.fillMaxWidth()) {
                subTypes.forEach { (key, label) ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onToggleItem(key) }
                            .padding(start = 32.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        FilterCheckCircle(checked = key in selected)
                        Spacer(Modifier.width(12.dp))
                        Text(
                            text = label,
                            color = scheme.textPrimary,
                            fontSize = 14.sp
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FilterCheckCircle(checked: Boolean) {
    val scheme = LocalAnonGramScheme.current
    Box(
        modifier = Modifier
            .size(22.dp)
            .clip(CircleShape)
            .background(if (checked) scheme.accent else scheme.surface)
            .border(1.5.dp, if (checked) scheme.accent else scheme.textMuted, CircleShape),
        contentAlignment = Alignment.Center
    ) {
        if (checked) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = null,
                tint = scheme.onAccent,
                modifier = Modifier.size(14.dp)
            )
        }
    }
}

private fun formatActionSummary(ev: GroupRemoteApi.GroupRecentActionDto, isRu: Boolean): String {
    val actor = ev.actorName.ifBlank { ev.actorId.take(8) }
    val localized = if (isRu) GroupStringsRu else GroupStringsEn
    val summary = when (ev.eventType) {
        "GROUP_INFO" -> when (ev.summary) {
            "avatar_removed" -> localized.serviceAvatarRemoved(actor)
            "avatar_updated" -> if (isRu) "$actor изменил(а) фото группы" else "$actor changed the group photo"
            "wallpaper_updated" -> localized.actionWallpaperUpdated(actor)
            "appearance_updated" -> localized.actionAppearanceUpdated(actor)
            "screenshots_blocked" -> localized.actionScreenshotsBlocked(actor)
            "screenshots_allowed" -> localized.actionScreenshotsAllowed(actor)
            "copy_forward_blocked" -> localized.actionCopyForwardBlocked(actor)
            "copy_forward_allowed" -> localized.actionCopyForwardAllowed(actor)
            "recent_actions_opened" -> localized.actionRecentActionsOpened(actor)
            "recent_actions_closed" -> localized.actionRecentActionsClosed(actor)
            "chat_events_updated" -> localized.actionChatEventsUpdated(actor)
            "members_hidden" -> "$actor · ${localized.groupHideMembers}"
            "members_visible" -> localized.actionGroupSettingsChanged(actor)
            "title_updated" -> localized.actionGroupSettingsChanged(actor)
            "greeting_updated" -> localized.actionGreetingUpdated(actor)
            "greeting_removed" -> localized.actionGreetingRemoved(actor)
            "group_created" -> if (isRu) "$actor создал(а) группу" else "$actor created the group"
            else -> if (isRu) "$actor обновил(а) настройки группы" else "$actor updated group settings"
        }
        "MSG_MODERATED" -> localized.actionMessageModerated(actor)
        "MEMBER_JOINED_VIA_LINK" -> localized.serviceMemberJoinedViaLink(
            if (ev.summary == ev.actorId) actor else ev.targetName.ifBlank { ev.summary.take(10) }
        )
        "MEMBER_JOINED_PUBLIC" -> localized.serviceMemberJoined(actor)
        "MEMBER_JOINED", "MEMBER_ADDED" -> localized.serviceMemberAdded(actor, ev.targetName.ifBlank { ev.summary.take(10) })
        "MEMBER_LEFT" -> if (isRu) "$actor покинул(а) группу" else "$actor left the group"
        "MEMBER_BANNED" -> localized.actionGroupMemberBanned(actor)
        "MEMBER_UNBANNED" -> localized.actionGroupMemberUnbanned(actor)
        "ADMIN_APPOINTED" -> localized.actionGroupAdminAppointed(actor, ev.targetName.ifBlank { ev.summary.take(10) })
        "ADMIN_REVOKED" -> localized.actionGroupAdminRevoked(actor, ev.targetName.ifBlank { ev.summary.take(10) })
        "MEMBER_REMOVED" -> if (isRu) "$actor исключил(а) участника" else "$actor removed a member"
        "ADMIN_RIGHTS" -> if (isRu) "$actor изменил(а) права администратора" else "$actor updated admin rights"
        "MEMBER_TAG" -> if (isRu) "$actor изменил(а) тег участника" else "$actor changed a member's tag"
        "GROUP_ENCRYPTION" -> {
            val mode = if (ev.summary.startsWith("SENDER_KEYS:")) localized.senderKeysMode else localized.pairwiseMode
            val devices = if (ev.summary.endsWith(":MASTER_ONLY")) localized.groupMasterOnly else localized.groupAllDevices
            "$actor · ${localized.groupEncryptionChanged} · $mode · $devices"
        }
        "MEMBER_RIGHTS" -> "$actor · ${localized.groupMemberRightsChanged}"
        "JOIN_REQUEST_REJECTED" -> "$actor · ${localized.groupJoinRequestRejected} · ${ev.targetName.ifBlank { ev.summary.take(10) }}"
        "JOIN_REQUEST_CREATED" -> localized.actionGroupJoinRequestCreated(actor)
        "JOIN_REQUEST_APPROVED" -> localized.actionGroupJoinRequestApproved(actor, ev.targetName.ifBlank { ev.summary.take(10) })
        "OWNERSHIP_TRANSFERRED" -> localized.actionGroupOwnershipTransferred(actor, ev.targetName.ifBlank { ev.summary.take(10) })
        "INVITE_LINKS" -> if (ev.summary == "invite_revoked") {
            if (isRu) "$actor отозвал(а) пригласительную ссылку" else "$actor revoked an invite link"
        } else {
            if (isRu) "$actor обновил(а) пригласительную ссылку" else "$actor updated an invite link"
        }
        "MSG_DELETED" -> if (isRu) "$actor удалил(а) сообщение" else "$actor deleted a message"
        "MSG_EDITED" -> if (isRu) "$actor изменил(а) сообщение" else "$actor edited a message"
        "MSG_PINNED" -> if (isRu) "$actor закрепил(а) сообщение" else "$actor pinned a message"
        "VIDEO_CHATS" -> if (isRu) "$actor начал(а) видеочат" else "$actor started a video chat"
        else -> if (isRu) "$actor выполнил(а) действие" else "$actor performed an action"
    }

    val labels = mapOf(
        "sendText" to localized.permSendText,
        "sendPhotos" to localized.permPhotos,
        "sendVideos" to localized.permVideos,
        "sendVoiceMessages" to localized.permVoice,
        "sendVideoMessages" to localized.permVideoMessages,
        "sendStickersAndGifs" to localized.permStickersGifs,
        "addMembers" to localized.adminInviteLinksRight,
        "pinMessages" to localized.permPinMessages,
        "changeGroupInfo" to localized.permChangeGroupInfo,
        "moderateMessages" to localized.adminDeleteMessagesRight,
        "removeMembers" to localized.adminRemoveMembersRight,
        "editGreeting" to localized.adminGreetingsRight,
        "manageGroupBans" to localized.adminBanMembersRight,
        "appointGroupAdmins" to localized.adminAppointRight,
        "title" to localized.groupNamePlaceholder,
        "description" to localized.descriptionOptional,
        "publicUsername" to localized.inviteLinks,
        "groupType" to localized.groupType,
        "historyVisibility" to localized.chatHistory,
        "permissionsJson" to localized.permissionsTitle,
        "slowModeSeconds" to localized.slowModeTitle,
        "sendFiles" to localized.permFiles,
        "sendMusic" to localized.permMusic,
        "embedLinks" to localized.permEmbedLinks,
        "sendPolls" to localized.permPolls,
        "sendContactsAndGeo" to localized.permContactsGeo,
        "autoDeleteSeconds" to localized.autoDeleteMessages,
        "reactionsMode" to localized.reactions,
        "joinApprovalRequired" to localized.joinRequestsTitle,
        "restrictCopyForward" to localized.permRestrictCopyForward,
        "blockScreenshots" to localized.permBlockScreenshots,
        "chatEvents.JOINS" to localized.groupChatEventJoins,
        "chatEvents.ADDITIONS" to localized.groupChatEventAdditions,
        "chatEvents.PROFILE" to localized.groupChatEventProfile,
        "chatEvents.OTHER" to localized.groupChatEventOther,
        "chatTheme" to localized.appearanceChatTheme,
        "profileColorIndex" to localized.appearanceProfileColor,
        "wallpaperId" to localized.appearanceWallpaperTitle,
        "wallpaperPhotoSpec" to localized.appearanceWallpaperTitle,
        "wallpaperBlur" to localized.appearanceWallpaperBlur,
        "wallpaperDim" to localized.appearanceWallpaperDim,
        "wallpaperMotion" to localized.appearanceWallpaperMotion
    )
    val details = ev.changes.mapNotNull { change ->
        val label = labels[change.field] ?: return@mapNotNull null
        when (change.enabled) {
            true -> "$label ↑"
            false -> "$label ↓"
            null -> label
        }
    }.distinct()
    return if (details.isEmpty()) summary else "$summary · ${details.joinToString(", ")}"
}
