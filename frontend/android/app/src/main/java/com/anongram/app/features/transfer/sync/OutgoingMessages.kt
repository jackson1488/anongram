package com.anongram.app.features.transfer.sync

import android.content.Context
import android.util.LruCache
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.core.db.schema.chats.ChatsDbDao
import com.anongram.app.core.db.schema.chats.PersistedChatMeta
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import com.anongram.app.features.chats.group.crypto.GroupRosterTrust
import com.anongram.app.features.chats.group.data.DbGroupRepository
import com.anongram.app.features.chats.messages.domain.ChatMessage
import com.anongram.app.features.chats.messages.domain.MessageDirection
import com.anongram.app.features.transfer.AnonBackgroundSyncScheduler
import com.anongram.app.features.transfer.DeliveredMessageNotice
import com.anongram.app.features.transfer.PendingMediaUploadStore
import com.anongram.app.features.transfer.PendingOutboxStore
import com.anongram.app.features.transfer.RelayWsSyncClient
import com.anongram.app.features.transfer.TransferArchiveSerializer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/** Composes message changes and routes them to peers, groups or the durable outbox. */
internal class OutgoingMessages(
    private val syncScope: CoroutineScope,
    private val directory: DeviceDirectory,
    private val relayFrames: RelayFrames,
    private val linkedDeviceSync: LinkedDeviceSync,
    private val outgoingMedia: OutgoingMedia,
    private val groupSender: GroupMessageSender,
    private val outbox: RelayOutbox,
    private val recentMessageCache: LruCache<String, Boolean>,
    private val currentClient: () -> RelayWsSyncClient?,
    private val currentContext: () -> Context?
) {
    fun publishMessageUpsert(chatId: String, message: ChatMessage, forceRetry: Boolean = false) {
        if (chatId.startsWith("otp_") || com.anongram.app.features.devai.DevAiChatEngine.isDevSession(chatId)) return
        val ctx = currentContext() ?: AnonGramEncryptedDb.getAppContextOrNull() ?: return
        if (chatId == "0") {
            // A Saved note is committed locally; sibling delivery is independently tracked
            // by the SQLCipher revision journal, never the server ACK or an in-memory cache.
            syncScope.launch {
                val scope = AnonGramEncryptedDb.activeAccountScope
                if (AnonGramEncryptedDb.isUnlocked() && ChatsDbDao.hasMessageInChat("0",message.id)) {
                    val current = ChatsDbDao.savedRevision(message.id)
                    if (current == (message.savedUpdatedAt to message.savedUpdateId) &&
                        ChatsDbDao.markSavedCommitted(message.id,current)) {
                        AnonBackgroundSyncScheduler.emitDelivered(DeliveredMessageNotice(scope,"0",message.id))
                    }
                }
                outbox.flushPendingOutboxNow(ctx)
                AnonBackgroundSyncScheduler.enqueueImmediate(ctx)
            }
            return
        }
        val dedupKey = "${chatId}|${message.id}|${message.isEdited}|${message.text.hashCode()}|${message.attachment?.hashCode() ?: 0}" + if (chatId == "0") "|${message.savedUpdateId}|${message.savedTags.hashCode()}|${message.savedOrigin.hashCode()}|${message.reactions.hashCode()}" else ""
        if (!forceRetry && recentMessageCache.get(dedupKey) == true) return
        recentMessageCache.put(dedupKey, true)

        syncScope.launch {
            if (com.anongram.app.features.chats.media.MediaUploadTracker.isMessageCancelled(message.id)) {
                recentMessageCache.remove(dedupKey)
                val cancelScope = directory.loadCredentials(ctx)?.publicId
                    ?.let { AnonGramEncryptedDb.normalizeScope(it) }
                    ?: AnonGramEncryptedDb.activeAccountScope
                PendingOutboxStore.removeAndMarkDelivered(
                    context = ctx,
                    rawAccountScope = cancelScope,
                    chatId = chatId,
                    messageId = message.id,
                    recordReceipt = false
                )
                return@launch
            }
            val job = coroutineContext[kotlinx.coroutines.Job]
            com.anongram.app.features.chats.media.MediaUploadTracker.attachUploadJob(message.id, job)
            try {
            val creds = directory.loadCredentials(ctx) ?: return@launch
            val accountScope = AnonGramEncryptedDb.normalizeScope(creds.publicId)
            val meta = ChatsDbDao.loadAllChatMeta()[chatId]
            val peerPublicId = resolvePeerPublicId(chatId, meta, creds.publicId)
            val activeGroup = com.anongram.app.features.chats.group.data.DbGroupRepository.groupsFlow.value[chatId]
            val roster = activeGroup?.let(GroupRosterTrust::current)
            if (activeGroup != null && roster?.key(creds.publicId, creds.deviceId) == null) return@launch
            val siblingTargets = if (activeGroup != null) emptyList() else linkedDeviceSync.getSiblingTargets(ctx)
            val peerTargets = if (peerPublicId != null) directory.getPeerTargets(ctx, peerPublicId) else emptyList()

            val sanitizedMsg = if (message.forwardedFrom != null) {
                message.copy(forwardedFrom = null)
            } else {
                message
            }
            val payloadJson = ChatsDbDao.encodeMessagePayload(sanitizedMsg, includeSavedOrigin = chatId == "0")

            val baseBody = JSONObject().apply {
                put("kind", "chat_msg_upsert")
                put("chatId", chatId)
                if (meta?.chatType?.startsWith("group", ignoreCase = true) == true ||
                    com.anongram.app.features.chats.group.data.DbGroupRepository.groupsFlow.value.containsKey(chatId)
                ) {
                    put("groupId", chatId)
                }
                put("senderMeta", relayFrames.buildSenderMetaJson(ctx, creds))
                if (meta != null) {
                    put("chatMeta", JSONObject().apply {
                        put("title", meta.title)
                        put("chatType", meta.chatType)
                        put("fingerprint", meta.fingerprint)
                        put("lastPreview", meta.lastPreview)
                        put("lastTs", meta.lastTs)
                        put("avatarUri",TransferArchiveSerializer.portableAvatar(meta.avatarUri))
                        put("isPinned", meta.isPinned)
                        put("isArchived", meta.isArchived)
                    })
                }
                put("msg", JSONObject().apply {
                    put("id", sanitizedMsg.id)
                    put("direction", sanitizedMsg.direction.name)
                    put("text", sanitizedMsg.text)
                    put("epochMs", sanitizedMsg.epochMs)
                    put("statusOrd", sanitizedMsg.status.ordinal)
                    sanitizedMsg.replyToId?.let { put("replyToId", it) }
                    put("isEdited", sanitizedMsg.isEdited)
                    put("payloadRaw", payloadJson)
                })
            }

            val isOutgoing = sanitizedMsg.direction == MessageDirection.OUTGOING
            val needsOutbox = isOutgoing && (!sanitizedMsg.isEdited || chatId == "0") && (peerPublicId != null || siblingTargets.isNotEmpty() || (chatId == "0" && !linkedDeviceSync.hasFreshSiblingSnapshot()))
            val hasMediaAttachments = outgoingMedia.hasMedia(sanitizedMsg.attachment)
            if (needsOutbox && hasMediaAttachments) {
                baseBody.put("_needsMediaUpload", true)
                PendingOutboxStore.enqueue(
                    ctx,
                    PendingOutboxStore.PendingOutboxItem(
                        accountScope = accountScope,
                        senderPublicId = creds.publicId,
                        chatId = chatId,
                        messageId = sanitizedMsg.id,
                        peerPublicId = peerPublicId,
                        baseBodyJson = baseBody.toString(),
                        createdAtMs = sanitizedMsg.epochMs
                    )
                )
            }

            val mediaBlobs = JSONArray()
            val mediaRelay = JSONArray()
            val groupTargetCount = roster?.let { verified ->
                verified.memberIds().sumOf { id -> verified.devices(id)?.length() ?: 0 } - 1
            } ?: 0
            val expectedAcks = (siblingTargets.size + peerTargets.size + groupTargetCount).coerceAtLeast(1)
            val allMediaAttached = outgoingMedia.attachInitialMedia(
                ctx = ctx,
                creds = creds,
                message = sanitizedMsg,
                expectedAcks = expectedAcks,
                mediaRelay = mediaRelay,
                mediaBlobs = mediaBlobs
            )
            if (com.anongram.app.features.chats.media.MediaUploadTracker.isMessageCancelled(sanitizedMsg.id)) {
                recentMessageCache.remove(dedupKey)
                PendingOutboxStore.removeAndMarkDelivered(
                    context = ctx,
                    rawAccountScope = accountScope,
                    chatId = chatId,
                    messageId = sanitizedMsg.id,
                    recordReceipt = false
                )
                PendingMediaUploadStore.removeByMessageIdAndCleanup(ctx, sanitizedMsg.id)
                com.anongram.app.features.chats.media.MediaUploadTracker.completeMessageUploads(sanitizedMsg.id)
                return@launch
            }
            if (allMediaAttached) {
                PendingMediaUploadStore.removeByMessageIdAndCleanup(ctx, sanitizedMsg.id)
                com.anongram.app.features.chats.media.MediaUploadTracker.completeMessageUploads(sanitizedMsg.id)
            } else {
                com.anongram.app.features.chats.media.MediaUploadTracker.markMessageWaitingForNetwork(sanitizedMsg.id)
            }

            if (mediaRelay.length() > 0) {
                baseBody.put("mediaRelay", mediaRelay)
            }
            if (mediaBlobs.length() > 0) {
                baseBody.put("mediaBlobs", mediaBlobs)
            }
            if (allMediaAttached) {
                baseBody.remove("_needsMediaUpload")
            } else {
                baseBody.put("_needsMediaUpload", true)
            }

            if (needsOutbox) {
                PendingOutboxStore.enqueue(
                    ctx,
                    PendingOutboxStore.PendingOutboxItem(
                        accountScope = accountScope,
                        senderPublicId = creds.publicId,
                        chatId = chatId,
                        messageId = sanitizedMsg.id,
                        peerPublicId = peerPublicId,
                        baseBodyJson = baseBody.toString(),
                        createdAtMs = sanitizedMsg.epochMs
                    )
                )
            } else if (isOutgoing && peerPublicId == null && siblingTargets.isEmpty()) {
                AnonBackgroundSyncScheduler.emitDelivered(DeliveredMessageNotice(accountScope, chatId, sanitizedMsg.id))
            }

            if (!allMediaAttached) {
                recentMessageCache.remove(dedupKey)
                if (needsOutbox) AnonBackgroundSyncScheduler.enqueueImmediate(ctx)
                return@launch
            }

            val clientAuthed = currentClient()?.isAuthed?.value == true
            val regPending = com.anongram.app.features.auth.registration.data.PendingRegistrationSyncManager
                .isPending(ctx, creds.publicId)

            if (regPending || !com.anongram.app.features.settings.dev.data.DevModeStore.isNetworkEnabled()) {
                if (needsOutbox) AnonBackgroundSyncScheduler.enqueueImmediate(ctx)
                return@launch
            }

            if (activeGroup != null && isOutgoing) {
                groupSender.sendGroupJsonBody(ctx, chatId, baseBody, sanitizedMsg.id.takeUnless { sanitizedMsg.isEdited }.orEmpty())
                return@launch
            }

            if (!clientAuthed) {
                if (needsOutbox) {
                    outbox.flushPendingOutboxNow(ctx, forceHttp = true)
                    AnonBackgroundSyncScheduler.enqueueImmediate(ctx)
                }
                return@launch
            }

            if (siblingTargets.isNotEmpty()) {
                val trackSib = if (isOutgoing && peerPublicId == null) "${accountScope}|${chatId}|${sanitizedMsg.id}|sib_only" else null
                relayFrames.sealAndSend(
                    recipientPublicId = creds.publicId,
                    aadPrefix = "anongram/md-sync/v1",
                    targets = siblingTargets,
                    body = baseBody,
                    trackingId = trackSib
                )
                if (trackSib != null) {
                    syncScope.launch {
                        kotlinx.coroutines.delay(650L)
                        val stillPending = PendingOutboxStore.listForAccount(ctx, accountScope)
                            .any { it.chatId == chatId && it.messageId == sanitizedMsg.id }
                        if (stillPending && com.anongram.app.features.settings.dev.data.DevModeStore.isNetworkEnabled()) {
                            currentClient()?.notifyNetworkAvailable()
                            outbox.flushPendingOutboxNow(ctx, forceHttp = true)
                        }
                    }
                }
            }
            if (chatId == "0" && needsOutbox && siblingTargets.isEmpty()) {
                AnonBackgroundSyncScheduler.enqueueImmediate(ctx)
            }
            if (peerPublicId != null && isOutgoing) {
                if (peerTargets.isNotEmpty()) {
                    relayFrames.sealAndSend(
                        recipientPublicId = peerPublicId,
                        aadPrefix = "anongram/p2p-sync/v1",
                        targets = peerTargets,
                        body = baseBody,
                        trackingId = "${accountScope}|${chatId}|${sanitizedMsg.id}|peer"
                    )
                    syncScope.launch {
                        kotlinx.coroutines.delay(650L)
                        val stillPending = PendingOutboxStore.listForAccount(ctx, accountScope)
                            .any { it.chatId == chatId && it.messageId == sanitizedMsg.id }
                        if (stillPending && com.anongram.app.features.settings.dev.data.DevModeStore.isNetworkEnabled()) {
                            currentClient()?.notifyNetworkAvailable()
                            outbox.flushPendingOutboxNow(ctx, forceHttp = true)
                        }
                    }
                } else {
                    outbox.flushPendingOutboxNow(ctx, forceHttp = true)
                    AnonBackgroundSyncScheduler.enqueueImmediate(ctx)
                }
            }
            } finally {
                com.anongram.app.features.chats.media.MediaUploadTracker.detachUploadJob(message.id, job)
            }
        }
    }

    fun publishMessageDelete(chatId: String, messageId: String, forEveryone: Boolean = false) {
        if (chatId.startsWith("otp_")) return
        val ctx = currentContext() ?: AnonGramEncryptedDb.getAppContextOrNull() ?: return
        if (chatId == "0") {
            outbox.flushPendingOutboxNow(ctx)
            AnonBackgroundSyncScheduler.enqueueImmediate(ctx)
            return
        }
        val kind = if (forEveryone) "chat_msg_delete_everyone" else "chat_msg_delete"
        val body = JSONObject().apply {
            put("kind", kind)
            put("chatId", chatId)
            put("messageId", messageId)
        }
        syncScope.launch {
            dispatchSyncCommand(
                ctx = ctx,
                chatId = chatId,
                outboxId = "del_${messageId}",
                body = body,
                forEveryone = forEveryone,
                epochMs = System.currentTimeMillis()
            )
        }
    }

    fun publishChatClear(
        chatId: String,
        beforeEpochMs: Long = System.currentTimeMillis(),
        forEveryone: Boolean = false
    ) {
        if (chatId.startsWith("otp_")) return
        val ctx = currentContext() ?: AnonGramEncryptedDb.getAppContextOrNull() ?: return
        if (chatId == "0") {
            outbox.flushPendingOutboxNow(ctx)
            AnonBackgroundSyncScheduler.enqueueImmediate(ctx)
            return
        }
        val kind = if (forEveryone) "chat_clear_everyone" else "chat_clear"
        val body = JSONObject().apply {
            put("kind", kind)
            put("chatId", chatId)
            put("beforeEpochMs", beforeEpochMs)
        }
        syncScope.launch {
            dispatchSyncCommand(
                ctx = ctx,
                chatId = chatId,
                outboxId = "clr_${beforeEpochMs}",
                body = body,
                forEveryone = forEveryone,
                epochMs = beforeEpochMs
            )
        }
    }

    fun publishChatDelete(
        chatId: String,
        beforeEpochMs: Long = System.currentTimeMillis(),
        forEveryone: Boolean = false
    ) {
        if (chatId.startsWith("otp_")) return
        val ctx = currentContext() ?: AnonGramEncryptedDb.getAppContextOrNull() ?: return
        if (chatId == "0") {
            publishChatClear("0",beforeEpochMs,false)
            return
        }
        val kind = if (forEveryone) "chat_delete_everyone" else "chat_delete"
        val body = JSONObject().apply {
            put("kind", kind)
            put("chatId", chatId)
            put("beforeEpochMs", beforeEpochMs)
        }
        syncScope.launch {
            dispatchSyncCommand(
                ctx = ctx,
                chatId = chatId,
                outboxId = "cdel_${beforeEpochMs}",
                body = body,
                forEveryone = forEveryone,
                epochMs = beforeEpochMs
            )
        }
    }

    /**
     * E2EE-синхронизация закреплённых сообщений в чате между своими устройствами и (в личных чатах) собеседником.
     */
    fun publishChatPinSync(
        chatId: String,
        pinnedIds: List<String>,
        forPeer: Boolean = true,
        updatedAtMs: Long = System.currentTimeMillis()
    ) {
        val cleanChatId = chatId.trim()
        if (cleanChatId.isEmpty() || cleanChatId.startsWith("otp_")) return
        val ctx = currentContext() ?: AnonGramEncryptedDb.getAppContextOrNull() ?: return
        val deduped = pinnedIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val savedDevice = if (cleanChatId == "0") directory.loadCredentials(ctx)?.deviceId.orEmpty() else ""
        if (cleanChatId == "0") {
            ChatsDbDao.applySavedPins(updatedAtMs, savedDevice, deduped)
            outbox.flushPendingOutboxNow(ctx)
            AnonBackgroundSyncScheduler.enqueueImmediate(ctx)
            return
        }
        val body = JSONObject().apply {
            put("kind", "chat_pin_sync")
            put("chatId", cleanChatId)
            put("pinnedIds", JSONArray(deduped))
            put("updatedAtMs", updatedAtMs)
            if (cleanChatId == "0") put("savedPinDevice", savedDevice)
        }
        syncScope.launch {
            dispatchSyncCommand(
                ctx = ctx,
                chatId = cleanChatId,
                outboxId = "pin_${updatedAtMs}",
                body = body,
                forEveryone = forPeer && !cleanChatId.startsWith("group_") && cleanChatId != "0",
                epochMs = updatedAtMs
            )
        }
    }

    private suspend fun dispatchSyncCommand(
        ctx: Context,
        chatId: String,
        outboxId: String,
        body: JSONObject,
        forEveryone: Boolean,
        epochMs: Long
    ) {
        val creds = directory.loadCredentials(ctx) ?: return
        val accountScope = AnonGramEncryptedDb.normalizeScope(creds.publicId)
        val isGroup = com.anongram.app.features.chats.group.data.DbGroupRepository.groupsFlow.value.containsKey(chatId)
        if (isGroup && !body.has("groupId")) {
            body.put("groupId", chatId)
        }
        val meta = if (AnonGramEncryptedDb.isUnlocked()) ChatsDbDao.loadAllChatMeta()[chatId] else null
        val peerPublicId = if (forEveryone) resolvePeerPublicId(chatId, meta, creds.publicId) else null

        if (isGroup && forEveryone) {
            val group = com.anongram.app.features.chats.group.data.DbGroupRepository.groupsFlow.value[chatId]
            val canSend = when (body.optString("kind")) {
                "chat_delete_everyone" -> false
                "chat_clear_everyone" -> group?.let(GroupRosterTrust::current)?.body?.optString("ownerId") == creds.publicId
                else -> true
            }
            if (canSend) groupSender.sendGroupJsonBody(ctx, chatId, body)
        }

        val deliveries = buildList {
            if (peerPublicId != null) add("peer" to peerPublicId)
            if (!isGroup || com.anongram.app.features.chats.group.data.DbGroupRepository.groupsFlow.value[chatId]?.deliveryDevices != "MASTER_ONLY") {
                add("own" to null)
            }
        }
        for ((route, recipient) in deliveries) {
            val id = "${outboxId}_$route"
            PendingOutboxStore.enqueue(
                ctx,
                PendingOutboxStore.PendingOutboxItem(
                    accountScope = accountScope,
                    senderPublicId = creds.publicId,
                    chatId = chatId,
                    messageId = id,
                    peerPublicId = recipient,
                    baseBodyJson = JSONObject(body.toString()).put("_deliveryRoute", route).toString(),
                    createdAtMs = epochMs
                )
            )
            outbox.scheduleOutboxHttpFallback(ctx, accountScope, chatId, id)
        }
        outbox.flushPendingOutboxNow(ctx)
        AnonBackgroundSyncScheduler.enqueueImmediate(ctx)
    }

    fun resolvePeerPublicId(
        chatId: String,
        meta: PersistedChatMeta?,
        myPublicId: String
    ): String? {
        if (chatId == "0" || chatId.startsWith("dev_") || chatId.startsWith("otp_")) return null
        if (meta?.chatType?.startsWith("group", ignoreCase = true) == true ||
            com.anongram.app.features.chats.group.data.DbGroupRepository.groupsFlow.value.containsKey(chatId)
        ) {
            return null
        }
        val fromId = if (chatId.startsWith("dm_")) chatId.removePrefix("dm_").trim().lowercase() else ""
        val candidate = fromId.ifBlank {
            meta?.fingerprint?.removePrefix("0x")?.removePrefix("0X")?.trim()?.lowercase().orEmpty()
        }
        if (candidate.length in 32..64 &&
            candidate.all { it in '0'..'9' || it in 'a'..'f' } &&
            !candidate.equals(myPublicId, ignoreCase = true)
        ) {
            return candidate
        }
        return null
    }

    fun publishChatActionForPeer(context: Context, chatId: String, kind: String) {
        val appCtx = context.applicationContext
        val client = currentClient() ?: return
        syncScope.launch {
            val vault = KeystoreVault(appCtx)
            val myPublicId = vault.loadIdentity()?.publicId?.trim()?.lowercase().orEmpty()
            val myDeviceId = vault.loadDeviceIdHex()?.trim()?.lowercase().orEmpty()
            if (myPublicId.isBlank() || myDeviceId.isBlank()) return@launch
            val peerPublicId = resolvePeerPublicId(chatId, ChatsDbDao.loadAllChatMeta()[chatId], myPublicId) ?: return@launch
            val peerTargets = directory.getPeerTargets(appCtx, peerPublicId)
            if (peerTargets.isEmpty()) return@launch
            val body = JSONObject().apply {
                put("kind", kind)
                put("chatId", chatId)
            }
            val frame = relayFrames.buildMultiEnvelopeFrame(
                peerPublicId, "anongram/p2p-sync/v1", peerTargets, body, context = appCtx
            ) ?: return@launch
            client.enqueueJson(frame)
        }
    }
}
