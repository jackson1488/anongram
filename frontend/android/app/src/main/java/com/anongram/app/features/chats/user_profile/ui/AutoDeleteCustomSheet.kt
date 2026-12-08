package com.anongram.app.features.chats.user_profile.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.features.chats.messages.state.SelfDestruct
import com.anongram.app.features.chats.user_profile.i18n.UserProfileStrings
import com.anongram.app.features.chats.user_profile.model.AutoDeleteWheelOption
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Зацикленный 3D-барабан выбора срока автоудаления сообщений с физикой инерции (snap fling).
 */
@Composable
fun AutoDeleteCustomSheet(
    current: SelfDestruct,
    isRu: Boolean,
    strings: UserProfileStrings,
    onDismiss: () -> Unit,
    onApply: (SelfDestruct) -> Unit
) {
    val scheme = LocalAnonGramScheme.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val options = remember { AutoDeleteWheelOption.entries }
    val count = options.size
    val initialOptionIdx = remember(current) {
        options.indexOfFirst { it.mapped == current }.coerceAtLeast(0)
    }
    val loopBase = remember(count) {
        val mid = Int.MAX_VALUE / 2
        mid - (mid % count)
    }
    val startListIndex = loopBase + initialOptionIdx
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = startListIndex)
    val flingBehavior = rememberSnapFlingBehavior(lazyListState = listState)

    val itemHeightDp = 44.dp
    val wheelHeightDp = 220.dp

    val centerListIndex by remember {
        derivedStateOf {
            val layoutInfo = listState.layoutInfo
            val viewportCenter = (layoutInfo.viewportStartOffset + layoutInfo.viewportEndOffset) / 2
            layoutInfo.visibleItemsInfo
                .minByOrNull { abs((it.offset + it.size / 2) - viewportCenter) }
                ?.index ?: startListIndex
        }
    }
    val selectedOptionIdx = ((centerListIndex % count) + count) % count

    LaunchedEffect(selectedOptionIdx) {
        if (listState.isScrollInProgress) {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .zIndex(30f)
            .background(Color.Black.copy(alpha = 0.45f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss
            ),
        contentAlignment = Alignment.BottomCenter
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
                .background(scheme.surface)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {}
                )
                .navigationBarsPadding()
                .padding(horizontal = 18.dp, vertical = 18.dp)
        ) {
            Text(
                text = strings.autoDeleteSheetTitle,
                color = scheme.textPrimary,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(bottom = 14.dp)
            )

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(wheelHeightDp),
                contentAlignment = Alignment.Center
            ) {
                // Центральная подсветка выбранной строки барабана
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(itemHeightDp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(scheme.card)
                ) {
                    HorizontalDivider(color = scheme.accent.copy(alpha = 0.65f), thickness = 1.dp)
                    Spacer(Modifier.weight(1f))
                    HorizontalDivider(color = scheme.accent.copy(alpha = 0.65f), thickness = 1.dp)
                }

                LazyColumn(
                    state = listState,
                    flingBehavior = flingBehavior,
                    contentPadding = PaddingValues(vertical = (wheelHeightDp - itemHeightDp) / 2),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(count = Int.MAX_VALUE) { rawIdx ->
                        val option = options[((rawIdx % count) + count) % count]
                        val isSelected = rawIdx == centerListIndex
                        val distFromCenter by remember {
                            derivedStateOf {
                                val layoutInfo = listState.layoutInfo
                                val viewportCenter = (layoutInfo.viewportStartOffset + layoutInfo.viewportEndOffset) / 2f
                                val itemInfo = layoutInfo.visibleItemsInfo.firstOrNull { it.index == rawIdx }
                                if (itemInfo == null) 2.5f
                                else {
                                    val itemCenter = itemInfo.offset + itemInfo.size / 2f
                                    ((itemCenter - viewportCenter) / itemInfo.size.toFloat()).coerceIn(-2.5f, 2.5f)
                                }
                            }
                        }

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(itemHeightDp)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null
                                ) {
                                    scope.launch { listState.animateScrollToItem(rawIdx) }
                                }
                                .graphicsLayer {
                                    val absD = abs(distFromCenter)
                                    rotationX = (-distFromCenter * 22f).coerceIn(-55f, 55f)
                                    val scale = (1f - absD * 0.12f).coerceIn(0.72f, 1f)
                                    scaleX = scale
                                    scaleY = scale
                                    alpha = (1f - absD * 0.36f).coerceIn(0.22f, 1f)
                                    cameraDistance = 12f * density
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = if (isRu) option.ruLabel else option.enLabel,
                                color = if (isSelected) scheme.textPrimary else scheme.textMuted,
                                fontSize = if (isSelected) 17.sp else 15.sp,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            val chosen = options[selectedOptionIdx].mapped
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .background(scheme.accent)
                    .clickable {
                        onApply(chosen)
                        onDismiss()
                    },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (chosen == SelfDestruct.OFF) {
                        strings.autoDeleteDisableBtn
                    } else {
                        strings.autoDeleteEnableBtn
                    },
                    color = scheme.onAccent,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}
