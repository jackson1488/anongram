package com.anongram.app.features.settings.chat_settings.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Доступные действия при смахивании чата влево в списке чатов.
 */
enum class ChatListSwipeAction {
    ARCHIVE,
    MUTE,
    PIN,
    READ,
    DELETE
}

/**
 * Хранилище выбранного действия смахивания влево в списке чатов (базово: ARCHIVE).
 */
object ChatListSwipeStore {
    private const val PREFS_NAME = "anongram_chat_list_swipe"
    private const val KEY_ACTION = "swipe_left_action"

    private val _action = MutableStateFlow(ChatListSwipeAction.ARCHIVE)
    val action: StateFlow<ChatListSwipeAction> = _action.asStateFlow()

    @Volatile
    private var initialized = false

    fun ensureInitialized(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val saved = prefs.getString(KEY_ACTION, ChatListSwipeAction.ARCHIVE.name)
            _action.value = runCatching {
                ChatListSwipeAction.valueOf(saved ?: ChatListSwipeAction.ARCHIVE.name)
            }.getOrDefault(ChatListSwipeAction.ARCHIVE)
            initialized = true
        }
    }

    fun setAction(context: Context, action: ChatListSwipeAction) {
        _action.value = action
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_ACTION, action.name)
            .apply()
    }
}
