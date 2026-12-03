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
    val customEndpointLabel: String
    val customApiKeyLabel: String
    val saveEndpointButton: String
    val savedToast: String
    val previewsTitle: String
    val previewSeedButton: String
    val previewOrbButton: String
    val testCommandsTitle: String
    val testCommandsDesc: String
}

object DevModeStringsRu : DevModeStrings {
    override val menuTitle = "Dev Mode (временный)"
    override val menuSubtitle = "AI-чат, медиатесты и предпросмотр экранов"
    override val screenTitle = "Режим разработчика"
    override val toggleTitle = "Включить Dev Mode"
    override val toggleDesc = "Добавляет живой AI-чат (AnonGram AI) в список чатов вместо моковых контактов и открывает инструменты тестирования."
    override val aiModelsTitle = "Модель AI-чата (iishko / Ollama)"
    override val aiRefreshModels = "Обновить список"
    override val customEndpointLabel = "Свой OpenAI URL (необязательно)"
    override val customApiKeyLabel = "API-ключ (только локально, не в APK)"
    override val saveEndpointButton = "Сохранить маршрут"
    override val savedToast = "Настройки Dev Mode сохранены"
    override val previewsTitle = "Предпросмотр экранов регистрации"
    override val previewSeedButton = "Экран сид-фразы (24 слова)"
    override val previewOrbButton = "Анимация создания Орба"
    override val testCommandsTitle = "Команды медиатестов в AI-чате"
    override val testCommandsDesc = "Напишите боту: «скинь 10 фото», «скинь 100 фото», «скинь видео», «скинь кружок», «скинь голосовое» или «скинь гео»."
}

object DevModeStringsEn : DevModeStrings {
    override val menuTitle = "Dev Mode (temporary)"
    override val menuSubtitle = "Live AI chat, media generator & UI previews"
    override val screenTitle = "Developer Mode"
    override val toggleTitle = "Enable Dev Mode"
    override val toggleDesc = "Replaces static mocks with a live AI chat (AnonGram AI) and unlocks UI & media stress-test tools."
    override val aiModelsTitle = "AI Chat Model (iishko / Ollama)"
    override val aiRefreshModels = "Refresh models"
    override val customEndpointLabel = "Custom OpenAI URL (optional)"
    override val customApiKeyLabel = "API Key (local only, never in APK)"
    override val saveEndpointButton = "Save endpoint"
    override val savedToast = "Dev Mode settings saved"
    override val previewsTitle = "Registration Screen Previews"
    override val previewSeedButton = "Seed Phrase Screen (24 words)"
    override val previewOrbButton = "Orb Creation Animation"
    override val testCommandsTitle = "Media Test Commands in AI Chat"
    override val testCommandsDesc = "Send in chat: \"send 10 photos\", \"send 100 photos\", \"send video\", \"send circle\", \"send voice\" or \"send geo\"."
}

object DevModeI18n {
    val current: DevModeStrings
        @Composable
        get() {
            val lang by LanguageSettingsStore.language.collectAsState()
            return if (lang == AppLanguage.RU) DevModeStringsRu else DevModeStringsEn
        }
}
