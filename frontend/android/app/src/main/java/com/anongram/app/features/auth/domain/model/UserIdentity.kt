package com.anongram.app.features.auth.domain.model

/**
 * Роль устройства в мультидевайсной архитектуре AnonGram.
 */
enum class DeviceRole {
    MASTER,
    LINKED
}

/**
 * Неизменяемая доменная модель децентрализованной идентичности пользователя в AnonGram.
 *
 * В архитектуре Zero-Knowledge у пользователя нет номера телефона или email.
 * Идентичность формируется локально на основе 24-словной криптографической мнемоники BIP-39
 * (или привязывается как [DeviceRole.LINKED] через защищённый QR-перенос).
 */
data class UserIdentity(
    val publicId: String,
    val nickname: String,
    val avatarUri: String? = null,
    val masterVkHex: String,
    val pqMasterVkHex: String? = null,
    val isBiometricsEnabled: Boolean = false,
    val isPinSet: Boolean = false,
    val handle: String? = null,
    val deviceRole: DeviceRole = DeviceRole.MASTER,
    val deviceIdHex: String = "",
    val mldsaVkBase64: String? = null
)
