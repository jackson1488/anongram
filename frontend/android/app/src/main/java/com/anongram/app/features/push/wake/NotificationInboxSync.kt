package com.anongram.app.features.push.wake

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OutOfQuotaPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.core.db.schema.chats.ChatsDbDao
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import com.anongram.app.features.chats.group.data.DbGroupRepository
import com.anongram.app.features.push.messages.ChatMessageNotifications
import com.anongram.app.features.settings.notifications.data.ChatNotificationSettings
import com.anongram.app.features.transfer.MultiDeviceChatSyncManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

internal object NotificationInboxSync {
    private val started = AtomicBoolean()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun ensureStarted(context: Context) {
        if (!started.compareAndSet(false, true)) return
        val app = context.applicationContext
        ContextCompat.registerReceiver(app, object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == Intent.ACTION_USER_PRESENT) {
                    FcmWakeSettings.scheduleRegistration(app)
                    enqueue(app)
                }
            }
        }, IntentFilter(Intent.ACTION_USER_PRESENT), ContextCompat.RECEIVER_NOT_EXPORTED)

        scope.launch {
            var previous = AnonGramEncryptedDb.scopeStateFlow.value.scope
            AnonGramEncryptedDb.scopeStateFlow.collect { event ->
                if (event.scope != previous || !event.unlocked) {
                    ChatMessageNotifications.hideActive(app, preserveGeneric = event.scope == previous)
                }
                if (event.scope != previous) LockedWakeNotification.clear(app)
                previous = event.scope
                if (event.unlocked) {
                    LockedWakeNotification.clear(app)
                    LockedPreview.capturePolicy(app)
                    if (FcmWakeSettings.enabled(app)) FcmWakeSettings.scheduleRegistration(app)
                    DbGroupRepository.syncFromServer(app)
                    ChatMessageNotifications.refresh(app)
                    enqueue(app, replacePending = true)
                }
            }
        }
        scope.launch {
            ChatsDbDao.chatUpdatesFlow.collect { chatId ->
                if (AnonGramEncryptedDb.isUnlocked()) {
                    ChatMessageNotifications.discardIfRead(app, chatId)
                    ChatMessageNotifications.refreshChat(app, chatId)
                    LockedPreview.capturePolicy(app)
                }
            }
        }
        scope.launch {
            ChatsDbDao.chatDeletedFlow.collect { chatId ->
                if (AnonGramEncryptedDb.isUnlocked()) {
                    ChatMessageNotifications.discardIfRead(app, chatId)
                    LockedPreview.capturePolicy(app)
                }
            }
        }
        scope.launch {
            var previous = emptyMap<String, com.anongram.app.features.chats.group.domain.GroupDetailsUi>()
            DbGroupRepository.groupsFlow.collect { groups ->
                (previous.keys + groups.keys).forEach { chatId ->
                    val before = previous[chatId]
                    val after = groups[chatId]
                    if (before?.title != after?.title ||
                        before?.avatarSpecFromServer != after?.avatarSpecFromServer ||
                        before?.protectContent != after?.protectContent ||
                        before?.viewerBanned != after?.viewerBanned ||
                        before?.permissions != after?.permissions || before?.members != after?.members
                    ) {
                        ChatMessageNotifications.refreshChat(app, chatId)
                    }
                }
                LockedPreview.capturePolicy(app)
                previous = groups
            }
        }
        scope.launch {
            ChatNotificationSettings.changes.drop(1).collect {
                LockedPreview.capturePolicy(app)
                if (!ChatNotificationSettings.isEnabled(app) ||
                    ChatNotificationSettings.get(app).delivery == com.anongram.app.features.settings.notifications.data.NotificationDelivery.OFF
                ) LockedWakeNotification.clear(app)
                ChatMessageNotifications.refresh(app)
            }
        }
    }

    fun enqueue(context: Context, replacePending: Boolean = false, wakeSignal: Boolean = false, socketHint: Boolean = false) {
        val app = context.applicationContext
        val vault = KeystoreVault(app)
        if (!vault.hasSession()) return
        val account = AnonGramEncryptedDb.normalizeScope(vault.loadIdentity()?.publicId)
        if (account == "default") return
        val request = OneTimeWorkRequestBuilder<NotificationInboxWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInputData(workDataOf("account" to account, "fcm_wake" to wakeSignal, "socket_hint" to socketHint))
            .apply {
                if ((wakeSignal || socketHint) && android.os.Build.VERSION.SDK_INT >= 31) setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            }
            .build()
        val workName = when {
            wakeSignal -> "anongram-fcm-inbox-$account"
            socketHint -> "anongram-socket-inbox-$account"
            else -> "anongram-notification-inbox-$account"
        }
        runCatching {
            WorkManager.getInstance(app).enqueueUniqueWork(
                workName,
                when {
                    wakeSignal -> ExistingWorkPolicy.APPEND_OR_REPLACE
                    replacePending -> ExistingWorkPolicy.REPLACE
                    else -> ExistingWorkPolicy.KEEP
                },
                request
            )
        }
    }
}

class NotificationInboxWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val expected = inputData.getString("account") ?: return Result.success()
        val app = applicationContext
        if (AnonGramEncryptedDb.normalizeScope(KeystoreVault(app).loadIdentity()?.publicId) != expected) {
            return Result.success()
        }
        val wakeSignal = inputData.getBoolean("fcm_wake", false)
        if (wakeSignal && !FcmWakeSettings.acceptsWake(app)) return Result.success()
        com.anongram.app.features.settings.dev.data.DevModeStore.ensureInitialized(app)
        AnonGramEncryptedDb.initializeNotificationScope(app, expected)
        if (AnonGramEncryptedDb.activeAccountScope != expected) return Result.success()
        if (!AnonGramEncryptedDb.isUnlocked()) {
            // A cold process may open an account that has no app passcode.
            // PIN and biometric accounts resume when their DB scope emits unlock.
            runCatching { AnonGramEncryptedDb.ensureOpenWithoutPasscode(app) }
        }
        if (AnonGramEncryptedDb.activeAccountScope == expected && AnonGramEncryptedDb.isUnlocked()) {
            LockedWakeNotification.clear(app)
            DbGroupRepository.init(app)
            if (wakeSignal) {
                if (!MultiDeviceChatSyncManager.pullNotificationInbox(app) && runAttemptCount < 3) {
                    return Result.retry()
                }
            } else {
                MultiDeviceChatSyncManager.backgroundTick(app)
            }
        } else if (wakeSignal || inputData.getBoolean("socket_hint", false)) {
            if (!LockedPreview.showPending(app, expected) && runAttemptCount < 3) return Result.retry()
        }
        return Result.success()
    }
}
