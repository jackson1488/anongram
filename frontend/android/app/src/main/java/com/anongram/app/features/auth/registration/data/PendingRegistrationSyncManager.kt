package com.anongram.app.features.auth.registration.data

import android.content.Context
import android.os.Build
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.features.auth.data.MultiAccountStore
import com.anongram.app.features.auth.data.crypto.KeyGenerator
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import com.anongram.app.features.auth.data.remote.AuthRemoteApi
import com.anongram.app.features.auth.data.remote.HttpApiException
import com.anongram.app.features.auth.data.transfer.DeviceLinkCoordinator
import com.anongram.app.features.auth.domain.model.DeviceRole
import com.anongram.app.features.auth.domain.model.SeedPhrase
import com.anongram.app.features.auth.domain.model.UserIdentity
import com.anongram.app.features.auth.domain.validation.HandleValidationResult
import com.anongram.app.features.auth.domain.validation.UnicodeHandleValidator
import com.anongram.app.features.profile.data.ProfileMetaStore
import com.anongram.app.features.transfer.AnonBackgroundSyncScheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Результат фоновой досинхронизации локально созданного аккаунта.
 */
sealed interface PendingSyncOutcome {
    data object AlreadySynced : PendingSyncOutcome
    data class Registered(val handleClearedDueToConflict: Boolean = false) : PendingSyncOutcome
    data class DeferredOffline(val reason: String) : PendingSyncOutcome
    data class FailedPermanent(val reason: String) : PendingSyncOutcome
}

/**
 * Персистентная (per-`publicId`, AES-256-GCM через Keystore) очередь отложенной оффлайн-регистрации:
 * - Если пользователь создал аккаунт без интернета и нажал «Продолжить локально», запись
 *   сохраняется зашифрованно по `publicId`, не перетирая другие аккаунты.
 * - При появлении сети (через `WorkManager`, `ConnectivityManager` или переконнект WS) аккаунт
 *   автоматически регистрируется на сервере в фоне без необходимости открывать экран настроек/логина.
 * - Если занятый оффлайн `@никнейм` успели занять, аккаунт безопасно регистрируется с уникальным
 *   `publicId`, сохраняя выбранное имя пользователя.
 */
object PendingRegistrationSyncManager {

    private const val LEGACY_PREFS_NAME = "anongram_pending_reg_sync"
    private const val PREFS_NAME_V2 = "anongram_pending_reg_sync_v2"
    private const val KEY_ENTRIES_ENC = "entries_blob_enc"
    private const val VAULT_SLOTS_PREFS = "anongram_vault_slots"

    private const val LEGACY_KEY_PENDING_SYNC = "pending_network_sync"
    private const val LEGACY_KEY_PENDING_HANDLE = "pending_handle"
    private const val LEGACY_KEY_PENDING_LITE_TOKEN = "pending_lite_token"
    private const val LEGACY_KEY_HANDLE_CONFLICT_NOTICE = "handle_conflict_notice"

    private data class PendingRegEntry(
        val publicId: String,
        val handle: String,
        val displayName: String,
        val liteAuthTokenHex: String,
        val pendingSync: Boolean,
        val handleConflictNotice: Boolean
    )

    private val syncMutex = Mutex()
    private val storeLock = Any()

    fun markPending(
        context: Context,
        handle: String?,
        liteAuthTokenHex: String?,
        publicId: String? = null,
        displayName: String? = null
    ) {
        val appCtx = context.applicationContext
        val vault = KeystoreVault(appCtx)
        val pid = (publicId ?: vault.loadIdentity()?.publicId).orEmpty().trim().lowercase()
        if (pid.isBlank()) return
        val name = displayName?.takeIf { it.isNotBlank() && !it.equals("null", true) } ?: ""

        synchronized(storeLock) {
            val entries = loadEntriesLocked(appCtx).toMutableList()
            val idx = entries.indexOfFirst { it.publicId == pid }
            val next = PendingRegEntry(
                publicId = pid,
                handle = handle.orEmpty().trim(),
                displayName = name,
                liteAuthTokenHex = liteAuthTokenHex.orEmpty().trim(),
                pendingSync = true,
                handleConflictNotice = false
            )
            if (idx >= 0) entries[idx] = next else entries.add(next)
            saveEntriesLocked(appCtx, entries)
        }
        AnonBackgroundSyncScheduler.ensureStarted(appCtx)
        AnonBackgroundSyncScheduler.enqueueImmediate(appCtx)
    }

    fun isPending(context: Context, publicId: String? = null): Boolean {
        val appCtx = context.applicationContext
        val targetPid = (publicId ?: KeystoreVault(appCtx).loadIdentity()?.publicId).orEmpty().trim().lowercase()
        if (targetPid.isBlank()) return isAnyPending(appCtx)
        return synchronized(storeLock) {
            loadEntriesLocked(appCtx).any { it.publicId == targetPid && it.pendingSync }
        }
    }

    fun isAnyPending(context: Context): Boolean {
        val appCtx = context.applicationContext
        return synchronized(storeLock) {
            loadEntriesLocked(appCtx).any { it.pendingSync }
        }
    }

    fun hasHandleConflictNotice(context: Context, publicId: String? = null): Boolean {
        val appCtx = context.applicationContext
        val targetPid = (publicId ?: KeystoreVault(appCtx).loadIdentity()?.publicId).orEmpty().trim().lowercase()
        return synchronized(storeLock) {
            loadEntriesLocked(appCtx).any {
                (targetPid.isBlank() || it.publicId == targetPid) && it.handleConflictNotice
            }
        }
    }

    fun clearHandleConflictNotice(context: Context, publicId: String? = null) {
        val appCtx = context.applicationContext
        val targetPid = (publicId ?: KeystoreVault(appCtx).loadIdentity()?.publicId).orEmpty().trim().lowercase()
        synchronized(storeLock) {
            val list = loadEntriesLocked(appCtx).map { e ->
                if (targetPid.isBlank() || e.publicId == targetPid) {
                    e.copy(handleConflictNotice = false)
                } else e
            }.filter { it.pendingSync || it.handleConflictNotice }
            saveEntriesLocked(appCtx, list)
        }
    }

    fun clearPending(context: Context, publicId: String? = null) {
        val appCtx = context.applicationContext
        val targetPid = publicId?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
        synchronized(storeLock) {
            if (targetPid == null) {
                appCtx.getSharedPreferences(PREFS_NAME_V2, Context.MODE_PRIVATE).edit().clear().commit()
                appCtx.getSharedPreferences(LEGACY_PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
            } else {
                val filtered = loadEntriesLocked(appCtx).filterNot { it.publicId == targetPid }
                saveEntriesLocked(appCtx, filtered)
            }
        }
    }

    suspend fun syncIfPending(context: Context): PendingSyncOutcome = syncMutex.withLock {
        val appCtx = context.applicationContext
        val pendingEntries = synchronized(storeLock) {
            loadEntriesLocked(appCtx).filter { it.pendingSync }
        }
        if (pendingEntries.isEmpty()) {
            return PendingSyncOutcome.AlreadySynced
        }

        val activeVault = KeystoreVault(appCtx)
        val activeIdentity = runCatching { activeVault.loadIdentity() }.getOrNull()
        var overallOutcome: PendingSyncOutcome = PendingSyncOutcome.AlreadySynced
        var anyConflict = false
        var anyRegistered = false

        for (entry in pendingEntries) {
            val creds = loadCredentialsForPublicId(appCtx, activeVault, activeIdentity, entry.publicId)
            val seedPhrase = creds?.second
            val identity = creds?.first
            if (identity == null || seedPhrase == null) {
                // Связанный аккаунт больше не имеет локальных ключей регистрации
                clearPending(appCtx, entry.publicId)
                continue
            }

            val pendingHandle = entry.handle.takeIf { it.isNotBlank() } ?: identity.handle
            val pendingLiteToken = entry.liteAuthTokenHex.takeIf { it.isNotBlank() }

            val attempt = submitRegistration(appCtx, identity, seedPhrase, pendingHandle, pendingLiteToken)
            if (attempt.isSuccess) {
                removePendingSyncFlag(appCtx, entry.publicId, conflictNotice = false)
                anyRegistered = true
                if (activeIdentity?.publicId.equals(entry.publicId, ignoreCase = true)) {
                    MultiAccountStore.syncCurrentIdentity(appCtx)
                }
                continue
            }

            val err = attempt.exceptionOrNull()
            if (err is HttpApiException && err.statusCode == 409) {
                if (err.message.contains("account_already_exists", ignoreCase = true)) {
                    removePendingSyncFlag(appCtx, entry.publicId, conflictNotice = false)
                    anyRegistered = true
                    continue
                }
                if (err.message.contains("handle_taken", ignoreCase = true) && !pendingHandle.isNullOrBlank()) {
                    val retryNoHandle = submitRegistration(appCtx, identity, seedPhrase, null, pendingLiteToken)
                    if (retryNoHandle.isSuccess) {
                        if (activeIdentity?.publicId.equals(entry.publicId, ignoreCase = true)) {
                            activeVault.updateHandle(null)
                            if (AnonGramEncryptedDb.isUnlocked()) {
                                ProfileMetaStore.ensureLoaded(appCtx)
                                val curMeta = ProfileMetaStore.profileFlow.value
                                val curDisplay = curMeta?.displayName.orEmpty()
                                val preserved = curDisplay.takeIf {
                                    it.isNotBlank() && !it.equals(pendingHandle, ignoreCase = true)
                                } ?: entry.displayName.takeIf {
                                    it.isNotBlank() && !it.equals(pendingHandle, ignoreCase = true)
                                } ?: "Anon ${identity.publicId.take(4).uppercase()}"
                                ProfileMetaStore.saveFields(
                                    context = appCtx,
                                    displayName = preserved,
                                    username = "",
                                    bio = curMeta?.bio.orEmpty(),
                                    birthday = curMeta?.birthday.orEmpty()
                                )
                            }
                            MultiAccountStore.syncCurrentIdentity(appCtx)
                        }
                        removePendingSyncFlag(appCtx, entry.publicId, conflictNotice = true)
                        anyRegistered = true
                        anyConflict = true
                        continue
                    }
                }
            }

            val message = err?.message ?: "offline"
            overallOutcome = if (AuthRemoteApi.isNetworkFailure(err)) {
                PendingSyncOutcome.DeferredOffline(message)
            } else {
                PendingSyncOutcome.FailedPermanent(message)
            }
        }

        if (overallOutcome is PendingSyncOutcome.AlreadySynced && anyRegistered) {
            return PendingSyncOutcome.Registered(handleClearedDueToConflict = anyConflict)
        }
        return overallOutcome
    }

    private fun loadCredentialsForPublicId(
        context: Context,
        activeVault: KeystoreVault,
        activeIdentity: UserIdentity?,
        publicId: String
    ): Pair<UserIdentity, SeedPhrase?>? {
        if (activeIdentity != null && activeIdentity.publicId.equals(publicId, ignoreCase = true)) {
            return activeIdentity to activeVault.loadSeedPhrase()
        }
        val scope = AnonGramEncryptedDb.normalizeScope(publicId)
        val slotRaw = context.getSharedPreferences(VAULT_SLOTS_PREFS, Context.MODE_PRIVATE)
            .getString("slot_$scope", null) ?: return null
        val snap = runCatching { JSONObject(slotRaw) }.getOrNull() ?: return null
        val parsed = activeVault.parseSnapshotCredentials(snap) ?: return null
        return parsed.identity to parsed.seedPhrase
    }

    private fun removePendingSyncFlag(context: Context, publicId: String, conflictNotice: Boolean) {
        val pid = publicId.trim().lowercase()
        synchronized(storeLock) {
            val next = loadEntriesLocked(context).mapNotNull { e ->
                if (e.publicId == pid) {
                    if (conflictNotice) e.copy(pendingSync = false, handle = "", liteAuthTokenHex = "", handleConflictNotice = true)
                    else null
                } else e
            }
            saveEntriesLocked(context, next)
        }
    }

    private fun loadEntriesLocked(context: Context): List<PendingRegEntry> {
        val prefsV2 = context.getSharedPreferences(PREFS_NAME_V2, Context.MODE_PRIVATE)
        val enc = prefsV2.getString(KEY_ENTRIES_ENC, null)
        if (!enc.isNullOrBlank()) {
            val plain = KeystoreVault(context).decryptAuxString(enc)
            if (!plain.isNullOrBlank()) {
                return parseEntriesJson(plain)
            }
        }
        // Однократная миграция из старого глобального prefs, если там была незавершённая запись
        val legacy = context.getSharedPreferences(LEGACY_PREFS_NAME, Context.MODE_PRIVATE)
        if (legacy.getBoolean(LEGACY_KEY_PENDING_SYNC, false)) {
            val vault = KeystoreVault(context)
            val id = vault.loadIdentity()
            if (id != null) {
                val migrated = listOf(
                    PendingRegEntry(
                        publicId = id.publicId.trim().lowercase(),
                        handle = legacy.getString(LEGACY_KEY_PENDING_HANDLE, "").orEmpty(),
                        displayName = id.nickname,
                        liteAuthTokenHex = legacy.getString(LEGACY_KEY_PENDING_LITE_TOKEN, "").orEmpty(),
                        pendingSync = true,
                        handleConflictNotice = legacy.getBoolean(LEGACY_KEY_HANDLE_CONFLICT_NOTICE, false)
                    )
                )
                saveEntriesLocked(context, migrated)
                legacy.edit().clear().commit()
                return migrated
            }
        }
        return emptyList()
    }

    private fun saveEntriesLocked(context: Context, entries: List<PendingRegEntry>) {
        val prefsV2 = context.getSharedPreferences(PREFS_NAME_V2, Context.MODE_PRIVATE)
        if (entries.isEmpty()) {
            prefsV2.edit().clear().commit()
            return
        }
        val arr = JSONArray()
        entries.forEach { e ->
            arr.put(
                JSONObject().apply {
                    put("publicId", e.publicId)
                    put("handle", e.handle)
                    put("displayName", e.displayName)
                    put("liteAuthTokenHex", e.liteAuthTokenHex)
                    put("pendingSync", e.pendingSync)
                    put("handleConflictNotice", e.handleConflictNotice)
                }
            )
        }
        val enc = KeystoreVault(context).encryptAuxString(arr.toString())
        prefsV2.edit().putString(KEY_ENTRIES_ENC, enc).commit()
    }

    private fun parseEntriesJson(raw: String): List<PendingRegEntry> = runCatching {
        val arr = JSONArray(raw)
        buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val pid = o.optString("publicId", "").trim().lowercase()
                if (pid.isBlank()) continue
                add(
                    PendingRegEntry(
                        publicId = pid,
                        handle = o.optString("handle", ""),
                        displayName = o.optString("displayName", ""),
                        liteAuthTokenHex = o.optString("liteAuthTokenHex", ""),
                        pendingSync = o.optBoolean("pendingSync", false),
                        handleConflictNotice = o.optBoolean("handleConflictNotice", false)
                    )
                )
            }
        }
    }.getOrDefault(emptyList())

    internal suspend fun submitRegistration(
        context: Context,
        identity: UserIdentity,
        seedPhrase: SeedPhrase,
        handle: String?,
        liteAuthTokenHex: String?
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val normalizedHandle = handle?.trim()?.takeIf { it.isNotEmpty() }
            ?.let { raw -> (UnicodeHandleValidator.validate(raw) as? HandleValidationResult.Valid)?.normalized }

        val deviceIdHex = identity.deviceIdHex.ifBlank { KeyGenerator.deriveDeviceIdHex(identity.masterVkHex) }
        val deviceName = "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}"
        val nowSec = System.currentTimeMillis() / 1000L

        val initialDevice = DeviceLinkCoordinator.RemoteDeviceItem(
            deviceIdHex = deviceIdHex,
            deviceName = deviceName,
            role = if (identity.deviceRole == DeviceRole.MASTER) "master" else "linked",
            addedAtSec = nowSec,
            revoked = false
        )

        val passportBlobB64 = DeviceLinkCoordinator.buildSignedPassportBlobB64(
            identity = identity,
            seedPhrase = seedPhrase,
            version = 1L,
            devices = listOf(initialDevice)
        )

        val nonce = AuthRemoteApi.fetchChallenge(context, identity.publicId, "register")
            .getOrElse { return@withContext Result.failure(it) }

        val handleExtra = normalizedHandle?.lowercase().orEmpty()
        val msgBytes = KeyGenerator.buildAuthSigningMessage(
            action = "register",
            publicId = identity.publicId,
            nonce = nonce,
            extra = "$handleExtra|1"
        )
        val hybridSig = KeyGenerator.signHybridWithSeedPhrase(seedPhrase, msgBytes)

        AuthRemoteApi.registerAccount(
            context = context,
            publicId = identity.publicId,
            passportBlobBase64 = passportBlobB64,
            nonce = nonce,
            ed25519Hex = hybridSig.ed25519Hex,
            mldsaBase64 = hybridSig.mldsaBase64,
            handle = normalizedHandle,
            liteAuthTokenHex = liteAuthTokenHex,
            deviceIdHex = deviceIdHex,
            deviceName = deviceName
        ).map { Unit }
    }
}
