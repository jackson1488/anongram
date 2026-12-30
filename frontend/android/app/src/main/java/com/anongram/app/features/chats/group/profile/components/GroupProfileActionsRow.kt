package com.anongram.app.features.chats.group.profile.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ExitToApp
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.features.chats.group.i18n.GroupI18n
import com.anongram.app.features.chats.user_profile.i18n.UserProfileI18n
import com.anongram.app.features.chats.user_profile.ui.UserProfileMuteDropdownMenu
import com.anongram.app.features.settings.animations.data.AnimationsSettingsStore
import com.anongram.app.features.settings.common.ui.settingsGlassPill
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect

/**
 * 3 стеклянные плитки действий в профиле группы (по скрину):
 * «Чат», «Звук» (с выпадающим [UserProfileMuteDropdownMenu]), «Покинуть».
 * При раскрытом Hero-фото (`overlayOnHero = true`) плитки становятся матово-полупрозрачными поверх фото.
 */
@Composable
fun GroupProfileActionsRow(
    isMuted: Boolean,
    hazeState: HazeState,
    overlayOnHero: Boolean = false,
    onChatClick: () -> Unit,
    onToggleMute: () -> Unit,
    onMuteForever: () -> Unit,
    onVideoChatClick: () -> Unit = {},
    onLeaveClick: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenNotificationSettings: () -> Unit = onToggleMute
) {
    val strings = GroupI18n.current
    val appLang by com.anongram.app.core.i18n.LanguageSettingsStore.language.collectAsState()
    val userProfileStrings = UserProfileI18n.forLanguage(appLang)
    val animState by AnimationsSettingsStore.state.collectAsState()
    val glassBlurEnabled = animState.glassBlurEnabled
    var muteMenuExpanded by remember { mutableStateOf(false) }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        GroupActionTile(
            icon = Icons.Outlined.ChatBubbleOutline,
            label = strings.actionChat,
            hazeState = hazeState,
            glassBlurEnabled = glassBlurEnabled,
            overlayOnHero = overlayOnHero,
            onClick = onChatClick,
            modifier = Modifier.weight(1f)
        )

        Box(modifier = Modifier.weight(1f)) {
            GroupActionTile(
                icon = if (isMuted) Icons.Outlined.NotificationsOff else Icons.Outlined.Notifications,
                label = if (isMuted) strings.actionMuted else strings.actionSound,
                hazeState = hazeState,
                glassBlurEnabled = glassBlurEnabled,
                overlayOnHero = overlayOnHero,
                onClick = { muteMenuExpanded = true },
                modifier = Modifier.fillMaxWidth()
            )
            UserProfileMuteDropdownMenu(
                expanded = muteMenuExpanded,
                isSoundMuted = isMuted,
                strings = userProfileStrings,
                onDismiss = { muteMenuExpanded = false },
                onToggleSoundOnly = {
                    muteMenuExpanded = false
                    onToggleMute()
                },
                onOpenMuteDrum = {
                    muteMenuExpanded = false
                    onToggleMute()
                },
                onOpenMuteSettings = {
                    muteMenuExpanded = false
                    onOpenNotificationSettings()
                },
                onMuteForever = {
                    muteMenuExpanded = false
                    onMuteForever()
                }
            )
        }

        GroupActionTile(
            icon = Icons.Outlined.GraphicEq,
            label = strings.actionVideoChat,
            hazeState = hazeState,
            glassBlurEnabled = glassBlurEnabled,
            overlayOnHero = overlayOnHero,
            onClick = onVideoChatClick,
            modifier = Modifier.weight(1f)
        )

        GroupActionTile(
            icon = Icons.AutoMirrored.Outlined.ExitToApp,
            label = strings.actionLeave,
            hazeState = hazeState,
            glassBlurEnabled = glassBlurEnabled,
            overlayOnHero = overlayOnHero,
            onClick = onLeaveClick,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun GroupActionTile(
    icon: ImageVector,
    label: String,
    hazeState: HazeState,
    glassBlurEnabled: Boolean,
    overlayOnHero: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val scheme = LocalAnonGramScheme.current
    val shape = RoundedCornerShape(18.dp)
    val tileModifier = if (overlayOnHero && glassBlurEnabled) {
        Modifier
            .clip(shape)
            .hazeEffect(
                state = hazeState,
                style = HazeStyle(
                    backgroundColor = scheme.card.copy(alpha = 0.28f),
                    tint = HazeTint(color = scheme.surface.copy(alpha = 0.34f)),
                    blurRadius = 22.dp,
                    noiseFactor = 0.02f
                )
            )
            .border(0.7.dp, scheme.islandBorder.copy(alpha = 0.7f), shape)
    } else if (overlayOnHero) {
        Modifier
            .clip(shape)
            .background(scheme.card.copy(alpha = 0.56f))
            .border(0.7.dp, scheme.islandBorder, shape)
    } else {
        Modifier.settingsGlassPill(hazeState = hazeState, shape = shape, glassBlurEnabled = glassBlurEnabled)
    }

    Column(
        modifier = modifier
            .height(64.dp)
            .then(tileModifier)
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = scheme.textPrimary,
            modifier = Modifier.size(22.dp)
        )
        Spacer(Modifier.height(5.dp))
        Text(
            text = label,
            color = scheme.textPrimary,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
