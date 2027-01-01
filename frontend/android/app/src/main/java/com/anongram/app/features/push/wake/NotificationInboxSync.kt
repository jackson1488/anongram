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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import androidx.work.BackoffPolicy
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal object NotificationInboxSync {
    private val started = AtomicBoolean()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val fcmRequests = Channel<WakeRequest>(Channel.CONFLATED)
    private val wakeMutex = Mutex()
    private val previewMutex = Mutex()
    private var completedWake = 0L
    private var completedAccount = ""
    private val directStarted = AtomicBoolean()

    private data class WakeRequest(val app: Context, val account: String, val received: Long)

    fun wakeFromFcm(context: Context, preview: String? = null) {
        val app = context.applicationContext
        val account = AnonGramEncryptedDb.normalizeScope(KeystoreVault(app).loadIdentity()?.publicId)
        if (account == "default") return
        val request = WakeRequest(app, account, android.os.SystemClock.elapsedRealtimeNanos())
        if (directStarted.compareAndSet(false, true)) {
            scope.launch {
                for (wake in fcmRequests) {
                    if (!consumeSafely(wake)) {
                        delay(2_000)
                        consumeSafely(wake)
                    }
                }
            }
        }
        if (preview != null) scope.launch {
            previewMutex.withLock {
                AnonGramEncryptedDb.initializeNotificationScope(app, account)
                runCatching { LockedPreview.showFast(app, account, preview) }
            }
        }
        fcmRequests.trySend(request)
        enqueue(app, wakeSignal = true, wakeTime = request.received)
    }

    private suspend fun consumeSafely(request: WakeRequest): Boolean = try {
        consumeWake(request.app, request.account, request.received)
    } catch (canceled: CancellationException) {
        throw canceled
    } catch (_: Exception) {
        false
    }

    internal suspend fun consumeWake(app: Context, account: String, received: Long): Boolean = wakeMutex.withLock {
        if (received > 0 && completedAccount == account && received <= completedWake) return@withLock true
        if (AnonGramEncryptedDb.normalizeScope(KeystoreVault(app).loadIdentity()?.publicId) != account) return@withLock true
        com.anongram.app.features.settings.dev.data.DevModeStore.ensureInitialized(app)
        PushTiming.mark("pull_started")
        AnonGramEncryptedDb.initializeNotificationScope(app, account)
        if (AnonGramEncryptedDb.activeAccountScope != account) return@withLock true
        if (!AnonGramEncryptedDb.isUnlocked()) {
            runCatching { AnonGramEncryptedDb.ensureOpenWithoutPasscode(app) }
        }
        com.anongram.app.features.chats.user_profile.data.BlockedUsersStore.ensureInitialized(app)
        val success = if (AnonGramEncryptedDb.isUnlocked()) {
            LockedWakeNotification.clear(app)
            MultiDeviceChatSyncManager.pullNotificationInbox(app)
        } else LockedPreview.showPending(app, account)
        PushTiming.mark("pull_finished")
        if (success && received > 0) {
            completedAccount = account
            completedWake = received
        }
        success
    }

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

    fun enqueue(
        context: Context, replacePending: Boolean = false, wakeSignal: Boolean = false,
        socketHint: Boolean = false, wakeTime: Long = 0L
    ) {
        val app = context.applicationContext
        val vault = KeystoreVault(app)
        if (!vault.hasSession()) return
        val account = AnonGramEncryptedDb.normalizeScope(vault.loadIdentity()?.publicId)
        if (account == "default") return
        val request = OneTimeWorkRequestBuilder<NotificationInboxWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInputData(workDataOf("account" to account, "fcm_wake" to wakeSignal, "socket_hint" to socketHint, "wake_time" to wakeTime))
            .apply {
                if (wakeSignal) {
                    setInitialDelay(2, TimeUnit.SECONDS)
                    setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.SECONDS)
                } else if (socketHint && android.os.Build.VERSION.SDK_INT >= 31) {
                    setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                }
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
        if (wakeSignal || inputData.getBoolean("socket_hint", false)) {
            com.anongram.app.features.settings.dev.data.DevModeStore.ensureInitialized(app)
            PushTiming.mark("worker_started")
            return if (NotificationInboxSync.consumeWake(app, expected, inputData.getLong("wake_time", 0L)) ||
                runAttemptCount >= 3) Result.success() else Result.retry()
        }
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
            MultiDeviceChatSyncManager.backgroundTick(app)
        }
        return Result.success()
    }
}
