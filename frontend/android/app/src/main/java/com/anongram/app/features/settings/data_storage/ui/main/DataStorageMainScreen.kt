package com.anongram.app.features.settings.data_storage.ui.main

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.PieChart
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.db.schema.chats.ChatsDbDao
import com.anongram.app.core.i18n.AppLanguage
import com.anongram.app.core.i18n.LanguageSettingsStore
import com.anongram.app.core.theme.CrimsonKillSwitch
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.features.settings.common.ui.SettingsGlassScaffold
import com.anongram.app.features.settings.data_storage.data.AutoDownloadPreferences
import com.anongram.app.features.settings.data_storage.data.NetworkTrafficTracker
import com.anongram.app.features.settings.data_storage.data.StorageUsageManager
import com.anongram.app.features.settings.data_storage.data.TrafficNetworkScope
import com.anongram.app.features.settings.data_storage.i18n.DataStorageI18n

/**
 * Главный экран «Данные и память» (без раздела «В роуминге»):
 * - Использование сети и кэша (Использование памяти / Использование трафика);
 * - Автозагрузка медиа (Мобильная сеть / Wi-Fi / Сбросить настройки);
 * - Сохранять в галерее (Личные чаты / Группы);
 * - Стриминг аудиофайлов и видео;
 * - Удалить черновики.
 */
@Composable
fun DataStorageMainScreen(
    storageTotalBytes: Long,
    onBack: () -> Unit,
    onOpenStorageUsage: () -> Unit,
    onOpenTrafficUsage: () -> Unit,
    onOpenAutoDownload: (isWifi: Boolean) -> Unit,
    allowClearAllLocalData: Boolean = false,
    onRequestClearAllLocalData: () -> Unit = {}
) {
    val context = LocalContext.current
    val scheme = LocalAnonGramScheme.current
    val strings = DataStorageI18n.current
    val lang by LanguageSettingsStore.language.collectAsState()
    val isRu = lang == AppLanguage.RU

    val settings by AutoDownloadPreferences.state.collectAsState()
    val traffic by NetworkTrafficTracker.snapshot.collectAsState()
    val trafficTotalBytes = traffic.totalBytes(TrafficNetworkScope.ALL)

    fun summaryFor(
        enabled: Boolean,
        photos: Boolean,
        videos: Boolean,
        files: Boolean,
        voiceAndCircles: Boolean
    ): String {
        if (!enabled) return strings.noAutoDownload
        val parts = buildList {
            if (photos) add(strings.photosLabel)
            if (videos) add(strings.videosLabel)
            if (voiceAndCircles) add(strings.tabVoice)
            if (files) add(strings.filesLabel)
        }
        return if (parts.isEmpty()) strings.noAutoDownload else parts.joinToString(", ")
    }

    SettingsGlassScaffold(
        title = strings.title,
        onBack = onBack
    ) {
        // 1. Использование сети и кэша
        SectionCard(title = strings.networkAndCacheSection) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onOpenStorageUsage)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF3E8EF7).copy(alpha = 0.22f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Outlined.PieChart, contentDescription = null, tint = Color(0xFF3E8EF7), modifier = Modifier.size(19.dp))
                }
                Spacer(modifier = Modifier.width(12.dp))
                Text(strings.storageUsageTitle, color = scheme.textPrimary, fontSize = 15.sp, modifier = Modifier.weight(1f))
                Text(
                    text = StorageUsageManager.formatSize(storageTotalBytes, isRu),
                    color = scheme.accent,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
            HorizontalDivider(color = scheme.divider, thickness = 0.6.dp, modifier = Modifier.padding(start = 62.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onOpenTrafficUsage)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF42C767).copy(alpha = 0.22f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Outlined.BarChart, contentDescription = null, tint = Color(0xFF42C767), modifier = Modifier.size(19.dp))
                }
                Spacer(modifier = Modifier.width(12.dp))
                Text(strings.trafficUsageTitle, color = scheme.textPrimary, fontSize = 15.sp, modifier = Modifier.weight(1f))
                Text(
                    text = StorageUsageManager.formatSize(trafficTotalBytes, isRu),
                    color = scheme.accent,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        // 2. Автозагрузка медиа (без «В роуминге»)
        SectionCard(title = strings.autoDownloadTitle) {
            SplitToggleRow(
                title = strings.viaMobileTitle,
                subtitle = summaryFor(
                    settings.cellularEnabled,
                    settings.cellularPhotos,
                    settings.cellularVideos,
                    settings.cellularFiles,
                    settings.cellularVoiceAndCircles
                ),
                checked = settings.cellularEnabled,
                onRowClick = { onOpenAutoDownload(false) },
                onCheckedChange = { checked ->
                    AutoDownloadPreferences.update(context) { it.copy(cellularEnabled = checked) }
                }
            )
            HorizontalDivider(color = scheme.divider, thickness = 0.6.dp, modifier = Modifier.padding(horizontal = 16.dp))
            SplitToggleRow(
                title = strings.viaWifiTitle,
                subtitle = summaryFor(
                    settings.wifiEnabled,
                    settings.wifiPhotos,
                    settings.wifiVideos,
                    settings.wifiFiles,
                    settings.wifiVoiceAndCircles
                ),
                checked = settings.wifiEnabled,
                onRowClick = { onOpenAutoDownload(true) },
                onCheckedChange = { checked ->
                    AutoDownloadPreferences.update(context) { it.copy(wifiEnabled = checked) }
                }
            )
            HorizontalDivider(color = scheme.divider, thickness = 0.6.dp, modifier = Modifier.padding(horizontal = 16.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        AutoDownloadPreferences.resetAutoDownload(context)
                        com.anongram.app.core.ui.AnonToastController.show(strings.resetSettingsToast)
                    }
                    .padding(horizontal = 16.dp, vertical = 13.dp)
            ) {
                Text(
                    text = strings.resetSettingsAction,
                    color = CrimsonKillSwitch,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        // 3. Сохранять в галерее (Личные чаты / Группы)
        SectionCard(title = strings.saveToGallerySection) {
            SplitToggleRow(
                title = strings.directChatsLabel,
                subtitle = if (settings.saveToGalleryDirect) strings.yesLabel else strings.noLabel,
                checked = settings.saveToGalleryDirect,
                onRowClick = {
                    AutoDownloadPreferences.update(context) { it.copy(saveToGalleryDirect = !it.saveToGalleryDirect) }
                },
                onCheckedChange = { checked ->
                    AutoDownloadPreferences.update(context) { it.copy(saveToGalleryDirect = checked) }
                }
            )
            HorizontalDivider(color = scheme.divider, thickness = 0.6.dp, modifier = Modifier.padding(horizontal = 16.dp))
            SplitToggleRow(
                title = strings.groupsLabel,
                subtitle = if (settings.saveToGalleryGroups) strings.yesLabel else strings.noLabel,
                checked = settings.saveToGalleryGroups,
                onRowClick = {
                    AutoDownloadPreferences.update(context) { it.copy(saveToGalleryGroups = !it.saveToGalleryGroups) }
                },
                onCheckedChange = { checked ->
                    AutoDownloadPreferences.update(context) { it.copy(saveToGalleryGroups = checked) }
                }
            )
        }

        Spacer(modifier = Modifier.height(14.dp))

        // 4. Стриминг аудиофайлов и видео
        SectionCard(title = strings.streamingSection) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        AutoDownloadPreferences.update(context) { it.copy(streamingEnabled = !it.streamingEnabled) }
                    }
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = strings.streamingToggleTitle,
                    color = scheme.textPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f)
                )
                Switch(
                    checked = settings.streamingEnabled,
                    onCheckedChange = { checked ->
                        AutoDownloadPreferences.update(context) { it.copy(streamingEnabled = checked) }
                    },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = scheme.onAccent,
                        checkedTrackColor = scheme.accent,
                        uncheckedThumbColor = scheme.textMuted,
                        uncheckedTrackColor = scheme.surface
                    )
                )
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = strings.streamingToggleSubtitle,
            color = scheme.textMuted,
            fontSize = 12.sp,
            lineHeight = 16.sp,
            modifier = Modifier.padding(horizontal = 8.dp)
        )

        Spacer(modifier = Modifier.height(14.dp))

        // 4.1. Локальное автовоспроизведение видеопревью в пузырях чата (базово выключено)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(scheme.card)
                .border(0.7.dp, scheme.islandBorder, RoundedCornerShape(22.dp))
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        AutoDownloadPreferences.update(context) { it.copy(autoplayChatVideos = !it.autoplayChatVideos) }
                    }
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = strings.autoplayChatVideosTitle,
                    color = scheme.textPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f)
                )
                Switch(
                    checked = settings.autoplayChatVideos,
                    onCheckedChange = { checked ->
                        AutoDownloadPreferences.update(context) { it.copy(autoplayChatVideos = checked) }
                    },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = scheme.onAccent,
                        checkedTrackColor = scheme.accent,
                        uncheckedThumbColor = scheme.textMuted,
                        uncheckedTrackColor = scheme.surface
                    )
                )
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = strings.autoplayChatVideosSubtitle,
            color = scheme.textMuted,
            fontSize = 12.sp,
            lineHeight = 16.sp,
            modifier = Modifier.padding(horizontal = 8.dp)
        )

        Spacer(modifier = Modifier.height(14.dp))

        // 5. Удалить черновики
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(scheme.card)
                .border(0.7.dp, scheme.islandBorder, RoundedCornerShape(22.dp))
                .clickable {
                    ChatsDbDao.clearAllDrafts()
                    com.anongram.app.core.ui.AnonToastController.show(strings.draftsDeletedToast)
                }
                .padding(horizontal = 16.dp, vertical = 14.dp)
        ) {
            Text(
                text = strings.deleteDraftsAction,
                color = scheme.textPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium
            )
        }

        if (allowClearAllLocalData) {
            Spacer(modifier = Modifier.height(12.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(scheme.card)
                    .border(0.7.dp, CrimsonKillSwitch.copy(alpha = 0.45f), RoundedCornerShape(22.dp))
                    .clickable(onClick = onRequestClearAllLocalData)
                    .padding(horizontal = 16.dp, vertical = 14.dp)
            ) {
                Text(
                    text = strings.clearAllLocalDataAction,
                    color = CrimsonKillSwitch,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

@Composable
private fun SectionCard(
    title: String,
    content: @Composable () -> Unit
) {
    val scheme = LocalAnonGramScheme.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(scheme.card)
            .border(0.7.dp, scheme.islandBorder, RoundedCornerShape(22.dp))
            .padding(top = 10.dp, bottom = 4.dp)
    ) {
        Text(
            text = title,
            color = scheme.accent,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
        )
        content()
    }
}

@Composable
private fun SplitToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onRowClick: () -> Unit,
    onCheckedChange: (Boolean) -> Unit
) {
    val scheme = LocalAnonGramScheme.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onRowClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, color = scheme.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            Text(text = subtitle, color = scheme.textSecondary, fontSize = 12.5.sp)
        }
        Spacer(modifier = Modifier.width(8.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = scheme.onAccent,
                checkedTrackColor = scheme.accent,
                uncheckedThumbColor = scheme.textMuted,
                uncheckedTrackColor = scheme.surface
            )
        )
    }
}
