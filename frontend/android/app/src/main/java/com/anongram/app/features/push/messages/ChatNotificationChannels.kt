package com.anongram.app.features.push.messages

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.net.Uri
import android.provider.Settings
import com.anongram.app.features.settings.notifications.data.ChatNotificationSettings
import com.anongram.app.features.settings.notifications.i18n.NotificationsI18n
import java.util.UUID

internal object ChatNotificationChannels {
    private const val DEFAULT = "anongram.messages.default"
    const val QUIET = "anongram.messages.quiet.v2"

    fun resolve(context: Context, chatId: String?): NotificationChannel {
        val strings = NotificationsI18n.forContext(context)
        val personal = chatId?.let { ChatNotificationSettings.get(context, it).channel }
        val id = personal ?: ChatNotificationSettings.get(context).channel ?: DEFAULT
        return register(context, id, strings.messageChannel, NotificationManager.IMPORTANCE_DEFAULT)
    }

    fun quiet(context: Context): NotificationChannel =
        register(context, QUIET, NotificationsI18n.forContext(context).quietChannel, NotificationManager.IMPORTANCE_LOW)

    fun lockedAlert(context: Context, chatId: String?): NotificationChannel {
        val custom = chatId?.let { ChatNotificationSettings.get(context, it).channel }
            ?: ChatNotificationSettings.get(context).channel
        return if (custom != null) resolve(context, chatId)
        else register(context, "anongram.messages.locked", NotificationsI18n.forContext(context).messageChannel,
            NotificationManager.IMPORTANCE_HIGH)
    }

    fun settingsIntent(context: Context, chatId: String?): Intent =
        Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            .putExtra(Settings.EXTRA_CHANNEL_ID, resolve(context, chatId).id)

    fun configure(
        context: Context,
        chatId: String?,
        sound: Uri?,
        vibrates: Boolean,
        popup: Boolean
    ) {
        val old = resolve(context, chatId)
        if (old.importance == NotificationManager.IMPORTANCE_NONE) return
        val importance = if (popup) NotificationManager.IMPORTANCE_HIGH else NotificationManager.IMPORTANCE_DEFAULT
        val prefs = ChatNotificationSettings.get(context, chatId)
        if (prefs.channel != null && old.sound == sound && old.shouldVibrate() == vibrates && old.importance == importance) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val id = "anongram.messages.custom.${UUID.randomUUID()}"
        // Keep channel labels generic so hidden previews don't leak names in Android settings.
        val label = NotificationsI18n.forContext(context).let {
            if (chatId == null) it.messageChannel else it.specialChannel
        }
        register(context, id, label, importance, sound, vibrates)
        ChatNotificationSettings.set(context, chatId, prefs.copy(channel = id))
        prefs.channel?.let(manager::deleteNotificationChannel)
    }

    private fun register(
        context: Context,
        id: String,
        name: String,
        importance: Int,
        sound: Uri? = if (id == QUIET) null else RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
        vibrates: Boolean = false
    ): NotificationChannel {
        val manager = checkNotNull(context.getSystemService(NotificationManager::class.java))
        manager.getNotificationChannel(id)?.let { return it }
        val channel = NotificationChannel(id, name, importance).apply {
            val audio = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).build()
            setSound(sound, audio)
            if (!vibrates) vibrationPattern = null
            enableVibration(vibrates)
        }
        manager.createNotificationChannel(channel)
        return manager.getNotificationChannel(id) ?: channel
    }
}
