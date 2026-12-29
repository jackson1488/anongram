package com.anongram.app.features.settings.data_storage.domain

import androidx.compose.ui.graphics.Color
import com.anongram.app.features.chats.media.data.IndexedMediaEntry
import com.anongram.app.features.chats.media.data.MediaVaultCategory

enum class StorageBucket(val colorHex: Long, val isOtherSubItem: Boolean = false) {
    VIDEO(0xFF4BA3FA),
    MODULES(0xFF00ACC1),
    OTHER_CACHE(0xFF9C72F8),
    MUSIC(0xFFE95866),
    FILES(0xFF42C767, isOtherSubItem = true),
    PHOTOS(0xFF3E8EF7, isOtherSubItem = true),
    PROFILE_AVATARS(0xFF2CC5B3, isOtherSubItem = true),
    VOICE(0xFFF5A623, isOtherSubItem = true);

    val color: Color get() = Color(colorHex)
}

data class InstalledModuleStorageItem(
    val id: String,
    val title: String,
    val subtitle: String,
    val path: String,
    val sizeBytes: Long,
    val groupId: String? = null
)

data class ChatStorageSummary(
    val chatId: String,
    val title: String,
    val avatarUri: String?,
    val totalBytes: Long,
    val bytesByBucket: Map<StorageBucket, Long>,
    val entries: List<IndexedMediaEntry>
)

data class DetailedStorageReport(
    val totalCacheBytes: Long,
    val totalDataBytes: Long,
    val deviceTotalBytes: Long,
    val bytesByBucket: Map<StorageBucket, Long>,
    val chatSummaries: List<ChatStorageSummary>,
    val allEntriesNewestFirst: List<IndexedMediaEntry>,
    val installedModules: List<InstalledModuleStorageItem> = emptyList()
) {
    val totalOccupiedBytes: Long
        get() = bytesByBucket.values.sum().coerceAtLeast(totalCacheBytes)

    val deviceUsagePercent: Int
        get() = if (deviceTotalBytes > 0L) {
            ((totalOccupiedBytes * 100L) / deviceTotalBytes).toInt().coerceIn(0, 100)
        } else 0
}
