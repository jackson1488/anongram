package com.anongram.app.features.push.wake

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.ExistingPeriodicWorkPolicy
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
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

class AnongramFirebaseService : FirebaseMessagingService() {
    override fun onNewToken(token: String) {
        FcmWakeSettings.scheduleRegistration(applicationContext)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        if (!FcmWakeSettings.acceptsWake(applicationContext)) return
        when (message.data["event"]) {
            "inbox" -> {
                com.anongram.app.features.settings.dev.data.DevModeStore.ensureInitialized(applicationContext)
                PushTiming.mark("on_message_received")
                NotificationInboxSync.wakeFromFcm(applicationContext, message.data["preview"])
            }
            "dev_fcm_test" -> com.anongram.app.features.push.testing.NotificationTestRunner
                .onTransportTestReceived(applicationContext, false)
        }
    }

    override fun onDeletedMessages() {
        if (FcmWakeSettings.acceptsWake(applicationContext)) {
            NotificationInboxSync.wakeFromFcm(applicationContext)
        }
    }
}

internal enum class FcmRegistrationState { UNAVAILABLE, PENDING, GOOGLE_RETRY, RELAY_RETRY, REGISTERED }

internal object FcmWakeSettings {
    private const val REGISTRATION = "anongram-fcm-registration"
    private const val REFRESH = "anongram-fcm-refresh"
    private fun prefs(context: Context) = context.getSharedPreferences(
        AnonGramEncryptedDb.scopedPrefsName(
            "anongram_fcm",
            AnonGramEncryptedDb.normalizeScope(KeystoreVault(context).loadIdentity()?.publicId)
        ),
        Context.MODE_PRIVATE
    )

    fun available(context: Context): Boolean = FirebaseApp.getApps(context).isNotEmpty()

    fun enabled(context: Context): Boolean = available(context)
    fun lockedAlert(context: Context): Boolean = prefs(context).getBoolean("locked_alert", true)
    fun lockedPreview(context: Context): Boolean =
        prefs(context).getBoolean("locked_preview", true)

    fun setLockedPreview(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean("locked_preview", enabled).apply()
        if (!enabled) {
            LockedPreview.clear(context)
            LockedWakeNotification.clear(context)
        }
        LockedPreview.capturePolicy(context)
        scheduleRegistration(context, replace = true)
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

    fun state(context: Context): FcmRegistrationState {
        if (!available(context)) return FcmRegistrationState.UNAVAILABLE
        return FcmRegistrationState.entries.firstOrNull { it.name == prefs(context).getString("registration_state", null) }
            ?: FcmRegistrationState.PENDING
    }

    fun recordState(context: Context, state: FcmRegistrationState) {
        prefs(context).edit().putString("registration_state", state.name).apply()
    }

    fun onLogout(context: Context) {
        val wasRegistered = acceptsWake(context)
        recordRegistration(context, null)
        LockedPreview.clear(context)
        LockedWakeNotification.clear(context)
        if (available(context)) {
            val work = WorkManager.getInstance(context)
            work.cancelUniqueWork(REGISTRATION)
            work.cancelUniqueWork(REFRESH)
            FirebaseMessaging.getInstance().isAutoInitEnabled = false
            recordState(context, FcmRegistrationState.PENDING)
            if (wasRegistered) FirebaseMessaging.getInstance().deleteToken()
        }
    }

    fun scheduleRegistration(context: Context, replace: Boolean = false) {
        if (!KeystoreVault(context).hasSession() || !available(context)) return
        val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        val work = WorkManager.getInstance(context)
        work.enqueueUniquePeriodicWork(
            REFRESH, ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<FcmRegistrationWorker>(6, TimeUnit.HOURS)
                .setInitialDelay(6, TimeUnit.HOURS).setConstraints(constraints).build()
        )
        work.enqueueUniqueWork(
            REGISTRATION, if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<FcmRegistrationWorker>().setConstraints(constraints).build()
        )
    }

}

class FcmRegistrationWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val context = applicationContext
        val vault = KeystoreVault(context)
        val account = vault.loadIdentity()?.publicId ?: return Result.success()
        if (!FcmWakeSettings.available(context)) return Result.success()
        val messaging = FirebaseMessaging.getInstance()
        messaging.isAutoInitEnabled = true
        val token = withTimeoutOrNull(20_000) {
            suspendCancellableCoroutine<String?> { continuation ->
                messaging.token.addOnCompleteListener { task ->
                    if (continuation.isActive) continuation.resume(if (task.isSuccessful) task.result else null)
                }
            }
        }
        if (vault.loadIdentity()?.publicId != account) return Result.success()
        if (token.isNullOrBlank()) {
            FcmWakeSettings.recordState(context, FcmRegistrationState.GOOGLE_RETRY)
            return Result.retry()
        }
        val previewEnabled = FcmWakeSettings.lockedPreview(context)
        val certificate = if (previewEnabled) {
            LockedPreview.certificate(context, account, vault.loadDeviceIdHex().lowercase()).orEmpty()
        } else ""
        if (vault.loadIdentity()?.publicId != account || previewEnabled != FcmWakeSettings.lockedPreview(context)) {
            return Result.success()
        }
        val suppression = LockedPreview.suppression(context, account)
        val registered = if (certificate.isNotEmpty()) {
            GroupRemoteApi.registerWakeToken(context, token, certificate, suppression, fastPreview = true)
                .recoverCatching {
                    GroupRemoteApi.registerWakeToken(context, token, certificate, suppression).getOrThrow()
                }
        } else GroupRemoteApi.registerWakeToken(context, token, suppression = suppression)
        if (registered.isFailure) {
            if (vault.loadIdentity()?.publicId == account) {
                FcmWakeSettings.recordState(context, FcmRegistrationState.RELAY_RETRY)
            }
            return Result.retry()
        }
        if (vault.loadIdentity()?.publicId == account) {
            FcmWakeSettings.recordRegistration(context, account)
            FcmWakeSettings.recordState(context, FcmRegistrationState.REGISTERED)
        }
        return Result.success()
    }
}
