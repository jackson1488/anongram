package com.anongram.app.features.settings.notifications.ui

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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.navigation.AnonGramSubScreenTransitionHost
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.features.push.data.PushSettingsStore
import com.anongram.app.features.push.i18n.PushI18n
import com.anongram.app.features.push.ui.BackgroundDeliverySettingsScreen
import com.anongram.app.features.settings.notifications.ui.components.NotificationToggleCard

private enum class NotificationsSubScreen {
    MAIN,
    BACKGROUND_DELIVERY
}

/**
 * Экран «Уведомления» (`features/settings/notifications/`) с анимированным подэкраном
 * «Фоновая служба доставки» (`BackgroundDeliverySettingsScreen`).
 */
@Composable
fun NotificationsSettingsScreen(
    onBack: () -> Unit,
    onInnerScreenActiveChange: (Boolean) -> Unit = {}
) {
    val context = LocalContext.current
    val scheme = LocalAnonGramScheme.current
    val pushStrings = PushI18n.current

    LaunchedEffect(Unit) {
        PushSettingsStore.ensureLoaded(context)
    }

    val pushState by PushSettingsStore.state.collectAsState()
    var privateChatsEnabled by remember { mutableStateOf(true) }
    var groupsEnabled by remember { mutableStateOf(true) }
    var hidePreviewContent by remember { mutableStateOf(true) }
    var subScreen by remember { mutableStateOf(NotificationsSubScreen.MAIN) }

    LaunchedEffect(subScreen) {
        onInnerScreenActiveChange(subScreen != NotificationsSubScreen.MAIN)
    }
    DisposableEffect(Unit) {
        onDispose { onInnerScreenActiveChange(false) }
    }

    AnonGramSubScreenTransitionHost(
        targetState = subScreen,
        depthOf = { if (it == NotificationsSubScreen.MAIN) 0 else 1 },
        canGoBack = subScreen != NotificationsSubScreen.MAIN,
        onBack = { subScreen = NotificationsSubScreen.MAIN },
        previousState = NotificationsSubScreen.MAIN,
        modifier = Modifier.fillMaxSize()
    ) { screen ->
        when (screen) {
            NotificationsSubScreen.MAIN -> {
                com.anongram.app.features.settings.common.ui.SettingsGlassScaffold(
                    title = pushStrings.notificationsScreenTitle,
                    onBack = onBack
                ) {
                    NotificationToggleCard(
                        privateChatsEnabled = privateChatsEnabled,
                        onPrivateChatsChange = { privateChatsEnabled = it },
                        groupsEnabled = groupsEnabled,
                        onGroupsChange = { groupsEnabled = it },
                        hidePreviewContent = hidePreviewContent,
                        onHidePreviewContentChange = { hidePreviewContent = it }
                    )

                    Spacer(modifier = Modifier.height(14.dp))

                    // Современная карточка-переход в подэкран «Фоновая служба доставки»
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(22.dp))
                            .background(scheme.card)
                            .border(0.8.dp, scheme.islandBorder, RoundedCornerShape(22.dp))
                            .clickable { subScreen = NotificationsSubScreen.BACKGROUND_DELIVERY }
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(scheme.accent.copy(alpha = 0.14f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.NotificationsActive,
                                contentDescription = null,
                                tint = scheme.accent,
                                modifier = Modifier.size(21.dp)
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = pushStrings.foregroundSectionTitle,
                                color = scheme.textPrimary,
                                fontSize = 15.5.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = if (pushState.foregroundServiceEnabled) {
                                    pushStrings.foregroundEntrySubtitleOn
                                } else {
                                    pushStrings.foregroundEntrySubtitleOff
                                },
                                color = scheme.textSecondary,
                                fontSize = 12.5.sp,
                                lineHeight = 16.sp
                            )
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(20.dp))
                                .background(
                                    if (pushState.foregroundServiceEnabled) {
                                        scheme.accent.copy(alpha = 0.16f)
                                    } else {
                                        scheme.surface
                                    }
                                )
                                .padding(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = if (pushState.foregroundServiceEnabled) {
                                    pushStrings.foregroundStatusOn
                                } else {
                                    pushStrings.foregroundStatusOff
                                },
                                color = if (pushState.foregroundServiceEnabled) scheme.accent else scheme.textMuted,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null,
                            tint = scheme.textMuted,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            NotificationsSubScreen.BACKGROUND_DELIVERY -> {
                BackgroundDeliverySettingsScreen(
                    onBack = { subScreen = NotificationsSubScreen.MAIN }
                )
            }
        }
    }
}
