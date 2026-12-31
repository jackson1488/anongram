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
                if (intent.action == Intent.ACTION_USER_PRESENT) enqueue(app)
            }
        }, IntentFilter(Intent.ACTION_USER_PRESENT), ContextCompat.RECEIVER_NOT_EXPORTED)

        scope.launch {
            var previous = AnonGramEncryptedDb.scopeStateFlow.value.scope
            AnonGramEncryptedDb.scopeStateFlow.collect { event ->
                if (event.scope != previous || !event.unlocked) {
                    ChatMessageNotifications.hideActive(app, preserveGeneric = event.scope == previous)
                }
                previous = event.scope
                if (event.unlocked) {
                    DbGroupRepository.syncFromServer(app)
                    ChatMessageNotifications.refresh(app)
                    enqueue(app, replacePending = true)
                }
            }
        }
        scope.launch {
            ChatsDbDao.chatUpdatesFlow.collect { chatId ->
                if (AnonGramEncryptedDb.isUnlocked()) ChatMessageNotifications.discardIfRead(app, chatId)
            }
        }
        scope.launch {
            ChatsDbDao.chatDeletedFlow.collect { chatId ->
                if (AnonGramEncryptedDb.isUnlocked()) ChatMessageNotifications.discardIfRead(app, chatId)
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
                previous = groups
            }
        }
        scope.launch {
            ChatNotificationSettings.changes.drop(1).collect {
                ChatMessageNotifications.refresh(app)
            }
        }
    }

    fun enqueue(context: Context, replacePending: Boolean = false) {
        val app = context.applicationContext
        val vault = KeystoreVault(app)
        if (!vault.hasSession()) return
        val account = AnonGramEncryptedDb.normalizeScope(vault.loadIdentity()?.publicId)
        if (account == "default") return
        val request = OneTimeWorkRequestBuilder<NotificationInboxWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInputData(workDataOf("account" to account))
            .build()
        runCatching {
            WorkManager.getInstance(app).enqueueUniqueWork(
                "anongram-notification-inbox-$account",
                if (replacePending) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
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
        AnonGramEncryptedDb.initializeNotificationScope(app, expected)
        if (AnonGramEncryptedDb.activeAccountScope != expected) return Result.success()
        if (!AnonGramEncryptedDb.isUnlocked()) {
            // A cold process may open an account that has no app passcode.
            // PIN and biometric accounts resume when their DB scope emits unlock.
            runCatching { AnonGramEncryptedDb.ensureOpenWithoutPasscode(app) }
        }
        if (AnonGramEncryptedDb.activeAccountScope == expected && AnonGramEncryptedDb.isUnlocked()) {
            com.anongram.app.features.settings.dev.data.DevModeStore.ensureInitialized(app)
            com.anongram.app.features.chats.group.data.DbGroupRepository.init(app)
            MultiDeviceChatSyncManager.backgroundTick(app)
        }
        return Result.success()
    }
}
