package com.anongram.app.features.auth.data

import android.content.Context
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import com.anongram.app.features.profile.data.ProfileMetaStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * Краткое описание добавленного аккаунта для быстрого переключателя по зажатию вкладки «Профиль».
 */
data class StoredAccountSummary(
    val id: String,
    val displayName: String,
    val nickname: String,
    val avatarSpec: String? = null
)

/**
 * Хранилище списка добавленных аккаунтов и активного профиля.
 */
object MultiAccountStore {
    private const val PREFS_NAME = "anongram_multi_accounts"
    private const val KEY_ACCOUNTS = "accounts_json"
    private const val KEY_ACTIVE_ID = "active_account_id"

    private val _accounts = MutableStateFlow<List<StoredAccountSummary>>(emptyList())
    val accounts: StateFlow<List<StoredAccountSummary>> = _accounts.asStateFlow()

    private val _activeAccountId = MutableStateFlow<String?>(null)
    val activeAccountId: StateFlow<String?> = _activeAccountId.asStateFlow()

    @Volatile
    private var initialized = false

    fun ensureInitialized(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val appCtx = context.applicationContext
            val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val loaded = parseJson(prefs.getString(KEY_ACCOUNTS, null))
            val savedActive = prefs.getString(KEY_ACTIVE_ID, null)
            _accounts.value = loaded
            _activeAccountId.value = savedActive
            initialized = true
            syncCurrentIdentity(appCtx)
        }
    }

    fun syncCurrentIdentity(context: Context) {
        val appCtx = context.applicationContext
        ProfileMetaStore.ensureLoaded(appCtx)
        val identity = runCatching { KeystoreVault(appCtx).loadIdentity() }.getOrNull()
        val meta = ProfileMetaStore.profileFlow.value
        val id = identity?.publicId?.take(16)?.ifBlank { null } ?: "local_primary"
        val displayName = meta?.displayName?.takeIf { it.isNotBlank() }
            ?: identity?.nickname?.takeIf { it.isNotBlank() }
            ?: "Anon"
        val nickname = identity?.nickname?.takeIf { it.isNotBlank() } ?: displayName

        val current = _accounts.value.toMutableList()
        val existingIdx = current.indexOfFirst { it.id == id }
        val entry = StoredAccountSummary(
            id = id,
            displayName = displayName,
            nickname = nickname
        )
        if (existingIdx >= 0) {
            current[existingIdx] = entry
        } else {
            current.add(0, entry)
        }
        _accounts.value = current
        if (_activeAccountId.value == null) {
            _activeAccountId.value = id
        }
        persist(appCtx)
    }

    fun switchAccount(context: Context, accountId: String) {
        val target = _accounts.value.firstOrNull { it.id == accountId } ?: return
        _activeAccountId.value = target.id
        persist(context.applicationContext)
    }

    private fun persist(context: Context) {
        val arr = JSONArray()
        _accounts.value.forEach { acc ->
            arr.put(
                JSONObject().apply {
                    put("id", acc.id)
                    put("displayName", acc.displayName)
                    put("nickname", acc.nickname)
                    if (acc.avatarSpec != null) put("avatarSpec", acc.avatarSpec)
                }
            )
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_ACCOUNTS, arr.toString())
            .putString(KEY_ACTIVE_ID, _activeAccountId.value)
            .apply()
    }

    private fun parseJson(raw: String?): List<StoredAccountSummary> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = if (obj.isNull("id")) "" else obj.optString("id", "").trim().takeUnless { it.equals("null", true) }.orEmpty()
                    val name = if (obj.isNull("displayName")) "" else obj.optString("displayName", "").trim().takeUnless { it.equals("null", true) }.orEmpty()
                    val nick = if (obj.isNull("nickname")) "" else obj.optString("nickname", "").trim().takeUnless { it.equals("null", true) }.orEmpty()
                    val avatarSpecVal = if (obj.isNull("avatarSpec")) null else obj.optString("avatarSpec", "").trim().takeIf { it.isNotBlank() && !it.equals("null", true) }
                    if (id.isNotBlank()) {
                        add(
                            StoredAccountSummary(
                                id = id,
                                displayName = name.ifBlank { nick.ifBlank { "Anon" } },
                                nickname = nick.ifBlank { name.ifBlank { "anon" } },
                                avatarSpec = avatarSpecVal
                            )
                        )
                    }
                }
            }
        }.getOrDefault(emptyList())
    }
}
