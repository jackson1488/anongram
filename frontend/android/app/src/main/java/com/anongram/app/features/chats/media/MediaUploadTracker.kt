package com.anongram.app.features.chats.media

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
    ENCRYPTING,
    UPLOADING,
    WAITING_NETWORK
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
    val primaryPhase: UploadPhase = UploadPhase.COMPRESSING,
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
    private val itemStatesMap = ConcurrentHashMap<String, MediaUploadItemState>()
    private val itemStatesFlow = MutableStateFlow<Map<String, MediaUploadItemState>>(emptyMap())
    private val uriAliases = ConcurrentHashMap<String, String>()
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
        itemStatesMap.values.any { it.phase != UploadPhase.WAITING_NETWORK } ||
            itemJobs.isNotEmpty() ||
            messageUploadJobs.isNotEmpty()

    fun isMessageCancelled(messageId: String?): Boolean {
        if (messageId.isNullOrBlank()) return false
        return cancelledMessages[messageId] == true
    }

    fun isMessageTracked(messageId: String?): Boolean {
        if (messageId.isNullOrBlank() || isMessageCancelled(messageId)) return false
        val prefix = "$messageId|"
        return itemStatesMap.keys.any { it.startsWith(prefix) } ||
            itemJobs.keys.any { it.startsWith(prefix) } ||
            messageUploadJobs.containsKey(messageId)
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
        itemStatesMap[k] = MediaUploadItemState(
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
        itemStatesMap[k] = MediaUploadItemState(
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
        itemStatesMap.remove(k)
        itemJobs.remove(k)
        itemCancelCallbacks.remove(k)
        itemTempFiles.remove(k)
        publishSummary()
    }

    fun updateEncryptProgress(
        messageId: String,
        uri: String,
        processedBytes: Long,
        totalBytes: Long
    ) {
        if (isMessageCancelled(messageId) || messageId.isBlank() || uri.isBlank()) return
        val k = key(messageId, uri)
        val prev = itemStatesMap[k]
        val resolvedTotal = totalBytes.takeIf { it > 0L } ?: (prev?.totalBytes ?: 0L)
        val frac = if (resolvedTotal > 0L) {
            (processedBytes.toFloat() / resolvedTotal.toFloat()).coerceIn(0f, 1f)
        } else 0f
        itemStatesMap[k] = MediaUploadItemState(
            progress = frac,
            processedBytes = processedBytes.coerceAtLeast(0L),
            totalBytes = resolvedTotal.coerceAtLeast(0L),
            phase = UploadPhase.ENCRYPTING
        )
        publishSummary()
    }

    /**
     * Атомарно переносит трекинг с исходного/промежуточного URI на новый URI без зануления очереди,
     * чтобы прогресс-бар в чате и шторке не мигал и не исчезал между этапами сжатия/шифрования/выгрузки.
     */
    fun transitionItemUri(
        messageId: String,
        fromUri: String,
        toUri: String,
        totalBytes: Long,
        phase: UploadPhase = UploadPhase.ENCRYPTING
    ) {
        if (isMessageCancelled(messageId) || messageId.isBlank() || toUri.isBlank()) return
        val oldKey = key(messageId, fromUri)
        val newKey = key(messageId, toUri)
        val prevState = if (oldKey != newKey) itemStatesMap.remove(oldKey) else itemStatesMap[oldKey]
        if (oldKey != newKey) {
            uriAliases[oldKey] = newKey
            uriAliases.entries.filter { it.value == oldKey }.forEach { it.setValue(newKey) }
            itemJobs.remove(oldKey)?.let { itemJobs[newKey] = it }
            itemCancelCallbacks.remove(oldKey)?.let { itemCancelCallbacks[newKey] = it }
            itemTempFiles.remove(oldKey)?.let { itemTempFiles[newKey] = it }
        }
        val resolvedTotal = totalBytes.takeIf { it > 0L } ?: (prevState?.totalBytes ?: 0L)
        itemStatesMap[newKey] = MediaUploadItemState(
            progress = 0f,
            processedBytes = 0L,
            totalBytes = resolvedTotal.coerceAtLeast(0L),
            phase = phase
        )
        publishSummary()
    }

    fun transitionAttachmentUris(
        messageId: String,
        fromUris: List<String>,
        toUris: List<String>,
        totalBytesList: List<Long>,
        phase: UploadPhase = UploadPhase.ENCRYPTING
    ) {
        if (isMessageCancelled(messageId) || messageId.isBlank()) return
        val pairCount = minOf(fromUris.size, toUris.size)
        for (i in 0 until pairCount) {
            transitionItemUri(
                messageId = messageId,
                fromUri = fromUris[i],
                toUri = toUris[i],
                totalBytes = totalBytesList.getOrElse(i) { 0L },
                phase = phase
            )
        }
    }

    fun markMessageWaitingForNetwork(messageId: String) {
        if (isMessageCancelled(messageId) || messageId.isBlank()) return
        val prefix = "$messageId|"
        messageUploadJobs.remove(messageId)
        val keys = itemStatesMap.keys.filter { it.startsWith(prefix) }
        keys.forEach { k ->
            val cur = itemStatesMap[k]
            if (cur != null) {
                itemStatesMap[k] = cur.copy(phase = UploadPhase.WAITING_NETWORK)
            }
        }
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
        itemStatesMap[k] = MediaUploadItemState(
            progress = progress.coerceIn(0f, 1f),
            processedBytes = processedBytes.coerceAtLeast(0L),
            totalBytes = totalBytes.coerceAtLeast(0L),
            phase = UploadPhase.UPLOADING
        )
        publishSummary()
    }

    private fun extractAttachmentUris(attachment: MessageAttachment?): List<String> = when (attachment) {
        is MessageAttachment.Photo -> listOfNotNull(attachment.uri?.takeIf { it.isNotBlank() })
        is MessageAttachment.MediaAlbum -> attachment.items.mapNotNull { it.uri.takeIf { u -> u.isNotBlank() } }
        is MessageAttachment.File -> listOfNotNull(attachment.uri?.takeIf { it.isNotBlank() })
        is MessageAttachment.FileGroup -> attachment.items.mapNotNull { it.uri?.takeIf { u -> u.isNotBlank() } }
        is MessageAttachment.Music -> listOfNotNull(attachment.uri?.takeIf { it.isNotBlank() })
        is MessageAttachment.MusicGroup -> attachment.items.mapNotNull { it.uri?.takeIf { u -> u.isNotBlank() } }
        is MessageAttachment.Voice -> listOfNotNull(attachment.uri?.takeIf { it.isNotBlank() })
        is MessageAttachment.VideoCircle -> listOfNotNull(attachment.uri?.takeIf { it.isNotBlank() })
        else -> emptyList()
    }

    fun markMessageUploadingInitial(
        messageId: String,
        attachment: MessageAttachment?,
        defaultTotalBytes: Long = 0L,
        phase: UploadPhase = UploadPhase.UPLOADING
    ) {
        if (attachment == null || isMessageCancelled(messageId)) return
        val uris = extractAttachmentUris(attachment)
        if (uris.isEmpty()) return
        val perItemBytes = if (defaultTotalBytes > 0L) (defaultTotalBytes / uris.size).coerceAtLeast(1L) else 0L
        uris.forEach { uri ->
            val k = key(messageId, uri)
            val prev = itemStatesMap[k]
            if (prev == null || prev.phase == UploadPhase.COMPRESSING || prev.phase == UploadPhase.WAITING_NETWORK) {
                itemStatesMap[k] = MediaUploadItemState(
                    progress = 0f,
                    processedBytes = 0L,
                    totalBytes = (prev?.totalBytes ?: 0L).takeIf { it > 0L } ?: perItemBytes,
                    phase = phase
                )
            }
        }
        publishSummary()
    }

    /**
     * Переносит трекинг активной отправки на финальные `vault://` URI без сброса сервиса и коллбэков отмены.
     */
    fun transitionToVaultAttachment(messageId: String, vaultedAttachment: MessageAttachment?) {
        if (vaultedAttachment == null || isMessageCancelled(messageId)) return
        val prefix = "$messageId|"
        val prevKeys = itemStatesMap.keys.filter { it.startsWith(prefix) }.toList()
        val prevTotals = prevKeys.map { itemStatesMap[it]?.totalBytes ?: 0L }
        val prevTotal = prevTotals.sum()
        val newUris = extractAttachmentUris(vaultedAttachment)
        val newKeys = newUris.map { key(messageId, it) }.toSet()
        prevKeys.forEach { oldKey ->
            if (oldKey !in newKeys) {
                itemStatesMap.remove(oldKey)
                itemJobs.remove(oldKey)
                itemTempFiles.remove(oldKey)
            }
        }
        val perItemTotal = if (newUris.isNotEmpty() && prevTotal > 0L) (prevTotal / newUris.size).coerceAtLeast(1L) else 0L
        newUris.forEachIndexed { idx, uri ->
            val k = key(messageId, uri)
            val prevKey = prevKeys.getOrNull(idx)
            if (prevKey != null && prevKey != k) {
                uriAliases[prevKey] = k
                uriAliases.entries.filter { it.value == prevKey }.forEach { it.setValue(k) }
            }
            val prevItemTotal = prevTotals.getOrElse(idx) { 0L }
            val existing = itemStatesMap[k]
            itemStatesMap[k] = MediaUploadItemState(
                progress = existing?.progress ?: 0f,
                processedBytes = existing?.processedBytes ?: 0L,
                totalBytes = (existing?.totalBytes ?: 0L).takeIf { it > 0L }
                    ?: prevItemTotal.takeIf { it > 0L }
                    ?: perItemTotal,
                phase = UploadPhase.UPLOADING
            )
        }
        publishSummary()
    }

    fun completeMessageUploads(messageId: String) {
        val prefix = "$messageId|"
        itemStatesMap.keys.filter { it.startsWith(prefix) }.forEach { itemStatesMap.remove(it) }
        uriAliases.keys.filter { it.startsWith(prefix) }.forEach { uriAliases.remove(it) }
        itemJobs.keys.filter { it.startsWith(prefix) }.forEach { itemJobs.remove(it) }
        itemCancelCallbacks.keys.filter { it.startsWith(prefix) }.forEach { itemCancelCallbacks.remove(it) }
        itemTempFiles.keys.filter { it.startsWith(prefix) }.forEach { itemTempFiles.remove(it) }
        messageUploadJobs.remove(messageId)
        messageHttpConnections.remove(messageId)
        messageCancelCallbacks.remove(messageId)
        publishSummary()
    }

    fun cancelItem(messageId: String, uri: String) {
        val k = key(messageId, uri)
        itemStatesMap.remove(k)
        val job = itemJobs.remove(k)
        job?.cancel()
        itemTempFiles.remove(k)?.let { runCatching { if (it.exists()) it.delete() } }
        val perItemCb = itemCancelCallbacks.remove(k)
        if (perItemCb != null) {
            perItemCb.invoke()
            val prefix = "$messageId|"
            val stillHasItems = itemStatesMap.keys.any { it.startsWith(prefix) } ||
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
        val matchingKeys = (itemJobs.keys + itemStatesMap.keys + itemTempFiles.keys + itemCancelCallbacks.keys)
            .filter { it.startsWith(prefix) }
            .distinct()
        matchingKeys.forEach { k ->
            itemStatesMap.remove(k)
            itemJobs.remove(k)?.cancel()
            itemTempFiles.remove(k)?.let { runCatching { if (it.exists()) it.delete() } }
            itemCancelCallbacks.remove(k)
        }
        messageUploadJobs.remove(messageId)?.cancel()
        messageHttpConnections.remove(messageId)?.let { conn ->
            runCatching { conn.disconnect() }
        }
        messageCancelCallbacks.remove(messageId)?.invoke()
        appContextRef?.let { ctx ->
            com.anongram.app.features.transfer.PendingMediaUploadStore.removeByMessageIdAndCleanup(ctx, messageId)
        }
        publishSummary()
    }

    fun cancelAllActive() {
        val activeMsgIds = (
            itemStatesMap.keys.map { it.substringBefore('|') } +
                itemJobs.keys.map { it.substringBefore('|') } +
                messageUploadJobs.keys +
                messageCancelCallbacks.keys
            ).filter { it.isNotBlank() }.distinct()
        activeMsgIds.forEach { cancelMessage(it) }
    }

    private fun publishSummary() {
        itemStatesFlow.value = HashMap(itemStatesMap)
        val runningValues = itemStatesMap.values.filter { it.phase != UploadPhase.WAITING_NETWORK }
        val activeMsgIds = (
            itemStatesMap.entries
                .filter { it.value.phase != UploadPhase.WAITING_NETWORK }
                .map { it.key.substringBefore('|') } +
                messageUploadJobs.keys
            ).filter { it.isNotBlank() }.distinct()
        val count = activeMsgIds.size
        if (count == 0 && runningValues.isEmpty()) {
            _summaryFlow.value = MediaUploadSummarySnapshot()
            appContextRef?.let { onTrackerActiveChanged?.invoke(it, false) }
            return
        }
        var sumTotal = 0L
        var sumProcessed = 0L
        var weightedOverall = 0f
        var anyUploading = false
        var anyEncrypting = false
        for (st in runningValues) {
            if (st.phase == UploadPhase.UPLOADING) anyUploading = true
            if (st.phase == UploadPhase.ENCRYPTING) anyEncrypting = true
            val p = st.progress.coerceIn(0f, 1f)
            val scaled = when (st.phase) {
                UploadPhase.COMPRESSING -> p * 0.35f
                UploadPhase.ENCRYPTING -> 0.35f + p * 0.15f
                UploadPhase.UPLOADING -> 0.50f + p * 0.49f
                UploadPhase.WAITING_NETWORK -> 0.50f + p * 0.49f
            }
            weightedOverall += scaled
            if (st.totalBytes > 0L) {
                sumTotal += st.totalBytes
                sumProcessed += st.processedBytes.coerceIn(0L, st.totalBytes)
            }
        }
        val avgOverall = if (runningValues.isNotEmpty()) {
            (weightedOverall / runningValues.size.toFloat()).coerceIn(0f, 0.99f)
        } else 0f
        val pct = (avgOverall * 100f).toInt().coerceIn(0, 99)
        val indeterminate = runningValues.isEmpty() || (sumTotal <= 0L && avgOverall <= 0.01f)
        val primaryPhase = when {
            anyUploading -> UploadPhase.UPLOADING
            anyEncrypting -> UploadPhase.ENCRYPTING
            else -> UploadPhase.COMPRESSING
        }
        _summaryFlow.value = MediaUploadSummarySnapshot(
            activeCount = maxOf(count, 1),
            progressPercent = pct,
            indeterminate = indeterminate,
            isUploadingPhase = anyUploading,
            primaryPhase = primaryPhase,
            processedBytes = sumProcessed,
            totalBytes = sumTotal
        )
        appContextRef?.let { onTrackerActiveChanged?.invoke(it, true) }
    }

    @Composable
    fun rememberState(messageId: String, uri: String?): MediaUploadItemState? {
        if (messageId.isBlank() || uri.isNullOrBlank()) return null
        val states by itemStatesFlow.collectAsState()
        val k = key(messageId, uri)
        states[k]?.let { return it }
        val alias = uriAliases[k]
        if (alias != null) states[alias]?.let { return it }
        return null
    }

    @Composable
    fun rememberIsMessageUploading(messageId: String): Boolean {
        if (messageId.isBlank()) return false
        val states by itemStatesFlow.collectAsState()
        val prefix = "$messageId|"
        return states.keys.any { it.startsWith(prefix) }
    }
}
