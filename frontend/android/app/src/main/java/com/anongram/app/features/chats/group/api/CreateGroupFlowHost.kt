package com.anongram.app.features.chats.group.api

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.anongram.app.core.navigation.AnonGramSubScreenTransitionHost
import com.anongram.app.core.navigation.resolveNavigationConfig
import com.anongram.app.core.navigation.swipeBackGesture
import com.anongram.app.features.settings.animations.data.AnimationsSettingsStore
import com.anongram.app.features.chats.group.GroupChatSession
import com.anongram.app.features.chats.group.create.CreateGroupDetailsScreen
import com.anongram.app.features.chats.group.create.CreateGroupMembersScreen
import com.anongram.app.features.chats.group.data.GroupAvatarStore
import com.anongram.app.features.chats.group.data.InMemoryGroupRepository
import com.anongram.app.features.chats.group.domain.ChatHistoryVisibility
import com.anongram.app.features.chats.group.domain.GroupCreateDraft
import com.anongram.app.features.chats.group.domain.GroupMemberRole
import com.anongram.app.features.chats.group.domain.GroupMemberUi
import com.anongram.app.features.chats.group.domain.GroupReactionsMode
import com.anongram.app.features.chats.group.domain.GroupType
import com.anongram.app.features.chats.group.domain.IGroupRepository
import com.anongram.app.features.chats.messages.state.SelfDestruct
import com.anongram.app.features.contacts.common.Contact
import com.anongram.app.features.profile.avatar.ProfileAvatar

private enum class CreateGroupStep(val depth: Int) {
    MEMBERS(0),
    DETAILS(1)
}

/**
 * Пошаговый хост создания группы:
 * Шаг 1: Выбор участников (контакты + 100 демо + глобальный поиск людей)
 * Шаг 2: Название, фото, тип (Частная/Публичная), автоудаление сообщений.
 */
@Composable
fun CreateGroupFlowHost(
    contacts: List<Contact>,
    ownerName: String,
    ownerId: String = "self",
    ownerAvatarUri: String? = null,
    repository: IGroupRepository = InMemoryGroupRepository,
    onInnerStepChange: (Boolean) -> Unit = {},
    onGroupCreated: (GroupChatSession) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    var step by remember { mutableStateOf(CreateGroupStep.MEMBERS) }
    var selectedContactsMap by remember { mutableStateOf<Map<String, Contact>>(emptyMap()) }
    var groupTitle by remember { mutableStateOf("") }
    var groupType by remember { mutableStateOf(GroupType.PRIVATE) }
    var publicHandle by remember { mutableStateOf("") }
    var selfDestruct by remember { mutableStateOf(SelfDestruct.OFF) }
    var selectedAvatar by remember { mutableStateOf<ProfileAvatar?>(null) }
    var pendingRestrictedContacts by remember { mutableStateOf<List<Contact>>(emptyList()) }
    var pendingInviteUrl by remember { mutableStateOf("") }
    var pendingCreatedSession by remember { mutableStateOf<GroupChatSession?>(null) }

    val animState by AnimationsSettingsStore.state.collectAsState()
    val navConfig = remember(animState) { resolveNavigationConfig(animState) }

    LaunchedEffect(step) {
        onInnerStepChange(step != CreateGroupStep.MEMBERS)
    }

    AnonGramSubScreenTransitionHost(
        targetState = step,
        previousState = if (step == CreateGroupStep.DETAILS) CreateGroupStep.MEMBERS else null,
        depthOf = { it.depth },
        canGoBack = step != CreateGroupStep.MEMBERS,
        onBack = {
            if (step == CreateGroupStep.DETAILS) {
                step = CreateGroupStep.MEMBERS
            } else {
                onClose()
            }
        },
        modifier = modifier.fillMaxSize()
    ) { currentStep ->
        when (currentStep) {
            CreateGroupStep.MEMBERS -> {
                CreateGroupMembersScreen(
                    contacts = contacts,
                    selectedContactsMap = selectedContactsMap,
                    onToggleMember = { c ->
                        selectedContactsMap = if (c.id in selectedContactsMap) {
                            selectedContactsMap - c.id
                        } else {
                            selectedContactsMap + (c.id to c)
                        }
                    },
                    onNext = { step = CreateGroupStep.DETAILS },
                    onBack = onClose
                )
            }

            CreateGroupStep.DETAILS -> {
                CreateGroupDetailsScreen(
                    title = groupTitle,
                    selectedMembers = selectedContactsMap.values.toList(),
                    selfDestruct = selfDestruct,
                    selectedAvatar = selectedAvatar,
                    onTitleChange = { groupTitle = it },
                    onSelfDestructChange = { selfDestruct = it },
                    onAvatarSelected = { selectedAvatar = it },
                    onConfirmCreate = {
                        val allChosen = selectedContactsMap.values.toList()
                        val restricted = allChosen.filter {
                            com.anongram.app.features.chats.group.members.isContactInviteRestricted(it)
                        }
                        val allowed = allChosen.filterNot {
                            com.anongram.app.features.chats.group.members.isContactInviteRestricted(it)
                        }
                        val initialMembers = allowed.map { c ->
                            GroupMemberUi(
                                id = c.publicIdHex.ifBlank { c.id },
                                name = c.name,
                                handle = c.handle,
                                avatarUri = c.avatarUri,
                                isOnline = c.isOnline,
                                role = GroupMemberRole.MEMBER
                            )
                        }
                        val draft = GroupCreateDraft(
                            title = groupTitle.trim(),
                            memberIds = allowed.map { it.publicIdHex.ifBlank { it.id } },
                            initialMembers = initialMembers,
                            selfDestruct = selfDestruct,
                            initialAvatar = selectedAvatar
                        )
                        val createdSession = repository.createGroup(
                            draft = draft,
                            ownerName = ownerName.ifBlank { "Anon" }
                        )
                        if (!ownerAvatarUri.isNullOrBlank()) {
                            repository.ensureGroup(createdSession, ownerName.ifBlank { "Anon" })
                        }
                        repository.updateGroupSettings(
                            groupId = createdSession.id,
                            groupType = groupType,
                            publicHandle = if (groupType == GroupType.PUBLIC) publicHandle.trim() else "",
                            historyVisibility = ChatHistoryVisibility.HIDDEN,
                            topicsEnabled = false,
                            reactionsMode = GroupReactionsMode.ALL,
                            greetingEnabled = false,
                            protectContent = false
                        )
                        val finalSession = createdSession.copy(isPublic = groupType == GroupType.PUBLIC)
                        if (restricted.isNotEmpty()) {
                            pendingRestrictedContacts = restricted
                            pendingInviteUrl = ""
                            pendingCreatedSession = finalSession
                        } else {
                            onGroupCreated(finalSession)
                        }
                    },
                    onBack = { step = CreateGroupStep.MEMBERS }
                )
            }
        }
    }

    val context = androidx.compose.ui.platform.LocalContext.current
    val rosterRevision by com.anongram.app.features.chats.group.crypto.GroupRosterTrust.revision.collectAsState()
    LaunchedEffect(pendingRestrictedContacts, pendingCreatedSession, repository.groupsFlow.collectAsState().value, rosterRevision) {
        val groupId = pendingCreatedSession?.id ?: return@LaunchedEffect
        val current = repository.groupsFlow.value[groupId] ?: return@LaunchedEffect
        if (com.anongram.app.features.chats.group.crypto.GroupRosterTrust.current(current) != null) {
            pendingInviteUrl = current.primaryInviteLink?.url?.let {
                com.anongram.app.features.chats.group.crypto.GroupTrustedInvite.forSharing(context, current, it)
            }.orEmpty()
        }
    }

    if (pendingRestrictedContacts.isNotEmpty()) {
        com.anongram.app.features.chats.group.members.GroupInviteRestrictedSheet(
            restrictedContacts = pendingRestrictedContacts,
            inviteUrl = pendingInviteUrl,
            onDismiss = {
                val sess = pendingCreatedSession
                pendingRestrictedContacts = emptyList()
                pendingCreatedSession = null
                if (sess != null) onGroupCreated(sess)
            }
        )
    }
}
