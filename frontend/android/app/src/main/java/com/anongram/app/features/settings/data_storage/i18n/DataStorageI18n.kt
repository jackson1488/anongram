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
    val localDataClearedToast: String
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
        localDataClearedToast = "Локальные данные очищены"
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
        localDataClearedToast = "Local data cleared"
    )

    val current: DataStorageStrings
        @Composable
        get() {
            val lang by LanguageSettingsStore.language.collectAsState()
            return if (lang == AppLanguage.RU) ru else en
        }
}
