package com.anongram.app.features.settings.notifications.sound

import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.app.NotificationManagerCompat
import com.anongram.app.R
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.core.db.AnonGramGroupsDb
import com.anongram.app.features.chats.group.data.DbGroupRepository
import com.anongram.app.features.settings.notifications.data.MessageSoundGlobalSettings
import com.anongram.app.features.settings.notifications.data.MessageSoundOverride
import com.anongram.app.features.settings.notifications.data.MessageSoundSettingsStore

/** The app volume is a multiplier, not a change to Android's volume. */
internal object MessageSoundPolicy {
    fun volume(settings: MessageSoundGlobalSettings, override: MessageSoundOverride,
        outgoing: Boolean, muted: Boolean, androidAllows: Boolean): Float {
        if (muted || !androidAllows || override == MessageSoundOverride.SILENT) return 0f
        val enabled = if (outgoing) settings.sendEnabled else settings.receiveEnabled
        if (override == MessageSoundOverride.INHERIT && !enabled) return 0f
        return (if (outgoing) settings.sendVolume else settings.receiveVolume).coerceIn(0,100) / 100f
    }

    fun isMuted(until: Long?, now: Long): Boolean = until != null && (until == 0L || until > now)
}

/** Foreground-only, low latency UI clicks. No notification posting or push transport. */
object MessageSoundPlayer {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var foreground = false
    private val screenGate=MessageSoundScreenGate()
    private var pool: SoundPool? = null
    private var outgoingSample = 0
    private var incomingSample = 0
    private val ready = mutableSetOf<Int>()
    private val streams = mutableMapOf<Int,Int>()
    private val played = LinkedHashSet<String>()
    private var lastOutgoing = -1000L
    private var lastIncoming = -1000L
    private data class Pending(val context: Context, val chatId: String?, val messageId: String?,
        val outgoing: Boolean, val epoch: Long, val preview: Boolean, val whenMs: Long,
        val screenGeneration:Long?)
    private val loading = mutableMapOf<Int, Pending>()

    init {
        AnonGramEncryptedDb.addScopeResetListener { _,_ ->
            main.post { played.clear(); loading.clear(); stopPlaying() }
        }
    }

    fun setForeground(context: Context, enabled: Boolean) {
        foreground=enabled
        main.post {
            if (enabled && foreground) prepare(context.applicationContext)
            else { loading.clear(); stopPlaying() }
        }
    }

    private fun stopPlaying() {
        streams.values.forEach { id -> runCatching { pool?.stop(id) } }
        streams.clear()
    }

    private fun prepare(context: Context) {
        if (pool != null) return
        val soundPool = runCatching {
            SoundPool.Builder().setMaxStreams(2)
                .setAudioAttributes(AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                .build()
        }.getOrNull() ?: return
        pool=soundPool
        soundPool.setOnLoadCompleteListener { source, id, status ->
            main.post {
                if (pool !== source) return@post
                if (status==0) {
                    ready.add(id)
                    loading.remove(id)?.let { playReady(it,id) }
                } else loading.remove(id)
            }
        }
        outgoingSample=soundPool.load(context,R.raw.message_send,1)
        incomingSample=soundPool.load(context,R.raw.message_receive,1)
    }

    private fun androidAllowsSound(context: Context): Boolean = runCatching {
        val audio=context.getSystemService(AudioManager::class.java) ?: return false
        val notifications=context.getSystemService(NotificationManager::class.java) ?: return false
        NotificationManagerCompat.from(context).areNotificationsEnabled() &&
            audio.ringerMode==AudioManager.RINGER_MODE_NORMAL &&
            audio.getStreamVolume(AudioManager.STREAM_NOTIFICATION)>0 &&
            !audio.isStreamMute(AudioManager.STREAM_NOTIFICATION) &&
            notifications.currentInterruptionFilter==NotificationManager.INTERRUPTION_FILTER_ALL
    }.getOrDefault(false)

    /** Call from the actual conversation composition, not a profile or a repository. */
    fun setVisibleChat(owner:Any,chatId:String?) {
        if(screenGate.update(owner,chatId)) {
            main.post {
                loading.entries.removeAll { (_,event) -> !event.preview && !stillCurrent(event) }
                stopPlaying()
            }
        }
    }

    fun playMessage(context: Context, chatId: String, messageId: String, outgoing: Boolean) {
        enqueue(context,chatId,messageId,outgoing,false)
    }

    fun preview(context: Context, outgoing: Boolean) {
        enqueue(context,null,null,outgoing,true)
    }

    private fun enqueue(context: Context, chatId: String?, messageId: String?, outgoing: Boolean, preview: Boolean) {
        if (!foreground || !AnonGramEncryptedDb.isUnlocked()) return
        val screenGeneration=if(preview)null else screenGate.capture(chatId?:return)?:return
        val pending=Pending(context.applicationContext,chatId,messageId,outgoing,
            AnonGramEncryptedDb.scopeStateFlow.value.epoch,preview,SystemClock.elapsedRealtime(),screenGeneration)
        main.post {
            if (!stillCurrent(pending) || !androidAllowsSound(pending.context)) return@post
            prepare(pending.context)
            val sample=if (outgoing) outgoingSample else incomingSample
            if (sample==0) return@post
            if (sample in ready) playReady(pending,sample)
            else loading[sample]=pending
        }
    }

    private fun stillCurrent(event: Pending): Boolean =
        foreground && AnonGramEncryptedDb.isUnlocked() &&
            AnonGramEncryptedDb.scopeStateFlow.value.epoch==event.epoch &&
            (event.preview || (event.chatId!=null && event.screenGeneration!=null &&
                screenGate.stillVisible(event.chatId,event.screenGeneration))) &&
            SystemClock.elapsedRealtime()-event.whenMs<=500L

    private fun chatMuted(id: String): Boolean {
        if (DbGroupRepository.groupsFlow.value[id]?.isMuted == true) return true
        val now = System.currentTimeMillis()
        // Query only this chat, including the separate group metadata database.
        return runCatching {
            val directDb = AnonGramEncryptedDb.getDbOrNull() ?: return true
            val direct = directDb.query("SELECT muted_until_ms FROM chats WHERE chat_id=? LIMIT 1",arrayOf(id)).use {
                if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null
            }
            if (MessageSoundPolicy.isMuted(direct,now)) return true
            val groupDb=AnonGramGroupsDb.getDbOrNull()
            val group=groupDb?.query("SELECT muted_until_ms FROM group_chat_meta WHERE chat_id=? LIMIT 1",arrayOf(id))?.use {
                if(it.moveToFirst() && !it.isNull(0))it.getLong(0) else null
            }
            MessageSoundPolicy.isMuted(group,now)
        }.getOrDefault(true)
    }

    private fun playReady(event: Pending, sample: Int) {
        if (!stillCurrent(event) || !androidAllowsSound(event.context)) return
        val prefs=MessageSoundSettingsStore.observeGlobal(event.context).value
        val override=event.chatId?.let {
            MessageSoundSettingsStore.observeChat(event.context,it).value
        } ?: MessageSoundOverride.SOUND
        val muted=event.chatId?.let(::chatMuted) ?: false
        val volume=MessageSoundPolicy.volume(prefs,override,event.outgoing,muted,true)
        if (volume<=0f || !stillCurrent(event)) return
        val now=SystemClock.elapsedRealtime()
        if (!event.preview) {
            val key="${event.epoch}|${event.chatId}|${event.messageId}|${event.outgoing}"
            if (!played.add(key)) return
            if (played.size>1024) played.remove(played.first())
            // Coalesce a batch of incoming messages/album commits, not their UI recompositions.
            val last=if(event.outgoing) lastOutgoing else lastIncoming
            if (now-last < (if(event.outgoing) 90L else 200L)) return
            if(event.outgoing) lastOutgoing=now else lastIncoming=now
        }
        runCatching { pool?.play(sample,volume,volume,1,0,1f)?.takeIf { it != 0 }?.let { streams[sample]=it } }
    }
}
