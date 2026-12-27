package com.anongram.app.features.chats.saved.state

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.anongram.app.features.chats.common.IChatSession
import com.anongram.app.features.chats.saved.domain.SAVED_ALL
import kotlinx.coroutines.flow.MutableStateFlow

enum class SavedRoute { CHAT, COLLECTION, CATALOG, PROFILE }

class SavedUiState(private val context: Context, accountScope: String) {
    private val prefs = context.getSharedPreferences("saved_view_mode", Context.MODE_PRIVATE)
    private val prefKey = "mode_" + accountScope
    var chatsMode by mutableStateOf(prefs.getBoolean(prefKey, false)); private set
    var route by mutableStateOf(if (chatsMode) SavedRoute.CATALOG else SavedRoute.CHAT); private set
    var previousRoute by mutableStateOf<SavedRoute?>(null); private set
    var scope by mutableStateOf(SAVED_ALL); private set
    // Preserve the last collection as the outgoing page while returning to root.
    var collectionScope by mutableStateOf(SAVED_ALL); private set
    val isMessageRoute: Boolean get() = route == SavedRoute.CHAT || route == SavedRoute.COLLECTION
    var sidebarOpen by mutableStateOf(false)
    var profileSession by mutableStateOf<IChatSession?>(null); private set
    var sidebarDragProgress by mutableStateOf<Float?>(null); private set
    var catalogSearching by mutableStateOf(false); private set
    var catalogQuery by mutableStateOf(""); private set
    private var profileReturn = SavedRoute.CHAT
    /** Preference selects the root screen; browsing another screen never changes it. */
    private val rootRoute: SavedRoute get() = if(chatsMode) SavedRoute.CATALOG else SavedRoute.CHAT
    val hasInnerRoute: Boolean get() = route != rootRoute
    val gestureBackRoute: SavedRoute? get() = when {
        route==SavedRoute.PROFILE -> profileReturn
        hasInnerRoute -> rootRoute
        else -> null
    }
    fun depthOf(value: SavedRoute): Int = when(value) {
        SavedRoute.PROFILE -> 2
        rootRoute -> 0
        else -> 1
    }

    fun startSidebarDrag(fromOpen: Boolean) {
        sidebarDragProgress = if (fromOpen) 1f else 0f
    }
    fun dragSidebar(deltaPx: Float, panelWidthPx: Float) {
        val start = sidebarDragProgress ?: return
        sidebarDragProgress = (start - deltaPx / panelWidthPx.coerceAtLeast(1f)).coerceIn(0f, 1f)
    }
    fun finishSidebarDrag(cancelled: Boolean = false) {
        if (!cancelled) sidebarOpen = (sidebarDragProgress ?: if (sidebarOpen) 1f else 0f) > .34f
        sidebarDragProgress = null
    }
    fun setCatalogSearch(open: Boolean) {
        catalogSearching = open
        if (!open) catalogQuery = ""
    }
    fun updateCatalogQuery(query: String) { catalogQuery = query }

    fun select(key: String) {
        setCatalogSearch(false)
        scope = key
        if(key!=SAVED_ALL)collectionScope=key
        sidebarOpen = false
        navigate(if(key==SAVED_ALL)SavedRoute.CHAT else SavedRoute.COLLECTION)
    }
    fun catalog() {
        sidebarOpen = false
        scope = SAVED_ALL
        navigate(SavedRoute.CATALOG)
    }
    fun profile(session: IChatSession) {
        profileReturn = route
        profileSession = session
        sidebarOpen = false
        navigate(SavedRoute.PROFILE)
    }
    fun switchViewMode(value: Boolean) {
        setCatalogSearch(false)
        chatsMode = value
        prefs.edit().putBoolean(prefKey, value).apply()
        sidebarOpen = false
        sidebarDragProgress = null
        scope = SAVED_ALL
        navigate(if (value) SavedRoute.CATALOG else SavedRoute.CHAT)
    }
    fun back(onExit: () -> Unit) {
        when {
            sidebarOpen -> sidebarOpen = false
            route == SavedRoute.CATALOG && catalogSearching -> setCatalogSearch(false)
            route == SavedRoute.PROFILE -> navigate(profileReturn)
            hasInnerRoute -> {
                scope = SAVED_ALL
                navigate(rootRoute)
            }
            else -> onExit()
        }
    }
    private fun navigate(target: SavedRoute) {
        if (route == target) return
        previousRoute = route
        route = target
    }
}

data class SavedReturnPosition(
    val accountScope: String,
    val collectionKey: String,
    val messageId: String?,
    val index: Int,
    val scrollOffset: Int
)
data class SavedJumpRequest(
    val accountScope: String, val chatId: String, val messageId: String,
    val returnPosition: SavedReturnPosition? = null
)
object SavedJumpBus {
    val pending = MutableStateFlow<SavedJumpRequest?>(null)
    val openSavedRequested = MutableStateFlow(false)
    val restorePosition = MutableStateFlow<SavedReturnPosition?>(null)
    fun consumeRestore(accountScope: String): SavedReturnPosition? {
        val request=restorePosition.value?.takeIf{it.accountScope==accountScope} ?: return null
        restorePosition.value=null
        return request
    }
    fun consume(accountScope: String, chatId: String): SavedJumpRequest? {
        val request = pending.value?.takeIf { it.accountScope == accountScope && it.chatId == chatId } ?: return null
        pending.value = null
        return request
    }
}
