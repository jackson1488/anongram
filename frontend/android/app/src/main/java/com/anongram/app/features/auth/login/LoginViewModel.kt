package com.anongram.app.features.auth.login

import android.content.Context
import com.anongram.app.features.auth.data.crypto.Bip39DictionaryRuEn
import com.anongram.app.features.auth.data.crypto.KeyExportManager
import com.anongram.app.features.auth.data.remote.AuthRemoteApi
import com.anongram.app.features.auth.data.remote.HttpApiException
import com.anongram.app.features.auth.domain.model.SeedLanguage
import com.anongram.app.features.auth.domain.model.SeedPhrase
import com.anongram.app.features.auth.domain.model.UserIdentity
import com.anongram.app.features.auth.domain.repository.IAuthRepository
import com.anongram.app.features.auth.domain.repository.LinkedDeviceBundle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface AccountLookupUiState {
    data object Idle : AccountLookupUiState
    data object Checking : AccountLookupUiState
    data class Found(val publicId: String?, val handle: String?) : AccountLookupUiState
    data object NotFound : AccountLookupUiState
    data object Burned : AccountLookupUiState
    data object Offline : AccountLookupUiState
}

data class LoginUiState(
    val identifierInput: String = "",
    val passwordInput: String = "",
    val lookupState: AccountLookupUiState = AccountLookupUiState.Idle,
    val isSubmittingLite: Boolean = false,
    val liteErrorCode: String? = null
)

/**
 * Модульный координатор входа:
 * - Центральный вход по `@никнейму` / `Public Key` (+ загрузка файла `.anongram-key.txt`) и паролю;
 * - Постоянная live-проверка существования аккаунта на сервере при вводе логина;
 * - Восстановление по 24 английским словам и QR device-link перенос.
 */
class LoginViewModel(
    private val authRepository: IAuthRepository,
    private val scope: CoroutineScope,
    private val appContext: Context
) {
    private val _state = MutableStateFlow(LoginUiState())
    val state: StateFlow<LoginUiState> = _state.asStateFlow()

    private var lookupJob: Job? = null

    fun reset() {
        lookupJob?.cancel()
        _state.value = LoginUiState()
    }

    fun updateIdentifier(raw: String) {
        _state.update { it.copy(identifierInput = raw, liteErrorCode = null) }
        triggerLookup(raw)
    }

    fun importKeyFileContent(rawContent: String): Boolean {
        val parsedHex = KeyExportManager.parsePublicKeyInput(rawContent)
        val valueToSet = parsedHex ?: rawContent.trim()
        if (valueToSet.isBlank()) return false
        updateIdentifier(valueToSet)
        return true
    }

    fun updatePassword(raw: String) {
        _state.update { it.copy(passwordInput = raw, liteErrorCode = null) }
    }

    private fun triggerLookup(raw: String) {
        lookupJob?.cancel()
        val clean = raw.trim()
        if (clean.length < 2 || clean == "@") {
            _state.update { it.copy(lookupState = AccountLookupUiState.Idle) }
            return
        }

        val parsedKey = KeyExportManager.parsePublicKeyInput(clean)
        val lookupToken = parsedKey ?: clean
        val isShortNonKey = parsedKey == null && lookupToken.removePrefix("@").length < 2
        if (isShortNonKey) {
            _state.update { it.copy(lookupState = AccountLookupUiState.Idle) }
            return
        }

        _state.update { it.copy(lookupState = AccountLookupUiState.Checking) }
        lookupJob = scope.launch {
            delay(350)
            val res = AuthRemoteApi.lookupAccountByLogin(appContext, lookupToken)
            res.fold(
                onSuccess = { lookup ->
                    val next = when {
                        lookup.burned -> AccountLookupUiState.Burned
                        lookup.exists -> AccountLookupUiState.Found(lookup.publicId, lookup.handle)
                        else -> AccountLookupUiState.NotFound
                    }
                    _state.update { cur ->
                        if (cur.identifierInput.trim() != clean) cur else cur.copy(lookupState = next)
                    }
                },
                onFailure = {
                    _state.update { cur ->
                        if (cur.identifierInput.trim() != clean) cur else cur.copy(lookupState = AccountLookupUiState.Offline)
                    }
                }
            )
        }
    }

    fun submitLiteLogin(onSuccess: () -> Unit) {
        val cur = _state.value
        if (cur.isSubmittingLite) return
        _state.update { it.copy(isSubmittingLite = true, liteErrorCode = null) }

        scope.launch {
            val res = authRepository.recoverLite(cur.identifierInput.trim(), cur.passwordInput)
            res.fold(
                onSuccess = {
                    _state.update { it.copy(isSubmittingLite = false, liteErrorCode = null) }
                    onSuccess()
                },
                onFailure = { err ->
                    val code = when {
                        err is HttpApiException && err.message.contains("lite_recovery_not_configured", true) ->
                            "lite_recovery_not_configured"
                        err is HttpApiException && err.statusCode == 410 -> "account_burned"
                        AuthRemoteApi.isNetworkFailure(err) -> "offline"
                        else -> err.message ?: "invalid"
                    }
                    _state.update { it.copy(isSubmittingLite = false, liteErrorCode = code) }
                }
            )
        }
    }

    suspend fun restoreFromSeedWords(words: List<String>): Result<UserIdentity> {
        val normalized = words.map { Bip39DictionaryRuEn.normalizeWord(it, SeedLanguage.EN) }
        val valid = Bip39DictionaryRuEn.validate24Words(normalized, appContext)
            ?: return Result.failure(IllegalArgumentException("invalid_seed"))
        val phrase = SeedPhrase(words = normalized, language = valid)
        val res = authRepository.restoreIdentity(phrase)
        res.onSuccess { identity ->
            authRepository.saveIdentityToKeystore(identity, phrase, null)
        }
        return res
    }

    suspend fun loginWithLinkedBundle(bundle: LinkedDeviceBundle): Result<UserIdentity> {
        return authRepository.loginWithLinkedBundle(bundle)
    }
}
