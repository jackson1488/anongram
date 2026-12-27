package com.anongram.app.features.player.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.core.app.NotificationCompat
import androidx.media.app.NotificationCompat.MediaStyle
import com.anongram.app.MainActivity
import com.anongram.app.R
import com.anongram.app.core.i18n.AppLanguage
import com.anongram.app.core.i18n.LanguageSettingsStore
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import com.anongram.app.features.chats.media.player.AudioMetadataHelper
import com.anongram.app.features.chats.media.player.ChatAudioController
import com.anongram.app.features.chats.media.player.ChatPlayerState
import com.anongram.app.features.chats.media.player.ChatTrack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Foreground Service для воспроизведения аудио и голосовых сообщений:
 * Нативное уведомление NotificationCompat.MediaStyle и синхронизация MediaSessionCompat в реальном времени.
 */
class AudioPlayerService : Service() {

    private var mediaSession: MediaSessionCompat? = null
    private val serviceScope = CoroutineScope(Dispatchers.Main + Job())
    private var syncJob: Job? = null
    private var iconLoadJob: Job? = null
    private val circleAvatarCache = android.util.LruCache<String, Bitmap>(16)

    private var lastTrackId: String? = null
    private var lastIsPlaying: Boolean? = null
    private var lastAvatarKey: String? = null

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                ChatAudioController.getInstance(this@AudioPlayerService).pause()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        try {
            registerReceiver(noisyReceiver, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        } catch (_: Exception) {}

        mediaSession = MediaSessionCompat(this, "AnonGramMediaSession").apply {
            isActive = true
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() {
                    ChatAudioController.getInstance(this@AudioPlayerService).resume()
                }

                override fun onPause() {
                    ChatAudioController.getInstance(this@AudioPlayerService).pause()
                }

                override fun onSkipToNext() {
                    ChatAudioController.getInstance(this@AudioPlayerService).next()
                }

                override fun onSkipToPrevious() {
                    ChatAudioController.getInstance(this@AudioPlayerService).prev()
                }

                override fun onSeekTo(pos: Long) {
                    ChatAudioController.getInstance(this@AudioPlayerService).seek(pos)
                }

                override fun onStop() {
                    ChatAudioController.getInstance(this@AudioPlayerService).stop()
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            })
        }

        // Синхронизация состояния плеера с системной шторкой и скраббером
        val chatController = ChatAudioController.getInstance(this)
        syncJob = serviceScope.launch {
            chatController.state.collect { state ->
                val track = state.currentTrack
                if (track == null || (track.isVoice && !state.isPlaying && !state.isVisible)) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    return@collect
                }
                syncState(state)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val chatController = ChatAudioController.getInstance(this)
        when (intent?.action) {
            ACTION_PLAY -> chatController.resume()
            ACTION_PAUSE -> chatController.pause()
            ACTION_TOGGLE -> chatController.toggle()
            ACTION_NEXT -> chatController.next()
            ACTION_PREV -> chatController.prev()
            ACTION_STOP -> {
                chatController.stop()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
        }
        val state = chatController.state.value
        val track = state.currentTrack
        val isEn = LanguageSettingsStore.language.value == AppLanguage.EN
        if (track != null && !(track.isVoice && !state.isPlaying && !state.isVisible)) {
            syncState(state, forceNotify = true)
        } else {
            val notification = buildNotification(state, "AnonGram", if (isEn) "Player" else "Плеер", null)
            startForeground(NOTIFICATION_ID, notification)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun syncState(state: ChatPlayerState, forceNotify: Boolean = false) {
        val track = state.currentTrack ?: return
        val isVoice = track.isVoice
        val isEn = LanguageSettingsStore.language.value == AppLanguage.EN

        val isOut = track.isOutgoing || track.title == "Вы"
        val identity = if (isVoice && isOut) {
            runCatching { KeystoreVault(this).loadIdentity() }.getOrNull()
        } else null

        val title = if (isVoice) {
            if (isOut) {
                identity?.nickname?.takeIf { it.isNotBlank() } ?: "AnonGram"
            } else {
                track.title.ifBlank {
                    track.chatTitle.ifBlank { if (isEn) "Voice message" else "Голосовое сообщение" }
                }
            }
        } else {
            track.title.ifBlank { "AnonGram Music" }
        }

        val artist = if (track.isVideoCircle) {
            if (isEn) "Video message • ${track.durationLabel}" else "Видеосообщение • ${track.durationLabel}"
        } else if (isVoice) {
            if (isEn) "Voice message • ${track.durationLabel}" else "Голосовое сообщение • ${track.durationLabel}"
        } else {
            track.artist.ifBlank { "AnonGram Player" }
        }

        val avatarCacheKey = if (isVoice || track.isVideoCircle) {
            "v|${isOut}|${track.chatId}|${track.id}"
        } else {
            "m|${track.chatId}|${track.uri}"
        }

        val cachedIcon = circleAvatarCache.get(avatarCacheKey)
        if (cachedIcon == null && iconLoadJob?.isActive != true) {
            // Декодируем и обрезаем аватарку до 192x192 круга в фоне (без лагов на Main thread!)
            val fallbackUri = identity?.avatarUri
            iconLoadJob = serviceScope.launch(Dispatchers.IO) {
                val decoded: Bitmap? = if (isVoice || track.isVideoCircle) {
                    val live = resolveMessageAvatarBitmap(track, isOut, fallbackUri)
                    val base = live ?: AudioMetadataHelper.generateAvatarBitmap(title, isOutgoing = isOut)
                    base?.let { cropBitmapToCircle(it, targetPx = 192) }
                } else {
                    val base = track.albumArtBitmap
                        ?: AudioMetadataHelper.getCachedArt(track.uri.toString())
                        ?: resolveLiveAvatarBitmap(isOut = false, chatId = track.chatId, fallbackUri = null)
                    base?.let { if (track.albumArtBitmap == null) cropBitmapToCircle(it, targetPx = 192) else it }
                        ?: AudioMetadataHelper.generateFallbackArt(title, artist)
                }
                if (decoded != null) {
                    circleAvatarCache.put(avatarCacheKey, decoded)
                    kotlinx.coroutines.withContext(Dispatchers.Main) {
                        syncState(ChatAudioController.getInstance(this@AudioPlayerService).state.value, forceNotify = true)
                    }
                }
            }
        }

        val largeIcon: Bitmap? = cachedIcon ?: if (isVoice || track.isVideoCircle) {
            AudioMetadataHelper.generateAvatarBitmap(title, isOutgoing = isOut)?.let { cropBitmapToCircle(it, targetPx = 192) }
        } else {
            track.albumArtBitmap ?: AudioMetadataHelper.getCachedArt(track.uri.toString())
        }

        val actualDuration = if (state.durationMs > 0) state.durationMs else 180_000L

        // Обновление состояния MediaSession для системного скраббера Android
        val playState = if (state.isPlaying) PlaybackStateCompat.STATE_PLAYING else PlaybackStateCompat.STATE_PAUSED
        val actions = if (isVoice) {
            PlaybackStateCompat.ACTION_PLAY or PlaybackStateCompat.ACTION_PAUSE or PlaybackStateCompat.ACTION_SEEK_TO or PlaybackStateCompat.ACTION_STOP
        } else {
            PlaybackStateCompat.ACTION_PLAY or PlaybackStateCompat.ACTION_PAUSE or PlaybackStateCompat.ACTION_SEEK_TO or
                    PlaybackStateCompat.ACTION_SKIP_TO_NEXT or PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or PlaybackStateCompat.ACTION_STOP
        }

        val speed = if (state.isPlaying) 1.0f else 0.0f
        val playbackState = PlaybackStateCompat.Builder()
            .setActions(actions)
            .setState(playState, state.positionMs, speed)
            .build()
        mediaSession?.setPlaybackState(playbackState)

        val metadataBuilder = MediaMetadataCompat.Builder()
            .putString(MediaMetadataCompat.METADATA_KEY_TITLE, title)
            .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, artist)
            .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, actualDuration)
        if (largeIcon != null) {
            metadataBuilder.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, largeIcon)
        }
        mediaSession?.setMetadata(metadataBuilder.build())

        val hasCachedNow = cachedIcon != null
        val needsNotify = forceNotify ||
            track.id != lastTrackId ||
            state.isPlaying != lastIsPlaying ||
            (hasCachedNow && lastAvatarKey != avatarCacheKey)
        if (needsNotify) {
            lastTrackId = track.id
            lastIsPlaying = state.isPlaying
            if (hasCachedNow) lastAvatarKey = avatarCacheKey
            val notification = buildNotification(state, title, artist, largeIcon)
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun resolveMessageAvatarBitmap(track: ChatTrack, outgoing: Boolean, fallbackUri: String?): Bitmap? {
        if (outgoing) return resolveLiveAvatarBitmap(true, track.chatId, fallbackUri)
        val sender = track.senderId?.trim()?.lowercase()?.removePrefix("dm_")?.removePrefix("p2p_")
        val group = com.anongram.app.features.chats.group.data.DbGroupRepository.groupsFlow.value[track.chatId]
        val presenceId = sender ?: track.chatId.removePrefix("dm_").removePrefix("p2p_")
        val peer = com.anongram.app.features.chats.direct.PeerPresenceStore.peerStates.value[presenceId]
        if (peer?.peerHidesAvatar == true) return null
        val specs = listOf(
            peer?.avatarSpec,
            sender?.let { com.anongram.app.features.contacts.data.InMemoryContactRepository.findByKeyOrId(it)?.avatarUri },
            group?.members?.firstOrNull { it.id.equals(sender, ignoreCase = true) }?.avatarUri,
            track.senderAvatarSpec
        )
        for (spec in specs.filterNotNull().filter { it.isNotBlank() }.distinct()) {
            val image = runCatching {
                when (val avatar = com.anongram.app.features.profile.avatar.ProfileAvatarStore.parseContactAvatarSpec(spec)) {
                    is com.anongram.app.features.profile.avatar.ProfileAvatar.Photo ->
                        com.anongram.app.features.profile.avatar.decodeAvatarBitmap(this, avatar.uriString)
                    is com.anongram.app.features.profile.avatar.ProfileAvatar.Video ->
                        com.anongram.app.features.profile.avatar.extractAvatarVideoFrameBitmap(
                            this, avatar.uriString, avatar.uri, avatar.thumbnailFrameMs
                        )
                    else -> null
                }
            }.getOrNull()
            if (image != null) return image
        }
        return if (group == null) resolveLiveAvatarBitmap(false, track.chatId, null) else null
    }

    private fun resolveLiveAvatarBitmap(isOut: Boolean, chatId: String, fallbackUri: String?): Bitmap? = runCatching {
        if (isOut) {
            com.anongram.app.features.profile.avatar.ProfileAvatarStore.ensureLoaded(this)
            val myAv = com.anongram.app.features.profile.avatar.ProfileAvatarStore.avatar.value
            val bmp = when (myAv) {
                is com.anongram.app.features.profile.avatar.ProfileAvatar.Photo ->
                    com.anongram.app.features.profile.avatar.decodeAvatarBitmap(this, myAv.uriString)
                is com.anongram.app.features.profile.avatar.ProfileAvatar.Video ->
                    com.anongram.app.features.profile.avatar.extractAvatarVideoFrameBitmap(
                        this, myAv.uriString, myAv.uri, myAv.thumbnailFrameMs
                    )
                else -> null
            }
            if (bmp != null) return@runCatching bmp
            if (!fallbackUri.isNullOrBlank()) {
                return@runCatching com.anongram.app.features.profile.avatar.decodeAvatarBitmap(this, fallbackUri)
            }
            return@runCatching null
        }
        if (chatId.isNotBlank()) {
            val meta = com.anongram.app.core.db.schema.chats.ChatsDbDao.loadAllChatMeta()[chatId]
            val peerPid = chatId.removePrefix("dm_").lowercase()
            val contactAv = com.anongram.app.features.contacts.data.InMemoryContactRepository
                .findByKeyOrId(peerPid)?.avatarUri
                ?: com.anongram.app.features.contacts.data.InMemoryContactRepository
                    .findByKeyOrId(chatId)?.avatarUri
            val avUri = (meta?.avatarUri ?: contactAv)?.takeIf { it.isNotBlank() && !it.equals("null", true) }
            if (avUri != null) {
                return@runCatching com.anongram.app.features.profile.avatar.decodeAvatarBitmap(this, avUri)
            }
        }
        null
    }.getOrNull()

    private fun cropBitmapToCircle(src: Bitmap, targetPx: Int = 192): Bitmap = runCatching {
        val minDim = minOf(src.width, src.height).coerceAtLeast(1)
        val xOff = (src.width - minDim) / 2
        val yOff = (src.height - minDim) / 2
        val squared = Bitmap.createBitmap(src, xOff, yOff, minDim, minDim)
        val dstSize = targetPx.coerceAtMost(minDim).coerceAtLeast(64)
        val scaled = if (dstSize != minDim) Bitmap.createScaledBitmap(squared, dstSize, dstSize, true) else squared
        val out = Bitmap.createBitmap(dstSize, dstSize, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(out)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        val radius = dstSize / 2f
        canvas.drawCircle(radius, radius, radius, paint)
        paint.xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.SRC_IN)
        canvas.drawBitmap(scaled, 0f, 0f, paint)
        if (scaled !== squared && scaled !== src) scaled.recycle()
        if (squared !== src) squared.recycle()
        out
    }.getOrDefault(src)

    private fun buildNotification(
        state: ChatPlayerState,
        title: String,
        artist: String,
        largeIcon: Bitmap?
    ): Notification {
        val isVoice = state.currentTrack?.isVoice == true
        val isEn = LanguageSettingsStore.language.value == AppLanguage.EN

        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        fun actionIntent(action: String, requestCode: Int): PendingIntent {
            val intent = Intent(this, AudioPlayerService::class.java).apply { this.action = action }
            return PendingIntent.getService(this, requestCode, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }

        val playPauseIcon = if (state.isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
        val playPauseAction = if (state.isPlaying) ACTION_PAUSE else ACTION_PLAY
        val togglePending = actionIntent(playPauseAction, 2)

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(artist)
            .setSmallIcon(R.drawable.ic_stat_anongram)
            .setContentIntent(openAppIntent)
            .setOngoing(state.isPlaying)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)

        if (largeIcon != null) {
            builder.setLargeIcon(largeIcon)
        }

        val pauseLabel = if (isEn) "Pause" else "Пауза"
        val playLabel = if (isEn) "Play" else "Слушать"

        if (isVoice) {
            // Для голосовых сообщений: только кнопка воспроизведения/паузы, без стрелок переключения треков
            builder.addAction(playPauseIcon, if (state.isPlaying) pauseLabel else playLabel, togglePending)
            builder.setStyle(
                MediaStyle()
                    .setMediaSession(mediaSession?.sessionToken)
                    .setShowActionsInCompactView(0)
            )
        } else {
            // Для музыки: Предыдущий, Play/Pause, Следующий
            val prevPending = actionIntent(ACTION_PREV, 1)
            val nextPending = actionIntent(ACTION_NEXT, 3)
            builder.addAction(android.R.drawable.ic_media_previous, if (isEn) "Previous" else "Предыдущий", prevPending)
            builder.addAction(playPauseIcon, if (state.isPlaying) pauseLabel else playLabel, togglePending)
            builder.addAction(android.R.drawable.ic_media_next, if (isEn) "Next" else "Следующий", nextPending)
            builder.setStyle(
                MediaStyle()
                    .setMediaSession(mediaSession?.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2)
            )
        }

        return builder.build()
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            unregisterReceiver(noisyReceiver)
        } catch (_: Exception) {}
        syncJob?.cancel()
        serviceScope.cancel()
        mediaSession?.release()
        mediaSession = null
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Аудиоплеер",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Воспроизведение музыки и голосовых сообщений"
                setShowBadge(false)
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val NOTIFICATION_ID = 2001
        private const val CHANNEL_ID = "anongram_audio_player"

        const val ACTION_PLAY = "com.anongram.app.player.ACTION_PLAY"
        const val ACTION_PAUSE = "com.anongram.app.player.ACTION_PAUSE"
        const val ACTION_TOGGLE = "com.anongram.app.player.ACTION_TOGGLE"
        const val ACTION_NEXT = "com.anongram.app.player.ACTION_NEXT"
        const val ACTION_PREV = "com.anongram.app.player.ACTION_PREV"
        const val ACTION_STOP = "com.anongram.app.player.ACTION_STOP"

        fun start(context: Context) {
            val intent = Intent(context, AudioPlayerService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }
}
