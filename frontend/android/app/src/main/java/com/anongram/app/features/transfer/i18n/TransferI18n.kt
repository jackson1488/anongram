package com.anongram.app.features.transfer.i18n

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.anongram.app.core.i18n.AppLanguage
import com.anongram.app.core.i18n.LanguageSettingsStore

interface TransferStrings {
    val bannerReceivingTitle: String
    val bannerSendingTitle: String
    val bannerProgressTemplate: String
    val chatSyncingSubtitle: String
    val foregroundServiceChannelName: String
    val foregroundServiceTitle: String
    val foregroundServiceConnected: String
    val foregroundServiceSyncing: String
    val foregroundServiceOffline: String
    val foregroundServiceStopAction: String
}

object TransferStringsRu : TransferStrings {
    override val bannerReceivingTitle = "Расшифровка и перенос чатов по E2EE-туннелю"
    override val bannerSendingTitle = "Передача чатов на новое устройство по E2EE"
    override val bannerProgressTemplate = "Обработано блоков: %d из %d"
    override val chatSyncingSubtitle = "расшифровывается история…"
    override val foregroundServiceChannelName = "Фоновая синхронизация чатов"
    override val foregroundServiceTitle = "AnonGram — защищённая синхронизация"
    override val foregroundServiceConnected = "E2EE-канал активен"
    override val foregroundServiceSyncing = "Синхронизация сообщений…"
    override val foregroundServiceOffline = "Ожидание сети…"
    override val foregroundServiceStopAction = "Отключить фон"
}

object TransferStringsEn : TransferStrings {
    override val bannerReceivingTitle = "Decrypting and syncing chats via E2EE tunnel"
    override val bannerSendingTitle = "Streaming chats to linked device via E2EE"
    override val bannerProgressTemplate = "Processed chunks: %d of %d"
    override val chatSyncingSubtitle = "decrypting history…"
    override val foregroundServiceChannelName = "Background chat sync"
    override val foregroundServiceTitle = "AnonGram — encrypted sync"
    override val foregroundServiceConnected = "E2EE channel active"
    override val foregroundServiceSyncing = "Syncing messages…"
    override val foregroundServiceOffline = "Waiting for network…"
    override val foregroundServiceStopAction = "Stop background"
}

object TransferI18n {
    val current: TransferStrings
        @Composable
        get() {
            val lang by LanguageSettingsStore.language.collectAsState()
            return if (lang == AppLanguage.RU) TransferStringsRu else TransferStringsEn
        }
}
