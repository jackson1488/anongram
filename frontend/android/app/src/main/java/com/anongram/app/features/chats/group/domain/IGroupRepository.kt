package com.anongram.app.features.chats.group.domain

import com.anongram.app.features.chats.group.GroupChatSession
import com.anongram.app.features.chats.messages.state.SelfDestruct
import com.anongram.app.features.profile.avatar.ProfileAvatar
import kotlinx.coroutines.flow.StateFlow

/**
 * Контракт репозитория групповых чатов.
 * Сейчас реализован локально ([com.anongram.app.features.chats.group.data.InMemoryGroupRepository]),
 * а следующий агент сможет подменить реализацию на серверный REST/WebSocket + E2EE без правок UI.
 */
interface IGroupRepository {
    val groupsFlow: StateFlow<Map<String, GroupDetailsUi>>

    fun ensureGroup(session: GroupChatSession, ownerName: String): GroupDetailsUi
    fun createGroup(draft: GroupCreateDraft, ownerName: String): GroupChatSession
    fun updateGroupInfo(groupId: String, title: String, description: String)
    fun updateGroupSettings(
        groupId: String,
        groupType: GroupType,
        publicHandle: String,
        historyVisibility: ChatHistoryVisibility,
        topicsEnabled: Boolean,
        reactionsMode: GroupReactionsMode,
        greetingEnabled: Boolean,
        protectContent: Boolean,
        joinApprovalRequired: Boolean? = null,
        applyToExistingLinks: Boolean = false,
        recentActionsPublic: Boolean? = null
    )
    fun updateSelfDestruct(groupId: String, selfDestruct: SelfDestruct)
    fun updatePermissions(groupId: String, permissions: GroupPermissionsUi, slowModeSeconds: Int)
    fun addMembers(groupId: String, members: List<GroupMemberUi>)
    fun removeMember(groupId: String, memberId: String)
    fun updateMemberRole(groupId: String, memberId: String, role: GroupMemberRole)
    fun transferOwnership(groupId: String, newOwnerId: String)
    suspend fun updateGreeting(groupId: String, greeting: GroupGreetingUi): Result<Unit>
    suspend fun setChatEventVisibility(groupId: String, hidden: Set<GroupChatEventCategory>): Result<Unit>
    suspend fun setRecentActionsAccess(groupId: String, allowAllMembers: Boolean): Result<Unit>
    suspend fun updateAppearance(groupId: String, appearance: GroupAppearanceUi): Result<Unit>
    fun upsertFromServerSnapshot(group: GroupDetailsUi)
    fun updateMemberTag(groupId: String, memberId: String, customTag: String?)
    fun updateMemberPermissionsAndTag(
        groupId: String,
        memberId: String,
        permissions: GroupPermissionsUi?,
        customTag: String?
    )
    fun createInviteLink(
        groupId: String,
        expireSeconds: Long?,
        usageLimit: Int?,
        requireApproval: Boolean,
        label: String
    ): GroupInviteLinkUi
    fun resetPrimaryInviteLink(groupId: String): GroupInviteLinkUi
    fun revokeInviteLink(groupId: String, linkId: String)
    fun dismissAddMembersBanner(groupId: String)
    fun setMuted(groupId: String, muted: Boolean)
    fun addGroupAvatar(groupId: String, avatar: ProfileAvatar)
    fun setPrimaryGroupAvatar(groupId: String, index: Int)
    fun removeGroupAvatar(groupId: String, index: Int)
    fun deleteOrLeaveGroup(groupId: String)
}
