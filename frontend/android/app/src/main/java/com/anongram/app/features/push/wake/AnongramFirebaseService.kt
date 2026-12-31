package com.anongram.app.features.push.wake

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import com.anongram.app.features.chats.group.data.GroupRemoteApi
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

class AnongramFirebaseService : FirebaseMessagingService() {
    override fun onNewToken(token: String) {
        FcmWakeSettings.scheduleRegistration(applicationContext)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        if (message.data["event"] == "inbox" && FcmWakeSettings.acceptsWake(applicationContext)) {
            NotificationInboxSync.enqueue(applicationContext, wakeSignal = true)
        }
    }

    override fun onDeletedMessages() {
        if (FcmWakeSettings.acceptsWake(applicationContext)) {
            NotificationInboxSync.enqueue(applicationContext)
        }
    }
}

internal object FcmWakeSettings {
    private fun prefs(context: Context) = context.getSharedPreferences(
        AnonGramEncryptedDb.scopedPrefsName(
            "anongram_fcm",
            AnonGramEncryptedDb.normalizeScope(KeystoreVault(context).loadIdentity()?.publicId)
        ),
        Context.MODE_PRIVATE
    )

    fun available(context: Context): Boolean = FirebaseApp.getApps(context).isNotEmpty()

    fun enabled(context: Context): Boolean = prefs(context).getBoolean("enabled", false)
    fun lockedAlert(context: Context): Boolean = prefs(context).getBoolean("locked_alert", true)
    fun lockedPreview(context: Context): Boolean =
        enabled(context) && prefs(context).getBoolean("locked_preview", false)

    fun setLockedPreview(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean("locked_preview", enabled).apply()
        if (enabled) LockedPreview.capturePolicy(context) else {
            LockedPreview.clear(context)
            LockedWakeNotification.clear(context)
        }
        scheduleRegistration(context)
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean("enabled", enabled).apply()
        if (!enabled) {
            LockedPreview.clear(context)
            LockedWakeNotification.clear(context)
        } else {
            LockedPreview.capturePolicy(context)
        }
        scheduleRegistration(context)
    }

    fun setLockedAlert(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean("locked_alert", enabled).apply()
        if (!enabled) LockedWakeNotification.clear(context)
    }

    private fun registration(context: Context) =
        context.getSharedPreferences("anongram_fcm_registration", Context.MODE_PRIVATE)

    fun acceptsWake(context: Context): Boolean {
        val account = KeystoreVault(context).loadIdentity()?.publicId ?: return false
        return enabled(context) && registration(context).getString("account", null) == account
    }

    fun recordRegistration(context: Context, account: String?) {
        registration(context).edit().putString("account", account).apply()
    }

    fun onLogout(context: Context) {
        val wasRegistered = acceptsWake(context)
        recordRegistration(context, null)
        LockedPreview.clear(context)
        LockedWakeNotification.clear(context)
        if (available(context)) {
            WorkManager.getInstance(context).cancelUniqueWork("anongram-fcm-registration")
            if (wasRegistered) FirebaseMessaging.getInstance().deleteToken()
        }
    }

    fun scheduleRegistration(context: Context) {
        if (!KeystoreVault(context).hasSession() || !available(context)) return
        val request = OneTimeWorkRequestBuilder<FcmRegistrationWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            "anongram-fcm-registration", ExistingWorkPolicy.REPLACE, request
        )
    }
}

class FcmRegistrationWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val context = applicationContext
        val vault = KeystoreVault(context)
        val account = vault.loadIdentity()?.publicId ?: return Result.success()
        if (!FcmWakeSettings.available(context)) return Result.success()
        val enabled = FcmWakeSettings.enabled(context)
        val token = if (enabled) {
            suspendCancellableCoroutine<String?> { continuation ->
                FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
                    if (continuation.isActive) continuation.resume(if (task.isSuccessful) task.result else null)
                }
            } ?: return if (runAttemptCount < 3) Result.retry() else Result.failure()
        } else null
        if (vault.loadIdentity()?.publicId != account || enabled != FcmWakeSettings.enabled(context)) {
            return Result.success()
        }
        val previewEnabled = token != null && FcmWakeSettings.lockedPreview(context)
        val certificate = if (previewEnabled) LockedPreview.certificate(context, account, vault.loadDeviceIdHex().lowercase())
            ?: return if (runAttemptCount < 3) Result.retry() else Result.failure()
        else ""
        if (vault.loadIdentity()?.publicId != account || previewEnabled != FcmWakeSettings.lockedPreview(context)) {
            return Result.success()
        }
        if (GroupRemoteApi.registerWakeToken(context, token, certificate).isFailure) {
            return if (runAttemptCount < 3) Result.retry() else Result.failure()
        }
        if (vault.loadIdentity()?.publicId == account && enabled == FcmWakeSettings.enabled(context)) {
            FcmWakeSettings.recordRegistration(context, account.takeIf { enabled })
        }
        return Result.success()
    }
}
