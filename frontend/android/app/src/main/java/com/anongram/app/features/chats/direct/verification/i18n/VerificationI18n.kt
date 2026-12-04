package com.anongram.app.features.chats.direct.verification.i18n

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.anongram.app.core.i18n.AppLanguage
import com.anongram.app.core.i18n.LanguageSettingsStore

data class VerificationStrings(
    val title: String,
    val subtitleYouAndPeer: (String) -> String,
    val back: String,
    val share: String,
    val statusVerifying: String,
    val statusVerifiedTitle: String,
    val statusVerifiedTodayAt: (String) -> String,
    val statusPendingTitle: String,
    val statusPendingSubtitle: String,
    val statusFailedTitle: String,
    val statusFailedSubtitle: String,
    val statusKeyChangedTitle: String,
    val statusKeyChangedSubtitle: String,
    val retryButton: String,
    val otherWaysHeader: String,
    val scanQrAction: String,
    val showMyQrAction: String,
    val compare60Action: String,
    val learnMoreAction: String,
    val sheet60Title: String,
    val showMyQr: String,
    val show60Digits: String,
    val copyCode: String,
    val copiedToast: String,
    val qrMatchToast: String,
    val qrMismatchToast: String,
    val shareErrorToast: String,
    val learnMoreTitle: String,
    val learnMoreBody: String,
    val close: String,
    val menuVerifyEncryption: String
)

private val VerificationStringsRu = VerificationStrings(
    title = "Проверка шифрования",
    subtitleYouAndPeer = { peer -> "Вы, $peer" },
    back = "Назад",
    share = "Поделиться",
    statusVerifying = "Подтверждение...",
    statusVerifiedTitle = "Сквозное шифрование автоматически проверено.",
    statusVerifiedTodayAt = { time -> "Сегодня в $time" },
    statusPendingTitle = "Проверка не завершена",
    statusPendingSubtitle = "Идёт проверка сквозного шифрования.",
    statusFailedTitle = "Не удалось проверить",
    statusFailedSubtitle = "Сервер недоступен или нет сети. Вы можете повторить попытку или сверить ключ по QR.",
    statusKeyChangedTitle = "Ключ собеседника изменился",
    statusKeyChangedSubtitle = "Рекомендуем вручную сверить QR-код или 60-значное число перед отправкой важных данных.",
    retryButton = "Повторить проверку",
    otherWaysHeader = "Другие способы проверки шифрования",
    scanQrAction = "Сканировать QR-код",
    showMyQrAction = "Показать мой QR-код",
    compare60Action = "Сравнить 60-значное число",
    learnMoreAction = "Подробнее о том, как это работает",
    sheet60Title = "Сравните этот 60-значный код с кодом на их устройстве",
    showMyQr = "Показать QR-код",
    show60Digits = "Показать 60 цифр",
    copyCode = "Скопировать код",
    copiedToast = "Код безопасности скопирован",
    qrMatchToast = "Сквозное шифрование подтверждено по QR!",
    qrMismatchToast = "Код не совпадает! Проверьте собеседника.",
    shareErrorToast = "Не удалось подготовить QR-код",
    learnMoreTitle = "Как работает проверка шифрования",
    learnMoreBody = "Сообщения и медиа в Direct-чатах AnonGram шифруются сквозным шифрованием (X25519 + AES-256-GCM / XChaCha20-Poly1305). Сервер пересылает только зашифрованные конверты и предоставляет криптографическую квитанцию публичного ключа. Для 100% гарантии отсутствия подмены (MITM) вы можете в любой момент отсканировать QR-код собеседника (камерой или из галереи) или сравнить 60-значный код безопасности.",
    close = "Понятно",
    menuVerifyEncryption = "Проверка шифрования"
)

private val VerificationStringsEn = VerificationStrings(
    title = "Verify encryption",
    subtitleYouAndPeer = { peer -> "You, $peer" },
    back = "Back",
    share = "Share",
    statusVerifying = "Verifying...",
    statusVerifiedTitle = "End-to-end encryption is automatically verified.",
    statusVerifiedTodayAt = { time -> "Today at $time" },
    statusPendingTitle = "Verification pending",
    statusPendingSubtitle = "Checking end-to-end encryption.",
    statusFailedTitle = "Could not verify",
    statusFailedSubtitle = "Server is unreachable or offline. Retry or verify manually via QR code.",
    statusKeyChangedTitle = "Peer security key changed",
    statusKeyChangedSubtitle = "We recommend verifying the QR code or 60-digit safety number before sharing sensitive info.",
    retryButton = "Retry verification",
    otherWaysHeader = "Other ways to verify encryption",
    scanQrAction = "Scan QR code",
    showMyQrAction = "Show my QR code",
    compare60Action = "Compare 60-digit number",
    learnMoreAction = "Learn more about how this works",
    sheet60Title = "Compare this 60-digit number with the one on their device",
    showMyQr = "Show QR code",
    show60Digits = "Show 60 digits",
    copyCode = "Copy number",
    copiedToast = "Safety number copied",
    qrMatchToast = "End-to-end encryption verified via QR!",
    qrMismatchToast = "Code mismatch! Please verify your peer.",
    shareErrorToast = "Failed to prepare QR code",
    learnMoreTitle = "How encryption verification works",
    learnMoreBody = "Direct chats in AnonGram are end-to-end encrypted (X25519 + AES-256-GCM / XChaCha20-Poly1305). The relay server only forwards encrypted envelopes and publishes a cryptographic key proof. For 100% MITM protection, you can scan your peer's QR code (camera or gallery) or compare the 60-digit safety number at any time.",
    close = "Got it",
    menuVerifyEncryption = "Verify encryption"
)

object VerificationI18n {
    val current: VerificationStrings
        @Composable
        get() {
            val lang by LanguageSettingsStore.language.collectAsState()
            return if (lang == AppLanguage.EN) VerificationStringsEn else VerificationStringsRu
        }
}
