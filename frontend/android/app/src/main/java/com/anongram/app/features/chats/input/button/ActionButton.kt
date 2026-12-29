package com.anongram.app.features.chats.input.button

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import com.anongram.app.features.chats.input.recording.RecordingAudioHalo
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import com.anongram.app.core.theme.FlameOrange
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.features.chats.messages.state.RecordMode
import com.anongram.app.features.chats.input.i18n.LocalInputStrings
import com.anongram.app.features.chats.input.video.TelegramVideoNoteIcon
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Круглая кнопка действия с поддержкой Monet-ауры, свайпов блокировки/отмены и физического подъёма:
 * - С текстом: самолётик / галочка при редактировании
 * - Без текста: микрофон / видео-сообщение Telegram
 * - Быстрый тап (< 180 мс): переключение между микрофоном и камерой
 * - Удержание (hold): запуск реальной записи с мягким ореолом (halo)
 * - Свайп вверх (< -80dp): блокировка записи (Lock)
 * - Свайп влево (< -80dp): отмена записи (Cancel)
 * - Отпускание пальца: автоматическая отправка в чат (Release to Send)
 */
@Composable
fun ActionButton(
    canSend: Boolean,
    isEditing: Boolean,
    audioLevel: Float = 0f,
    isRecording: Boolean,
    isLockedRecording: Boolean,
    isCameraMode: Boolean,
    allowVoice: Boolean = true,
    allowVideo: Boolean = true,
    onSend: () -> Unit,
    onToggleCameraMode: () -> Unit,
    onStartRecording: (RecordMode) -> Unit,
    onFinishRecording: (Boolean) -> Unit,
    onStopLockedRecording: () -> Unit,
    onLockRecording: () -> Unit,
    onCancelRecording: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (!canSend && !isRecording && !isLockedRecording && !allowVoice && !allowVideo) {
        return
    }
    val effectiveCameraMode = when {
        !allowVoice && allowVideo -> true
        allowVoice && !allowVideo -> false
        else -> isCameraMode
    }
    val canToggleMode = allowVoice && allowVideo
    val scheme = LocalAnonGramScheme.current
    val strings = LocalInputStrings.current

    val currentCanSend by rememberUpdatedState(canSend)
    val currentIsRecording by rememberUpdatedState(isRecording)
    val currentIsLocked by rememberUpdatedState(isLockedRecording)
    val currentIsCameraMode by rememberUpdatedState(effectiveCameraMode)
    val currentCanToggleMode by rememberUpdatedState(canToggleMode)
    val currentOnSend by rememberUpdatedState(onSend)
    val currentOnToggleCameraMode by rememberUpdatedState(onToggleCameraMode)
    val currentOnStartRecording by rememberUpdatedState(onStartRecording)
    val currentOnFinishRecording by rememberUpdatedState(onFinishRecording)
    val currentOnStopLockedRecording by rememberUpdatedState(onStopLockedRecording)
    val currentOnLockRecording by rememberUpdatedState(onLockRecording)
    val currentOnCancelRecording by rememberUpdatedState(onCancelRecording)

    val density = LocalDensity.current
    val lockDistancePx = with(density) { 85.dp.toPx() }

    var dragOffsetY by remember { mutableFloatStateOf(0f) }
    var dragOffsetX by remember { mutableFloatStateOf(0f) }
    var isHolding by remember { mutableStateOf(false) }

    val isElevated = isHolding || isRecording
    val buttonSize by animateDpAsState(
        targetValue = if (isElevated) 54.dp else 42.dp,
        label = "btnSize"
    )

    // Мягкий ореол (halo/glow) вокруг кнопки в стиле Telegram / Monet
    val haloSize by animateDpAsState(
        targetValue = if (isElevated || isLockedRecording) 78.dp else 0.dp,
        animationSpec = tween(200),
        label = "haloSize"
    )
    val haloAlpha by animateFloatAsState(
        targetValue = if (isElevated || isLockedRecording) 0.34f else 0f,
        animationSpec = tween(200),
        label = "haloAlpha"
    )

    var slotCenterX by remember { mutableFloatStateOf(0f) }
    val trashCenterPx = with(density) { 38.dp.toPx() }

    // ВАЖНО: pointerInput прикреплен к НЕПОДВИЖНОМУ внешнему слоту 42x42dp!
    // Его координаты не смещаются при движении кнопки, что полностью исключает дёрганье!
    Box(
        modifier = modifier
            .size(42.dp)
            .onGloballyPositioned { slotCenterX = it.positionInRoot().x + it.size.width / 2f }
            .pointerInput(Unit) {
                coroutineScope {
                    awaitPointerEventScope {
                        while (true) {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val downTime = System.currentTimeMillis()
                            val startPos = down.position
                            val cancelDistance = (slotCenterX - trashCenterPx).coerceAtLeast(100.dp.toPx())

                            if (currentCanSend) {
                                val up = waitForUpOrCancellation()
                                if (up != null) {
                                    currentOnSend()
                                }
                                continue
                            }

                            if (currentIsLocked || currentIsRecording) {
                                val up = waitForUpOrCancellation()
                                if (up != null) {
                                    currentOnStopLockedRecording()
                                }
                                continue
                            }

                            isHolding = true
                            dragOffsetY = 0f
                            dragOffsetX = 0f

                            var isRecordingStarted = false
                            var isCancelled = false
                            var isLocked = false

                            val holdJob = this@coroutineScope.launch {
                                delay(90)
                                if (!isCancelled && !isLocked) {
                                    isRecordingStarted = true
                                    currentOnStartRecording(
                                        if (currentIsCameraMode) RecordMode.CIRCLE else RecordMode.VOICE
                                    )
                                }
                            }

                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break

                                if (change.pressed) {
                                    val totalDx = change.position.x - startPos.x
                                    val totalDy = change.position.y - startPos.y

                                    // Keep the button in its own slot on horizontal motion.
                                    // A drag to the trash is a gesture, not a moving control.
                                    if (!isCancelled && !isLocked) {
                                        dragOffsetX = totalDx.coerceIn(-cancelDistance, 0f)
                                        dragOffsetY = if (kotlin.math.abs(totalDy) > kotlin.math.abs(totalDx))
                                            totalDy.coerceIn(-lockDistancePx, 0f) else 0f
                                        change.consume()
                                    }

                                    if (isRecordingStarted) {
                                        // A drag all the way to the trash cancels immediately.
                                        if (!isCancelled && !isLocked && dragOffsetX <= -cancelDistance) {
                                            isCancelled = true
                                            isHolding = false
                                            dragOffsetY = 0f
                                            dragOffsetX = 0f
                                            currentOnCancelRecording()
                                        } else if (!isLocked && dragOffsetY <= -lockDistancePx + with(density) { 10.dp.toPx() }) {
                                            isLocked = true
                                            isHolding = false
                                            dragOffsetY = 0f
                                            dragOffsetX = 0f
                                            currentOnLockRecording()
                                        }
                                    }
                                } else {
                                    holdJob.cancel()
                                    val duration = System.currentTimeMillis() - downTime
                                    if (!isRecordingStarted && duration < 200) {
                                        if (currentIsRecording) {
                                            currentOnStopLockedRecording()
                                        } else if (currentCanToggleMode) {
                                            currentOnToggleCameraMode()
                                        }
                                    } else if (isRecordingStarted) {
                                        if (!isCancelled && !isLocked) {
                                            // A substantial leftward swipe also cancels on release.
                                            if (dragOffsetX <= -cancelDistance * 0.72f) {
                                                currentOnCancelRecording()
                                            } else {
                                                currentOnFinishRecording(true)
                                            }
                                        }
                                    }
                                    isHolding = false
                                    dragOffsetY = 0f
                                    dragOffsetX = 0f
                                    break
                                }
                            }
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        // Вертикальный трек с замочком над кнопкой при удержании записи
        AnimatedVisibility(
            visible = (isHolding || isRecording) && !isLockedRecording,
            enter = fadeIn(tween(150)),
            exit = fadeOut(tween(150)),
            modifier = Modifier
                .requiredSize(width = 42.dp, height = 92.dp)
                .offset(y = (-76).dp)
        ) {
            Column(
                modifier = Modifier
                    .requiredSize(width = 42.dp, height = 92.dp)
                    .clip(RoundedCornerShape(21.dp))
                    .background(scheme.islandBg.copy(alpha = 0.96f))
                    .border(1.dp, scheme.islandBorder, RoundedCornerShape(21.dp))
                    .padding(vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Icon(
                    imageVector = Icons.Outlined.Lock,
                    contentDescription = com.anongram.app.features.chats.input.i18n.LocalInputStrings.current.lockRecording,
                    tint = if (dragOffsetY <= -lockDistancePx + with(density) { 10.dp.toPx() }) scheme.accent else scheme.textPrimary,
                    modifier = Modifier.size(18.dp)
                )
                Icon(
                    imageVector = Icons.Outlined.KeyboardArrowUp,
                    contentDescription = null,
                    tint = scheme.textSecondary,
                    modifier = Modifier.size(16.dp)
                )
            }
        }

        // Only vertical lock motion moves the button; horizontal cancel does not.
        Box(
            modifier = Modifier
                .requiredSize(78.dp)
                .offset {
                    IntOffset(
                        0,
                        dragOffsetY.roundToInt()
                    )
                },
            contentAlignment = Alignment.Center
        ) {
            // Ореол (Monet Halo Glow) — фото 1, 2, 6
            if (haloSize > 0.dp) {
                Box(
                    modifier = Modifier
                        .requiredSize(haloSize)
                        .clip(CircleShape)
                        .background(scheme.accent.copy(alpha = haloAlpha))
                )
            }

            RecordingAudioHalo(audioLevel, isRecording, Modifier.requiredSize(94.dp))
            // Основная круглая кнопка
            Box(
                modifier = Modifier
                    .requiredSize(buttonSize)
                    .clip(CircleShape)
                    .background(
                        when {
                            isRecording || isHolding -> scheme.accent
                            canSend -> scheme.accent
                            else -> scheme.surface
                        }
                    )
                    .border(
                        1.dp,
                        if (canSend || isRecording || isHolding) scheme.accent else scheme.islandBorder,
                        CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                if (canSend) {
                    Icon(
                        imageVector = if (isEditing) Icons.Outlined.Check else Icons.AutoMirrored.Outlined.Send,
                        contentDescription = if (isEditing) strings.save else strings.send,
                        tint = scheme.onAccent,
                        modifier = Modifier.size(20.dp)
                    )
                } else if (isRecording) {
                    if (effectiveCameraMode) {
                        TelegramVideoNoteIcon(
                            tint = scheme.onAccent,
                            modifier = Modifier.size(22.dp)
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Outlined.Mic,
                            contentDescription = strings.micDesc,
                            tint = scheme.onAccent,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                } else if (effectiveCameraMode) {
                    TelegramVideoNoteIcon(
                        tint = scheme.accent,
                        modifier = Modifier.size(21.dp)
                    )
                } else {
                    Icon(
                        imageVector = Icons.Outlined.Mic,
                        contentDescription = strings.micDesc,
                        tint = scheme.accent,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
        }
    }
}
