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
import com.anongram.app.features.push.messages.ChatMessageNotifications
import com.anongram.app.features.push.messages.ChatNotificationChannels
import com.anongram.app.features.push.messages.ChatNotificationIntents
import com.anongram.app.features.push.messages.ChatNotificationCards
import com.anongram.app.features.push.messages.ChatNotificationImages
import com.anongram.app.features.push.messages.ChatNotificationShortcuts
import com.anongram.app.features.push.messages.ChatNotificationThreads
import com.anongram.app.features.settings.notifications.data.ChatNotificationSettings
import com.anongram.app.features.settings.notifications.data.NotificationDelivery
import com.anongram.app.features.settings.notifications.i18n.NotificationsI18n

internal object LockedWakeNotification {
    private const val ID = 0x414746
    private const val TAG_PREFIX = "anongram.locked.chat."
    private const val LOCKED_SHORTCUT = "locked-preview"

    fun show(
        context: Context, mode: NotificationDelivery, name: String?, avatar: String?,
        excerpt: String? = null, testTag: String? = null, chatId: String? = null, unlocked: Boolean = false, enrich: Boolean = false
    ): Boolean {
        val manager = NotificationManagerCompat.from(context)
        if ((!FcmWakeSettings.lockedAlert(context) && name == null) ||
            !ChatNotificationSettings.isEnabled(context) || !manager.areNotificationsEnabled()
        ) return false
        val quiet = mode == NotificationDelivery.QUIET
        val channel = when {
            quiet -> ChatNotificationChannels.quiet(context)
            unlocked -> ChatNotificationChannels.resolve(context, chatId)
            else -> ChatNotificationChannels.lockedAlert(context, chatId)
        }
        if (channel.importance == NotificationManager.IMPORTANCE_NONE) return false
        val strings = NotificationsI18n.forContext(context)
        val title = strings.newMessage
        val body = excerpt ?: title
        val token = chatId?.let(ChatNotificationThreads::token)
        val open = if (unlocked && token != null) ChatNotificationIntents.openChat(context, token)
            else PendingIntent.getActivity(context, ID, Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val id = if (unlocked) ChatMessageNotifications.ID else ID
        val tag = testTag ?: if (unlocked) ChatMessageNotifications.TAG_PREFIX + token else TAG_PREFIX + (token ?: "default")
        val android = context.getSystemService(NotificationManager::class.java)
        val current = android?.activeNotifications?.firstOrNull { it.id == id && it.tag == tag }
        val sameChannel = current?.notification?.channelId == channel.id
        val update = current != null && sameChannel && (enrich || quiet ||
            System.currentTimeMillis() - current.postTime in 0L..ChatMessageNotifications.BURST_WINDOW_MS)
        val lockedShortcut = token?.let { "$LOCKED_SHORTCUT-$it" } ?: LOCKED_SHORTCUT
        if (name == null && testTag == null) {
            ChatNotificationShortcuts.remove(context, listOf(lockedShortcut))
        }
        val card = NotificationCompat.Builder(context, channel.id)
            .setSmallIcon(R.drawable.ic_notif_shield)
            .setContentTitle(name ?: title)
            .setContentText(body.takeIf { name != null })
            .setContentIntent(open)
            .setAutoCancel(true)
            .setSilent(quiet && !update)
            .setOnlyAlertOnce(update)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(NotificationCompat.Builder(context, channel.id)
                .setSmallIcon(R.drawable.ic_notif_shield).setContentTitle(title).build())
            .apply {
                if (name != null) {
                    val image = ChatNotificationImages.avatar(name, avatar, ChatNotificationCards.theme(context, chatId))
                    val icon = IconCompat.createWithBitmap(image)
                    val sender = Person.Builder().setName(name).setIcon(icon)
                        .apply { if (token != null) setKey(token) }
                        .build()
                    val recipient = Person.Builder().setName(strings.you).build()
                    setCategory(NotificationCompat.CATEGORY_MESSAGE)
                    setLargeIcon(image)
                    setStyle(NotificationCompat.MessagingStyle(recipient)
                        .setGroupConversation(false)
                        .addMessage(body, System.currentTimeMillis(), sender))
                    val shortcut = if (unlocked && token != null) {
                        ChatNotificationShortcuts.publish(
                            context, token, sender, icon, 31 * name.hashCode() + avatar.hashCode(), test = false
                        )
                    } else if (testTag != null) {
                        ChatNotificationShortcuts.publish(
                            context, testTag.substringAfterLast('.'), sender, icon,
                            31 * name.hashCode() + avatar.hashCode(), test = true
                        )
                    } else {
                        token?.let { ChatNotificationShortcuts.find(context, it) }
                            ?: ChatNotificationShortcuts.publish(
                                context, lockedShortcut, sender, icon,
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
            if (unlocked) card.extras.putBoolean(ChatMessageNotifications.PENDING_PREVIEW, true)
            if (current != null && !sameChannel) manager.cancel(tag, id)
            manager.notify(tag, id, card)
            PushTiming.mark("notification_posted")
        }.isSuccess
    }

    fun clear(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.cancel(ID)
        val tokens = manager.activeNotifications.mapNotNull { record ->
            val tag = record.tag?.takeIf { record.id == ID && it.startsWith(TAG_PREFIX) } ?: return@mapNotNull null
            manager.cancel(tag, ID)
            tag.removePrefix(TAG_PREFIX).takeUnless { it == "default" }?.let { "$LOCKED_SHORTCUT-$it" }
                ?: LOCKED_SHORTCUT
        }
        ChatNotificationShortcuts.remove(context, tokens + LOCKED_SHORTCUT)
    }
}
