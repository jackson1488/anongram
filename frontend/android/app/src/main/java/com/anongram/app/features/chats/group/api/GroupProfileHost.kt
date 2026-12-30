package com.anongram.app.features.chats.group.api

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.safeStatusBarPadding
import com.anongram.app.features.chats.group.profile.components.GroupMemberActionsMenu
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import com.anongram.app.core.ui.AnonToastController
import com.anongram.app.features.chats.group.data.DbGroupRepository
import com.anongram.app.features.chats.group.domain.GroupMemberRole
import com.anongram.app.features.chats.group.domain.GroupMemberUi
import com.anongram.app.features.chats.group.i18n.GroupI18n
import kotlinx.coroutines.launch
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.anongram.app.core.navigation.AnonGramSubScreenTransitionHost
import com.anongram.app.features.chats.group.GroupChatSession
import com.anongram.app.features.chats.group.data.InMemoryGroupRepository
import com.anongram.app.features.chats.group.domain.ChatHistoryVisibility
import com.anongram.app.features.chats.group.domain.GroupReactionsMode
import com.anongram.app.features.chats.group.domain.IGroupRepository
import com.anongram.app.features.chats.group.invites.GroupInviteLinksScreen
import com.anongram.app.features.chats.group.invites.GroupNewLinkScreen
import com.anongram.app.features.chats.group.members.GroupAddMembersScreen
import com.anongram.app.features.chats.group.members.GroupMemberPermissionsScreen
import com.anongram.app.features.chats.group.members.GroupMembersListScreen
import com.anongram.app.features.chats.group.profile.GroupProfileScreen
import com.anongram.app.features.chats.group.settings.GroupAppearanceScreen
import com.anongram.app.features.chats.group.settings.GroupEditScreen
import com.anongram.app.features.chats.group.settings.GroupPermissionsScreen
import com.anongram.app.features.chats.group.settings.GroupTypeScreen
import com.anongram.app.features.chats.messages.domain.ChatMessage
import com.anongram.app.features.contacts.common.Contact

enum class GroupSubScreen(val depth: Int) {
    PROFILE(0),
    NOTIFICATIONS(1),
    SHORTCUT(1),
    ADD_MEMBERS(1),
    EDIT(1),
    TYPE(2),
    ENCRYPTION(2),
    PERMISSIONS(2),
    CHAT_EVENTS(2),
    GREETING(2),
    APPEARANCE(2),
    INVITE_LINKS(2),
    NEW_LINK(3),
    JOIN_REQUESTS(2),
    RECENT_ACTIONS(2),
    ADMINS(2),
    MEMBERS(2),
    BANNED_MEMBERS(3),
    ADD_ADMIN(3),
    ADD_ADMIN_RIGHTS(4),
    MEMBER_PERMISSIONS(3),
    MEMBER_PROFILE(1)
}

/**
 * Навигационный хост профиля и настроек группы на [AnonGramSubScreenTransitionHost]
 * с `PredictiveBackHandler` и пробросом `onInnerScreenActiveChange`.
 */
@Composable
fun GroupProfileHost(
    session: GroupChatSession,
    messages: List<ChatMessage>,
    contacts: List<Contact>,
    activeSessions: List<com.anongram.app.features.chats.common.IChatSession> = emptyList(),
    onOpenTargetSession: (com.anongram.app.features.chats.common.IChatSession) -> Unit = {},
    ownerName: String = "Anon",
    initialScreen: GroupSubScreen = GroupSubScreen.PROFILE,
    repository: IGroupRepository = InMemoryGroupRepository,
    onInnerScreenActiveChange: (Boolean) -> Unit = {},
    onLeaveGroup: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenChat: (() -> Unit)? = null,
    initialMemberProfileId: String? = null,
    appScheme: com.anongram.app.core.theme.AnonGramScheme = com.anongram.app.core.theme.LocalAnonGramScheme.current,
    onOpenDirectPeer: ((String, String, (com.anongram.app.features.chats.common.IChatSession) -> Unit) -> Unit)? = null,
    peerProfileContent: @Composable (com.anongram.app.features.chats.common.IChatSession, () -> Unit, (Boolean) -> Unit) -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val currentProfileAvatar by com.anongram.app.features.profile.avatar.ProfileAvatarStore.avatar.collectAsState()
    val ownerAvatarUri = remember(currentProfileAvatar) {
        when (val av = currentProfileAvatar) {
            is com.anongram.app.features.profile.avatar.ProfileAvatar.Photo -> av.uriString
            is com.anongram.app.features.profile.avatar.ProfileAvatar.Video -> av.uriString
            else -> null
        }
    }
    val ensured = remember(session.id, ownerAvatarUri) {
        val g = repository.ensureGroup(session = session, ownerName = ownerName)
        if (!ownerAvatarUri.isNullOrBlank() && g.members.firstOrNull()?.avatarUri.isNullOrBlank()) {
            val owner = g.members.firstOrNull()
            if (owner != null) {
                repository.addMembers(g.groupId, listOf(owner.copy(avatarUri = ownerAvatarUri)))
            }
        }
        g
    }
    val allGroups by repository.groupsFlow.collectAsState()
    val group = allGroups[session.id] ?: ensured
    val viewerId = com.anongram.app.features.auth.data.crypto.KeystoreVault(context).loadIdentity()?.publicId
    val viewer = group.members.firstOrNull { it.id.equals(viewerId, ignoreCase = true) }
    val viewerIsOwner = viewer?.role == GroupMemberRole.OWNER
    val adminGrants = viewer?.adminPermissions.takeIf { viewer?.role == GroupMemberRole.ADMIN }
    val canAppointAdmins = viewerIsOwner || adminGrants?.appointAdmins == true
    val canOpenAdmins = viewerIsOwner || viewer?.role == GroupMemberRole.ADMIN
    val strings = GroupI18n.current
    val scope = rememberCoroutineScope()
    var banTarget by remember(session.id) { mutableStateOf<GroupMemberUi?>(null) }
    var unbanTarget by remember(session.id) { mutableStateOf<GroupMemberUi?>(null) }
    val canManageBans = viewerIsOwner || adminGrants?.banMembers == true

    fun canEditRestrictions(member: GroupMemberUi): Boolean =
        member.id != viewer?.id && member.role != GroupMemberRole.OWNER &&
            (viewerIsOwner || adminGrants?.banMembers == true && member.role == GroupMemberRole.MEMBER)


    fun canEditMember(member: GroupMemberUi): Boolean = when {
        member.role == GroupMemberRole.OWNER -> viewerIsOwner && member.id == viewer?.id
        member.role == GroupMemberRole.ADMIN && member.id == viewer?.id -> true
        viewerIsOwner -> true
        member.role == GroupMemberRole.ADMIN -> canAppointAdmins && member.appointedBy == viewer?.id
        else -> false
    }
    fun canBanMember(member: GroupMemberUi): Boolean =
        member.id != viewer?.id && member.role != GroupMemberRole.OWNER &&
            (viewerIsOwner || adminGrants?.banMembers == true && member.role == GroupMemberRole.MEMBER)

    val canManageInviteLinks = viewerIsOwner || group.members.any {
        it.id.equals(viewerId, ignoreCase = true) &&
            it.role == com.anongram.app.features.chats.group.domain.GroupMemberRole.ADMIN &&
            it.adminPermissions?.addMembers == true
    }
    val effectivePermissions = viewerId?.let {
        com.anongram.app.features.chats.group.data.DbGroupRepository.effectivePermissionsFor(group, it)
    }
    com.anongram.app.core.ui.SecureWindowCapture(
        enabled = group.protectContent || group.permissions.blockScreenshots || effectivePermissions?.blockScreenshots == true,
        blurOnBackground = true
    )

    val canManageGreeting = viewerIsOwner || group.canEditGreeting || effectivePermissions?.editGreeting == true

    var currentScreen by remember(session.id, initialScreen) { mutableStateOf(initialScreen) }
    var backStack by remember(session.id, initialScreen) { mutableStateOf(listOf(initialScreen)) }
    var selectedMemberProfileId by remember(session.id, initialMemberProfileId) { mutableStateOf(initialMemberProfileId) }
    var selectedMemberForPermsId by remember(session.id) { mutableStateOf<String?>(null) }
    var editRestrictionsOnly by remember(session.id) { mutableStateOf(false) }

    LaunchedEffect(group.viewerBanned) {
        if (group.viewerBanned) onClose()
    }
    var appearanceInner by remember(session.id) { mutableStateOf(false) }
    var memberProfileInner by remember(session.id) { mutableStateOf(false) }
    var greetingInner by remember(session.id) { mutableStateOf(false) }

    fun navigateTo(target: GroupSubScreen) {
        backStack = backStack + target
        currentScreen = target
    }

    fun openMemberProfile(member: com.anongram.app.features.chats.group.domain.GroupMemberUi) {
        if (com.anongram.app.features.chats.group.domain.isOwnGroupMember(member.id,viewerId)) return
        selectedMemberProfileId = member.id
        navigateTo(GroupSubScreen.MEMBER_PROFILE)
    }

    fun popBack() {
        memberProfileInner = false
        greetingInner = false
        if (backStack.size > 1) {
            backStack = backStack.dropLast(1)
            currentScreen = backStack.last()
        } else {
            onClose()
        }
    }

    androidx.compose.runtime.SideEffect {
        onInnerScreenActiveChange(backStack.size > 1 || appearanceInner || memberProfileInner || greetingInner)
    }

    fun openMemberPermissions(member: GroupMemberUi, restrictionsOnly: Boolean) {
        if (restrictionsOnly && !canEditRestrictions(member) || !restrictionsOnly && !canEditMember(member)) return
        editRestrictionsOnly = restrictionsOnly
        selectedMemberForPermsId = member.id
        navigateTo(GroupSubScreen.MEMBER_PERMISSIONS)
    }
    fun openMemberBan(member: GroupMemberUi) {
        if (canBanMember(member)) banTarget = member
    }

    AnonGramSubScreenTransitionHost(
        targetState = currentScreen,
        previousState = backStack.getOrNull(backStack.size - 2),
        depthOf = { it.depth },
        canGoBack = backStack.size > 1 && !appearanceInner && !memberProfileInner && !greetingInner,
        onBack = ::popBack,
        swipeEdgeOnly = false,
        captureSwipeInitialPass = true,
        keepSwipeBackAvailable = true,
        modifier = modifier.fillMaxSize()
    ) { screen ->
        when (screen) {
            GroupSubScreen.PROFILE -> {
                GroupProfileScreen(
                    group = group,
                    messages = messages,
                    sourceSession = session,
                    activeSessions = activeSessions,
                    onOpenTargetSession = onOpenTargetSession,
                    onBack = onClose,
                    onOpenChat = onOpenChat ?: onClose,
                    onCreateShortcut = { navigateTo(GroupSubScreen.SHORTCUT) },
                    onOpenEdit = { navigateTo(GroupSubScreen.EDIT) },
                    onOpenAddMembers = { navigateTo(GroupSubScreen.ADD_MEMBERS) },
                    onOpenInviteLinks = { navigateTo(GroupSubScreen.INVITE_LINKS) },
                    onOpenJoinRequests = { navigateTo(GroupSubScreen.JOIN_REQUESTS) },
                    onOpenGreeting = if (canManageGreeting) {
                        { navigateTo(GroupSubScreen.GREETING) }
                    } else null,
                    onOpenRecentActions = { navigateTo(GroupSubScreen.RECENT_ACTIONS) },
                    onOpenRosterVerification = if (group.viewerBanned) null else {
                        { navigateTo(GroupSubScreen.ENCRYPTION) }
                    },
                    onOpenMemberProfile = ::openMemberProfile,
                    onOpenMemberPermissions = { openMemberPermissions(it, false) },
                    canEditMember = ::canEditMember,
                    onOpenAdmins = if (canOpenAdmins) { { navigateTo(GroupSubScreen.ADMINS) } } else null,
                    onOpenMembers = if (!group.hideMembers || group.visibleMembers.isNotEmpty()) {
                        { navigateTo(GroupSubScreen.MEMBERS) }
                    } else null,
                    canBanMember = ::canBanMember,
                    onBanMember = ::openMemberBan,
                    onOpenBannedMembers = if (canManageBans) { { navigateTo(GroupSubScreen.BANNED_MEMBERS) } } else null,
                    onToggleMute = { repository.setMuted(group.groupId, !group.isMuted) },
                    onOpenNotificationSettings = { navigateTo(GroupSubScreen.NOTIFICATIONS) },
                    onMuteForever = { repository.setMuted(group.groupId, true) },
                    onSetMemberRole = { mid, role -> repository.updateMemberRole(group.groupId, mid, role) },
                    onRemoveMember = { mid -> repository.removeMember(group.groupId, mid) },
                    onLeaveGroup = {
                        repository.deleteOrLeaveGroup(group.groupId)
                        onLeaveGroup()
                    }
                )
            }

            GroupSubScreen.MEMBER_PROFILE -> {
                val member = group.members.firstOrNull {
                    it.id == selectedMemberProfileId &&
                        !com.anongram.app.features.chats.group.domain.isOwnGroupMember(it.id, viewerId)
                }
                if (member != null) {
                    val memberId = member.id.trim().removePrefix("dm_").removePrefix("0x").lowercase()
                    val peerChat = activeSessions.firstOrNull {
                        it is com.anongram.app.features.chats.direct.DirectChatSession &&
                            com.anongram.app.features.chats.direct.PeerPresenceStore.matchesPeer(it.id,memberId)
                    }
                    val profileSession = peerChat ?: com.anongram.app.features.chats.direct.DirectChatSession(
                        id = "dm_$memberId", title = member.name, fingerprint=memberId,
                        lastMessagePreview="",lastMessageEpochMs=0L,isOnline=member.isOnline,
                        avatarUri=member.avatarUri,avatarResId=member.avatarResId)
                    Box(Modifier.fillMaxSize()) {
                        peerProfileContent(profileSession, ::popBack) { memberProfileInner = it }
                        val editRights = member.role == GroupMemberRole.ADMIN && canEditMember(member)
                        val restrict = canEditRestrictions(member)
                        val promote = member.role == GroupMemberRole.MEMBER && canAppointAdmins
                        val remove = member.role != GroupMemberRole.OWNER &&
                            effectivePermissions?.removeMembers == true &&
                            (viewerIsOwner || member.role == GroupMemberRole.MEMBER)
                        val ban = canBanMember(member)
                        if (!memberProfileInner && (editRights || restrict || promote || remove || ban)) {
                            val colors = LocalAnonGramScheme.current
                            var expanded by remember(member.id) { mutableStateOf(false) }
                            Box(Modifier.align(Alignment.TopEnd).safeStatusBarPadding()
                                .padding(top = 8.dp, end = 64.dp)) {
                                IconButton(
                                    onClick = { expanded = true },
                                    modifier = Modifier.clip(CircleShape).background(colors.card)
                                ) { Icon(Icons.Filled.MoreVert, strings.memberPermissionsTitle, tint = colors.textPrimary) }
                                GroupMemberActionsMenu(
                                    member = member,
                                    expanded = expanded, onDismiss = { expanded = false },
                                    onEditRights = if (editRights) {{ openMemberPermissions(member, false) }} else null,
                                    onEditRestrictions = if (restrict) {{ openMemberPermissions(member, true) }} else null,
                                    onPromote = if (promote) {{
                                        selectedMemberForPermsId = member.id
                                        navigateTo(GroupSubScreen.ADD_ADMIN_RIGHTS)
                                    }} else null,
                                    onBan = if (ban) {{ openMemberBan(member) }} else null,
                                    onRemove = if (remove) {{ repository.removeMember(group.groupId, member.id) }} else null
                                )
                            }
                        }
                    }
                } else {
                    LaunchedEffect(Unit) { popBack() }
                }
            }

            GroupSubScreen.NOTIFICATIONS -> {
                com.anongram.app.features.settings.notifications.ui.special.NotificationsSettingsDialog(
                    session = session.copy(title = group.title),
                    onDismiss = ::popBack
                )
            }

            GroupSubScreen.SHORTCUT -> {
                com.anongram.app.features.chats.shortcuts.ui.ChatShortcutPreviewScreen(session, ::popBack)
            }

            GroupSubScreen.ADD_MEMBERS -> {
                GroupAddMembersScreen(
                    group = group,
                    contacts = contacts,
                    onAddMember = { member -> com.anongram.app.features.chats.group.data.DbGroupRepository.addMemberConfirmed(group.groupId, member) },
                    onOpenInviteLinks = if (canManageInviteLinks) {
                        { navigateTo(GroupSubScreen.INVITE_LINKS) }
                    } else null,
                    onBack = ::popBack
                )
            }

            GroupSubScreen.EDIT -> {
                GroupEditScreen(
                    group = group,
                    onSaveInfo = { newTitle, newDesc ->
                        repository.updateGroupInfo(group.groupId, newTitle, newDesc)
                    },
                    onToggleHistoryVisibility = {
                        val next = if (group.historyVisibility == ChatHistoryVisibility.VISIBLE) {
                            ChatHistoryVisibility.HIDDEN
                        } else {
                            ChatHistoryVisibility.VISIBLE
                        }
                        repository.updateGroupSettings(
                            groupId = group.groupId,
                            groupType = group.groupType,
                            publicHandle = group.publicHandle,
                            historyVisibility = next,
                            topicsEnabled = group.topicsEnabled,
                            reactionsMode = group.reactionsMode,
                            greetingEnabled = group.greetingEnabled,
                            protectContent = group.protectContent
                        )
                    },
                    onToggleTopics = { enabled ->
                        repository.updateGroupSettings(
                            groupId = group.groupId,
                            groupType = group.groupType,
                            publicHandle = group.publicHandle,
                            historyVisibility = group.historyVisibility,
                            topicsEnabled = enabled,
                            reactionsMode = group.reactionsMode,
                            greetingEnabled = group.greetingEnabled,
                            protectContent = group.protectContent
                        )
                    },
                    onCycleReactions = {
                        val next = when (group.reactionsMode) {
                            GroupReactionsMode.ALL -> GroupReactionsMode.SOME
                            GroupReactionsMode.SOME -> GroupReactionsMode.OFF
                            GroupReactionsMode.OFF -> GroupReactionsMode.ALL
                        }
                        repository.updateGroupSettings(
                            groupId = group.groupId,
                            groupType = group.groupType,
                            publicHandle = group.publicHandle,
                            historyVisibility = group.historyVisibility,
                            topicsEnabled = group.topicsEnabled,
                            reactionsMode = next,
                            greetingEnabled = group.greetingEnabled,
                            protectContent = group.protectContent
                        )
                    },
                    onToggleGreeting = { if (canManageGreeting) navigateTo(GroupSubScreen.GREETING) },
                    onOpenChatEvents = { if (viewerIsOwner) navigateTo(GroupSubScreen.CHAT_EVENTS) },
                    onOpenGroupType = { navigateTo(GroupSubScreen.TYPE) },
                    onOpenEncryption = { if (viewerIsOwner) navigateTo(GroupSubScreen.ENCRYPTION) },
                    onOpenPermissions = { navigateTo(GroupSubScreen.PERMISSIONS) },
                    onOpenAppearance = { navigateTo(GroupSubScreen.APPEARANCE) },
                    onOpenInviteLinks = { navigateTo(GroupSubScreen.INVITE_LINKS) },
                    onOpenAdmins = { navigateTo(GroupSubScreen.ADMINS) },
                    onOpenMembers = { navigateTo(GroupSubScreen.MEMBERS) },
                    onOpenRecentActions = { navigateTo(GroupSubScreen.RECENT_ACTIONS) },
                    onOpenJoinRequests = { navigateTo(GroupSubScreen.JOIN_REQUESTS) },
                    onDeleteAndLeave = {
                        repository.deleteOrLeaveGroup(group.groupId)
                        onLeaveGroup()
                    },
                    onBack = ::popBack
                )
            }

            GroupSubScreen.ENCRYPTION -> {
                com.anongram.app.features.chats.group.settings.GroupEncryptionScreen(group, viewerIsOwner, ::popBack)
            }

            GroupSubScreen.TYPE -> {
                GroupTypeScreen(
                    group = group,
                    sourceSession = session,
                    activeSessions = activeSessions,
                    onOpenTargetSession = onOpenTargetSession,
                    onSave = { type, handle, protect, joinApp, applyLinks ->
                        repository.updateGroupSettings(
                            groupId = group.groupId,
                            groupType = type,
                            publicHandle = handle,
                            historyVisibility = group.historyVisibility,
                            topicsEnabled = group.topicsEnabled,
                            reactionsMode = group.reactionsMode,
                            greetingEnabled = group.greetingEnabled,
                            protectContent = protect,
                            joinApprovalRequired = joinApp,
                            applyToExistingLinks = applyLinks
                        )
                    },
                    onBack = ::popBack
                )
            }

            GroupSubScreen.GREETING -> {
                if (canManageGreeting) {
                    com.anongram.app.features.chats.group.settings.GroupGreetingScreen(
                        group = group,
                        onSave = { repository.updateGreeting(group.groupId, it) },
                        sourceSession = session,
                        activeSessions = activeSessions,
                        onOpenTargetSession = onOpenTargetSession,
                        onOpenDirectPeer = onOpenDirectPeer,
                        onInnerScreenActiveChange = { greetingInner = it },
                        onBack = ::popBack
                    )
                }
            }

            GroupSubScreen.CHAT_EVENTS -> {
                if (viewerIsOwner) {
                    com.anongram.app.features.chats.group.settings.GroupChatEventsScreen(
                        hiddenEvents = group.hiddenChatEvents,
                        onSave = { repository.setChatEventVisibility(group.groupId, it) },
                        onBack = ::popBack
                    )
                }
            }

            GroupSubScreen.PERMISSIONS -> {
                GroupPermissionsScreen(
                    group = group,
                    onSave = { perms, slowMode ->
                        repository.updatePermissions(group.groupId, perms, slowMode.seconds)
                    },
                    onBack = ::popBack
                )
            }

            GroupSubScreen.APPEARANCE -> {
                if (viewerIsOwner) {
                    GroupAppearanceScreen(
                        group = group,
                        onApply = { appearance -> repository.updateAppearance(group.groupId, appearance) },
                        onBack = ::popBack,
                        appScheme = appScheme,
                        onInnerScreenActiveChange={appearanceInner=it}
                    )
                }
            }

            GroupSubScreen.INVITE_LINKS -> {
                GroupInviteLinksScreen(
                    group = group,
                    onResetPrimaryLink = if (viewerIsOwner) {
                        { repository.resetPrimaryInviteLink(group.groupId) }
                    } else null,
                    onOpenCreateLink = { navigateTo(GroupSubScreen.NEW_LINK) },
                    onRevokeLink = { linkId -> repository.revokeInviteLink(group.groupId, linkId) },
                    onBack = ::popBack
                )
            }

            GroupSubScreen.NEW_LINK -> {
                GroupNewLinkScreen(
                    onCreateLink = { name, expiresAt, maxUsers, requiresApproval ->
                        val expireUnixSec = expiresAt?.let { (it / 1000L).coerceAtLeast(1L) }
                        repository.createInviteLink(
                            groupId = group.groupId,
                            expireSeconds = expireUnixSec,
                            usageLimit = maxUsers,
                            requireApproval = requiresApproval,
                            label = name
                        )
                    },
                    onBack = ::popBack
                )
            }

            GroupSubScreen.JOIN_REQUESTS -> {
                com.anongram.app.features.chats.group.invites.GroupJoinRequestsScreen(
                    group = group,
                    onBack = ::popBack
                )
            }

            GroupSubScreen.RECENT_ACTIONS -> {
                com.anongram.app.features.chats.group.settings.GroupRecentActionsScreen(
                    group = group,
                    onTogglePublicAccess = { allowAll ->
                        repository.setRecentActionsAccess(group.groupId, allowAll)
                    },
                    onBack = ::popBack
                )
            }

            GroupSubScreen.ADMINS -> {
                if (canOpenAdmins) GroupMembersListScreen(
                    group = group,
                    adminsOnly = true,
                    onOpenAddMembers = { navigateTo(GroupSubScreen.MEMBERS) },
                    onOpenAddAdmin = { navigateTo(GroupSubScreen.ADD_ADMIN) },
                    onOpenInviteLinks = { if (canManageInviteLinks) navigateTo(GroupSubScreen.INVITE_LINKS) },
                    onOpenMemberPermissions = { openMemberPermissions(it, false) },
                    onSetMemberRole = { mid, role -> repository.updateMemberRole(group.groupId, mid, role) },
                    onRemoveMember = { mid -> repository.removeMember(group.groupId, mid) },
                    canManageMembers = viewerIsOwner,
                    viewerId = viewer?.id,
                    canAppointAdmins = canAppointAdmins,
                    canEditMember = ::canEditMember,
                    canBanMember = ::canBanMember,
                    onBanMember = ::openMemberBan,
                    canRemoveMembers = effectivePermissions?.removeMembers == true,
                    canAddMembers = effectivePermissions?.addMembers == true,
                    canManageInviteLinks = canManageInviteLinks,
                    onOpenMemberProfile = ::openMemberProfile,
                    onBack = ::popBack
                )
            }

            GroupSubScreen.ADD_ADMIN -> {
                if (canAppointAdmins) com.anongram.app.features.chats.group.members.GroupAddAdminScreen(
                    group = group,
                    onSelectMemberForAdmin = { m ->
                        selectedMemberForPermsId = m.id
                        navigateTo(GroupSubScreen.ADD_ADMIN_RIGHTS)
                    },
                    onBack = ::popBack
                )
            }

            GroupSubScreen.ADD_ADMIN_RIGHTS -> {
                val candidate = group.members.firstOrNull { it.id == selectedMemberForPermsId }
                if (candidate != null && canAppointAdmins && candidate.role == GroupMemberRole.MEMBER) {
                    GroupMemberPermissionsScreen(
                        group = group,
                        member = candidate,
                        isViewerOwner = viewerIsOwner,
                        actingAdminGrants = adminGrants,
                        promoteToAdminMode = true,
                        onSave = { perms, newTag, tagColor ->
                            DbGroupRepository.saveAdminPermissions(
                                group.groupId, candidate.id, perms, newTag, tagColor, promote = true
                            ).onSuccess {
                                backStack = backStack.filterNot {
                                    it == GroupSubScreen.ADD_ADMIN || it == GroupSubScreen.ADD_ADMIN_RIGHTS
                                }
                                currentScreen = backStack.lastOrNull() ?: GroupSubScreen.ADMINS
                            }
                        },
                        onRemoveFromGroup = {},
                        onBack = ::popBack
                    )
                }
            }

            GroupSubScreen.MEMBERS -> {
                GroupMembersListScreen(
                    group = group,
                    adminsOnly = false,
                    onOpenAddMembers = { navigateTo(GroupSubScreen.ADD_MEMBERS) },
                    onOpenInviteLinks = { if (canManageInviteLinks) navigateTo(GroupSubScreen.INVITE_LINKS) },
                    onOpenMemberPermissions = { openMemberPermissions(it, false) },
                    canEditMember = ::canEditMember,
                    canBanMember = ::canBanMember,
                    onBanMember = ::openMemberBan,
                    onOpenBannedMembers = if (canManageBans) { { navigateTo(GroupSubScreen.BANNED_MEMBERS) } } else null,
                    onPromoteMember = if (canAppointAdmins) {{
                        selectedMemberForPermsId = it.id
                        navigateTo(GroupSubScreen.ADD_ADMIN_RIGHTS)
                    }} else null,
                    onEditRestrictions = { openMemberPermissions(it, true) },
                    canEditRestrictions = ::canEditRestrictions,
                    onHideMembersChange = if (viewerIsOwner) {{ hidden ->
                        scope.launch {
                            DbGroupRepository.setMembersHidden(group.groupId, hidden).onFailure {
                                AnonToastController.show(strings.groupMemberUpdateFailed)
                            }
                        }
                    }} else null,
                    onSetMemberRole = { mid, role -> repository.updateMemberRole(group.groupId, mid, role) },
                    onRemoveMember = { mid -> repository.removeMember(group.groupId, mid) },
                    canManageMembers = viewerIsOwner,
                    viewerId = viewer?.id,
                    canRemoveMembers = effectivePermissions?.removeMembers == true,
                    canAddMembers = effectivePermissions?.addMembers == true,
                    canManageInviteLinks = canManageInviteLinks,
                    onOpenMemberProfile = ::openMemberProfile,
                    onBack = ::popBack
                )
            }

            GroupSubScreen.BANNED_MEMBERS -> {
                if (canManageBans) {
                    GroupMembersListScreen(
                        group = group, adminsOnly = false, onOpenAddMembers = {},
                        onSetMemberRole = { _, _ -> }, onRemoveMember = {},
                        onUnbanMember = { unbanTarget = it }, onBack = ::popBack
                    )
                }
            }

            GroupSubScreen.MEMBER_PERMISSIONS -> {
                val targetMember = group.members.firstOrNull { it.id == selectedMemberForPermsId }
                if (targetMember != null && (if (editRestrictionsOnly) {
                    canEditRestrictions(targetMember)
                } else canEditMember(targetMember))) {
                    val editingSelf = targetMember.id == viewer?.id
                    GroupMemberPermissionsScreen(
                        group = group,
                        member = targetMember,
                        isViewerOwner = viewerIsOwner,
                        actingAdminGrants = adminGrants,
                        editingOwnTag = editingSelf,
                        editRestrictionsOnly = editRestrictionsOnly,
                        onSave = { perms, newTag, tagColor ->
                            if (!editRestrictionsOnly && targetMember.role != GroupMemberRole.MEMBER) {
                                DbGroupRepository.saveAdminPermissions(
                                    group.groupId, targetMember.id, perms, newTag, tagColor, promote = false
                                )
                            } else {
                                DbGroupRepository.saveMemberRestrictions(
                                    group.groupId, targetMember.id, perms, newTag, tagColor, canEditTag = viewerIsOwner
                                )
                            }
                        },
                        onBan = if (canBanMember(targetMember)) { { openMemberBan(targetMember) } } else null,
                        onTransferOwnership = {
                            repository.transferOwnership(group.groupId, targetMember.id)
                        },
                        onRemoveFromGroup = { repository.removeMember(group.groupId, targetMember.id) },
                        onDemote = if (targetMember.role == GroupMemberRole.ADMIN && !editingSelf) {
                            { repository.updateMemberRole(group.groupId, targetMember.id, GroupMemberRole.MEMBER) }
                        } else null,
                        onBack = ::popBack
                    )
                }
            }
        }
    }
    unbanTarget?.let { target ->
        val scheme = com.anongram.app.core.theme.LocalAnonGramScheme.current
        AlertDialog(
            onDismissRequest = { unbanTarget = null },
            containerColor = scheme.card,
            title = { Text(strings.groupUnbanMember, color = scheme.textPrimary) },
            text = { Text(strings.groupUnbanConfirm, color = scheme.textSecondary) },
            dismissButton = {
                TextButton(onClick = { unbanTarget = null }) { Text(strings.cancel, color = scheme.textPrimary) }
            },
            confirmButton = {
                TextButton(onClick = {
                    unbanTarget = null
                    scope.launch {
                        DbGroupRepository.updateGroupBan(group.groupId, target.id, banned = false)
                            .onFailure { AnonToastController.show(strings.groupMemberUpdateFailed) }
                    }
                }) { Text(strings.groupUnbanMember, color = scheme.accent) }
            }
        )
    }
    banTarget?.let { target ->
        val scheme = com.anongram.app.core.theme.LocalAnonGramScheme.current
        AlertDialog(
            onDismissRequest = { banTarget = null },
            containerColor = scheme.card,
            title = { Text(strings.banFromGroup, color = scheme.textPrimary) },
            text = { Text(strings.banFromGroupConfirm, color = scheme.textSecondary) },
            dismissButton = {
                TextButton(onClick = { banTarget = null }) { Text(strings.cancel, color = scheme.textPrimary) }
            },
            confirmButton = {
                TextButton(onClick = {
                    banTarget = null
                    scope.launch {
                        DbGroupRepository.banMember(group.groupId, target.id).onSuccess {
                            if (currentScreen == GroupSubScreen.MEMBER_PERMISSIONS) popBack()
                        }.onFailure { AnonToastController.show(strings.groupMemberUpdateFailed) }
                    }
                }) { Text(strings.banFromGroup, color = scheme.accent) }
            }
        )
    }
}
