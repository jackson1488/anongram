package com.anongram.app.features.push.service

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
import androidx.core.content.ContextCompat
import com.anongram.app.MainActivity
import com.anongram.app.R
import com.anongram.app.core.i18n.LanguageSettingsStore
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import com.anongram.app.features.push.i18n.PushI18n
import com.anongram.app.features.settings.dev.data.DevModeStore
import com.anongram.app.features.transfer.MultiDeviceChatSyncManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Foreground-сервис постоянной фоновой синхронизации чатов и E2EE-канала.
 * Живёт в модуле `features/push` как транспортная основа для фоновой доставки и пушей.
 */
class AnonChatSyncService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var statusObserverJob: Job? = null
    private var backgroundLoopJob: Job? = null
    private var activeNotificationId: Int = NOTIFICATION_ID

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            com.anongram.app.features.push.data.PushSettingsStore
                .setForegroundServiceEnabled(applicationContext, false)
            stopSelfCleanly()
            return START_NOT_STICKY
        }

        if (!com.anongram.app.features.push.data.PushSettingsStore.isForegroundServiceEnabled(applicationContext)) {
            stopSelfCleanly()
            return START_NOT_STICKY
        }

        val vault = KeystoreVault(applicationContext)
        if (!vault.hasSession()) {
            stopSelfCleanly()
            return START_NOT_STICKY
        }

        if (!promoteToForeground()) {
            stopSelfCleanly()
            return START_NOT_STICKY
        }
        ensureSyncAndLoops()
        return START_STICKY
    }

    private fun promoteToForeground(
        wsReady: Boolean = MultiDeviceChatSyncManager.isWsReady(),
        netOnline: Boolean = MultiDeviceChatSyncManager.deviceNetworkOnlineFlow.value
    ): Boolean {
        val pushCfg = com.anongram.app.features.push.data.PushSettingsStore.getSnapshot(this)
        val targetId = if (pushCfg.hideStatusBarIcon) NOTIFICATION_ID_MIN else NOTIFICATION_ID
        val prevId = activeNotificationId
        val notification = buildNotification(wsReady = wsReady, netOnline = netOnline)
        val ok = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    targetId,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            } else {
                startForeground(targetId, notification)
            }
            true
        }.getOrDefault(false)
        if (ok) {
            activeNotificationId = targetId
            if (prevId != targetId) {
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                nm?.cancel(prevId)
            }
        }
        return ok
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        stopSelfCleanly()
    }

    private fun ensureSyncAndLoops() {
        com.anongram.app.features.push.wake.NotificationInboxSync.ensureStarted(applicationContext)
        MultiDeviceChatSyncManager.ensureStarted(applicationContext) {
            stopSelfCleanly()
        }

        if (statusObserverJob == null) {
            statusObserverJob = serviceScope.launch {
                combine(
                    MultiDeviceChatSyncManager.wsReadyFlow,
                    MultiDeviceChatSyncManager.deviceNetworkOnlineFlow,
                    LanguageSettingsStore.language,
                    com.anongram.app.features.push.data.PushSettingsStore.state
                ) { wsReady, netOnline, _, _ ->
                    wsReady to netOnline
                }.collect { (wsReady, netOnline) ->
                    if (!com.anongram.app.features.push.data.PushSettingsStore.isForegroundServiceEnabled(applicationContext)) {
                        stopSelfCleanly()
                        return@collect
                    }
                    val pushCfg = com.anongram.app.features.push.data.PushSettingsStore.getSnapshot(this@AnonChatSyncService)
                    val targetId = if (pushCfg.hideStatusBarIcon) NOTIFICATION_ID_MIN else NOTIFICATION_ID
                    if (targetId != activeNotificationId) {
                        // Переключаем ID и канал через startForeground + cancel старого ID,
                        // чтобы Android и Xiaomi HyperOS/MIUI мгновенно скрыли/показали значок в статус-баре.
                        promoteToForeground(wsReady, netOnline)
                    } else {
                        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                        nm?.notify(activeNotificationId, buildNotification(wsReady, netOnline))
                    }
                }
            }
        }

        if (backgroundLoopJob == null) {
            backgroundLoopJob = serviceScope.launch(Dispatchers.IO) {
                var tick = 0
                while (isRunning) {
                    delay(10_000L)
                    tick++
                    if (!KeystoreVault(applicationContext).hasSession()) {
                        stopSelfCleanly()
                        break
                    }
                    if (!DevModeStore.isNetworkEnabled()) continue
                    val wsReady = MultiDeviceChatSyncManager.isWsReady()
                    if (!wsReady || tick % 3 == 0) {
                        MultiDeviceChatSyncManager.backgroundTick(applicationContext)
                    }
                }
            }
        }
    }

    private fun stopSelfCleanly() {
        isRunning = false
        statusObserverJob?.cancel()
        statusObserverJob = null
        backgroundLoopJob?.cancel()
        backgroundLoopJob = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        nm?.cancel(NOTIFICATION_ID)
        nm?.cancel(NOTIFICATION_ID_MIN)
        stopSelf()
    }

    override fun onDestroy() {
        isRunning = false
        statusObserverJob?.cancel()
        backgroundLoopJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val s = PushI18n.snapshot()
            val nm = getSystemService(NotificationManager::class.java) ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                s.foregroundServiceChannelName,
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
            }
            val silentChannel = NotificationChannel(
                CHANNEL_ID_MIN,
                s.foregroundServiceSilentChannelName,
                NotificationManager.IMPORTANCE_MIN
            ).apply {
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
                lockscreenVisibility = Notification.VISIBILITY_SECRET
            }
            nm.createNotificationChannel(channel)
            nm.createNotificationChannel(silentChannel)
        }
    }

    private fun buildNotification(wsReady: Boolean, netOnline: Boolean): Notification {
        val s = PushI18n.snapshot()
        val pushCfg = com.anongram.app.features.push.data.PushSettingsStore.getSnapshot(this)
        val statusText = when {
            !netOnline || !DevModeStore.isNetworkEnabled() -> s.foregroundServiceOffline
            wsReady -> s.foregroundServiceConnected
            else -> s.foregroundServiceSyncing
        }
        val effectiveTitle = pushCfg.customTitle.trim().ifBlank { s.foregroundServiceTitle }
        val effectiveBody = pushCfg.customText.trim().ifBlank { statusText }

        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, AnonChatSyncService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val smallIconRes = when (pushCfg.smallIconPreset) {
            com.anongram.app.features.push.data.NotifSmallIconPreset.LOCK -> R.drawable.ic_notif_lock
            com.anongram.app.features.push.data.NotifSmallIconPreset.SHIELD -> R.drawable.ic_notif_shield
            com.anongram.app.features.push.data.NotifSmallIconPreset.CLOUD -> R.drawable.ic_notif_cloud
            com.anongram.app.features.push.data.NotifSmallIconPreset.SETTINGS -> R.drawable.ic_notif_settings
            com.anongram.app.features.push.data.NotifSmallIconPreset.WEATHER -> R.drawable.ic_notif_weather
            com.anongram.app.features.push.data.NotifSmallIconPreset.NOTE -> R.drawable.ic_notif_note
            com.anongram.app.features.push.data.NotifSmallIconPreset.DEFAULT -> R.mipmap.ic_launcher
        }
        val resolvedAccentInt = if (pushCfg.accentColorArgb != 0L) {
            pushCfg.accentColorArgb.toInt()
        } else {
            0xFF7C3AED.toInt()
        }
        val largeBitmap = com.anongram.app.features.push.data.PushSettingsStore.loadLargeIconBitmap(this)
        val leftBadgeBitmap = largeBitmap ?: renderDisguiseBadgeBitmap(
            iconRes = smallIconRes,
            isDefaultAppIcon = pushCfg.smallIconPreset == com.anongram.app.features.push.data.NotifSmallIconPreset.DEFAULT,
            accentColor = resolvedAccentInt
        )

        val remoteViews = android.widget.RemoteViews(packageName, R.layout.notification_background_sync).apply {
            setImageViewBitmap(R.id.notif_left_icon, leftBadgeBitmap)
            setTextViewText(R.id.notif_title, effectiveTitle)
            setTextViewText(R.id.notif_body, effectiveBody)
            if (pushCfg.showStopAction) {
                setViewVisibility(R.id.notif_stop_btn, android.view.View.VISIBLE)
                setTextViewText(R.id.notif_stop_btn, s.foregroundServiceStopAction)
                setTextColor(R.id.notif_stop_btn, resolvedAccentInt)
                setOnClickPendingIntent(R.id.notif_stop_btn, stopPending)
            } else {
                setViewVisibility(R.id.notif_stop_btn, android.view.View.GONE)
            }
        }

        val targetChannelId = if (pushCfg.hideStatusBarIcon) CHANNEL_ID_MIN else CHANNEL_ID
        val effectiveSmallIcon = if (pushCfg.hideStatusBarIcon) {
            R.drawable.ic_notif_transparent
        } else {
            smallIconRes
        }
        val builder = NotificationCompat.Builder(this, targetChannelId)
            .setSmallIcon(effectiveSmallIcon)
            .setContentTitle(effectiveTitle)
            .setContentText(effectiveBody)
            .setContentIntent(openPending)
            .setCustomContentView(remoteViews)
            .setCustomBigContentView(remoteViews)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(
                if (pushCfg.hideStatusBarIcon) NotificationCompat.FOREGROUND_SERVICE_DEFERRED
                else NotificationCompat.FOREGROUND_SERVICE_DEFAULT
            )
            .setPriority(if (pushCfg.hideStatusBarIcon) NotificationCompat.PRIORITY_MIN else NotificationCompat.PRIORITY_LOW)
            .setVisibility(if (pushCfg.hideStatusBarIcon) NotificationCompat.VISIBILITY_SECRET else NotificationCompat.VISIBILITY_PRIVATE)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setColor(resolvedAccentInt)

        return builder.build()
    }

    private fun renderDisguiseBadgeBitmap(
        iconRes: Int,
        isDefaultAppIcon: Boolean,
        accentColor: Int
    ): android.graphics.Bitmap {
        val sizePx = 128
        val out = android.graphics.Bitmap.createBitmap(sizePx, sizePx, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(out)
        val drawable = ContextCompat.getDrawable(this, iconRes)
        if (isDefaultAppIcon && drawable != null) {
            val path = android.graphics.Path().apply {
                addCircle(sizePx / 2f, sizePx / 2f, sizePx / 2f, android.graphics.Path.Direction.CW)
            }
            canvas.save()
            canvas.clipPath(path)
            drawable.setBounds(0, 0, sizePx, sizePx)
            drawable.draw(canvas)
            canvas.restore()
            return out
        }
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = accentColor
        }
        canvas.drawCircle(sizePx / 2f, sizePx / 2f, sizePx / 2f, paint)
        if (drawable != null) {
            val inset = (sizePx * 0.24f).toInt()
            drawable.mutate().setTint(android.graphics.Color.WHITE)
            drawable.setBounds(inset, inset, sizePx - inset, sizePx - inset)
            drawable.draw(canvas)
        }
        return out
    }

    companion object {
        private const val CHANNEL_ID = "anongram_chat_sync"
        const val CHANNEL_ID_MIN = "anongram_chat_sync_min"
        private const val NOTIFICATION_ID = 4072
        private const val NOTIFICATION_ID_MIN = 4073
        private const val ACTION_START = "com.anongram.app.action.START_CHAT_SYNC"
        private const val ACTION_STOP = "com.anongram.app.action.STOP_CHAT_SYNC"

        @Volatile
        var isRunning: Boolean = false
            private set

        /**
         * Проверяет, действительно ли система скрыла значок канала [CHANNEL_ID_MIN] в статус-баре.
         * На Xiaomi HyperOS/MIUI и Android 12+ ОС часто принудительно повышает Foreground-канал с IMPORTANCE_MIN (1)
         * до IMPORTANCE_LOW (2); в таком случае полное скрытие достигается выключением только этого канала
         * (сам Foreground Service при этом продолжает работать 24/7, а пуши чатов идут по отдельному каналу).
         */
        fun isSilentChannelHiddenInSystem(context: Context): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return true
            val nm = context.applicationContext.getSystemService(NotificationManager::class.java) ?: return false
            val ch = nm.getNotificationChannel(CHANNEL_ID_MIN) ?: return false
            return ch.importance == NotificationManager.IMPORTANCE_NONE ||
                ch.importance == NotificationManager.IMPORTANCE_MIN
        }

        fun openSilentChannelSettings(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val nm = context.applicationContext.getSystemService(NotificationManager::class.java)
                if (nm?.getNotificationChannel(CHANNEL_ID_MIN) == null) {
                    val s = PushI18n.snapshot()
                    nm?.createNotificationChannel(
                        NotificationChannel(
                            CHANNEL_ID_MIN,
                            s.foregroundServiceSilentChannelName,
                            NotificationManager.IMPORTANCE_MIN
                        ).apply {
                            setShowBadge(false)
                            setSound(null, null)
                            enableVibration(false)
                            lockscreenVisibility = Notification.VISIBILITY_SECRET
                        }
                    )
                }
                val intent = Intent(android.provider.Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).apply {
                    putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName)
                    putExtra(android.provider.Settings.EXTRA_CHANNEL_ID, CHANNEL_ID_MIN)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                runCatching { context.startActivity(intent) }
            }
        }

        fun start(context: Context) {
            val appCtx = context.applicationContext
            if (!com.anongram.app.features.push.data.PushSettingsStore.isForegroundServiceEnabled(appCtx)) return
            if (!KeystoreVault(appCtx).hasSession()) return
            val intent = Intent(appCtx, AnonChatSyncService::class.java).apply {
                action = ACTION_START
            }
            runCatching {
                ContextCompat.startForegroundService(appCtx, intent)
            }
        }

        fun stop(context: Context) {
            val appCtx = context.applicationContext
            isRunning = false
            runCatching {
                appCtx.stopService(Intent(appCtx, AnonChatSyncService::class.java))
            }
        }
    }
}
