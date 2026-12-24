package com.anongram.app.features.chats.direct.p2p.i18n

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.anongram.app.core.i18n.AppLanguage
import com.anongram.app.core.i18n.LanguageSettingsStore

data class DirectP2pStrings(
    val hybridEncryption: String,
    val badgeP2p: String,
    val subtitleWaiting: String,
    val subtitleListening: (String) -> String,
    val subtitleConnected: (String) -> String,
    val emptyTitle: String,
    val emptySubtitle: String,
    val inputPlaceholder: String,
    val showMyQr: String,
    val scanPeerQr: String,
    val clearHistory: String,
    val qrSheetTitle: String,
    val qrSheetHint: String,
    val connectedToast: String,
    val connectFailedToast: String,
    val close: String,
    val back: String,
    val menuStartP2p: String
)

private val DirectP2pStringsRu = DirectP2pStrings(
    hybridEncryption = "X25519 · ML-KEM-1024",
    badgeP2p = "P2P",
    subtitleWaiting = "Ожидание прямого P2P…",
    subtitleListening = { ep -> "Без сервера • ждёт на $ep" },
    subtitleConnected = { ep -> "P2P напрямую • $ep" },
    emptyTitle = "Прямой P2P-канал без сервера",
    emptySubtitle = "Сообщения идут напрямую между телефонами по E2EE и хранятся в отдельной таблице БД, не смешиваясь с основным чатом. Отсканируйте QR-код собеседника или покажите свой.",
    inputPlaceholder = "Сообщение по P2P…",
    showMyQr = "Мой P2P QR",
    scanPeerQr = "Сканировать QR",
    clearHistory = "Очистить P2P",
    qrSheetTitle = "Прямое подключение P2P",
    qrSheetHint = "Собеседник сканирует этот QR-код (камерой или из галереи) для прямого E2EE-соединения в локальной сети без сервера.",
    connectedToast = "Прямое P2P-соединение установлено",
    connectFailedToast = "Не удалось подключиться к P2P-узлу",
    close = "Закрыть",
    back = "Назад",
    menuStartP2p = "Начать Peer-to-Peer"
)

private val DirectP2pStringsEn = DirectP2pStrings(
    hybridEncryption = "X25519 · ML-KEM-1024",
    badgeP2p = "P2P",
    subtitleWaiting = "Waiting for direct P2P…",
    subtitleListening = { ep -> "Serverless • listening on $ep" },
    subtitleConnected = { ep -> "Direct P2P • $ep" },
    emptyTitle = "Serverless Direct P2P channel",
    emptySubtitle = "Messages travel directly device-to-device over E2EE and stay in an isolated DB table separate from your main chat. Scan your peer's QR or show yours.",
    inputPlaceholder = "P2P message…",
    showMyQr = "My P2P QR",
    scanPeerQr = "Scan QR",
    clearHistory = "Clear P2P",
    qrSheetTitle = "Direct P2P connection",
    qrSheetHint = "Have your peer scan this QR (camera or gallery) to establish a direct serverless E2EE LAN link.",
    connectedToast = "Direct P2P link established",
    connectFailedToast = "Could not connect to P2P peer",
    close = "Close",
    back = "Back",
    menuStartP2p = "Start Peer-to-Peer"
)

object DirectP2pI18n {
    val strings: DirectP2pStrings
        get() = if (LanguageSettingsStore.language.value == AppLanguage.EN) DirectP2pStringsEn else DirectP2pStringsRu

    val current: DirectP2pStrings
        @Composable
        get() {
            val lang by LanguageSettingsStore.language.collectAsState()
            return if (lang == AppLanguage.EN) DirectP2pStringsEn else DirectP2pStringsRu
        }
}
