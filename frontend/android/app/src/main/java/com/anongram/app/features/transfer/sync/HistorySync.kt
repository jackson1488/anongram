package com.anongram.app.features.transfer.sync

import android.content.Context
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.core.db.schema.chats.ChatsDbDao
import com.anongram.app.core.db.schema.chats.PersistedChatMeta
import com.anongram.app.features.auth.data.transfer.DeviceLinkCoordinator
import com.anongram.app.features.chats.group.data.DbGroupRepository
import com.anongram.app.features.chats.messages.domain.ChatMessage
import com.anongram.app.features.chats.saved.data.SavedSyncEvent
import com.anongram.app.features.chats.saved.data.SavedSyncJournal
import com.anongram.app.features.transfer.RelayWsSyncClient
import com.anongram.app.features.transfer.TransferArchiveSerializer
import com.anongram.app.features.transfer.TransferChatFilter
import kotlinx.coroutines.sync.Mutex
import org.json.JSONArray
import org.json.JSONObject

/** Syncs Saved revisions and serves paged history to verified linked devices. */
internal class HistorySync(
    private val directory: DeviceDirectory,
    private val relayFrames: RelayFrames,
    private val linkedDeviceSync: LinkedDeviceSync,
    private val outgoingMedia: OutgoingMedia,
    private val incomingMessages: IncomingMessages,
    private val currentClient: () -> RelayWsSyncClient?
) {
    private val savedFlushMutex = Mutex()

    private fun isWsReady(): Boolean = currentClient()?.isAuthed?.value == true

    /**
     * Reconcile current private Saved state with every verified linked device. The source rows
     * are themselves the operation journal; no server acknowledgement or 500-message outbox
     * eviction can discard an undelivered revision. A new device has no receipts and therefore
     * receives the full history, including old edits, tombstones and pin state.
     *
     * Returns whether work remains, for the ordinary background retry scheduler.
     */
    internal suspend fun syncSavedMessages(context: Context): Boolean {
        val ctx = context.applicationContext
        if (!AnonGramEncryptedDb.isUnlocked()) return false
        if (!com.anongram.app.features.settings.dev.data.DevModeStore.isNetworkEnabled(ctx)) return true
        if (!savedFlushMutex.tryLock()) return true
        try {
            val creds = directory.loadCredentials(ctx) ?: return false
            val scope = AnonGramEncryptedDb.normalizeScope(creds.publicId)
            val db = AnonGramEncryptedDb.getDbOrNull() ?: return false
            val scopeEvent = AnonGramEncryptedDb.scopeStateFlow.value
            fun stillActive(): Boolean = AnonGramEncryptedDb.scopeStateFlow.value == scopeEvent &&
                scope == AnonGramEncryptedDb.activeAccountScope && AnonGramEncryptedDb.getDbOrNull() === db &&
                directory.loadCredentials(ctx) == creds
            if (!stillActive()) return false
            if (com.anongram.app.features.auth.registration.data.PendingRegistrationSyncManager.isPending(ctx,creds.publicId)) return true
            val targets = linkedDeviceSync.getSiblingTargets(ctx)
            if (!stillActive() || !linkedDeviceSync.hasFreshSiblingSnapshot()) return true
            val journal = SavedSyncJournal(db)
            journal.retainDevices(targets.map { it.first }.toSet())
            if (targets.isEmpty()) return false

            var budget = 32
            val clearBefore = ChatsDbDao.getChatClearedBefore("0")
            // Repair a process death after committing a tombstone but before shredding rows.
            if (clearBefore > 0L && ChatsDbDao.hasSavedMessagesBefore(clearBefore)) ChatsDbDao.deleteMessagesUpTo("0",clearBefore)
            val deletedIds = ChatsDbDao.savedDeletedIds()
            for (id in deletedIds) {
                if (!stillActive()) return false
                if (ChatsDbDao.hasMessageInChat("0",id)) ChatsDbDao.markMessageDeleted(id)
            }
            journal.pruneObsoleteMessages()
            suspend fun sendCommand(command: JSONObject, message: ChatMessage? = null) {
                val event = SavedSyncEvent.fromCommand(command) ?: return
                for (target in targets) {
                    if (budget <= 0 || !stillActive()) return
                    if (!journal.isDue(target.first,event,System.currentTimeMillis())) continue
                    budget--
                    val body = JSONObject(command.toString()).put("savedSyncV2",true)
                    if (message != null) {
                        if (ChatsDbDao.isMessageDeletedTombstone("0",message.id) ||
                            message.epochMs <= ChatsDbDao.getChatClearedBefore("0") ||
                            ChatsDbDao.savedRevision(message.id) != (message.savedUpdatedAt to message.savedUpdateId)) continue
                        // A distinct relay blob per recipient is intentional: the server's
                        // media ACK is per ACCOUNT, not per device. Sharing a one-ACK blob
                        // across our own devices would allow the first one to delete it.
                        val mediaRelay = JSONArray()
                        val mediaBlobs = JSONArray()
                        val attached = outgoingMedia.attachSavedMedia(
                            ctx, creds, message, mediaRelay, mediaBlobs, ::stillActive
                        )
                        if (mediaRelay.length() > 0) body.put("mediaRelay",mediaRelay)
                        if (mediaBlobs.length() > 0) body.put("mediaBlobs",mediaBlobs)
                        body.put("savedMediaComplete",attached)
                        if (!stillActive() || ChatsDbDao.isMessageDeletedTombstone("0",message.id) ||
                            message.epochMs <= ChatsDbDao.getChatClearedBefore("0") ||
                            ChatsDbDao.savedRevision(message.id) != (message.savedUpdatedAt to message.savedUpdateId)) continue
                        if (attached) {
                            com.anongram.app.features.chats.media.MediaUploadTracker.completeMessageUploads(message.id)
                        }
                    }
                    if (!stillActive()) return
                    val frame = relayFrames.buildMultiEnvelopeFrame(creds.publicId,"anongram/md-sync/v1",listOf(target),body,
                        context = ctx, expectedSender = creds.publicId)
                    if (!stillActive()) return
                    journal.recordAttempt(target.first,event,System.currentTimeMillis())
                    if (frame != null) {
                        val client = currentClient()
                        if (client != null && isWsReady()) {
                            client.enqueueJson(frame)
                            kotlinx.coroutines.delay(100L)
                        } else {
                            relayFrames.sendEnvelopeHttpFallback(ctx,creds,frame)
                        }
                    }
                }
            }
            if (clearBefore > 0L) sendCommand(JSONObject().put("kind","chat_clear").put("chatId","0")
                .put("beforeEpochMs",clearBefore))
            for (id in deletedIds) {
                if (budget <= 0 || !stillActive()) break
                sendCommand(JSONObject().put("kind","chat_msg_delete").put("chatId","0").put("messageId",id))
            }
            val stamp = ChatsDbDao.savedPinStamp()
            val pins = ChatsDbDao.loadPinnedMessageIds("0")
            if (stamp.first > 0L || pins.isNotEmpty()) sendCommand(JSONObject().put("kind","chat_pin_sync").put("chatId","0")
                .put("updatedAtMs",stamp.first).put("savedPinDevice",stamp.second).put("pinnedIds",JSONArray(pins)))
            val meta = ChatsDbDao.loadAllChatMeta()["0"] ?: PersistedChatMeta(
                chatId="0",title="",chatType="direct",fingerprint="0x0000…SAVED",lastPreview="",lastTs=0L,
                unreadCount=0,isPinned=true,isArchived=false,mutedUntilMs=null
            )
            var before: ChatMessage? = null
            while (budget > 0 && stillActive()) {
                val page = ChatsDbDao.loadMessagesPage("0",before,64)
                if (page.isEmpty()) break
                for (message in page.asReversed()) {
                    if (budget <= 0 || !stillActive()) break
                    sendCommand(syncItem(meta,message),message)
                }
                if (page.size < 64) break
                before = page.first()
            }
            return stillActive() && (budget <= 0 || journal.hasPending())
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (_: Exception) {
            return true
        } finally { savedFlushMutex.unlock() }
    }

    /** Apply only to account-local Saved state. No application receipt until the DB has the
     * revision (or a later revision/tombstone) and the actual media bytes, not just its URI. */
    fun applySavedSyncCommand(context: Context, body: JSONObject, myPublicId: String): Boolean {
        return when (body.optString("kind")) {
            "chat_msg_upsert" -> {
                val message = body.optJSONObject("msg") ?: return false
                val id = message.optString("id")
                val epochMs = message.optLong("epochMs")
                val payloadRaw = message.optString("payloadRaw","{}")
                val payload = runCatching { JSONObject(payloadRaw) }.getOrNull() ?: return false
                val incoming = payload.optLong("savedUpdatedAt") to payload.optString("savedUpdateId")
                if (ChatsDbDao.isMessageDeletedTombstone("0",id) || epochMs <= ChatsDbDao.getChatClearedBefore("0")) return true
                incomingMessages.applyIncomingMessageUpsert(context,body,true,myPublicId)
                val current = ChatsDbDao.savedRevision(id)
                if (!ChatsDbDao.hasMessageInChat("0",id) || !SavedSyncEvent.isAtLeast(current,incoming)) return false
                if (current != incoming) return true
                val decoded = ChatsDbDao.decodeMessage(id,message.optString("direction","OUTGOING"),
                    message.optString("text"),message.optString("replyToId").ifBlank { null },
                    message.optInt("statusOrd",1),payloadRaw,epochMs,message.optBoolean("isEdited"))
                outgoingMedia.hasAllLocalMedia(decoded.attachment)
            }
            "chat_msg_delete" -> {
                val id = body.optString("messageId")
                ChatsDbDao.markMessageDeletedTombstone("0",id)
                if (ChatsDbDao.hasMessageInChat("0",id)) ChatsDbDao.markMessageDeleted(id)
                ChatsDbDao.notifyChatUpdated("0")
                ChatsDbDao.isMessageDeletedTombstone("0",id) && !ChatsDbDao.hasMessageInChat("0",id)
            }
            "chat_clear" -> {
                val before = body.optLong("beforeEpochMs")
                ChatsDbDao.markChatClearedBefore("0",before)
                ChatsDbDao.deleteMessagesUpTo("0",before)
                ChatsDbDao.notifyChatUpdated("0")
                ChatsDbDao.getChatClearedBefore("0") >= before && !ChatsDbDao.hasSavedMessagesBefore(before)
            }
            "chat_pin_sync" -> {
                val arr = body.optJSONArray("pinnedIds") ?: return false
                val ids = (0 until arr.length()).mapNotNull { arr.optString(it).takeIf(String::isNotBlank) }
                ChatsDbDao.applySavedPins(body.optLong("updatedAtMs"),body.optString("savedPinDevice"),ids)
            }
            else -> false
        }
    }

    suspend fun serveHistoryGapToLinkedDevice(
        context: Context,
        creds: RelayWsSyncClient.Credentials,
        requesterDeviceId: String,
        sinceEpochMs: Long
    ) {
        if (!AnonGramEncryptedDb.isUnlocked()) return
        val targets = linkedDeviceSync.getSiblingTargets(context).filter { it.first.equals(requesterDeviceId, ignoreCase = true) }
        if (targets.isEmpty()) return
        // Досылаем актуальные настройки архива и снимок Чёрного списка при catch-up
        com.anongram.app.features.chats.archive.ArchiveSettingsStore.ensureInitialized(context)
        val archCfg = com.anongram.app.features.chats.archive.ArchiveSettingsStore.state.value
        linkedDeviceSync.publishArchiveSettingsSync(
            context = context,
            keepChatsArchived = archCfg.keepChatsArchived,
            autoArchiveUnknown = archCfg.autoArchiveUnknown,
            updatedAtMs = archCfg.updatedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
            targetDeviceId = requesterDeviceId
        )
        linkedDeviceSync.publishBlacklistSnapshotToDevice(context, requesterDeviceId)
        val asOf = System.currentTimeMillis()
        val allChats = ChatsDbDao.loadAllChatMeta()
        suspend fun send(body: JSONObject): Boolean {
            if (directory.loadCredentials(context) != creds || !AnonGramEncryptedDb.isUnlocked()) return false
            val allowed = linkedDeviceSync.getSiblingTargets(context).filter { it.first == requesterDeviceId }
            if (allowed.isEmpty()) return false
            val frame = relayFrames.buildMultiEnvelopeFrame(creds.publicId,"anongram/md-sync/v1",allowed,body,
                context = context, expectedSender = creds.publicId) ?: return false
            val client = currentClient()
            if (client != null && isWsReady()) {
                client.enqueueJson(frame)
                kotlinx.coroutines.delay(300)
                return true
            }
            return relayFrames.sendEnvelopeHttpFallback(context,creds,frame)
        }
        val device = DeviceLinkCoordinator.fetchDevicesSnapshot(context).getOrNull()?.devices
            ?.firstOrNull { it.deviceIdHex.equals(requesterDeviceId,true) && !it.revoked } ?: return
        val savedClear = ChatsDbDao.getChatClearedBefore("0")
        if (savedClear > 0L && !send(JSONObject().put("kind","chat_clear").put("chatId","0").put("beforeEpochMs",savedClear))) return
        for (chunk in ChatsDbDao.savedDeletedIds().chunked(64)) {
            if (!send(JSONObject().put("kind","saved_tombstones_v1").put("ids",JSONArray(chunk)))) return
        }
        val savedPinStamp = ChatsDbDao.savedPinStamp()
        if (!send(JSONObject().put("kind","chat_pin_sync").put("chatId","0")
                .put("updatedAtMs",savedPinStamp.first).put("savedPinDevice",savedPinStamp.second)
                .put("pinnedIds",JSONArray(ChatsDbDao.loadPinnedMessageIds("0"))))) return
        for ((chatId,meta) in allChats.entries.sortedByDescending { it.value.lastTs }) {
            if (chatId != "0" && (com.anongram.app.features.chats.group.data.DbGroupRepository.groupsFlow.value[chatId]?.deliveryDevices == "MASTER_ONLY" ||
                !TransferChatFilter.isTransferEligible(meta,device.acceptSecretChats) ||
                com.anongram.app.features.devai.DevAiChatEngine.isDevSession(chatId))) continue
            var before: ChatMessage? = null
            while (true) {
                if (directory.loadCredentials(context) != creds || !AnonGramEncryptedDb.isUnlocked()) return
                val page = ChatsDbDao.loadMessagesPage(chatId,before,32)
                if (page.isEmpty()) break
                var items = JSONArray()
                var bytes = 0
                for (msg in page.asReversed()) {
                    if (msg.epochMs < sinceEpochMs) break
                    val item = syncItem(meta,msg)
                    val size = item.toString().toByteArray().size
                    if (size > 340000) { if (chatId == "0") continue else return }
                    if (bytes + size > 340000) {
                        if (!send(JSONObject().put("kind","history_page_v1").put("items",items))) return
                        items = JSONArray()
                        bytes = 0
                    }
                    items.put(item)
                    bytes += size
                }
                if (items.length() > 0 && !send(JSONObject().put("kind","history_page_v1").put("items",items))) return
                before = page.first()
                if (page.size < 32 || before.epochMs < sinceEpochMs) break
            }
        }
        send(JSONObject().put("kind","history_complete_v1").put("asOf",asOf))
    }

    fun syncItem(meta: PersistedChatMeta, message: ChatMessage): JSONObject {
        val msg = message.copy(forwardedFrom = null)
        return JSONObject().apply {
            put("kind","chat_msg_upsert")
            put("chatId",meta.chatId)
            if (meta.chatType.startsWith("group")) put("groupId",meta.chatId)
            put("msg",JSONObject().apply {
                put("id",msg.id)
                put("text",msg.text)
                put("direction",msg.direction.name)
                put("statusOrd",msg.status.ordinal)
                put("epochMs",msg.epochMs)
                put("isEdited",msg.isEdited)
                put("replyToId",msg.replyToId.orEmpty())
                put("payloadRaw",ChatsDbDao.encodeMessagePayload(msg, includeSavedOrigin = meta.chatId == "0"))
            })
            put("chatMeta",JSONObject().apply {
                put("title",meta.title)
                put("chatType",meta.chatType)
                put("fingerprint",meta.fingerprint)
                put("lastPreview",meta.lastPreview)
                put("lastTs",meta.lastTs)
                put("isPinned",meta.isPinned)
                put("isArchived",meta.isArchived)
                put("avatarUri",TransferArchiveSerializer.portableAvatar(meta.avatarUri))
            })
        }
    }
}
