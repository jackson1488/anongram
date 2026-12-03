package com.anongram.app.features.settings.data_storage.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.anongram.app.features.chats.media.data.MediaVaultCategory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class AutoDownloadSettings(
    val wifiPhotos: Boolean = true,
    val wifiVideos: Boolean = true,
    val wifiVoiceAndCircles: Boolean = true,
    val wifiFiles: Boolean = false,
    val wifiMaxSizeMb: Int = 10,
    val cellularPhotos: Boolean = true,
    val cellularVideos: Boolean = false,
    val cellularVoiceAndCircles: Boolean = true,
    val cellularFiles: Boolean = false,
    val cellularMaxSizeMb: Int = 3,
    val autoDownloadAvatars: Boolean = true
)

/**
 * Настройки автозагрузки медиа по типам контента и сети (Wi-Fi / Мобильная сеть).
 */
object AutoDownloadPreferences {
    private const val PREFS = "anongram_media_autodownload"
    private const val K_WIFI_PHOTOS = "wifi_photos"
    private const val K_WIFI_VIDEOS = "wifi_videos"
    private const val K_WIFI_VOICE = "wifi_voice"
    private const val K_WIFI_FILES = "wifi_files"
    private const val K_WIFI_MAX_MB = "wifi_max_mb"
    private const val K_CELL_PHOTOS = "cell_photos"
    private const val K_CELL_VIDEOS = "cell_videos"
    private const val K_CELL_VOICE = "cell_voice"
    private const val K_CELL_FILES = "cell_files"
    private const val K_CELL_MAX_MB = "cell_max_mb"
    private const val K_AVATARS = "auto_avatars"

    private val _state = MutableStateFlow(AutoDownloadSettings())
    val state: StateFlow<AutoDownloadSettings> = _state.asStateFlow()

    @Volatile
    private var loaded = false

    fun ensureLoaded(context: Context) {
        if (loaded) return
        loaded = true
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        _state.value = AutoDownloadSettings(
            wifiPhotos = p.getBoolean(K_WIFI_PHOTOS, true),
            wifiVideos = p.getBoolean(K_WIFI_VIDEOS, true),
            wifiVoiceAndCircles = p.getBoolean(K_WIFI_VOICE, true),
            wifiFiles = p.getBoolean(K_WIFI_FILES, false),
            wifiMaxSizeMb = p.getInt(K_WIFI_MAX_MB, 10).coerceIn(1, 25),
            cellularPhotos = p.getBoolean(K_CELL_PHOTOS, true),
            cellularVideos = p.getBoolean(K_CELL_VIDEOS, false),
            cellularVoiceAndCircles = p.getBoolean(K_CELL_VOICE, true),
            cellularFiles = p.getBoolean(K_CELL_FILES, false),
            cellularMaxSizeMb = p.getInt(K_CELL_MAX_MB, 3).coerceIn(1, 25),
            autoDownloadAvatars = p.getBoolean(K_AVATARS, true)
        )
    }

    fun update(context: Context, transform: (AutoDownloadSettings) -> AutoDownloadSettings) {
        ensureLoaded(context)
        val next = transform(_state.value)
        _state.value = next
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(K_WIFI_PHOTOS, next.wifiPhotos)
            .putBoolean(K_WIFI_VIDEOS, next.wifiVideos)
            .putBoolean(K_WIFI_VOICE, next.wifiVoiceAndCircles)
            .putBoolean(K_WIFI_FILES, next.wifiFiles)
            .putInt(K_WIFI_MAX_MB, next.wifiMaxSizeMb)
            .putBoolean(K_CELL_PHOTOS, next.cellularPhotos)
            .putBoolean(K_CELL_VIDEOS, next.cellularVideos)
            .putBoolean(K_CELL_VOICE, next.cellularVoiceAndCircles)
            .putBoolean(K_CELL_FILES, next.cellularFiles)
            .putInt(K_CELL_MAX_MB, next.cellularMaxSizeMb)
            .putBoolean(K_AVATARS, next.autoDownloadAvatars)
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
}
