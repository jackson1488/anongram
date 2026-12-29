package com.anongram.app.features.settings.data_storage.ui.traffic

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.i18n.AppLanguage
import com.anongram.app.core.i18n.LanguageSettingsStore
import com.anongram.app.core.theme.CrimsonKillSwitch
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.features.settings.common.ui.SettingsGlassScaffold
import com.anongram.app.features.settings.data_storage.data.NetworkTrafficTracker
import com.anongram.app.features.settings.data_storage.data.StorageUsageManager
import com.anongram.app.features.settings.data_storage.data.TrafficCategory
import com.anongram.app.features.settings.data_storage.data.TrafficNetworkScope
import com.anongram.app.features.settings.data_storage.i18n.DataStorageI18n
import com.anongram.app.features.settings.data_storage.ui.components.DonutSegment
import com.anongram.app.features.settings.data_storage.ui.components.StorageDonutChart
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Экран «Использование трафика» (Весь / Мобильный / Wi-Fi — без Роуминга).
 */
@Composable
fun TrafficUsageScreen(
    onBack: () -> Unit,
    onOpenAutoDownload: (isWifi: Boolean) -> Unit
) {
    val context = LocalContext.current
    val scheme = LocalAnonGramScheme.current
    val strings = DataStorageI18n.current
    val lang by LanguageSettingsStore.language.collectAsState()
    val isRu = lang == AppLanguage.RU

    val snapshot by NetworkTrafficTracker.snapshot.collectAsState()
    var activeScope by remember { mutableStateOf(TrafficNetworkScope.ALL) }
    var expandedCat by remember { mutableStateOf<TrafficCategory?>(null) }

    LaunchedEffect(Unit) {
        NetworkTrafficTracker.ensureLoaded(context)
    }

    val breakdown = remember(snapshot, activeScope) { snapshot.breakdownFor(activeScope) }
    val totalBytes = remember(breakdown) { breakdown.values.sumOf { it.totalBytes } }
    val totalSent = remember(breakdown) { breakdown.values.sumOf { it.sentBytes } }
    val totalReceived = remember(breakdown) { breakdown.values.sumOf { it.receivedBytes } }
    val sinceFormatted = remember(snapshot.sinceEpochMs, isRu) {
        val locale = if (isRu) Locale("ru") else Locale.US
        SimpleDateFormat("dd MMM yyyy, HH:mm", locale).format(Date(snapshot.sinceEpochMs))
    }

    val catColors = remember(scheme.accent) {
        mapOf(
            TrafficCategory.VIDEO to Color(0xFF4BA3FA),
            TrafficCategory.MODULES to Color(0xFF00ACC1),
            TrafficCategory.TINY_ASR to scheme.accent,
            TrafficCategory.FILES to Color(0xFF42C767),
            TrafficCategory.MUSIC to Color(0xFFE95866),
            TrafficCategory.MESSAGES to Color(0xFFF5A623),
            TrafficCategory.PHOTOS to Color(0xFF3E8EF7),
            TrafficCategory.VOICE to Color(0xFF9C72F8)
        )
    }

    val formattedTotal = StorageUsageManager.formatSize(totalBytes, isRu)
    val totalParts = formattedTotal.split(" ")

    SettingsGlassScaffold(
        title = strings.trafficUsageTitle,
        onBack = onBack
    ) {
        // 3 вкладки (Весь / Мобильный / Wi-Fi) — без Роуминга
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(scheme.card)
                .border(0.7.dp, scheme.islandBorder, RoundedCornerShape(22.dp))
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            listOf(
                TrafficNetworkScope.ALL to strings.trafficAllTab,
                TrafficNetworkScope.MOBILE to strings.trafficMobileTab,
                TrafficNetworkScope.WIFI to strings.trafficWifiTab
            ).forEach { (scope, label) ->
                val active = activeScope == scope
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(18.dp))
                        .background(if (active) scheme.accent.copy(alpha = 0.24f) else Color.Transparent)
                        .clickable { activeScope = scope }
                        .padding(vertical = 8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = label,
                        color = if (active) scheme.accent else scheme.textSecondary,
                        fontSize = 13.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(18.dp))

        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            StorageDonutChart(
                segments = TrafficCategory.entries.map { cat ->
                    DonutSegment(
                        value = breakdown[cat]?.totalBytes ?: 0L,
                        color = catColors[cat] ?: scheme.accent
                    )
                },
                centerValue = totalParts.firstOrNull().orEmpty(),
                centerUnit = totalParts.getOrNull(1).orEmpty()
            )
        }

        Spacer(modifier = Modifier.height(10.dp))
        Text(
            text = strings.trafficSinceCaption(sinceFormatted),
            color = scheme.textMuted,
            fontSize = 12.sp,
            modifier = Modifier.align(Alignment.CenterHorizontally)
        )

        Spacer(modifier = Modifier.height(14.dp))

        // Категории трафика
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(scheme.card)
                .border(0.7.dp, scheme.islandBorder, RoundedCornerShape(22.dp))
        ) {
            val ordered = TrafficCategory.entries.sortedByDescending { breakdown[it]?.totalBytes ?: 0L }
            ordered.forEachIndexed { idx, cat ->
                val counter = breakdown[cat] ?: return@forEachIndexed
                val pct = if (totalBytes > 0L) ((counter.totalBytes * 100L) / totalBytes).toInt() else 0
                val pctText = if (counter.totalBytes > 0L && pct == 0) "<1%" else "$pct%"
                val isExp = expandedCat == cat
                val icon = when (cat) {
                    TrafficCategory.VIDEO -> Icons.Outlined.Videocam
                    TrafficCategory.MODULES -> Icons.Outlined.Extension
                    TrafficCategory.TINY_ASR -> Icons.Outlined.Mic
                    TrafficCategory.FILES -> Icons.Outlined.Description
                    TrafficCategory.MUSIC -> Icons.Outlined.MusicNote
                    TrafficCategory.MESSAGES -> Icons.Outlined.ChatBubbleOutline
                    TrafficCategory.PHOTOS -> Icons.Outlined.Image
                    TrafficCategory.VOICE -> Icons.Outlined.Mic
                }
                val badgeColor = catColors[cat] ?: scheme.accent

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { expandedCat = if (isExp) null else cat }
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(badgeColor.copy(alpha = 0.22f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = icon,
                                contentDescription = null,
                                tint = badgeColor,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Text(
                            text = strings.trafficCatLabel(cat),
                            color = scheme.textPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = pctText,
                            color = scheme.textMuted,
                            fontSize = 12.5.sp
                        )
                        Icon(
                            imageVector = if (isExp) Icons.Outlined.KeyboardArrowUp else Icons.Outlined.KeyboardArrowDown,
                            contentDescription = null,
                            tint = scheme.textMuted,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.weight(1f))
                        Text(
                            text = StorageUsageManager.formatSize(counter.totalBytes, isRu),
                            color = scheme.accent,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    AnimatedVisibility(visible = isExp) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 46.dp, top = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(18.dp)
                        ) {
                            Text(
                                text = "${strings.sentLabel}: ${StorageUsageManager.formatSize(counter.sentBytes, isRu)}",
                                color = scheme.textSecondary,
                                fontSize = 12.sp
                            )
                            Text(
                                text = "${strings.receivedLabel}: ${StorageUsageManager.formatSize(counter.receivedBytes, isRu)}",
                                color = scheme.textSecondary,
                                fontSize = 12.sp
                            )
                        }
                    }
                }
                if (idx < ordered.lastIndex) {
                    HorizontalDivider(color = scheme.divider, thickness = 0.6.dp, modifier = Modifier.padding(start = 62.dp))
                }
            }
        }

        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = strings.tapRowForDetailsNote,
            color = scheme.textMuted,
            fontSize = 11.5.sp,
            modifier = Modifier.padding(horizontal = 8.dp)
        )

        Spacer(modifier = Modifier.height(14.dp))

        // Общий расход трафика
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(scheme.card)
                .border(0.7.dp, scheme.islandBorder, RoundedCornerShape(22.dp))
                .padding(vertical = 10.dp)
        ) {
            Text(
                text = strings.totalTrafficSection,
                color = scheme.accent,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF3E8EF7).copy(alpha = 0.22f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Outlined.ArrowUpward, contentDescription = null, tint = Color(0xFF3E8EF7), modifier = Modifier.size(18.dp))
                }
                Spacer(modifier = Modifier.width(12.dp))
                Text(strings.sentLabel, color = scheme.textPrimary, fontSize = 15.sp, modifier = Modifier.weight(1f))
                Text(StorageUsageManager.formatSize(totalSent, isRu), color = scheme.accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }
            HorizontalDivider(color = scheme.divider, thickness = 0.6.dp, modifier = Modifier.padding(start = 60.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF42C767).copy(alpha = 0.22f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Outlined.ArrowDownward, contentDescription = null, tint = Color(0xFF42C767), modifier = Modifier.size(18.dp))
                }
                Spacer(modifier = Modifier.width(12.dp))
                Text(strings.receivedLabel, color = scheme.textPrimary, fontSize = 15.sp, modifier = Modifier.weight(1f))
                Text(StorageUsageManager.formatSize(totalReceived, isRu), color = scheme.accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        if (activeScope == TrafficNetworkScope.ALL) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(scheme.card)
                    .border(0.7.dp, scheme.islandBorder, RoundedCornerShape(22.dp))
                    .clickable {
                        NetworkTrafficTracker.reset(context)
                        com.anongram.app.core.ui.AnonToastController.show(strings.statsResetToast)
                    }
                    .padding(horizontal = 16.dp, vertical = 14.dp)
            ) {
                Text(
                    text = strings.resetStatsAction,
                    color = CrimsonKillSwitch,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(scheme.card)
                    .border(0.7.dp, scheme.islandBorder, RoundedCornerShape(22.dp))
                    .clickable { onOpenAutoDownload(activeScope == TrafficNetworkScope.WIFI) }
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(scheme.accent.copy(alpha = 0.20f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Outlined.Tune, contentDescription = null, tint = scheme.accent, modifier = Modifier.size(18.dp))
                }
                Spacer(modifier = Modifier.width(12.dp))
                Text(
                    text = strings.autoDownloadSettingsAction,
                    color = scheme.textPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }
    }
}
