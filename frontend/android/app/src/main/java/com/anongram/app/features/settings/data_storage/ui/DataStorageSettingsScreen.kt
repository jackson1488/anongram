package com.anongram.app.features.settings.data_storage.ui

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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.theme.CrimsonKillSwitch
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.features.settings.data_storage.data.AutoDownloadPreferences
import com.anongram.app.features.settings.data_storage.data.StorageStats
import com.anongram.app.features.settings.data_storage.data.StorageUsageManager
import com.anongram.app.features.settings.data_storage.i18n.DataStorageI18n
import com.anongram.app.features.settings.data_storage.ui.components.StorageUsageCard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Экран «Данные и память» (`features/settings/data_storage/`).
 */
@Composable
fun DataStorageSettingsScreen(
    onBack: () -> Unit,
    allowClearAllLocalData: Boolean = false,
    onAllLocalDataCleared: () -> Unit = {}
) {
    val context = LocalContext.current
    val scheme = LocalAnonGramScheme.current
    val scope = rememberCoroutineScope()
    val strings = DataStorageI18n.current

    var stats by remember { mutableStateOf(StorageStats(cacheBytes = 0L, dataBytes = 0L)) }
    var isConfirmClearAllOpen by remember { mutableStateOf(false) }
    var selectedNetTab by remember { mutableIntStateOf(0) } // 0 = Wi-Fi, 1 = Cellular
    val autoSettings by AutoDownloadPreferences.state.collectAsState()

    LaunchedEffect(Unit) {
        AutoDownloadPreferences.ensureLoaded(context)
        stats = withContext(Dispatchers.IO) {
            StorageUsageManager.calculateUsage(context)
        }
    }

    com.anongram.app.features.settings.common.ui.SettingsGlassScaffold(
        title = strings.title,
        onBack = onBack
    ) {
        StorageUsageCard(
            stats = stats,
            onClearCache = {
                scope.launch {
                    stats = withContext(Dispatchers.IO) {
                        StorageUsageManager.clearCache(context)
                    }
                    Toast.makeText(
                        context,
                        strings.cacheClearedToast,
                        Toast.LENGTH_SHORT
                    ).show()
                }
            },
            onClearAllData = if (allowClearAllLocalData) {
                { isConfirmClearAllOpen = true }
            } else null
        )

        Spacer(modifier = Modifier.height(14.dp))

        // Карточка настраиваемой автозагрузки медиа (Wi-Fi / Мобильная сеть)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(scheme.card)
                .border(0.7.dp, scheme.islandBorder, RoundedCornerShape(22.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = strings.autoDownloadTitle,
                color = scheme.textPrimary,
                fontSize = 15.5.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = strings.autoDownloadSubtitle,
                color = scheme.textSecondary,
                fontSize = 12.sp,
                lineHeight = 16.sp
            )

            // Капсульный переключатель Wi-Fi / Мобильная сеть
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(scheme.surface)
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                listOf(strings.wifiTab, strings.cellularTab).forEachIndexed { idx, label ->
                    val active = selectedNetTab == idx
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(18.dp))
                            .background(if (active) scheme.accent else scheme.surface)
                            .clickable { selectedNetTab = idx }
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = label,
                            color = if (active) scheme.onAccent else scheme.textSecondary,
                            fontSize = 12.5.sp,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                            maxLines = 1
                        )
                    }
                }
            }

            val isWifi = selectedNetTab == 0
            val photosChecked = if (isWifi) autoSettings.wifiPhotos else autoSettings.cellularPhotos
            val videosChecked = if (isWifi) autoSettings.wifiVideos else autoSettings.cellularVideos
            val voiceChecked = if (isWifi) autoSettings.wifiVoiceAndCircles else autoSettings.cellularVoiceAndCircles
            val filesChecked = if (isWifi) autoSettings.wifiFiles else autoSettings.cellularFiles
            val maxSizeMb = if (isWifi) autoSettings.wifiMaxSizeMb else autoSettings.cellularMaxSizeMb

            AutoDownloadToggleRow(
                label = strings.photosLabel,
                checked = photosChecked,
                onCheckedChange = { checked ->
                    AutoDownloadPreferences.update(context) { cur ->
                        if (isWifi) cur.copy(wifiPhotos = checked) else cur.copy(cellularPhotos = checked)
                    }
                }
            )
            HorizontalDivider(color = scheme.divider, thickness = 0.6.dp)
            AutoDownloadToggleRow(
                label = strings.videosLabel,
                checked = videosChecked,
                onCheckedChange = { checked ->
                    AutoDownloadPreferences.update(context) { cur ->
                        if (isWifi) cur.copy(wifiVideos = checked) else cur.copy(cellularVideos = checked)
                    }
                }
            )
            HorizontalDivider(color = scheme.divider, thickness = 0.6.dp)
            AutoDownloadToggleRow(
                label = strings.voiceCirclesLabel,
                checked = voiceChecked,
                onCheckedChange = { checked ->
                    AutoDownloadPreferences.update(context) { cur ->
                        if (isWifi) cur.copy(wifiVoiceAndCircles = checked) else cur.copy(cellularVoiceAndCircles = checked)
                    }
                }
            )
            HorizontalDivider(color = scheme.divider, thickness = 0.6.dp)
            AutoDownloadToggleRow(
                label = strings.filesMusicLabel,
                checked = filesChecked,
                onCheckedChange = { checked ->
                    AutoDownloadPreferences.update(context) { cur ->
                        if (isWifi) cur.copy(wifiFiles = checked) else cur.copy(cellularFiles = checked)
                    }
                }
            )

            HorizontalDivider(color = scheme.divider, thickness = 0.6.dp)
            Text(
                text = strings.maxFileSizeLabel,
                color = scheme.textSecondary,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf(2, 5, 10, 25).forEach { mb ->
                    val active = maxSizeMb == mb
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(20.dp))
                            .background(if (active) scheme.accent else scheme.surface)
                            .border(
                                width = 0.8.dp,
                                color = if (active) scheme.accent else scheme.cardBorder,
                                shape = RoundedCornerShape(20.dp)
                            )
                            .clickable {
                                AutoDownloadPreferences.update(context) { cur ->
                                    if (isWifi) cur.copy(wifiMaxSizeMb = mb) else cur.copy(cellularMaxSizeMb = mb)
                                }
                            }
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "$mb ${strings.mbUnit}",
                            color = if (active) scheme.onAccent else scheme.textPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }

            HorizontalDivider(color = scheme.divider, thickness = 0.6.dp)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                    Text(
                        text = strings.avatarsLabel,
                        color = scheme.textPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = strings.avatarsSubtitle,
                        color = scheme.textSecondary,
                        fontSize = 11.5.sp
                    )
                }
                Switch(
                    checked = autoSettings.autoDownloadAvatars,
                    onCheckedChange = { checked ->
                        AutoDownloadPreferences.update(context) { it.copy(autoDownloadAvatars = checked) }
                    },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = scheme.onAccent,
                        checkedTrackColor = scheme.accent,
                        uncheckedThumbColor = scheme.textMuted,
                        uncheckedTrackColor = scheme.surface
                    )
                )
            }

            Text(
                text = strings.ephemeralNote,
                color = scheme.textMuted,
                fontSize = 11.5.sp,
                lineHeight = 15.sp
            )
        }
    }

    if (isConfirmClearAllOpen) {
        AlertDialog(
            onDismissRequest = { isConfirmClearAllOpen = false },
            containerColor = scheme.card,
            titleContentColor = scheme.textPrimary,
            textContentColor = scheme.textSecondary,
            shape = RoundedCornerShape(24.dp),
            title = {
                Text(
                    text = strings.confirmClearTitle,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(text = strings.confirmClearBody)
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        isConfirmClearAllOpen = false
                        scope.launch {
                            stats = withContext(Dispatchers.IO) {
                                StorageUsageManager.clearAllLocalData(context)
                            }
                            Toast.makeText(
                                context,
                                strings.localDataClearedToast,
                                Toast.LENGTH_SHORT
                            ).show()
                            onAllLocalDataCleared()
                        }
                    },
                    shape = RoundedCornerShape(20.dp),
                    colors = ButtonDefaults.textButtonColors(contentColor = CrimsonKillSwitch)
                ) {
                    Text(strings.confirmClearButton, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { isConfirmClearAllOpen = false },
                    shape = RoundedCornerShape(20.dp),
                    colors = ButtonDefaults.textButtonColors(contentColor = scheme.textPrimary)
                ) {
                    Text(strings.cancelButton)
                }
            }
        )
    }
}

@Composable
private fun AutoDownloadToggleRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    val scheme = LocalAnonGramScheme.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            color = scheme.textPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium
        )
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
