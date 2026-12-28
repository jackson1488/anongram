package com.anongram.app.features.settings.notifications.ui.special

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.AnonGramIslandCard
import com.anongram.app.core.ui.AnonGramScreenSurface
import com.anongram.app.features.chats.common.IChatSession
import com.anongram.app.features.chats.mainmenu.components.ChatAvatar
import com.anongram.app.features.settings.notifications.data.MessageSoundOverride
import com.anongram.app.features.settings.notifications.data.MessageSoundSettingsStore
import com.anongram.app.features.settings.notifications.i18n.NotificationsI18n
import com.anongram.app.features.settings.notifications.ui.components.DeferredNotificationRow

/** Shared full-screen chat notification preferences, backed by the notification module. */
@Composable
internal fun NotificationsSettingsDialog(
    session: IChatSession,
    onDismiss: () -> Unit
) {
    BackHandler(onBack = onDismiss)

    val context = LocalContext.current
    val scheme = LocalAnonGramScheme.current
    val strings = NotificationsI18n.current
    val chatFlow = remember(context, session.id) { MessageSoundSettingsStore.observeChat(context, session.id) }
    val soundOverride by chatFlow.collectAsState()

    AnonGramScreenSurface {
        Column(Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onDismiss) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, strings.back, tint = scheme.textPrimary,
                        modifier = Modifier.size(24.dp))
                }
                ChatAvatar(session, accent = scheme.accent)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(session.title, color = scheme.textPrimary, fontSize = 16.sp,
                        fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(strings.specialNotifications, color = scheme.textSecondary, fontSize = 12.sp)
                }
            }

            Column(
                modifier = Modifier.weight(1f).fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                SectionHeader(strings.localChatSounds)
                AnonGramIslandCard(Modifier.selectableGroup()) {
                    SoundOption(strings.inherit, soundOverride == MessageSoundOverride.INHERIT) {
                        MessageSoundSettingsStore.setChatOverride(context, session.id, MessageSoundOverride.INHERIT)
                    }
                    SettingsDivider()
                    SoundOption(strings.sound, soundOverride == MessageSoundOverride.SOUND) {
                        MessageSoundSettingsStore.setChatOverride(context, session.id, MessageSoundOverride.SOUND)
                    }
                    SettingsDivider()
                    SoundOption(strings.silent, soundOverride == MessageSoundOverride.SILENT) {
                        MessageSoundSettingsStore.setChatOverride(context, session.id, MessageSoundOverride.SILENT)
                    }
                }
                Text(strings.chatSoundHint, color = scheme.textSecondary, fontSize = 12.sp,
                    lineHeight = 16.sp, modifier = Modifier.padding(horizontal = 12.dp))

                // Keep the existing settings sections visible but explicitly deferred until
                // background notifications are implemented. No mutable placeholder controls.
                Spacer(Modifier.height(4.dp))
                DeferredSection(strings.general, listOf(strings.showText, strings.stories, strings.vibration, strings.priority), strings.postponed)
                DeferredSection(strings.popups, listOf(strings.popups), strings.postponed)
                DeferredSection(strings.calls, listOf(strings.vibration, strings.ringtone), strings.postponed)
                DeferredSection(strings.led, listOf(strings.color), strings.postponed)
                Text(strings.postponedHint, color = scheme.textSecondary, fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 12.dp))

                TextButton(
                    onClick = { MessageSoundSettingsStore.setChatOverride(context, session.id, MessageSoundOverride.INHERIT) },
                    enabled = soundOverride != MessageSoundOverride.INHERIT,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(strings.reset, color = if (soundOverride != MessageSoundOverride.INHERIT) scheme.accent else scheme.textMuted,
                        fontWeight = FontWeight.Medium, fontSize = 15.sp)
                }
                Spacer(Modifier.height(20.dp))
            }
        }
    }
}

@Composable
private fun SectionHeader(title: String) {
    Text(title, color = LocalAnonGramScheme.current.accent, fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 12.dp))
}

@Composable
private fun DeferredSection(title: String, rows: List<String>, postponed: String) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionHeader(title)
        AnonGramIslandCard {
            rows.forEachIndexed { index, row ->
                if (index > 0) SettingsDivider()
                DeferredNotificationRow(row, postponed)
            }
        }
    }
}

@Composable
private fun SettingsDivider() {
    HorizontalDivider(color = LocalAnonGramScheme.current.divider,
        thickness = 0.5.dp, modifier = Modifier.padding(start = 16.dp))
}

@Composable
private fun SoundOption(title: String, selected: Boolean, onClick: () -> Unit) {
    val scheme = LocalAnonGramScheme.current
    Row(
        modifier = Modifier.fillMaxWidth()
            .selectable(selected = selected, onClick = onClick, role = Role.RadioButton)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, color = scheme.textPrimary, fontSize = 15.sp, modifier = Modifier.weight(1f))
        RadioButton(selected = selected, onClick = null, colors = RadioButtonDefaults.colors(
            selectedColor = scheme.accent, unselectedColor = scheme.textSecondary))
    }
}
