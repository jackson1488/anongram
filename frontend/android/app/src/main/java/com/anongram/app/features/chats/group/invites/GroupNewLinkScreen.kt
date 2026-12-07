package com.anongram.app.features.chats.group.invites

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.AnonGramGlassHeaderColumn
import com.anongram.app.core.ui.AnonGramScreenSurface
import com.anongram.app.core.ui.safeStatusBarPadding
import com.anongram.app.features.chats.group.i18n.GroupI18n
import com.anongram.app.features.settings.animations.data.AnimationsSettingsStore
import com.anongram.app.features.settings.common.ui.settingsGlassPill
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlin.math.roundToInt

/**
 * Экран «Новая ссылка» (по референсу):
 * - Ограничение по времени: слайдер `1 час / 1 день / 1 нед. / ∞`
 * - Число пользователей: слайдер `1 / 10 / 100 / ∞` (скрывается при включении заявок на вступление, как в Telegram)
 * - Заявки на вступление Switch
 * - Название (необязательно)
 */
@Composable
fun GroupNewLinkScreen(
    onCreateLink: (name: String, expiresAtMs: Long?, maxUsers: Int?, requiresApproval: Boolean) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val scheme = LocalAnonGramScheme.current
    val strings = GroupI18n.current
    val animState by AnimationsSettingsStore.state.collectAsState()
    val glassBlurEnabled = animState.glassBlurEnabled
    val hazeState = remember { HazeState() }

    var timeIndex by remember { mutableIntStateOf(3) } // 0=1h, 1=1d, 2=1w, 3=∞
    var usersIndex by remember { mutableIntStateOf(3) } // 0=1, 1=10, 2=100, 3=∞
    var requiresApproval by remember { mutableStateOf(false) }
    var linkName by remember { mutableStateOf("") }

    val timeLabels = listOf(strings.time1Hour, strings.time1Day, strings.time1Week, strings.infinitySymbol)
    val userLabels = listOf("1", "10", "100", strings.infinitySymbol)

    AnonGramScreenSurface(applySystemBarsPadding = false, modifier = modifier.fillMaxSize()) {
        Box(modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(top = 84.dp, bottom = 44.dp, start = 14.dp, end = 14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // Карточка 1: Ограничение по времени
                item(key = "time_limit") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(20.dp))
                                .background(scheme.card)
                                .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                                .padding(horizontal = 16.dp, vertical = 14.dp)
                        ) {
                            Text(
                                text = strings.timeLimitTitle,
                                color = scheme.accent,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(Modifier.height(10.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                timeLabels.forEachIndexed { idx, label ->
                                    Text(
                                        text = label,
                                        color = if (idx == timeIndex) scheme.accent else scheme.textSecondary,
                                        fontSize = 13.sp,
                                        fontWeight = if (idx == timeIndex) FontWeight.Bold else FontWeight.Normal,
                                        modifier = Modifier.clickable { timeIndex = idx }
                                    )
                                }
                            }
                            Slider(
                                value = timeIndex.toFloat(),
                                onValueChange = { timeIndex = it.roundToInt().coerceIn(0, 3) },
                                valueRange = 0f..3f,
                                steps = 2,
                                colors = SliderDefaults.colors(
                                    thumbColor = scheme.accent,
                                    activeTrackColor = scheme.accent,
                                    inactiveTrackColor = scheme.divider
                                )
                            )
                        }
                        Text(
                            text = strings.timeLimitFooter,
                            color = scheme.textSecondary,
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                            modifier = Modifier.padding(horizontal = 10.dp)
                        )
                    }
                }

                // Карточка 2: Число пользователей (как на скрине — скрывается при «Заявки на вступление»)
                if (!requiresApproval) {
                    item(key = "user_limit") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(20.dp))
                                    .background(scheme.card)
                                    .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                                    .padding(horizontal = 16.dp, vertical = 14.dp)
                            ) {
                                Text(
                                    text = strings.userLimitTitle,
                                    color = scheme.accent,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Spacer(Modifier.height(10.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    userLabels.forEachIndexed { idx, label ->
                                        Text(
                                            text = label,
                                            color = if (idx == usersIndex) scheme.accent else scheme.textSecondary,
                                            fontSize = 13.sp,
                                            fontWeight = if (idx == usersIndex) FontWeight.Bold else FontWeight.Normal,
                                            modifier = Modifier.clickable { usersIndex = idx }
                                        )
                                    }
                                }
                                Slider(
                                    value = usersIndex.toFloat(),
                                    onValueChange = { usersIndex = it.roundToInt().coerceIn(0, 3) },
                                    valueRange = 0f..3f,
                                    steps = 2,
                                    colors = SliderDefaults.colors(
                                        thumbColor = scheme.accent,
                                        activeTrackColor = scheme.accent,
                                        inactiveTrackColor = scheme.divider
                                    )
                                )
                            }
                            Text(
                                text = strings.userLimitFooter,
                                color = scheme.textSecondary,
                                fontSize = 12.sp,
                                lineHeight = 16.sp,
                                modifier = Modifier.padding(horizontal = 10.dp)
                            )
                        }
                    }
                }

                // Карточка 3: Заявки на вступление
                item(key = "join_requests") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(20.dp))
                                .background(scheme.card)
                                .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                                .clickable { requiresApproval = !requiresApproval }
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = strings.joinRequestsTitle,
                                color = scheme.textPrimary,
                                fontSize = 15.sp,
                                modifier = Modifier.weight(1f)
                            )
                            Switch(
                                checked = requiresApproval,
                                onCheckedChange = { requiresApproval = it },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = scheme.onAccent,
                                    checkedTrackColor = scheme.accent,
                                    uncheckedThumbColor = scheme.textSecondary,
                                    uncheckedTrackColor = scheme.surface
                                )
                            )
                        }
                        Text(
                            text = strings.joinRequestsFooter,
                            color = scheme.textSecondary,
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                            modifier = Modifier.padding(horizontal = 10.dp)
                        )
                    }
                }

                // Карточка 4: Название (необязательно)
                item(key = "link_name") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(20.dp))
                                .background(scheme.card)
                                .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                                .padding(horizontal = 16.dp, vertical = 15.dp)
                        ) {
                            if (linkName.isEmpty()) {
                                Text(
                                    text = strings.linkNameOptional,
                                    color = scheme.textMuted,
                                    fontSize = 15.sp
                                )
                            }
                            BasicTextField(
                                value = linkName,
                                onValueChange = { linkName = it.take(32) },
                                singleLine = true,
                                textStyle = TextStyle(color = scheme.textPrimary, fontSize = 15.sp),
                                cursorBrush = SolidColor(scheme.accent),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        Text(
                            text = strings.linkNameFooter,
                            color = scheme.textSecondary,
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                            modifier = Modifier.padding(horizontal = 10.dp)
                        )
                    }
                }
            }

            // Чистая шапка без бесшовного блюра
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .safeStatusBarPadding()
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(scheme.card)
                        .border(0.6.dp, scheme.cardBorder, CircleShape)
                        .clickable(onClick = onBack),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = strings.back,
                        tint = scheme.textPrimary,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Text(
                    text = strings.newLinkTitle,
                    color = scheme.textPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 12.dp)
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(22.dp))
                        .background(scheme.accent)
                        .clickable {
                            val now = System.currentTimeMillis()
                            val expiresAt = when (timeIndex) {
                                0 -> now + 3_600_000L
                                1 -> now + 86_400_000L
                                2 -> now + 604_800_000L
                                else -> null
                            }
                            val maxUsers = if (requiresApproval) null else when (usersIndex) {
                                0 -> 1
                                1 -> 10
                                2 -> 100
                                else -> null
                            }
                            onCreateLink(linkName.trim(), expiresAt, maxUsers, requiresApproval)
                            onBack()
                        }
                        .padding(horizontal = 18.dp, vertical = 9.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = strings.create,
                        color = scheme.onAccent,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}
