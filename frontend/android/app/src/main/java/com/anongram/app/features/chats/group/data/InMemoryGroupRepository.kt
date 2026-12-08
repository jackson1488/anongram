package com.anongram.app.features.chats.group.data

import com.anongram.app.features.chats.common.ChatSecurityTier
import com.anongram.app.features.chats.group.GroupChatSession
import com.anongram.app.features.chats.group.domain.ChatHistoryVisibility
import com.anongram.app.features.chats.group.domain.GroupCreateDraft
import com.anongram.app.features.chats.group.domain.GroupDetailsUi
import com.anongram.app.features.chats.group.domain.GroupInviteLinkUi
import com.anongram.app.features.chats.group.domain.GroupMemberRole
import com.anongram.app.features.chats.group.domain.GroupMemberUi
import com.anongram.app.features.chats.group.domain.GroupPermissionsUi
import com.anongram.app.features.chats.group.domain.GroupReactionsMode
import com.anongram.app.features.chats.group.domain.GroupType
import com.anongram.app.features.chats.group.domain.IGroupRepository
import com.anongram.app.features.chats.messages.state.SelfDestruct
import com.anongram.app.features.profile.avatar.ProfileAvatar
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.security.SecureRandom

/**
 * Локальная in-memory реализация [IGroupRepository] для UI-каркаса групповых чатов.
 */
object InMemoryGroupRepository : IGroupRepository {

    private val _groupsFlow = MutableStateFlow<Map<String, GroupDetailsUi>>(emptyMap())
    override val groupsFlow: StateFlow<Map<String, GroupDetailsUi>> = _groupsFlow.asStateFlow()

    private val random = SecureRandom()
    private val linkAlphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_-"

    private fun generateInviteUrl(): String {
        val code = buildString(16) {
            repeat(16) { append(linkAlphabet[random.nextInt(linkAlphabet.length)]) }
        }
        return "anongram.me/+$code"
    }

    override fun ensureGroup(session: GroupChatSession, ownerName: String): GroupDetailsUi {
        _groupsFlow.value[session.id]?.let { return it }
        val owner = GroupMemberUi(
            id = "me_owner",
            name = ownerName.ifBlank { "Anon" },
            isOnline = true,
            role = GroupMemberRole.OWNER
        )
        val primaryLink = GroupInviteLinkUi(
            id = "primary_${session.id}",
            url = generateInviteUrl(),
            isPrimary = true
        )
        val created = GroupDetailsUi(
            groupId = session.id,
            title = session.title,
            description = session.description,
            groupType = if (session.isPublic) GroupType.PUBLIC else GroupType.PRIVATE,
            slowModeSeconds = session.slowModeSec,
            members = listOf(owner),
            inviteLinks = listOf(primaryLink),
            isMuted = session.isMuted
        )
        _groupsFlow.update { it + (session.id to created) }
        return created
    }

    override fun createGroup(draft: GroupCreateDraft, ownerName: String): GroupChatSession {
        val id = "grp_${System.currentTimeMillis()}"
        val cleanTitle = draft.title.trim().ifBlank { "Новая группа" }
        val owner = GroupMemberUi(
            id = "me_owner",
            name = ownerName.ifBlank { "Anon" },
            isOnline = true,
            role = GroupMemberRole.OWNER
        )
        val members = buildList {
            add(owner)
            draft.initialMembers.forEach { m ->
                if (none { it.id == m.id }) add(m.copy(role = GroupMemberRole.MEMBER))
            }
        }
        val primaryLink = GroupInviteLinkUi(
            id = "primary_$id",
            url = generateInviteUrl(),
            isPrimary = true
        )
        val details = GroupDetailsUi(
            groupId = id,
            title = cleanTitle,
            selfDestruct = draft.selfDestruct,
            members = members,
            inviteLinks = listOf(primaryLink),
            showAddMembersBanner = true
        )
        _groupsFlow.update { it + (id to details) }
        draft.initialAvatar?.let { GroupAvatarStore.addAvatar(id, it) }

        val avatarUri = (draft.initialAvatar as? ProfileAvatar.Photo)?.uri?.toString()
            ?: (draft.initialAvatar as? ProfileAvatar.Video)?.uri?.toString()

        return GroupChatSession(
            id = id,
            title = cleanTitle,
            fingerprint = "GRP-" + id.takeLast(8).uppercase(),
            lastMessagePreview = "",
            lastMessageEpochMs = System.currentTimeMillis(),
            tier = ChatSecurityTier.POST_QUANTUM,
            avatarUri = avatarUri,
            memberCount = members.size,
            description = "",
            isPublic = false,
            slowModeSec = 0
        )
    }

    override fun updateGroupInfo(groupId: String, title: String, description: String) {
        update(groupId) { it.copy(title = title.trim().ifBlank { it.title }, description = description.trim()) }
    }

    override fun updateGroupSettings(
        groupId: String,
        groupType: GroupType,
        publicHandle: String,
        historyVisibility: ChatHistoryVisibility,
        topicsEnabled: Boolean,
        reactionsMode: GroupReactionsMode,
        greetingEnabled: Boolean,
        protectContent: Boolean
    ) {
        update(groupId) {
            it.copy(
                groupType = groupType,
                publicHandle = publicHandle.trim(),
                historyVisibility = historyVisibility,
                topicsEnabled = topicsEnabled,
                reactionsMode = reactionsMode,
                greetingEnabled = greetingEnabled,
                protectContent = protectContent
            )
        }
    }

    override fun updateSelfDestruct(groupId: String, selfDestruct: SelfDestruct) {
        update(groupId) { it.copy(selfDestruct = selfDestruct) }
    }

    override fun updatePermissions(groupId: String, permissions: GroupPermissionsUi, slowModeSeconds: Int) {
        update(groupId) { it.copy(permissions = permissions, slowModeSeconds = slowModeSeconds) }
    }

    override fun addMembers(groupId: String, members: List<GroupMemberUi>) {
        if (members.isEmpty()) return
        update(groupId) { current ->
            val incomingById = members.associateBy { it.id }
            val updatedExisting = current.members.map { existing ->
                val upd = incomingById[existing.id]
                if (upd != null) existing.copy(
                    avatarUri = upd.avatarUri ?: existing.avatarUri,
                    name = upd.name.ifBlank { existing.name }
                ) else existing
            }
            val existingIds = current.members.mapTo(mutableSetOf()) { it.id }
            val toAdd = members.filter { it.id !in existingIds }
            current.copy(members = updatedExisting + toAdd)
        }
    }

    override fun removeMember(groupId: String, memberId: String) {
        update(groupId) { current ->
            current.copy(members = current.members.filterNot { it.id == memberId && it.role != GroupMemberRole.OWNER })
        }
    }

    override fun updateMemberRole(groupId: String, memberId: String, role: GroupMemberRole) {
        update(groupId) { current ->
            current.copy(
                members = current.members.map { m ->
                    if (m.id == memberId && m.role != GroupMemberRole.OWNER) m.copy(role = role) else m
                }
            )
        }
    }

    override fun updateMemberTag(groupId: String, memberId: String, customTag: String?) {
        val cleanTag = customTag?.trim()?.take(16)?.takeIf { it.isNotEmpty() }
        update(groupId) { current ->
            current.copy(
                members = current.members.map { m ->
                    if (m.id == memberId) m.copy(customTag = cleanTag) else m
                }
            )
        }
    }

    override fun createInviteLink(
        groupId: String,
        expireSeconds: Long?,
        usageLimit: Int?,
        requireApproval: Boolean,
        label: String
    ): GroupInviteLinkUi {
        val link = GroupInviteLinkUi(
            id = "lnk_${System.currentTimeMillis()}",
            url = generateInviteUrl(),
            label = label.trim(),
            isPrimary = false,
            expireSeconds = expireSeconds,
            usageLimit = usageLimit,
            requireApproval = requireApproval
        )
        update(groupId) { it.copy(inviteLinks = it.inviteLinks + link) }
        return link
    }

    override fun resetPrimaryInviteLink(groupId: String): GroupInviteLinkUi {
        val fresh = GroupInviteLinkUi(
            id = "primary_${System.currentTimeMillis()}",
            url = generateInviteUrl(),
            isPrimary = true
        )
        update(groupId) { current ->
            val others = current.inviteLinks.filterNot { it.isPrimary }
            current.copy(inviteLinks = listOf(fresh) + others)
        }
        return fresh
    }

    override fun revokeInviteLink(groupId: String, linkId: String) {
        update(groupId) { current ->
            current.copy(
                inviteLinks = current.inviteLinks.map { l ->
                    if (l.id == linkId) l.copy(isRevoked = true) else l
                }
            )
        }
    }

    override fun dismissAddMembersBanner(groupId: String) {
        update(groupId) { it.copy(showAddMembersBanner = false) }
    }

    override fun setMuted(groupId: String, muted: Boolean) {
        update(groupId) { it.copy(isMuted = muted) }
    }

    override fun addGroupAvatar(groupId: String, avatar: ProfileAvatar) {
        GroupAvatarStore.addAvatar(groupId, avatar)
    }

    override fun setPrimaryGroupAvatar(groupId: String, index: Int) {
        GroupAvatarStore.setPrimaryAvatar(groupId, index)
    }

    override fun removeGroupAvatar(groupId: String, index: Int) {
        GroupAvatarStore.removeAvatarAt(groupId, index)
    }

    override fun deleteOrLeaveGroup(groupId: String) {
        _groupsFlow.update { it - groupId }
        GroupAvatarStore.clearGroup(groupId)
    }

    private inline fun update(groupId: String, transform: (GroupDetailsUi) -> GroupDetailsUi) {
        _groupsFlow.update { map ->
            val cur = map[groupId] ?: return@update map
            map + (groupId to transform(cur))
        }
    }
}
