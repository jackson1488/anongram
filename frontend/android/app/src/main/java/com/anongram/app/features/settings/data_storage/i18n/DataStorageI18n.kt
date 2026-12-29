package com.anongram.app.features.settings.data_storage.i18n

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.anongram.app.core.i18n.AppLanguage
import com.anongram.app.core.i18n.LanguageSettingsStore
import com.anongram.app.features.settings.data_storage.data.TrafficCategory
import com.anongram.app.features.settings.data_storage.domain.StorageBucket

/**
 * Локализация раздела «Данные и память» и всех его подэкранов (RU / EN).
 */
data class DataStorageStrings(
    val title: String,
    val networkAndCacheSection: String,
    val storageUsageTitle: String,
    val trafficUsageTitle: String,
    val mediaCacheLabel: String,
    val localDbLabel: String,
    val clearCacheAction: (String) -> String,
    val cacheClearedToast: String,
    val clearAllLocalDataAction: String,
    val clearDatabaseAction: String,
    val confirmClearTitle: String,
    val confirmClearBody: String,
    val confirmClearButton: String,
    val cancelButton: String,
    val localDataClearedToast: String,
    val autoDownloadTitle: String,
    val viaMobileTitle: String,
    val viaWifiTitle: String,
    val resetSettingsAction: String,
    val resetSettingsToast: String,
    val autoDownloadMasterToggle: String,
    val dataUsagePresetTitle: String,
    val presetLow: String,
    val presetMedium: String,
    val presetHigh: String,
    val maxFileSizeTitle: String,
    val maxFileSizeUpToMb: (Int) -> String,
    val localAccountOnlyNote: String,
    val downloadMediaSection: String,
    val photosLabel: String,
    val videosLabel: String,
    val filesLabel: String,
    val voiceAndCirclesLabel: String,
    val voiceAlwaysAutoNote: String,
    val enabledAllChats: String,
    val disabledLabel: String,
    val noAutoDownload: String,
    val saveToGallerySection: String,
    val directChatsLabel: String,
    val groupsLabel: String,
    val yesLabel: String,
    val noLabel: String,
    val streamingSection: String,
    val streamingToggleTitle: String,
    val streamingToggleSubtitle: String,
    val autoplayChatVideosTitle: String,
    val autoplayChatVideosSubtitle: String,
    val deleteDraftsAction: String,
    val draftsDeletedToast: String,
    val deviceUsageCaption: (Int) -> String,
    val otherGroupLabel: String,
    val autoDeleteCachedSection: String,
    val autoDeleteCachedNote: String,
    val maxCacheSizeTitle: String,
    val maxCacheSizeNote: String,
    val neverLabel: String,
    val oneDayLabel: String,
    val oneWeekLabel: String,
    val oneMonthLabel: String,
    val tabChats: String,
    val tabMedia: String,
    val tabFiles: String,
    val tabMusic: String,
    val tabVoice: String,
    val tabModules: String,
    val emptyMediaLabel: String,
    val emptyModulesLabel: String,
    val selectAction: String,
    val showInChatAction: String,
    val clearSelectedAction: String,
    val selectedFilesCount: (Int) -> String,
    val clearNoCloudWarning: String,
    val mediaDeletedPlaceholder: String,
    val deleteSelectedAction: (Int, String) -> String,
    val trafficAllTab: String,
    val trafficMobileTab: String,
    val trafficWifiTab: String,
    val trafficSinceCaption: (String) -> String,
    val tapRowForDetailsNote: String,
    val totalTrafficSection: String,
    val sentLabel: String,
    val receivedLabel: String,
    val autoDownloadSettingsAction: String,
    val resetStatsAction: String,
    val statsResetToast: String,
    val bucketLabel: (StorageBucket) -> String,
    val trafficCatLabel: (TrafficCategory) -> String
)

object DataStorageI18n {
    private val ru = DataStorageStrings(
        title = "Данные и память",
        networkAndCacheSection = "Использование сети и кэша",
        storageUsageTitle = "Использование памяти",
        trafficUsageTitle = "Использование трафика",
        mediaCacheLabel = "Кэш медиа и файлов",
        localDbLabel = "Локальная база и настройки",
        clearCacheAction = { size -> "Очистить кэш $size" },
        cacheClearedToast = "Кэш очищен",
        clearAllLocalDataAction = "Очистить все локальные данные",
        clearDatabaseAction = "Очистить базу данных",
        confirmClearTitle = "Очистить локальные данные?",
        confirmClearBody = "Локальные данные устройства (кэш, зашифрованная база, чаты, ключи и настройки) будут удалены. Аккаунт останется на сервере.",
        confirmClearButton = "Очистить",
        cancelButton = "Отмена",
        localDataClearedToast = "Локальные данные очищены",
        autoDownloadTitle = "Автозагрузка медиа",
        viaMobileTitle = "Через мобильную сеть",
        viaWifiTitle = "Через сети Wi-Fi",
        resetSettingsAction = "Сбросить настройки",
        resetSettingsToast = "Настройки автозагрузки сброшены",
        autoDownloadMasterToggle = "Загружать автоматически",
        dataUsagePresetTitle = "Расход трафика",
        presetLow = "Низкий",
        presetMedium = "Средний",
        presetHigh = "Высокий",
        maxFileSizeTitle = "Максимальный размер одного файла",
        maxFileSizeUpToMb = { mb -> "До $mb МБ" },
        localAccountOnlyNote = "Настройки автозагрузки и размера файлов применяются локально только для текущего аккаунта.",
        downloadMediaSection = "Загружать мультимедиа",
        photosLabel = "Фото",
        videosLabel = "Видео",
        filesLabel = "Файлы",
        voiceAndCirclesLabel = "Голосовые и видеокружки",
        voiceAlwaysAutoNote = "Настройки автозагрузки и стриминга применяются только локально на этом устройстве.",
        enabledAllChats = "Включено для всех чатов",
        disabledLabel = "Выключено",
        noAutoDownload = "Не загружать",
        saveToGallerySection = "Сохранять в галерее",
        directChatsLabel = "Личные чаты",
        groupsLabel = "Группы",
        yesLabel = "Да",
        noLabel = "Нет",
        streamingSection = "Стриминг",
        streamingToggleTitle = "Стриминг аудиофайлов и видео",
        streamingToggleSubtitle = "Когда это возможно, приложение будет воспроизводить видеозаписи и музыку, не дожидаясь завершения загрузки.",
        autoplayChatVideosTitle = "Автовоспроизведение видео в чатах",
        autoplayChatVideosSubtitle = "Проигрывать видеопревью автоматически в пузырях чата (хранится только локально).",
        deleteDraftsAction = "Удалить черновики",
        draftsDeletedToast = "Все черновики удалены",
        deviceUsageCaption = { pct -> "AnonGram занимает $pct% места на устройстве." },
        otherGroupLabel = "Другое",
        autoDeleteCachedSection = "Автоудаление закэшированных медиа",
        autoDeleteCachedNote = "Фотографии, видео и другие файлы, которые Вы не открывали в течение этого срока, будут удалены с устройства для экономии места.",
        maxCacheSizeTitle = "Максимальный размер кэша",
        maxCacheSizeNote = "Если размер кэша превысит этот лимит, самые старые из неиспользуемых медиа будут удалены из памяти устройства.",
        neverLabel = "Никогда",
        oneDayLabel = "1 день",
        oneWeekLabel = "1 неделя",
        oneMonthLabel = "1 месяц",
        tabChats = "Чаты",
        tabMedia = "Медиа",
        tabFiles = "Файлы",
        tabMusic = "Музыка",
        tabVoice = "Голосовые",
        tabModules = "Модули",
        emptyMediaLabel = "Нет кэшированных файлов",
        emptyModulesLabel = "Нет скачанных модулей",
        selectAction = "Выбрать",
        showInChatAction = "Показать в чате",
        clearSelectedAction = "Очистить",
        selectedFilesCount = { count ->
            val mod10 = count % 10
            val mod100 = count % 100
            val word = when {
                mod100 in 11..14 -> "файлов"
                mod10 == 1 -> "файл"
                mod10 in 2..4 -> "файла"
                else -> "файлов"
            }
            "$count $word"
        },
        clearNoCloudWarning = "В AnonGram нет облачного хранилища медиа — удалённые файлы нельзя будет загрузить повторно.",
        mediaDeletedPlaceholder = "Медиа удалено с устройства",
        deleteSelectedAction = { count, size -> "Удалить ($count) · $size" },
        trafficAllTab = "Весь",
        trafficMobileTab = "Мобильный",
        trafficWifiTab = "Wi-Fi",
        trafficSinceCaption = { date -> "Статистика использования сети с $date" },
        tapRowForDetailsNote = "При нажатии на строку появится подробная информация.",
        totalTrafficSection = "Общий расход трафика",
        sentLabel = "Отправлено",
        receivedLabel = "Получено",
        autoDownloadSettingsAction = "Настройки автозагрузки",
        resetStatsAction = "Сбросить статистику",
        statsResetToast = "Статистика трафика сброшена",
        bucketLabel = { b ->
            when (b) {
                StorageBucket.VIDEO -> "Видео"
                StorageBucket.MODULES -> "Модули"
                StorageBucket.OTHER_CACHE -> "Прочее"
                StorageBucket.MUSIC -> "Музыка"
                StorageBucket.FILES -> "Файлы"
                StorageBucket.PHOTOS -> "Фото"
                StorageBucket.PROFILE_AVATARS -> "Фото профиля"
                StorageBucket.VOICE -> "Голосовые сообщения"
            }
        },
        trafficCatLabel = { c ->
            when (c) {
                TrafficCategory.VIDEO -> "Видео"
                TrafficCategory.MODULES -> "Модули"
                TrafficCategory.TINY_ASR -> "TinyASR"
                TrafficCategory.FILES -> "Файлы"
                TrafficCategory.MUSIC -> "Музыка"
                TrafficCategory.MESSAGES -> "Сообщения"
                TrafficCategory.PHOTOS -> "Фото"
                TrafficCategory.VOICE -> "Голосовые сообщения"
            }
        }
    )

    private val en = DataStorageStrings(
        title = "Data and Storage",
        networkAndCacheSection = "Disk and network usage",
        storageUsageTitle = "Storage Usage",
        trafficUsageTitle = "Data Usage",
        mediaCacheLabel = "Media & file cache",
        localDbLabel = "Local database & settings",
        clearCacheAction = { size -> "Clear Cache $size" },
        cacheClearedToast = "Cache cleared",
        clearAllLocalDataAction = "Clear all local data",
        clearDatabaseAction = "Clear local database",
        confirmClearTitle = "Clear local data?",
        confirmClearBody = "Local data on this device (cache, encrypted DB, chats, keys, settings) will be erased. Your account remains on the server.",
        confirmClearButton = "Clear",
        cancelButton = "Cancel",
        localDataClearedToast = "Local data cleared",
        autoDownloadTitle = "Automatic media download",
        viaMobileTitle = "When using mobile data",
        viaWifiTitle = "When connected to Wi-Fi",
        resetSettingsAction = "Reset Auto-Download Settings",
        resetSettingsToast = "Auto-download settings reset",
        autoDownloadMasterToggle = "Auto-download media",
        dataUsagePresetTitle = "Data usage",
        presetLow = "Low",
        presetMedium = "Medium",
        presetHigh = "High",
        maxFileSizeTitle = "Max single file size",
        maxFileSizeUpToMb = { mb -> "Up to $mb MB" },
        localAccountOnlyNote = "Auto-download and file size limit apply locally only to the current account.",
        downloadMediaSection = "Types of media",
        photosLabel = "Photos",
        videosLabel = "Videos",
        filesLabel = "Files",
        voiceAndCirclesLabel = "Voice & video messages",
        voiceAlwaysAutoNote = "Auto-download and streaming settings apply only locally on this device.",
        enabledAllChats = "Enabled for all chats",
        disabledLabel = "Disabled",
        noAutoDownload = "No media",
        saveToGallerySection = "Save to Gallery",
        directChatsLabel = "Private Chats",
        groupsLabel = "Groups",
        yesLabel = "On",
        noLabel = "Off",
        streamingSection = "Streaming",
        streamingToggleTitle = "Stream Videos and Audio Files",
        streamingToggleSubtitle = "When possible, AnonGram will play videos and music right away without waiting for them to download.",
        autoplayChatVideosTitle = "Auto-play videos in chats",
        autoplayChatVideosSubtitle = "Automatically play video previews inside chat bubbles (stored locally on this device only).",
        deleteDraftsAction = "Delete All Drafts",
        draftsDeletedToast = "All drafts deleted",
        deviceUsageCaption = { pct -> "AnonGram uses $pct% of your device storage." },
        otherGroupLabel = "Other",
        autoDeleteCachedSection = "Auto-remove cached media",
        autoDeleteCachedNote = "Photos, videos and other files you haven't opened during this period will be removed from this device to save space.",
        maxCacheSizeTitle = "Maximum cache size",
        maxCacheSizeNote = "If your cache size exceeds this limit, the oldest unused media will be removed from your device.",
        neverLabel = "Never",
        oneDayLabel = "1 day",
        oneWeekLabel = "1 week",
        oneMonthLabel = "1 month",
        tabChats = "Chats",
        tabMedia = "Media",
        tabFiles = "Files",
        tabMusic = "Music",
        tabVoice = "Voice",
        tabModules = "Modules",
        emptyMediaLabel = "No cached files yet",
        emptyModulesLabel = "No downloaded modules",
        selectAction = "Select",
        showInChatAction = "Show in Chat",
        clearSelectedAction = "Clear",
        selectedFilesCount = { count -> if (count == 1) "1 file" else "$count files" },
        clearNoCloudWarning = "AnonGram has no cloud media storage — deleted files cannot be re-downloaded.",
        mediaDeletedPlaceholder = "Media deleted from device",
        deleteSelectedAction = { count, size -> "Delete ($count) · $size" },
        trafficAllTab = "Total",
        trafficMobileTab = "Mobile",
        trafficWifiTab = "Wi-Fi",
        trafficSinceCaption = { date -> "Network usage since $date" },
        tapRowForDetailsNote = "Tap any row to view sent and received breakdown.",
        totalTrafficSection = "Total traffic",
        sentLabel = "Sent",
        receivedLabel = "Received",
        autoDownloadSettingsAction = "Auto-download settings",
        resetStatsAction = "Reset Statistics",
        statsResetToast = "Traffic statistics reset",
        bucketLabel = { b ->
            when (b) {
                StorageBucket.VIDEO -> "Videos"
                StorageBucket.MODULES -> "Modules"
                StorageBucket.OTHER_CACHE -> "Other"
                StorageBucket.MUSIC -> "Music"
                StorageBucket.FILES -> "Files"
                StorageBucket.PHOTOS -> "Photos"
                StorageBucket.PROFILE_AVATARS -> "Profile Photos"
                StorageBucket.VOICE -> "Voice Messages"
            }
        },
        trafficCatLabel = { c ->
            when (c) {
                TrafficCategory.VIDEO -> "Videos"
                TrafficCategory.MODULES -> "Modules"
                TrafficCategory.TINY_ASR -> "TinyASR"
                TrafficCategory.FILES -> "Files"
                TrafficCategory.MUSIC -> "Music"
                TrafficCategory.MESSAGES -> "Messages"
                TrafficCategory.PHOTOS -> "Photos"
                TrafficCategory.VOICE -> "Voice Messages"
            }
        }
    )

    val current: DataStorageStrings
        @Composable
        get() {
            val lang by LanguageSettingsStore.language.collectAsState()
            return if (lang == AppLanguage.RU) ru else en
        }
}
