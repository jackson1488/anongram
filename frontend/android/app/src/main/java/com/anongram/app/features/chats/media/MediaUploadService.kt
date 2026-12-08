package com.anongram.app.features.chats.media

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.anongram.app.MainActivity
import com.anongram.app.R
import com.anongram.app.core.i18n.AppLanguage
import com.anongram.app.core.i18n.LanguageSettingsStore
import com.anongram.app.features.push.i18n.PushI18n
import com.anongram.app.features.settings.data_storage.data.StorageUsageManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Краткоживущий Foreground Service (`dataSync`), удерживающий процесс активным
 * на время длительного сжатия, шифрования и выгрузки видео/файлов в фоне —
 * даже если пользователь вышел из чата, перешёл в другой раздел или свернул приложение.
 * Автоматически завершается, когда очередь активных отправок пуста или отменена.
 */
class MediaUploadService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observerJob: Job? = null
    private var lastNotifyAtMs = 0L
    private var lastNotifiedPct = -1
    private var lastNotifiedPhase: UploadPhase? = null
    private var lastNotifiedIndet = true

    override fun onCreate() {
        super.onCreate()
        serviceRunning = true
        createChannel()
        val snap = MediaUploadTracker.summaryFlow.value
        val notif = buildNotification(snap)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    notif,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            } else {
                startForeground(NOTIFICATION_ID, notif)
            }
        }
        startObserver()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL_ALL -> {
                MediaUploadTracker.cancelAllActive()
                stopSelfCleanly()
                return START_NOT_STICKY
            }
        }
        if (!MediaUploadTracker.hasActiveTasks()) {
            stopSelfCleanly()
            return START_NOT_STICKY
        }
        startObserver()
        return START_NOT_STICKY
    }

    private fun startObserver() {
        if (observerJob?.isActive == true) return
        observerJob = serviceScope.launch {
            MediaUploadTracker.summaryFlow.collectLatest { snap ->
                if (snap.activeCount <= 0 && !MediaUploadTracker.hasActiveTasks()) {
                    stopSelfCleanly()
                    return@collectLatest
                }
                val now = System.currentTimeMillis()
                val pctChanged = kotlin.math.abs(snap.progressPercent - lastNotifiedPct) >= 1
                val phaseChanged = snap.primaryPhase != lastNotifiedPhase || snap.indeterminate != lastNotifiedIndet
                if (now - lastNotifyAtMs >= 260L || pctChanged || phaseChanged || snap.progressPercent >= 100) {
                    lastNotifyAtMs = now
                    lastNotifiedPct = snap.progressPercent
                    lastNotifiedPhase = snap.primaryPhase
                    lastNotifiedIndet = snap.indeterminate
                    val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                    nm?.notify(NOTIFICATION_ID, buildNotification(snap))
                }
            }
        }
    }

    private fun stopSelfCleanly() {
        serviceRunning = false
        observerJob?.cancel()
        observerJob = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        nm?.cancel(NOTIFICATION_ID)
        stopSelf()
    }

    override fun onDestroy() {
        serviceRunning = false
        observerJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val s = PushI18n.snapshot()
            val nm = getSystemService(NotificationManager::class.java) ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                s.mediaUploadChannelName,
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
            }
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(snap: MediaUploadSummarySnapshot): Notification {
        val s = PushI18n.snapshot()
        val isRu = LanguageSettingsStore.language.value == AppLanguage.RU
        val title = if (snap.activeCount > 1) {
            "${s.mediaUploadTitle} (${snap.activeCount})"
        } else {
            s.mediaUploadTitle
        }
        val baseStatus = when (snap.primaryPhase) {
            UploadPhase.COMPRESSING -> s.mediaUploadCompressing
            UploadPhase.ENCRYPTING -> s.mediaUploadEncrypting
            UploadPhase.UPLOADING -> s.mediaUploadUploading
            UploadPhase.WAITING_NETWORK -> s.mediaUploadWaitingNetwork
        }
        val body = when {
            snap.totalBytes > 0L -> {
                val doneStr = StorageUsageManager.formatSize(snap.processedBytes, isRu)
                val totStr = StorageUsageManager.formatSize(snap.totalBytes, isRu)
                "$baseStatus ${snap.progressPercent}% ($doneStr / $totStr)"
            }
            !snap.indeterminate -> "$baseStatus ${snap.progressPercent}%"
            else -> baseStatus
        }

        val openPending = PendingIntent.getActivity(
            this,
            10,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val cancelPending = PendingIntent.getService(
            this,
            11,
            Intent(this, MediaUploadService::class.java).apply { action = ACTION_CANCEL_ALL },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notif_cloud)
            .setContentTitle(title)
            .setContentText(body)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setProgress(100, snap.progressPercent.coerceIn(0, 100), snap.indeterminate)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openPending)
            .addAction(0, s.mediaUploadCancelAction, cancelPending)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "anongram_media_upload_v1"
        private const val NOTIFICATION_ID = 4207
        private const val ACTION_CANCEL_ALL = "com.anongram.app.ACTION_CANCEL_MEDIA_UPLOAD"

        @Volatile
        private var lastServiceStartMs = 0L

        @Volatile
        private var serviceRunning = false

        fun startOrSync(context: Context) {
            if (!MediaUploadTracker.hasActiveTasks()) return
            if (serviceRunning) return
            val now = System.currentTimeMillis()
            if (now - lastServiceStartMs < 750L) return
            lastServiceStartMs = now
            val appCtx = context.applicationContext
            runCatching {
                val intent = Intent(appCtx, MediaUploadService::class.java)
                ContextCompat.startForegroundService(appCtx, intent)
            }
        }
    }
}
