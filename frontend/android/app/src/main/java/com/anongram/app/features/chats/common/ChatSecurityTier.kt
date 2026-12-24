package com.anongram.app.features.chats.common

/** Уровень криптозащиты сессии. Чисто доменная модель — без UI-зависимостей. */
enum class ChatSecurityTier(private val algorithm: String? = null) {
    STANDARD("X25519 · ChaCha20-Poly1305"),
    POST_QUANTUM,
    OTP_PAD("OTP · Physical Pad");

    val label: String
        get() = algorithm ?: com.anongram.app.features.chats.direct.p2p.i18n.DirectP2pI18n.strings.hybridEncryption
}
