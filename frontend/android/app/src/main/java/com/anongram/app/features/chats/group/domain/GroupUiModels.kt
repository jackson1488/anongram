package com.anongram.app.features.chats.group.domain

import com.anongram.app.features.chats.messages.domain.MessageAttachment

import com.anongram.app.features.chats.messages.state.SelfDestruct
import com.anongram.app.features.profile.avatar.ProfileAvatar

enum class GroupMemberRole {
    OWNER,
    ADMIN,
    MEMBER
}

enum class GroupType {
    PRIVATE,
    PUBLIC
}

enum class ChatHistoryVisibility {
    HIDDEN,
    VISIBLE
}

enum class GroupReactionsMode {
    ALL,
    SOME,
    OFF
}

/** Group profile rows use actual account identity, never their visible role/tag or display name. */
internal fun isOwnGroupMember(memberId: String, viewerId: String?): Boolean {
    val member = memberId.trim().lowercase().removePrefix("dm_").removePrefix("0x")
    val viewer = viewerId.orEmpty().trim().lowercase().removePrefix("dm_").removePrefix("0x")
    return member == "self_owner" || (viewer.isNotEmpty() && member == viewer)
}

data class GroupMemberUi(
    val id: String,
    val name: String,
    val handle: String? = null,
    val statusText: String = "",
    val isOnline: Boolean = false,
    val role: GroupMemberRole = GroupMemberRole.MEMBER,
    val customTag: String? = null,
    val avatarUri: String? = null,
    val avatarResId: Int? = null,
    val customPermissions: GroupPermissionsUi? = null,
    val adminPermissions: GroupPermissionsUi? = null,
    val tagColor: Int = -1,
    val appointedBy: String = "",
    val hiddenFromRoster: Boolean = false
)

/**
 * Детализированные разрешения участников группы (как в Telegram: 6 основных + 10 подтипов медиа).
 */
enum class PendingGroupAdminPermission(val wireName: String) {
    EDIT_MEMBER_TAGS("editMemberTags"),
    MANAGE_BROADCASTS("manageBroadcasts"),
    ANONYMOUS_ADMIN("anonymousAdmin")
}

data class GroupPermissionsUi(
    val sendText: Boolean = true,
    val sendPhotos: Boolean = true,
    val sendVideos: Boolean = true,
    val sendStickersAndGifs: Boolean = true,
    val sendMusic: Boolean = true,
    val sendFiles: Boolean = true,
    val sendVoiceMessages: Boolean = true,
    val sendVideoMessages: Boolean = true,
    val embedLinks: Boolean = true,
    val sendPolls: Boolean = true,
    val sendContactsAndGeo: Boolean = true,
    val addMembers: Boolean = true,
    val pinMessages: Boolean = true,
    val changeOwnTag: Boolean = false,
    val changeGroupInfo: Boolean = true,
    val restrictCopyForward: Boolean = false,
    val blockScreenshots: Boolean = false,
    val removeMembers: Boolean = false,
    val moderateMessages: Boolean = false,
    val editGreeting: Boolean = false,
    val banMembers: Boolean = false,
    val appointAdmins: Boolean = false,
    val pendingAdminPermissions: Set<PendingGroupAdminPermission> = emptySet()
) {
    val mediaEnabledCount: Int
        get() = listOf(
            sendPhotos, sendVideos, sendStickersAndGifs, sendMusic, sendFiles,
            sendVoiceMessages, sendVideoMessages, embedLinks, sendPolls, sendContactsAndGeo
        ).count { it }

    val anyMediaEnabled: Boolean get() = mediaEnabledCount > 0

    val totalEnabledCount: Int
        get() = listOf(
            sendText, sendPhotos, sendVideos, sendStickersAndGifs, sendMusic, sendFiles,
            sendVoiceMessages, sendVideoMessages, embedLinks, sendPolls, sendContactsAndGeo,
            addMembers, pinMessages, changeOwnTag, changeGroupInfo,
            !restrictCopyForward, !blockScreenshots
        ).count { it }

    val totalRulesCount: Int get() = 17

    fun allowsMessage(text: String, attachment: MessageAttachment?): Boolean {
        if (text.isNotBlank() && !sendText) return false
        if (!embedLinks && Regex("""https?://|www[.]|anongram://group-invite/""", RegexOption.IGNORE_CASE).containsMatchIn(text)) return false
        return when (attachment) {
            null -> sendText
            is MessageAttachment.Voice -> sendVoiceMessages
            is MessageAttachment.VideoCircle -> sendVideoMessages
            is MessageAttachment.Sticker -> sendStickersAndGifs
            is MessageAttachment.Photo ->
                if (attachment.isVideo) sendVideos else sendPhotos
            is MessageAttachment.MediaAlbum ->
                attachment.items.all { if (it.isVideo) sendVideos else sendPhotos }
            is MessageAttachment.Music,
            is MessageAttachment.MusicGroup -> sendMusic
            is MessageAttachment.File,
            is MessageAttachment.FileGroup -> sendFiles
            is MessageAttachment.Geo,
            is MessageAttachment.Contact -> sendContactsAndGeo
        }
    }

    fun withAllMedia(enabled: Boolean): GroupPermissionsUi = copy(
        sendPhotos = enabled,
        sendVideos = enabled,
        sendStickersAndGifs = enabled,
        sendMusic = enabled,
        sendFiles = enabled,
        sendVoiceMessages = enabled,
        sendVideoMessages = enabled,
        embedLinks = enabled,
        sendPolls = enabled,
        sendContactsAndGeo = enabled
    )
}

enum class SlowModeOption(val seconds: Int, val labelRu: String, val labelEn: String) {
    OFF(0, "Нет", "Off"),
    SEC_5(5, "5 сек", "5s"),
    SEC_10(10, "10 сек", "10s"),
    SEC_30(30, "30 сек", "30s"),
    MIN_1(60, "1 мин", "1m"),
    MIN_5(300, "5 мин", "5m"),
    MIN_15(900, "15 мин", "15m"),
    HOUR_1(3600, "1 ч", "1h");

    companion object {
        fun fromSeconds(sec: Int): SlowModeOption =
            entries.minByOrNull { kotlin.math.abs(it.seconds - sec) } ?: OFF
    }
}

data class GroupInviteJoinedUserUi(
    val publicId: String,
    val displayName: String,
    val avatarSpec: String = "",
    val joinedAtSec: Long = 0L
)

data class GroupInviteLinkUi(
    val id: String,
    val url: String,
    val label: String = "",
    val isPrimary: Boolean = false,
    val expireSeconds: Long? = null,
    val usageLimit: Int? = null,
    val usesCount: Int = 0,
    val requireApproval: Boolean = false,
    val isRevoked: Boolean = false,
    val joinedUsers: List<GroupInviteJoinedUserUi> = emptyList()
)

data class GroupAppearanceUi(
    val profileColorIndex: Int = -1,
    val backgroundEmoji: String = "",
    val emojiPackName: String = "",
    val emojiStatus: String = "",
    val wallpaperId: String = "",
    val chatTheme: String = "",
    val wallpaperBlur: Boolean = false,
    val wallpaperPhotoSpec: String = "",
    val wallpaperDim: Int = 0,
    val wallpaperMotion: Boolean = false
)

data class GroupJoinRequestUi(
    val publicId: String,
    val displayName: String,
    val avatarSpec: String = "",
    val createdAtSec: Long = 0L
)

data class GroupJoinEventUi(
    val id: Long,
    val memberId: String,
    val displayName: String,
    val createdAtSec: Long,
    val serviceAction: String = "MEMBER_JOINED_LINK",
    val actorId: String = memberId,
    val actorName: String = displayName
)

enum class GroupChatEventCategory {
    JOINS, ADDITIONS, PROFILE, OTHER;

    companion object {
        fun forAction(action: String?): GroupChatEventCategory = when (action) {
            "MEMBER_JOINED", "MEMBER_JOINED_LINK" -> JOINS
            "MEMBER_ADDED" -> ADDITIONS
            "TITLE_CHANGED", "AVATAR_UPDATED", "AVATAR_REMOVED" -> PROFILE
            else -> OTHER
        }
    }
}

internal const val GROUP_GREETING_LIMIT = 100

data class GroupGreetingUi(
    val id: Long = 0,
    val text: String = "",
    val photoSpec: String = "",
    val joinedAtSec: Long = 0,
    val clientId: String = ""
)

data class GroupDetailsUi(
    val groupId: String,
    val title: String,
    val description: String = "",
    val groupType: GroupType = GroupType.PRIVATE,
    val publicHandle: String = "",
    val historyVisibility: ChatHistoryVisibility = ChatHistoryVisibility.HIDDEN,
    val topicsEnabled: Boolean = false,
    val reactionsMode: GroupReactionsMode = GroupReactionsMode.ALL,
    val greetingEnabled: Boolean = false,
    val canEditGreeting: Boolean = false,
    val greetings: List<GroupGreetingUi> = emptyList(),
    val receivedGreetings: List<GroupGreetingUi> = emptyList(),
    val protectContent: Boolean = false,
    val selfDestruct: SelfDestruct = SelfDestruct.OFF,
    val permissions: GroupPermissionsUi = GroupPermissionsUi(),
    val slowModeSeconds: Int = 0,
    val members: List<GroupMemberUi> = emptyList(),
    val inviteLinks: List<GroupInviteLinkUi> = emptyList(),
    val isMuted: Boolean = false,
    val showAddMembersBanner: Boolean = true,
    val appearance: GroupAppearanceUi = GroupAppearanceUi(),
    val encryptionMode: String = "PAIRWISE",
    val deliveryDevices: String = "LEGACY",
    val epoch: Int = 1,
    val joinApprovalRequired: Boolean = false,
    val recentActionsPublic: Boolean = false,
    val pendingJoinRequests: List<GroupJoinRequestUi> = emptyList(),
    val recentActionsRevision: Long = 0,
    val memberJoinEvents: List<GroupJoinEventUi> = emptyList(),
    val moderatedMessageIds: List<String> = emptyList(),
    val hiddenChatEvents: Set<GroupChatEventCategory> = emptySet(),
    val viewerBanned: Boolean = false,
    val bannedMembers: List<GroupMemberUi> = emptyList(),
    val hideMembers: Boolean = false,
    val avatarSpecFromServer: String? = null,
    val rosterCheckpoint: String? = null
) {
    val visibleMembers: List<GroupMemberUi>
        get() = members.filterNot { it.hiddenFromRoster }

    val primaryInviteLink: GroupInviteLinkUi?
        get() = inviteLinks.firstOrNull { it.isPrimary && !it.isRevoked } ?: inviteLinks.firstOrNull { !it.isRevoked }

    val adminsCount: Int
        get() = members.count { it.role == GroupMemberRole.OWNER || it.role == GroupMemberRole.ADMIN }
}

data class GroupCreateDraft(
    val title: String,
    val memberIds: List<String>,
    val initialMembers: List<GroupMemberUi>,
    val selfDestruct: SelfDestruct = SelfDestruct.OFF,
    val initialAvatar: ProfileAvatar? = null
)
