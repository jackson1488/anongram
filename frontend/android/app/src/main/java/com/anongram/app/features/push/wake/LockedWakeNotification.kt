package com.anongram.app.features.push.wake

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.anongram.app.MainActivity
import com.anongram.app.R
import com.anongram.app.features.push.messages.ChatNotificationChannels
import com.anongram.app.features.settings.notifications.data.ChatNotificationSettings
import com.anongram.app.features.settings.notifications.data.NotificationDelivery
import com.anongram.app.features.settings.notifications.i18n.NotificationsI18n

internal object LockedWakeNotification {
    private const val ID = 0x414746

    fun show(context: Context, excerpt: String? = null) {
        val manager = NotificationManagerCompat.from(context)
        if (!FcmWakeSettings.acceptsWake(context) ||
            (if (excerpt == null) !FcmWakeSettings.lockedAlert(context) else !FcmWakeSettings.lockedPreview(context)) ||
            !ChatNotificationSettings.isEnabled(context) || !manager.areNotificationsEnabled() ||
            ChatNotificationSettings.get(context).delivery == NotificationDelivery.OFF ||
            (!ChatNotificationSettings.isCategoryEnabled(context, false) &&
                !ChatNotificationSettings.isCategoryEnabled(context, true))
        ) return
        val open = PendingIntent.getActivity(context, ID, Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val card = NotificationCompat.Builder(context, ChatNotificationChannels.quiet(context).id)
            .setSmallIcon(R.drawable.ic_notif_shield)
            .setContentTitle(NotificationsI18n.forContext(context).newMessage)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .apply {
                if (excerpt != null) {
                    setContentText(excerpt)
                    setStyle(NotificationCompat.BigTextStyle().bigText(excerpt))
                    setTimeoutAfter(10 * 60 * 1000L)
                }
            }
            .build()
        runCatching { manager.notify(ID, card) }
    }

    fun clear(context: Context) {
        context.getSystemService(NotificationManager::class.java)?.cancel(ID)
    }
}
