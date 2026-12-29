package com.anongram.app.features.chats.input.bar

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import com.anongram.app.core.navigation.deferBackSwipeWhile
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.OpenInFull
import androidx.compose.material.icons.outlined.SentimentSatisfiedAlt
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.features.chats.messages.domain.ChatMessage
import com.anongram.app.features.chats.messages.state.RecordMode
import com.anongram.app.features.chats.messages.state.RecordingState
import com.anongram.app.features.chats.input.button.ActionButton
import com.anongram.app.features.chats.input.i18n.LocalInputStrings
import com.anongram.app.features.chats.input.reply.FusedEditBar
import com.anongram.app.features.chats.input.reply.FusedReplyBar
import com.anongram.app.features.chats.input.voice.VoiceRecordingBar

/**
 * Единый монолитный островок ввода:
 * - BasicTextField всегда остаётся смонтированным в дереве (скрывается через alpha=0f при записи),
 *   благодаря чему клавиатура НЕ закрывается при старте и блокировке записи ГС / видео-кружочка.
 */
@Composable
fun ChatInputBar(
    input: String,
    canSend: Boolean,
    replyTo: ChatMessage?,
    peerName: String = "",
    editing: ChatMessage?,
    recording: RecordingState,
    audioLevel: () -> Float = { 0f },
    isCameraMode: Boolean,
    allowText: Boolean = true,
    allowEmoji: Boolean = true,
    allowStickers: Boolean = true,
    allowAttach: Boolean = true,
    allowVoice: Boolean = true,
    allowVideo: Boolean = true,
    textRestrictedPlaceholder: String = "",
    isEmojiOpen: Boolean,
    isHiddenByTrim: Boolean = false,
    onInputChange: (String) -> Unit,
    onSend: () -> Unit,
    onCancelReply: () -> Unit,
    onCancelEdit: () -> Unit,
    onReplaceAttachment: () -> Unit = {},
    onEditAttachment: () -> Unit = {},
    onReplyClick: (ChatMessage) -> Unit = {},
    onReplyLongClick: (ChatMessage) -> Unit = {},
    onToggleEmoji: () -> Unit,
    onOpenAttach: () -> Unit,
    onToggleCameraMode: () -> Unit,
    onStartRecording: (RecordMode) -> Unit,
    onFinishRecording: (Boolean) -> Unit = {},
    onLockRecording: () -> Unit,
    onCancelRecording: () -> Unit,
    onStopLockedRecording: () -> Unit,
    onPauseVoiceRecording: () -> Unit = {},
    onOpenFullEditor: (() -> Unit)? = {},
    allowAttachWhileEditing: Boolean = false,
    onFocusInput: () -> Unit = {},
    focusRequester: FocusRequester? = null,
    pendingForward: com.anongram.app.features.chats.tools.forward.PendingForwardState? = null,
    onPendingForwardClick: () -> Unit = {},
    onCancelPendingForward: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val scheme = LocalAnonGramScheme.current
    val strings = LocalInputStrings.current
    val isRecording = recording.mode != RecordMode.NONE
    val isLockedRecording = recording.isLocked && isRecording
    var cancelProgress by remember { mutableFloatStateOf(0f) }
    var composerWidthPx by remember { mutableIntStateOf(0) }
    val density=LocalDensity.current
    val cancelTravelDp=with(density) { (composerWidthPx.toDp().value-42f).coerceAtLeast(96f) }
    val motion by com.anongram.app.features.settings.animations.data.AnimationsSettingsStore.state.collectAsState()
    val swipeAnimMs = if(motion.reduceMotionEnabled) 0 else (150*motion.speedMultiplier).toInt()
    val composerAlpha by animateFloatAsState(if(isRecording) 0f else 1f,tween(swipeAnimMs),label="voiceComposerAlpha")
    val shownCancelProgress by animateFloatAsState(cancelProgress,tween(swipeAnimMs),label="voiceCancelProgress")
    var lastRecordingLabel by remember { mutableStateOf(recording.timeLabel) }
    androidx.compose.runtime.SideEffect { if(isRecording) lastRecordingLabel=recording.timeLabel }

    val scrollState = rememberScrollState()
    val isMultiline = !isRecording && !isHiddenByTrim && (input.lines().size >= 3 || input.length >= 60)

    var inputSpans by remember { mutableStateOf<List<RichInputSpan>>(emptyList()) }
    var textFieldValue by remember {
        val (plain, parsed) = parseRichInput(input)
        inputSpans = parsed
        mutableStateOf(TextFieldValue(plain, TextRange(plain.length)))
    }
    androidx.compose.runtime.LaunchedEffect(input) {
        if (input.isEmpty()) {
            if (textFieldValue.text.isNotEmpty() || inputSpans.isNotEmpty()) {
                inputSpans = emptyList()
                textFieldValue = TextFieldValue("")
            }
        } else if (serializeRichInput(textFieldValue.text, inputSpans) != input) {
            val (plain, parsed) = parseRichInput(input)
            inputSpans = parsed
            textFieldValue = TextFieldValue(plain, TextRange(plain.length))
        }
    }
    var revealedSpoilerIndices by remember { mutableStateOf(emptySet<Int>()) }
    val selectionController = rememberChatInputSelectionController(
        getValue = { textFieldValue },
        getSpans = { inputSpans },
        onSpansChange = { nextSpans ->
            inputSpans = nextSpans
            revealedSpoilerIndices = emptySet()
            val serialized = serializeRichInput(textFieldValue.text, nextSpans)
            if (serialized != input) {
                onInputChange(serialized)
            }
        }
    )
    val richVisualTransformation = remember(inputSpans, scheme.textPrimary, scheme.accent, revealedSpoilerIndices) {
        createSpanVisualTransformation(
            spans = inputSpans,
            textPrimary = scheme.textPrimary,
            accentColor = scheme.accent,
            revealedSpoilerIndices = revealedSpoilerIndices
        )
    }

    if (!isRecording && !isHiddenByTrim) {
        ChatInputSelectionToolbarOverlay(controller = selectionController)
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .deferBackSwipeWhile { true }
            .padding(horizontal = 8.dp, vertical = 4.dp)
    ) {
            // Основной островок ввода всегда в дереве (при isLockedRecording / isHiddenByTrim прозрачен, чтобы не терять фокус/клавиатуру)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .alpha(if (isLockedRecording || isHiddenByTrim) 0f else 1f)
            ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(scheme.inputBg, RoundedCornerShape(24.dp))
                    .border(1.dp, scheme.inputBorder, RoundedCornerShape(24.dp))
            ) {
                if (!isRecording && !isHiddenByTrim && replyTo != null && editing == null) {
                    FusedReplyBar(
                        replyTo = replyTo,
                        peerName = peerName,
                        onClick = { onReplyClick(replyTo) },
                        onLongClick = { onReplyLongClick(replyTo) },
                        onClose = onCancelReply
                    )
                } else if (!isRecording && !isHiddenByTrim && editing != null) {
                    FusedEditBar(
                        editing = editing,
                        onClose = onCancelEdit,
                        onReplaceAttachment = onReplaceAttachment,
                        onEditAttachment = onEditAttachment
                    )
                } else if (!isRecording && !isHiddenByTrim && pendingForward != null) {
                    com.anongram.app.features.chats.tools.forward.FusedForwardBar(
                        pending = pendingForward,
                        onClick = onPendingForwardClick,
                        onClose = onCancelPendingForward
                    )
                }

                // Единая нижняя строка: строго 48.dp при записи/обрезке, без малейшего раздувания
                Row(
                    verticalAlignment = if (isRecording || isHiddenByTrim) Alignment.CenterVertically else Alignment.Bottom,
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(
                            if (isRecording || isHiddenByTrim) Modifier.height(48.dp)
                            else Modifier.defaultMinSize(minHeight = 48.dp)
                        )
                        .padding(start = 4.dp, end = 4.dp, top = 2.dp, bottom = 4.dp)
                        .onSizeChanged { composerWidthPx=it.width }
                ) {
                    Box(
                        modifier = Modifier.weight(1f),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        // Обычный ввод (всегда в дереве, во время записи невидим)
                        Row(
                            verticalAlignment = Alignment.Bottom,
                            modifier = Modifier
                                .fillMaxWidth()
                                .alpha(composerAlpha)
                        ) {
                            if (allowEmoji || allowStickers) {
                                IconButton(
                                    onClick = { if (!isRecording) onToggleEmoji() },
                                    enabled = !isRecording,
                                    modifier = Modifier
                                        .padding(bottom = 2.dp)
                                        .size(38.dp)
                                ) {
                                    Icon(
                                        imageVector = if (isEmojiOpen) Icons.Outlined.Keyboard else Icons.Outlined.SentimentSatisfiedAlt,
                                        contentDescription = strings.emoji,
                                        tint = if (isEmojiOpen) scheme.accent else scheme.textMuted,
                                        modifier = Modifier.size(23.dp)
                                    )
                                }
                            } else {
                                Spacer(Modifier.width(12.dp))
                            }

                            val placeholderText = when {
                                !allowText && textRestrictedPlaceholder.isNotBlank() -> textRestrictedPlaceholder
                                editing?.attachment != null -> strings.captionPlaceholder
                                else -> strings.messagePlaceholder
                            }
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(horizontal = 4.dp, vertical = 6.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .then(if (isRecording) Modifier.height(34.dp) else Modifier.heightIn(min = 34.dp, max = 160.dp))
                                        .verticalScroll(scrollState)
                                        .padding(end = if (isMultiline && onOpenFullEditor != null) 28.dp else 0.dp),
                                    contentAlignment = Alignment.CenterStart
                                ) {
                                    if (input.isEmpty() || !allowText) {
                                        Text(
                                            text = placeholderText,
                                            color = scheme.textMuted,
                                            fontSize = 15.sp
                                        )
                                    }
                                    if (allowText) {
                                        ChatInputTextField(
                                            value = textFieldValue,
                                            spans = inputSpans,
                                            revealedSpoilerIndices = revealedSpoilerIndices,
                                            isRecording = isRecording,
                                            richVisualTransformation = richVisualTransformation,
                                            selectionController = selectionController,
                                            focusRequester = focusRequester,
                                            onFocusInput = onFocusInput,
                                            onRevealSpoiler = { idx -> revealedSpoilerIndices = revealedSpoilerIndices + idx },
                                            onValueChange = { newValue ->
                                                val oldText = textFieldValue.text
                                                val newText = newValue.text
                                                val updatedSpans = if (oldText != newText) {
                                                    adjustSpansForTextEdit(inputSpans, oldText, newText)
                                                } else {
                                                    inputSpans
                                                }
                                                inputSpans = updatedSpans
                                                textFieldValue = newValue
                                                val serialized = serializeRichInput(newText, updatedSpans)
                                                if (serialized != input) {
                                                    onInputChange(serialized)
                                                }
                                            }
                                        )
                                    }
                                }
                            }

                            if ((editing == null || allowAttachWhileEditing) && (!canSend || allowAttachWhileEditing) && allowAttach) {
                                IconButton(
                                    onClick = { if (!isRecording) onOpenAttach() },
                                    enabled = !isRecording,
                                    modifier = Modifier
                                        .padding(bottom = 2.dp)
                                        .size(36.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.AttachFile,
                                        contentDescription = strings.attach,
                                        tint = scheme.textMuted,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                            }
                        }

                        // Строка удержания записи поверх скрытого ввода
                        androidx.compose.animation.AnimatedVisibility(visible=isRecording && !isLockedRecording,
                            enter=fadeIn(tween(swipeAnimMs)),
                            exit=fadeOut(tween(swipeAnimMs))+slideOutHorizontally(tween(swipeAnimMs)){ -it/5 }) {
                            val infiniteTransition = rememberInfiniteTransition(label = "pulseDot")
                            val pulseAlpha by infiniteTransition.animateFloat(
                                initialValue = 0.3f,
                                targetValue = 1.0f,
                                animationSpec = infiniteRepeatable(tween(500), repeatMode = RepeatMode.Reverse),
                                label = "pulseAlpha"
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 12.dp, end = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                AnimatedVisibility(
                                    visible=cancelProgress>0.02f,
                                    enter=fadeIn(tween(swipeAnimMs))+scaleIn(tween(swipeAnimMs),initialScale=.65f)+slideInHorizontally(tween(swipeAnimMs)){ -it },
                                    exit=fadeOut(tween(swipeAnimMs))+scaleOut(tween(swipeAnimMs),targetScale=.65f)+slideOutHorizontally(tween(swipeAnimMs)){ -it }
                                ) {
                                    Row(verticalAlignment=Alignment.CenterVertically) {
                                        Icon(Icons.Outlined.Delete, strings.deleteRecording,
                                            tint = scheme.textPrimary.copy(alpha=.6f+.4f*shownCancelProgress),
                                            modifier = Modifier.size(22.dp).graphicsLayer {
                                                rotationZ = if(motion.reduceMotionEnabled) 0f else -18f*shownCancelProgress
                                                scaleX=1f+.10f*shownCancelProgress
                                                scaleY=scaleX
                                            })
                                        Spacer(modifier = Modifier.width(6.dp))
                                    }
                                }
                                Box(
                                    modifier = Modifier
                                        .size(10.dp)
                                        .clip(CircleShape)
                                        .background(Color.Red).graphicsLayer { alpha=pulseAlpha }
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = if(isRecording) recording.timeLabel else lastRecordingLabel,
                                    color = scheme.textPrimary,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Box(Modifier.weight(1f),contentAlignment=Alignment.Center) {
                                    Text(
                                        text = strings.slideLeftToCancel,
                                        color = scheme.textMuted,
                                        fontSize = 13.sp,
                                        maxLines=1,
                                        modifier=Modifier.graphicsLayer { alpha=1f-.65f*shownCancelProgress }
                                    )
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.width(2.dp))

                    ActionButton(
                        canSend = !isRecording && (canSend || pendingForward != null),
                        audioLevel = audioLevel,
                        isEditing = editing != null,
                        isRecording = isRecording,
                        isLockedRecording = recording.isLocked,
                        isCameraMode = isCameraMode,
                        allowVoice = allowVoice,
                        allowVideo = allowVideo,
                        onSend = onSend,
                        onToggleCameraMode = onToggleCameraMode,
                        onStartRecording = onStartRecording,
                        onFinishRecording = onFinishRecording,
                        onStopLockedRecording = onStopLockedRecording,
                        onLockRecording = onLockRecording,
                        onCancelRecording = onCancelRecording,
                        onCancelSwipeProgress = { cancelProgress=it },
                        cancelTravelDp=cancelTravelDp,
                        modifier = Modifier.padding(bottom = 2.dp)
                    )
                }
            }

            if (isMultiline && onOpenFullEditor != null) {
                val hasTopBar = (replyTo != null || editing != null || pendingForward != null)
                IconButton(
                    onClick = onOpenFullEditor,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(
                            top = if (hasTopBar) 44.dp else 6.dp,
                            end = 8.dp
                        )
                        .size(24.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.OpenInFull,
                        contentDescription = strings.openFullEditor,
                        tint = scheme.accent.copy(alpha = 0.85f),
                        modifier = Modifier.size(15.dp)
                    )
                }
            }
        }

        // Панель заблокированной записи (и для ГС, и для видео-кружочка): таймер, «ОТМЕНА», кнопка [ ➤ ]
        if (isLockedRecording) {
            VoiceRecordingBar(
                recording = recording,
                audioLevel = audioLevel,
                onCancel = onCancelRecording,
                onSend = onStopLockedRecording,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun ChatInputTextField(
    value: TextFieldValue,
    spans: List<RichInputSpan>,
    revealedSpoilerIndices: Set<Int>,
    isRecording: Boolean,
    richVisualTransformation: androidx.compose.ui.text.input.VisualTransformation,
    selectionController: ChatInputSelectionController,
    focusRequester: FocusRequester?,
    onFocusInput: () -> Unit,
    onRevealSpoiler: (Int) -> Unit,
    onValueChange: (TextFieldValue) -> Unit
) {
    val scheme = LocalAnonGramScheme.current
    val motionEnabled by com.anongram.app.core.theme.ChatTextSettingsStore.spoilerParticleMotionEnabled.collectAsState()
    var textLayoutResult by remember { mutableStateOf<androidx.compose.ui.text.TextLayoutResult?>(null) }
    val spoilerRanges = remember(spans, value.text.length) {
        spans.filter { it.style == RichSpanStyle.SPOILER }
            .mapNotNull { sp ->
                val s = sp.start.coerceIn(0, value.text.length)
                val e = sp.end.coerceIn(0, value.text.length)
                if (s < e) s until e else null
            }
    }

    Box(modifier = Modifier.fillMaxWidth()) {
        CompositionLocalProvider(LocalTextToolbar provides selectionController.textToolbar) {
            BasicTextField(
                value = value,
                onValueChange = { newValue ->
                    if (!isRecording) {
                        onValueChange(newValue)
                    }
                },
                onTextLayout = { textLayoutResult = it },
                visualTransformation = richVisualTransformation,
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { if (it.isFocused && !isRecording) onFocusInput() }
                    .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier),
                textStyle = TextStyle(
                    color = scheme.textPrimary,
                    fontSize = 15.sp,
                    lineHeight = 20.sp
                ),
                cursorBrush = SolidColor(scheme.accent)
            )
        }
        if (spoilerRanges.isNotEmpty()) {
            com.anongram.app.features.chats.ui.components.bubble.TelegramTextSpoilerCanvas(
                textLayoutResult = textLayoutResult,
                spoilerRanges = spoilerRanges,
                revealedIndices = revealedSpoilerIndices,
                motionEnabled = motionEnabled,
                onRevealIndex = onRevealSpoiler,
                modifier = Modifier.matchParentSize()
            )
        }
    }
}
