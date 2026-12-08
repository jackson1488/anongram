package com.anongram.app.features.settings.data_storage.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.anongram.app.features.chats.media.data.MediaVaultCategory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class AutoDownloadSettings(
    val wifiEnabled: Boolean = true,
    val wifiPreset: Int = 2, // 0 = Низкий, 1 = Средний, 2 = Высокий
    val wifiPhotos: Boolean = true,
    val wifiVideos: Boolean = true,
    val wifiVoiceAndCircles: Boolean = true,
    val wifiFiles: Boolean = false,
    val wifiMaxSizeMb: Int = 512,
    val cellularEnabled: Boolean = true,
    val cellularPreset: Int = 1,
    val cellularPhotos: Boolean = true,
    val cellularVideos: Boolean = false,
    val cellularVoiceAndCircles: Boolean = true,
    val cellularFiles: Boolean = false,
    val cellularMaxSizeMb: Int = 5,
    val autoDownloadAvatars: Boolean = true,
    val saveToGalleryDirect: Boolean = false,
    val saveToGalleryGroups: Boolean = false,
    val streamingEnabled: Boolean = true,
    val autoplayChatVideos: Boolean = false,
    val autoDeleteDirectDays: Int = 0, // 0 = Никогда, 1, 7, 30
    val autoDeleteGroupDays: Int = 0,
    val maxCacheGb: Int = 0 // 5, 16, 32, 0 = ∞
)

/**
 * Настройки автозагрузки медиа, сохранения в галерее, стриминга и автоудаления кэша
 * (без раздела «В роуминге»).
 */
object AutoDownloadPreferences {
    private const val PREFS = "anongram_media_autodownload"
    private const val K_WIFI_ON = "wifi_on"
    private const val K_WIFI_PRESET = "wifi_preset"
    private const val K_WIFI_PHOTOS = "wifi_photos"
    private const val K_WIFI_VIDEOS = "wifi_videos"
    private const val K_WIFI_VOICE = "wifi_voice"
    private const val K_WIFI_FILES = "wifi_files"
    private const val K_WIFI_MAX_MB = "wifi_max_mb"
    private const val K_CELL_ON = "cell_on"
    private const val K_CELL_PRESET = "cell_preset"
    private const val K_CELL_PHOTOS = "cell_photos"
    private const val K_CELL_VIDEOS = "cell_videos"
    private const val K_CELL_VOICE = "cell_voice"
    private const val K_CELL_FILES = "cell_files"
    private const val K_CELL_MAX_MB = "cell_max_mb"
    private const val K_AVATARS = "auto_avatars"
    private const val K_SAVE_DIRECT = "save_gallery_direct"
    private const val K_SAVE_GROUPS = "save_gallery_groups"
    private const val K_STREAMING = "streaming_enabled"
    private const val K_AUTOPLAY_CHAT_VIDEOS = "autoplay_chat_videos"
    private const val K_AUTODEL_DIRECT = "autodel_direct_days"
    private const val K_AUTODEL_GROUPS = "autodel_group_days"
    private const val K_MAX_CACHE_GB = "max_cache_gb"
    private const val K_WIFI_MAX_MIGRATED_V2 = "wifi_max_migrated_v2"

    private val _state = MutableStateFlow(AutoDownloadSettings())
    val state: StateFlow<AutoDownloadSettings> = _state.asStateFlow()

    @Volatile
    private var loadedScope: String? = null

    init {
        com.anongram.app.core.db.AnonGramEncryptedDb.addScopeResetListener { _, _ ->
            synchronized(this) {
                loadedScope = null
                _state.value = AutoDownloadSettings()
            }
        }
    }

    private fun currentScope(): String =
        com.anongram.app.core.db.AnonGramEncryptedDb.activeAccountScope.ifBlank { "default" }

    private fun prefsNameForScope(scope: String): String =
        if (scope == "default") PREFS else "${PREFS}_$scope"

    fun ensureLoaded(context: Context) {
        val scope = currentScope()
        if (loadedScope == scope) return
        loadedScope = scope
        val p = context.applicationContext.getSharedPreferences(prefsNameForScope(scope), Context.MODE_PRIVATE)
        val wifiPreset = p.getInt(K_WIFI_PRESET, 2).coerceIn(0, 2)
        var wifiMaxMb = p.getInt(K_WIFI_MAX_MB, 512).coerceIn(1, 512)
        if (!p.getBoolean(K_WIFI_MAX_MIGRATED_V2, false)) {
            if (wifiPreset == 2 && wifiMaxMb <= 32) {
                wifiMaxMb = 512
                p.edit()
                    .putInt(K_WIFI_MAX_MB, wifiMaxMb)
                    .putBoolean(K_WIFI_MAX_MIGRATED_V2, true)
                    .apply()
            } else {
                p.edit().putBoolean(K_WIFI_MAX_MIGRATED_V2, true).apply()
            }
        }
        _state.value = AutoDownloadSettings(
            wifiEnabled = p.getBoolean(K_WIFI_ON, true),
            wifiPreset = wifiPreset,
            wifiPhotos = p.getBoolean(K_WIFI_PHOTOS, true),
            wifiVideos = p.getBoolean(K_WIFI_VIDEOS, true),
            wifiVoiceAndCircles = p.getBoolean(K_WIFI_VOICE, true),
            wifiFiles = p.getBoolean(K_WIFI_FILES, false),
            wifiMaxSizeMb = wifiMaxMb,
            cellularEnabled = p.getBoolean(K_CELL_ON, true),
            cellularPreset = p.getInt(K_CELL_PRESET, 1).coerceIn(0, 2),
            cellularPhotos = p.getBoolean(K_CELL_PHOTOS, true),
            cellularVideos = p.getBoolean(K_CELL_VIDEOS, false),
            cellularVoiceAndCircles = p.getBoolean(K_CELL_VOICE, true),
            cellularFiles = p.getBoolean(K_CELL_FILES, false),
            cellularMaxSizeMb = p.getInt(K_CELL_MAX_MB, 5).coerceIn(1, 512),
            autoDownloadAvatars = p.getBoolean(K_AVATARS, true),
            saveToGalleryDirect = p.getBoolean(K_SAVE_DIRECT, false),
            saveToGalleryGroups = p.getBoolean(K_SAVE_GROUPS, false),
            streamingEnabled = p.getBoolean(K_STREAMING, true),
            autoplayChatVideos = p.getBoolean(K_AUTOPLAY_CHAT_VIDEOS, false),
            autoDeleteDirectDays = p.getInt(K_AUTODEL_DIRECT, 0),
            autoDeleteGroupDays = p.getInt(K_AUTODEL_GROUPS, 0),
            maxCacheGb = p.getInt(K_MAX_CACHE_GB, 0)
        )
    }

    fun update(context: Context, transform: (AutoDownloadSettings) -> AutoDownloadSettings) {
        ensureLoaded(context)
        val next = transform(_state.value)
        _state.value = next
        persist(context, next)
        com.anongram.app.features.transfer.RelayMediaTransferManager.retryEligiblePendingDownloads(context)
    }

    fun applyPreset(context: Context, isWifi: Boolean, preset: Int) {
        val clamped = preset.coerceIn(0, 2)
        update(context) { cur ->
            val photos = true
            val videos = clamped >= 1
            val files = clamped >= 2
            val maxMb = if (isWifi) {
                when (clamped) {
                    0 -> 16
                    1 -> 64
                    else -> 512
                }
            } else {
                when (clamped) {
                    0 -> 2
                    1 -> 10
                    else -> 50
                }
            }
            if (isWifi) {
                cur.copy(
                    wifiPreset = clamped,
                    wifiPhotos = photos,
                    wifiVideos = videos,
                    wifiFiles = files,
                    wifiMaxSizeMb = maxMb
                )
            } else {
                cur.copy(
                    cellularPreset = clamped,
                    cellularPhotos = photos,
                    cellularVideos = videos,
                    cellularFiles = files,
                    cellularMaxSizeMb = maxMb
                )
            }
        }
    }

    fun setMaxFileSizeMb(context: Context, isWifi: Boolean, maxMb: Int) {
        val clamped = maxMb.coerceIn(1, 512)
        update(context) { cur ->
            if (isWifi) cur.copy(wifiMaxSizeMb = clamped) else cur.copy(cellularMaxSizeMb = clamped)
        }
    }

    fun resetAutoDownload(context: Context) {
        update(context) { cur ->
            val defaults = AutoDownloadSettings()
            cur.copy(
                wifiEnabled = defaults.wifiEnabled,
                wifiPreset = defaults.wifiPreset,
                wifiPhotos = defaults.wifiPhotos,
                wifiVideos = defaults.wifiVideos,
                wifiVoiceAndCircles = defaults.wifiVoiceAndCircles,
                wifiFiles = defaults.wifiFiles,
                wifiMaxSizeMb = defaults.wifiMaxSizeMb,
                cellularEnabled = defaults.cellularEnabled,
                cellularPreset = defaults.cellularPreset,
                cellularPhotos = defaults.cellularPhotos,
                cellularVideos = defaults.cellularVideos,
                cellularVoiceAndCircles = defaults.cellularVoiceAndCircles,
                cellularFiles = defaults.cellularFiles,
                cellularMaxSizeMb = defaults.cellularMaxSizeMb,
                autoDownloadAvatars = defaults.autoDownloadAvatars
            )
        }
    }

    private fun persist(context: Context, next: AutoDownloadSettings) {
        val scope = loadedScope ?: currentScope()
        context.applicationContext.getSharedPreferences(prefsNameForScope(scope), Context.MODE_PRIVATE)
            .edit()
            .putBoolean(K_WIFI_ON, next.wifiEnabled)
            .putInt(K_WIFI_PRESET, next.wifiPreset)
            .putBoolean(K_WIFI_PHOTOS, next.wifiPhotos)
            .putBoolean(K_WIFI_VIDEOS, next.wifiVideos)
            .putBoolean(K_WIFI_VOICE, next.wifiVoiceAndCircles)
            .putBoolean(K_WIFI_FILES, next.wifiFiles)
            .putInt(K_WIFI_MAX_MB, next.wifiMaxSizeMb)
            .putBoolean(K_CELL_ON, next.cellularEnabled)
            .putInt(K_CELL_PRESET, next.cellularPreset)
            .putBoolean(K_CELL_PHOTOS, next.cellularPhotos)
            .putBoolean(K_CELL_VIDEOS, next.cellularVideos)
            .putBoolean(K_CELL_VOICE, next.cellularVoiceAndCircles)
            .putBoolean(K_CELL_FILES, next.cellularFiles)
            .putInt(K_CELL_MAX_MB, next.cellularMaxSizeMb)
            .putBoolean(K_AVATARS, next.autoDownloadAvatars)
            .putBoolean(K_SAVE_DIRECT, next.saveToGalleryDirect)
            .putBoolean(K_SAVE_GROUPS, next.saveToGalleryGroups)
            .putBoolean(K_STREAMING, next.streamingEnabled)
            .putBoolean(K_AUTOPLAY_CHAT_VIDEOS, next.autoplayChatVideos)
            .putInt(K_AUTODEL_DIRECT, next.autoDeleteDirectDays)
            .putInt(K_AUTODEL_GROUPS, next.autoDeleteGroupDays)
            .putInt(K_MAX_CACHE_GB, next.maxCacheGb)
            .apply()
    }

    fun isWifiOrUnmetered(context: Context): Boolean {
        return runCatching {
            val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return true
            val net = cm.activeNetwork ?: return true
            val caps = cm.getNetworkCapabilities(net) ?: return true
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        }.getOrDefault(true)
    }

    fun shouldAutoDownload(
        context: Context,
        category: MediaVaultCategory,
        sizeBytes: Long
    ): Boolean {
        ensureLoaded(context)
        val s = _state.value
        val unmetered = isWifiOrUnmetered(context)
        if (unmetered && !s.wifiEnabled) return false
        if (!unmetered && !s.cellularEnabled) return false
        val maxBytes = (if (unmetered) s.wifiMaxSizeMb else s.cellularMaxSizeMb).toLong() * 1024L * 1024L
        if (sizeBytes > maxBytes) return false
        return when (category) {
            MediaVaultCategory.PHOTO -> if (unmetered) s.wifiPhotos else s.cellularPhotos
            MediaVaultCategory.VIDEO -> if (unmetered) s.wifiVideos else s.cellularVideos
            MediaVaultCategory.VOICE,
            MediaVaultCategory.VIDEO_NOTES -> if (unmetered) s.wifiVoiceAndCircles else s.cellularVoiceAndCircles
            MediaVaultCategory.FILES,
            MediaVaultCategory.MUSIC -> if (unmetered) s.wifiFiles else s.cellularFiles
        }
    }

    fun shouldSaveToGallery(context: Context, isGroupChat: Boolean): Boolean {
        ensureLoaded(context)
        val s = _state.value
        return if (isGroupChat) s.saveToGalleryGroups else s.saveToGalleryDirect
    }
}
