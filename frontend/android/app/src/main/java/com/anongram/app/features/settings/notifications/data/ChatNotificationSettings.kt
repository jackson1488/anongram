package com.anongram.app.features.settings.notifications.data

import android.content.Context
import com.anongram.app.core.db.AnonGramEncryptedDb
import kotlinx.coroutines.flow.MutableStateFlow
import java.security.MessageDigest

internal enum class NotificationDelivery { INHERIT, ALERT, QUIET, OFF }
internal enum class NotificationPreview { INHERIT, FULL, NAME, GENERIC }

internal data class ChatNotificationPreferences(
    val delivery: NotificationDelivery = NotificationDelivery.INHERIT,
    val preview: NotificationPreview = NotificationPreview.INHERIT,
    val reminderMinutes: Int? = null,
    val channel: String? = null,
    val quietUntil: Long = 0L
)

internal object ChatNotificationSettings {
    val changes = MutableStateFlow(0L)

    private fun prefs(context: Context) = context.getSharedPreferences(
        AnonGramEncryptedDb.scopedPrefsName("chat_notification_settings"), Context.MODE_PRIVATE
    )

    private fun key(chatId: String?) = chatId?.let {
        val digest = MessageDigest.getInstance("SHA-256").digest(it.toByteArray())
        digest.joinToString("") { byte -> "%02x".format(byte) }
    } ?: "global"

    fun get(context: Context, chatId: String? = null): ChatNotificationPreferences {
        val prefs = prefs(context)
        val key = key(chatId)
        val defaultDelivery = if (chatId == null) NotificationDelivery.ALERT else NotificationDelivery.INHERIT
        return ChatNotificationPreferences(
            delivery = NotificationDelivery.entries.firstOrNull {
                it.name == prefs.getString("$key.delivery", null)
            } ?: defaultDelivery,
            preview = if (chatId == null) {
                NotificationPreview.entries.firstOrNull {
                    it != NotificationPreview.INHERIT && it.name == prefs.getString("$key.preview", null)
                } ?: NotificationPreview.FULL
            } else {
                val explicit = prefs.getString("$key.previewOverride", null)
                NotificationPreview.entries.firstOrNull { it.name == explicit }
                    ?: when (prefs.getString("$key.preview", null)) {
                        "NAME" -> NotificationPreview.NAME
                        "GENERIC" -> NotificationPreview.GENERIC
                        else -> NotificationPreview.INHERIT
                    }
            },
            reminderMinutes = prefs.getInt("$key.reminder", -1).takeIf { it in listOf(0, 15, 30, 60) },
            channel = prefs.getString("$key.channel", null),
            quietUntil = prefs.getLong("$key.quietUntil", 0L)
        )
    }

    @Synchronized
    fun set(context: Context, chatId: String?, value: ChatNotificationPreferences) {
        val key = key(chatId)
        prefs(context).edit()
            .putString("$key.delivery", value.delivery.name)
            .putString(if (chatId == null) "$key.preview" else "$key.previewOverride", value.preview.name)
            .putInt("$key.reminder", value.reminderMinutes ?: -1)
            .putString("$key.channel", value.channel)
            .putLong("$key.quietUntil", value.quietUntil)
            .apply()
        changes.value++
    }

    fun setChatMuted(chatId: String, until: Long?) {
        val dao = com.anongram.app.core.db.schema.chats.ChatsDbDao
        val meta = dao.loadAllChatMeta()[chatId] ?: return
        dao.upsertChatMeta(meta.copy(mutedUntilMs = until))
        dao.notifyChatUpdated(chatId)
        changes.value++
    }

    fun effectiveDelivery(global: ChatNotificationPreferences, chat: ChatNotificationPreferences): NotificationDelivery =
        if (chat.quietUntil > System.currentTimeMillis() && chat.delivery != NotificationDelivery.OFF)
            NotificationDelivery.QUIET else delivery(global.delivery, chat.delivery)

    fun isEnabled(context: Context): Boolean = prefs(context).getBoolean("notifications_enabled", true)

    @Synchronized
    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean("notifications_enabled", enabled).apply()
        changes.value++
    }

    fun isCategoryEnabled(context: Context, group: Boolean): Boolean =
        prefs(context).getBoolean(if (group) "groups" else "direct", true)

    @Synchronized
    fun setCategoryEnabled(context: Context, group: Boolean, enabled: Boolean) {
        prefs(context).edit().putBoolean(if (group) "groups" else "direct", enabled).apply()
        changes.value++
    }

    fun delivery(global: NotificationDelivery, chat: NotificationDelivery): NotificationDelivery =
        if (chat == NotificationDelivery.INHERIT) global else chat

    fun preview(global: NotificationPreview, chat: NotificationPreview): NotificationPreview =
        if (chat == NotificationPreview.INHERIT) global else chat
}
