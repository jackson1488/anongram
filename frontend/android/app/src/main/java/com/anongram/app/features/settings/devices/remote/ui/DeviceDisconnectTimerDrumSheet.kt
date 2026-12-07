package com.anongram.app.features.settings.devices.remote.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.i18n.AppLanguage
import com.anongram.app.core.i18n.LanguageSettingsStore
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.SwipeDismissBottomSheetContainer
import com.anongram.app.features.settings.devices.remote.domain.DeviceRemotePolicy
import com.anongram.app.features.settings.devices.remote.i18n.RemoteControlI18n
import androidx.compose.runtime.collectAsState
import kotlin.math.abs

/**
 * 4-колонный бесконечный зацикленный барабан кастомного таймера отключения
 * конкретного связанного устройства (максимум 60 дней):
 * - День (`0..60`, зациклен по кругу)
 * - Час (`0..23`, зациклен по кругу)
 * - Минута (`0..59`, зациклен по кругу)
 * - Секунда (`0..59`, зациклен по кругу)
 */
@Composable
fun DeviceDisconnectTimerDrumSheet(
    initialRemainingSec: Long,
    onConfirmDurationSec: (Long) -> Unit,
    onDismiss: () -> Unit
) {
    val scheme = LocalAnonGramScheme.current
    val strings = RemoteControlI18n.current
    val lang by LanguageSettingsStore.language.collectAsState()

    val clampedInit = initialRemainingSec.coerceIn(0L, DeviceRemotePolicy.MAX_TIMER_SECONDS)
    var selDays by remember(clampedInit) { mutableIntStateOf((clampedInit / 86_400L).toInt().coerceIn(0, 60)) }
    var selHours by remember(clampedInit) { mutableIntStateOf(((clampedInit % 86_400L) / 3_600L).toInt().coerceIn(0, 23)) }
    var selMins by remember(clampedInit) { mutableIntStateOf(((clampedInit % 3_600L) / 60L).toInt().coerceIn(0, 59)) }
    var selSecs by remember(clampedInit) { mutableIntStateOf((clampedInit % 60L).toInt().coerceIn(0, 59)) }

    val effectiveDurationSec = remember(selDays, selHours, selMins, selSecs) {
        DeviceRemotePolicy.clampTimerDurationSec(selDays, selHours, selMins, selSecs)
    }

    SwipeDismissBottomSheetContainer(
        onDismiss = onDismiss,
        maxHeight = 470.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = strings.timerSheetTitle,
                color = scheme.textPrimary,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = strings.timerSheetSubtitle,
                color = scheme.textSecondary,
                fontSize = 12.5.sp,
                lineHeight = 17.sp,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(14.dp))

            // Заголовки 4 колонок: День | Час | Мин | Сек
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                WheelHeaderLabel(strings.timerColDay, Modifier.weight(1f))
                WheelHeaderLabel(strings.timerColHour, Modifier.weight(1f))
                WheelHeaderLabel(strings.timerColMin, Modifier.weight(1f))
                WheelHeaderLabel(strings.timerColSec, Modifier.weight(1f))
            }

            Spacer(modifier = Modifier.height(6.dp))

            // 4 бесконечных зацикленных барабана с общей центральной полосой подсветки
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(180.dp)
                    .clip(RoundedCornerShape(22.dp))
                    .background(scheme.card)
                    .border(1.dp, scheme.cardBorder, RoundedCornerShape(22.dp)),
                contentAlignment = Alignment.Center
            ) {
                // Полоса активной центральной строки
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp)
                        .height(44.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(scheme.accent.copy(alpha = 0.14f))
                        .border(1.dp, scheme.accent.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
                )

                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CyclicNumberWheel(
                        maxInclusive = DeviceRemotePolicy.MAX_TIMER_DAYS,
                        initialValue = selDays,
                        onValueChange = { selDays = it },
                        modifier = Modifier.weight(1f)
                    )
                    CyclicNumberWheel(
                        maxInclusive = 23,
                        initialValue = selHours,
                        onValueChange = { selHours = it },
                        modifier = Modifier.weight(1f)
                    )
                    CyclicNumberWheel(
                        maxInclusive = 59,
                        initialValue = selMins,
                        onValueChange = { selMins = it },
                        modifier = Modifier.weight(1f)
                    )
                    CyclicNumberWheel(
                        maxInclusive = 59,
                        initialValue = selSecs,
                        onValueChange = { selSecs = it },
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            Text(
                text = if (effectiveDurationSec > 0L) {
                    "${strings.timerRemainingPrefix}${formatCountdownShort(effectiveDurationSec, lang)}"
                } else {
                    strings.timerNotSet
                },
                color = if (effectiveDurationSec > 0L) scheme.accent else scheme.textMuted,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(14.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    shape = RoundedCornerShape(24.dp),
                    border = BorderStroke(1.dp, scheme.islandBorder),
                    modifier = Modifier
                        .weight(0.42f)
                        .height(48.dp)
                ) {
                    Text(
                        text = strings.timerCancelButton,
                        color = scheme.textPrimary,
                        fontWeight = FontWeight.Medium
                    )
                }
                Button(
                    onClick = { onConfirmDurationSec(effectiveDurationSec) },
                    enabled = effectiveDurationSec > 0L,
                    shape = RoundedCornerShape(24.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = scheme.accent,
                        contentColor = scheme.onAccent,
                        disabledContainerColor = scheme.surface,
                        disabledContentColor = scheme.textMuted
                    ),
                    modifier = Modifier
                        .weight(0.58f)
                        .height(48.dp)
                ) {
                    Text(
                        text = strings.timerSaveButton,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.5.sp
                    )
                }
            }
        }
    }
}

@Composable
private fun WheelHeaderLabel(text: String, modifier: Modifier = Modifier) {
    val scheme = LocalAnonGramScheme.current
    Text(
        text = text,
        color = scheme.textSecondary,
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        textAlign = TextAlign.Center,
        modifier = modifier
    )
}

/**
 * Бесконечный зацикленный барабан чисел `0..maxInclusive` с магнитным снапом и тактильным откликом.
 */
@Composable
private fun CyclicNumberWheel(
    maxInclusive: Int,
    initialValue: Int,
    onValueChange: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val scheme = LocalAnonGramScheme.current
    val haptic = LocalHapticFeedback.current
    val count = (maxInclusive + 1).coerceAtLeast(1)
    val startIndex = remember(count, initialValue) {
        val mid = (Int.MAX_VALUE / 2)
        val aligned = mid - (mid % count)
        aligned + initialValue.coerceIn(0, maxInclusive)
    }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = startIndex)
    val snapFling = rememberSnapFlingBehavior(lazyListState = listState)

    val centeredIndex by remember {
        derivedStateOf {
            val layout = listState.layoutInfo
            val viewportCenter = (layout.viewportStartOffset + layout.viewportEndOffset) / 2
            layout.visibleItemsInfo.minByOrNull { item ->
                abs((item.offset + item.size / 2) - viewportCenter)
            }?.index ?: startIndex
        }
    }

    var lastReported by remember { mutableIntStateOf(initialValue.coerceIn(0, maxInclusive)) }
    LaunchedEffect(centeredIndex) {
        val value = ((centeredIndex % count) + count) % count
        if (value != lastReported) {
            lastReported = value
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onValueChange(value)
        }
    }

    LazyColumn(
        state = listState,
        flingBehavior = snapFling,
        contentPadding = PaddingValues(vertical = 68.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier.height(180.dp)
    ) {
        items(Int.MAX_VALUE) { idx ->
            val num = ((idx % count) + count) % count
            val dist = abs(idx - centeredIndex)
            val isSelected = dist == 0
            val scale = when (dist) {
                0 -> 1.08f
                1 -> 0.90f
                else -> 0.78f
            }
            val alpha = when (dist) {
                0 -> 1f
                1 -> 0.56f
                else -> 0.28f
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp)
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        this.alpha = alpha
                    },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = num.toString().padStart(2, '0'),
                    color = if (isSelected) scheme.accent else scheme.textPrimary,
                    fontSize = if (isSelected) 20.sp else 16.sp,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

internal fun formatCountdownShort(remainingSec: Long, lang: AppLanguage): String {
    val sec = remainingSec.coerceAtLeast(0L)
    val d = sec / 86_400L
    val h = (sec % 86_400L) / 3_600L
    val m = (sec % 3_600L) / 60L
    val s = sec % 60L
    val isRu = lang == AppLanguage.RU
    return buildString {
        if (d > 0L) append(if (isRu) "${d}д " else "${d}d ")
        if (d > 0L || h > 0L) append(if (isRu) "${h.toString().padStart(2, '0')}ч " else "${h.toString().padStart(2, '0')}h ")
        if (d > 0L || h > 0L || m > 0L) append(if (isRu) "${m.toString().padStart(2, '0')}м " else "${m.toString().padStart(2, '0')}m ")
        append(if (isRu) "${s.toString().padStart(2, '0')}с" else "${s.toString().padStart(2, '0')}s")
    }.trim()
}
