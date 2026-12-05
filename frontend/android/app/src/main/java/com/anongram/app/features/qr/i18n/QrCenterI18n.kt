package com.anongram.app.features.qr.i18n

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.anongram.app.core.i18n.AppLanguage
import com.anongram.app.core.i18n.LanguageSettingsStore

interface QrCenterStrings {
    val checkingQr: String
    val scanQrButton: String
    val myQrButton: String
    val openContactsButton: String
    val shareQrButton: String
    val mitmVerifiedBadge: String
    val mitmVerifiedOfflineBadge: String
    val mitmMismatchWarning: String
    val mitmOfflineUnverified: String
    val fingerprintLabel: String
    val publicIdLabel: String
    val bioLabel: String
    val birthdayLabel: String
    val noBioPlaceholder: String
    val addToContactsButton: String
    val inContactsBadge: String
    val writeMessageButton: String
    val deviceConfirmTitle: String
    val deviceConfirmSubtitle: String
    val deviceLocationTitle: String
    val deviceLocationPrivacyNote: String
    val transferChatsTitle: String
    val transferChatsSubtitle: String
    val acceptSecretChatsTitle: String
    val acceptCallsTitle: String
    val confirmLoginButton: String
    val rejectLoginButton: String
    val linkingProgress: String
    val linkSuccessToast: String
    val linkRejectedToast: String
    val qrPinPromptTitle: String
    val securityRequireQrPinTitle: String
    val securityRequireQrPinDesc: String
    val contactsSearchPlaceholder: String
    val contactsServerSection: String
    val contactsLocalSection: String
    val contactsNoResults: String
    val contactsShowMyQrButton: String
    fun qrAntiAbuseCountdown(secondsLeft: Int): String
}

object QrCenterStringsRu : QrCenterStrings {
    override val checkingQr = "Проверка подлинности ключа…"
    override val scanQrButton = "Сканировать QR"
    override val myQrButton = "Мой QR"
    override val openContactsButton = "Контакты"
    override val shareQrButton = "Поделиться"
    override val mitmVerifiedBadge = "Ключ проверен • Защита от MITM"
    override val mitmVerifiedOfflineBadge = "Подлинность проверена оффлайн (Ed25519)"
    override val mitmMismatchWarning = "Внимание: отпечаток ключа не совпадает!"
    override val mitmOfflineUnverified = "Не удалось сверить ключ с сервером (оффлайн)"
    override val fingerprintLabel = "Отпечаток сеанса (Anti-MITM)"
    override val publicIdLabel = "Public ID"
    override val bioLabel = "О себе"
    override val birthdayLabel = "Дата рождения"
    override val noBioPlaceholder = "Пользователь AnonGram • Пост-квантовое шифрование"
    override val addToContactsButton = "Добавить в контакты"
    override val inContactsBadge = "В контактах"
    override val writeMessageButton = "Написать"
    override val deviceConfirmTitle = "Подтверждение входа"
    override val deviceConfirmSubtitle = "Новое устройство запрашивает доступ к вашему аккаунту"
    override val deviceLocationTitle = "Локальная привязка региона"
    override val deviceLocationPrivacyNote = "Хранится только на обоих ваших устройствах — сервер не знает"
    override val transferChatsTitle = "Перенести чаты и переписки"
    override val transferChatsSubtitle = "Зашифрованный E2EE-архив истории переписок (ML-KEM-1024)"
    override val acceptSecretChatsTitle = "Принимать секретные чаты"
    override val acceptCallsTitle = "Принимать звонки"
    override val confirmLoginButton = "Подтвердить вход"
    override val rejectLoginButton = "Отклонить"
    override val linkingProgress = "Шифрование и передача сессии…"
    override val linkSuccessToast = "Устройство успешно привязано"
    override val linkRejectedToast = "Сеанс отклонён и данные удалены локально"
    override val qrPinPromptTitle = "Введите код-пароль для подтверждения входа"
    override val securityRequireQrPinTitle = "Код-пароль для входа по QR"
    override val securityRequireQrPinDesc = "Запрашивать код-пароль или отпечаток перед привязкой нового устройства по QR-коду."
    override val contactsSearchPlaceholder = "Поиск контактов, @handle или Public ID…"
    override val contactsServerSection = "Найдено на сервере"
    override val contactsLocalSection = "Мои контакты"
    override val contactsNoResults = "Контакты не найдены"
    override val contactsShowMyQrButton = "Показать мой QR"
    override fun qrAntiAbuseCountdown(secondsLeft: Int): String =
        "Анти-абуз QR • обновление через ${secondsLeft}с"
}

object QrCenterStringsEn : QrCenterStrings {
    override val checkingQr = "Verifying key authenticity…"
    override val scanQrButton = "Scan QR"
    override val myQrButton = "My QR"
    override val openContactsButton = "Contacts"
    override val shareQrButton = "Share"
    override val mitmVerifiedBadge = "Key Verified • Anti-MITM Protected"
    override val mitmVerifiedOfflineBadge = "Authenticity verified offline (Ed25519)"
    override val mitmMismatchWarning = "Warning: key fingerprint mismatch!"
    override val mitmOfflineUnverified = "Could not verify key with server (offline)"
    override val fingerprintLabel = "Session Fingerprint (Anti-MITM)"
    override val publicIdLabel = "Public ID"
    override val bioLabel = "Bio / Info"
    override val birthdayLabel = "Date of birth"
    override val noBioPlaceholder = "AnonGram User • Post-Quantum E2EE"
    override val addToContactsButton = "Add to Contacts"
    override val inContactsBadge = "In Contacts"
    override val writeMessageButton = "Message"
    override val deviceConfirmTitle = "Confirm Device Login"
    override val deviceConfirmSubtitle = "A new device is requesting access to your account"
    override val deviceLocationTitle = "Local Region Context"
    override val deviceLocationPrivacyNote = "Stored strictly on both devices — relay server never learns it"
    override val transferChatsTitle = "Transfer chats and messages"
    override val transferChatsSubtitle = "ML-KEM-1024 E2EE encrypted history archive"
    override val acceptSecretChatsTitle = "Accept secret chats"
    override val acceptCallsTitle = "Accept calls"
    override val confirmLoginButton = "Approve Login"
    override val rejectLoginButton = "Decline"
    override val linkingProgress = "Encrypting & transferring session…"
    override val linkSuccessToast = "Device linked successfully"
    override val linkRejectedToast = "Session declined & wiped locally"
    override val qrPinPromptTitle = "Enter passcode to approve device login"
    override val securityRequireQrPinTitle = "Passcode for QR Device Login"
    override val securityRequireQrPinDesc = "Require app passcode before approving a new device via QR scan."
    override val contactsSearchPlaceholder = "Search contacts, @handle or Public ID…"
    override val contactsServerSection = "Found on server"
    override val contactsLocalSection = "My contacts"
    override val contactsNoResults = "No contacts found"
    override val contactsShowMyQrButton = "Show my QR"
    override fun qrAntiAbuseCountdown(secondsLeft: Int): String =
        "Anti-abuse QR • refreshes in ${secondsLeft}s"
}

object QrCenterI18n {
    val current: QrCenterStrings
        @Composable
        get() {
            val lang by LanguageSettingsStore.language.collectAsState()
            return forLanguage(lang)
        }

    fun forLanguage(lang: AppLanguage): QrCenterStrings =
        if (lang == AppLanguage.RU) QrCenterStringsRu else QrCenterStringsEn
}
