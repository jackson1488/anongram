package com.anongram.app.features.chats.group.invites

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.AnonGramScreenSurface
import com.anongram.app.core.ui.safeNavigationBarPadding
import com.anongram.app.core.ui.safeStatusBarPadding
import com.anongram.app.features.chats.group.i18n.GroupI18n
import kotlin.math.roundToInt

/**
 * Экран «Новая ссылка»:
 * - Чистая шапка с безопасным отступом сверху (ничего не налезает на карточки);
 * - Современные кастомные Telegram-style ползунки для срока действия и числа пользователей;
 * - Переключатель «Заявки на вступление» и поле «Название (необязательно)».
 */
@Composable
fun GroupNewLinkScreen(
    onCreateLink: (name: String, expiresAtMs: Long?, maxUsers: Int?, requiresApproval: Boolean) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val scheme = LocalAnonGramScheme.current
    val strings = GroupI18n.current

    var timeIndex by remember { mutableIntStateOf(3) } // 0=1h, 1=1d, 2=1w, 3=∞
    var usersIndex by remember { mutableIntStateOf(3) } // 0=1, 1=10, 2=100, 3=∞
    var requiresApproval by remember { mutableStateOf(false) }
    var linkName by remember { mutableStateOf("") }

    val timeLabels = listOf(strings.time1Hour, strings.time1Day, strings.time1Week, strings.infinitySymbol)
    val userLabels = listOf("1", "10", "100", strings.infinitySymbol)

    AnonGramScreenSurface(applySystemBarsPadding = false, modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .safeStatusBarPadding()
                .safeNavigationBarPadding()
        ) {
            // Шапка без блюра и с достаточным воздухом
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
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

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // Карточка 1: Ограничение по времени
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
                        Spacer(Modifier.height(12.dp))
                        ModernSteppedSlider(
                            labels = timeLabels,
                            selectedIndex = timeIndex,
                            onSelectIndex = { timeIndex = it }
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

                // Карточка 2: Число пользователей (скрывается при включении «Заявки на вступление»)
                if (!requiresApproval) {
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
                            Spacer(Modifier.height(12.dp))
                            ModernSteppedSlider(
                                labels = userLabels,
                                selectedIndex = usersIndex,
                                onSelectIndex = { usersIndex = it }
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

                // Карточка 3: Заявки на вступление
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

                // Карточка 4: Название (необязательно)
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

                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

/**
 * Современный Telegram-style пошаговый ползунок:
 * - плавная пружинная анимация позиции ползунка;
 * - чёткие точки-сегменты на треке и подписи над ними;
 * - поддержка тапа и плавного перетаскивания.
 */
@Composable
internal fun ModernSteppedSlider(
    labels: List<String>,
    selectedIndex: Int,
    onSelectIndex: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    if (labels.size < 2) return
    val scheme = LocalAnonGramScheme.current
    val maxIdx = labels.lastIndex
    val clamped = selectedIndex.coerceIn(0, maxIdx)

    val animatedFraction by animateFloatAsState(
        targetValue = clamped.toFloat() / maxIdx.toFloat(),
        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMedium),
        label = "stepped_slider"
    )

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            labels.forEachIndexed { idx, label ->
                Text(
                    text = label,
                    color = if (idx == clamped) scheme.accent else scheme.textSecondary,
                    fontSize = if (labels.size > 5) 11.sp else 13.sp,
                    fontWeight = if (idx == clamped) FontWeight.Bold else FontWeight.Medium,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onSelectIndex(idx) }
                        .padding(horizontal = 4.dp, vertical = 2.dp)
                )
            }
        }

        Spacer(Modifier.height(6.dp))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(34.dp)
                .pointerInput(labels.size) {
                    detectTapGestures { offset ->
                        val frac = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                        onSelectIndex((frac * maxIdx).roundToInt().coerceIn(0, maxIdx))
                    }
                }
                .pointerInput(labels.size) {
                    detectDragGestures { change, _ ->
                        change.consume()
                        val frac = (change.position.x / size.width.toFloat()).coerceIn(0f, 1f)
                        onSelectIndex((frac * maxIdx).roundToInt().coerceIn(0, maxIdx))
                    }
                }
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val hPad = 11.dp.toPx()
                val trackY = size.height / 2f
                val trackWidth = (size.width - hPad * 2f).coerceAtLeast(1f)
                val activeX = hPad + trackWidth * animatedFraction

                // Неактивный трек
                drawLine(
                    color = scheme.divider,
                    start = Offset(hPad, trackY),
                    end = Offset(hPad + trackWidth, trackY),
                    strokeWidth = 4.dp.toPx(),
                    cap = StrokeCap.Round
                )

                // Активный трек
                drawLine(
                    color = scheme.accent,
                    start = Offset(hPad, trackY),
                    end = Offset(activeX, trackY),
                    strokeWidth = 4.5.dp.toPx(),
                    cap = StrokeCap.Round
                )

                // Точки делений
                for (i in 0..maxIdx) {
                    val x = hPad + trackWidth * (i.toFloat() / maxIdx.toFloat())
                    val isPassed = i <= clamped
                    drawCircle(
                        color = if (isPassed) scheme.accent else scheme.surface,
                        radius = 4.5.dp.toPx(),
                        center = Offset(x, trackY)
                    )
                    if (!isPassed) {
                        drawCircle(
                            color = scheme.textMuted.copy(alpha = 0.5f),
                            radius = 2.5.dp.toPx(),
                            center = Offset(x, trackY)
                        )
                    }
                }

                // Ползунок (внешнее свечение + белый/акцентный центр)
                drawCircle(
                    color = scheme.accent.copy(alpha = 0.25f),
                    radius = 13.dp.toPx(),
                    center = Offset(activeX, trackY)
                )
                drawCircle(
                    color = scheme.accent,
                    radius = 9.5.dp.toPx(),
                    center = Offset(activeX, trackY)
                )
                drawCircle(
                    color = scheme.onAccent,
                    radius = 4.dp.toPx(),
                    center = Offset(activeX, trackY)
                )
            }
        }
    }
}
