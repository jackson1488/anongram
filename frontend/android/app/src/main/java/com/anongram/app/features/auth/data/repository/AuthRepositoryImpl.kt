package com.anongram.app.features.auth.data.repository

import android.content.Context
import android.os.Build
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.features.auth.data.crypto.Bip39DictionaryRuEn
import com.anongram.app.features.auth.data.crypto.KeyExportManager
import com.anongram.app.features.auth.data.crypto.KeyGenerator
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import com.anongram.app.features.auth.data.remote.AuthRemoteApi
import com.anongram.app.features.auth.data.remote.HttpApiException
import com.anongram.app.features.auth.data.remote.ServerConfigStore
import com.anongram.app.features.auth.data.transfer.DeviceLinkCoordinator
import com.anongram.app.features.auth.data.wipe.AccountWipeManager
import com.anongram.app.features.auth.domain.model.AuthState
import com.anongram.app.features.auth.domain.model.DeviceRole
import com.anongram.app.features.auth.domain.model.SeedLanguage
import com.anongram.app.features.auth.domain.model.SeedPhrase
import com.anongram.app.features.auth.domain.model.UserIdentity
import com.anongram.app.features.auth.domain.repository.HandleAvailability
import com.anongram.app.features.auth.domain.repository.IAuthRepository
import com.anongram.app.features.auth.domain.repository.LinkedDeviceBundle
import com.anongram.app.features.auth.domain.repository.LiteRecoveryResult
import com.anongram.app.features.auth.domain.validation.HandleValidationResult
import com.anongram.app.features.auth.domain.validation.UnicodeHandleValidator
import com.anongram.app.features.auth.registration.data.PendingRegistrationSyncManager
import com.anongram.app.features.profile.data.ProfileMetaStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.charset.StandardCharsets

/**
 * Сигнализирует, что сетевая регистрация не выполнена из-за отсутствия сети/недоступности сервера
 * и пользователь может безопасно завершить вход локально с фоновой автосинхронизацией.
 */
class OfflineRegistrationException(
    val identity: UserIdentity,
    val normalizedHandle: String?,
    val liteAuthTokenHex: String?,
    cause: Throwable?
) : Exception(cause?.message ?: "offline", cause)

/**
 * Основная реализация [IAuthRepository] для стандартной 24-словной EN BIP-39 архитектуры,
 * облегчённого входа (`@никнейм` или `Public Key` + пароль), QR device-link,
 * отложенной автосинхронизации офлайн-регистраций и безопасного вайпа.
 */
class AuthRepositoryImpl(
    context: Context,
    private val vault: KeystoreVault = KeystoreVault(context.applicationContext)
) : IAuthRepository {

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(Dispatchers.IO)

    private val _authState = MutableStateFlow<AuthState>(AuthState.Loading)
    override val authState: StateFlow<AuthState> = _authState.asStateFlow()

    init {
        scope.launch {
            Bip39DictionaryRuEn.init(appContext)
            ServerConfigStore.ensureLoaded(appContext)
            checkExistingSession()
        }
        scope.launch {
            com.anongram.app.features.auth.data.MultiAccountStore.sessionChangedFlow.collect {
                checkExistingSession()
            }
        }
    }

    override suspend fun checkExistingSession(): AuthState = withContext(Dispatchers.IO) {
        com.anongram.app.features.auth.data.MultiAccountStore.ensureInitialized(appContext)
        if (vault.hasSession()) {
            val identity = vault.loadIdentity()
            if (identity != null) {
                AnonGramEncryptedDb.setActiveAccountScope(appContext, identity.publicId, lockCurrent = false)
                val state = AuthState.Authenticated(identity)
                _authState.value = state
                scope.launch {
                    PendingRegistrationSyncManager.syncIfPending(appContext)
                }
                return@withContext state
            }
        }
        val unauth = AuthState.Unauthenticated
        _authState.value = unauth
        unauth
    }

    override suspend fun checkHandleAvailability(rawHandle: String): Result<HandleAvailability> =
        withContext(Dispatchers.IO) {
            when (val validation = UnicodeHandleValidator.validate(rawHandle)) {
                is HandleValidationResult.Invalid -> {
                    Result.failure(IllegalArgumentException(validation.reason.name))
                }
                is HandleValidationResult.Valid -> {
                    val remote = AuthRemoteApi.checkHandle(appContext, validation.normalized)
                    remote.fold(
                        onSuccess = { json ->
                            val valid = json.optBoolean("valid", true)
                            val available = json.optBoolean("available", false)
                            if (!valid) {
                                Result.failure(IllegalArgumentException("INVALID_HANDLE"))
                            } else {
                                Result.success(
                                    HandleAvailability(
                                        normalized = validation.normalized,
                                        available = available,
                                        offlineFallback = false
                                    )
                                )
                            }
                        },
                        onFailure = { err ->
                            if (err is HttpApiException && err.statusCode in 400..499) {
                                Result.failure(err)
                            } else {
                                Result.success(
                                    HandleAvailability(
                                        normalized = validation.normalized,
                                        available = true,
                                        offlineFallback = true
                                    )
                                )
                            }
                        }
                    )
                }
            }
        }

    override suspend fun createIdentity(
        nickname: String,
        language: SeedLanguage,
        handle: String?
    ): Pair<UserIdentity, SeedPhrase> = withContext(Dispatchers.Default) {
        val cleanHandle = handle?.let { UnicodeHandleValidator.normalizeOrNull(it) }
        val cleanNickname = nickname.trim()
            .ifEmpty { cleanHandle ?: "Anon_${System.currentTimeMillis() % 10000}" }
        val seedPhrase = Bip39DictionaryRuEn.generate24Words(SeedLanguage.EN, appContext)
        val identity = KeyGenerator.deriveIdentity(
            nickname = cleanNickname,
            seedPhrase = seedPhrase,
            handle = cleanHandle,
            deviceRole = DeviceRole.MASTER
        )
        identity to seedPhrase
    }

    override suspend fun registerAccount(
        identity: UserIdentity,
        seedPhrase: SeedPhrase,
        handle: String?,
        recoveryPassword: String?
    ): Result<UserIdentity> = withContext(Dispatchers.IO) {
        val normalizedHandle = handle?.takeIf { it.isNotBlank() }?.let { raw ->
            UnicodeHandleValidator.normalizeOrNull(raw)
                ?: return@withContext Result.failure(IllegalArgumentException("invalid_handle"))
        }
        val finalIdentity = identity.copy(
            handle = normalizedHandle ?: identity.handle,
            nickname = identity.nickname.ifBlank { normalizedHandle ?: "AnonUser" }
        )

        val cleanPassword = recoveryPassword?.takeIf {
            it.isNotEmpty() && !it.any { ch -> ch.isWhitespace() || ch == '\n' || ch == '\r' } && it.length >= 6
        }
        val liteTokenHex = cleanPassword?.let { pwd ->
            KeyGenerator.deriveLiteRecoveryTokenHex(pwd, finalIdentity.publicId)
        }

        val regRes = PendingRegistrationSyncManager.submitRegistration(
            context = appContext,
            identity = finalIdentity,
            seedPhrase = seedPhrase,
            handle = normalizedHandle,
            liteAuthTokenHex = liteTokenHex
        )

        if (regRes.isSuccess) {
            PendingRegistrationSyncManager.clearPending(appContext)
            return@withContext Result.success(finalIdentity)
        }

        val err = regRes.exceptionOrNull()
        if (err is HttpApiException && err.statusCode == 409 &&
            err.message.contains("account_already_exists", ignoreCase = true)
        ) {
            PendingRegistrationSyncManager.clearPending(appContext)
            return@withContext Result.success(finalIdentity)
        }

        if (AuthRemoteApi.isNetworkFailure(err)) {
            return@withContext Result.failure(
                OfflineRegistrationException(
                    identity = finalIdentity,
                    normalizedHandle = normalizedHandle,
                    liteAuthTokenHex = liteTokenHex,
                    cause = err
                )
            )
        }

        Result.failure(err ?: IllegalStateException("registration_failed"))
    }

    override suspend fun restoreIdentity(seedPhrase: SeedPhrase): Result<UserIdentity> =
        withContext(Dispatchers.Default) {
            runCatching {
                val detectedLang = Bip39DictionaryRuEn.validate24Words(seedPhrase.words, appContext)
                    ?: throw IllegalArgumentException("invalid_seed_24")

                val normalizedWords = seedPhrase.words.map {
                    Bip39DictionaryRuEn.normalizeWord(it, detectedLang)
                }
                val cleanPhrase = SeedPhrase(words = normalizedWords, language = detectedLang)
                var identity = KeyGenerator.deriveIdentity(
                    nickname = "AnonUser",
                    seedPhrase = cleanPhrase,
                    deviceRole = DeviceRole.MASTER
                )

                val passport = AuthRemoteApi.fetchPassport(appContext, identity.publicId).getOrNull()
                if (passport != null) {
                    val remoteHandle = if (passport.isNull("handle")) null else passport.optString("handle", "").trim().takeIf { it.isNotBlank() && !it.equals("null", true) }
                    val remoteNick = if (passport.isNull("nickname")) null else passport.optString("nickname", "").trim().takeIf { it.isNotBlank() && !it.equals("null", true) }
                    identity = identity.copy(
                        handle = remoteHandle ?: identity.handle,
                        nickname = remoteNick ?: remoteHandle ?: identity.nickname
                    )
                }
                val profileMeta = AuthRemoteApi.fetchAccountProfileMeta(appContext, identity.publicId).getOrNull()
                if (profileMeta != null) {
                    val mHandle = profileMeta.handle.trim().takeIf { it.isNotBlank() && !it.equals("null", true) }
                    val mName = profileMeta.displayName.trim().takeIf { it.isNotBlank() && !it.equals("null", true) }
                    identity = identity.copy(
                        handle = mHandle ?: identity.handle,
                        nickname = mName ?: mHandle ?: identity.nickname
                    )
                }
                identity
            }
        }

    override suspend fun recoverLite(publicKeyOrId: String, password: String): Result<LiteRecoveryResult> =
        withContext(Dispatchers.IO) {
            if (password.any { it.isWhitespace() || it == '\n' || it == '\r' } || password.length < 6) {
                return@withContext Result.failure(IllegalArgumentException("invalid_password_min_6"))
            }

            val rawTrimmed = publicKeyOrId.trim()
            if (rawTrimmed.isBlank()) {
                return@withContext Result.failure(IllegalArgumentException("missing_login_identifier"))
            }

            val parsedKey = KeyExportManager.parsePublicKeyInput(rawTrimmed)
            val resolvedHandleInput = if (parsedKey == null) rawTrimmed.removePrefix("@") else null

            val lookup = AuthRemoteApi.lookupAccountByLogin(appContext, parsedKey ?: rawTrimmed)
                .getOrElse { return@withContext Result.failure(it) }

            if (lookup.burned) {
                return@withContext Result.failure(HttpApiException(410, "account_burned"))
            }

            val resolvedPublicId = lookup.publicId ?: when {
                parsedKey != null && parsedKey.length == 32 -> parsedKey
                parsedKey != null && parsedKey.length == 64 ->
                    KeyGenerator.sha256Hex(parsedKey.toByteArray(StandardCharsets.UTF_8)).take(32)
                else -> return@withContext Result.failure(HttpApiException(404, "account_not_found"))
            }

            val liteTokenHex = KeyGenerator.deriveLiteRecoveryTokenHex(password, resolvedPublicId)
            val localSeedHex = KeyGenerator.generateLocalLinkedDeviceSeedHex()
            val localVkHex = KeyGenerator.deriveEd25519PublicKeyFromSeedHex(localSeedHex)
            val deviceIdHex = KeyGenerator.deriveDeviceIdHex(localVkHex)
            val deviceName = "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}"

            val resp = AuthRemoteApi.recoverLite(
                context = appContext,
                publicId = resolvedPublicId,
                handle = lookup.handle ?: resolvedHandleInput,
                liteAuthTokenHex = liteTokenHex,
                newDeviceIdHex = deviceIdHex,
                newDevicePkHex = localVkHex,
                newDeviceName = deviceName
            ).getOrElse { return@withContext Result.failure(it) }

            val publicId = resp.optString("publicId", resolvedPublicId).takeIf { !resp.isNull("publicId") && it.isNotBlank() && !it.equals("null", true) } ?: resolvedPublicId
            val masterVkHex = resp.optString("masterVkHex", "").takeIf { !resp.isNull("masterVkHex") && it.isNotBlank() && !it.equals("null", true) }
                ?: parsedKey?.takeIf { it.length == 64 } ?: ""
            val handle = resp.optString("handle", "").trim().takeIf { !resp.isNull("handle") && it.isNotBlank() && !it.equals("null", true) } ?: lookup.handle
            val displayName = resp.optString("displayName", "").trim().takeIf { !resp.isNull("displayName") && it.isNotBlank() && !it.equals("null", true) }
                ?: resp.optString("nickname", "").trim().takeIf { !resp.isNull("nickname") && it.isNotBlank() && !it.equals("null", true) }
                ?: handle
                ?: "AnonUser"
            val bio = resp.optString("bio", "").trim().takeIf { !resp.isNull("bio") && it.isNotBlank() && !it.equals("null", true) }

            val identity = UserIdentity(
                publicId = publicId,
                nickname = displayName,
                avatarUri = null,
                masterVkHex = masterVkHex,
                pqMasterVkHex = resp.optString("pqMasterVkHex", "").takeIf { !resp.isNull("pqMasterVkHex") && it.isNotBlank() && !it.equals("null", true) },
                handle = handle,
                deviceRole = DeviceRole.LINKED,
                deviceIdHex = deviceIdHex,
                mldsaVkBase64 = resp.optString("mldsaVkBase64", "").takeIf { !resp.isNull("mldsaVkBase64") && it.isNotBlank() && !it.equals("null", true) }
            )

            com.anongram.app.features.auth.data.MultiAccountStore.prepareForNewAccount(appContext, identity)
            vault.saveLinkedIdentity(identity, localSeedHex, SeedLanguage.EN)
            ProfileMetaStore.saveFields(
                context = appContext,
                displayName = displayName,
                username = handle.orEmpty(),
                bio = bio.orEmpty()
            )
            com.anongram.app.features.auth.data.MultiAccountStore.syncCurrentIdentity(appContext)
            _authState.value = AuthState.Authenticated(identity)

            Result.success(
                LiteRecoveryResult(
                    identity = identity,
                    displayName = displayName,
                    bio = bio,
                    handle = handle,
                    isLiteEmptyProfile = true
                )
            )
        }

    override suspend fun loginWithLinkedBundle(bundle: LinkedDeviceBundle): Result<UserIdentity> =
        withContext(Dispatchers.IO) {
            runCatching {
                val identity = UserIdentity(
                    publicId = bundle.publicId,
                    nickname = bundle.nickname.ifBlank { bundle.handle ?: "AnonUser" },
                    avatarUri = bundle.avatarUri,
                    masterVkHex = bundle.masterVkHex,
                    pqMasterVkHex = bundle.pqMasterVkHex,
                    handle = bundle.handle,
                    deviceRole = DeviceRole.LINKED,
                    deviceIdHex = bundle.deviceIdHex,
                    mldsaVkBase64 = bundle.mldsaVkBase64
                )
                com.anongram.app.features.auth.data.MultiAccountStore.prepareForNewAccount(
                    context = appContext,
                    newIdentity = identity,
                    resetExistingDb = true
                )
                vault.saveLinkedIdentity(identity, bundle.deviceSeedHex, SeedLanguage.EN)
                ProfileMetaStore.saveFields(
                    context = appContext,
                    displayName = identity.nickname,
                    username = identity.handle.orEmpty(),
                    bio = "",
                    birthday = ""
                )
                com.anongram.app.features.auth.data.MultiAccountStore.syncCurrentIdentity(appContext)
                _authState.value = AuthState.Authenticated(identity)
                identity
            }
        }

    override suspend fun saveIdentityToKeystore(
        identity: UserIdentity,
        seedPhrase: SeedPhrase,
        pin: String?
    ): Unit = withContext(Dispatchers.IO) {
        com.anongram.app.features.auth.data.MultiAccountStore.prepareForNewAccount(appContext, identity)
        vault.saveIdentity(identity, seedPhrase, pin)
        ProfileMetaStore.saveFields(
            context = appContext,
            displayName = identity.nickname,
            username = identity.handle.orEmpty(),
            bio = "",
            birthday = ""
        )
        com.anongram.app.features.auth.data.MultiAccountStore.syncCurrentIdentity(appContext)
        _authState.value = AuthState.Authenticated(identity)
    }

    override suspend fun publishPassportToServer(identity: UserIdentity): Result<Unit> =
        withContext(Dispatchers.IO) {
            val seedPhrase = vault.loadSeedPhrase()
                ?: return@withContext Result.failure(IllegalStateException("missing_master_seed"))
            val currentPassport = AuthRemoteApi.fetchPassport(appContext, identity.publicId).getOrNull()
            val nextVersion = (currentPassport?.optLong("version", 0L) ?: 0L) + 1L
            val device = DeviceLinkCoordinator.RemoteDeviceItem(
                deviceIdHex = identity.deviceIdHex.ifBlank { KeyGenerator.deriveDeviceIdHex(identity.masterVkHex) },
                deviceName = "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}",
                role = if (identity.deviceRole == DeviceRole.MASTER) "master" else "linked",
                addedAtSec = System.currentTimeMillis() / 1000L,
                revoked = false
            )
            val blobB64 = DeviceLinkCoordinator.buildSignedPassportBlobB64(
                identity = identity,
                seedPhrase = seedPhrase,
                version = nextVersion,
                devices = listOf(device)
            )
            val nonce = AuthRemoteApi.fetchChallenge(appContext, identity.publicId, "update_passport")
                .getOrElse { return@withContext Result.failure(it) }
            val msgBytes = KeyGenerator.buildAuthSigningMessage(
                action = "update_passport",
                publicId = identity.publicId,
                nonce = nonce,
                extra = nextVersion.toString()
            )
            val hybridSig = KeyGenerator.signHybridWithSeedPhrase(seedPhrase, msgBytes)
            AuthRemoteApi.postPassport(
                context = appContext,
                publicId = identity.publicId,
                passportBlobBase64 = blobB64,
                nonce = nonce,
                ed25519Hex = hybridSig.ed25519Hex,
                mldsaBase64 = hybridSig.mldsaBase64
            )
        }

    override suspend fun logout(): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val currentIdentity = runCatching { vault.loadIdentity() }.getOrNull()
            val isLinkedDevice = runCatching { !vault.isMasterDevice() }.getOrDefault(false)
            val currentScope = currentIdentity?.publicId
                ?.let { AnonGramEncryptedDb.normalizeScope(it) }
                ?: com.anongram.app.features.auth.data.MultiAccountStore.activeAccountId.value
                ?: AnonGramEncryptedDb.activeAccountScope

            // Если это связанное (не-мастер) устройство — уведомляем сервер о выходе,
            // чтобы Master мгновенно увидел завершение сеанса и перенёс его в «Историю сеансов».
            if (isLinkedDevice && currentIdentity != null) {
                runCatching {
                    kotlinx.coroutines.withTimeoutOrNull(2_500L) {
                        com.anongram.app.features.auth.data.transfer.DeviceLinkCoordinator
                            .selfLogoutLinkedDevice(appContext)
                    }
                }
            }

            runCatching {
                com.anongram.app.features.push.wake.FcmWakeSettings.onLogout(appContext)
            }
            com.anongram.app.features.push.service.AnonChatSyncService.stop(appContext)
            com.anongram.app.features.transfer.MultiDeviceChatSyncManager.stop()
            AnonGramEncryptedDb.lock()
            PendingRegistrationSyncManager.clearPending(appContext, currentIdentity?.publicId)
            com.anongram.app.features.transfer.PendingOutboxStore.clearForAccount(appContext, currentScope)
            com.anongram.app.features.settings.devices.remote.data.LocalDevicePermissionsStore
                .clearForScope(appContext, currentIdentity?.publicId.orEmpty())

            var switched = false
            var candidateId = com.anongram.app.features.auth.data.MultiAccountStore
                .removeAccountAndGetNext(appContext, currentScope, currentIdentity?.publicId)
            while (candidateId != null) {
                if (com.anongram.app.features.auth.data.MultiAccountStore.switchAccount(
                        appContext,
                        candidateId,
                        saveCurrentSnapshot = false
                    )
                ) {
                    switched = true
                    break
                }
                val deadId = candidateId
                AccountWipeManager.shredSingleAccountArtifacts(appContext, deadId, deadId)
                candidateId = com.anongram.app.features.auth.data.MultiAccountStore
                    .removeAccountAndGetNext(appContext, deadId)
            }
            if (switched) {
                AccountWipeManager.shredSingleAccountArtifacts(appContext, currentScope, currentIdentity?.publicId)
                com.anongram.app.features.settings.devices.remote.data.LocalDevicePermissionsStore
                    .refreshForActiveAccount(appContext)
            } else {
                com.anongram.app.features.auth.data.MultiAccountStore.clearAll(appContext)
                AccountWipeManager.shredSingleAccountArtifacts(appContext, currentScope, currentIdentity?.publicId)
                AccountWipeManager.lockAndClearVolatileState(appContext, destroyMasterKey = true)
                _authState.value = AuthState.Unauthenticated
                AccountWipeManager.launchBackgroundShred(appContext)
            }
        }
    }

    override suspend fun burnAccountForever(): Result<Unit> = withContext(Dispatchers.IO) {
        AccountWipeManager.burnAccountForever(appContext).also { res ->
            if (res.isSuccess && !vault.hasSession()) {
                _authState.value = AuthState.Unauthenticated
            }
        }
    }
}
