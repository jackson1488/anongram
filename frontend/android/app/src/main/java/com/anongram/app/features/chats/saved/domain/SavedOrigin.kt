package com.anongram.app.features.chats.saved.domain

import com.anongram.app.features.chats.common.IChatSession
import com.anongram.app.features.chats.messages.domain.ChatMessage
import com.anongram.app.features.chats.messages.domain.MessageDirection

const val SAVED_CHAT_ID = "0"

/** Private provenance. Serialized only inside the authenticated self-sync payload. */
data class SavedOrigin(
    val chatId: String,
    val messageId: String,
    val chatTitle: String,
    val authorId: String? = null,
    val authorName: String? = null,
    val wasMine: Boolean = false,
    val subIndex: Int? = null,
    val authorAvatarSpec: String? = null,
    val chatAvatarSpec: String? = null
) {
    companion object {
        /** Local file or vault URLs cannot be resolved on a different device. */
        fun portableAvatar(raw: String?): String? = raw?.takeIf {
            it.length <= 256_000 && (it.startsWith("img|") || it.startsWith("emoji|"))
        }

        fun from(session: IChatSession, message: ChatMessage, selectionKey: String? = null): SavedOrigin? {
            if (session.id == SAVED_CHAT_ID) return message.savedOrigin
            val mine = message.direction == MessageDirection.OUTGOING
            return SavedOrigin(
                chatId = session.id,
                messageId = message.id,
                chatTitle = session.title,
                authorId = if (mine) null else message.senderId ?: session.id.takeIf { it.startsWith("dm_") }?.removePrefix("dm_"),
                authorName = if (mine) null else message.senderName ?: session.title,
                wasMine = mine,
                subIndex = selectionKey?.substringAfterLast("_", "")?.toIntOrNull()?.takeIf { selectionKey?.contains("#") == true },
                authorAvatarSpec = if (mine) null else (portableAvatar(message.senderAvatarUri)
                    ?: session.avatarUri?.takeIf { !session.id.startsWith("group_") }?.let(::portableAvatar)),
                chatAvatarSpec = portableAvatar(session.avatarUri)
            )
        }
    }
}

fun ChatMessage.savedDisplayIncoming(): Boolean =
    savedOrigin?.let { !it.wasMine } ?: (direction == MessageDirection.INCOMING)

fun ChatMessage.withoutSavedOrigin(): ChatMessage =
    if (savedOrigin == null && savedTags.isEmpty() && savedUpdatedAt == 0L) this else copy(savedOrigin = null, savedTags = emptySet(), savedUpdatedAt = 0L, savedUpdateId = "", senderId = null, senderName = null, senderAvatarUri = null)

/** Total order for concurrent private updates, independent of message creation time. */
fun ChatMessage.isNewerSavedRevisionThan(other: ChatMessage): Boolean =
    savedUpdatedAt > other.savedUpdatedAt ||
        (savedUpdatedAt == other.savedUpdatedAt && savedUpdateId >= other.savedUpdateId)

fun ChatMessage.newSavedRevision(previous: ChatMessage? = null): ChatMessage = copy(
    savedUpdatedAt = maxOf(System.currentTimeMillis(), savedUpdatedAt + 1, (previous?.savedUpdatedAt ?: 0L) + 1),
    savedUpdateId = java.util.UUID.randomUUID().toString()
)
