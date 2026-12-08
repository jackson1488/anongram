package com.anongram.app.features.chats.direct

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Локальный реестр удалённых аккаунтов (полученных через WS `account_deleted` или `status == "burned"`).
 * Хранится локально, чтобы в списке чатов и профиле показывать «Удалённый аккаунт» и иконку призрака,
 * при этом сообщения сохраняются, пока пользователь сам не удалит чат.
 */
object DeletedAccountsStore {
    private const val PREFS_PREFIX = "anongram_deleted_accounts"
    private const val KEY_SET = "deleted_ids"

    private val _deletedIds = MutableStateFlow<Set<String>>(emptySet())
    val deletedIds: StateFlow<Set<String>> = _deletedIds.asStateFlow()

    @Volatile
    private var loadedScope: String? = null

    init {
        com.anongram.app.core.db.AnonGramEncryptedDb.addScopeResetListener { _, _ ->
            synchronized(this) {
                loadedScope = null
                _deletedIds.value = emptySet()
            }
        }
    }

    private fun currentScope(): String =
        com.anongram.app.core.db.AnonGramEncryptedDb.activeAccountScope.ifBlank { "default" }

    private fun prefsNameForScope(scope: String): String =
        if (scope == "default") PREFS_PREFIX else "${PREFS_PREFIX}_$scope"

    fun load(context: Context) {
        val scope = currentScope()
        if (loadedScope == scope) return
        synchronized(this) {
            if (loadedScope == scope) return
            val prefs = context.applicationContext.getSharedPreferences(prefsNameForScope(scope), Context.MODE_PRIVATE)
            _deletedIds.value = prefs.getStringSet(KEY_SET, emptySet()).orEmpty()
                .map { normalize(it) }
                .filter { it.isNotBlank() }
                .toSet()
            loadedScope = scope
        }
    }

    fun markDeleted(context: Context?, rawPublicId: String) {
        val id = normalize(rawPublicId)
        if (id.isBlank()) return
        context?.let { load(it) }
        val next = _deletedIds.value + id
        _deletedIds.value = next
        val scope = loadedScope ?: currentScope()
        context?.applicationContext?.getSharedPreferences(prefsNameForScope(scope), Context.MODE_PRIVATE)
            ?.edit()
            ?.putStringSet(KEY_SET, next)
            ?.apply()
    }

    fun unmarkActive(context: Context?, vararg rawIds: String) {
        context?.let { load(it) }
        val keys = rawIds.map { normalize(it) }.filter { it.isNotBlank() }.toSet()
        if (keys.isEmpty()) return
        val cur = _deletedIds.value
        if (cur.none { it in keys }) return
        val next = cur - keys
        _deletedIds.value = next
        val scope = loadedScope ?: currentScope()
        context?.applicationContext?.getSharedPreferences(prefsNameForScope(scope), Context.MODE_PRIVATE)
            ?.edit()
            ?.putStringSet(KEY_SET, next)
            ?.apply()
    }

    fun clear(context: Context?) {
        val scope = currentScope()
        synchronized(this) {
            _deletedIds.value = emptySet()
            loadedScope = null
            context?.applicationContext?.getSharedPreferences(prefsNameForScope(scope), Context.MODE_PRIVATE)
                ?.edit()
                ?.clear()
                ?.apply()
        }
    }

    fun isDeleted(rawIdOrFingerprint: String?): Boolean {
        val id = normalize(rawIdOrFingerprint.orEmpty())
        return id.isNotBlank() && id in _deletedIds.value
    }

    fun normalize(raw: String): String =
        raw.trim().lowercase().removePrefix("dm_").removePrefix("p2p_")
}
