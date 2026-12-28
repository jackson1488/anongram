package com.anongram.app.features.chats.group.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.theme.AnonGramScheme
import com.anongram.app.core.theme.AnonGramThemes
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.theme.ThemePaletteEngine
import com.anongram.app.core.theme.ThemeSpec
import com.anongram.app.core.ui.AnonGramScreenSurface
import com.anongram.app.features.chats.group.domain.GroupAppearanceUi
import com.anongram.app.features.chats.group.domain.GroupDetailsUi
import com.anongram.app.features.chats.group.i18n.GroupI18n
import com.anongram.app.features.settings.chat_settings.ui.components.FullOsColorPaletteSheet
import com.anongram.app.features.wallpapers.api.WallpaperProvider
import com.anongram.app.features.wallpapers.model.ResolvedWallpaper
import com.anongram.app.features.wallpapers.model.ThemePreset
import com.anongram.app.features.wallpapers.model.WallpaperSource
import com.anongram.app.features.wallpapers.ui.WallpaperBackground
import kotlinx.coroutines.launch

internal const val GROUP_COMMON_WALLPAPER = "app_wallpaper"
private const val LEGACY_LOCAL_WALLPAPER = "custom_editor"

internal fun resolveGroupChatScheme(appearance: GroupAppearanceUi): AnonGramScheme? {
    val theme = appearance.chatTheme
    if (theme.isBlank()) return null
    return AnonGramThemes.all.firstOrNull { it.id == theme }
        ?: ThemeSpec.decodeOrNull(theme)?.let { ThemePaletteEngine.buildScheme(theme, "", it) }
}

internal fun resolveGroupWallpaper(appearance: GroupAppearanceUi): ResolvedWallpaper? =
    when (val id = appearance.wallpaperId) {
        "" -> ResolvedWallpaper.Empty
        GROUP_COMMON_WALLPAPER, LEGACY_LOCAL_WALLPAPER -> null
        else -> ResolvedWallpaper(source = WallpaperSource.Theme(ThemePreset.find(id).id), blur = appearance.wallpaperBlur)
    }

internal fun groupWallpaperChatId(groupId: String, appearance: GroupAppearanceUi): String =
    if (appearance.wallpaperId == GROUP_COMMON_WALLPAPER) WallpaperProvider.COMMON_CHAT_ID else groupId

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GroupAppearanceScreen(
    group: GroupDetailsUi,
    onApply: suspend (GroupAppearanceUi) -> Result<Unit>,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    appScheme: AnonGramScheme = LocalAnonGramScheme.current
) {
    val scheme = LocalAnonGramScheme.current
    val strings = GroupI18n.current
    val scope = rememberCoroutineScope()
    var draft by remember(group.groupId) { mutableStateOf(group.appearance) }
    var paletteOpen by remember(group.groupId) { mutableStateOf(false) }
    var saving by remember(group.groupId) { mutableStateOf(false) }
    var saveFailed by remember(group.groupId) { mutableStateOf(false) }

    val themes = listOf(
        strings.appearanceUseAppTheme to appScheme,
        strings.appearanceThemeLight to AnonGramThemes.MonochromePaper,
        strings.appearanceThemeDark to AnonGramThemes.MonochromeNoir,
        strings.appearanceThemeViolet to AnonGramThemes.AnonVioletDark,
        strings.appearanceThemeBlue to AnonGramThemes.CobaltOsDark,
        strings.appearanceThemeGreen to AnonGramThemes.EmeraldOsDark
    )
    val wallpapers = buildList {
        add("" to strings.appearanceNoWallpaper)
        add(GROUP_COMMON_WALLPAPER to strings.appearanceUseAppWallpaper)
        if (draft.wallpaperId == LEGACY_LOCAL_WALLPAPER) {
            add(LEGACY_LOCAL_WALLPAPER to strings.appearanceLocalWallpaper)
        }
        add(ThemePreset.Aurora.id to strings.appearanceWallpaperAurora)
        add(ThemePreset.Sunset.id to strings.appearanceWallpaperSunset)
        add(ThemePreset.Forest.id to strings.appearanceWallpaperForest)
        add(ThemePreset.Graphite.id to strings.appearanceWallpaperGraphite)
    }

    val chatScheme = remember(draft.chatTheme, appScheme) { resolveGroupChatScheme(draft) ?: appScheme }
    val preview = remember(draft.wallpaperId, draft.wallpaperBlur) { resolveGroupWallpaper(draft) }

    AnonGramScreenSurface(modifier = modifier) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack, enabled = !saving) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, strings.back, tint = scheme.textPrimary)
                }
                Text(
                    strings.appearance,
                    modifier = Modifier.weight(1f),
                    color = scheme.textPrimary,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }

            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                item("chat_theme") {
                    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(strings.appearanceChatTheme, Modifier.weight(1f), color = scheme.textPrimary, fontWeight = FontWeight.SemiBold)
                            IconButton(onClick = { paletteOpen = true }, enabled = !saving) {
                                Icon(Icons.Outlined.Palette, strings.appearanceOpenPalette, tint = scheme.accent)
                            }
                        }
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(themes.indices.toList()) { index ->
                                val (label, colors) = themes[index]
                                val value = if (index == 0) "" else colors.id
                                AppearanceChoice(label, draft.chatTheme == value, saving, {
                                    draft = draft.copy(chatTheme = value)
                                }) {
                                    listOf(colors.background, colors.incomingBubbleBg, colors.outgoingBubbleStart).forEach { color ->
                                        Box(Modifier.size(13.dp).clip(CircleShape).background(color))
                                    }
                                }
                            }
                        }
                    }
                }

                item("chat_wallpaper") {
                    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(strings.appearanceWallpaperTitle, color = scheme.textPrimary, fontWeight = FontWeight.SemiBold)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(wallpapers, key = { it.first }) { (id, label) ->
                                AppearanceChoice(label, draft.wallpaperId == id, saving, {
                                    draft = draft.copy(wallpaperId = id)
                                }) {}
                            }
                        }
                        if (draft.wallpaperId.isNotEmpty()) {
                            CompositionLocalProvider(LocalAnonGramScheme provides chatScheme) {
                                WallpaperBackground(
                                    chatId = groupWallpaperChatId(group.groupId, draft),
                                    previewWallpaper = preview,
                                    blurOverride = draft.wallpaperBlur,
                                    modifier = Modifier.fillMaxWidth().height(128.dp).clip(RoundedCornerShape(20.dp))
                                )
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(strings.appearanceWallpaperBlur, Modifier.weight(1f), color = scheme.textPrimary)
                                Switch(
                                    checked = draft.wallpaperBlur,
                                    enabled = !saving,
                                    onCheckedChange = { draft = draft.copy(wallpaperBlur = it) },
                                    colors = SwitchDefaults.colors(
                                        checkedThumbColor = scheme.onAccent,
                                        checkedTrackColor = scheme.accent
                                    )
                                )
                            }
                        }
                    }
                }

                if (saveFailed) {
                    item("error") {
                        Text(strings.appearanceSaveFailed, Modifier.padding(horizontal = 16.dp), color = scheme.textPrimary)
                    }
                }
            }

            Button(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                enabled = !saving && draft != group.appearance,
                shape = RoundedCornerShape(24.dp),
                colors = ButtonDefaults.buttonColors(containerColor = scheme.accent, contentColor = scheme.onAccent),
                onClick = {
                    scope.launch {
                        saving = true
                        saveFailed = false
                        val result = onApply(draft)
                        saving = false
                        if (result.isSuccess) onBack() else saveFailed = true
                    }
                }
            ) {
                Text(if (saving) strings.appearanceSaving else strings.appearanceApplyChanges)
            }
        }

        if (paletteOpen) {
            ModalBottomSheet(onDismissRequest = { paletteOpen = false }, containerColor = scheme.surface) {
                FullOsColorPaletteSheet(
                    currentSpec = chatScheme.spec,
                    onSelectSpec = { draft = draft.copy(chatTheme = it.encode()) },
                    onReset = { draft = draft.copy(chatTheme = "") },
                    onDone = { paletteOpen = false },
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                )
            }
        }
    }
}

@Composable
private fun AppearanceChoice(
    label: String,
    selected: Boolean,
    saving: Boolean,
    onChoose: () -> Unit,
    swatches: @Composable () -> Unit
) {
    val scheme = LocalAnonGramScheme.current
    val shape = RoundedCornerShape(20.dp)
    Row(
        modifier = Modifier.clip(shape)
            .background(if (selected) scheme.accentSoft else scheme.card)
            .border(1.dp, if (selected) scheme.accent else scheme.cardBorder, shape)
            .clickable(enabled = !saving, onClick = onChoose)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        swatches()
        Text(label, color = scheme.textPrimary, fontSize = 13.sp)
        if (selected) {
            Icon(Icons.Rounded.Check, null, tint = scheme.accent, modifier = Modifier.size(16.dp))
        }
    }
}
