package com.anongram.app.features.auth.registration

import android.content.Context
import com.anongram.app.features.auth.data.crypto.KeyGenerator
import com.anongram.app.features.auth.data.repository.OfflineRegistrationException
import com.anongram.app.features.auth.domain.model.SeedLanguage
import com.anongram.app.features.auth.domain.model.SeedPhrase
import com.anongram.app.features.auth.domain.model.UserIdentity
import com.anongram.app.features.auth.domain.repository.IAuthRepository
import com.anongram.app.features.auth.domain.validation.HandleValidationError
import com.anongram.app.features.auth.domain.validation.HandleValidationResult
import com.anongram.app.features.auth.domain.validation.UnicodeHandleValidator
import com.anongram.app.features.auth.registration.data.PendingRegistrationSyncManager
import com.anongram.app.features.settings.security.data.PasscodeStore
import com.anongram.app.features.settings.security.data.PasscodeType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface HandleCheckUiState {
    data object Idle : HandleCheckUiState
    data object Checking : HandleCheckUiState
    data class ValidAvailable(val normalized: String, val offlineFallback: Boolean) : HandleCheckUiState
    data class Taken(val normalized: String) : HandleCheckUiState
    data class Invalid(val error: HandleValidationError) : HandleCheckUiState
}

enum class PasswordValidationError {
    CONTAINS_WHITESPACE,
    TOO_SHORT,
    MISMATCH
}

sealed interface OrbCeremonyStatus {
    data object Idle : OrbCeremonyStatus
    data object Running : OrbCeremonyStatus
    data object Completed : OrbCeremonyStatus
    data class OfflineSheet(
        val identity: UserIdentity,
        val normalizedHandle: String?,
        val liteAuthTokenHex: String?
    ) : OrbCeremonyStatus
    data class ServerRejected(val message: String) : OrbCeremonyStatus
}

data class RegistrationDraftState(
    val handleInput: String = "",
    val normalizedHandle: String? = null,
    val handleCheck: HandleCheckUiState = HandleCheckUiState.Idle,
    val recoveryPassword: String = "",
    val recoveryPasswordSkipped: Boolean = false,
    val generatedIdentity: UserIdentity? = null,
    val generatedSeedPhrase: SeedPhrase? = null,
    val isPreparingKeys: Boolean = false,
    val seedBackupConfirmed: Boolean = false,
    val quizPassed: Boolean = false,
    val appLockPin: String? = null,
    val orbProgress: Float = 0f,
    val orbStatus: OrbCeremonyStatus = OrbCeremonyStatus.Idle
)

/**
 * Модульный координатор состояния и бизнес-логики регистрации (6 шагов, EN 24 слова,
 * опциональный пароль >= 6 символов без пробелов, ПИН приложения перед Орбом, финальный Стелс-Орб).
 */
class RegistrationViewModel(
    private val authRepository: IAuthRepository,
    private val scope: CoroutineScope
) {
    private val _state = MutableStateFlow(RegistrationDraftState())
    val state: StateFlow<RegistrationDraftState> = _state.asStateFlow()

    private var handleCheckJob: Job? = null
    private var orbJob: Job? = null

    fun reset() {
        handleCheckJob?.cancel()
        orbJob?.cancel()
        _state.value = RegistrationDraftState()
    }

    fun updateHandleInput(raw: String) {
        if (raw.any { it.isWhitespace() || it == '\n' || it == '\r' }) {
            _state.update {
                it.copy(handleCheck = HandleCheckUiState.Invalid(HandleValidationError.CONTAINS_WHITESPACE))
            }
            return
        }

        handleCheckJob?.cancel()
        if (raw.isEmpty() || raw == "@") {
            _state.update {
                it.copy(
                    handleInput = raw,
                    normalizedHandle = null,
                    handleCheck = HandleCheckUiState.Idle
                )
            }
            return
        }

        when (val validation = UnicodeHandleValidator.validate(raw)) {
            is HandleValidationResult.Invalid -> {
                _state.update {
                    it.copy(
                        handleInput = raw,
                        normalizedHandle = null,
                        handleCheck = HandleCheckUiState.Invalid(validation.reason)
                    )
                }
            }
            is HandleValidationResult.Valid -> {
                _state.update {
                    it.copy(
                        handleInput = raw,
                        normalizedHandle = validation.normalized,
                        handleCheck = HandleCheckUiState.Checking
                    )
                }
                handleCheckJob = scope.launch {
                    delay(350)
                    val res = authRepository.checkHandleAvailability(raw)
                    res.fold(
                        onSuccess = { avail ->
                            _state.update { cur ->
                                if (cur.normalizedHandle != avail.normalized) return@update cur
                                cur.copy(
                                    handleCheck = if (avail.available) {
                                        HandleCheckUiState.ValidAvailable(avail.normalized, avail.offlineFallback)
                                    } else {
                                        HandleCheckUiState.Taken(avail.normalized)
                                    }
                                )
                            }
                        },
                        onFailure = {
                            _state.update { cur ->
                                cur.copy(
                                    handleCheck = HandleCheckUiState.ValidAvailable(
                                        normalized = validation.normalized,
                                        offlineFallback = true
                                    )
                                )
                            }
                        }
                    )
                }
            }
        }
    }

    fun skipHandle() {
        handleCheckJob?.cancel()
        _state.update {
            it.copy(
                handleInput = "",
                normalizedHandle = null,
                handleCheck = HandleCheckUiState.Idle
            )
        }
    }

    fun validatePassword(password: String, confirm: String): PasswordValidationError? {
        if (password.any { it.isWhitespace() || it == '\n' || it == '\r' } ||
            confirm.any { it.isWhitespace() || it == '\n' || it == '\r' }
        ) {
            return PasswordValidationError.CONTAINS_WHITESPACE
        }
        if (password.length < 6) {
            return PasswordValidationError.TOO_SHORT
        }
        if (password != confirm) {
            return PasswordValidationError.MISMATCH
        }
        return null
    }

    fun setRecoveryPassword(password: String) {
        _state.update {
            it.copy(
                recoveryPassword = password,
                recoveryPasswordSkipped = false
            )
        }
    }

    fun skipRecoveryPassword() {
        _state.update {
            it.copy(
                recoveryPassword = "",
                recoveryPasswordSkipped = true
            )
        }
    }

    fun ensureIdentityPrepared() {
        val cur = _state.value
        if ((cur.generatedIdentity != null && cur.generatedSeedPhrase != null) || cur.isPreparingKeys) {
            val expectedHandle = cur.normalizedHandle
            val id = cur.generatedIdentity
            if (id != null && id.handle != expectedHandle) {
                _state.update {
                    it.copy(
                        generatedIdentity = id.copy(
                            handle = expectedHandle,
                            nickname = expectedHandle ?: id.nickname
                        )
                    )
                }
            }
            return
        }
        _state.update { it.copy(isPreparingKeys = true) }
        scope.launch {
            prepareIdentityNow()
        }
    }

    suspend fun ensureIdentityPreparedSuspend() {
        val cur = _state.value
        if (cur.generatedIdentity != null && cur.generatedSeedPhrase != null) {
            ensureIdentityPrepared()
            return
        }
        prepareIdentityNow()
    }

    private suspend fun prepareIdentityNow() {
        _state.update { it.copy(isPreparingKeys = true) }
        runCatching {
            val h = _state.value.normalizedHandle
            val nick = h ?: "Anon_${System.currentTimeMillis() % 10000}"
            val (identity, phrase) = authRepository.createIdentity(
                nickname = nick,
                language = SeedLanguage.EN,
                handle = h
            )
            _state.update {
                it.copy(
                    generatedIdentity = identity,
                    generatedSeedPhrase = phrase,
                    isPreparingKeys = false
                )
            }
        }.onFailure {
            _state.update { it.copy(isPreparingKeys = false) }
        }
    }

    fun setSeedBackupConfirmed(confirmed: Boolean) {
        _state.update { it.copy(seedBackupConfirmed = confirmed) }
    }

    fun markQuizPassed() {
        _state.update { it.copy(quizPassed = true) }
    }

    fun setAppLockPin(pin: String?) {
        _state.update { it.copy(appLockPin = pin?.takeIf { p -> p.length >= 4 }) }
    }

    fun skipAppLockPin() {
        _state.update { it.copy(appLockPin = null) }
    }

    /**
     * Запускает финальную церемонию Стелс-Орба (11.5с анимации) параллельно с сетевой регистрацией.
     */
    fun startOrbCeremonyAndRegister(
        context: Context,
        onActivated: () -> Unit
    ) {
        val cur = _state.value
        if (cur.orbStatus is OrbCeremonyStatus.Running) return

        orbJob?.cancel()
        _state.update {
            it.copy(
                orbProgress = 0.02f,
                orbStatus = OrbCeremonyStatus.Running
            )
        }

        val appCtx = context.applicationContext
        orbJob = scope.launch {
            var identity = _state.value.generatedIdentity
            var phrase = _state.value.generatedSeedPhrase
            val normalizedHandle = _state.value.normalizedHandle

            if (identity == null || phrase == null) {
                val nick = normalizedHandle ?: "Anon_${System.currentTimeMillis() % 10000}"
                val created = authRepository.createIdentity(nick, SeedLanguage.EN, normalizedHandle)
                identity = created.first
                phrase = created.second
                _state.update { it.copy(generatedIdentity = identity, generatedSeedPhrase = phrase) }
            } else if (identity.handle != normalizedHandle) {
                identity = identity.copy(
                    handle = normalizedHandle,
                    nickname = normalizedHandle ?: identity.nickname
                )
                _state.update { it.copy(generatedIdentity = identity) }
            }

            // Запускаем реальную сетевую регистрацию параллельно с 11.5-секундной визуальной церемонией
            var remoteResult: Result<UserIdentity>? = null
            val netJob = launch {
                val pw = _state.value.recoveryPassword
                    .takeIf { !_state.value.recoveryPasswordSkipped && it.length >= 6 }
                remoteResult = authRepository.registerAccount(
                    identity = identity!!,
                    seedPhrase = phrase!!,
                    handle = normalizedHandle,
                    recoveryPassword = pw
                )
            }

            // 11.5 секунд плавного прогресса 2% -> 92%, далее ожидание завершения сети
            val totalAnimSteps = 115
            for (step in 1..totalAnimSteps) {
                delay(100L)
                val targetP = 0.02f + (step.toFloat() / totalAnimSteps) * 0.90f
                _state.update { it.copy(orbProgress = targetP) }
            }

            netJob.join()
            val finalRes = remoteResult ?: Result.failure(IllegalStateException("unknown"))

            finalRes.fold(
                onSuccess = { registeredId ->
                    // Доводим прогресс плавно до 100%
                    for (p in 93..100) {
                        _state.update { it.copy(orbProgress = p / 100f) }
                        delay(40L)
                    }
                    finalizeSessionLocally(appCtx, registeredId, phrase!!)
                    _state.update { it.copy(orbStatus = OrbCeremonyStatus.Completed, orbProgress = 1f) }
                    onActivated()
                },
                onFailure = { err ->
                    if (err is OfflineRegistrationException) {
                        _state.update {
                            it.copy(
                                orbProgress = 0.94f,
                                orbStatus = OrbCeremonyStatus.OfflineSheet(
                                    identity = err.identity,
                                    normalizedHandle = err.normalizedHandle,
                                    liteAuthTokenHex = err.liteAuthTokenHex
                                )
                            )
                        }
                    } else {
                        _state.update {
                            it.copy(
                                orbProgress = 0.94f,
                                orbStatus = OrbCeremonyStatus.ServerRejected(
                                    err.message ?: "registration_failed"
                                )
                            )
                        }
                    }
                }
            )
        }
    }

    fun continueLocallyAfterOffline(
        context: Context,
        onActivated: () -> Unit
    ) {
        val sheet = _state.value.orbStatus as? OrbCeremonyStatus.OfflineSheet ?: return
        val phrase = _state.value.generatedSeedPhrase ?: return
        val appCtx = context.applicationContext

        scope.launch {
            PendingRegistrationSyncManager.markPending(
                context = appCtx,
                handle = sheet.normalizedHandle,
                liteAuthTokenHex = sheet.liteAuthTokenHex,
                publicId = sheet.identity.publicId,
                displayName = sheet.identity.nickname
            )
            _state.update { it.copy(orbProgress = 1f, orbStatus = OrbCeremonyStatus.Completed) }
            finalizeSessionLocally(appCtx, sheet.identity, phrase)
            onActivated()
        }
    }

    fun dismissOrbSheetToEdit() {
        orbJob?.cancel()
        _state.update { it.copy(orbStatus = OrbCeremonyStatus.Idle, orbProgress = 0f) }
    }

    private suspend fun finalizeSessionLocally(
        appContext: Context,
        identity: UserIdentity,
        phrase: SeedPhrase
    ) {
        val pinEnabled = PasscodeStore.isPasscodeEnabled(appContext)
        val finalIdentity = identity.copy(isPinSet = pinEnabled)
        authRepository.saveIdentityToKeystore(finalIdentity, phrase, null)
        reset()
    }
}
