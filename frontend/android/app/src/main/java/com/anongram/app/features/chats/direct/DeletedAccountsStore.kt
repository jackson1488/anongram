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
    private const val PREFS = "anongram_deleted_accounts"
    private const val KEY_SET = "deleted_ids"

    private val _deletedIds = MutableStateFlow<Set<String>>(emptySet())
    val deletedIds: StateFlow<Set<String>> = _deletedIds.asStateFlow()

    @Volatile
    private var loaded = false

    fun load(context: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            _deletedIds.value = prefs.getStringSet(KEY_SET, emptySet()).orEmpty()
                .map { normalize(it) }
                .filter { it.isNotBlank() }
                .toSet()
            loaded = true
        }
    }

    fun markDeleted(context: Context?, rawPublicId: String) {
        val id = normalize(rawPublicId)
        if (id.isBlank()) return
        val next = _deletedIds.value + id
        _deletedIds.value = next
        context?.applicationContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            ?.edit()
            ?.putStringSet(KEY_SET, next)
            ?.apply()
    }

    fun isDeleted(rawIdOrFingerprint: String?): Boolean {
        val id = normalize(rawIdOrFingerprint.orEmpty())
        return id.isNotBlank() && id in _deletedIds.value
    }

    fun normalize(raw: String): String =
        raw.trim().lowercase().removePrefix("dm_").removePrefix("p2p_")
}
