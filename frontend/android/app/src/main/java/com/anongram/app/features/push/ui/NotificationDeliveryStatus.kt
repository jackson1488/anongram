package com.anongram.app.features.push.ui

import android.content.Intent
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.NotificationManagerCompat
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.features.push.data.PushSettingsStore
import com.anongram.app.features.push.service.AnonChatSyncService
import com.anongram.app.features.push.wake.NotificationInboxSync
import com.anongram.app.features.push.wake.FcmRegistrationState
import com.anongram.app.features.push.wake.FcmWakeSettings
import com.anongram.app.features.settings.dev.data.DevModeStore
import com.anongram.app.features.settings.notifications.i18n.NotificationsI18n
import com.anongram.app.features.settings.notifications.ui.components.NotificationRow
import com.anongram.app.features.settings.notifications.ui.components.NotificationSection
import kotlinx.coroutines.delay

@Composable
internal fun NotificationDeliveryStatus() {
    val context = LocalContext.current
    val strings = NotificationsI18n.current
    var status by remember(context) { mutableStateOf(snapshot(context)) }
    LaunchedEffect(context) {
        while (true) {
            status = snapshot(context)
            delay(1500)
        }
    }
    NotificationSection(strings.deliveryStatus) {
        val fcmLabel = when (status.fcm) {
            FcmRegistrationState.UNAVAILABLE -> strings.fcmUnavailable
            FcmRegistrationState.PENDING -> strings.fcmPending
            FcmRegistrationState.GOOGLE_RETRY -> strings.fcmGoogleRetry
            FcmRegistrationState.RELAY_RETRY -> strings.fcmRelayRetry
            FcmRegistrationState.REGISTERED -> strings.fcmRegistered
        }
        NotificationRow(strings.fcmWake, fcmLabel) {
            FcmWakeSettings.scheduleRegistration(context, replace = true)
        }
        when {
            !status.permission -> NotificationRow(strings.systemNotificationSettings, strings.off) {
                val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                runCatching { context.startActivity(intent) }
            }
            !status.networkEnabled -> NotificationRow(strings.checkDelivery, strings.networkDisabled) {
                NotificationInboxSync.enqueue(context, replacePending = true)
            }
            !status.databaseOpen -> NotificationRow(strings.checkDelivery, strings.databaseLocked) {
                NotificationInboxSync.enqueue(context, replacePending = true)
            }
            !status.enabled -> NotificationRow(strings.startDelivery, strings.off) {
                PushSettingsStore.setForegroundServiceEnabled(context, true)
                AnonChatSyncService.start(context)
                NotificationInboxSync.enqueue(context, replacePending = true)
            }
            !status.running -> NotificationRow(strings.startDelivery, strings.serviceStopped) {
                AnonChatSyncService.start(context)
                NotificationInboxSync.enqueue(context, replacePending = true)
            }
            else -> NotificationRow(strings.checkDelivery, strings.serviceRunning) {
                NotificationInboxSync.enqueue(context, replacePending = true)
            }
        }
    }
}

private data class DeliverySnapshot(
    val permission: Boolean, val networkEnabled: Boolean, val databaseOpen: Boolean,
    val enabled: Boolean, val running: Boolean, val fcm: FcmRegistrationState
)

private fun snapshot(context: android.content.Context) = DeliverySnapshot(
    NotificationManagerCompat.from(context).areNotificationsEnabled(),
    DevModeStore.isNetworkEnabled(), AnonGramEncryptedDb.isUnlocked(),
    PushSettingsStore.isForegroundServiceEnabled(context), AnonChatSyncService.isRunning, FcmWakeSettings.state(context)
)
