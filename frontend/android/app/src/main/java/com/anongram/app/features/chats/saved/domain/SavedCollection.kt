package com.anongram.app.features.chats.saved.domain

import com.anongram.app.features.chats.messages.domain.ChatMessage
import com.anongram.app.features.chats.messages.domain.MessageAttachment
import com.anongram.app.features.chats.messages.domain.matchesQuery

const val SAVED_ALL = "all"
const val SAVED_NOTES = "notes"
const val SAVED_UNKNOWN = "unknown"

data class SavedCollection(val key: String, val sourceId: String?, val fallbackTitle: String, val messages: List<ChatMessage>) {
    val latest: ChatMessage? get() = messages.lastOrNull()
}

fun ChatMessage.savedCollectionKey(): String =
    savedOrigin?.let { "source:" + it.chatId }
        ?: if (id.startsWith("fwd_")) SAVED_UNKNOWN else SAVED_NOTES

fun savedCollections(messages: List<ChatMessage>): List<SavedCollection> =
    messages.groupBy { it.savedCollectionKey() }.map { (key, items) ->
        val sorted = items.sortedWith(compareBy<ChatMessage> { it.epochMs }.thenBy { it.id })
        val origin = sorted.lastOrNull()?.savedOrigin
        SavedCollection(key, origin?.chatId, origin?.chatTitle.orEmpty(), sorted)
    }.sortedWith(compareByDescending<SavedCollection> { it.key == SAVED_NOTES }
        .thenByDescending { it.latest?.epochMs ?: 0 })

fun savedMessagesFor(messages: List<ChatMessage>, key: String): List<ChatMessage> =
    if (key == SAVED_ALL) messages else messages.filter { it.savedCollectionKey() == key }

enum class SavedMediaTab { CHATS, MEDIA, FILES, LINKS, MUSIC, VOICE, GIF }

fun availableSavedTabs(messages: List<ChatMessage>): List<SavedMediaTab> =
    SavedMediaTab.entries.filter { tab -> tab == SavedMediaTab.CHATS || messages.any { it.matchesSavedTab(tab) } }

fun ChatMessage.matchesSavedTab(tab: SavedMediaTab): Boolean = when(tab) {
    SavedMediaTab.CHATS -> true
    SavedMediaTab.MEDIA -> attachment is MessageAttachment.Photo || attachment is MessageAttachment.MediaAlbum || attachment is MessageAttachment.VideoCircle
    SavedMediaTab.FILES -> attachment is MessageAttachment.File || attachment is MessageAttachment.FileGroup
    SavedMediaTab.LINKS -> linkPreview != null || Regex("https?://").containsMatchIn(text)
    SavedMediaTab.MUSIC -> attachment is MessageAttachment.Music || attachment is MessageAttachment.MusicGroup
    SavedMediaTab.VOICE -> attachment is MessageAttachment.Voice || attachment is MessageAttachment.VideoCircle
    SavedMediaTab.GIF -> when(val item=attachment) {
        is MessageAttachment.Photo -> item.label.contains("gif",ignoreCase=true) || item.uri?.endsWith(".gif",ignoreCase=true)==true
        is MessageAttachment.File -> item.name.endsWith(".gif",ignoreCase=true)
        is MessageAttachment.FileGroup -> item.items.any { it.name.endsWith(".gif",ignoreCase=true) }
        is MessageAttachment.MediaAlbum -> item.items.any { it.uri.endsWith(".gif",ignoreCase=true) }
        else -> false
    }
}

fun ChatMessage.matchesSavedQuery(query: String): Boolean = query.isBlank() ||
    matchesQuery(query) || savedOrigin?.chatTitle?.contains(query, true) == true ||
    savedOrigin?.authorName?.contains(query, true) == true || savedTags.any { it.contains(query, true) }
