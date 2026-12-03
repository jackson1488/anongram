package com.anongram.app.core.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import com.anongram.app.core.theme.LocalAnonGramScheme
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Единая непрозрачная шторка со свайпом вниз для закрытия (`QrContactPreviewSheet`, `QrDeviceConfirmSheet`,
 * `DeviceDetailBottomSheet`, шторки модуля контактов/nearby):
 * - Компактная ручка свайпа + кнопка закрытия;
 * - Поддержка свайпа вниз как за верхнюю ручку/шапку, так и при прокрутке списка в самый верх (`nestedScroll`);
 * - Не перехватывает жесты у встроенных карт (`OsmMapView`), пока те сами обрабатывают перетаскивание.
 */
@Composable
fun SwipeDismissBottomSheetContainer(
    onDismiss: () -> Unit,
    canDismiss: Boolean = true,
    showCloseButton: Boolean = true,
    maxHeight: Dp = 660.dp,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    val scheme = LocalAnonGramScheme.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val dismissThresholdPx = with(density) { 110.dp.toPx() }
    val offsetY = remember { Animatable(0f) }

    fun settleDrag(velocityY: Float = 0f) {
        if (!canDismiss) {
            scope.launch { offsetY.animateTo(0f, spring(stiffness = Spring.StiffnessMedium)) }
            return
        }
        if (offsetY.value > dismissThresholdPx || velocityY > 1400f) {
            scope.launch {
                offsetY.animateTo(dismissThresholdPx * 3.2f, tween(170))
                onDismiss()
            }
        } else {
            scope.launch {
                offsetY.animateTo(0f, spring(stiffness = Spring.StiffnessMediumLow))
            }
        }
    }

    val nestedScrollConnection = remember(canDismiss, dismissThresholdPx) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (canDismiss && offsetY.value > 0f && available.y < 0f) {
                    val consumed = maxOf(available.y, -offsetY.value)
                    scope.launch { offsetY.snapTo((offsetY.value + consumed).coerceAtLeast(0f)) }
                    return Offset(0f, consumed)
                }
                return Offset.Zero
            }

            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource
            ): Offset {
                if (canDismiss && source == NestedScrollSource.UserInput && available.y > 0f) {
                    scope.launch { offsetY.snapTo((offsetY.value + available.y).coerceAtLeast(0f)) }
                    return Offset(0f, available.y)
                }
                return Offset.Zero
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                if (offsetY.value > 0f) {
                    settleDrag(available.y)
                    return available
                }
                return Velocity.Zero
            }
        }
    }

    val headerDragState = rememberDraggableState { delta ->
        if (canDismiss) {
            scope.launch {
                offsetY.snapTo((offsetY.value + delta).coerceAtLeast(0f))
            }
        }
    }

    val scrimAlpha = (1f - (offsetY.value / (dismissThresholdPx * 3f)).coerceIn(0f, 0.85f))

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(scheme.overlayScrim.copy(alpha = scheme.overlayScrim.alpha * scrimAlpha))
            .imePadding()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = canDismiss,
                onClick = onDismiss
            ),
        contentAlignment = Alignment.BottomCenter
    ) {
        Surface(
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            color = scheme.surface,
            border = BorderStroke(1.dp, scheme.islandBorder),
            shadowElevation = 22.dp,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = maxHeight)
                .offset { IntOffset(0, offsetY.value.roundToInt()) }
                .nestedScroll(nestedScrollConnection)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    enabled = false,
                    onClick = {}
                )
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .safeNavigationBarPadding()
            ) {
                // Компактная ручка свайпа вниз + кнопка закрытия
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .draggable(
                            orientation = Orientation.Vertical,
                            state = headerDragState,
                            onDragStopped = { velocity -> settleDrag(velocity) }
                        )
                        .padding(start = 18.dp, end = 14.dp, top = 10.dp, bottom = 4.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .width(42.dp)
                            .height(4.dp)
                            .clip(CircleShape)
                            .background(scheme.divider)
                    )
                    if (showCloseButton && canDismiss) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.CenterEnd)
                                .size(30.dp)
                                .clip(CircleShape)
                                .background(scheme.card)
                                .clickable(onClick = onDismiss),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = null,
                                tint = scheme.textSecondary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }

                content()
            }
        }
    }
}
