package com.anongram.app.features.settings.data_storage.i18n

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.anongram.app.core.i18n.AppLanguage
import com.anongram.app.core.i18n.LanguageSettingsStore

/**
 * Локализация раздела «Данные и память» (RU / EN).
 */
data class DataStorageStrings(
    val title: String,
    val mediaCacheLabel: String,
    val localDbLabel: String,
    val clearCacheAction: (String) -> String,
    val cacheClearedToast: String,
    val clearAllLocalDataAction: String,
    val confirmClearTitle: String,
    val confirmClearBody: String,
    val confirmClearButton: String,
    val cancelButton: String,
    val localDataClearedToast: String,
    val autoDownloadTitle: String,
    val autoDownloadSubtitle: String,
    val wifiTab: String,
    val cellularTab: String,
    val photosLabel: String,
    val videosLabel: String,
    val voiceCirclesLabel: String,
    val filesMusicLabel: String,
    val maxFileSizeLabel: String,
    val avatarsLabel: String,
    val avatarsSubtitle: String,
    val ephemeralNote: String,
    val mbUnit: String
)

object DataStorageI18n {
    private val ru = DataStorageStrings(
        title = "Данные и память",
        mediaCacheLabel = "Кэш медиа и файлов",
        localDbLabel = "Локальная база и настройки",
        clearCacheAction = { size -> "Очистить кэш ($size)" },
        cacheClearedToast = "Кэш медиафайлов очищен",
        clearAllLocalDataAction = "Очистить все локальные данные",
        confirmClearTitle = "Очистить все локальные данные?",
        confirmClearBody = "Локальные данные устройства (кэш, зашифрованная база, чаты, ключи и настройки) будут безвозвратно удалены. Ваш аккаунт останется на сервере — в него можно снова войти по seed-фразе из 24 слов или по Public Key + паролю.",
        confirmClearButton = "Очистить",
        cancelButton = "Отмена",
        localDataClearedToast = "Локальные данные очищены",
        autoDownloadTitle = "Автозагрузка медиа",
        autoDownloadSubtitle = "E2EE-медиа автоматически удаляются с сервера сразу после доставки получателю",
        wifiTab = "Через Wi-Fi",
        cellularTab = "Мобильная сеть",
        photosLabel = "Фотографии",
        videosLabel = "Видео",
        voiceCirclesLabel = "Голосовые и кружки",
        filesMusicLabel = "Файлы и музыка",
        maxFileSizeLabel = "Лимит размера автозагрузки",
        avatarsLabel = "Аватарки собеседников",
        avatarsSubtitle = "Загружать и обновлять фото профиля в реальном времени",
        ephemeralNote = "Если автозагрузка отключена или файл крупнее лимита, в чате появится кнопка ручного скачивания.",
        mbUnit = "МБ"
    )

    private val en = DataStorageStrings(
        title = "Data and Storage",
        mediaCacheLabel = "Media & file cache",
        localDbLabel = "Local database & settings",
        clearCacheAction = { size -> "Clear cache ($size)" },
        cacheClearedToast = "Media cache cleared",
        clearAllLocalDataAction = "Clear all local data",
        confirmClearTitle = "Clear all local data?",
        confirmClearBody = "Local data on this device (cache, encrypted database, chats, keys, and settings) will be permanently erased. Your account remains intact on the server and can be restored via your 24-word seed phrase or Public Key + Password.",
        confirmClearButton = "Clear",
        cancelButton = "Cancel",
        localDataClearedToast = "Local data cleared",
        autoDownloadTitle = "Media Auto-Download",
        autoDownloadSubtitle = "E2EE media blobs are erased from relay storage right after delivery",
        wifiTab = "When on Wi-Fi",
        cellularTab = "Mobile Data",
        photosLabel = "Photos",
        videosLabel = "Videos",
        voiceCirclesLabel = "Voice & video notes",
        filesMusicLabel = "Files & music",
        maxFileSizeLabel = "Max auto-download size",
        avatarsLabel = "Contact profile avatars",
        avatarsSubtitle = "Download and update peer avatars in real time",
        ephemeralNote = "When disabled or larger than the limit, media shows a tap-to-download button in chat.",
        mbUnit = "MB"
    )

    val current: DataStorageStrings
        @Composable
        get() {
            val lang by LanguageSettingsStore.language.collectAsState()
            return if (lang == AppLanguage.RU) ru else en
        }
}
