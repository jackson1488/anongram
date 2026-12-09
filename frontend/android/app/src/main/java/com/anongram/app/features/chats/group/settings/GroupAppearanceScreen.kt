package com.anongram.app.features.chats.group.settings

import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.AddPhotoAlternate
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.anongram.app.core.theme.AnonGramThemes
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.theme.LocalThemeController
import com.anongram.app.core.theme.rememberThemeRevealLauncher
import com.anongram.app.core.ui.AnonGramGlassHeaderColumn
import com.anongram.app.core.ui.AnonGramScreenSurface
import com.anongram.app.core.ui.safeStatusBarPadding
import com.anongram.app.features.chats.group.data.GroupAvatarStore
import com.anongram.app.features.chats.group.domain.GroupAppearanceUi
import com.anongram.app.features.chats.group.domain.GroupDetailsUi
import com.anongram.app.features.chats.group.i18n.GroupI18n
import com.anongram.app.features.profile.avatar.ProfileAvatar
import com.anongram.app.features.profile.avatar.ProfileAvatarView
import com.anongram.app.features.settings.animations.data.AnimationsSettingsStore
import com.anongram.app.features.settings.common.ui.settingsGlassPill
import com.anongram.app.features.wallpapers.api.WallpaperModule
import com.anongram.app.features.wallpapers.logic.EditorViewModel
import com.anongram.app.features.wallpapers.model.ResolvedWallpaper
import com.anongram.app.features.wallpapers.model.ThemePreset
import com.anongram.app.features.wallpapers.model.Wallpaper
import com.anongram.app.features.wallpapers.model.WallpaperSource
import com.anongram.app.features.wallpapers.ui.WallpaperBackground
import com.anongram.app.features.wallpapers.ui.WallpaperEditorScreen
import com.anongram.app.features.wallpapers.ui.components.CustomGalleryPickerSheet
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.launch

private val SOLID_SWATCHES = listOf(
    Color(0xFF4285F4),
    Color(0xFF43A047),
    Color(0xFFD97724),
    Color(0xFFC65345),
    Color(0xFF8E54E9),
    Color(0xFF2FA4B8),
    Color(0xFFB44374),
    Color(0xFF748494)
)

private val SPLIT_SWATCHES = listOf(
    Color(0xFF3E84D6) to Color(0xFF7FD1F5),
    Color(0xFF439A4A) to Color(0xFF9CD454),
    Color(0xFFC87D28) to Color(0xFFF3B340),
    Color(0xFFC45243) to Color(0xFFF4896B),
    Color(0xFF8A4CE2) to Color(0xFFD67CE8),
    Color(0xFF289CB0) to Color(0xFF7BE3C6),
    Color(0xFFBD4775) to Color(0xFFF28B9C),
    Color(0xFF6B7B8C) to Color(0xFFB5C2CF)
)

private val EMOJI_CHOICES = listOf("", "✨", "\uD83D\uDD25", "\uD83D\uDC8E", "\uD83D\uDE0E", "\uD83D\uDEE1\uFE0F", "\uD83C\uDF19", "⚡", "\uD83D\uDC51", "\uD83C\uDF40")

/**
 * Экран оформления группы (без уровней/бустов — все настройки бесплатны).
 * Использует наши обои [ThemePreset.MainPresets], кастомную шторку [CustomGalleryPickerSheet] и редактор [WallpaperEditorScreen],
 * а также переключение светлой/тёмной темы с эффектом капли [rememberThemeRevealLauncher] во всём приложении.
 */
@Composable
fun GroupAppearanceScreen(
    group: GroupDetailsUi,
    onApply: (GroupAppearanceUi) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scheme = LocalAnonGramScheme.current
    val themeController = LocalThemeController.current
    val revealLauncher = rememberThemeRevealLauncher()
    val strings = GroupI18n.current
    val animState by AnimationsSettingsStore.state.collectAsState()
    val hazeState = remember { HazeState() }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val headerScrollFraction by remember {
        derivedStateOf {
            if (listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 8) 1f else 0f
        }
    }

    var colorIndex by remember(group.groupId) { mutableIntStateOf(group.appearance.profileColorIndex) }
    var bgEmoji by remember(group.groupId) { mutableStateOf(group.appearance.backgroundEmoji) }
    var emojiPack by remember(group.groupId) { mutableStateOf(group.appearance.emojiPackName) }
    var emojiStatus by remember(group.groupId) { mutableStateOf(group.appearance.emojiStatus) }
    var wallpaperId by remember(group.groupId) { mutableStateOf(group.appearance.wallpaperId) }

    var pickerTarget by remember { mutableStateOf<String?>(null) }
    var showGallerySheet by remember { mutableStateOf(false) }
    var editingPhotoUri by remember { mutableStateOf<Uri?>(null) }
    var toggleOrigin by remember { mutableStateOf(Offset.Zero) }

    val groupAvatars by GroupAvatarStore.avatarsByGroup.collectAsState()
    val primaryAvatar = groupAvatars[group.groupId]?.firstOrNull() ?: ProfileAvatar.None

    val wallpaperRepo = remember(context) { WallpaperModule.getRepository(context) }

    val selectedSwatchColor = remember(colorIndex, scheme.accent) {
        when {
            colorIndex in 0..7 -> SOLID_SWATCHES[colorIndex]
            colorIndex in 8..15 -> SPLIT_SWATCHES[colorIndex - 8].first
            else -> scheme.accent
        }
    }

    val previewWallpaper: ResolvedWallpaper? = remember(wallpaperId) {
        when {
            wallpaperId.isBlank() -> ResolvedWallpaper.Empty
            wallpaperId == "custom_editor" -> null // читаем из WallpaperBackground(chatId)
            else -> {
                val preset = ThemePreset.find(wallpaperId)
                ResolvedWallpaper(source = WallpaperSource.Theme(preset.id))
            }
        }
    }

    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()

    AnonGramScreenSurface(applySystemBarsPadding = false, modifier = modifier.fillMaxSize()) {
        Box(modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .hazeSource(hazeState),
                contentPadding = PaddingValues(
                    top = statusBarTop + 88.dp,
                    bottom = 104.dp,
                    start = 14.dp,
                    end = 14.dp
                ),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Шапка превью профиля группы
                item(key = "profile_banner") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(22.dp))
                            .background(selectedSwatchColor.copy(alpha = 0.24f))
                            .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(22.dp))
                            .padding(vertical = 20.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(
                                modifier = Modifier
                                    .size(72.dp)
                                    .clip(CircleShape)
                                    .background(selectedSwatchColor)
                                    .border(2.dp, scheme.onAccent.copy(alpha = 0.4f), CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                if (primaryAvatar !is ProfileAvatar.None) {
                                    ProfileAvatarView(
                                        avatar = primaryAvatar,
                                        displayName = group.title,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                } else {
                                    Text(
                                        text = group.title.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "G",
                                        color = scheme.onAccent,
                                        fontSize = 30.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                            Spacer(Modifier.height(10.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = group.title,
                                    color = scheme.textPrimary,
                                    fontSize = 18.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (emojiStatus.isNotBlank()) {
                                    Spacer(Modifier.width(6.dp))
                                    Text(text = emojiStatus, fontSize = 16.sp)
                                }
                            }
                            Text(
                                text = strings.membersCount(group.members.size),
                                color = scheme.textSecondary,
                                fontSize = 13.sp
                            )
                            if (bgEmoji.isNotBlank()) {
                                Spacer(Modifier.height(4.dp))
                                Text(text = "$bgEmoji  $bgEmoji  $bgEmoji", fontSize = 13.sp)
                            }
                        }
                    }
                }

                // Палитра цветов + фоновый эмодзи + сброс
                item(key = "colors_card") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(20.dp))
                                .background(scheme.card)
                                .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                                .padding(vertical = 12.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                SOLID_SWATCHES.forEachIndexed { idx, col ->
                                    SwatchCircle(
                                        selected = colorIndex == idx,
                                        ringColor = scheme.onAccent,
                                        onClick = { colorIndex = idx }
                                    ) {
                                        Box(modifier = Modifier.fillMaxSize().background(col))
                                    }
                                }
                            }
                            Spacer(Modifier.height(10.dp))
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                SPLIT_SWATCHES.forEachIndexed { idx, (c1, c2) ->
                                    val globalIdx = 8 + idx
                                    SwatchCircle(
                                        selected = colorIndex == globalIdx,
                                        ringColor = scheme.onAccent,
                                        onClick = { colorIndex = globalIdx }
                                    ) {
                                        Canvas(modifier = Modifier.fillMaxSize()) {
                                            drawRect(c1)
                                            val path = Path().apply {
                                                moveTo(size.width, 0f)
                                                lineTo(size.width, size.height)
                                                lineTo(0f, size.height)
                                                close()
                                            }
                                            drawPath(path, c2)
                                        }
                                    }
                                }
                            }
                            Spacer(Modifier.height(12.dp))
                            HorizontalDivider(color = scheme.divider, thickness = 0.5.dp)
                            AppearanceOptionRow(
                                title = strings.appearanceBgEmoji,
                                value = bgEmoji.ifBlank { strings.appearanceNone },
                                onClick = { pickerTarget = "bg_emoji" }
                            )
                            HorizontalDivider(color = scheme.divider, thickness = 0.5.dp)
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        colorIndex = -1
                                        bgEmoji = ""
                                    }
                                    .padding(horizontal = 16.dp, vertical = 14.dp)
                            ) {
                                Text(
                                    text = strings.appearanceResetColor,
                                    color = scheme.accent,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }
                        Text(
                            text = strings.appearanceColorFooter,
                            color = scheme.textSecondary,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(horizontal = 10.dp)
                        )
                    }
                }

                // Набор эмодзи и статус
                item(key = "emoji_pack_card") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(20.dp))
                                .background(scheme.card)
                                .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                        ) {
                            AppearanceOptionRow(
                                title = strings.appearanceEmojiPack,
                                value = emojiPack.ifBlank { strings.appearanceNone },
                                onClick = { pickerTarget = "emoji_pack" }
                            )
                        }
                        Text(
                            text = strings.appearanceEmojiPackFooter,
                            color = scheme.textSecondary,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(horizontal = 10.dp)
                        )
                    }
                }

                item(key = "emoji_status_card") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(20.dp))
                                .background(scheme.card)
                                .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                        ) {
                            AppearanceOptionRow(
                                title = strings.appearanceEmojiStatus,
                                value = emojiStatus.ifBlank { strings.appearanceNone },
                                onClick = { pickerTarget = "emoji_status" }
                            )
                        }
                        Text(
                            text = strings.appearanceStatusFooter,
                            color = scheme.textSecondary,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(horizontal = 10.dp)
                        )
                    }
                }

                // Превью чата + наши обои (без шейдерных) + кастомная шторка галереи и редактор
                item(key = "wallpaper_preview_card") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(20.dp))
                                .background(scheme.card)
                                .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                        ) {
                            // Живое превью чата (наши обои + аватар собеседника слева, без моего аватара справа)
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(176.dp)
                                    .background(scheme.background)
                            ) {
                                WallpaperBackground(
                                    chatId = group.groupId,
                                    previewWallpaper = previewWallpaper,
                                    modifier = Modifier.fillMaxSize()
                                )
                                Column(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(14.dp),
                                    verticalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(verticalAlignment = Alignment.Top) {
                                        Box(
                                            modifier = Modifier
                                                .padding(top = 2.dp)
                                                .size(28.dp)
                                                .clip(CircleShape)
                                                .background(selectedSwatchColor),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text("M", color = scheme.onAccent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                        }
                                        Spacer(Modifier.width(8.dp))
                                        Column(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(16.dp))
                                                .background(scheme.incomingBubbleBg.copy(alpha = 0.94f))
                                                .padding(horizontal = 12.dp, vertical = 8.dp)
                                        ) {
                                            Row(
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Text(
                                                    text = "Моника",
                                                    color = selectedSwatchColor,
                                                    fontSize = 12.sp,
                                                    fontWeight = FontWeight.SemiBold
                                                )
                                                Text(
                                                    text = "Админ",
                                                    color = scheme.textSecondary,
                                                    fontSize = 10.sp
                                                )
                                            }
                                            Text(
                                                text = strings.memberTagPreviewSample,
                                                color = scheme.incomingText,
                                                fontSize = 13.sp
                                            )
                                        }
                                    }
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.End)
                                            .clip(RoundedCornerShape(16.dp))
                                            .background(selectedSwatchColor)
                                            .padding(horizontal = 12.dp, vertical = 8.dp)
                                    ) {
                                        Text(
                                            text = "PQC v2 ✓✓",
                                            color = scheme.onAccent,
                                            fontSize = 13.sp
                                        )
                                    }
                                }
                            }

                            Spacer(Modifier.height(12.dp))
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                item(key = "wp_none") {
                                    Column(
                                        modifier = Modifier
                                            .width(74.dp)
                                            .height(102.dp)
                                            .clip(RoundedCornerShape(14.dp))
                                            .background(scheme.surface)
                                            .border(
                                                width = if (wallpaperId.isBlank()) 2.dp else 0.8.dp,
                                                color = if (wallpaperId.isBlank()) scheme.accent else scheme.cardBorder,
                                                shape = RoundedCornerShape(14.dp)
                                            )
                                            .clickable { wallpaperId = "" }
                                            .padding(6.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = strings.appearanceNoWallpaper,
                                            color = scheme.textSecondary,
                                            fontSize = 10.sp,
                                            maxLines = 2
                                        )
                                        Icon(
                                            imageVector = Icons.Outlined.Close,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.size(22.dp)
                                        )
                                        Spacer(Modifier.height(2.dp))
                                    }
                                }
                                item(key = "wp_pick_photo") {
                                    Column(
                                        modifier = Modifier
                                            .width(74.dp)
                                            .height(102.dp)
                                            .clip(RoundedCornerShape(14.dp))
                                            .background(scheme.surface)
                                            .border(
                                                width = if (wallpaperId == "custom_editor") 2.dp else 0.8.dp,
                                                color = if (wallpaperId == "custom_editor") scheme.accent else scheme.cardBorder,
                                                shape = RoundedCornerShape(14.dp)
                                            )
                                            .clickable { showGallerySheet = true }
                                            .padding(6.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.AddPhotoAlternate,
                                            contentDescription = null,
                                            tint = scheme.accent,
                                            modifier = Modifier.size(24.dp)
                                        )
                                        Spacer(Modifier.height(4.dp))
                                        Text(
                                            text = strings.selectPhoto,
                                            color = scheme.textSecondary,
                                            fontSize = 10.sp,
                                            maxLines = 2
                                        )
                                    }
                                }
                                items(ThemePreset.MainPresets, key = { it.id }) { preset ->
                                    val selected = wallpaperId == preset.id
                                    Box(
                                        modifier = Modifier
                                            .width(74.dp)
                                            .height(102.dp)
                                            .clip(RoundedCornerShape(14.dp))
                                            .background(
                                                Brush.verticalGradient(
                                                    listOf(preset.primaryColor, preset.secondaryColor, preset.tertiaryColor)
                                                )
                                            )
                                            .border(
                                                width = if (selected) 2.dp else 0.8.dp,
                                                color = if (selected) scheme.accent else scheme.cardBorder,
                                                shape = RoundedCornerShape(14.dp)
                                            )
                                            .clickable { wallpaperId = preset.id }
                                            .padding(6.dp)
                                    ) {
                                        Text(
                                            text = preset.emojiBadge,
                                            fontSize = 18.sp,
                                            modifier = Modifier.align(Alignment.Center)
                                        )
                                        Text(
                                            text = preset.title.substringBefore(" "),
                                            color = Color.White,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            modifier = Modifier.align(Alignment.BottomCenter)
                                        )
                                    }
                                }
                            }
                            Spacer(Modifier.height(12.dp))
                            Text(
                                text = strings.appearanceWallpaperTitle,
                                color = scheme.textPrimary,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                            )
                        }
                        Text(
                            text = strings.appearanceWallpaperFooter,
                            color = scheme.textSecondary,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(horizontal = 10.dp)
                        )
                    }
                }
            }

            // Топбар с эффектом капли смены темы во всём приложении
            AnonGramGlassHeaderColumn(
                hazeState = hazeState,
                glassBlurEnabled = animState.glassBlurEnabled,
                scrollFraction = headerScrollFraction,
                modifier = Modifier.align(Alignment.TopCenter)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .safeStatusBarPadding()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .settingsGlassPill(hazeState, CircleShape, animState.glassBlurEnabled)
                            .clickable(onClick = onBack),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = strings.back,
                            tint = scheme.textPrimary
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Text(
                        text = strings.appearance,
                        color = scheme.textPrimary,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f)
                    )
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .onGloballyPositioned { toggleOrigin = it.boundsInRoot().center }
                            .clip(CircleShape)
                            .settingsGlassPill(hazeState, CircleShape, animState.glassBlurEnabled)
                            .clickable {
                                val nextThemeId = if (scheme.isDark) {
                                    AnonGramThemes.AnonVioletLight.id
                                } else {
                                    AnonGramThemes.AnonVioletDark.id
                                }
                                revealLauncher(toggleOrigin) {
                                    themeController?.selectTheme(nextThemeId)
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = if (scheme.isDark) Icons.Outlined.LightMode else Icons.Outlined.DarkMode,
                            contentDescription = null,
                            tint = scheme.textPrimary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            // Нижняя капсульная кнопка «Применить изменения»
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Transparent, scheme.background.copy(alpha = 0.95f))
                        )
                    )
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 14.dp)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                        .clip(RoundedCornerShape(24.dp))
                        .background(scheme.accent)
                        .clickable {
                            scope.launch {
                                if (wallpaperId.isBlank()) {
                                    wallpaperRepo.saveWallpaper(Wallpaper(chatId = group.groupId, source = WallpaperSource.None))
                                } else if (wallpaperId != "custom_editor") {
                                    wallpaperRepo.saveWallpaper(Wallpaper(chatId = group.groupId, source = WallpaperSource.Theme(wallpaperId)))
                                }
                            }
                            onApply(
                                GroupAppearanceUi(
                                    profileColorIndex = colorIndex,
                                    backgroundEmoji = bgEmoji,
                                    emojiPackName = emojiPack,
                                    emojiStatus = emojiStatus,
                                    wallpaperId = wallpaperId
                                )
                            )
                            onBack()
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = strings.appearanceApplyChanges,
                        color = scheme.onAccent,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            // Наш кастомный редактор обоев для выбранного фото
            val editorUri = editingPhotoUri
            if (editorUri != null) {
                val editorVm = remember(editorUri, group.groupId) {
                    EditorViewModel(
                        chatId = group.groupId,
                        repository = wallpaperRepo,
                        initialPhotoPath = editorUri.toString()
                    )
                }
                Box(modifier = Modifier.fillMaxSize().zIndex(25f)) {
                    WallpaperEditorScreen(
                        chatId = group.groupId,
                        viewModel = editorVm,
                        onBack = { editingPhotoUri = null },
                        onChangePhoto = {
                            editingPhotoUri = null
                            showGallerySheet = true
                        },
                        onApplied = {
                            wallpaperId = "custom_editor"
                            editingPhotoUri = null
                        }
                    )
                }
            }
        }
    }

    if (showGallerySheet) {
        CustomGalleryPickerSheet(
            onPickUri = { uri ->
                showGallerySheet = false
                editingPhotoUri = uri
            },
            onDismiss = { showGallerySheet = false }
        )
    }

    if (pickerTarget != null) {
        val target = pickerTarget!!
        AlertDialog(
            onDismissRequest = { pickerTarget = null },
            containerColor = scheme.card,
            titleContentColor = scheme.textPrimary,
            textContentColor = scheme.textSecondary,
            title = {
                Text(
                    text = when (target) {
                        "bg_emoji" -> strings.appearanceBgEmoji
                        "emoji_pack" -> strings.appearanceEmojiPack
                        else -> strings.appearanceEmojiStatus
                    }
                )
            },
            text = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    EMOJI_CHOICES.take(5).forEach { em ->
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(scheme.surface)
                                .clickable {
                                    when (target) {
                                        "bg_emoji" -> bgEmoji = em
                                        "emoji_pack" -> emojiPack = if (em.isBlank()) "" else "AnonPack $em"
                                        else -> emojiStatus = em
                                    }
                                    pickerTarget = null
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(text = em.ifBlank { "✕" }, fontSize = 18.sp, color = scheme.textPrimary)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { pickerTarget = null }) {
                    Text(strings.cancel, color = scheme.accent)
                }
            }
        )
    }
}

@Composable
private fun SwatchCircle(
    selected: Boolean,
    ringColor: Color,
    onClick: () -> Unit,
    content: @Composable () -> Unit
) {
    Box(
        modifier = Modifier
            .size(34.dp)
            .clip(CircleShape)
            .then(
                if (selected) Modifier.border(2.dp, ringColor, CircleShape).padding(3.dp)
                else Modifier
            )
            .clip(CircleShape)
            .clickable(onClick = onClick)
    ) {
        content()
    }
}

@Composable
private fun AppearanceOptionRow(
    title: String,
    value: String,
    onClick: () -> Unit
) {
    val scheme = LocalAnonGramScheme.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            color = scheme.textPrimary,
            fontSize = 15.sp,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = value,
            color = scheme.accent,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium
        )
    }
}
