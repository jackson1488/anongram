package com.anongram.app.features.wallpapers.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.BlurOn
import androidx.compose.material.icons.outlined.Brush
import androidx.compose.material.icons.outlined.ScreenRotation
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import com.anongram.app.core.navigation.deferBackSwipeWhile
import com.anongram.app.core.ui.safeStatusBarPadding
import com.anongram.app.core.ui.safeNavigationBarPadding
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.features.wallpapers.logic.EditorViewModel
import com.anongram.app.features.wallpapers.ui.components.WallpaperMockChat

/**
 * Экран редактора обоев:
 * - Полноэкранный фон (с живым превью, затемнением, размытием и параллаксом)
 * - Превью чата с пузырями сообщений
 * - Регулировка затемнения свайпом (0..100%)
 * - Чипы «Размытие» и «Движение»
 * - Кнопка «Применить у меня»
 */
@Composable
fun WallpaperEditorScreen(
    chatId: String,
    viewModel: EditorViewModel,
    onBack: () -> Unit,
    onChangePhoto: () -> Unit,
    onApplied: () -> Unit,
    modifier: Modifier = Modifier
) {
    val state by viewModel.uiState.collectAsState()
    val strings = com.anongram.app.features.chats.input.i18n.LocalInputStrings.current
    WallpaperEditorContent(
        chatId = chatId,
        wallpaper = state.photoPath?.let {
            com.anongram.app.features.wallpapers.model.ResolvedWallpaper(
                com.anongram.app.features.wallpapers.model.WallpaperSource.Photo(it), state.dim, state.blur, state.motion)
        },
        dim = state.dim,
        blur = state.blur,
        motion = state.motion,
        busy = state.isSaving,
        applyLabel = strings.wallpaperEditorApplyLocal,
        onDimChange = viewModel::setDim,
        onToggleBlur = viewModel::toggleBlur,
        onToggleMotion = viewModel::toggleMotion,
        onBack = onBack,
        onChangePhoto = onChangePhoto,
        onApply = { viewModel.applyWallpaper(onApplied) },
        modifier = modifier
    )
}

/** Shared presentation: group callers supply their own draft and never mutate the local wallpaper repository. */
@Composable
internal fun WallpaperEditorContent(
    chatId: String,
    wallpaper: com.anongram.app.features.wallpapers.model.ResolvedWallpaper?,
    dim: Int,
    blur: Boolean,
    motion: Boolean,
    busy: Boolean,
    applyLabel: String,
    onDimChange: (Int) -> Unit,
    onToggleBlur: () -> Unit,
    onToggleMotion: () -> Unit,
    onBack: () -> Unit,
    onChangePhoto: () -> Unit,
    onApply: () -> Unit,
    modifier: Modifier = Modifier,
    errorText: String? = null,
    adaptWallpaperPolarity: Boolean = false
) {
    val base = LocalAnonGramScheme.current
    val strings = com.anongram.app.features.chats.input.i18n.LocalInputStrings.current
    var darkPreview by remember(base.isDark) { mutableStateOf(base.isDark) }
    val scheme = remember(base, darkPreview) {
        if (base.isDark == darkPreview) base else com.anongram.app.core.theme.ThemePaletteEngine.buildScheme(
            base.id, base.displayName, base.spec.copy(
                polarity = if(darkPreview) com.anongram.app.core.theme.ThemePolarity.DARK
                    else com.anongram.app.core.theme.ThemePolarity.LIGHT))
    }
    val latestDim by androidx.compose.runtime.rememberUpdatedState(dim)
    val changeDim by androidx.compose.runtime.rememberUpdatedState(onDimChange)
    var accumulatedDrag by remember { mutableFloatStateOf(0f) }
    val pill = RoundedCornerShape(24.dp)

    androidx.compose.runtime.CompositionLocalProvider(LocalAnonGramScheme provides scheme) {
        com.anongram.app.core.ui.AnonGramScreenSurface(modifier = modifier, applySystemBarsPadding = false) {
            WallpaperBackground(chatId = chatId, previewWallpaper = wallpaper,
                adaptWallpaperPolarity = adaptWallpaperPolarity, modifier = Modifier.fillMaxSize())
            Column(Modifier.fillMaxSize().safeStatusBarPadding().safeNavigationBarPadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal=10.dp,vertical=6.dp),
                    verticalAlignment=Alignment.CenterVertically) {
                    IconButton(onClick=onBack,modifier=Modifier.size(42.dp).clip(CircleShape)
                        .background(scheme.islandBg.copy(alpha=.86f))) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack,strings.back,tint=scheme.textPrimary)
                    }
                    Spacer(Modifier.width(10.dp))
                    Text(strings.chatWallpapersTitle,color=scheme.textPrimary,fontSize=20.sp,
                        fontWeight=FontWeight.SemiBold,modifier=Modifier.weight(1f))
                    IconButton(onClick=onChangePhoto,enabled=!busy,modifier=Modifier.size(42.dp).clip(CircleShape)
                        .background(scheme.islandBg.copy(alpha=.86f))) {
                        Icon(Icons.Outlined.Brush,strings.chatWallpapersGalleryBtn,tint=scheme.textPrimary)
                    }
                    Spacer(Modifier.width(6.dp))
                    IconButton(onClick={darkPreview=!darkPreview},modifier=Modifier.size(42.dp).clip(CircleShape)
                        .background(scheme.islandBg.copy(alpha=.86f))) {
                        Icon(if(darkPreview) Icons.Outlined.LightMode else Icons.Outlined.DarkMode,
                            if(darkPreview) strings.themePolarityLight else strings.themePolarityDark,tint=scheme.textPrimary)
                    }
                }
                Box(Modifier.align(Alignment.CenterHorizontally).clip(pill)
                    .background(scheme.islandBg.copy(alpha=.88f)).border(1.dp,scheme.islandBorder,pill)
                    .padding(horizontal=14.dp,vertical=6.dp)) {
                    Text(strings.chatWallpapersDimLabel + " ${dim}%",color=scheme.textPrimary,fontSize=12.sp)
                }
                Box(Modifier.weight(1f).fillMaxWidth()
                    .deferBackSwipeWhile { true }
                    .pointerInput(Unit) {
                        detectHorizontalDragGestures(
                            onDragStart = { accumulatedDrag = latestDim.toFloat() }
                        ) { change, amount ->
                            change.consume()
                            accumulatedDrag = (accumulatedDrag+amount/5f).coerceIn(0f,100f)
                            changeDim(accumulatedDrag.toInt())
                        }
                    },contentAlignment=Alignment.Center) {
                    WallpaperMockChat()
                }
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(topStart=24.dp,topEnd=24.dp))
                    .background(scheme.card.copy(alpha=.96f)).padding(16.dp)) {
                    androidx.compose.material3.Slider(value=dim.toFloat(),onValueChange={onDimChange(it.toInt())},
                        valueRange=0f..100f,enabled=!busy,colors=androidx.compose.material3.SliderDefaults.colors(
                            thumbColor=scheme.accent,activeTrackColor=scheme.accent,inactiveTrackColor=scheme.surface))
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                        EditorOptionChip(strings.chatWallpapersBlurLabel,Icons.Outlined.BlurOn,blur,onToggleBlur,Modifier.weight(1f))
                        EditorOptionChip(strings.chatWallpapersMotionLabel,Icons.Outlined.ScreenRotation,motion,onToggleMotion,Modifier.weight(1f))
                    }
                    if(errorText!=null) Text(errorText,color=scheme.textSecondary,fontSize=13.sp,modifier=Modifier.padding(top=8.dp))
                    Spacer(Modifier.height(14.dp))
                    Button(onClick=onApply,enabled=!busy,shape=pill,modifier=Modifier.fillMaxWidth().height(48.dp),
                        colors=ButtonDefaults.buttonColors(containerColor=scheme.accent,contentColor=scheme.onAccent)) {
                        if(busy) CircularProgressIndicator(color=scheme.onAccent,modifier=Modifier.size(20.dp),strokeWidth=2.dp)
                        else Text(applyLabel,color=scheme.onAccent,fontSize=15.sp,fontWeight=FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

/**
 * Интерактивный чип переключения эффектов (Размытие, Движение).
 */
@Composable
private fun EditorOptionChip(
    title: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    isActive: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val scheme = LocalAnonGramScheme.current
    val bg = if (isActive) scheme.accent else scheme.surface
    val contentColor = if (isActive) scheme.onAccent else scheme.textSecondary
    val borderColor = if (isActive) scheme.accent else scheme.cardBorder

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        modifier = modifier
            .clip(RoundedCornerShape(22.dp))
            .background(bg)
            .border(1.dp, borderColor, RoundedCornerShape(22.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = contentColor,
            modifier = Modifier.size(18.dp)
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = title,
            color = contentColor,
            fontSize = 13.sp,
            fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal
        )
    }
}
