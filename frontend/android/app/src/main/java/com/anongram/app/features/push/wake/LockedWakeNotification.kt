package com.anongram.app.features.push.wake

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.graphics.drawable.IconCompat
import com.anongram.app.MainActivity
import com.anongram.app.R
import com.anongram.app.features.push.messages.ChatNotificationChannels
import com.anongram.app.features.push.messages.ChatNotificationCards
import com.anongram.app.features.push.messages.ChatNotificationImages
import com.anongram.app.features.push.messages.ChatNotificationShortcuts
import com.anongram.app.features.push.messages.ChatNotificationThreads
import com.anongram.app.features.settings.notifications.data.ChatNotificationSettings
import com.anongram.app.features.settings.notifications.data.NotificationDelivery
import com.anongram.app.features.settings.notifications.i18n.NotificationsI18n

internal object LockedWakeNotification {
    private const val ID = 0x414746
    private const val LOCKED_SHORTCUT = "locked-preview"

    fun show(
        context: Context, mode: NotificationDelivery, name: String?, avatar: String?,
        excerpt: String? = null, testTag: String? = null, chatId: String? = null
    ): Boolean {
        val manager = NotificationManagerCompat.from(context)
        if ((!FcmWakeSettings.lockedAlert(context) && name == null) ||
            !ChatNotificationSettings.isEnabled(context) || !manager.areNotificationsEnabled()
        ) return false
        val quiet = mode == NotificationDelivery.QUIET
        val channel = if (quiet) ChatNotificationChannels.quiet(context) else ChatNotificationChannels.lockedAlert(context)
        if (channel.importance == NotificationManager.IMPORTANCE_NONE) return false
        val strings = NotificationsI18n.forContext(context)
        val title = strings.newMessage
        val body = excerpt ?: title
        val open = PendingIntent.getActivity(context, ID, Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        if (name == null && testTag == null) {
            ChatNotificationShortcuts.remove(context, listOf(LOCKED_SHORTCUT))
        }
        val card = NotificationCompat.Builder(context, channel.id)
            .setSmallIcon(R.drawable.ic_notif_shield)
            .setContentTitle(name ?: title)
            .setContentText(body.takeIf { name != null })
            .setContentIntent(open)
            .setAutoCancel(true)
            .setSilent(quiet || (excerpt != null && testTag == null))
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(NotificationCompat.Builder(context, channel.id)
                .setSmallIcon(R.drawable.ic_notif_shield).setContentTitle(title).build())
            .apply {
                if (name != null) {
                    val image = ChatNotificationImages.avatar(name, avatar, ChatNotificationCards.theme(context, chatId))
                    val icon = IconCompat.createWithBitmap(image)
                    val token = chatId?.let(ChatNotificationThreads::token)
                    val sender = Person.Builder().setName(name).setIcon(icon)
                        .apply { if (token != null) setKey(token) }
                        .build()
                    val recipient = Person.Builder().setName(strings.you).build()
                    setCategory(NotificationCompat.CATEGORY_MESSAGE)
                    setLargeIcon(image)
                    setStyle(NotificationCompat.MessagingStyle(recipient)
                        .setGroupConversation(false)
                        .addMessage(body, System.currentTimeMillis(), sender))
                    val shortcut = if (testTag != null) {
                        ChatNotificationShortcuts.publish(
                            context, testTag.substringAfterLast('.'), sender, icon,
                            31 * name.hashCode() + avatar.hashCode(), test = true
                        )
                    } else {
                        token?.let { ChatNotificationShortcuts.find(context, it) }
                            ?: ChatNotificationShortcuts.publish(
                                context, LOCKED_SHORTCUT, sender, icon,
                                31 * name.hashCode() + avatar.hashCode(), test = false, openAppOnly = true
                            )
                    }
                    shortcut?.let { setShortcutId(it) }
                }
                if (excerpt != null) {
                    setTimeoutAfter(10 * 60 * 1000L)
                }
            }
            .build()
        return runCatching {
            if (testTag == null) manager.notify(ID, card) else manager.notify(testTag, ID, card)
        }.isSuccess
    }

    fun clear(context: Context) {
        context.getSystemService(NotificationManager::class.java)?.cancel(ID)
        ChatNotificationShortcuts.remove(context, listOf(LOCKED_SHORTCUT))
    }
}
