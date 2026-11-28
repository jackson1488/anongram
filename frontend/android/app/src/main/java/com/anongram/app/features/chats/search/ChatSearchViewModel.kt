package com.anongram.app.features.chats.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.core.db.schema.chats.ChatsDbDao
import com.anongram.app.features.chats.common.IChatSession
import com.anongram.app.features.chats.data.ChatListRepository
import com.anongram.app.features.chats.messages.domain.ChatMessage
import com.anongram.app.features.contacts.common.Contact
import com.anongram.app.features.contacts.data.ContactRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class GlobalMessageSearchHit(
    val session: IChatSession,
    val message: ChatMessage
)

/** Результаты глобального оффлайн-поиска по чатам, людям и сообщениям/медиа из БД. */
data class ChatSearchResults(
    val hasQuery: Boolean = false,
    val chats: List<IChatSession> = emptyList(),
    val people: List<Contact> = emptyList(),
    val messages: List<GlobalMessageSearchHit> = emptyList()
)

/**
 * State-холдер экрана поиска: оффлайн-поиск по чатам (название, отпечаток, превью),
 * людям (контакты) и всем сообщениям/описаниям видео/файлам в зашифрованной `anongram.db`.
 */
class ChatSearchViewModel(
    private val chatsRepository: ChatListRepository,
    private val contactsRepository: ContactRepository
) : ViewModel() {

    val query = MutableStateFlow("")

    private val sessions = MutableStateFlow<List<IChatSession>>(emptyList())
    private val contacts = MutableStateFlow<List<Contact>>(emptyList())
    private val dbMessageHits = MutableStateFlow<List<GlobalMessageSearchHit>>(emptyList())
    private var dbSearchJob: Job? = null

    val results: StateFlow<ChatSearchResults> =
        combine(query, sessions, contacts, dbMessageHits) { q, chats, people, msgHits ->
            val trimmed = q.trim()
            if (trimmed.isEmpty()) {
                ChatSearchResults(hasQuery = false)
            } else {
                ChatSearchResults(
                    hasQuery = true,
                    chats = chats.filter {
                        it.title.contains(trimmed, true) ||
                            it.fingerprint.contains(trimmed, true) ||
                            it.lastMessagePreview.contains(trimmed, true)
                    }.take(SEARCH_LIMIT),
                    people = people.filter {
                        it.name.contains(trimmed, true) ||
                            it.fingerprint.contains(trimmed, true)
                    }.take(SEARCH_LIMIT),
                    messages = msgHits
                )
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ChatSearchResults())

    init {
        viewModelScope.launch {
            sessions.value = chatsRepository.loadSessions()
            contacts.value = contactsRepository.loadContacts()
        }
    }

    fun onQueryChange(value: String) {
        query.value = value
        val trimmed = value.trim()
        dbSearchJob?.cancel()
        if (trimmed.isEmpty() || !AnonGramEncryptedDb.isUnlocked()) {
            dbMessageHits.value = emptyList()
            return
        }
        dbSearchJob = viewModelScope.launch {
            val hits = withContext(Dispatchers.IO) {
                val sessionMap = sessions.value.associateBy { it.id }
                ChatsDbDao.searchMessagesGlobal(trimmed, limit = 40).mapNotNull { hit ->
                    val session = sessionMap[hit.chatId] ?: return@mapNotNull null
                    GlobalMessageSearchHit(session = session, message = hit.message)
                }
            }
            if (query.value.trim() == trimmed) {
                dbMessageHits.value = hits
            }
        }
    }

    private companion object {
        const val SEARCH_LIMIT = 20
    }
}
