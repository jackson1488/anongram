package com.anongram.app.features.chats.media

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateMapOf
import com.anongram.app.features.chats.messages.domain.MessageAttachment
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.net.HttpURLConnection
import java.util.concurrent.ConcurrentHashMap

enum class UploadPhase {
    COMPRESSING,
    UPLOADING
}

data class MediaUploadItemState(
    val progress: Float = 0f,
    val processedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val phase: UploadPhase = UploadPhase.COMPRESSING
)

data class MediaUploadSummarySnapshot(
    val activeCount: Int = 0,
    val progressPercent: Int = 0,
    val indeterminate: Boolean = true,
    val isUploadingPhase: Boolean = false,
    val processedBytes: Long = 0L,
    val totalBytes: Long = 0L
)

/**
 * Единый реестр активных задач сжатия и E2EE-выгрузки медиа (переживает выход из чата
 * и переключение разделов приложения):
 * - отображает реальный прогресс (кольцо + МБ) внутри чата и в системном уведомлении;
 * - мгновенно прерывает сжатие (`MediaCodec`), шифрование и активный HTTP-стрим при нажатии `✕` или «Отменить».
 */
internal object MediaUploadTracker {
    private val itemStates = mutableStateMapOf<String, MediaUploadItemState>()
    private val itemJobs = ConcurrentHashMap<String, Job>()
    private val itemCancelCallbacks = ConcurrentHashMap<String, () -> Unit>()
    private val itemTempFiles = ConcurrentHashMap<String, File>()

    private val messageCancelCallbacks = ConcurrentHashMap<String, () -> Unit>()
    private val messageUploadJobs = ConcurrentHashMap<String, Job>()
    private val messageHttpConnections = ConcurrentHashMap<String, HttpURLConnection>()
    private val cancelledMessages = ConcurrentHashMap<String, Boolean>()

    @Volatile
    private var appContextRef: Context? = null
    @Volatile
    private var onTrackerActiveChanged: ((Context, Boolean) -> Unit)? = null

    private val _summaryFlow = MutableStateFlow(MediaUploadSummarySnapshot())
    val summaryFlow: StateFlow<MediaUploadSummarySnapshot> = _summaryFlow.asStateFlow()

    private fun key(messageId: String, uri: String): String = "$messageId|$uri"

    fun bindContext(context: Context, serviceStarter: ((Context, Boolean) -> Unit)? = null) {
        appContextRef = context.applicationContext
        if (serviceStarter != null) {
            onTrackerActiveChanged = serviceStarter
        }
    }

    fun hasActiveTasks(): Boolean =
        itemStates.isNotEmpty() || itemJobs.isNotEmpty() || messageUploadJobs.isNotEmpty()

    fun isMessageCancelled(messageId: String?): Boolean {
        if (messageId.isNullOrBlank()) return false
        return cancelledMessages[messageId] == true
    }

    fun registerMessageCancelHandler(messageId: String, onCancel: () -> Unit) {
        if (messageId.isBlank()) return
        messageCancelCallbacks[messageId] = onCancel
    }

    fun attachUploadJob(messageId: String, job: Job?) {
        if (messageId.isBlank() || job == null) return
        if (isMessageCancelled(messageId)) {
            job.cancel()
            return
        }
        messageUploadJobs[messageId] = job
        publishSummary()
    }

    fun detachUploadJob(messageId: String, job: Job?) {
        if (messageId.isBlank()) return
        if (job != null) {
            messageUploadJobs.remove(messageId, job)
        } else {
            messageUploadJobs.remove(messageId)
        }
        publishSummary()
    }

    fun attachHttpConnection(messageId: String?, conn: HttpURLConnection) {
        if (messageId.isNullOrBlank()) return
        if (isMessageCancelled(messageId)) {
            runCatching { conn.disconnect() }
            return
        }
        messageHttpConnections[messageId] = conn
    }

    fun detachHttpConnection(messageId: String?, conn: HttpURLConnection) {
        if (messageId.isNullOrBlank()) return
        messageHttpConnections.remove(messageId, conn)
    }

    fun register(
        messageId: String,
        uri: String,
        totalBytes: Long,
        job: Job,
        onCancel: () -> Unit
    ) {
        if (isMessageCancelled(messageId)) {
            job.cancel()
            return
        }
        val k = key(messageId, uri)
        itemJobs[k] = job
        itemCancelCallbacks[k] = onCancel
        itemStates[k] = MediaUploadItemState(
            progress = 0f,
            processedBytes = 0L,
            totalBytes = totalBytes.coerceAtLeast(0L),
            phase = UploadPhase.COMPRESSING
        )
        publishSummary()
    }

    fun update(
        messageId: String,
        uri: String,
        progress: Float,
        processedBytes: Long,
        totalBytes: Long,
        phase: UploadPhase = UploadPhase.COMPRESSING
    ) {
        if (isMessageCancelled(messageId)) return
        val k = key(messageId, uri)
        if (!itemJobs.containsKey(k)) return
        itemStates[k] = MediaUploadItemState(
            progress = progress.coerceIn(0f, 1f),
            processedBytes = processedBytes.coerceAtLeast(0L),
            totalBytes = totalBytes.coerceAtLeast(0L),
            phase = phase
        )
        publishSummary()
    }

    fun attachTempFile(messageId: String, uri: String, file: File) {
        itemTempFiles[key(messageId, uri)] = file
    }

    fun complete(messageId: String, uri: String) {
        val k = key(messageId, uri)
        itemStates.remove(k)
        itemJobs.remove(k)
        itemCancelCallbacks.remove(k)
        itemTempFiles.remove(k)
        publishSummary()
    }

    fun updateUploadProgress(
        messageId: String,
        uri: String,
        progress: Float,
        processedBytes: Long,
        totalBytes: Long
    ) {
        if (isMessageCancelled(messageId)) return
        val k = key(messageId, uri)
        itemStates[k] = MediaUploadItemState(
            progress = progress.coerceIn(0f, 1f),
            processedBytes = processedBytes.coerceAtLeast(0L),
            totalBytes = totalBytes.coerceAtLeast(0L),
            phase = UploadPhase.UPLOADING
        )
        publishSummary()
    }

    fun markMessageUploadingInitial(messageId: String, attachment: MessageAttachment?) {
        if (attachment == null || isMessageCancelled(messageId)) return
        fun touch(uri: String?) {
            if (uri.isNullOrBlank()) return
            val k = key(messageId, uri)
            val prev = itemStates[k]
            if (prev == null || prev.phase == UploadPhase.COMPRESSING) {
                itemStates[k] = MediaUploadItemState(
                    progress = 0f,
                    processedBytes = 0L,
                    totalBytes = prev?.totalBytes ?: 0L,
                    phase = UploadPhase.UPLOADING
                )
            }
        }
        when (attachment) {
            is MessageAttachment.Photo -> touch(attachment.uri)
            is MessageAttachment.MediaAlbum -> attachment.items.forEach { touch(it.uri) }
            is MessageAttachment.File -> touch(attachment.uri)
            is MessageAttachment.FileGroup -> attachment.items.forEach { touch(it.uri) }
            is MessageAttachment.Music -> touch(attachment.uri)
            is MessageAttachment.MusicGroup -> attachment.items.forEach { touch(it.uri) }
            is MessageAttachment.Voice -> touch(attachment.uri)
            is MessageAttachment.VideoCircle -> touch(attachment.uri)
            else -> Unit
        }
        publishSummary()
    }

    fun completeMessageUploads(messageId: String) {
        val prefix = "$messageId|"
        itemStates.keys.filter { it.startsWith(prefix) }.forEach { itemStates.remove(it) }
        messageUploadJobs.remove(messageId)
        messageHttpConnections.remove(messageId)
        messageCancelCallbacks.remove(messageId)
        publishSummary()
    }

    fun cancelItem(messageId: String, uri: String) {
        val k = key(messageId, uri)
        itemStates.remove(k)
        val job = itemJobs.remove(k)
        job?.cancel()
        itemTempFiles.remove(k)?.let { runCatching { if (it.exists()) it.delete() } }
        val perItemCb = itemCancelCallbacks.remove(k)
        if (perItemCb != null) {
            perItemCb.invoke()
            val prefix = "$messageId|"
            val stillHasItems = itemStates.keys.any { it.startsWith(prefix) } ||
                itemJobs.keys.any { it.startsWith(prefix) }
            if (!stillHasItems) {
                cancelMessage(messageId)
                return
            }
            publishSummary()
        } else {
            cancelMessage(messageId)
        }
    }

    fun cancelMessage(messageId: String) {
        if (messageId.isBlank()) return
        cancelledMessages[messageId] = true
        val prefix = "$messageId|"
        val matchingKeys = (itemJobs.keys + itemStates.keys + itemTempFiles.keys + itemCancelCallbacks.keys)
            .filter { it.startsWith(prefix) }
            .distinct()
        matchingKeys.forEach { k ->
            itemStates.remove(k)
            itemJobs.remove(k)?.cancel()
            itemTempFiles.remove(k)?.let { runCatching { if (it.exists()) it.delete() } }
            itemCancelCallbacks.remove(k)
        }
        messageUploadJobs.remove(messageId)?.cancel()
        messageHttpConnections.remove(messageId)?.let { conn ->
            runCatching { conn.disconnect() }
        }
        messageCancelCallbacks.remove(messageId)?.invoke()
        publishSummary()
    }

    fun cancelAllActive() {
        val activeMsgIds = (
            itemStates.keys.map { it.substringBefore('|') } +
                itemJobs.keys.map { it.substringBefore('|') } +
                messageUploadJobs.keys +
                messageCancelCallbacks.keys
            ).filter { it.isNotBlank() }.distinct()
        activeMsgIds.forEach { cancelMessage(it) }
    }

    private fun publishSummary() {
        val values = itemStates.values.toList()
        val activeMsgIds = (
            itemStates.keys.map { it.substringBefore('|') } +
                messageUploadJobs.keys
            ).filter { it.isNotBlank() }.distinct()
        val count = activeMsgIds.size
        if (count == 0 && values.isEmpty()) {
            _summaryFlow.value = MediaUploadSummarySnapshot()
            appContextRef?.let { onTrackerActiveChanged?.invoke(it, false) }
            return
        }
        var sumTotal = 0L
        var sumProcessed = 0L
        var weightedSum = 0f
        var anyUploading = false
        for (st in values) {
            if (st.phase == UploadPhase.UPLOADING) anyUploading = true
            weightedSum += st.progress.coerceIn(0f, 1f)
            if (st.totalBytes > 0L) {
                sumTotal += st.totalBytes
                sumProcessed += st.processedBytes.coerceIn(0L, st.totalBytes)
            }
        }
        val avgFrac = when {
            sumTotal > 0L -> (sumProcessed.toFloat() / sumTotal.toFloat()).coerceIn(0f, 1f)
            values.isNotEmpty() -> (weightedSum / values.size.toFloat()).coerceIn(0f, 1f)
            else -> 0f
        }
        val pct = (avgFrac * 100f).toInt().coerceIn(0, 100)
        val indeterminate = values.isEmpty() || (sumTotal <= 0L && avgFrac <= 0.01f)
        _summaryFlow.value = MediaUploadSummarySnapshot(
            activeCount = maxOf(count, 1),
            progressPercent = pct,
            indeterminate = indeterminate,
            isUploadingPhase = anyUploading,
            processedBytes = sumProcessed,
            totalBytes = sumTotal
        )
        appContextRef?.let { onTrackerActiveChanged?.invoke(it, true) }
    }

    @Composable
    fun rememberState(messageId: String, uri: String?): MediaUploadItemState? {
        if (messageId.isBlank() || uri.isNullOrBlank()) return null
        return itemStates[key(messageId, uri)]
    }
}
