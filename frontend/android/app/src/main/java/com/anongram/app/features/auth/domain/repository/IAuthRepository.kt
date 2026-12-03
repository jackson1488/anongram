package com.anongram.app.features.auth.domain.repository

import com.anongram.app.features.auth.domain.model.AuthState
import com.anongram.app.features.auth.domain.model.SeedLanguage
import com.anongram.app.features.auth.domain.model.SeedPhrase
import com.anongram.app.features.auth.domain.model.UserIdentity
import kotlinx.coroutines.flow.StateFlow

/**
 * Результат проверки доступности уникального никнейма на сервере.
 */
data class HandleAvailability(
    val normalized: String,
    val available: Boolean,
    val offlineFallback: Boolean = false
)

/**
 * Результат облегчённого восстановления аккаунта по связке (Public Key + Пароль).
 * Восстанавливает только базовый профиль без истории чатов и медиафайлов.
 */
data class LiteRecoveryResult(
    val identity: UserIdentity,
    val displayName: String? = null,
    val bio: String? = null,
    val handle: String? = null,
    val isLiteEmptyProfile: Boolean = true
)

/**
 * Пакет учётных данных нового привязанного устройства, полученный по защищённому QR-каналу.
 */
data class LinkedDeviceBundle(
    val publicId: String,
    val masterVkHex: String,
    val pqMasterVkHex: String? = null,
    val mldsaVkBase64: String? = null,
    val handle: String? = null,
    val nickname: String,
    val deviceIdHex: String,
    val deviceSeedHex: String,
    val avatarUri: String? = null
)

/**
 * Основной интерфейс репозитория аутентификации и управления децентрализованной идентичностью.
 */
interface IAuthRepository {

    val authState: StateFlow<AuthState>

    suspend fun checkExistingSession(): AuthState

    suspend fun checkHandleAvailability(rawHandle: String): Result<HandleAvailability>

    suspend fun createIdentity(
        nickname: String,
        language: SeedLanguage = SeedLanguage.EN,
        handle: String? = null
    ): Pair<UserIdentity, SeedPhrase>

    suspend fun registerAccount(
        identity: UserIdentity,
        seedPhrase: SeedPhrase,
        handle: String? = null,
        recoveryPassword: String? = null
    ): Result<UserIdentity>

    suspend fun restoreIdentity(seedPhrase: SeedPhrase): Result<UserIdentity>

    suspend fun recoverLite(publicKeyOrId: String, password: String): Result<LiteRecoveryResult>

    suspend fun loginWithLinkedBundle(bundle: LinkedDeviceBundle): Result<UserIdentity>

    suspend fun saveIdentityToKeystore(
        identity: UserIdentity,
        seedPhrase: SeedPhrase,
        pin: String? = null
    )

    suspend fun publishPassportToServer(identity: UserIdentity): Result<Unit>

    suspend fun logout(): Result<Unit>

    suspend fun burnAccountForever(): Result<Unit>
}
