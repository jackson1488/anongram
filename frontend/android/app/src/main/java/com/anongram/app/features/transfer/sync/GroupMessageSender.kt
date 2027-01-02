package com.anongram.app.features.transfer.sync

import android.content.Context
import com.anongram.app.core.crypto.NativeCryptoBridge
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.core.db.schema.chats.ChatsDbDao
import com.anongram.app.features.auth.data.crypto.KeyGenerator
import com.anongram.app.features.chats.group.crypto.GroupKeyReceipts
import com.anongram.app.features.chats.group.crypto.GroupRosterTrust
import com.anongram.app.features.chats.group.crypto.GroupSenderKeyCipher
import com.anongram.app.features.chats.group.data.DbGroupRepository
import com.anongram.app.features.chats.messages.domain.ChatMessage
import com.anongram.app.features.chats.messages.domain.MessageDirection
import com.anongram.app.features.chats.messages.domain.MessageStatus
import com.anongram.app.features.transfer.MultiDeviceWsCipher
import com.anongram.app.features.transfer.RelayWsSyncClient
import java.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import org.json.JSONArray
import org.json.JSONObject

/** Group message envelopes and sender-key delivery through the shared relay. */
internal class GroupMessageSender(
    private val syncScope: CoroutineScope,
    private val directory: DeviceDirectory,
    private val relayFrames: RelayFrames,
    private val currentClient: () -> RelayWsSyncClient?
) {
    private fun isWsReady(): Boolean = currentClient()?.isAuthed?.value == true

    fun sendGroupServiceEvent(
        context: Context,
        groupId: String,
        serviceAction: String,
        targetName: String = "",
        photoSpec: String = "",
        actorNameOverride: String = "",
        groupOverride: com.anongram.app.features.chats.group.domain.GroupDetailsUi? = null,
        skipLocalInsert: Boolean = false
    ) {
        val appCtx = context.applicationContext
        val creds = directory.loadCredentials(appCtx) ?: return
        val senderMeta = relayFrames.buildSenderMetaJson(appCtx, creds)
        val actorName = actorNameOverride.ifBlank { senderMeta.optString("name", "Anon") }
        val nowMs = System.currentTimeMillis()
        val msgId = "svc_${nowMs}_${java.util.UUID.randomUUID().toString().take(8)}"
        val serviceMsg = ChatMessage(
            id = msgId,
            direction = MessageDirection.OUTGOING,
            text = "",
            epochMs = nowMs,
            status = MessageStatus.READ,
            isUnread = false,
            senderId = creds.publicId,
            senderName = actorName,
            senderAvatarUri = photoSpec.ifBlank { null },
            isSystemEvent = true,
            serviceAction = serviceAction,
            serviceTargetName = targetName.ifBlank { null }
        )
        syncScope.launch(Dispatchers.IO) {
            if (!skipLocalInsert && AnonGramEncryptedDb.isUnlocked()) {
                ChatsDbDao.upsertMessage(groupId, serviceMsg)
                ChatsDbDao.notifyChatUpdated(groupId)
            }
            val payloadRaw = ChatsDbDao.encodeMessagePayload(serviceMsg)
            val msgJson = JSONObject().apply {
                put("id", msgId)
                put("direction", MessageDirection.INCOMING.name)
                put("text", "")
                put("epochMs", nowMs)
                put("statusOrd", MessageStatus.READ.ordinal)
                put("payloadRaw", payloadRaw)
            }
            val body = JSONObject().apply {
                put("kind", "chat_msg_upsert")
                put("chatId", groupId)
                put("groupId", groupId)
                put("senderMeta", senderMeta)
                put("msg", msgJson)
            }
            sendGroupJsonBody(appCtx, groupId, body, clientMsgIdHint = msgId, groupOverride = groupOverride)
        }
    }

    private val groupPrekeyRequests = kotlinx.coroutines.sync.Semaphore(4)

    private suspend fun loadGroupPrekeys(
        context: Context, roster: GroupRosterTrust.VerifiedRoster, ownAccount: String, ownDevice: String
    ): List<Pair<String, ByteArray>>? = kotlinx.coroutines.coroutineScope {
        roster.memberIds().map { member ->
            async(Dispatchers.IO) {
                groupPrekeyRequests.withPermit {
                    val devices = roster.devices(member) ?: return@withPermit emptyList()
                    val targets = ArrayList<Pair<String, ByteArray>>(devices.length())
                    for (index in 0 until devices.length()) {
                        val record = devices.getJSONObject(index)
                        val device = record.getString("deviceId")
                        if (member == ownAccount && device == ownDevice) continue
                        val key = record.getString("key")
                        val prekey = if (record.getBoolean("master")) directory.fetchHybridPrekeyBytes(context, member)
                        else directory.fetchHybridPrekeyBytes(context, member, device, KeyGenerator.hexToBytes(key))
                        if (prekey == null) return@withPermit null
                        targets.add("$member/$device" to prekey)
                    }
                    targets
                }
            }
        }.awaitAll().let { entries ->
            if (entries.any { it == null }) null else entries.filterNotNull().flatten()
        }
    }

    private fun groupWrapsJson(wraps: List<MultiDeviceWsCipher.DeviceWrap>) = JSONArray().apply {
        wraps.forEach { wrap ->
            put(JSONObject().apply {
                put("recipientId", wrap.targetDeviceId.substringBefore('/'))
                if ('/' in wrap.targetDeviceId) put("targetDeviceId", wrap.targetDeviceId.substringAfter('/'))
                put("wrappedCekB64", wrap.wrappedCekB64)
            })
        }
    }

    private val groupSendLock = Mutex()

    fun sendGroupJsonBody(
        context: Context,
        groupId: String,
        body: JSONObject,
        clientMsgIdHint: String = "",
        groupOverride: com.anongram.app.features.chats.group.domain.GroupDetailsUi? = null
    ) {
        val appCtx = context.applicationContext
        val creds = directory.loadCredentials(appCtx) ?: return
        val group = groupOverride ?: com.anongram.app.features.chats.group.data.DbGroupRepository.groupsFlow.value[groupId] ?: return
        if (group.viewerBanned || group.deliveryDevices == "MASTER_ONLY" && !creds.isMaster) return
        if (body.optString("kind") == "chat_msg_upsert") {
            val envelope = body.optJSONObject("msg") ?: return
            val payload = envelope.optString("payloadRaw", "{}")
            val parsed = runCatching { JSONObject(payload) }.getOrNull() ?: return
            if (!parsed.optBoolean("isSystemEvent")) {
                val permissions = com.anongram.app.features.chats.group.data.DbGroupRepository
                    .effectivePermissionsFor(group, creds.publicId)
                val attachment = parsed.optJSONObject("attachment")?.let { ChatsDbDao.decodeAttachmentJson(it) }
                if (!permissions.allowsMessage(envelope.optString("text"), attachment)) return
            }
        }
        val roster = GroupRosterTrust.current(group) ?: return
        if (roster.key(creds.publicId, creds.deviceId) == null) return
        syncScope.launch(Dispatchers.IO) {
            groupSendLock.withLock {
                suspend fun send(frame: JSONObject): Boolean {
                    val latest = com.anongram.app.features.chats.group.data.DbGroupRepository.groupsFlow.value[groupId]
                    if (latest == null || GroupRosterTrust.current(latest)?.digest != roster.digest || directory.loadCredentials(appCtx) != creds) return false
                    val client = currentClient()
                    if (client != null && isWsReady()) {
                        client.enqueueJson(frame)
                        return true
                    }
                    return relayFrames.sendEnvelopeHttpFallback(appCtx, creds, frame)
                }
                fun frame(level: String, ciphertext: String, id: String, wraps: JSONArray? = null): JSONObject? {
                    val seed = directory.loadMyEd25519Seed(appCtx) ?: return null
                    val transcript = GroupRosterTrust.deviceTranscript(groupId, creds.publicId, creds.deviceId, roster, level, ciphertext)
                    val signature = try { NativeCryptoBridge.signGroupDevice(seed, transcript) } finally { seed.fill(0) } ?: return null
                    val signed = JSONObject().put("epoch", roster.epoch).put("ct", ciphertext)
                        .put("signature", Base64.getEncoder().encodeToString(signature))
                    return JSONObject().apply {
                        put("type", "group_envelope")
                        put("groupId", groupId)
                        put("clientMsgId", id)
                        put("shieldLevel", level)
                        put("epoch", roster.epoch)
                        put("rosterDigest", roster.digest)
                        put("ciphertextB64", Base64.getEncoder().encodeToString(signed.toString().toByteArray(Charsets.UTF_8)))
                        if (wraps != null) put("wraps", wraps)
                    }
                }
                val plain = body.toString().toByteArray(Charsets.UTF_8)
                val aad = "anongram/group-sync/v2|$groupId".toByteArray(Charsets.UTF_8)
                val messageId = clientMsgIdHint.ifBlank { java.util.UUID.randomUUID().toString() }
                if (group.encryptionMode != "SENDER_KEYS") {
                    val targets = loadGroupPrekeys(appCtx, roster, creds.publicId, creds.deviceId) ?: return@launch
                    if (targets.isEmpty()) return@launch
                    val sealed = MultiDeviceWsCipher.sealForHybridTargets(plain, aad, targets) ?: return@launch
                    send(frame("pq_v2_pairwise", sealed.ciphertextB64, messageId, groupWrapsJson(sealed.wraps)) ?: return@launch)
                } else {
                    val chainId = "${creds.publicId}/${creds.deviceId}"
                    val chain = GroupSenderKeyCipher.getOrCreateOwnChain(groupId, chainId, roster.epoch)
                    try {
                        if (chain.counter == 0) {
                            val targets = loadGroupPrekeys(appCtx, roster, creds.publicId, creds.deviceId) ?: return@launch
                            if (targets.isEmpty()) return@launch
                            val distribution = GroupSenderKeyCipher.buildDistributionJson(chain).toByteArray(Charsets.UTF_8)
                            val sealed = MultiDeviceWsCipher.sealForHybridTargets(distribution, aad, targets) ?: return@launch
                            val id = java.util.UUID.randomUUID().toString()
                            val envelope = frame("pq_v2_group_control", sealed.ciphertextB64, id, groupWrapsJson(sealed.wraps)) ?: return@launch
                            if (!GroupKeyReceipts.remember(groupId, roster.epoch, chainId, relayFrames.sha256Tag(sealed.ciphertextB64), envelope) ||
                                !send(envelope)
                            ) return@launch
                        } else {
                            val pending = GroupKeyReceipts.pending(groupId, roster.epoch, chainId, keepMessageId = true)
                            if (pending != null && !send(pending)) return@launch
                        }
                    } finally {
                        chain.chainKey.fill(0)
                    }
                    val sealed = GroupSenderKeyCipher.encryptWithOwnChain(groupId, chainId, roster.epoch, plain) ?: return@launch
                    send(frame("pq_v2_sender_key", sealed.ciphertextB64, messageId) ?: return@launch)
                }
            }
        }
    }
}

internal class GroupSendDeadlines {
    private val _groupSendDeadlines = kotlinx.coroutines.flow.MutableStateFlow<Map<Pair<String, String>, Long>>(emptyMap())
    val groupSendDeadlines: kotlinx.coroutines.flow.StateFlow<Map<Pair<String, String>, Long>> = _groupSendDeadlines

    fun updateGroupSendDeadline(publicId: String, groupId: String, seconds: Long? = null) {
        val group = com.anongram.app.features.chats.group.data.DbGroupRepository.groupsFlow.value[groupId] ?: return
        val member = group.members.firstOrNull { it.id.equals(publicId, ignoreCase = true) } ?: return
        if (member.role != com.anongram.app.features.chats.group.domain.GroupMemberRole.MEMBER) return
        val delaySeconds = seconds ?: group.slowModeSeconds.toLong()
        if (delaySeconds <= 0) return
        val now = android.os.SystemClock.elapsedRealtime()
        synchronized(_groupSendDeadlines) {
            _groupSendDeadlines.value = _groupSendDeadlines.value.filterValues { it > now } +
                ((publicId to groupId) to (now + delaySeconds.coerceAtMost(3600) * 1000))
        }
    }
}
