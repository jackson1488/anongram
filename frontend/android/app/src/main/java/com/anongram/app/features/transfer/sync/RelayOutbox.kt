package com.anongram.app.features.transfer.sync

import android.content.Context
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.features.transfer.AnonBackgroundSyncScheduler
import com.anongram.app.features.transfer.DeliveredMessageNotice
import com.anongram.app.features.transfer.NotificationReadReceipts
import com.anongram.app.features.transfer.PendingOutboxStore
import com.anongram.app.features.transfer.RelayWsSyncClient
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

/** Flushes durable outgoing work and consumes delivery acknowledgements. */
internal class RelayOutbox(
    private val syncScope: CoroutineScope,
    private val currentClient: () -> RelayWsSyncClient?,
    private val loadCredentials: (Context) -> RelayWsSyncClient.Credentials?,
    private val linkedDevices: LinkedDeviceSync,
    private val media: OutgoingMedia,
    private val getPeerTargets: suspend (Context, String) -> List<Pair<String, ByteArray>>,
    private val buildFrame: suspend (String, String, List<Pair<String, ByteArray>>, JSONObject, Context?, String?) -> JSONObject?,
    private val sendOverWebSocket: suspend (String, String, List<Pair<String, ByteArray>>, JSONObject, String?) -> Unit,
    private val sendOverHttp: suspend (Context, RelayWsSyncClient.Credentials, JSONObject, Boolean) -> Boolean,
    private val syncSavedMessages: suspend (Context) -> Boolean
) {
    private val outboxFlushMutex = Mutex()
    private val outboxFlushInFlight = AtomicBoolean(false)
    private val outboxFlushPending = AtomicBoolean(false)
    private val outboxForceHttp = AtomicBoolean(false)

    private fun isWsReady(): Boolean = currentClient()?.isAuthed?.value == true

    fun handleEnvelopeAckResult(
        appCtx: Context,
        trackingId: String,
        ok: Boolean,
        err: String?
    ) {
        val parts = trackingId.split("|")
        if (parts.size < 4) return
        val scope = parts[0]
        val chatId = parts[1]
        val messageId = parts[2]
        val kind = parts[3]
        val readReceipt = kind == NotificationReadReceipts.KIND
        if (kind == "sib_only" || kind == "peer" || readReceipt) {
            if (ok) {
                PendingOutboxStore.removeAndMarkDelivered(appCtx, scope, chatId, messageId, recordReceipt = !readReceipt)
                if (!readReceipt) {
                    AnonBackgroundSyncScheduler.emitDelivered(DeliveredMessageNotice(scope, chatId, messageId))
                }
            } else {
                PendingOutboxStore.markAttempt(appCtx, scope, chatId, messageId, err ?: "ws_delivery_failed")
                AnonBackgroundSyncScheduler.enqueueImmediate(appCtx)
            }
        }
    }

    fun flushPendingOutboxNow(context: Context, forceHttp: Boolean = false) {
        val appCtx = context.applicationContext
        if (!com.anongram.app.features.settings.dev.data.DevModeStore.isNetworkEnabled()) return
        if (forceHttp) {
            outboxForceHttp.set(true)
        }
        if (!outboxFlushInFlight.compareAndSet(false, true)) {
            outboxFlushPending.set(true)
            return
        }
        syncScope.launch {
            try {
                do {
                    outboxFlushPending.set(false)
                    flushPendingOutboxForActiveAccount(appCtx)
                    syncSavedMessages(appCtx)
                } while (outboxFlushPending.get())
            } finally {
                outboxFlushInFlight.set(false)
                if (outboxFlushPending.getAndSet(false)) {
                    flushPendingOutboxNow(appCtx)
                }
            }
        }
    }

    suspend fun flushPendingOutboxForActiveAccount(context: Context, onlyReadReceipts: Boolean = false) {
        outboxFlushMutex.withLock {
            val appCtx = context.applicationContext
            val creds = loadCredentials(appCtx) ?: return
            val accountScope = AnonGramEncryptedDb.normalizeScope(creds.publicId)
            val items = PendingOutboxStore.listForAccount(appCtx, accountScope)
            if (items.isEmpty()) return
            if (onlyReadReceipts && (!AnonGramEncryptedDb.isUnlocked() ||
                    AnonGramEncryptedDb.activeAccountScope != accountScope)) return
            val siblingTargets = if (onlyReadReceipts) emptyList() else linkedDevices.getSiblingTargets(appCtx)
            val wsReady = isWsReady()
            val forceHttp = onlyReadReceipts || outboxForceHttp.getAndSet(false)
            var anyDeferred = false
            for (item in items) {
                val body = runCatching { JSONObject(item.baseBodyJson) }.getOrNull() ?: continue
                val readReceipt = body.optString("kind") == NotificationReadReceipts.KIND
                if (onlyReadReceipts && !readReceipt) continue
                if (item.chatId == "0") {
                    // Saved v2 replays the durable SQLCipher state; the old server-ACK outbox
                    // must not bypass it or discard a newer revision.
                    if (AnonGramEncryptedDb.isUnlocked() && AnonGramEncryptedDb.activeAccountScope == accountScope)
                        PendingOutboxStore.removeAndMarkDelivered(appCtx, accountScope, "0", item.messageId, recordReceipt = false)
                    continue
                }
                if (body.optBoolean("_needsMediaUpload", false)) {
                    val prepared = media.preparePendingOutboxBodyForSend(appCtx, body)
                    if (!prepared) {
                        PendingOutboxStore.markAttempt(appCtx, accountScope, item.chatId, item.messageId, "media_upload_pending")
                        anyDeferred = true
                        continue
                    }
                    PendingOutboxStore.enqueue(appCtx, item.copy(baseBodyJson = body.toString()))
                }
                val peerId = item.peerPublicId?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
                val route = body.optString("_deliveryRoute")
                body.remove("_deliveryRoute")
                if (route == "own" || route == "peer") {
                    val recipient = peerId ?: creds.publicId
                    val targets = if (route == "own") siblingTargets else getPeerTargets(appCtx, recipient)
                    if (route == "own" && targets.isEmpty() && linkedDevices.hasFreshSiblingSnapshot() &&
                        !body.has("_sealedCommand")) {
                        PendingOutboxStore.removeAndMarkDelivered(appCtx, accountScope, item.chatId, item.messageId, recordReceipt = false)
                        continue
                    }
                    val persistedFrame = body.optJSONObject("_sealedCommand")
                    val frame = persistedFrame ?: buildFrame(
                        recipient, if (route == "own") "anongram/md-sync/v1" else "anongram/p2p-sync/v1",
                        targets, body, appCtx, creds.publicId
                    )
                    if (frame == null) {
                        anyDeferred = true
                        continue
                    }
                    if (persistedFrame == null) {
                        val stored = JSONObject(body.toString()).put("_deliveryRoute", route).put("_sealedCommand", frame)
                        PendingOutboxStore.enqueue(appCtx, item.copy(baseBodyJson = stored.toString()))
                    }
                    val client = currentClient()
                    if (wsReady && !forceHttp && item.attemptCount == 0 && client != null) {
                        val ticket = when {
                            readReceipt -> "${NotificationReadReceipts.KIND}|${frame.optJSONArray("wraps")?.length() ?: 0}"
                            route == "own" -> "sib_only"
                            else -> "peer"
                        }
                        client.enqueueJson(frame, trackingId = "$accountScope|${item.chatId}|${item.messageId}|$ticket")
                        PendingOutboxStore.markAttempt(appCtx, accountScope, item.chatId, item.messageId, "ws_sent_awaiting_ack")
                    } else if (sendOverHttp(appCtx, creds, frame, readReceipt)) {
                        PendingOutboxStore.removeAndMarkDelivered(appCtx, accountScope, item.chatId, item.messageId, recordReceipt = false)
                    } else {
                        PendingOutboxStore.markAttempt(appCtx, accountScope, item.chatId, item.messageId, "http_relay_failed")
                        anyDeferred = true
                    }
                    continue
                }
                val preferWs = wsReady && !forceHttp && item.attemptCount == 0
                if (siblingTargets.isNotEmpty()) {
                    val track = if (peerId == null) "${accountScope}|${item.chatId}|${item.messageId}|sib_only" else null
                    if (preferWs) {
                        sendOverWebSocket(creds.publicId, "anongram/md-sync/v1", siblingTargets, body, track)

                    } else {
                        val frame = buildFrame(creds.publicId, "anongram/md-sync/v1", siblingTargets, body, null, null)
                        if (frame != null) {
                            val ok = sendOverHttp(appCtx, creds, frame, false)
                            if (ok && peerId == null) {
                                PendingOutboxStore.removeAndMarkDelivered(appCtx, accountScope, item.chatId, item.messageId, recordReceipt = true)
                                AnonBackgroundSyncScheduler.emitDelivered(DeliveredMessageNotice(accountScope, item.chatId, item.messageId))
                            } else if (!ok && peerId == null) {
                                PendingOutboxStore.markAttempt(appCtx, accountScope, item.chatId, item.messageId, "http_relay_failed")
                                anyDeferred = true
                            }
                        } else {
                            anyDeferred = true
                        }
                    }
                }
                if (peerId != null) {
                    val pTargets = getPeerTargets(appCtx, peerId)
                    if (pTargets.isNotEmpty()) {
                        if (preferWs) {
                            sendOverWebSocket(
                                peerId, "anongram/p2p-sync/v1", pTargets, body,
                                "${accountScope}|${item.chatId}|${item.messageId}|peer"
                            )
                            PendingOutboxStore.markAttempt(appCtx, accountScope, item.chatId, item.messageId, "ws_sent_awaiting_ack")
                        } else {
                            val frame = buildFrame(peerId, "anongram/p2p-sync/v1", pTargets, body, null, null)
                            if (frame != null && sendOverHttp(appCtx, creds, frame, false)) {
                                PendingOutboxStore.removeAndMarkDelivered(appCtx, accountScope, item.chatId, item.messageId, recordReceipt = true)
                                AnonBackgroundSyncScheduler.emitDelivered(DeliveredMessageNotice(accountScope, item.chatId, item.messageId))
                            } else {
                                PendingOutboxStore.markAttempt(appCtx, accountScope, item.chatId, item.messageId, "http_relay_failed")
                                anyDeferred = true
                            }
                        }
                    } else {
                        PendingOutboxStore.markAttempt(appCtx, accountScope, item.chatId, item.messageId, "peer_devices_unavailable")
                        anyDeferred = true
                    }
                } else if (siblingTargets.isEmpty()) {
                    if (item.chatId == "0" && !linkedDevices.hasFreshSiblingSnapshot()) {
                        PendingOutboxStore.markAttempt(appCtx, accountScope, item.chatId, item.messageId, "own_devices_unavailable")
                        anyDeferred = true
                        continue
                    }
                    PendingOutboxStore.removeAndMarkDelivered(appCtx, accountScope, item.chatId, item.messageId, recordReceipt = true)
                    AnonBackgroundSyncScheduler.emitDelivered(DeliveredMessageNotice(accountScope, item.chatId, item.messageId))
                }
            }
            if (anyDeferred && !onlyReadReceipts) {
                AnonBackgroundSyncScheduler.enqueueImmediate(appCtx)
            }
        }
    }

    fun scheduleOutboxHttpFallback(
        ctx: Context,
        accountScope: String,
        chatId: String,
        messageId: String
    ) {
        syncScope.launch {
            kotlinx.coroutines.delay(650L)
            val stillPending = PendingOutboxStore.listForAccount(ctx, accountScope)
                .any { it.chatId == chatId && it.messageId == messageId }
            if (stillPending && com.anongram.app.features.settings.dev.data.DevModeStore.isNetworkEnabled()) {
                currentClient()?.notifyNetworkAvailable()
                flushPendingOutboxNow(ctx, forceHttp = true)
            }
        }
    }
}
