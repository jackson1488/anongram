package com.anongram.app.features.push.messages

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.icu.text.RelativeDateTimeFormatter
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.core.i18n.LanguageSettingsStore
import java.util.Locale
import java.util.concurrent.TimeUnit

internal object ChatNotificationAge {
    private const val WORK = "anongram-notification-age"
    const val COUNT = "anongram.notification.unreadCount"
    private const val MINUTE = 60_000L
    private const val HOUR = 60 * MINUTE
    private const val DAY = 24 * HOUR

    fun label(whenMs: Long, now: Long = System.currentTimeMillis()): String {
        val formatter = RelativeDateTimeFormatter.getInstance(Locale.forLanguageTag(LanguageSettingsStore.language.value.code))
        val elapsed = (now - whenMs).coerceAtLeast(0)
        val last = RelativeDateTimeFormatter.Direction.LAST
        return when {
            elapsed < MINUTE -> formatter.format(RelativeDateTimeFormatter.Direction.PLAIN, RelativeDateTimeFormatter.AbsoluteUnit.NOW)
            elapsed < HOUR -> formatter.format((elapsed / MINUTE).toDouble(), last, RelativeDateTimeFormatter.RelativeUnit.MINUTES)
            elapsed < DAY -> formatter.format((elapsed / HOUR).toDouble(), last, RelativeDateTimeFormatter.RelativeUnit.HOURS)
            else -> formatter.format((elapsed / DAY).toDouble(), last, RelativeDateTimeFormatter.RelativeUnit.DAYS)
        }
    }

    fun subText(time: Long, count: Int): String = buildString {
        append(label(time))
        if (count > 1) append(" · ").append(count)
    }

    fun untilNextChange(time: Long, now: Long): Long {
        val elapsed = (now - time).coerceAtLeast(0)
        val unit = when {
            elapsed < HOUR -> MINUTE
            elapsed < DAY -> HOUR
            else -> DAY
        }
        return unit - elapsed % unit
    }

    fun schedule(context: Context, replace: Boolean, newCardTime: Long? = null) {
        if (!AnonGramEncryptedDb.isUnlocked()) return
        val now = System.currentTimeMillis()
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val activeTimes = manager.activeNotifications.asSequence()
            .filter { it.tag?.startsWith(ChatMessageNotifications.TAG_PREFIX) == true && it.notification.extras.containsKey(COUNT) }
            .map { it.notification.`when` }
        val delay = (activeTimes + listOfNotNull(newCardTime)).minOfOrNull { untilNextChange(it, now) } ?: return
        val request = OneTimeWorkRequestBuilder<ChatNotificationAgeWorker>()
            .setInitialDelay(delay, TimeUnit.MILLISECONDS).build()
        val policy = if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.APPEND_OR_REPLACE
        runCatching { WorkManager.getInstance(context).enqueueUniqueWork(WORK, policy, request) }
    }
}

class ChatNotificationAgeWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val context = applicationContext
        val manager = context.getSystemService(NotificationManager::class.java) ?: return Result.success()
        val scope = AnonGramEncryptedDb.scopeStateFlow.value
        AnonGramEncryptedDb.withNotificationSession(scope) {
            for (posted in manager.activeNotifications) {
                val tag = posted.tag?.takeIf { it.startsWith(ChatMessageNotifications.TAG_PREFIX) } ?: continue
                val card = posted.notification
                if (!card.extras.containsKey(ChatNotificationAge.COUNT)) continue
                val text = ChatNotificationAge.subText(card.`when`,
                    card.extras.getInt(ChatNotificationAge.COUNT))
                if (text == card.extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()) continue
                val updated = Notification.Builder.recoverBuilder(context, card)
                    .setSubText(text)
                    .setOnlyAlertOnce(true)
                    .build()
                manager.notify(tag, posted.id, updated)
            }
            ChatNotificationAge.schedule(context, replace = false)
        }
        return Result.success()
    }
}
