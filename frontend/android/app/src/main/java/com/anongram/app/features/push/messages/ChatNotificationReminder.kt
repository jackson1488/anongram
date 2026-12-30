package com.anongram.app.features.push.messages

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.core.db.schema.chats.ChatsDbDao
import com.anongram.app.features.settings.notifications.data.ChatNotificationSettings
import com.anongram.app.features.settings.notifications.data.NotificationDelivery
import com.anongram.app.features.settings.notifications.data.NotificationPreview
import java.util.concurrent.TimeUnit

class ChatNotificationReminder(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext
        val token = inputData.getString("token") ?: return Result.success()
        val revision = inputData.getString("revision") ?: return Result.success()
        val event = AnonGramEncryptedDb.scopeStateFlow.value
        AnonGramEncryptedDb.withNotificationSession(event) {
            val route = ChatNotificationThreads.get(token)?.takeIf { it.revision == revision }
                ?: return@withNotificationSession
            val meta = ChatsDbDao.loadAllChatMeta()[route.chatId] ?: return@withNotificationSession
            if (ChatMessageNotifications.playMode(app, meta) != NotificationDelivery.ALERT ||
                !ChatMessageNotifications.allowsPreview(app, meta)) return@withNotificationSession
            val global = ChatNotificationSettings.get(app)
            val chat = ChatNotificationSettings.get(app, meta.chatId)
            if ((chat.reminderMinutes ?: global.reminderMinutes) != inputData.getInt("minutes", 0) ||
                ChatNotificationSettings.preview(global.preview, chat.preview) == NotificationPreview.GENERIC ||
                ChatsDbDao.loadMessage(meta.chatId, route.messageId)?.isUnread != true
            ) return@withNotificationSession
            val notificationManager = app.getSystemService(NotificationManager::class.java)
                ?: return@withNotificationSession
            val tag = ChatMessageNotifications.TAG_PREFIX + token
            val card = notificationManager.activeNotifications.firstOrNull { it.tag == tag }
                ?.notification ?: return@withNotificationSession
            if (card.channelId == ChatNotificationChannels.QUIET) return@withNotificationSession
            val updated = Notification.Builder.recoverBuilder(app, card)
                .setSubText(ChatNotificationAge.subText(card.`when`,
                    card.extras.getInt(ChatNotificationAge.COUNT)))
                .setGroupAlertBehavior(Notification.GROUP_ALERT_CHILDREN)
                .setOnlyAlertOnce(false).build()
            notificationManager.notify(tag, ChatMessageNotifications.ID, updated)
        }
        return Result.success()
    }

    companion object {
        fun enqueue(context: Context, token: String, revision: String, minutes: Int) {
            val name = "notification-reminder-$token"
            runCatching {
                val manager = WorkManager.getInstance(context)
                if (minutes <= 0) {
                    manager.cancelUniqueWork(name)
                } else {
                    val first = request(token, revision, minutes)
                    val repeat = request(token, revision, minutes)
                    manager.beginUniqueWork(name, ExistingWorkPolicy.REPLACE, first).then(repeat).enqueue()
                }
            }
        }

        private fun request(token: String, revision: String, minutes: Int) =
            OneTimeWorkRequestBuilder<ChatNotificationReminder>()
                .setInputData(workDataOf("token" to token, "revision" to revision, "minutes" to minutes))
                .setInitialDelay(minutes.toLong(), TimeUnit.MINUTES)
                .build()
    }
}
