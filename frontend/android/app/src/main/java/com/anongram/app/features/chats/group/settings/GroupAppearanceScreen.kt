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
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.DarkMode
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.theme.AnonGramScheme
import com.anongram.app.core.theme.AnonGramThemes
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.theme.GroupProfilePalette
import com.anongram.app.core.theme.ThemePolarity
import com.anongram.app.core.theme.rememberThemeRevealLauncher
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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import com.anongram.app.core.ui.AnonGramIslandCard
import com.anongram.app.core.ui.safeStatusBarPadding
import com.anongram.app.core.ui.safeNavigationBarPadding
import com.anongram.app.core.navigation.deferBackSwipeWhile
import com.anongram.app.features.chats.group.data.GroupAvatarStore
import com.anongram.app.features.chats.group.domain.GroupAppearanceEdits
import com.anongram.app.features.chats.group.profile.components.GroupProfileBackdrop
import com.anongram.app.features.chats.input.emoji.EmojiStickerPanel
import com.anongram.app.features.profile.avatar.ProfileAvatar
import com.anongram.app.features.profile.avatar.ProfileAvatarView
import com.anongram.app.features.settings.animations.data.AnimationsSettingsStore
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.launch

internal const val GROUP_COMMON_WALLPAPER = "app_wallpaper"
private const val LEGACY_LOCAL_WALLPAPER = "custom_editor"

internal fun resolveGroupChatScheme(appearance: GroupAppearanceUi, isDark: Boolean): AnonGramScheme? {
    val theme = appearance.chatTheme
    if (theme.isBlank()) return null
    val preset = AnonGramThemes.all.firstOrNull { it.id == theme }
    val polarity = if (isDark) ThemePolarity.DARK else ThemePolarity.LIGHT
    return when (preset) {
        AnonGramThemes.AnonVioletDark, AnonGramThemes.AnonVioletLight -> AnonGramThemes.resolveSystemViolet(isDark)
        AnonGramThemes.MonochromeNoir, AnonGramThemes.MonochromePaper ->
            if (isDark) AnonGramThemes.MonochromeNoir else AnonGramThemes.MonochromePaper
        else -> {
            if (preset?.isDark == isDark) return preset
            val spec = preset?.spec ?: ThemeSpec.decodeOrNull(theme) ?: return null
            ThemePaletteEngine.buildScheme(theme, preset?.displayName.orEmpty(), spec.copy(polarity = polarity))
        }
    }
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
    val strings = GroupI18n.current
    val scope = rememberCoroutineScope()
    var edits by remember(group.groupId) { mutableStateOf(GroupAppearanceEdits()) }
    val draft = edits.applyTo(group.appearance)
    var emojiOpen by remember(group.groupId) { mutableStateOf(false) }
    var paletteOpen by remember(group.groupId) { mutableStateOf(false) }
    var saving by remember(group.groupId) { mutableStateOf(false) }
    var saveFailed by remember(group.groupId) { mutableStateOf(false) }
    var previewDark by remember(group.groupId, appScheme.isDark) { mutableStateOf(appScheme.isDark) }
    var previewOrigin by remember { mutableStateOf(Offset.Zero) }
    val reveal = rememberThemeRevealLauncher()
    val previewPolarity = if (previewDark) ThemePolarity.DARK else ThemePolarity.LIGHT
    val chatScheme = remember(draft.chatTheme, appScheme, previewDark) {
        resolveGroupChatScheme(draft, previewDark) ?: if (appScheme.isDark == previewDark) {
            appScheme
        } else {
            ThemePaletteEngine.buildScheme(appScheme.id, appScheme.displayName, appScheme.spec.copy(polarity = previewPolarity))
        }
    }
    val scheme = chatScheme

    val themes = listOf(
        strings.appearanceUseAppTheme to appScheme,
        strings.appearanceThemeMonochrome to AnonGramThemes.MonochromeNoir,
        strings.appearanceThemeViolet to AnonGramThemes.AnonVioletDark,
        strings.appearanceThemeBlue to AnonGramThemes.CobaltOsDark,
        strings.appearanceThemeGreen to AnonGramThemes.EmeraldOsDark,
        strings.appearanceThemeRed to AnonGramThemes.RubyCrimson,
        strings.appearanceThemeAmber to AnonGramThemes.SolarAmber
    )
    val wallpapers = buildList {
        add("" to strings.appearanceNoWallpaper)
        add(ThemePreset.AdaptiveDefault.id to strings.appearanceMatchChatTheme)
        add(GROUP_COMMON_WALLPAPER to strings.appearanceUseAppWallpaper)
        if (draft.wallpaperId == LEGACY_LOCAL_WALLPAPER) {
            add(LEGACY_LOCAL_WALLPAPER to strings.appearanceLocalWallpaper)
        }
        add(ThemePreset.Aurora.id to strings.appearanceWallpaperAurora)
        add(ThemePreset.Sunset.id to strings.appearanceWallpaperSunset)
        add(ThemePreset.Forest.id to strings.appearanceWallpaperForest)
        add(ThemePreset.Graphite.id to strings.appearanceWallpaperGraphite)
    }

    val preview = remember(draft.wallpaperId, draft.wallpaperBlur) { resolveGroupWallpaper(draft) }

    val avatarMap by GroupAvatarStore.avatarsByGroup.collectAsState()
    val avatar = remember(avatarMap, group.groupId) {
        GroupAvatarStore.avatarsFor(group.groupId).firstOrNull() ?: ProfileAvatar.None
    }
    val listState = rememberLazyListState()
    val themeScroll = rememberLazyListState()
    val wallpaperScroll = rememberLazyListState()
    val haze = remember { HazeState() }
    val animations by AnimationsSettingsStore.state.collectAsState()
    val collapseThreshold = with(LocalDensity.current) { 124.dp.toPx() }
    val scrolled by remember { derivedStateOf { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0 } }
    val collapsed by remember(collapseThreshold) { derivedStateOf {
        listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset >= collapseThreshold
    } }
    val headerColors = GroupProfilePalette.headerColors(draft.profileColorIndex, scheme)
    val profileColors = GroupProfilePalette.colors(draft.profileColorIndex)

    CompositionLocalProvider(LocalAnonGramScheme provides scheme) {
        AnonGramScreenSurface(modifier = modifier, applySystemBarsPadding = false) {
            Column(Modifier.fillMaxSize().safeNavigationBarPadding()) {
                Box(Modifier.weight(1f)) {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize().hazeSource(haze),
                        state = listState,
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        item("profile_header") {
                            Box(Modifier.fillMaxWidth().height(232.dp)) {
                                GroupProfileBackdrop(draft.profileColorIndex, draft.backgroundEmoji, Modifier.fillMaxSize())
                                Column(
                                    Modifier.align(Alignment.Center).safeStatusBarPadding().padding(top = 24.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    val ring = profileColors ?: (scheme.accent to scheme.accentDim)
                                    Box(Modifier.size(88.dp)
                                        .border(2.dp, Brush.linearGradient(listOf(ring.first, ring.second)), CircleShape)
                                        .padding(4.dp).clip(CircleShape)) {
                                        ProfileAvatarView(avatar, group.title, Modifier.fillMaxSize(), playVideo = false)
                                    }
                                    Spacer(Modifier.height(13.dp))
                                    Text(group.title, color = scheme.textPrimary, fontSize = 22.sp,
                                        fontWeight = FontWeight.SemiBold, maxLines = 1,
                                        overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 38.dp))
                                    Text(strings.membersCount(group.members.size), color = scheme.textSecondary, fontSize = 14.sp)
                                }
                            }
                        }
                        item("profile_color") {
                            Column(Modifier.padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                AnonGramIslandCard {
                                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                        for (row in (0 until GroupProfilePalette.size).chunked(8)) {
                                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                for (index in row) {
                                                    val colors = GroupProfilePalette.colors(index) ?: continue
                                                    val selected = draft.profileColorIndex == index
                                                    Box(Modifier.weight(1f).aspectRatio(1f)
                                                        .clip(CircleShape)
                                                        .clickable(enabled = !saving, onClickLabel = strings.appearanceProfileColor) {
                                                            edits = edits.copy(profileColorIndex = index)
                                                        }
                                                        .then(if (selected) Modifier.border(2.dp, colors.first, CircleShape).padding(4.dp) else Modifier)
                                                        .clip(CircleShape)
                                                        .background(Brush.linearGradient(
                                                            0f to colors.first, .5f to colors.first,
                                                            .5f to colors.second, 1f to colors.second
                                                        ))) {}
                                                }
                                            }
                                        }
                                    }
                                    Row(Modifier.fillMaxWidth().clickable(enabled = !saving) { emojiOpen = true }
                                        .padding(horizontal = 16.dp, vertical = 14.dp),
                                        verticalAlignment = Alignment.CenterVertically) {
                                        Text(strings.appearanceBgEmoji, Modifier.weight(1f), color = scheme.textPrimary, fontWeight = FontWeight.Medium)
                                        Text(draft.backgroundEmoji.ifBlank { strings.appearanceNone }, color = scheme.accent, fontSize = 15.sp)
                                    }
                                    if (draft.profileColorIndex != -1) {
                                        Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(1.dp).background(scheme.divider))
                                        Text(strings.appearanceResetColor, color = scheme.accent,
                                            modifier = Modifier.fillMaxWidth().clickable(enabled = !saving) { edits = edits.copy(profileColorIndex = -1) }
                                                .padding(horizontal = 16.dp, vertical = 14.dp))
                                    }
                                }
                                Text(strings.appearanceColorFooter, color = scheme.textSecondary, fontSize = 13.sp,
                                    modifier = Modifier.padding(horizontal = 8.dp))
                            }
                        }
                        item("chat_theme") {
                            Column(Modifier.padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                AnonGramIslandCard {
                                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(strings.appearanceChatTheme, Modifier.weight(1f), color = scheme.textPrimary, fontWeight = FontWeight.SemiBold)
                                            IconButton(onClick = { paletteOpen = true }, enabled = !saving) {
                                                Icon(Icons.Outlined.Palette, strings.appearanceOpenPalette, tint = scheme.accent)
                                            }
                                        }
                                        LazyRow(state = themeScroll,
                                            modifier = Modifier.deferBackSwipeWhile { themeScroll.canScrollBackward },
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            items(themes.indices.toList()) { index ->
                                                val (label, preset) = themes[index]
                                                val value = if (index == 0) "" else preset.id
                                                val colors = if (index == 0) appScheme else
                                                    resolveGroupChatScheme(draft.copy(chatTheme = value), previewDark) ?: preset
                                                AppearanceChoice(label, draft.chatTheme == value, saving, {
                                                    edits = edits.copy(chatTheme = value)
                                                }) {
                                                    listOf(colors.background, colors.incomingBubbleBg, colors.outgoingBubbleStart).forEach { color ->
                                                        Box(Modifier.size(13.dp).clip(CircleShape).background(color))
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                                Text(strings.appearanceThemeFooter, color = scheme.textSecondary, fontSize = 13.sp,
                                    modifier = Modifier.padding(horizontal = 8.dp))
                            }
                        }
                        item("chat_wallpaper") {
                            Column(Modifier.padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                AnonGramIslandCard {
                                    Box(Modifier.fillMaxWidth().height(172.dp)) {
                                        WallpaperBackground(chatId = groupWallpaperChatId(group.groupId, draft),
                                            previewWallpaper = preview, blurOverride = draft.wallpaperBlur,
                                            adaptWallpaperPolarity = true)
                                        GroupAppearanceMockMessages(Modifier.align(Alignment.Center).padding(12.dp))
                                    }
                                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                        LazyRow(state = wallpaperScroll,
                                            modifier = Modifier.deferBackSwipeWhile { wallpaperScroll.canScrollBackward },
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            items(wallpapers, key = { it.first }) { (id, label) ->
                                                val choice = draft.copy(wallpaperId = id, wallpaperBlur = false)
                                                val selected = draft.wallpaperId == id
                                                val shape = RoundedCornerShape(14.dp)
                                                Box(Modifier.width(78.dp).height(112.dp)
                                                    .clip(shape)
                                                    .border(if (selected) 2.dp else 1.dp, if (selected) scheme.accent else scheme.cardBorder, shape)
                                                    .clickable(enabled = !saving) { edits = edits.copy(wallpaperId = id) }
                                                    .padding(3.dp).clip(RoundedCornerShape(11.dp))) {
                                                    WallpaperBackground(groupWallpaperChatId(group.groupId, choice),
                                                        previewWallpaper = resolveGroupWallpaper(choice), blurOverride = false,
                                                        adaptWallpaperPolarity = true)
                                                    Column(Modifier.align(Alignment.TopCenter).padding(7.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                                        Box(Modifier.align(Alignment.Start).width(44.dp).height(15.dp)
                                                            .clip(RoundedCornerShape(9.dp)).background(scheme.incomingBubbleBg))
                                                        Box(Modifier.align(Alignment.End).width(32.dp).height(15.dp)
                                                            .clip(RoundedCornerShape(9.dp)).background(scheme.outgoingBubbleStart))
                                                    }
                                                    Text(label, color = scheme.textPrimary, fontSize = 10.sp, maxLines = 2,
                                                        overflow = TextOverflow.Ellipsis,
                                                        modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                                                            .background(scheme.card.copy(alpha = .92f)).padding(4.dp))
                                                }
                                            }
                                        }
                                        Text(strings.appearanceWallpaperTitle, color = scheme.textPrimary, fontWeight = FontWeight.SemiBold)
                                        if (draft.wallpaperId.isNotEmpty()) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Text(strings.appearanceWallpaperBlur, Modifier.weight(1f), color = scheme.textPrimary)
                                                Switch(checked = draft.wallpaperBlur, enabled = !saving,
                                                    onCheckedChange = { edits = edits.copy(wallpaperBlur = it) },
                                                    colors = SwitchDefaults.colors(checkedThumbColor = scheme.onAccent, checkedTrackColor = scheme.accent))
                                            }
                                        }
                                    }
                                }
                                Text(strings.appearanceWallpaperFooter, color = scheme.textSecondary, fontSize = 13.sp,
                                    modifier = Modifier.padding(horizontal = 8.dp))
                            }
                        }
                        if (saveFailed) item("error") {
                            Text(strings.appearanceSaveFailed, Modifier.padding(horizontal = 16.dp), color = scheme.textPrimary)
                        }
                        item("bottom") { Spacer(Modifier.height(4.dp)) }
                    }

                    // At rest the controls sit directly on the profile surface; only a
                    // scrolled header becomes an opaque / optionally blurred top bar.
                    val topBarModifier = when {
                        !scrolled -> Modifier
                        animations.glassBlurEnabled -> Modifier.hazeEffect(
                            state = haze,
                            style = HazeStyle(backgroundColor = headerColors.first,
                                tint = HazeTint(color = headerColors.first.copy(alpha = .84f)), blurRadius = 18.dp))
                        else -> Modifier.background(headerColors.first)
                    }
                    Row(Modifier.align(Alignment.TopCenter).fillMaxWidth().then(topBarModifier)
                        .safeStatusBarPadding().padding(horizontal = 6.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = onBack, enabled = !saving) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, strings.back, tint = scheme.textPrimary)
                        }
                        Text(if (collapsed) strings.appearance else "", Modifier.weight(1f), color = scheme.textPrimary,
                            fontSize = 19.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        IconButton(onClick = { paletteOpen = true }, enabled = !saving) {
                            Icon(Icons.Outlined.Palette, strings.appearanceOpenPalette, tint = scheme.textPrimary)
                        }
                        IconButton(onClick = { reveal(previewOrigin) { previewDark = !previewDark } },
                            enabled = !saving, modifier = Modifier.onGloballyPositioned { previewOrigin = it.boundsInRoot().center }) {
                            Icon(if (previewDark) Icons.Outlined.LightMode else Icons.Outlined.DarkMode,
                                if (previewDark) strings.appearancePreviewLight else strings.appearancePreviewDark, tint = scheme.textPrimary)
                        }
                    }
                }

                Box(Modifier.fillMaxWidth().background(scheme.surface).padding(horizontal = 12.dp, vertical = 10.dp)) {
                    Button(modifier = Modifier.fillMaxWidth().height(50.dp), enabled = !saving && draft != group.appearance,
                        shape = RoundedCornerShape(25.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = scheme.accent, contentColor = scheme.onAccent),
                        onClick = {
                            saving = true
                            saveFailed = false
                            scope.launch {
                                val result = onApply(draft)
                                saving = false
                                if (result.isSuccess) onBack() else saveFailed = true
                            }
                        }) {
                        Text(if (saving) strings.appearanceSaving else strings.appearanceApplyChanges, fontWeight = FontWeight.SemiBold)
                    }
                }
            }

            if (paletteOpen) {
                ModalBottomSheet(onDismissRequest = { paletteOpen = false }, containerColor = scheme.surface) {
                    FullOsColorPaletteSheet(currentSpec = chatScheme.spec,
                        onSelectSpec = {
                            previewDark = it.polarity == ThemePolarity.DARK
                            edits = edits.copy(chatTheme = it.encode())
                        },
                        onReset = { edits = edits.copy(chatTheme = "") },
                        onDone = { paletteOpen = false },
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
                }
            }
            if (emojiOpen) {
                ModalBottomSheet(onDismissRequest = { emojiOpen = false }, containerColor = scheme.surface) {
                    Text(strings.appearanceBgEmoji, color = scheme.textPrimary, fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 16.dp))
                    androidx.compose.material3.TextButton(onClick = {
                        edits = edits.copy(backgroundEmoji = "")
                        emojiOpen = false
                    }) { Text(strings.appearanceNone, color = scheme.accent) }
                    EmojiStickerPanel(onEmojiClick = {
                        edits = edits.copy(backgroundEmoji = it)
                        emojiOpen = false
                    }, onStickerClick = { _, _ -> }, allowStickers = false)
                }
            }
        }
    }
}

@Composable
private fun GroupAppearanceMockMessages(modifier: Modifier = Modifier) {
    val s = LocalAnonGramScheme.current
    val t = GroupI18n.current
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val incoming = RoundedCornerShape(15.dp,15.dp,15.dp,4.dp)
        Column(Modifier.align(Alignment.Start).fillMaxWidth(.82f).clip(incoming)
            .background(s.incomingBubbleBg).border(1.dp,s.incomingBubbleBorder,incoming).padding(9.dp)) {
            Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(s.replyStripIncoming).padding(7.dp)) {
                Text(t.appearancePreviewGreeting,color=s.incomingText,fontSize=12.sp)
            }
            Text(t.appearancePreviewQuestion,color=s.incomingText,fontSize=14.sp,modifier=Modifier.padding(top=5.dp))
        }
        val outgoing = RoundedCornerShape(15.dp,15.dp,4.dp,15.dp)
        Text(t.appearancePreviewReply,color=s.outgoingText,fontSize=14.sp,
            modifier=Modifier.align(Alignment.End).clip(outgoing)
                .background(Brush.horizontalGradient(listOf(s.outgoingBubbleStart,s.outgoingBubbleEnd)))
                .border(1.dp,s.outgoingBubbleBorder,outgoing).padding(horizontal=12.dp,vertical=10.dp))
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
