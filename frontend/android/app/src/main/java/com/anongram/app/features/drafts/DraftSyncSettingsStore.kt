package com.anongram.app.features.drafts

import android.content.Context
import com.anongram.app.core.db.AnonGramEncryptedDb
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Аккаунт-изолированное хранилище настройки синхронизации черновиков по WebSocket.
 * ПО УМОЛЧАНИЮ ВСЕГДА ВЫКЛЮЧЕНО (`false`) для максимальной приватности.
 */
object DraftSyncSettingsStore {
    private const val PREFS_NAME = "anongram_draft_sync_settings"
    private const val KEY_SYNC_DRAFTS_ENABLED = "sync_drafts_enabled"

    private val _syncDraftsEnabled = MutableStateFlow(false)
    val syncDraftsEnabled: StateFlow<Boolean> = _syncDraftsEnabled.asStateFlow()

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
            _syncDraftsEnabled.value = false
        }
    }

    fun isEnabled(): Boolean = _syncDraftsEnabled.value

    fun ensureInitialized(context: Context) {
        val curScope = AnonGramEncryptedDb.activeAccountScope
        if (initialized && loadedScope == curScope) return
        synchronized(this) {
            val activeScope = AnonGramEncryptedDb.activeAccountScope
            if (initialized && loadedScope == activeScope) return
            val prefsName = AnonGramEncryptedDb.scopedPrefsName(PREFS_NAME, activeScope)
            val prefs = context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
            _syncDraftsEnabled.value = prefs.getBoolean(KEY_SYNC_DRAFTS_ENABLED, false)
            loadedScope = activeScope
            initialized = true
        }
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        ensureInitialized(context)
        val scope = loadedScope.ifBlank { AnonGramEncryptedDb.activeAccountScope }
        val prefsName = AnonGramEncryptedDb.scopedPrefsName(PREFS_NAME, scope)
        context.applicationContext
            .getSharedPreferences(prefsName, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_SYNC_DRAFTS_ENABLED, enabled)
            .apply()
        _syncDraftsEnabled.value = enabled
    }
}
