package com.anongram.app.features.chats.input.button

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import com.anongram.app.features.chats.input.recording.RecordingAudioHalo
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.gestures.awaitEachGesture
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
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.input.pointer.util.VelocityTracker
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
    audioLevel: () -> Float = { 0f },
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
    onCancelSwipeProgress: (Float) -> Unit = {},
    cancelTravelDp: Float = 96f,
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
    val reportCancelProgress by rememberUpdatedState(onCancelSwipeProgress)
    val currentCancelTravel by rememberUpdatedState(cancelTravelDp)

    val density = LocalDensity.current
    val lockDistancePx = with(density) { 85.dp.toPx() }

    var dragOffsetY by remember { mutableFloatStateOf(0f) }
    var dragOffsetX by remember { mutableFloatStateOf(0f) }
    var isHolding by remember { mutableStateOf(false) }

    val motion by com.anongram.app.features.settings.animations.data.AnimationsSettingsStore.state.collectAsState()
    val horizontalOffset by animateFloatAsState(dragOffsetX,
        tween(if(isHolding || motion.reduceMotionEnabled)0 else (140*motion.speedMultiplier).toInt()),
        label="cancelButtonOffset")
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


    // ВАЖНО: pointerInput прикреплен к НЕПОДВИЖНОМУ внешнему слоту 42x42dp!
    // Его координаты не смещаются при движении кнопки, что полностью исключает дёрганье!
    Box(
        modifier = modifier
            .size(42.dp)
            .systemGestureExclusion()
            .pointerInput(Unit) {
                coroutineScope {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val startPos = down.position
                        val travel=currentCancelTravel.coerceAtLeast(48f)
                        val velocity=VelocityTracker().apply { addPosition(down.uptimeMillis,down.position) }
                        if (currentCanSend) {
                            if (waitForUpOrCancellation()!=null) currentOnSend()
                            return@awaitEachGesture
                        }
                        if (currentIsLocked || currentIsRecording) {
                            if (waitForUpOrCancellation()!=null) currentOnStopLockedRecording()
                            return@awaitEachGesture
                        }
                        down.consume()
                        isHolding=true
                        dragOffsetY=0f
                        dragOffsetX=0f
                        reportCancelProgress(0f)
                        var started=false
                        var terminal=false
                        var released=false
                        val holdJob=this@coroutineScope.launch {
                            delay(90)
                            if(!terminal) {
                                started=true
                                currentOnStartRecording(if(currentIsCameraMode) RecordMode.CIRCLE else RecordMode.VOICE)
                            }
                        }
                        try {
                            while(true) {
                                val event=awaitPointerEvent()
                                val change=event.changes.firstOrNull { it.id==down.id } ?: break
                                val dx=(change.position.x-startPos.x)/this@pointerInput.density
                                val dy=(change.position.y-startPos.y)/this@pointerInput.density
                                velocity.addPosition(change.uptimeMillis,change.position)
                                released=!change.pressed
                                if(!terminal) {
                                    val progress=cancelSwipeProgress(dx,dy,travel)
                                    dragOffsetX=boundedCancelOffset(dx,dy,travel)*this@pointerInput.density
                                    reportCancelProgress(progress)
                                    dragOffsetY=if(kotlin.math.abs(dy)>kotlin.math.abs(dx))
                                        (change.position.y-startPos.y).coerceIn(-lockDistancePx,0f) else 0f
                                    if(started) when(voiceHoldDecision(dx,dy,released,travel,if(released)velocity.calculateVelocity().x/this@pointerInput.density else 0f)) {
                                        VoiceHoldDecision.CANCEL -> {
                                            terminal=true
                                            currentOnCancelRecording()
                                        }
                                        VoiceHoldDecision.LOCK -> {
                                            terminal=true
                                            currentOnLockRecording()
                                        }
                                        VoiceHoldDecision.SEND -> {
                                            terminal=true
                                            currentOnFinishRecording(true)
                                        }
                                        VoiceHoldDecision.NONE -> Unit
                                    } else if(released && currentCanToggleMode && progress==0f) {
                                        currentOnToggleCameraMode()
                                    }
                                }
                                change.consume()
                                if(released || terminal) break
                            }
                        } finally {
                            holdJob.cancel()
                            if(started && !terminal && !released) currentOnCancelRecording()
                            isHolding=false
                            dragOffsetY=0f
                            dragOffsetX=0f
                            reportCancelProgress(0f)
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

        // The pointer stays in its stationary slot; only the inner visual moves.
        Box(
            modifier = Modifier
                .requiredSize(78.dp)
                .offset {
                    IntOffset(
                        horizontalOffset.roundToInt(),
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

            RecordingAudioHalo(audioLevel, isRecording, Modifier.requiredSize(118.dp))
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
