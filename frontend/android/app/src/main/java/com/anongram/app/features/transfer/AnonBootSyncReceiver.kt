package com.anongram.app.features.transfer

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * При загрузке устройства или обновлении APK проверяет наличие ожидающих оффлайн-регистраций
 * или неотправленных сообщений и ставит фоновую задачу `WorkManager`.
 */
class AnonBootSyncReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            val appCtx = context.applicationContext
            AnonBackgroundSyncScheduler.triggerIfAnythingPending(appCtx)
            com.anongram.app.features.push.wake.NotificationInboxSync.ensureStarted(appCtx)
            com.anongram.app.features.push.wake.NotificationInboxSync.enqueue(appCtx)
            com.anongram.app.features.push.service.AnonChatSyncService.start(appCtx)
        }
    }
}
