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
        modifier = modifier
            .fillMaxSize()
            .swipeBackGesture(
                enabled = navConfig.allowFullWidthSwipe && step == CreateGroupStep.DETAILS,
                onDragStart = {},
                onDragProgress = {},
                onDragEnd = { shouldClose ->
                    if (shouldClose) step = CreateGroupStep.MEMBERS
                }
            )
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
                    groupType = groupType,
                    publicHandle = publicHandle,
                    selfDestruct = selfDestruct,
                    selectedAvatar = selectedAvatar,
                    onTitleChange = { groupTitle = it },
                    onGroupTypeChange = { groupType = it },
                    onPublicHandleChange = { publicHandle = it },
                    onSelfDestructChange = { selfDestruct = it },
                    onAvatarSelected = { selectedAvatar = it },
                    onConfirmCreate = {
                        val initialMembers = selectedContactsMap.values.map { c ->
                            GroupMemberUi(
                                id = c.id,
                                name = c.name,
                                handle = c.handle,
                                avatarUri = c.avatarUri,
                                isOnline = c.isOnline,
                                role = GroupMemberRole.MEMBER
                            )
                        }
                        val draft = GroupCreateDraft(
                            title = groupTitle.trim(),
                            memberIds = selectedContactsMap.keys.toList(),
                            initialMembers = initialMembers,
                            selfDestruct = selfDestruct,
                            initialAvatar = selectedAvatar
                        )
                        val createdSession = repository.createGroup(
                            draft = draft,
                            ownerName = ownerName.ifBlank { "Anon" }
                        )
                        // Сохраняем аватар владельца в карточке участника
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
                        selectedAvatar?.let { avatar ->
                            GroupAvatarStore.addAvatar(createdSession.id, avatar)
                        }
                        onGroupCreated(
                            createdSession.copy(isPublic = groupType == GroupType.PUBLIC)
                        )
                    },
                    onBack = { step = CreateGroupStep.MEMBERS }
                )
            }
        }
    }
}
