package com.anongram.app.features.chats.group.i18n

import com.anongram.app.features.chats.group.domain.GroupDetailsUi
import com.anongram.app.features.chats.messages.domain.ChatMessage

internal fun groupServiceLabel(
    msg: ChatMessage,
    groupDetails: GroupDetailsUi?,
    groupStrings: GroupStrings
): String {
    val actorIdNorm = msg.senderId?.trim()?.lowercase()?.removePrefix("dm_").orEmpty()
    val actor = groupDetails?.members?.firstOrNull {
        it.id.trim().lowercase().removePrefix("dm_") == actorIdNorm
    }?.name?.takeIf { it.isNotBlank() && !it.equals(actorIdNorm.take(10), true) }
        ?: msg.senderName?.takeIf { it.isNotBlank() }
        ?: "Anon"
    val target = msg.serviceTargetName.orEmpty()
    return when (msg.serviceAction) {
        "GROUP_CREATED" -> groupStrings.serviceGroupCreated(actor, target.ifBlank { groupDetails?.title.orEmpty() })
        "MEMBER_JOINED" -> groupStrings.serviceMemberJoined(actor)
        "MEMBER_JOINED_LINK" -> groupStrings.serviceMemberJoinedViaLink(actor)
        "MEMBER_ADDED" -> groupStrings.serviceMemberAdded(actor, target)
        "MEMBER_REMOVED" -> groupStrings.serviceMemberRemoved(actor, target)
        "MEMBER_BANNED" -> groupStrings.actionGroupMemberBanned(actor)
        "MEMBER_UNBANNED" -> groupStrings.actionGroupMemberUnbanned(actor)
        "ADMIN_APPOINTED" -> groupStrings.actionGroupAdminAppointed(actor, target)
        "ADMIN_REVOKED" -> groupStrings.actionGroupAdminRevoked(actor, target)
        "ADMIN_RIGHTS", "MEMBER_RIGHTS", "MEMBER_TAG" -> "$actor · ${groupStrings.groupMemberRightsChanged}"
        "GROUP_INFO" -> groupStrings.actionGroupSettingsChanged(actor)
        "INVITE_LINKS" -> groupStrings.actionGroupInviteChanged(actor)
        "MEMBER_LEFT" -> groupStrings.serviceMemberLeft(actor)
        "TITLE_CHANGED" -> groupStrings.serviceTitleChanged(actor, target)
        "AVATAR_UPDATED" -> groupStrings.serviceAvatarUpdated(actor)
        "AVATAR_REMOVED" -> groupStrings.serviceAvatarRemoved(actor)
        "MSG_DELETED_ADMIN" -> groupStrings.serviceMsgDeletedByAdmin(actor, target)
        "MSG_PINNED" -> groupStrings.serviceMessagePinned(actor)
        else -> msg.text.ifBlank { actor }
    }
}
