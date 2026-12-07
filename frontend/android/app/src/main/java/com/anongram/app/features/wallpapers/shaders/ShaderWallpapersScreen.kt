package com.anongram.app.features.wallpapers.shaders

import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.BlurOn
import androidx.compose.material.icons.outlined.ScreenRotation
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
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
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.theme.rememberOutgoingBubbleBrush
import com.anongram.app.core.ui.AnonToastController
import com.anongram.app.features.chats.input.i18n.LocalInputStrings
import com.anongram.app.features.settings.common.ui.SettingsGlassScaffold

/**
 * Подраздел «Шейдерные обои» внутри «Обои чата» (и при выборе обоев конкретного чата):
 * - Чистое живое превью без отпечатков, хэшей и лишних наложений (тап запускает световую волну);
 * - Сетка всех 10 процедурных/шейдерных стилей;
 * - Настройки режима анимации (Eco-сон / Живые / Статика), палитры (Ключи чата / Тема),
 *   отклика на печать, скорости, насыщенности, затемнения, размытия и параллакса.
 */
@Composable
fun ShaderWallpapersScreen(
    previewChatId: String,
    isGlobalScope: Boolean,
    initialConfig: ShaderWallpaperConfig,
    initialDim: Int,
    initialBlur: Boolean,
    initialMotion: Boolean,
    onApply: (ShaderWallpaperConfig, Int, Boolean, Boolean) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val scheme = LocalAnonGramScheme.current
    val strings = ShaderWallpaperI18n.current
    val inputStrings = LocalInputStrings.current

    var config by remember(initialConfig) { mutableStateOf(initialConfig) }
    var dim by remember(initialDim) { mutableIntStateOf(initialDim.coerceIn(0, 100)) }
    var blur by remember(initialBlur) { mutableStateOf(initialBlur) }
    var motion by remember(initialMotion) { mutableStateOf(initialMotion) }
    var pulseCounter by remember { mutableIntStateOf(0) }

    val switchColors = SwitchDefaults.colors(
        checkedThumbColor = scheme.onAccent,
        checkedTrackColor = scheme.accent,
        uncheckedThumbColor = scheme.textSecondary,
        uncheckedTrackColor = scheme.surface
    )

    SettingsGlassScaffold(
        title = strings.screenTitle,
        onBack = onBack,
        backContentDescription = strings.back,
        modifier = modifier
    ) {
        // 1. Чистое живое превью (без отпечатков ключей!)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(232.dp)
                .clip(RoundedCornerShape(24.dp))
                .border(1.dp, scheme.cardBorder, RoundedCornerShape(24.dp))
                .clickable { pulseCounter += 1 }
        ) {
            ShaderWallpaperCanvas(
                chatId = previewChatId,
                config = config,
                manualPulseCounter = pulseCounter,
                modifier = Modifier
                    .fillMaxSize()
                    .then(
                        if (blur && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            Modifier.blur(18.dp)
                        } else {
                            Modifier
                        }
                    )
            )
            if (dim > 0) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = (dim / 100f).coerceIn(0f, 0.85f)))
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(14.dp),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(scheme.islandBg.copy(alpha = 0.84f))
                            .border(0.8.dp, scheme.islandBorder, RoundedCornerShape(50))
                            .padding(horizontal = 12.dp, vertical = 5.dp)
                    ) {
                        Text(
                            text = strings.styleName(config.style),
                            color = scheme.textPrimary,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.74f)
                            .clip(RoundedCornerShape(18.dp, 18.dp, 18.dp, 6.dp))
                            .background(scheme.incomingBubbleBg)
                            .border(0.8.dp, scheme.incomingBubbleBorder, RoundedCornerShape(18.dp, 18.dp, 18.dp, 6.dp))
                            .padding(horizontal = 12.dp, vertical = 9.dp)
                    ) {
                        Text(
                            text = inputStrings.themePreviewIncoming,
                            color = scheme.incomingText,
                            fontSize = 13.sp
                        )
                    }

                    Box(
                        modifier = Modifier.fillMaxWidth(),
                        contentAlignment = Alignment.CenterEnd
                    ) {
                        val outBrush = rememberOutgoingBubbleBrush(scheme)
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(0.70f)
                                .clip(RoundedCornerShape(18.dp, 18.dp, 6.dp, 18.dp))
                                .background(outBrush)
                                .padding(horizontal = 12.dp, vertical = 9.dp)
                        ) {
                            Text(
                                text = inputStrings.themePreviewOutgoing(strings.styleName(config.style)),
                                color = scheme.outgoingText,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = strings.previewTapHint,
            color = scheme.textSecondary,
            fontSize = 12.sp,
            modifier = Modifier.padding(horizontal = 8.dp)
        )

        Spacer(modifier = Modifier.height(14.dp))

        // 2. Кнопка применения (капсула)
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = scheme.accent,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .clickable {
                    onApply(config, dim, blur, motion)
                    AnonToastController.show(strings.appliedToast)
                }
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = Icons.Outlined.AutoAwesome,
                    contentDescription = null,
                    tint = scheme.onAccent,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (isGlobalScope) strings.applyAllChatsBtn else strings.applyThisChatBtn,
                    color = scheme.onAccent,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        Spacer(modifier = Modifier.height(18.dp))

        // 3. Сетка стилей шейдерных обоев (2 колонки)
        Text(
            text = strings.stylesHeader,
            color = scheme.accent,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 6.dp)
        )
        Spacer(modifier = Modifier.height(10.dp))

        val allStyles = ShaderWallpaperStyle.entries
        allStyles.chunked(2).forEach { rowStyles ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                rowStyles.forEach { st ->
                    val selected = config.style == st
                    ShaderStyleTile(
                        previewChatId = previewChatId,
                        style = st,
                        paletteMode = config.paletteMode,
                        title = strings.styleName(st),
                        subtitle = strings.styleDesc(st),
                        selected = selected,
                        onClick = {
                            config = config.copy(styleId = st.id)
                            pulseCounter += 1
                        },
                        modifier = Modifier.weight(1f)
                    )
                }
                if (rowStyles.size == 1) {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
        }

        Spacer(modifier = Modifier.height(8.dp))

        // 4. Карточка настроек шейдерных обоев
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(scheme.card)
                .border(0.8.dp, scheme.cardBorder, RoundedCornerShape(22.dp))
                .padding(horizontal = 16.dp, vertical = 14.dp)
        ) {
            Text(
                text = strings.settingsHeader,
                color = scheme.accent,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold
            )

            Spacer(modifier = Modifier.height(12.dp))

            // Режим анимации (Eco-сон / Живые / Статика)
            Text(
                text = strings.motionModeLabel,
                color = scheme.textPrimary,
                fontSize = 14.5.sp,
                fontWeight = FontWeight.Medium
            )
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ShaderModeChip(
                    label = strings.motionEco,
                    selected = config.motionMode == ShaderMotionMode.ECO_SLEEP,
                    onClick = { config = config.copy(motionMode = ShaderMotionMode.ECO_SLEEP) },
                    modifier = Modifier.weight(1f)
                )
                ShaderModeChip(
                    label = strings.motionLive,
                    selected = config.motionMode == ShaderMotionMode.LIVE,
                    onClick = { config = config.copy(motionMode = ShaderMotionMode.LIVE) },
                    modifier = Modifier.weight(1f)
                )
                ShaderModeChip(
                    label = strings.motionStatic,
                    selected = config.motionMode == ShaderMotionMode.STATIC,
                    onClick = { config = config.copy(motionMode = ShaderMotionMode.STATIC) },
                    modifier = Modifier.weight(1f)
                )
            }
            if (config.motionMode == ShaderMotionMode.ECO_SLEEP) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = strings.motionEcoHint,
                    color = scheme.textSecondary,
                    fontSize = 11.5.sp,
                    lineHeight = 15.sp
                )
            }

            Spacer(modifier = Modifier.height(14.dp))
            HorizontalDivider(color = scheme.divider, thickness = 0.5.dp)
            Spacer(modifier = Modifier.height(14.dp))

            // Палитра (Ключи чата / Тема приложения)
            Text(
                text = strings.paletteModeLabel,
                color = scheme.textPrimary,
                fontSize = 14.5.sp,
                fontWeight = FontWeight.Medium
            )
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ShaderModeChip(
                    label = strings.paletteKeyPair,
                    selected = config.paletteMode == ShaderPaletteMode.KEY_PAIR,
                    onClick = { config = config.copy(paletteMode = ShaderPaletteMode.KEY_PAIR) },
                    modifier = Modifier.weight(1f)
                )
                ShaderModeChip(
                    label = strings.paletteAppTheme,
                    selected = config.paletteMode == ShaderPaletteMode.APP_THEME,
                    onClick = { config = config.copy(paletteMode = ShaderPaletteMode.APP_THEME) },
                    modifier = Modifier.weight(1f)
                )
            }
            if (config.paletteMode == ShaderPaletteMode.KEY_PAIR) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = strings.paletteKeyPairHint,
                    color = scheme.textSecondary,
                    fontSize = 11.5.sp,
                    lineHeight = 15.sp
                )
            }

            Spacer(modifier = Modifier.height(14.dp))
            HorizontalDivider(color = scheme.divider, thickness = 0.5.dp)
            Spacer(modifier = Modifier.height(10.dp))

            // Отклик на печать и отправку
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = config.motionMode != ShaderMotionMode.STATIC) {
                        config = config.copy(reactToTyping = !config.reactToTyping)
                    }
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                    Text(
                        text = strings.reactToTypingTitle,
                        color = scheme.textPrimary,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = strings.reactToTypingDesc,
                        color = scheme.textSecondary,
                        fontSize = 12.sp,
                        lineHeight = 16.sp
                    )
                }
                Switch(
                    checked = config.reactToTyping && config.motionMode != ShaderMotionMode.STATIC,
                    enabled = config.motionMode != ShaderMotionMode.STATIC,
                    onCheckedChange = { config = config.copy(reactToTyping = it) },
                    colors = switchColors
                )
            }

            if (config.motionMode != ShaderMotionMode.STATIC) {
                Spacer(modifier = Modifier.height(10.dp))
                ShaderSliderRow(
                    label = strings.speedLabel,
                    valueLabel = "${(config.speed * 100).toInt()}%",
                    value = config.speed,
                    range = 0.4f..1.8f,
                    onValueChange = { config = config.copy(speed = it) }
                )
            }

            Spacer(modifier = Modifier.height(8.dp))
            ShaderSliderRow(
                label = strings.intensityLabel,
                valueLabel = "${(config.intensity * 100).toInt()}%",
                value = config.intensity,
                range = 0.4f..1.4f,
                onValueChange = { config = config.copy(intensity = it) }
            )

            Spacer(modifier = Modifier.height(8.dp))
            ShaderSliderRow(
                label = strings.dimLabel,
                valueLabel = "$dim%",
                value = dim.toFloat(),
                range = 0f..80f,
                onValueChange = { dim = it.toInt() }
            )

            Spacer(modifier = Modifier.height(10.dp))
            HorizontalDivider(color = scheme.divider, thickness = 0.5.dp)
            Spacer(modifier = Modifier.height(10.dp))

            // Размытие
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { blur = !blur }
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Outlined.BlurOn,
                    contentDescription = null,
                    tint = scheme.accent,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = strings.blurTitle,
                    color = scheme.textPrimary,
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f)
                )
                Switch(
                    checked = blur,
                    onCheckedChange = { blur = it },
                    colors = switchColors
                )
            }

            Spacer(modifier = Modifier.height(6.dp))

            // Параллакс от наклона
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { motion = !motion }
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Outlined.ScreenRotation,
                    contentDescription = null,
                    tint = scheme.accent,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = strings.motionParallaxTitle,
                    color = scheme.textPrimary,
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f)
                )
                Switch(
                    checked = motion,
                    onCheckedChange = { motion = it },
                    colors = switchColors
                )
            }
        }

        Spacer(modifier = Modifier.height(24.dp))
    }
}

@Composable
private fun ShaderStyleTile(
    previewChatId: String,
    style: ShaderWallpaperStyle,
    paletteMode: ShaderPaletteMode,
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val scheme = LocalAnonGramScheme.current
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(20.dp))
            .background(scheme.card)
            .border(
                width = if (selected) 2.dp else 0.8.dp,
                color = if (selected) scheme.accent else scheme.cardBorder,
                shape = RoundedCornerShape(20.dp)
            )
            .clickable(onClick = onClick)
            .padding(8.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1.42f)
                .clip(RoundedCornerShape(14.dp))
        ) {
            ShaderWallpaperCanvas(
                chatId = previewChatId,
                config = ShaderWallpaperConfig(
                    styleId = style.id,
                    motionMode = ShaderMotionMode.STATIC,
                    paletteMode = paletteMode,
                    reactToTyping = false
                ),
                isMiniature = true,
                modifier = Modifier.fillMaxSize()
            )
            if (selected) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(scheme.accent),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        tint = scheme.onAccent,
                        modifier = Modifier.size(14.dp)
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(7.dp))
        Text(
            text = title,
            color = scheme.textPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 4.dp)
        )
        Text(
            text = subtitle,
            color = scheme.textSecondary,
            fontSize = 11.sp,
            lineHeight = 14.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
        )
    }
}

@Composable
private fun ShaderModeChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val scheme = LocalAnonGramScheme.current
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = if (selected) scheme.accent else scheme.surface,
        border = if (selected) null else BorderStroke(0.8.dp, scheme.divider),
        modifier = modifier
            .clip(RoundedCornerShape(22.dp))
            .clickable(onClick = onClick)
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 9.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = label,
                color = if (selected) scheme.onAccent else scheme.textPrimary,
                fontSize = 12.5.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun ShaderSliderRow(
    label: String,
    valueLabel: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit
) {
    val scheme = LocalAnonGramScheme.current
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                color = scheme.textPrimary,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = valueLabel,
                color = scheme.accent,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = range,
            colors = SliderDefaults.colors(
                thumbColor = scheme.accent,
                activeTrackColor = scheme.accent,
                inactiveTrackColor = scheme.surface
            )
        )
    }
}
