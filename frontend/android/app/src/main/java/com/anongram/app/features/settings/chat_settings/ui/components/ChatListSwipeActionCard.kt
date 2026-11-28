package com.anongram.app.features.settings.chat_settings.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.VolumeOff
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.features.chats.input.i18n.LocalInputStrings
import com.anongram.app.features.settings.chat_settings.data.ChatListSwipeAction
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Карточка настройки «Смахивание влево в списке чатов» с живым превью
 * и зацикленным барабаном выбора действия.
 */
@Composable
fun ChatListSwipeActionCard(
    selectedAction: ChatListSwipeAction,
    onActionSelected: (ChatListSwipeAction) -> Unit,
    modifier: Modifier = Modifier
) {
    val scheme = LocalAnonGramScheme.current
    val strings = LocalInputStrings.current
    val actions = remember { ChatListSwipeAction.entries }

    fun labelFor(action: ChatListSwipeAction): String = when (action) {
        ChatListSwipeAction.ARCHIVE -> strings.chatListSwipeArchive
        ChatListSwipeAction.MUTE -> strings.chatListSwipeMute
        ChatListSwipeAction.PIN -> strings.chatListSwipePin
        ChatListSwipeAction.READ -> strings.chatListSwipeRead
        ChatListSwipeAction.DELETE -> strings.chatListSwipeDelete
    }

    fun iconFor(action: ChatListSwipeAction): ImageVector = when (action) {
        ChatListSwipeAction.ARCHIVE -> Icons.Outlined.Inventory2
        ChatListSwipeAction.MUTE -> Icons.Outlined.VolumeOff
        ChatListSwipeAction.PIN -> Icons.Rounded.PushPin
        ChatListSwipeAction.READ -> Icons.Rounded.DoneAll
        ChatListSwipeAction.DELETE -> Icons.Outlined.DeleteOutline
    }

    val previewShift = remember { Animatable(0f) }
    LaunchedEffect(selectedAction) {
        previewShift.snapTo(0f)
        previewShift.animateTo(1f, tween(320, easing = FastOutSlowInEasing))
        delay(1200)
        previewShift.animateTo(0.72f, tween(260, easing = FastOutSlowInEasing))
    }

    val badgeColor by animateColorAsState(
        targetValue = if (selectedAction == ChatListSwipeAction.DELETE) {
            MaterialTheme.colorScheme.error
        } else {
            scheme.accent
        },
        animationSpec = tween(220),
        label = "swipePreviewBadge"
    )

    Column(modifier = modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(scheme.card)
                .padding(horizontal = 16.dp, vertical = 14.dp)
        ) {
            Text(
                text = strings.chatListSwipeTitle,
                color = scheme.accent,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(modifier = Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Превью строки чата со смахиванием влево
                Box(
                    modifier = Modifier
                        .weight(1.2f)
                        .height(66.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(badgeColor)
                        .border(0.7.dp, scheme.cardBorder, RoundedCornerShape(16.dp))
                ) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .width(56.dp)
                            .fillMaxHeight(),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = iconFor(selectedAction),
                            contentDescription = null,
                            tint = scheme.onAccent,
                            modifier = Modifier
                                .size(22.dp)
                                .then(
                                    if (selectedAction == ChatListSwipeAction.PIN) Modifier.rotate(35f)
                                    else Modifier
                                )
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .offset { IntOffset((-54.dp.toPx() * previewShift.value).roundToInt(), 0) }
                            .clip(RoundedCornerShape(16.dp))
                            .background(scheme.surface)
                            .padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(scheme.textMuted.copy(alpha = 0.28f))
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(0.55f)
                                    .height(7.dp)
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(scheme.textMuted.copy(alpha = 0.34f))
                            )
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(0.82f)
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(scheme.textMuted.copy(alpha = 0.22f))
                            )
                        }
                    }
                }

                // Зацикленный барабан выбора действия
                LoopingSwipeWheel(
                    actions = actions,
                    selectedAction = selectedAction,
                    labelFor = ::labelFor,
                    onActionSelected = onActionSelected,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = strings.chatListSwipeSubtitle,
            color = scheme.textSecondary,
            fontSize = 12.5.sp,
            lineHeight = 17.sp,
            modifier = Modifier.padding(horizontal = 8.dp)
        )
    }
}

@Composable
private fun LoopingSwipeWheel(
    actions: List<ChatListSwipeAction>,
    selectedAction: ChatListSwipeAction,
    labelFor: (ChatListSwipeAction) -> String,
    onActionSelected: (ChatListSwipeAction) -> Unit,
    modifier: Modifier = Modifier
) {
    val scheme = LocalAnonGramScheme.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val itemHeight = 36.dp

    val count = actions.size
    val middleBase = remember(count) {
        val mid = Int.MAX_VALUE / 2
        mid - (mid % count)
    }
    val initialIndex = remember(selectedAction, middleBase) {
        middleBase + actions.indexOf(selectedAction).coerceAtLeast(0)
    }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = initialIndex)
    val flingBehavior = rememberSnapFlingBehavior(lazyListState = listState)

    val centerVirtualIndex by remember {
        derivedStateOf {
            val layout = listState.layoutInfo
            val center = layout.viewportStartOffset + layout.viewportSize.height / 2
            layout.visibleItemsInfo.minByOrNull { info ->
                abs((info.offset + info.size / 2) - center)
            }?.index ?: listState.firstVisibleItemIndex
        }
    }

    LaunchedEffect(listState) {
        snapshotFlow { centerVirtualIndex }
            .distinctUntilChanged()
            .collect { virtualIdx ->
                val action = actions[((virtualIdx % count) + count) % count]
                if (action != selectedAction) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onActionSelected(action)
                }
            }
    }

    Box(
        modifier = modifier.height(itemHeight * 3),
        contentAlignment = Alignment.Center
    ) {
        LazyColumn(
            state = listState,
            flingBehavior = flingBehavior,
            contentPadding = PaddingValues(vertical = itemHeight),
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.fillMaxSize()
        ) {
            items(Int.MAX_VALUE) { virtualIdx ->
                val action = actions[((virtualIdx % count) + count) % count]
                val isSelected = virtualIdx == centerVirtualIndex
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(itemHeight)
                        .clickable {
                            scope.launch {
                                listState.animateScrollToItem(virtualIdx)
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = labelFor(action),
                        color = if (isSelected) scheme.textPrimary else scheme.textMuted,
                        fontSize = if (isSelected) 14.5.sp else 12.5.sp,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.graphicsLayer {
                            alpha = if (isSelected) 1f else 0.58f
                            val s = if (isSelected) 1f else 0.92f
                            scaleX = s
                            scaleY = s
                        }
                    )
                }
            }
        }

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(itemHeight)
        ) {
            HorizontalDivider(color = scheme.accent.copy(alpha = 0.65f), thickness = 1.2.dp)
            HorizontalDivider(color = scheme.accent.copy(alpha = 0.65f), thickness = 1.2.dp)
        }
    }
}
