package com.anongram.app.features.chats.state

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.features.chats.common.IChatSession
import com.anongram.app.features.chats.common.MuteDuration
import com.anongram.app.features.chats.data.ChatListRepository
import com.anongram.app.features.chats.data.InMemoryChatListRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * State-холдер главного меню чатов: режим выбора, мьют с длительностью,
 * архив, диалоги подтверждения. Compose-слой только читает [uiState]
 * и зовёт интенты-методы.
 */
class ChatListViewModel(private val repository: ChatListRepository) : ViewModel() {

    /** Пустой конструктор для viewModel() до внедрения DI-контейнера. */
    constructor() : this(InMemoryChatListRepository())

    private val _uiState = MutableStateFlow(ChatListUiState())
    val uiState: StateFlow<ChatListUiState> = _uiState.asStateFlow()

    init {
        refresh()
        viewModelScope.launch {
            val dbScope = AnonGramEncryptedDb.scopeStateFlow
            combine(dbScope, repository.hydratedScope, repository.sessionsFlow) { _, _, _ -> Unit }.collect {
                _uiState.update { state ->
                    state.withLocalSessions(dbScope.value, repository.hydratedScope.value, repository.sessionsFlow.value)
                }
            }
        }
    }

    fun refresh() {
        viewModelScope.launch {
            val dbScope = AnonGramEncryptedDb.scopeStateFlow
            val expected = dbScope.value
            if (!expected.unlocked) return@launch
            val drafts = withContext(Dispatchers.IO) {
                if (expected != dbScope.value) return@withContext emptyMap()
                repository.loadSessions()
                repository.loadDrafts()
            }
            if (expected == dbScope.value) _uiState.update { it.copy(drafts = drafts) }
        }
    }

    // --- Режим выбора ---

    /** Вход в режим выбора из меню («Выбрать чаты»): выбрать все чаты раздела. */
    fun selectAllSessions(archived: Boolean = false) {
        _uiState.update { state ->
            state.copy(
                selectedIds = state.sessions
                    .filter { it.isArchived == archived }
                    .map { it.id }
                    .toSet()
            )
        }
    }

    fun enterSelection(sessionId: String) {
        _uiState.update { it.copy(selectedIds = setOf(sessionId)) }
    }

    fun toggleSelection(sessionId: String) {
        _uiState.update { state ->
            val next = state.selectedIds.toMutableSet()
            if (!next.add(sessionId)) next.remove(sessionId)
            state.copy(selectedIds = next)
        }
    }

    fun clearSelection() {
        _uiState.update {
            it.copy(
                selectedIds = emptySet(),
                muteSheetFor = null,
                deleteDialogFor = null,
                clearDialogFor = null
            )
        }
    }

    // --- Действия панели выбора ---

    fun onTogglePinAction() {
        val state = _uiState.value
        if (state.selectedIds.isEmpty()) return
        viewModelScope.launch {
            publish(repository.setPinned(state.selectedIds, !state.allSelectedPinned))
            _uiState.update { it.copy(selectedIds = emptySet()) }
        }
    }

    /**
     * «Без звука»: все выбранные уже замьючены → мгновенно включить звук;
     * иначе открыть bottom-лист выбора длительности.
     */
    fun onMuteAction() {
        val state = _uiState.value
        if (state.selectedIds.isEmpty()) return
        if (state.allSelectedMuted) {
            viewModelScope.launch {
                publish(repository.setMuted(state.selectedIds, null))
            }
        } else {
            _uiState.update { it.copy(muteSheetFor = it.selectedIds) }
        }
    }

    fun muteFor(duration: MuteDuration) {
        val targets = _uiState.value.muteSheetFor ?: return
        viewModelScope.launch {
            publish(repository.setMuted(targets, duration.untilEpochMs()))
            _uiState.update { it.copy(muteSheetFor = null, selectedIds = emptySet()) }
        }
    }

    fun dismissMuteSheet() {
        _uiState.update { it.copy(muteSheetFor = null) }
    }

    fun onDeleteAction() {
        _uiState.update { state ->
            if (state.selectedIds.isEmpty()) state
            else state.copy(deleteDialogFor = state.selectedIds)
        }
    }

    fun confirmDeleteSessions(alsoForPeer: Boolean) {
        val targets = _uiState.value.deleteDialogFor ?: return
        viewModelScope.launch {
            publish(repository.deleteSessions(targets, alsoForPeer))
            _uiState.update { it.copy(deleteDialogFor = null, selectedIds = emptySet()) }
        }
    }

    fun deleteSessions(ids: Collection<String>, forEveryone: Boolean = false) {
        if (ids.isEmpty()) return
        viewModelScope.launch {
            publish(repository.deleteSessions(ids, forEveryone))
            _uiState.update { it.copy(deleteDialogFor = null, selectedIds = it.selectedIds - ids.toSet()) }
        }
    }

    fun dismissDeleteDialog() {
        _uiState.update { it.copy(deleteDialogFor = null) }
    }

    /** Архивация выбранных чатов (архив остаётся скрытым и открывается потягиванием вниз). */
    fun archiveSelected(archived: Boolean) {
        val targets = _uiState.value.selectedIds
        if (targets.isEmpty()) return
        viewModelScope.launch {
            publish(repository.setArchived(targets, archived))
            _uiState.update { it.copy(selectedIds = emptySet()) }
        }
    }

    /** Архивация или разархивация одной сессии по свайпу влево. */
    fun archiveSession(sessionId: String, archived: Boolean) {
        viewModelScope.launch {
            publish(repository.setArchived(listOf(sessionId), archived))
        }
    }

    /** Закрепление или открепление одной сессии по свайпу влево. */
    fun togglePinSession(sessionId: String, pinned: Boolean) {
        viewModelScope.launch {
            publish(repository.setPinned(listOf(sessionId), pinned))
        }
    }

    /** Включение или отключение звука одной сессии по свайпу влево. */
    fun toggleMuteSession(sessionId: String, currentlyMuted: Boolean) {
        viewModelScope.launch {
            publish(repository.setMuted(listOf(sessionId), if (currentlyMuted) null else 0L))
        }
    }

    /** Запрос диалога удаления/выхода для одной сессии по свайпу влево. */
    fun requestDeleteSession(sessionId: String) {
        _uiState.update { it.copy(deleteDialogFor = setOf(sessionId)) }
    }

    fun onMarkReadAction() {
        val targets = _uiState.value.selectedIds
        if (targets.isEmpty()) return
        viewModelScope.launch {
            publish(repository.markAsRead(targets))
            _uiState.update { it.copy(selectedIds = emptySet()) }
        }
    }

    /** Прочитать одну сессию при входе в чат (вне режима выбора). */
    fun markRead(sessionId: String) {
        viewModelScope.launch {
            publish(repository.markAsRead(listOf(sessionId)))
        }
    }

    fun onClearHistoryAction() {
        _uiState.update { state ->
            if (state.selectedIds.isEmpty()) state
            else state.copy(clearDialogFor = state.selectedIds)
        }
    }

    fun confirmClearHistory(forEveryone: Boolean) {
        val targets = _uiState.value.clearDialogFor ?: return
        viewModelScope.launch {
            publish(repository.clearHistory(targets, forEveryone))
            _uiState.update { it.copy(clearDialogFor = null, selectedIds = emptySet()) }
        }
    }

    fun dismissClearDialog() {
        _uiState.update { it.copy(clearDialogFor = null) }
    }

    // --- Архив ---

    /** Коммит жеста скрытия/показа пилюли архива. */
    fun setArchiveCollapsed(collapsed: Boolean) {
        _uiState.update { it.copy(isArchiveCollapsed = collapsed) }
    }

    // --- Контакты ---

    /** Найти личный чат по отпечатку или создать новый (вход из контактов/поиска). */
    suspend fun findOrCreateDirectChat(name: String, fingerprint: String): IChatSession {
        val session = repository.findOrCreateDirectChat(name, fingerprint)
        _uiState.update { state ->
            val sessions = if (state.sessions.any { it.id == session.id }) {
                state.sessions.map { if (it.id == session.id) session else it }
            } else {
                state.sessions + session
            }
            state.copy(sessions = sessions)
        }
        return session
    }

    /** Добавить или обновить групповой чат в списке чатов. */
    fun upsertGroupSession(session: com.anongram.app.features.chats.group.GroupChatSession) {
        viewModelScope.launch {
            publish(repository.upsertGroupSession(session))
        }
    }

    private fun publish(sessions: List<IChatSession>) {
        _uiState.update { state ->
            state.copy(
                sessions = sessions,
                selectedIds = state.selectedIds
                    .mapNotNull { id -> sessions.firstOrNull { it.id == id }?.id }
                    .toSet()
            )
        }
    }
}
