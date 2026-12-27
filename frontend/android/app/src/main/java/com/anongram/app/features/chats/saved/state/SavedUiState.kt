package com.anongram.app.features.chats.saved.state

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.anongram.app.features.chats.common.IChatSession
import com.anongram.app.features.chats.saved.domain.SAVED_ALL
import kotlinx.coroutines.flow.MutableStateFlow

enum class SavedRoute { CHAT, CATALOG, SEARCH, PROFILE }

class SavedUiState(private val context: Context, accountScope: String) {
    private val prefs = context.getSharedPreferences("saved_view_mode", Context.MODE_PRIVATE)
    private val prefKey = "mode_" + accountScope
    var chatsMode by mutableStateOf(prefs.getBoolean(prefKey, false)); private set
    var route by mutableStateOf(if (chatsMode) SavedRoute.CATALOG else SavedRoute.CHAT); private set
    var previousRoute by mutableStateOf<SavedRoute?>(null); private set
    var scope by mutableStateOf(SAVED_ALL); private set
    var sidebarOpen by mutableStateOf(false)
    var profileSession by mutableStateOf<IChatSession?>(null); private set
    private var searchReturn = SavedRoute.CHAT
    private var profileReturn = SavedRoute.CHAT
    private var catalogFromChat = false

    fun select(key: String) {
        scope = key
        sidebarOpen = false
        navigate(SavedRoute.CHAT)
    }
    fun catalog() {
        sidebarOpen = false
        if (route != SavedRoute.CATALOG) {
            catalogFromChat = true
            navigate(SavedRoute.CATALOG)
        }
    }
    fun search() {
        searchReturn = route
        sidebarOpen = false
        navigate(SavedRoute.SEARCH)
    }
    fun profile(session: IChatSession) {
        profileReturn = route
        profileSession = session
        sidebarOpen = false
        navigate(SavedRoute.PROFILE)
    }
    fun switchViewMode(value: Boolean) {
        chatsMode = value
        prefs.edit().putBoolean(prefKey, value).apply()
        sidebarOpen = false
        catalogFromChat = false
        scope = SAVED_ALL
        navigate(if (value) SavedRoute.CATALOG else SavedRoute.CHAT)
    }
    fun back(onExit: () -> Unit) {
        when {
            sidebarOpen -> sidebarOpen = false
            route == SavedRoute.SEARCH -> navigate(searchReturn)
            route == SavedRoute.PROFILE -> { navigate(profileReturn); profileSession = null }
            route == SavedRoute.CATALOG && (catalogFromChat || !chatsMode) -> navigate(SavedRoute.CHAT)
            route == SavedRoute.CHAT && chatsMode -> { catalogFromChat = false; navigate(SavedRoute.CATALOG) }
            else -> onExit()
        }
    }
    private fun navigate(target: SavedRoute) {
        if (route == target) return
        previousRoute = route
        route = target
    }
}

data class SavedJumpRequest(val accountScope: String, val chatId: String, val messageId: String)
object SavedJumpBus {
    val pending = MutableStateFlow<SavedJumpRequest?>(null)
    val openSavedRequested = MutableStateFlow(false)
    fun consume(accountScope: String, chatId: String): SavedJumpRequest? {
        val request = pending.value?.takeIf { it.accountScope == accountScope && it.chatId == chatId } ?: return null
        pending.value = null
        return request
    }
}
