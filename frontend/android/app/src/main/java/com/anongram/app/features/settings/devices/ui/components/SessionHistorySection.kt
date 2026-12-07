package com.anongram.app.features.settings.devices.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.i18n.AppLanguage
import com.anongram.app.core.i18n.LanguageSettingsStore
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.SwipeDismissBottomSheetContainer
import com.anongram.app.features.qr.ui.platformIcon
import com.anongram.app.features.settings.devices.i18n.DevicesI18n
import com.anongram.app.features.transfer.offline.domain.SessionHistoryEntry
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/**
 * Секция «История сеансов» в экране «Устройства»:
 * - Показывает завершённые и ожидающие оффлайн-отзыва сеансы;
 * - Обычный тап открывает карточку устройства с полным анализом (начало, конец, длительность, способ входа);
 * - Долгое нажатие включает режим множественного выбора (с ✕ слева сверху и тематической корзиной справа сверху).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SessionHistorySection(
    entries: List<SessionHistoryEntry>,
    selectedIds: Set<String>,
    onToggleSelect: (String) -> Unit,
    onOpenDetail: (SessionHistoryEntry) -> Unit,
    modifier: Modifier = Modifier
) {
    val scheme = LocalAnonGramScheme.current
    val strings = DevicesI18n.current
    val haptic = LocalHapticFeedback.current
    val isSelectionMode = selectedIds.isNotEmpty()

    Column(modifier = modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(scheme.card)
                .border(1.dp, scheme.cardBorder, RoundedCornerShape(22.dp))
                .padding(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = strings.sessionHistorySection,
                    color = scheme.accent,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Icon(
                    imageVector = Icons.Outlined.History,
                    contentDescription = null,
                    tint = scheme.textMuted,
                    modifier = Modifier.size(18.dp)
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            if (entries.isEmpty()) {
                Text(
                    text = strings.sessionHistoryEmpty,
                    color = scheme.textSecondary,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(vertical = 8.dp)
                )
            } else {
                entries.forEachIndexed { idx, entry ->
                    val isSelected = entry.id in selectedIds
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(
                                if (isSelected) scheme.accent.copy(alpha = 0.14f)
                                else scheme.card
                            )
                            .combinedClickable(
                                onClick = {
                                    if (isSelectionMode) {
                                        onToggleSelect(entry.id)
                                    } else {
                                        onOpenDetail(entry)
                                    }
                                },
                                onLongClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    onToggleSelect(entry.id)
                                }
                            )
                            .padding(vertical = 8.dp, horizontal = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(42.dp)
                                .clip(CircleShape)
                                .background(
                                    if (isSelected) scheme.accent
                                    else scheme.surface
                                )
                                .border(
                                    width = 1.dp,
                                    color = if (isSelected) scheme.accent else scheme.divider,
                                    shape = CircleShape
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (isSelected) Icons.Rounded.Check else platformIcon(entry.platform),
                                contentDescription = entry.platform,
                                tint = if (isSelected) scheme.onAccent else scheme.textSecondary,
                                modifier = Modifier.size(20.dp)
                            )
                        }

                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = entry.deviceName,
                                color = scheme.textPrimary,
                                fontSize = 14.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = if (entry.pendingOfflineRevoke) {
                                    strings.sessionHistoryStatusPendingOffline
                                } else {
                                    strings.sessionHistoryStatusRevoked
                                },
                                color = if (entry.pendingOfflineRevoke) scheme.accent else scheme.textSecondary,
                                fontSize = 12.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${formatShortDateTime(entry.startedAtSec)} → ${formatShortDateTime(entry.endedAtSec)}",
                                color = scheme.textMuted,
                                fontSize = 11.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    if (idx < entries.lastIndex) {
                        HorizontalDivider(
                            modifier = Modifier.padding(start = 54.dp),
                            color = scheme.divider,
                            thickness = 0.5.dp
                        )
                    }
                }
            }
        }

        if (entries.isNotEmpty()) {
            Text(
                text = strings.sessionHistoryHint,
                color = scheme.textMuted,
                fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
            )
        }
    }
}

/**
 * Детальная карточка записи из «Истории сеансов»:
 * - Все данные устройства (имя, платформа, версия приложения, ID);
 * - Блок «Анализ сеанса» (точное время начала, время завершения, длительность, способ входа, кем добавлено, статус).
 */
@Composable
fun SessionHistoryDetailSheet(
    entry: SessionHistoryEntry,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val scheme = LocalAnonGramScheme.current
    val strings = DevicesI18n.current
    val lang by LanguageSettingsStore.language.collectAsState()

    val methodLabel = when (entry.linkMethod.lowercase()) {
        "wifi_direct" -> strings.linkMethodWifiDirect
        "lan" -> strings.linkMethodLan
        "bluetooth" -> strings.linkMethodBluetooth
        else -> strings.linkMethodQr
    }

    SwipeDismissBottomSheetContainer(
        onDismiss = onDismiss,
        maxHeight = 580.dp,
        modifier = modifier
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(58.dp)
                    .clip(CircleShape)
                    .background(scheme.accent.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = platformIcon(entry.platform),
                    contentDescription = entry.platform,
                    tint = scheme.accent,
                    modifier = Modifier.size(28.dp)
                )
            }

            Text(
                text = entry.deviceName,
                color = scheme.textPrimary,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )

            Text(
                text = entry.appVersion.ifBlank {
                    "AnonGram ${entry.platform.replaceFirstChar { it.uppercase() }}"
                },
                color = scheme.textSecondary,
                fontSize = 13.sp
            )

            // Карточка анализа сеанса
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .background(scheme.card)
                    .border(1.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Schedule,
                        contentDescription = null,
                        tint = scheme.accent,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = strings.sessionHistoryAnalysisTitle,
                        color = scheme.accent,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                HistoryMetricRow(
                    label = strings.sessionHistoryStartedAt,
                    value = formatFullDateTime(entry.startedAtSec)
                )
                HorizontalDivider(color = scheme.divider, thickness = 0.5.dp)

                HistoryMetricRow(
                    label = strings.sessionHistoryEndedAt,
                    value = formatFullDateTime(entry.endedAtSec)
                )
                HorizontalDivider(color = scheme.divider, thickness = 0.5.dp)

                HistoryMetricRow(
                    label = strings.sessionHistoryDuration,
                    value = formatDuration(entry.durationSec, lang)
                )
                HorizontalDivider(color = scheme.divider, thickness = 0.5.dp)

                HistoryMetricRow(
                    label = strings.sessionHistoryLinkMethod,
                    value = methodLabel
                )
                HorizontalDivider(color = scheme.divider, thickness = 0.5.dp)

                HistoryMetricRow(
                    label = strings.sessionHistoryAddedBy,
                    value = entry.addedByDeviceName.ifBlank { strings.masterDeviceLabel }
                )
                HorizontalDivider(color = scheme.divider, thickness = 0.5.dp)

                HistoryMetricRow(
                    label = strings.sessionHistoryStatusLabel,
                    value = if (entry.pendingOfflineRevoke) {
                        strings.sessionHistoryStatusPendingOffline
                    } else {
                        strings.sessionHistoryStatusRevoked
                    },
                    highlight = entry.pendingOfflineRevoke
                )
            }

            Spacer(modifier = Modifier.height(6.dp))
        }
    }
}

@Composable
private fun HistoryMetricRow(
    label: String,
    value: String,
    highlight: Boolean = false
) {
    val scheme = LocalAnonGramScheme.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            color = scheme.textMuted,
            fontSize = 13.sp
        )
        Text(
            text = value,
            color = if (highlight) scheme.accent else scheme.textPrimary,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.End,
            modifier = Modifier.padding(start = 12.dp)
        )
    }
}

private fun formatShortDateTime(epochSec: Long): String {
    if (epochSec <= 0L) return "—"
    return DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, Locale.getDefault())
        .format(Date(epochSec * 1000L))
}

private fun formatFullDateTime(epochSec: Long): String {
    if (epochSec <= 0L) return "—"
    return DateFormat.getDateTimeInstance(DateFormat.LONG, DateFormat.SHORT, Locale.getDefault())
        .format(Date(epochSec * 1000L))
}

private fun formatDuration(durationSec: Long, lang: AppLanguage): String {
    val sec = durationSec.coerceAtLeast(0L)
    val days = sec / 86_400L
    val hours = (sec % 86_400L) / 3_600L
    val mins = (sec % 3_600L) / 60L
    val remSec = sec % 60L
    val isRu = lang == AppLanguage.RU
    return buildString {
        if (days > 0L) append(if (isRu) "${days} д. " else "${days}d ")
        if (hours > 0L) append(if (isRu) "${hours} ч. " else "${hours}h ")
        if (mins > 0L) append(if (isRu) "${mins} мин." else "${mins}m")
        if (isEmpty()) append(if (isRu) "${remSec} сек." else "${remSec}s")
    }.trim()
}
