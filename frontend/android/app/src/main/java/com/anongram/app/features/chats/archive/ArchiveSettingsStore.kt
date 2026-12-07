package com.anongram.app.features.chats.archive

import android.content.Context
import com.anongram.app.core.db.AnonGramEncryptedDb
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class ArchiveSettingsState(
    val keepChatsArchived: Boolean = false,
    val autoArchiveUnknown: Boolean = false
)

/**
 * Реактивное хранилище настроек архива чатов, строго изолированное по активному `publicId`
 * (через [AnonGramEncryptedDb.scopedPrefsName]).
 */
object ArchiveSettingsStore {
    private const val PREFS_NAME = "anongram_archive_settings"
    private const val KEY_KEEP_ARCHIVED = "key_keep_chats_archived"
    private const val KEY_AUTO_ARCHIVE = "key_auto_archive_unknown"

    private val _state = MutableStateFlow(ArchiveSettingsState())
    val state: StateFlow<ArchiveSettingsState> = _state.asStateFlow()

    @Volatile
    private var initialized = false

    @Volatile
    private var loadedScope: String = ""

    init {
        AnonGramEncryptedDb.addScopeResetListener { _, _ ->
            resetForAccountSwitch()
        }
    }

    fun resetForAccountSwitch() {
        synchronized(this) {
            initialized = false
            loadedScope = ""
            _state.value = ArchiveSettingsState()
        }
    }

    fun reloadForActiveAccount(context: Context) {
        resetForAccountSwitch()
        ensureInitialized(context)
    }

    fun ensureInitialized(context: Context) {
        val curScope = AnonGramEncryptedDb.activeAccountScope
        if (initialized && loadedScope == curScope) return
        synchronized(this) {
            val activeScope = AnonGramEncryptedDb.activeAccountScope
            if (initialized && loadedScope == activeScope) return
            val prefsName = AnonGramEncryptedDb.scopedPrefsName(PREFS_NAME, activeScope)
            val prefs = context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
            _state.value = ArchiveSettingsState(
                keepChatsArchived = prefs.getBoolean(KEY_KEEP_ARCHIVED, false),
                autoArchiveUnknown = prefs.getBoolean(KEY_AUTO_ARCHIVE, false)
            )
            loadedScope = activeScope
            initialized = true
        }
    }

    fun setKeepChatsArchived(context: Context, enabled: Boolean) {
        ensureInitialized(context)
        val scope = loadedScope.ifBlank { AnonGramEncryptedDb.activeAccountScope }
        val prefsName = AnonGramEncryptedDb.scopedPrefsName(PREFS_NAME, scope)
        context.applicationContext
            .getSharedPreferences(prefsName, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_KEEP_ARCHIVED, enabled)
            .apply()
        _state.update { it.copy(keepChatsArchived = enabled) }
    }

    fun setAutoArchiveUnknown(context: Context, enabled: Boolean) {
        ensureInitialized(context)
        val scope = loadedScope.ifBlank { AnonGramEncryptedDb.activeAccountScope }
        val prefsName = AnonGramEncryptedDb.scopedPrefsName(PREFS_NAME, scope)
        context.applicationContext
            .getSharedPreferences(prefsName, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_AUTO_ARCHIVE, enabled)
            .apply()
        _state.update { it.copy(autoArchiveUnknown = enabled) }
    }
}
