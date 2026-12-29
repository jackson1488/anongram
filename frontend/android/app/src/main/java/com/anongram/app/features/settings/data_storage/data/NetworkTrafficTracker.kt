package com.anongram.app.features.settings.data_storage.data

import android.content.Context
import com.anongram.app.features.chats.media.data.MediaVaultCategory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class TrafficNetworkScope { ALL, MOBILE, WIFI }

enum class TrafficCategory(val key: String) {
    VIDEO("video"),
    MODULES("modules"),
    TINY_ASR("tinyasr"),
    FILES("files"),
    MUSIC("music"),
    MESSAGES("messages"),
    PHOTOS("photos"),
    VOICE("voice");

    companion object {
        fun fromVaultCategory(cat: MediaVaultCategory): TrafficCategory = when (cat) {
            MediaVaultCategory.VIDEO, MediaVaultCategory.VIDEO_NOTES -> VIDEO
            MediaVaultCategory.PHOTO -> PHOTOS
            MediaVaultCategory.MUSIC -> MUSIC
            MediaVaultCategory.VOICE -> VOICE
            MediaVaultCategory.FILES -> FILES
        }
    }
}

data class TrafficCounter(
    val sentBytes: Long = 0L,
    val receivedBytes: Long = 0L
) {
    val totalBytes: Long get() = sentBytes + receivedBytes
}

data class TrafficSnapshot(
    val sinceEpochMs: Long = System.currentTimeMillis(),
    val wifi: Map<TrafficCategory, TrafficCounter> = emptyMap(),
    val mobile: Map<TrafficCategory, TrafficCounter> = emptyMap()
) {
    fun breakdownFor(scope: TrafficNetworkScope): Map<TrafficCategory, TrafficCounter> {
        return TrafficCategory.entries.associateWith { cat ->
            val w = wifi[cat] ?: TrafficCounter()
            val m = mobile[cat] ?: TrafficCounter()
            when (scope) {
                TrafficNetworkScope.WIFI -> w
                TrafficNetworkScope.MOBILE -> m
                TrafficNetworkScope.ALL -> TrafficCounter(
                    sentBytes = w.sentBytes + m.sentBytes,
                    receivedBytes = w.receivedBytes + m.receivedBytes
                )
            }
        }
    }

    fun totalSent(scope: TrafficNetworkScope): Long = breakdownFor(scope).values.sumOf { it.sentBytes }
    fun totalReceived(scope: TrafficNetworkScope): Long = breakdownFor(scope).values.sumOf { it.receivedBytes }
    fun totalBytes(scope: TrafficNetworkScope): Long = breakdownFor(scope).values.sumOf { it.totalBytes }
}

/**
 * Реальный счётчик сетевого трафика AnonGram (раздельно Wi-Fi / Мобильная сеть, без роуминга).
 */
object NetworkTrafficTracker {
    private const val PREFS = "anongram_network_traffic_stats_v1"
    private const val K_SINCE = "since_epoch_ms"

    private val _snapshot = MutableStateFlow(TrafficSnapshot())
    val snapshot: StateFlow<TrafficSnapshot> = _snapshot.asStateFlow()

    @Volatile
    private var loaded = false

    @Synchronized
    fun ensureLoaded(context: Context) {
        if (loaded) return
        loaded = true
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        var since = p.getLong(K_SINCE, 0L)
        if (since <= 0L) {
            since = System.currentTimeMillis()
            p.edit().putLong(K_SINCE, since).apply()
        }
        val wifiMap = mutableMapOf<TrafficCategory, TrafficCounter>()
        val mobileMap = mutableMapOf<TrafficCategory, TrafficCounter>()
        for (cat in TrafficCategory.entries) {
            wifiMap[cat] = TrafficCounter(
                sentBytes = p.getLong("wifi_${cat.key}_tx", 0L),
                receivedBytes = p.getLong("wifi_${cat.key}_rx", 0L)
            )
            mobileMap[cat] = TrafficCounter(
                sentBytes = p.getLong("mob_${cat.key}_tx", 0L),
                receivedBytes = p.getLong("mob_${cat.key}_rx", 0L)
            )
        }
        _snapshot.value = TrafficSnapshot(sinceEpochMs = since, wifi = wifiMap, mobile = mobileMap)
    }

    @Synchronized
    fun recordSent(context: Context, category: TrafficCategory, bytes: Long) {
        if (bytes <= 0L) return
        ensureLoaded(context)
        val isWifi = AutoDownloadPreferences.isWifiOrUnmetered(context)
        val prefix = if (isWifi) "wifi" else "mob"
        val cur = _snapshot.value
        val map = (if (isWifi) cur.wifi else cur.mobile).toMutableMap()
        val prev = map[category] ?: TrafficCounter()
        val updated = prev.copy(sentBytes = prev.sentBytes + bytes)
        map[category] = updated
        _snapshot.value = if (isWifi) cur.copy(wifi = map) else cur.copy(mobile = map)
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putLong("${prefix}_${category.key}_tx", updated.sentBytes)
            .apply()
    }

    @Synchronized
    fun recordReceived(context: Context, category: TrafficCategory, bytes: Long) {
        if (bytes <= 0L) return
        ensureLoaded(context)
        val isWifi = AutoDownloadPreferences.isWifiOrUnmetered(context)
        val prefix = if (isWifi) "wifi" else "mob"
        val cur = _snapshot.value
        val map = (if (isWifi) cur.wifi else cur.mobile).toMutableMap()
        val prev = map[category] ?: TrafficCounter()
        val updated = prev.copy(receivedBytes = prev.receivedBytes + bytes)
        map[category] = updated
        _snapshot.value = if (isWifi) cur.copy(wifi = map) else cur.copy(mobile = map)
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putLong("${prefix}_${category.key}_rx", updated.receivedBytes)
            .apply()
    }

    @Synchronized
    fun reset(context: Context) {
        val now = System.currentTimeMillis()
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .putLong(K_SINCE, now)
            .apply()
        loaded = true
        _snapshot.value = TrafficSnapshot(sinceEpochMs = now)
    }
}
