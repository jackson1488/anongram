package com.anongram.app.features.settings.notifications.ui.components

import android.app.Activity
import android.app.NotificationManager
import android.content.Intent
import android.media.RingtoneManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.AnonGramIslandCard
import com.anongram.app.features.push.messages.ChatNotificationChannels
import com.anongram.app.features.push.wake.FcmWakeSettings
import com.anongram.app.features.settings.notifications.data.ChatNotificationPreferences
import com.anongram.app.features.settings.notifications.data.ChatNotificationSettings
import com.anongram.app.features.settings.notifications.data.NotificationDelivery
import com.anongram.app.features.settings.notifications.data.NotificationPreview
import com.anongram.app.features.settings.notifications.i18n.NotificationsI18n

@Composable
internal fun NotificationToggleCard(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val strings = NotificationsI18n.current
    val scheme = LocalAnonGramScheme.current
    val version by ChatNotificationSettings.changes.collectAsState()
    val enabled = remember(context, version) { ChatNotificationSettings.isEnabled(context) }
    val privateEnabled = remember(context, version) { ChatNotificationSettings.isCategoryEnabled(context, false) }
    val groupEnabled = remember(context, version) { ChatNotificationSettings.isCategoryEnabled(context, true) }
    val lockedAlert = remember(context) { mutableStateOf(FcmWakeSettings.lockedAlert(context)) }
    val lockedPreview = remember(context) { mutableStateOf(FcmWakeSettings.lockedPreview(context)) }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        NotificationSection(strings.backgroundOptions) {
            NotificationSwitch(strings.notificationsEnabled, enabled) { ChatNotificationSettings.setEnabled(context, it) }
            NotificationDivider()
            NotificationSwitch(strings.privateChats, privateEnabled) {
                ChatNotificationSettings.setCategoryEnabled(context, false, it)
            }
            NotificationDivider()
            NotificationSwitch(strings.groups, groupEnabled) {
                ChatNotificationSettings.setCategoryEnabled(context, true, it)
            }
            NotificationDivider()
            NotificationSwitch(strings.fcmLockedAlert, lockedAlert.value) {
                lockedAlert.value = it
                FcmWakeSettings.setLockedAlert(context, it)
            }
            NotificationDivider()
            NotificationSwitch(strings.fcmLockedPreview, lockedPreview.value) {
                lockedPreview.value = it
                FcmWakeSettings.setLockedPreview(context, it)
            }
            Text(
                strings.fcmLockedPreviewHint,
                color = scheme.textSecondary,
                fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
            )
        }
        NotificationPreferenceCards()
        com.anongram.app.features.push.ui.NotificationDeliveryStatus()
    }
}

@Composable
internal fun NotificationPreferenceCards(chatId: String? = null) {
    val context = LocalContext.current
    val scheme = LocalAnonGramScheme.current
    val strings = NotificationsI18n.current
    val version by ChatNotificationSettings.changes.collectAsState()
    val prefs = remember(context, chatId, version) { ChatNotificationSettings.get(context, chatId) }
    val update: (ChatNotificationPreferences) -> Unit = { ChatNotificationSettings.set(context, chatId, it) }
    val modes = linkedMapOf(
        NotificationDelivery.INHERIT to strings.inherit,
        NotificationDelivery.ALERT to strings.sound,
        NotificationDelivery.QUIET to strings.silent,
        NotificationDelivery.OFF to strings.off
    )
    val previews = linkedMapOf(
        NotificationPreview.INHERIT to strings.inherit,
        NotificationPreview.FULL to strings.fullPreview,
        NotificationPreview.NAME to strings.nameOnly,
        NotificationPreview.GENERIC to strings.genericOnly
    ).filterKeys { chatId != null || it != NotificationPreview.INHERIT }
    val reminders = linkedMapOf<Int?, String>(
        null to strings.inherit,
        0 to strings.off,
        15 to strings.minutesFormat(15),
        30 to strings.minutesFormat(30),
        60 to strings.minutesFormat(60)
    )

    NotificationSection(strings.general) {
        val timedMute = if (chatId != null) {
            com.anongram.app.core.db.schema.chats.ChatsDbDao.loadAllChatMeta()[chatId]?.mutedUntilMs
        } else null
        val displayedMode = when {
            timedMute != null && (timedMute == 0L || timedMute > System.currentTimeMillis()) -> NotificationDelivery.OFF
            prefs.quietUntil > System.currentTimeMillis() -> NotificationDelivery.QUIET
            else -> prefs.delivery
        }
        NotificationChoice(strings.notificationMode, modes.getValue(displayedMode),
            modes.filterKeys { chatId != null || it != NotificationDelivery.INHERIT }) { chosen ->
            if (chatId != null && chosen == NotificationDelivery.OFF) {
                ChatNotificationSettings.setChatMuted(chatId, 0)
            } else {
                if (chatId != null && timedMute != null) ChatNotificationSettings.setChatMuted(chatId, null)
                update(prefs.copy(delivery = chosen, quietUntil = 0L))
            }
        }
        NotificationDivider()
        NotificationChoice(strings.privacy, previews.getValue(prefs.preview), previews) {
            update(prefs.copy(preview = it))
        }
    }
    Text(strings.privacyHint, color = scheme.textSecondary, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 12.dp))

    NotificationSoundControls(chatId, version)
    Text(strings.androidChannelHint, color = scheme.textSecondary, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 12.dp))

    NotificationSection(strings.reminders) {
        NotificationChoice(strings.repeatNotification, reminders.getValue(prefs.reminderMinutes ?: if (chatId == null) 0 else null),
            reminders.filterKeys { chatId != null || it != null }) {
            update(prefs.copy(reminderMinutes = it))
        }
    }
    Text(strings.reminderHint, color = scheme.textSecondary, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 12.dp))
}

@Composable
private fun NotificationSoundControls(chatId: String?, version: Long) {
    val context = LocalContext.current
    val strings = NotificationsI18n.current
    val channel = remember(context, chatId, version) { ChatNotificationChannels.resolve(context, chatId) }
    val popup = channel.importance >= NotificationManager.IMPORTANCE_HIGH
    val vibrates = channel.shouldVibrate()
    val defaultTone = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
    val toneName = remember(context, channel.sound, strings) {
        when (channel.sound) {
            null -> strings.silent
            defaultTone -> strings.toneDefault
            else -> runCatching { RingtoneManager.getRingtone(context, channel.sound)?.getTitle(context) }
                .getOrNull() ?: strings.systemTone
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        @Suppress("DEPRECATION")
        val uri = result.data?.getParcelableExtra<Uri>(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
        ChatNotificationChannels.configure(context, chatId, uri, vibrates, popup)
    }
    val openAndroidSettings = {
        runCatching { context.startActivity(ChatNotificationChannels.settingsIntent(context, chatId)) }
        Unit
    }
    NotificationSection(strings.androidChannelSettings) {
        if (channel.importance != NotificationManager.IMPORTANCE_NONE) {
            NotificationRow(strings.systemTone, toneName) {
                runCatching {
                    picker.launch(Intent(RingtoneManager.ACTION_RINGTONE_PICKER)
                        .putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_NOTIFICATION)
                        .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
                        .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, true)
                        .putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, channel.sound))
                }
            }
            NotificationDivider()
            NotificationSwitch(strings.vibration, vibrates) {
                ChatNotificationChannels.configure(context, chatId, channel.sound, it, popup)
            }
            NotificationDivider()
            NotificationSwitch(strings.popups, popup) {
                ChatNotificationChannels.configure(context, chatId, channel.sound, vibrates, it)
            }
            NotificationDivider()
        }
        NotificationRow(strings.systemNotificationSettings, null, openAndroidSettings)
    }
}

@Composable
internal fun NotificationSection(title: String, content: @Composable () -> Unit) {
    val scheme = LocalAnonGramScheme.current
    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Text(title, color = scheme.accent, fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 12.dp))
        AnonGramIslandCard { content() }
    }
}

@Composable
internal fun NotificationDivider() {
    HorizontalDivider(color = LocalAnonGramScheme.current.divider, modifier = Modifier.padding(start = 16.dp))
}

@Composable
internal fun NotificationRow(title: String, value: String?, onClick: () -> Unit) {
    val scheme = LocalAnonGramScheme.current
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(title, color = scheme.textPrimary, fontSize = 15.sp, modifier = Modifier.weight(1f))
        if (value != null) Text(value, color = scheme.accent, fontSize = 13.sp)
    }
}

@Composable
internal fun <T> NotificationChoice(title: String, value: String, options: Map<T, String>, onChange: (T) -> Unit) {
    val scheme = LocalAnonGramScheme.current
    var expanded by remember { mutableStateOf(false) }
    androidx.compose.foundation.layout.Box {
        NotificationRow(title, value) { expanded = true }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.background(scheme.card)
        ) {
            for ((key, label) in options) {
                DropdownMenuItem(
                    text = { Text(label, color = if (label == value) scheme.accent else scheme.textPrimary) },
                    onClick = { onChange(key); expanded = false }
                )
            }
        }
    }
}

@Composable
private fun NotificationSwitch(title: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    val scheme = LocalAnonGramScheme.current
    Row(
        Modifier.fillMaxWidth().toggleable(checked, role = Role.Switch, onValueChange = onChange)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, color = scheme.textPrimary, fontSize = 15.sp, modifier = Modifier.weight(1f))
        Switch(checked, onCheckedChange = null, colors = SwitchDefaults.colors(
            checkedThumbColor = scheme.onAccent, checkedTrackColor = scheme.accent,
            uncheckedThumbColor = scheme.textSecondary, uncheckedTrackColor = scheme.card,
            uncheckedBorderColor = scheme.islandBorder
        ))
    }
}
