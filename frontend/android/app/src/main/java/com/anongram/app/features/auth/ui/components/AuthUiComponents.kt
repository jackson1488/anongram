package com.anongram.app.features.auth.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.Image
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import com.anongram.app.R
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.AnonGramGlassHeaderColumn
import com.anongram.app.core.ui.safeStatusBarPadding
import com.anongram.app.features.settings.animations.data.AnimationsSettingsStore
import dev.chrisbanes.haze.HazeState
import com.anongram.app.features.auth.i18n.AuthI18n
import com.anongram.app.features.auth.ui.welcome.WelcomeShieldAnimation
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlinx.coroutines.delay

/**
 * Плавная кинетическая типографика: пословное/построчное появление текста с микро-сдвигом.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun KineticAnimatedText(
    text: String,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
    textAlign: TextAlign = TextAlign.Center,
    wordStaggerMs: Long = 55L
) {
    AnimatedContent(
        targetState = text,
        transitionSpec = {
            (fadeIn(tween(260)) + slideInVertically(tween(260)) { it / 3 }) togetherWith
                (fadeOut(tween(180)) + slideOutVertically(tween(180)) { -it / 4 })
        },
        label = "kinetic_phrase",
        modifier = modifier
    ) { targetText ->
        val words = remember(targetText) { targetText.split(" ").filter { it.isNotEmpty() } }
        val horizontalArrangement = when (textAlign) {
            TextAlign.Start, TextAlign.Left -> Arrangement.Start
            TextAlign.End, TextAlign.Right -> Arrangement.End
            else -> Arrangement.Center
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = horizontalArrangement,
            verticalArrangement = Arrangement.Center
        ) {
            words.forEachIndexed { idx, word ->
                val alphaAnim = remember(targetText, idx) { Animatable(0f) }
                val offsetAnim = remember(targetText, idx) { Animatable(12f) }
                LaunchedEffect(targetText, idx) {
                    delay(idx * wordStaggerMs)
                    alphaAnim.animateTo(1f, tween(300, easing = FastOutSlowInEasing))
                }
                LaunchedEffect(targetText, idx) {
                    delay(idx * wordStaggerMs)
                    offsetAnim.animateTo(0f, tween(340, easing = FastOutSlowInEasing))
                }
                Text(
                    text = if (idx < words.lastIndex) "$word " else word,
                    style = style,
                    color = color,
                    modifier = Modifier.graphicsLayer {
                        alpha = alphaAnim.value
                        translationY = offsetAnim.value
                    }
                )
            }
        }
    }
}

@Composable
fun WelcomeBrandLogo(
    size: Dp = 112.dp,
    modifier: Modifier = Modifier
) {
    WelcomeShieldAnimation(size = size, modifier = modifier)
}

@Composable
fun AuthTopBar(
    onBack: (() -> Unit)? = null,
    currentStep: Int? = null,
    totalSteps: Int = 6,
    trailing: (@Composable () -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val scheme = LocalAnonGramScheme.current
    val strings = AuthI18n.current

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        if (onBack != null) {
            IconButton(
                onClick = onBack,
                modifier = Modifier
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(scheme.card)
                    .border(1.dp, scheme.islandBorder, CircleShape)
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = strings.backContentDescription,
                    tint = scheme.textPrimary,
                    modifier = Modifier.size(20.dp)
                )
            }
        } else {
            Spacer(modifier = Modifier.size(42.dp))
        }

        if (currentStep != null && totalSteps > 1) {
            AuthStepIndicator(currentStep = currentStep, totalSteps = totalSteps)
        } else {
            Spacer(modifier = Modifier.weight(1f))
        }

        if (trailing != null) {
            trailing()
        } else {
            Spacer(modifier = Modifier.size(42.dp))
        }
    }
}

/**
 * Единая бесшовная матово-блюрная шапка для всех экранов регистрации и входа AnonGram:
 * точно совпадает по геометрии с [SettingsGlassScaffold] (без двойных отступов статус-бара).
 */
@Composable
fun AuthGlassHeader(
    title: String,
    hazeState: HazeState,
    scrollFraction: Float = 0f,
    onBack: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val scheme = LocalAnonGramScheme.current
    val strings = AuthI18n.current
    val animSettings by AnimationsSettingsStore.state.collectAsState()

    AnonGramGlassHeaderColumn(
        hazeState = hazeState,
        glassBlurEnabled = animSettings.glassBlurEnabled,
        scrollFraction = scrollFraction,
        modifier = modifier
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .safeStatusBarPadding()
                .padding(horizontal = 14.dp, vertical = 4.dp)
                .height(48.dp)
        ) {
            if (onBack != null) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .size(42.dp)
                        .clip(CircleShape)
                        .background(scheme.card.copy(alpha = 0.85f))
                        .border(1.dp, scheme.islandBorder, CircleShape)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = strings.backContentDescription,
                        tint = scheme.textPrimary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            Text(
                text = title,
                color = scheme.textPrimary,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 54.dp)
            )

            if (trailing != null) {
                Box(modifier = Modifier.align(Alignment.CenterEnd)) {
                    trailing()
                }
            }
        }
    }
}

@Composable
fun AuthStepIndicator(
    currentStep: Int,
    totalSteps: Int,
    modifier: Modifier = Modifier
) {
    val scheme = LocalAnonGramScheme.current
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        for (step in 1..totalSteps) {
            val active = step == currentStep
            val completed = step < currentStep
            Box(
                modifier = Modifier
                    .height(6.dp)
                    .width(if (active) 22.dp else 8.dp)
                    .clip(CircleShape)
                    .background(
                        when {
                            active -> scheme.accent
                            completed -> scheme.accentDim
                            else -> scheme.divider
                        }
                    )
            )
        }
    }
}

/**
 * Интерактивный нижний индикатор шагов регистрации:
 * - Можно нажать на любой доступный шаг (`0..maxUnlockedIndex`) для быстрого перехода;
 * - Можно сжать/развернуть тапом (аккуратная капсула, без лишних рамок).
 */
@Composable
fun AuthBottomStepBar(
    currentIndex: Int,
    maxUnlockedIndex: Int,
    totalSteps: Int,
    compact: Boolean,
    onSelectStep: (Int) -> Unit,
    onToggleCompact: () -> Unit,
    modifier: Modifier = Modifier
) {
    val scheme = LocalAnonGramScheme.current

    Surface(
        shape = CircleShape,
        color = scheme.islandBg,
        border = BorderStroke(1.dp, scheme.islandBorder),
        shadowElevation = 4.dp,
        modifier = modifier.clickable(onClick = onToggleCompact)
    ) {
        Row(
            modifier = Modifier.padding(
                horizontal = if (compact) 12.dp else 16.dp,
                vertical = if (compact) 8.dp else 10.dp
            ),
            horizontalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            for (idx in 0 until totalSteps) {
                val active = idx == currentIndex
                val unlocked = idx <= maxUnlockedIndex
                val pillWidth by animateDpAsState(
                    targetValue = when {
                        active && !compact -> 28.dp
                        active && compact -> 18.dp
                        compact -> 6.dp
                        else -> 12.dp
                    },
                    animationSpec = tween(220),
                    label = "step_pill_w"
                )
                val pillColor by animateColorAsState(
                    targetValue = when {
                        active -> scheme.accent
                        idx < currentIndex -> scheme.accentDim
                        unlocked -> scheme.textMuted.copy(alpha = 0.55f)
                        else -> scheme.divider
                    },
                    animationSpec = tween(220),
                    label = "step_pill_c"
                )
                Box(
                    modifier = Modifier
                        .height(if (compact) 6.dp else 8.dp)
                        .width(pillWidth)
                        .clip(CircleShape)
                        .background(pillColor)
                        .then(
                            if (unlocked && !compact) {
                                Modifier.clickable { onSelectStep(idx) }
                            } else {
                                Modifier
                            }
                        )
                )
            }
        }
    }
}

/**
 * Поле ввода в стиле капсулы чата (`RoundedCornerShape(26.dp)`, фон `scheme.islandBg`,
 * без тяжёлых прямоугольных блоков).
 */
@Composable
fun ChatPillTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    isError: Boolean = false,
    singleLine: Boolean = true,
    minHeight: Dp = 54.dp,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null
) {
    val scheme = LocalAnonGramScheme.current
    val errorColor = MaterialTheme.colorScheme.error
    var isFocused by remember { mutableStateOf(false) }

    val borderColor by animateColorAsState(
        targetValue = when {
            isError -> errorColor
            isFocused -> scheme.accent
            else -> scheme.islandBorder
        },
        animationSpec = tween(180),
        label = "pill_border"
    )

    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = minHeight)
            .clip(RoundedCornerShape(26.dp))
            .background(scheme.islandBg)
            .border(1.dp, borderColor, RoundedCornerShape(26.dp))
            .padding(
                start = if (leading != null) 12.dp else 18.dp,
                end = if (trailing != null) 8.dp else 18.dp,
                top = 10.dp,
                bottom = 10.dp
            ),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (leading != null) {
            leading()
            Spacer(modifier = Modifier.width(8.dp))
        }

        Box(
            modifier = Modifier.weight(1f),
            contentAlignment = Alignment.CenterStart
        ) {
            if (value.isEmpty()) {
                Text(
                    text = placeholder,
                    color = scheme.textMuted,
                    fontSize = 15.sp,
                    maxLines = if (singleLine) 1 else 3
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = singleLine,
                maxLines = if (singleLine) 1 else 6,
                textStyle = TextStyle(
                    color = scheme.textPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Normal
                ),
                cursorBrush = SolidColor(scheme.accent),
                visualTransformation = visualTransformation,
                keyboardOptions = keyboardOptions,
                keyboardActions = keyboardActions,
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { isFocused = it.isFocused }
            )
        }

        if (trailing != null) {
            Spacer(modifier = Modifier.width(8.dp))
            trailing()
        }
    }
}

@Composable
fun CleanCapsuleButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val scheme = LocalAnonGramScheme.current
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(24.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = scheme.accent,
            contentColor = scheme.onAccent,
            disabledContainerColor = scheme.card,
            disabledContentColor = scheme.textMuted
        ),
        modifier = modifier
            .fillMaxWidth()
            .height(54.dp)
    ) {
        Text(
            text = text,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
fun CleanOutlinedCapsuleButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val scheme = LocalAnonGramScheme.current
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(24.dp),
        border = BorderStroke(1.dp, scheme.islandBorder),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = scheme.card,
            contentColor = scheme.textPrimary,
            disabledContentColor = scheme.textMuted
        ),
        modifier = modifier
            .fillMaxWidth()
            .height(52.dp)
    ) {
        Text(
            text = text,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium
        )
    }
}

/**
 * Угловая QR-кнопка справа сверху. Сообщает точные экранные координаты центра [onAnchorPositioned]
 * для плавного перехода «через каплю» на экран [QrLoginScreen].
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun QrCornerActionButton(
    onOpenQrLogin: () -> Unit,
    modifier: Modifier = Modifier,
    onAnchorPositioned: (Offset) -> Unit = {}
) {
    val scheme = LocalAnonGramScheme.current
    val strings = AuthI18n.current
    val haptic = LocalHapticFeedback.current
    var showHoldPill by remember { mutableStateOf(false) }

    LaunchedEffect(showHoldPill) {
        if (showHoldPill) {
            delay(2600L)
            showHoldPill = false
        }
    }

    Box(modifier = modifier, contentAlignment = Alignment.CenterEnd) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AnimatedVisibility(
                visible = showHoldPill,
                enter = fadeIn(tween(180)) + slideInVertically { -it / 2 },
                exit = fadeOut(tween(160)) + slideOutVertically { -it / 2 }
            ) {
                Surface(
                    shape = RoundedCornerShape(22.dp),
                    color = scheme.islandBg,
                    border = BorderStroke(1.dp, scheme.islandBorder),
                    shadowElevation = 6.dp,
                    modifier = Modifier.clickable {
                        showHoldPill = false
                        onOpenQrLogin()
                    }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.QrCode2,
                            contentDescription = null,
                            tint = scheme.accent,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = strings.loginQrHoldPill,
                            color = scheme.textPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }

            Box(
                modifier = Modifier
                    .size(42.dp)
                    .onGloballyPositioned { coords ->
                        val pos = coords.positionInRoot()
                        onAnchorPositioned(
                            Offset(
                                x = pos.x + coords.size.width / 2f,
                                y = pos.y + coords.size.height / 2f
                            )
                        )
                    }
                    .clip(CircleShape)
                    .background(scheme.card)
                    .border(1.dp, scheme.islandBorder, CircleShape)
                    .combinedClickable(
                        onClick = onOpenQrLogin,
                        onLongClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            showHoldPill = true
                        }
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.QrCode2,
                    contentDescription = strings.loginQrButtonDesc,
                    tint = scheme.accent,
                    modifier = Modifier.size(22.dp)
                )
            }
        }
    }
}

/**
 * Скруглённый скелетон загрузки QR-кода, пока сервер генерирует `device-link` сессию.
 */
@Composable
fun QrShimmerSkeleton(
    modifier: Modifier = Modifier
) {
    val scheme = LocalAnonGramScheme.current
    val transition = rememberInfiniteTransition(label = "qr_shimmer")
    val shift by transition.animateFloat(
        initialValue = -0.6f,
        targetValue = 1.6f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1250, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "qr_shimmer_shift"
    )

    val brush = Brush.linearGradient(
        colors = listOf(
            scheme.card,
            scheme.accent.copy(alpha = 0.22f),
            scheme.card
        ),
        start = Offset(shift * 420f, 0f),
        end = Offset((shift + 0.7f) * 420f, 420f)
    )

    Box(
        modifier = modifier
            .fillMaxWidth(0.78f)
            .aspectRatio(1f)
            .clip(RoundedCornerShape(28.dp))
            .background(brush)
            .border(1.5.dp, scheme.islandBorder, RoundedCornerShape(28.dp)),
        contentAlignment = Alignment.Center
    ) {
        // Силуэты QR-модулей и угловых маркеров на фоне
        Canvas(modifier = Modifier.fillMaxSize().padding(20.dp)) {
            val w = size.width
            val h = size.height
            val cornerSize = w * 0.22f
            val cornerRadius = CornerRadius(8.dp.toPx(), 8.dp.toPx())
            val stroke = androidx.compose.ui.graphics.drawscope.Stroke(width = 4.dp.toPx())
            val silhouetteColor = scheme.textMuted.copy(alpha = 0.20f)

            // 3 угловых силуэта QR-маркеров
            listOf(
                Offset(0f, 0f),
                Offset(w - cornerSize, 0f),
                Offset(0f, h - cornerSize)
            ).forEach { topLeft ->
                drawRoundRect(
                    color = silhouetteColor,
                    topLeft = topLeft,
                    size = androidx.compose.ui.geometry.Size(cornerSize, cornerSize),
                    cornerRadius = cornerRadius,
                    style = stroke
                )
                drawRoundRect(
                    color = silhouetteColor,
                    topLeft = Offset(topLeft.x + cornerSize * 0.28f, topLeft.y + cornerSize * 0.28f),
                    size = androidx.compose.ui.geometry.Size(cornerSize * 0.44f, cornerSize * 0.44f),
                    cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
                )
            }

            // Силуэтная матрица по краям
            val step = w / 11f
            for (gx in 0 until 11) {
                for (gy in 0 until 11) {
                    val inCorner = (gx < 3 && gy < 3) || (gx > 7 && gy < 3) || (gx < 3 && gy > 7)
                    val inCenter = gx in 3..7 && gy in 3..7
                    if (!inCorner && !inCenter && ((gx * 7 + gy * 13) % 3 == 0)) {
                        drawRoundRect(
                            color = silhouetteColor.copy(alpha = 0.16f),
                            topLeft = Offset(gx * step + 2f, gy * step + 2f),
                            size = androidx.compose.ui.geometry.Size(step * 0.68f, step * 0.68f),
                            cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx())
                        )
                    }
                }
            }
        }

        // Живой сияющий Орб/аттрактор строго в центре силуэта QR
        com.anongram.app.features.settings.security.ui.components.ShieldOrbView(
            size = 112.dp,
            pulseCount = ((shift + 1f) * 2f).toInt().coerceAtLeast(1)
        )
    }
}

data class QrMatrixData(
    val size: Int,
    val modules: BooleanArray
) {
    fun get(x: Int, y: Int): Boolean = modules[y * size + x]

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is QrMatrixData) return false
        return size == other.size && modules.contentEquals(other.modules)
    }

    override fun hashCode(): Int {
        var result = size
        result = 31 * result + modules.contentHashCode()
        return result
    }
}

object QrMatrixGenerator {
    fun encode(
        payload: String,
        margin: Int = 2,
        errorCorrection: ErrorCorrectionLevel = ErrorCorrectionLevel.M
    ): QrMatrixData {
        val levels = listOf(errorCorrection, ErrorCorrectionLevel.M, ErrorCorrectionLevel.L).distinct()
        var lastErr: Throwable? = null
        for (level in levels) {
            try {
                val hints = mapOf(
                    EncodeHintType.ERROR_CORRECTION to level,
                    EncodeHintType.MARGIN to margin,
                    EncodeHintType.CHARACTER_SET to "UTF-8"
                )
                val bitMatrix = QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, 0, 0, hints)
                val w = bitMatrix.width
                val h = bitMatrix.height
                val size = maxOf(w, h)
                val modules = BooleanArray(size * size)
                for (y in 0 until h) {
                    for (x in 0 until w) {
                        modules[y * size + x] = bitMatrix.get(x, y)
                    }
                }
                return QrMatrixData(size = size, modules = modules)
            } catch (t: Throwable) {
                lastErr = t
            }
        }
        throw lastErr ?: IllegalStateException("qr_encode_failed")
    }
}

/**
 * Чистая карточка QR-кода для входа с иконкой щита AnonGram строго по центру QR:
 * использует повышенную коррекцию ошибок [ErrorCorrectionLevel.H] (30%) и аккуратно
 * расчищает центральные модули под круглый бейдж щита, чтобы точки никогда не перекрывались.
 */
@Composable
fun CleanLoginQrCard(
    payload: String,
    modifier: Modifier = Modifier
) {
    val scheme = LocalAnonGramScheme.current
    val cameraPayload = remember(payload) {
        com.anongram.app.features.qr.domain.UniversalQrRouter.toCameraAppLink(payload)
    }
    val qrMatrix = remember(cameraPayload) {
        QrMatrixGenerator.encode(
            payload = cameraPayload,
            margin = 0,
            errorCorrection = ErrorCorrectionLevel.H
        )
    }
    val qrLightSurface = if (scheme.isDark) scheme.textPrimary else scheme.surface
    val qrDarkModules = if (scheme.isDark) scheme.background else scheme.textPrimary

    Surface(
        shape = RoundedCornerShape(28.dp),
        color = qrLightSurface,
        border = BorderStroke(1.5.dp, scheme.islandBorder),
        shadowElevation = 10.dp,
        modifier = modifier
            .fillMaxWidth(0.78f)
            .aspectRatio(1f)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .padding(20.dp),
            contentAlignment = Alignment.Center
        ) {
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f)
            ) {
                val n = qrMatrix.size
                if (n <= 0) return@Canvas
                val cell = this.size.width / n.toFloat()

                val finders = listOf(0 to 0, (n - 7) to 0, 0 to (n - 7))
                finders.forEach { (fx, fy) ->
                    val left = fx * cell
                    val top = fy * cell
                    val outerSize = cell * 7f
                    drawRoundRect(
                        color = qrDarkModules,
                        topLeft = Offset(left, top),
                        size = Size(outerSize, outerSize),
                        cornerRadius = CornerRadius(cell * 1.15f, cell * 1.15f)
                    )
                    drawRoundRect(
                        color = qrLightSurface,
                        topLeft = Offset(left + cell, top + cell),
                        size = Size(cell * 5f, cell * 5f),
                        cornerRadius = CornerRadius(cell * 0.75f, cell * 0.75f)
                    )
                    drawRoundRect(
                        color = qrDarkModules,
                        topLeft = Offset(left + cell * 2f, top + cell * 2f),
                        size = Size(cell * 3f, cell * 3f),
                        cornerRadius = CornerRadius(cell * 0.55f, cell * 0.55f)
                    )
                }

                // Чёткие модули вокруг компактной центральной зоны щита (не повреждают alignment pattern!)
                val centerCoord = n / 2f
                val centerCutoutRadius = n * 0.125f
                val dotGap = cell * 0.04f
                val dotSize = cell - dotGap * 2f
                val dotCorner = CornerRadius(dotSize * 0.22f, dotSize * 0.22f)
                for (y in 0 until n) {
                    for (x in 0 until n) {
                        val inTopLeft = x < 8 && y < 8
                        val inTopRight = x >= n - 8 && y < 8
                        val inBottomLeft = x < 8 && y >= n - 8
                        if (inTopLeft || inTopRight || inBottomLeft) continue

                        val dx = x + 0.5f - centerCoord
                        val dy = y + 0.5f - centerCoord
                        if (dx * dx + dy * dy <= centerCutoutRadius * centerCutoutRadius) continue

                        if (qrMatrix.get(x, y)) {
                            drawRoundRect(
                                color = qrDarkModules,
                                topLeft = Offset(x * cell + dotGap, y * cell + dotGap),
                                size = Size(dotSize, dotSize),
                                cornerRadius = dotCorner
                            )
                        }
                    }
                }
            }

            // Компактный центральный значок щита AnonGram (не перекрывает модули выравнивания QR)
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(scheme.accent)
                    .border(2.5.dp, qrLightSurface, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    painter = painterResource(id = R.drawable.ic_stat_anongram),
                    contentDescription = null,
                    tint = scheme.onAccent,
                    modifier = Modifier.size(22.dp)
                )
            }
        }
    }
}
