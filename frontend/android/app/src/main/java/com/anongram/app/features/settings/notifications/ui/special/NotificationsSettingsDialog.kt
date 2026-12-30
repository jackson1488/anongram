package com.anongram.app.features.settings.notifications.ui.special

import android.app.NotificationManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.navigation.AnonGramSubScreenTransitionHost
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.AnonGramScreenSurface
import com.anongram.app.features.chats.common.IChatSession
import com.anongram.app.features.chats.mainmenu.components.ChatAvatar
import com.anongram.app.features.settings.notifications.data.ChatNotificationPreferences
import com.anongram.app.features.settings.notifications.data.ChatNotificationSettings
import com.anongram.app.features.settings.notifications.data.MessageSoundOverride
import com.anongram.app.features.settings.notifications.data.MessageSoundSettingsStore
import com.anongram.app.features.settings.notifications.i18n.NotificationsI18n
import com.anongram.app.features.settings.notifications.ui.components.NotificationChoice
import com.anongram.app.features.settings.notifications.ui.components.NotificationPreferenceCards
import com.anongram.app.features.settings.notifications.ui.components.NotificationSection

@Composable
internal fun ChatNotificationSettingsHost(
    visible: Boolean,
    session: IChatSession,
    onDismiss: () -> Unit
) {
    AnonGramSubScreenTransitionHost(
        targetState = visible,
        depthOf = { if (it) 1 else 0 },
        canGoBack = visible,
        onBack = onDismiss,
        previousState = false,
        modifier = Modifier.fillMaxSize()
    ) { screen ->
        if (screen) NotificationsSettingsDialog(session, onDismiss)
    }
}

@Composable
internal fun NotificationsSettingsDialog(session: IChatSession, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scheme = LocalAnonGramScheme.current
    val strings = NotificationsI18n.current
    val chatFlow = remember(context, session.id) { MessageSoundSettingsStore.observeChat(context, session.id) }
    val soundOverride by chatFlow.collectAsState()
    val version by ChatNotificationSettings.changes.collectAsState()
    val prefs = remember(context, session.id, version) { ChatNotificationSettings.get(context, session.id) }
    val inAppOptions = mapOf(
        MessageSoundOverride.INHERIT to strings.inherit,
        MessageSoundOverride.SOUND to strings.sound,
        MessageSoundOverride.SILENT to strings.silent
    )

    AnonGramScreenSurface {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp)) {
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.align(Alignment.CenterStart).size(44.dp).clip(CircleShape).background(scheme.card)
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, strings.back, tint = scheme.textPrimary)
                }
                Column(Modifier.align(Alignment.Center).padding(horizontal = 56.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(session.title, color = scheme.textPrimary, fontWeight = FontWeight.Bold, fontSize = 17.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                    Text(strings.specialNotifications, color = scheme.textSecondary, fontSize = 12.sp, textAlign = TextAlign.Center)
                }
                Box(Modifier.align(Alignment.CenterEnd)) { ChatAvatar(session, accent = scheme.accent) }
            }

            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                NotificationPreferenceCards(session.id)
                NotificationSection(strings.localChatSounds) {
                    NotificationChoice(strings.localChatSounds, inAppOptions.getValue(soundOverride), inAppOptions) {
                        MessageSoundSettingsStore.setChatOverride(context, session.id, it)
                    }
                }
                TextButton(
                    onClick = {
                        prefs.channel?.let { context.getSystemService(NotificationManager::class.java)?.deleteNotificationChannel(it) }
                        ChatNotificationSettings.set(context, session.id, ChatNotificationPreferences())
                        MessageSoundSettingsStore.setChatOverride(context, session.id, MessageSoundOverride.INHERIT)
                    },
                    enabled = prefs != ChatNotificationPreferences() || soundOverride != MessageSoundOverride.INHERIT,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(strings.reset)
                }
            }
        }
    }
}
