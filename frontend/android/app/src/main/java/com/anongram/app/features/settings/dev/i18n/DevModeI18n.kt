package com.anongram.app.features.settings.dev.i18n

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.anongram.app.core.i18n.AppLanguage
import com.anongram.app.core.i18n.LanguageSettingsStore

interface DevModeStrings {
    val menuTitle: String
    val menuSubtitle: String
    val screenTitle: String
    val toggleTitle: String
    val toggleDesc: String
    val aiModelsTitle: String
    val aiRefreshModels: String
    val botAliceLabel: String
    val botBobLabel: String
    val botGroupLabel: String
    val streamingToggleTitle: String
    val streamingToggleDesc: String
    val randomMediaToggleTitle: String
    val randomMediaToggleDesc: String
    val multiVoiceTtsTitle: String
    val multiVoiceTtsDesc: String
    val customEndpointLabel: String
    val customApiKeyLabel: String
    val saveEndpointButton: String
    val savedToast: String
    val aiActionsTitle: String
    val seedPackButton: String
    val seedPackDoneToast: String
    val aliceBobDialogButton: String
    val aliceBobDialogDoneToast: String
    val previewsTitle: String
    val previewSeedButton: String
    val previewOrbButton: String
    val testCommandsTitle: String
    val testCommandsDesc: String
    val devNetworkTitle: String
    val devNetworkToggleTitle: String
    val devNetworkToggleDesc: String
    val devRemovePasscodeButton: String
    val devPasscodeRemovedToast: String
    val devRestorePasscodePromptButton: String
}

object DevModeStringsRu : DevModeStrings {
    override val menuTitle = "Dev Mode (временный)"
    override val menuSubtitle = "AI-боты, TTS-голоса, потоковый SSE и медиатесты"
    override val screenTitle = "Режим разработчика"
    override val toggleTitle = "Включить Dev Mode"
    override val toggleDesc = "Добавляет три живых AI-чата (Алиса, Боб и совместную группу) с сохранением в шифрованную БД для тестов UX и E2EE-переноса."
    override val aiModelsTitle = "Модели ботов (iishko / Ollama)"
    override val aiRefreshModels = "Обновить"
    override val botAliceLabel = "Алиса"
    override val botBobLabel = "Боб"
    override val botGroupLabel = "Группа"
    override val streamingToggleTitle = "Потоковый вывод (SSE)"
    override val streamingToggleDesc = "Печатать текст ИИ токен за токеном в реальном времени."
    override val randomMediaToggleTitle = "Спонтанные случайные медиа"
    override val randomMediaToggleDesc = "Боты иногда присылают фото, видео, кружки, голос и гео сами."
    override val multiVoiceTtsTitle = "Разные голоса (TTS) Алисы и Боба"
    override val multiVoiceTtsDesc = "Синтез реальной речи разным тембром и сохранение в зашифрованное хранилище."
    override val customEndpointLabel = "Свой OpenAI URL (необязательно)"
    override val customApiKeyLabel = "API-ключ (только локально, не в APK)"
    override val saveEndpointButton = "Сохранить маршрут"
    override val savedToast = "Настройки Dev Mode сохранены"
    override val aiActionsTitle = "Инструменты AI и тестов переноса"
    override val seedPackButton = "Наполнить Dev-чаты тестовыми медиа"
    override val seedPackDoneToast = "Тестовые фото, кружки, видео, гео и голос сохранены в БД"
    override val aliceBobDialogButton = "Запустить диалог Алисы и Боба в группе"
    override val aliceBobDialogDoneToast = "Алиса и Боб обменялись репликами в группе"
    override val previewsTitle = "Предпросмотр экранов регистрации"
    override val previewSeedButton = "Экран сид-фразы (24 слова)"
    override val previewOrbButton = "Анимация создания Орба"
    override val testCommandsTitle = "Команды медиатестов в AI-чатах"
    override val testCommandsDesc = "Напишите Алисе, Бобу или в группу: «скинь 10 фото», «скинь 100 фото», «скинь видео», «скинь кружок», «скинь голосовое», «ответь голосом» или «скинь гео»."
    override val devNetworkTitle = "Временные инструменты разработки"
    override val devNetworkToggleTitle = "Доступ к интернету и серверу"
    override val devNetworkToggleDesc = "Базово включён. Выключите для имитации 100% оффлайна без отключения Wi-Fi и ADB."
    override val devRemovePasscodeButton = "Убрать код-пароль и блокировку (Dev)"
    override val devPasscodeRemovedToast = "Код-пароль снят и база перешифрована для быстрой разработки"
    override val devRestorePasscodePromptButton = "Сбросить скрытие подсказки пароля"
}

object DevModeStringsEn : DevModeStrings {
    override val menuTitle = "Dev Mode (temporary)"
    override val menuSubtitle = "AI bots, TTS voices, SSE streaming & media tests"
    override val screenTitle = "Developer Mode"
    override val toggleTitle = "Enable Dev Mode"
    override val toggleDesc = "Adds three persistent AI chats (Alice, Bob, and Alice+Bob group) backed by the encrypted DB for UI & E2EE transfer testing."
    override val aiModelsTitle = "Bot AI Models (iishko / Ollama)"
    override val aiRefreshModels = "Refresh"
    override val botAliceLabel = "Alice"
    override val botBobLabel = "Bob"
    override val botGroupLabel = "Group"
    override val streamingToggleTitle = "Token Streaming (SSE)"
    override val streamingToggleDesc = "Stream AI responses token-by-token inside chat bubbles."
    override val randomMediaToggleTitle = "Spontaneous Random Media"
    override val randomMediaToggleDesc = "Allow bots to attach photos, circles, voice notes, or geo naturally."
    override val multiVoiceTtsTitle = "Distinct TTS Voices (Alice vs Bob)"
    override val multiVoiceTtsDesc = "Synthesize spoken audio with distinct pitch/voice per bot into the vault."
    override val customEndpointLabel = "Custom OpenAI URL (optional)"
    override val customApiKeyLabel = "API Key (local only, never in APK)"
    override val saveEndpointButton = "Save endpoint"
    override val savedToast = "Dev Mode settings saved"
    override val aiActionsTitle = "AI & Transfer Stress-Test Tools"
    override val seedPackButton = "Populate Dev chats with test media"
    override val seedPackDoneToast = "Sample photos, video, circle, geo & voices vaulted in DB"
    override val aliceBobDialogButton = "Trigger Alice ↔ Bob group dialogue"
    override val aliceBobDialogDoneToast = "Alice and Bob replied in the group chat"
    override val previewsTitle = "Registration Screen Previews"
    override val previewSeedButton = "Seed Phrase Screen (24 words)"
    override val previewOrbButton = "Orb Creation Animation"
    override val testCommandsTitle = "Media Test Commands in AI Chats"
    override val testCommandsDesc = "Send to Alice, Bob, or Group: \"send 10 photos\", \"send 100 photos\", \"send video\", \"send circle\", \"send voice\", \"speak\", or \"send geo\"."
    override val devNetworkTitle = "Temporary Dev Testing Tools"
    override val devNetworkToggleTitle = "Internet & Server Access"
    override val devNetworkToggleDesc = "ON by default. Turn off to simulate 100% offline mode without disabling Wi-Fi or ADB."
    override val devRemovePasscodeButton = "Remove Passcode Lock (Dev)"
    override val devPasscodeRemovedToast = "Passcode cleared and DB unlocked for fast development"
    override val devRestorePasscodePromptButton = "Restore passcode prompt"
}

object DevModeI18n {
    val current: DevModeStrings
        @Composable
        get() {
            val lang by LanguageSettingsStore.language.collectAsState()
            return if (lang == AppLanguage.RU) DevModeStringsRu else DevModeStringsEn
        }
}
