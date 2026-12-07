package com.anongram.app.features.auth.data

import android.content.Context
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import com.anongram.app.features.auth.domain.model.UserIdentity
import com.anongram.app.features.profile.avatar.ProfileAvatarStore
import com.anongram.app.features.profile.data.ProfileMetaStore
import com.anongram.app.features.settings.security.data.PasscodeStore
import com.anongram.app.features.transfer.MultiDeviceChatSyncManager
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * Краткое описание добавленного аккаунта для быстрого переключателя в Главном меню Настроек и Профиле.
 */
data class StoredAccountSummary(
    val id: String,
    val displayName: String,
    val nickname: String,
    val handle: String? = null,
    val avatarSpec: String? = null
)

/**
 * Хранилище списка добавленных аккаунтов, изолированных слотов [KeystoreVault]
 * и переключения между независимыми зашифрованными БД (`anongram_<accountId>.db`).
 */
object MultiAccountStore {
    private const val PREFS_NAME = "anongram_multi_accounts"
    private const val VAULT_SLOTS_PREFS = "anongram_vault_slots"
    private const val KEY_ACCOUNTS = "accounts_json"
    private const val KEY_ACTIVE_ID = "active_account_id"

    private val _accounts = MutableStateFlow<List<StoredAccountSummary>>(emptyList())
    val accounts: StateFlow<List<StoredAccountSummary>> = _accounts.asStateFlow()

    private val _activeAccountId = MutableStateFlow<String?>(null)
    val activeAccountId: StateFlow<String?> = _activeAccountId.asStateFlow()

    private val _sessionChangedFlow = MutableSharedFlow<Unit>(extraBufferCapacity = 8)
    val sessionChangedFlow: SharedFlow<Unit> = _sessionChangedFlow.asSharedFlow()

    fun notifySessionChanged() {
        _sessionChangedFlow.tryEmit(Unit)
    }

    @Volatile
    private var initialized = false

    fun ensureInitialized(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val appCtx = context.applicationContext
            val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val currentVaultId = runCatching {
                KeystoreVault(appCtx).loadIdentity()?.publicId?.let { AnonGramEncryptedDb.normalizeScope(it) }
            }.getOrNull()
            val slotPrefs = appCtx.getSharedPreferences(VAULT_SLOTS_PREFS, Context.MODE_PRIVATE)
            val loaded = parseJson(prefs.getString(KEY_ACCOUNTS, null)).filter { acc ->
                val norm = AnonGramEncryptedDb.normalizeScope(acc.id)
                (currentVaultId != null && norm == currentVaultId) || slotPrefs.contains("slot_$norm")
            }
            val savedActive = currentVaultId ?: prefs.getString(KEY_ACTIVE_ID, null)
            _accounts.value = loaded
            _activeAccountId.value = savedActive
            if (!savedActive.isNullOrBlank()) {
                AnonGramEncryptedDb.setActiveAccountScope(appCtx, savedActive, lockCurrent = false)
            }
            initialized = true
            syncCurrentIdentity(appCtx)
        }
    }

    /**
     * Сохраняет текущий активный слот в [VAULT_SLOTS_PREFS] и обновляет карточку аккаунта.
     */
    fun captureCurrentAccountSnapshot(context: Context) {
        val appCtx = context.applicationContext
        val vault = KeystoreVault(appCtx)
        val snap = vault.exportSnapshot() ?: return
        val identity = vault.loadIdentity() ?: return
        val id = AnonGramEncryptedDb.normalizeScope(identity.publicId)
        appCtx.getSharedPreferences(VAULT_SLOTS_PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString("slot_$id", snap.toString())
            .commit()
    }

    /**
     * Вызывается перед созданием или входом в новый/дочерний аккаунт: сохраняет старый слот,
     * переключает DB-scope на [newIdentity] и изолирует новую БД.
     */
    fun prepareForNewAccount(
        context: Context,
        newIdentity: UserIdentity,
        resetExistingDb: Boolean = false
    ) {
        val appCtx = context.applicationContext
        ensureInitialized(appCtx)
        captureCurrentAccountSnapshot(appCtx)
        val targetId = AnonGramEncryptedDb.normalizeScope(newIdentity.publicId)
        MultiDeviceChatSyncManager.stop()
        AnonGramEncryptedDb.lock()
        _activeAccountId.value = targetId
        appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_ACTIVE_ID, targetId).commit()
        AnonGramEncryptedDb.setActiveAccountScope(appCtx, targetId, lockCurrent = false)
        if (resetExistingDb) {
            // При чистом QR/оффлайн-входе удаляем устаревший файл SQLCipher БД старой отозванной сессии
            // ДО открытия базы, чтобы исключить ошибку `file is not a database (code 26)`.
            AnonGramEncryptedDb.resetDbForFreshLogin(appCtx, targetId)
        }
        com.anongram.app.features.chats.archive.ArchiveSettingsStore.reloadForActiveAccount(appCtx)
        try {
            AnonGramEncryptedDb.ensureOpenWithoutPasscode(appCtx)
        } catch (t: Throwable) {
            if (resetExistingDb) {
                AnonGramEncryptedDb.resetDbForFreshLogin(appCtx, targetId)
                AnonGramEncryptedDb.ensureOpenWithoutPasscode(appCtx)
            } else {
                throw t
            }
        }
    }

    fun syncCurrentIdentity(context: Context) {
        val appCtx = context.applicationContext
        val vault = KeystoreVault(appCtx)
        val identity = runCatching { vault.loadIdentity() }.getOrNull() ?: return
        val id = AnonGramEncryptedDb.normalizeScope(identity.publicId)
        if (id == "default") return

        if (!vault.isMasterDevice()) {
            com.anongram.app.features.auth.data.wipe.AccountWipeManager.ensureNonMasterLoginCooldownStarted(appCtx, id)
        }

        AnonGramEncryptedDb.setActiveAccountScope(appCtx, id, lockCurrent = false)
        ProfileMetaStore.ensureLoaded(appCtx)
        ProfileAvatarStore.ensureLoaded(appCtx)
        captureCurrentAccountSnapshot(appCtx)

        val meta = ProfileMetaStore.profileFlow.value
        val displayName = meta?.displayName?.takeIf { it.isNotBlank() && !it.equals("null", true) }
            ?: identity.nickname.takeIf { it.isNotBlank() && !it.equals("null", true) }
            ?: identity.handle?.removePrefix("@")?.takeIf { it.isNotBlank() }
            ?: "Anon"
        val cleanHandle = (identity.handle ?: meta?.username)
            ?.removePrefix("@")?.trim()
            ?.takeIf { it.isNotBlank() && !it.equals("null", true) }
        val nickname = cleanHandle?.let { "@$it" } ?: displayName
        val avSpec = ProfileAvatarStore.encodeContactAvatarSpec(ProfileAvatarStore.avatar.value)

        val current = _accounts.value
            .map { it.copy(id = AnonGramEncryptedDb.normalizeScope(it.id)) }
            .distinctBy { it.id }
            .toMutableList()
        val existingIdx = current.indexOfFirst { it.id == id }
        val entry = StoredAccountSummary(
            id = id,
            displayName = displayName,
            nickname = nickname,
            handle = cleanHandle?.let { "@$it" },
            avatarSpec = avSpec ?: current.getOrNull(existingIdx)?.avatarSpec
        )
        if (existingIdx >= 0) {
            current[existingIdx] = entry
        } else {
            current.add(0, entry)
        }
        _accounts.value = current
        _activeAccountId.value = id
        persist(appCtx)
    }

    /**
     * Переключает активный аккаунт на [accountId] (с закрытием текущей БД, загрузкой слота и открытием целевой БД).
     * При переданном [rawPasscode] сразу расшифровывает целевую БД этим ПИН-кодом.
     */
    @Synchronized
    fun switchAccount(
        context: Context,
        accountId: String,
        rawPasscode: String? = null,
        saveCurrentSnapshot: Boolean = true
    ): Boolean {
        val appCtx = context.applicationContext
        ensureInitialized(appCtx)
        val cleanId = AnonGramEncryptedDb.normalizeScope(accountId)
        val activeVaultScope = runCatching {
            KeystoreVault(appCtx).loadIdentity()?.publicId?.let { AnonGramEncryptedDb.normalizeScope(it) }
        }.getOrNull()
        if (cleanId == _activeAccountId.value && cleanId == activeVaultScope && KeystoreVault(appCtx).hasSession()) {
            if (rawPasscode != null && !AnonGramEncryptedDb.isUnlocked()) {
                val key = PasscodeStore.deriveDbKeyBytes(appCtx, rawPasscode, cleanId)
                try {
                    AnonGramEncryptedDb.openWithKey(appCtx, key)
                } finally {
                    key.fill(0)
                }
            }
            return true
        }

        val slotRaw = appCtx.getSharedPreferences(VAULT_SLOTS_PREFS, Context.MODE_PRIVATE)
            .getString("slot_$cleanId", null) ?: return false
        val snap = runCatching { JSONObject(slotRaw) }.getOrNull() ?: return false

        if (saveCurrentSnapshot) {
            captureCurrentAccountSnapshot(appCtx)
        }
        MultiDeviceChatSyncManager.stop()
        AnonGramEncryptedDb.lock()

        val vault = KeystoreVault(appCtx)
        if (!vault.restoreSnapshot(snap)) return false

        AnonGramEncryptedDb.setActiveAccountScope(appCtx, cleanId, lockCurrent = false)
        com.anongram.app.features.chats.archive.ArchiveSettingsStore.reloadForActiveAccount(appCtx)
        _activeAccountId.value = cleanId
        if (rawPasscode != null) {
            val dbKey = PasscodeStore.deriveDbKeyBytes(appCtx, rawPasscode, cleanId)
            val openOk = runCatching {
                try {
                    AnonGramEncryptedDb.openWithKey(appCtx, dbKey)
                } finally {
                    dbKey.fill(0)
                }
            }.isSuccess
            if (!openOk) return false
        } else if (!PasscodeStore.isPasscodeEnabled(appCtx, cleanId)) {
            val openOk = runCatching {
                AnonGramEncryptedDb.ensureOpenWithoutPasscode(appCtx)
            }.isSuccess
            if (!openOk) return false
        }

        com.anongram.app.features.settings.devices.remote.data.LocalDevicePermissionsStore
            .refreshForActiveAccount(appCtx)
        ProfileMetaStore.ensureLoaded(appCtx)
        ProfileAvatarStore.ensureLoaded(appCtx)
        persist(appCtx)
        _sessionChangedFlow.tryEmit(Unit)
        return true
    }

    fun removeAccountAndGetNext(
        context: Context,
        accountId: String,
        fallbackPublicId: String? = null
    ): String? = synchronized(this) {
        val appCtx = context.applicationContext
        val cleanId = AnonGramEncryptedDb.normalizeScope(accountId)
        val cleanFb = fallbackPublicId?.takeIf { it.isNotBlank() }?.let { AnonGramEncryptedDb.normalizeScope(it) }
        val dropIds = buildSet {
            add(cleanId)
            add(accountId.trim().lowercase())
            if (cleanFb != null) add(cleanFb)
            if (!fallbackPublicId.isNullOrBlank()) add(fallbackPublicId.trim().lowercase())
            if (cleanId == "default") add("default")
        }
        val slotPrefs = appCtx.getSharedPreferences(VAULT_SLOTS_PREFS, Context.MODE_PRIVATE)
        slotPrefs.edit().apply {
            dropIds.forEach { remove("slot_$it") }
            commit()
        }
        val acctPrefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val legacyOwner = acctPrefs.getString("legacy_db_owner", null)
        if (legacyOwner in dropIds) {
            acctPrefs.edit().putString("legacy_db_owner", "done").commit()
        }
        val updated = _accounts.value.filterNot {
            val itemNorm = AnonGramEncryptedDb.normalizeScope(it.id)
            it.id in dropIds || itemNorm in dropIds || !slotPrefs.contains("slot_$itemNorm")
        }
        _accounts.value = updated
        val nextId = updated.firstOrNull()?.id
        if (_activeAccountId.value in dropIds ||
            _activeAccountId.value?.let { AnonGramEncryptedDb.normalizeScope(it) } in dropIds
        ) {
            _activeAccountId.value = null
        }
        if (updated.isEmpty()) {
            initialized = false
        }
        persist(appCtx)
        nextId
    }

    /** Удаляет один неактивный («сломанный» или отозванный) аккаунт из списка, не затрагивая текущий активный. */
    fun purgeInactiveAccount(context: Context, accountId: String) = synchronized(this) {
        val appCtx = context.applicationContext
        val cleanId = AnonGramEncryptedDb.normalizeScope(accountId)
        val curActive = _activeAccountId.value?.let { AnonGramEncryptedDb.normalizeScope(it) }
        if (curActive == cleanId) return@synchronized
        val slotPrefs = appCtx.getSharedPreferences(VAULT_SLOTS_PREFS, Context.MODE_PRIVATE)
        slotPrefs.edit().remove("slot_$cleanId").remove("slot_${accountId.trim().lowercase()}").commit()
        val updated = _accounts.value.filterNot {
            val itemNorm = AnonGramEncryptedDb.normalizeScope(it.id)
            it.id == accountId || itemNorm == cleanId
        }
        _accounts.value = updated
        persist(appCtx)
    }

    fun clearAll(context: Context) {
        val appCtx = context.applicationContext
        synchronized(this) {
            initialized = false
            _accounts.value = emptyList()
            _activeAccountId.value = null
            appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
            appCtx.getSharedPreferences(VAULT_SLOTS_PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        }
    }

    private fun persist(context: Context) {
        val arr = JSONArray()
        _accounts.value.forEach { acc ->
            arr.put(
                JSONObject().apply {
                    put("id", acc.id)
                    put("displayName", acc.displayName)
                    put("nickname", acc.nickname)
                    if (!acc.handle.isNullOrBlank()) put("handle", acc.handle)
                    if (!acc.avatarSpec.isNullOrBlank()) put("avatarSpec", acc.avatarSpec)
                }
            )
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_ACCOUNTS, arr.toString())
            .putString(KEY_ACTIVE_ID, _activeAccountId.value)
            .commit()
    }

    private fun parseJson(raw: String?): List<StoredAccountSummary> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            val dedup = linkedMapOf<String, StoredAccountSummary>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val rawId = if (obj.isNull("id")) "" else obj.optString("id", "").trim().takeUnless { it.equals("null", true) }.orEmpty()
                if (rawId.isBlank()) continue
                val id = AnonGramEncryptedDb.normalizeScope(rawId)
                if (id == "default") continue
                val name = if (obj.isNull("displayName")) "" else obj.optString("displayName", "").trim().takeUnless { it.equals("null", true) }.orEmpty()
                val nick = if (obj.isNull("nickname")) "" else obj.optString("nickname", "").trim().takeUnless { it.equals("null", true) }.orEmpty()
                val h = if (obj.isNull("handle")) null else obj.optString("handle", "").trim().takeIf { it.isNotBlank() && !it.equals("null", true) }
                val avatarSpecVal = if (obj.isNull("avatarSpec")) null else obj.optString("avatarSpec", "").trim().takeIf { it.isNotBlank() && !it.equals("null", true) }
                dedup.putIfAbsent(
                    id,
                    StoredAccountSummary(
                        id = id,
                        displayName = name.ifBlank { nick.ifBlank { "Anon" } },
                        nickname = nick.ifBlank { name.ifBlank { "anon" } },
                        handle = h,
                        avatarSpec = avatarSpecVal
                    )
                )
            }
            dedup.values.toList()
        }.getOrDefault(emptyList())
    }
}
