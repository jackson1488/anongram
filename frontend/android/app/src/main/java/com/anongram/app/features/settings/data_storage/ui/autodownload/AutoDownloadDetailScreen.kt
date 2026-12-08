package com.anongram.app.features.settings.data_storage.ui.autodownload

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.features.settings.common.ui.SettingsGlassScaffold
import com.anongram.app.features.settings.data_storage.data.AutoDownloadPreferences
import com.anongram.app.features.settings.data_storage.i18n.DataStorageI18n
import kotlin.math.roundToInt

/**
 * Детальный экран автозагрузки медиа («Через Wi-Fi» / «Через мобильную сеть»).
 */
@Composable
fun AutoDownloadDetailScreen(
    isWifi: Boolean,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scheme = LocalAnonGramScheme.current
    val strings = DataStorageI18n.current
    val settings by AutoDownloadPreferences.state.collectAsState()

    val masterOn = if (isWifi) settings.wifiEnabled else settings.cellularEnabled
    val preset = if (isWifi) settings.wifiPreset else settings.cellularPreset
    val photosOn = if (isWifi) settings.wifiPhotos else settings.cellularPhotos
    val videosOn = if (isWifi) settings.wifiVideos else settings.cellularVideos
    val filesOn = if (isWifi) settings.wifiFiles else settings.cellularFiles
    val voiceOn = if (isWifi) settings.wifiVoiceAndCircles else settings.cellularVoiceAndCircles
    val maxFileMb = (if (isWifi) settings.wifiMaxSizeMb else settings.cellularMaxSizeMb).coerceIn(1, 512)

    SettingsGlassScaffold(
        title = if (isWifi) strings.viaWifiTitle else strings.viaMobileTitle,
        onBack = onBack
    ) {
        // Верхняя акцентная плашка-переключатель «Загружать автоматически»
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(if (masterOn) scheme.accent.copy(alpha = 0.28f) else scheme.card)
                .border(0.8.dp, if (masterOn) scheme.accent.copy(alpha = 0.55f) else scheme.islandBorder, RoundedCornerShape(22.dp))
                .clickable {
                    AutoDownloadPreferences.update(context) { cur ->
                        if (isWifi) cur.copy(wifiEnabled = !masterOn) else cur.copy(cellularEnabled = !masterOn)
                    }
                }
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = strings.autoDownloadMasterToggle,
                color = scheme.textPrimary,
                fontSize = 15.5.sp,
                fontWeight = FontWeight.SemiBold
            )
            Switch(
                checked = masterOn,
                onCheckedChange = { checked ->
                    AutoDownloadPreferences.update(context) { cur ->
                        if (isWifi) cur.copy(wifiEnabled = checked) else cur.copy(cellularEnabled = checked)
                    }
                },
                colors = SwitchDefaults.colors(
                    checkedThumbColor = scheme.onAccent,
                    checkedTrackColor = scheme.accent,
                    uncheckedThumbColor = scheme.textMuted,
                    uncheckedTrackColor = scheme.surface
                )
            )
        }

        Spacer(modifier = Modifier.height(14.dp))

        // Карточка «Расход трафика» (Низкий / Средний / Высокий)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(scheme.card)
                .border(0.7.dp, scheme.islandBorder, RoundedCornerShape(22.dp))
                .padding(16.dp)
        ) {
            Text(
                text = strings.dataUsagePresetTitle,
                color = scheme.accent,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(modifier = Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = strings.presetLow,
                    color = if (preset == 0) scheme.accent else scheme.textSecondary,
                    fontSize = 13.sp,
                    fontWeight = if (preset == 0) FontWeight.SemiBold else FontWeight.Normal
                )
                Text(
                    text = strings.presetMedium,
                    color = if (preset == 1) scheme.accent else scheme.textSecondary,
                    fontSize = 13.sp,
                    fontWeight = if (preset == 1) FontWeight.SemiBold else FontWeight.Normal
                )
                Text(
                    text = strings.presetHigh,
                    color = if (preset == 2) scheme.accent else scheme.textSecondary,
                    fontSize = 13.sp,
                    fontWeight = if (preset == 2) FontWeight.SemiBold else FontWeight.Normal
                )
            }
            Slider(
                value = preset.toFloat(),
                onValueChange = { v ->
                    AutoDownloadPreferences.applyPreset(context, isWifi, v.roundToInt())
                },
                valueRange = 0f..2f,
                steps = 1,
                enabled = masterOn,
                colors = SliderDefaults.colors(
                    thumbColor = scheme.accent,
                    activeTrackColor = scheme.accent,
                    inactiveTrackColor = scheme.surface
                )
            )
        }

        Spacer(modifier = Modifier.height(14.dp))

        // Карточка «Максимальный размер одного файла» (1..512 МБ)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(scheme.card)
                .border(0.7.dp, scheme.islandBorder, RoundedCornerShape(22.dp))
                .padding(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = strings.maxFileSizeTitle,
                    color = scheme.accent,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = strings.maxFileSizeUpToMb(maxFileMb),
                    color = scheme.textPrimary,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(scheme.surface)
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(text = "1 MB", color = scheme.textMuted, fontSize = 11.5.sp)
                Text(text = "512 MB", color = scheme.textMuted, fontSize = 11.5.sp)
            }
            Slider(
                value = maxFileMb.toFloat(),
                onValueChange = { v ->
                    AutoDownloadPreferences.setMaxFileSizeMb(context, isWifi, v.roundToInt())
                },
                valueRange = 1f..512f,
                enabled = masterOn,
                colors = SliderDefaults.colors(
                    thumbColor = scheme.accent,
                    activeTrackColor = scheme.accent,
                    inactiveTrackColor = scheme.surface
                )
            )
        }

        Spacer(modifier = Modifier.height(14.dp))

        // Карточка «Загружать мультимедиа»
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(scheme.card)
                .border(0.7.dp, scheme.islandBorder, RoundedCornerShape(22.dp))
                .padding(vertical = 10.dp)
        ) {
            Text(
                text = strings.downloadMediaSection,
                color = scheme.accent,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
            )

            MediaTypeSwitchRow(
                title = strings.photosLabel,
                subtitle = if (photosOn && masterOn) strings.enabledAllChats else strings.disabledLabel,
                checked = photosOn,
                enabled = masterOn,
                onCheckedChange = { checked ->
                    AutoDownloadPreferences.update(context) { cur ->
                        if (isWifi) cur.copy(wifiPhotos = checked) else cur.copy(cellularPhotos = checked)
                    }
                }
            )
            HorizontalDivider(color = scheme.divider, thickness = 0.6.dp, modifier = Modifier.padding(horizontal = 16.dp))
            MediaTypeSwitchRow(
                title = strings.videosLabel,
                subtitle = if (videosOn && masterOn) strings.enabledAllChats else strings.disabledLabel,
                checked = videosOn,
                enabled = masterOn,
                onCheckedChange = { checked ->
                    AutoDownloadPreferences.update(context) { cur ->
                        if (isWifi) cur.copy(wifiVideos = checked) else cur.copy(cellularVideos = checked)
                    }
                }
            )
            HorizontalDivider(color = scheme.divider, thickness = 0.6.dp, modifier = Modifier.padding(horizontal = 16.dp))
            MediaTypeSwitchRow(
                title = strings.filesLabel,
                subtitle = if (filesOn && masterOn) strings.enabledAllChats else strings.disabledLabel,
                checked = filesOn,
                enabled = masterOn,
                onCheckedChange = { checked ->
                    AutoDownloadPreferences.update(context) { cur ->
                        if (isWifi) cur.copy(wifiFiles = checked) else cur.copy(cellularFiles = checked)
                    }
                }
            )
            HorizontalDivider(color = scheme.divider, thickness = 0.6.dp, modifier = Modifier.padding(horizontal = 16.dp))
            MediaTypeSwitchRow(
                title = strings.voiceAndCirclesLabel,
                subtitle = if (voiceOn && masterOn) strings.enabledAllChats else strings.disabledLabel,
                checked = voiceOn,
                enabled = masterOn,
                onCheckedChange = { checked ->
                    AutoDownloadPreferences.update(context) { cur ->
                        if (isWifi) cur.copy(wifiVoiceAndCircles = checked) else cur.copy(cellularVoiceAndCircles = checked)
                    }
                }
            )
        }

        Spacer(modifier = Modifier.height(10.dp))
        Text(
            text = "${strings.localAccountOnlyNote}\n${strings.voiceAlwaysAutoNote}",
            color = scheme.textMuted,
            fontSize = 12.sp,
            lineHeight = 16.sp,
            modifier = Modifier.padding(horizontal = 8.dp)
        )
    }
}

@Composable
private fun MediaTypeSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    val scheme = LocalAnonGramScheme.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled) { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = if (enabled) scheme.textPrimary else scheme.textMuted,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = subtitle,
                color = scheme.textSecondary,
                fontSize = 12.sp
            )
        }
        Switch(
            checked = checked,
            enabled = enabled,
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
