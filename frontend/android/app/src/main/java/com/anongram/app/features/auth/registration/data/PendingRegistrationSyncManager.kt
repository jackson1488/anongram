package com.anongram.app.features.auth.registration.data

import android.content.Context
import android.os.Build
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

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
 * Управляет отложенной синхронизацией офлайн-регистрации:
 * - если пользователь нажал «Продолжить локально» без сети, его уникальный `publicId`
 *   и ключи работают сразу;
 * - при появлении сети менеджер регистрирует аккаунт на сервере;
 * - если выбранный ранее `@никнейм` к тому моменту успели занять, аккаунт безопасно
 *   регистрируется без него, а конфликтный никнейм отзывается без потери ключа/аккаунта.
 */
object PendingRegistrationSyncManager {

    private const val PREFS_NAME = "anongram_pending_reg_sync"
    private const val KEY_PENDING_SYNC = "pending_network_sync"
    private const val KEY_PENDING_HANDLE = "pending_handle"
    private const val KEY_PENDING_LITE_TOKEN = "pending_lite_token"
    private const val KEY_HANDLE_CONFLICT_NOTICE = "handle_conflict_notice"

    private val syncMutex = Mutex()

    fun markPending(
        context: Context,
        handle: String?,
        liteAuthTokenHex: String?
    ) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_PENDING_SYNC, true)
            .putString(KEY_PENDING_HANDLE, handle.orEmpty())
            .putString(KEY_PENDING_LITE_TOKEN, liteAuthTokenHex.orEmpty())
            .putBoolean(KEY_HANDLE_CONFLICT_NOTICE, false)
            .apply()
    }

    fun isPending(context: Context): Boolean {
        return context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_PENDING_SYNC, false)
    }

    fun hasHandleConflictNotice(context: Context): Boolean {
        return context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_HANDLE_CONFLICT_NOTICE, false)
    }

    fun clearHandleConflictNotice(context: Context) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_HANDLE_CONFLICT_NOTICE, false)
            .apply()
    }

    fun clearPending(context: Context) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .apply()
    }

    suspend fun syncIfPending(context: Context): PendingSyncOutcome = syncMutex.withLock {
        val appCtx = context.applicationContext
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_PENDING_SYNC, false)) {
            return PendingSyncOutcome.AlreadySynced
        }

        val vault = KeystoreVault(appCtx)
        val identity = vault.loadIdentity()
        val seedPhrase = vault.loadSeedPhrase()
        if (identity == null || seedPhrase == null) {
            clearPending(appCtx)
            return PendingSyncOutcome.AlreadySynced
        }

        val pendingHandle = prefs.getString(KEY_PENDING_HANDLE, null)?.takeIf { it.isNotBlank() }
            ?: identity.handle
        val pendingLiteToken = prefs.getString(KEY_PENDING_LITE_TOKEN, null)?.takeIf { it.isNotBlank() }

        val attempt = submitRegistration(appCtx, identity, seedPhrase, pendingHandle, pendingLiteToken)
        if (attempt.isSuccess) {
            clearPending(appCtx)
            return PendingSyncOutcome.Registered(handleClearedDueToConflict = false)
        }

        val err = attempt.exceptionOrNull()
        if (err is HttpApiException && err.statusCode == 409) {
            if (err.message.contains("account_already_exists", ignoreCase = true)) {
                clearPending(appCtx)
                return PendingSyncOutcome.AlreadySynced
            }
            if (err.message.contains("handle_taken", ignoreCase = true) && !pendingHandle.isNullOrBlank()) {
                // Никнейм успели занять пока пользователь был офлайн — безопасно отзываем никнейм
                // и регистрируем уникальный publicId без потери аккаунта.
                val retryNoHandle = submitRegistration(appCtx, identity, seedPhrase, null, pendingLiteToken)
                if (retryNoHandle.isSuccess) {
                    vault.updateHandle(null)
                    ProfileMetaStore.ensureLoaded(appCtx)
                    val curMeta = ProfileMetaStore.profileFlow.value
                    val curDisplayName = curMeta?.displayName.orEmpty()
                    ProfileMetaStore.saveFields(
                        context = appCtx,
                        displayName = if (curDisplayName == pendingHandle || curDisplayName.isBlank()) "Anon_${identity.publicId.take(4)}" else curDisplayName,
                        username = "",
                        bio = curMeta?.bio.orEmpty()
                    )
                    prefs.edit()
                        .putBoolean(KEY_PENDING_SYNC, false)
                        .putString(KEY_PENDING_HANDLE, "")
                        .putString(KEY_PENDING_LITE_TOKEN, "")
                        .putBoolean(KEY_HANDLE_CONFLICT_NOTICE, true)
                        .apply()
                    return PendingSyncOutcome.Registered(handleClearedDueToConflict = true)
                }
            }
        }

        val message = err?.message ?: "offline"
        return if (AuthRemoteApi.isNetworkFailure(err)) {
            PendingSyncOutcome.DeferredOffline(message)
        } else {
            PendingSyncOutcome.FailedPermanent(message)
        }
    }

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
