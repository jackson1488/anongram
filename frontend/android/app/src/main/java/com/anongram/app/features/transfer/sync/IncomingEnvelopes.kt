package com.anongram.app.features.transfer.sync

import android.content.Context
import com.anongram.app.core.crypto.NativeCryptoBridge
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.core.db.schema.chats.ChatsDbDao
import com.anongram.app.features.auth.data.crypto.KeyGenerator
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import com.anongram.app.features.auth.data.transfer.DeviceLinkCoordinator
import com.anongram.app.features.chats.group.crypto.GroupRosterTrust
import com.anongram.app.features.chats.group.crypto.GroupSenderKeyCipher
import com.anongram.app.features.chats.group.data.DbGroupRepository
import com.anongram.app.features.chats.saved.data.SavedSyncEvent
import com.anongram.app.features.chats.saved.data.SavedSyncJournal
import com.anongram.app.features.contacts.data.InMemoryContactRepository
import com.anongram.app.features.transfer.AnonBackgroundSyncScheduler
import com.anongram.app.features.transfer.DeviceRatchets
import com.anongram.app.features.transfer.MultiDeviceChatSyncManager.PeerReadReceiptEvent
import com.anongram.app.features.transfer.MultiDeviceWsCipher
import com.anongram.app.features.transfer.NotificationReadReceipts
import com.anongram.app.features.transfer.RelayWsSyncClient
import com.anongram.app.features.transfer.SyncEnvelopeDeduplicator
import java.nio.charset.StandardCharsets
import java.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

/** Authenticates incoming envelopes and serializes their application before ACK. */
internal class IncomingEnvelopes(
    private val syncScope: CoroutineScope,
    private val directory: DeviceDirectory,
    private val historySync: HistorySync,
    private val linkedDeviceSync: LinkedDeviceSync,
    private val incomingMessages: IncomingMessages,
    private val peerSignals: PeerSignals,
    private val outbox: RelayOutbox,
    private val currentClient: () -> RelayWsSyncClient?
) {
    private val envelopeDeduplicators = java.util.concurrent.ConcurrentHashMap<String, SyncEnvelopeDeduplicator>()
    private val incomingEnvelopeMutex = kotlinx.coroutines.sync.Mutex()
    private val incomingEnvelopeChannel = kotlinx.coroutines.channels.Channel<Pair<Context, JSONObject>>(
        capacity = kotlinx.coroutines.channels.Channel.UNLIMITED
    )

    init {
        // Единый последовательный FIFO-конвейер входящих зашифрованных конвертов:
        // исключает гонки между параллельными корутинами и гарантирует поштучный ACK строго ПОСЛЕ записи в SQLCipher БД.
        syncScope.launch {
            for ((ctx, env) in incomingEnvelopeChannel) {
                val ackedSeq = runCatching {
                    processEncryptedEnvelopeSequentially(ctx, env)
                }.getOrNull()
                if (ackedSeq != null && ackedSeq > 0L) {
                    currentClient()?.sendAckEnvelopes(listOf(ackedSeq))
                }
            }
        }
    }

    private fun getDeduplicator(context: Context, publicId: String, deviceId: String): SyncEnvelopeDeduplicator {
        val key = "${publicId.lowercase()}_${deviceId.lowercase()}"
        return envelopeDeduplicators.getOrPut(key) {
            val saved = context.applicationContext
                .getSharedPreferences("anongram_sync_cursors", Context.MODE_PRIVATE)
                .getLong("seq_$key", 0L)
            SyncEnvelopeDeduplicator(initialSeq = saved)
        }
    }

    private fun saveAppliedSeq(context: Context, publicId: String, deviceId: String, seq: Long) {
        if (seq <= 0L) return
        val key = "${publicId.lowercase()}_${deviceId.lowercase()}"
        context.applicationContext
            .getSharedPreferences("anongram_sync_cursors", Context.MODE_PRIVATE)
            .edit()
            .putLong("seq_$key", seq)
            .apply()
    }

    fun enqueue(context: Context, envelope: JSONObject) {
        incomingEnvelopeChannel.trySend(context.applicationContext to envelope)
    }

    /**
     * Строго последовательная обработка одного зашифрованного конверта (WS или HTTP).
     * Возвращает `serverSeq` ТОЛЬКО после того, как сообщение реально записано в локальную SQLCipher БД.
     * Если БД заблокирована, аккаунт переключён или расшифровка не удалась — возвращает `null` (ACK не уходит).
     */
    suspend fun processEncryptedEnvelopeSequentially(
        context: Context,
        envelope: JSONObject
    ): Long? = incomingEnvelopeMutex.withLock {
        val creds = directory.loadCredentials(context) ?: return@withLock null
        val senderId = envelope.optString("senderId", "").trim().lowercase()
        val senderDeviceId = envelope.optString("senderDeviceId", "").trim().lowercase()
        val recipientId = envelope.optString("recipientId", "").trim().lowercase()
        if (senderId.isBlank()) return@withLock null
        if (recipientId.isNotBlank() && !recipientId.equals(creds.publicId, ignoreCase = true)) {
            return@withLock null
        }
        val expectedScope = AnonGramEncryptedDb.normalizeScope(creds.publicId)
        if (!AnonGramEncryptedDb.isUnlocked() && AnonGramEncryptedDb.activeAccountScope == expectedScope) {
            runCatching { AnonGramEncryptedDb.ensureOpenWithoutPasscode(context.applicationContext) }
        }
        if (!AnonGramEncryptedDb.isUnlocked() || AnonGramEncryptedDb.activeAccountScope != expectedScope) {
            if (AnonGramEncryptedDb.activeAccountScope == expectedScope && envelope.optBoolean("notificationHint")) {
                com.anongram.app.features.push.wake.NotificationInboxSync.enqueue(context, socketHint = true)
            }
            return@withLock null
        }

        val serverSeq = envelope.optLong("serverSeq", 0L)
        val clientMsgId = envelope.optString("clientMsgId", "").takeIf(String::isNotBlank)?.let { id ->
            val group = envelope.optString("groupId", "")
            if (group.isEmpty()) id else "$group/$senderId/$senderDeviceId/$id"
        }.orEmpty()
        val isSelfSync = senderId.equals(creds.publicId, ignoreCase = true)
        if (isSelfSync && senderDeviceId.equals(creds.deviceId, ignoreCase = true)) {
            return@withLock if (serverSeq > 0L) serverSeq else null
        }

        // Zero-Knowledge локальная блокировка: входящие конверты от пользователей из Чёрного списка
        // тихо отбрасываются ДО записи в БД и показа уведомлений, с ACK чтобы удалить их с Relay.
        if (!isSelfSync && com.anongram.app.features.chats.user_profile.data.BlockedUsersStore.isBlocked(senderId)) {
            val blockedDedup = getDeduplicator(context, creds.publicId, creds.deviceId)
            blockedDedup.markApplied(serverSeq, clientMsgId)
            if (serverSeq > 0L) {
                saveAppliedSeq(context, creds.publicId, creds.deviceId, blockedDedup.lastAppliedSeq)
                return@withLock serverSeq
            }
            return@withLock null
        }

        val dedup = getDeduplicator(context, creds.publicId, creds.deviceId)
        if (dedup.isDuplicate(serverSeq, clientMsgId)) {
            return@withLock if (serverSeq > 0L) serverSeq else null
        }

        val wrappedCekB64 = envelope.optString("wrappedCekB64", "")
        val shieldLevel = envelope.optString("shieldLevel", "")
        val envelopeGroupId = envelope.optString("groupId", "").trim()
        val rawCiphertext = envelope.optString("ciphertextB64", "")
        val groupEpoch: Int
        val ciphertextB64: String
        val historicalGroupDelivery: Boolean
        val groupChainId = "$senderId/$senderDeviceId"
        if (envelopeGroupId.isNotEmpty()) {
            if (shieldLevel !in setOf("pq_v2_pairwise", "pq_v2_sender_key", "pq_v2_group_control")) return@withLock null
            val repository = com.anongram.app.features.chats.group.data.DbGroupRepository
            val group = repository.groupsFlow.value[envelopeGroupId] ?: run {
                repository.syncFromServer(context)
                return@withLock null
            }
            if (group.viewerBanned) return@withLock serverSeq.takeIf { it > 0 }
            val signed = runCatching { JSONObject(String(Base64.getDecoder().decode(rawCiphertext), Charsets.UTF_8)) }
                .getOrNull() ?: return@withLock null
            groupEpoch = signed.optInt("epoch")
            if (groupEpoch <= 0 || groupEpoch != envelope.optInt("epoch", groupEpoch)) return@withLock null
            if (groupEpoch > group.epoch) repository.syncFromServer(context)
            val roster = GroupRosterTrust.forDelivery(group, groupEpoch, creds.publicId, creds.deviceId) ?: return@withLock null
            val key = roster.key(senderId, senderDeviceId) ?: return@withLock null
            ciphertextB64 = signed.optString("ct").takeIf(String::isNotBlank) ?: return@withLock null
            val signature = runCatching { Base64.getDecoder().decode(signed.optString("signature")) }
                .getOrNull() ?: return@withLock null
            val transcript = GroupRosterTrust.deviceTranscript(envelopeGroupId, senderId, senderDeviceId, roster, shieldLevel, ciphertextB64)
            if (!NativeCryptoBridge.verifyGroupDevice(KeyGenerator.hexToBytes(key), transcript, signature)) return@withLock null
            historicalGroupDelivery = groupEpoch < group.epoch
        } else {
            groupEpoch = 0
            ciphertextB64 = rawCiphertext
            historicalGroupDelivery = false
        }
        var delivery: DeviceRatchets.Received? = null
        var authenticatedSenderDeviceId = senderDeviceId
        val aadPrefix = when {
            envelopeGroupId.isNotBlank() -> "anongram/group-sync/v2"
            isSelfSync -> "anongram/md-sync/v1"
            else -> "anongram/p2p-sync/v1"
        }
        val aadTarget = if (envelopeGroupId.isNotBlank()) envelopeGroupId else creds.publicId
        val aad = "$aadPrefix|$aadTarget".toByteArray(StandardCharsets.UTF_8)

        val plainBytes: ByteArray? = when {
            shieldLevel == "pq_v2_sender_key" && envelopeGroupId.isNotBlank() -> {
                com.anongram.app.features.chats.group.crypto.GroupSenderKeyCipher.decryptFromSender(
                    groupId = envelopeGroupId,
                    senderId = groupChainId,
                    epoch = groupEpoch,
                    ciphertextB64 = ciphertextB64
                )
            }
            envelopeGroupId.isBlank() -> {
                val keys = directory.verifiedDeviceKeys(context,senderId) ?: return@withLock null
                val device = if (senderDeviceId == "master") keys.keys().asSequence().firstOrNull {
                    it != "_master" && keys.optString(it) == keys.optString("_master")
                } ?: return@withLock null else senderDeviceId
                if (!device.matches(Regex("[0-9a-f]{32}"))) return@withLock null
                val vk = keys.optString(device).takeIf { it.length == 64 } ?: return@withLock null
                authenticatedSenderDeviceId = device
                delivery = DeviceRatchets.open(context, creds, senderId, device, KeyGenerator.hexToBytes(vk),
                    wrappedCekB64, ciphertextB64, aad)
                delivery?.body
            }
            else -> {
                val kemVault = KeystoreVault(context)
                fun tryKey(pair: Pair<ByteArray, ByteArray>?): ByteArray? {
                    if (pair == null) return null
                    return try {
                        MultiDeviceWsCipher.openWithHybridSecret(
                            "${creds.publicId}/${creds.deviceId}", pair.second, pair.first, wrappedCekB64, ciphertextB64, aad
                        ) ?: MultiDeviceWsCipher.openWithHybridSecret(
                            creds.publicId, pair.second, pair.first, wrappedCekB64, ciphertextB64, aad
                        ) ?: MultiDeviceWsCipher.openWithHybridSecret(
                            creds.deviceId, pair.second, pair.first, wrappedCekB64, ciphertextB64, aad
                        )
                    } finally { pair.second.fill(0) }
                }
                val openedV2 = if (wrappedCekB64.isBlank()) null else
                    tryKey(kemVault.getOrCreateHybridKemKeypair()) ?: tryKey(kemVault.previousKemKeypair())
                openedV2
            }
        }
        plainBytes ?: return@withLock null

        com.anongram.app.features.settings.data_storage.data.NetworkTrafficTracker.recordReceived(
            context,
            com.anongram.app.features.settings.data_storage.data.TrafficCategory.MESSAGES,
            plainBytes.size.toLong()
        )

        val body = runCatching {
            JSONObject(String(plainBytes, StandardCharsets.UTF_8))
        }.getOrNull() ?: return@withLock null

        if ((!isSelfSync || envelopeGroupId.isNotEmpty()) &&
            body.optString("groupId", "").trim() != envelopeGroupId) return@withLock null
        val kind = body.optString("kind")
        if (envelopeGroupId.isNotEmpty() && kind !in setOf("sender_key_dist", "chat_msg_upsert", "chat_msg_delete_everyone", "chat_pin_sync", "chat_clear_everyone")) {
            return@withLock null
        }
        if (historicalGroupDelivery && kind !in setOf("sender_key_dist", "chat_msg_upsert")) return@withLock null
        if (shieldLevel == "pq_v2_group_control" && kind != "sender_key_dist") {
            return@withLock null
        }
        var savedReceipt: SavedSyncEvent? = null
        val savedAccountDevice = isSelfSync && envelopeGroupId.isBlank() &&
            authenticatedSenderDeviceId.matches(Regex("[0-9a-f]{32}"))
        if (body.optBoolean("savedSyncV2")) {
            if (!savedAccountDevice) return@withLock null
            val event = SavedSyncEvent.fromCommand(body) ?: return@withLock null
            if (historySync.applySavedSyncCommand(context, body, creds.publicId)) {
                val db = AnonGramEncryptedDb.getDbOrNull() ?: return@withLock null
                // The source has the event already (and media, if it included all bytes).
                if (body.optString("kind") != "chat_msg_upsert" || body.optBoolean("savedMediaComplete")) {
                    SavedSyncJournal(db).rememberSource(authenticatedSenderDeviceId, event)
                }
                savedReceipt = event
            }
        } else if (body.optString("kind") == "saved_ack_v2") {
            if (!savedAccountDevice) return@withLock null
            val key = body.optString("eventKey").takeIf { it.isNotBlank() && it.length <= 1024 }
                ?: return@withLock null
            val revision = body.optString("revision").takeIf { it.isNotBlank() && it.length <= 1024 }
                ?: return@withLock null
            val db = AnonGramEncryptedDb.getDbOrNull() ?: return@withLock null
            // The authenticated sender device, not an ID claimed inside JSON, owns the ACK.
            SavedSyncJournal(db).acknowledge(authenticatedSenderDeviceId, SavedSyncEvent(key,revision))
        } else when (body.optString("kind")) {
            "sender_key_dist" -> {
                if (groupEpoch == 0 || shieldLevel != "pq_v2_group_control") return@withLock null
                GroupSenderKeyCipher.acceptDistributionJson(body.toString(), envelopeGroupId, groupChainId, groupEpoch)
            }
            "chat_msg_upsert" -> {
                if (!isSelfSync && senderId.isNotBlank()) {
                    com.anongram.app.features.chats.direct.DeletedAccountsStore.unmarkActive(context, senderId)
                }
                incomingMessages.applyIncomingMessageUpsert(
                    context = context,
                    body = body,
                    isSelfSync = isSelfSync,
                    peerSenderPublicId = senderId,
                    envelopeGroupId = envelopeGroupId,
                    historicalGroupDelivery = historicalGroupDelivery
                )
            }
            "history_page_v1", "history_complete_v1" -> if (isSelfSync && !creds.isMaster) {
                val signed = directory.verifiedDeviceKeys(context,creds.publicId) ?: return@withLock null
                if (senderDeviceId != "master" && signed.optString(senderDeviceId) != signed.optString("_master"))
                    return@withLock null
                val page = body.optJSONArray("items")
                if (page != null && page.length() in 1..32) {
                    for (index in 0 until page.length()) {
                        val item = page.optJSONObject(index) ?: continue
                        incomingMessages.applyIncomingMessageUpsert(context,item,true,creds.publicId)
                    }
                } else if (body.optString("kind") == "history_complete_v1") {
                    val time = body.optLong("asOf").coerceAtMost(System.currentTimeMillis())
                    val prefs = context.getSharedPreferences("history_sync_v1",Context.MODE_PRIVATE)
                    val key = creds.publicId + creds.deviceId
                    if (time > prefs.getLong(key,0L)) prefs.edit().putLong(key,time).apply()
                }
            }
            "history_gap_request" -> if (isSelfSync && creds.isMaster) {
                val requesterDevId = body.optString("requesterDeviceId", "").trim().lowercase()
                val sinceEpochMs = body.optLong("sinceEpochMs", 0L)
                if (requesterDevId == senderDeviceId && requesterDevId.isNotBlank() && requesterDevId != creds.deviceId) {
                    // A newly linked device requests history even if the source UI is closed.
                    outbox.flushPendingOutboxNow(context)
                    AnonBackgroundSyncScheduler.enqueueImmediate(context)
                    syncScope.launch {
                        historySync.serveHistoryGapToLinkedDevice(context, creds, requesterDevId, sinceEpochMs)
                    }
                }
            }
            "device_delegation_update" -> if (isSelfSync && !creds.isMaster) {
                val targetId = body.optString("targetDeviceId", "").trim().lowercase()
                if (targetId.isBlank() || targetId == creds.deviceId.lowercase()) {
                    val certRaw = body.optString("delegationCertJson", "").trim()
                    val vault = KeystoreVault(context.applicationContext)
                    if (certRaw.isNotBlank()) {
                        vault.saveDelegationCertJson(certRaw)
                    } else {
                        vault.clearDelegationCert()
                    }
                }
            }
            "contact_upsert" -> if (isSelfSync) {
                val obj = body.optJSONObject("contact")
                if (obj != null) {
                    val c = com.anongram.app.features.contacts.common.Contact(
                        id = obj.optString("id", ""),
                        name = obj.optString("name", ""),
                        fingerprint = obj.optString("fingerprint", ""),
                        isOnline = false,
                        isSasVerified = obj.optBoolean("isSasVerified", false),
                        handle = obj.optString("handle", "").takeIf { it.isNotBlank() && !it.equals("null", true) },
                        bio = obj.optString("bio", "").takeIf { it.isNotBlank() && !it.equals("null", true) },
                        publicIdHex = obj.optString("publicIdHex", ""),
                        note = obj.optString("note", ""),
                        avatarUri = obj.optString("avatarUri", "").takeIf { it.isNotBlank() && !it.equals("null", true) }
                    )
                    if (c.name.isNotBlank() && (c.id.isNotBlank() || c.publicIdHex.isNotBlank() || c.fingerprint.isNotBlank())) {
                        InMemoryContactRepository.upsertSavedContact(c, fromSync = true)
                    }
                }
            }
            "contact_delete" -> if (isSelfSync) {
                val senderDevId = body.optString("senderDeviceId", "").trim().lowercase()
                val idsArr = body.optJSONArray("ids")
                val ids = LinkedHashSet<String>()
                if (idsArr != null) {
                    for (i in 0 until idsArr.length()) {
                        val s = idsArr.optString(i, "").trim()
                        if (s.isNotBlank()) ids += s
                    }
                }
                if (ids.isNotEmpty()) {
                    if (creds.isMaster && senderDevId.isNotBlank() && senderDevId != creds.deviceId.lowercase()) {
                        // Master проверяет, разрешено ли отправителю удалять контакты
                        syncScope.launch {
                            val pendingPol = com.anongram.app.features.settings.devices.remote.data.PendingDevicePolicyQueue
                                .getPendingPolicy(context, creds.publicId, senderDevId)
                            val allowed = if (pendingPol != null) {
                                pendingPol.canDeleteContacts
                            } else {
                                val snap = DeviceLinkCoordinator.fetchDevicesSnapshot(context).getOrNull()
                                val dev = snap?.devices?.firstOrNull { it.deviceIdHex.equals(senderDevId, ignoreCase = true) }
                                dev?.policy?.canDeleteContacts ?: true
                            }
                            if (allowed) {
                                InMemoryContactRepository.deleteContacts(ids, context, fromSync = true)
                            }
                        }
                    } else {
                        InMemoryContactRepository.deleteContacts(ids, context, fromSync = true)
                    }
                }
            }
            "saved_tombstones_v1" -> if (isSelfSync) {
                val ids = body.optJSONArray("ids")
                if (ids != null && ids.length() <= 64) {
                    for (i in 0 until ids.length()) {
                        val id = ids.optString(i).trim()
                        if (id.isNotBlank()) {
                            ChatsDbDao.markMessageDeletedTombstone("0",id)
                            if (ChatsDbDao.hasMessageInChat("0",id)) ChatsDbDao.markMessageDeleted(id)
                        }
                    }
                    ChatsDbDao.notifyChatUpdated("0")
                }
            }
            "chat_msg_delete" -> if (isSelfSync) {
                val chatId = body.optString("chatId", "").trim()
                val messageId = body.optString("messageId", "").trim()
                if (chatId.isNotBlank() && !chatId.startsWith("otp_") && messageId.isNotBlank()) {
                    ChatsDbDao.markMessageDeletedTombstone(chatId, messageId)
                    if (!ChatsDbDao.isMessageDeletedTombstone(chatId, messageId)) return@withLock null
                    ChatsDbDao.markMessageDeleted(messageId, expectedChatId = chatId)
                    if (ChatsDbDao.hasMessageInChat(chatId, messageId)) return@withLock null
                    ChatsDbDao.notifyChatUpdated(chatId)
                }
            }
                "chat_msg_delete_everyone" -> {
                    val targetChatId = incomingMessages.resolveAuthorizedChatId(
                        rawChatId = body.optString("chatId", ""),
                        isSelfSync = isSelfSync,
                        senderId = senderId,
                        envelopeGroupId = envelopeGroupId
                    )
                    val messageId = body.optString("messageId", "").trim()
                    if (targetChatId != null && messageId.isNotBlank()) {
                        if (envelopeGroupId.isNotBlank() && !isSelfSync &&
                            !senderId.equals(ChatsDbDao.groupMessageAuthor(targetChatId, messageId), ignoreCase = true)
                        ) return@withLock null
                        ChatsDbDao.markMessageDeletedTombstone(targetChatId, messageId)
                        if (!ChatsDbDao.isMessageDeletedTombstone(targetChatId, messageId)) return@withLock null
                        ChatsDbDao.markMessageDeleted(messageId, expectedChatId = targetChatId)
                        if (ChatsDbDao.hasMessageInChat(targetChatId, messageId)) return@withLock null
                        ChatsDbDao.notifyChatUpdated(targetChatId)
                    }
                }
                "chat_clear", "chat_clear_everyone" -> {
                    if (envelopeGroupId.isNotBlank()) {
                        val group = com.anongram.app.features.chats.group.data.DbGroupRepository.groupsFlow.value[envelopeGroupId]
                        val roster = group?.let(GroupRosterTrust::current) ?: return@withLock null
                        if (roster.epoch != groupEpoch || roster.body.optString("ownerId") != senderId) return@withLock null
                    } else if (!isSelfSync && kind == "chat_clear") {
                        return@withLock null
                    }
                    val targetChatId = incomingMessages.resolveAuthorizedChatId(
                        rawChatId = body.optString("chatId", ""),
                        isSelfSync = isSelfSync,
                        senderId = senderId,
                        envelopeGroupId = envelopeGroupId
                    )
                if (targetChatId != null) {
                    val hasBefore = body.has("beforeEpochMs")
                    val beforeEpochMs = body.optLong("beforeEpochMs", 0L)
                        .let { if (it > 0L) it else System.currentTimeMillis() }
                    ChatsDbDao.markChatClearedBefore(targetChatId, beforeEpochMs)
                    if (hasBefore) {
                        ChatsDbDao.deleteMessagesUpTo(targetChatId, beforeEpochMs)
                    } else {
                        ChatsDbDao.clearChatMessages(targetChatId)
                    }
                    ChatsDbDao.notifyChatUpdated(targetChatId)
                    ChatsDbDao.notifyChatMetaUpdated()
                }
            }
            "chat_delete", "chat_delete_everyone" -> {
                if (!isSelfSync && (envelopeGroupId.isNotBlank() || body.optString("kind") == "chat_delete")) {
                    return@withLock null
                }
                val targetChatId = incomingMessages.resolveAuthorizedChatId(
                    rawChatId = body.optString("chatId", ""),
                    isSelfSync = isSelfSync,
                    senderId = senderId
                )
                if (targetChatId != null) {
                    val beforeEpochMs = body.optLong("beforeEpochMs", 0L)
                        .let { if (it > 0L) it else System.currentTimeMillis() }
                    ChatsDbDao.markChatClearedBefore(targetChatId, beforeEpochMs)
                    if (targetChatId == "0") ChatsDbDao.deleteMessagesUpTo("0",beforeEpochMs)
                    else ChatsDbDao.deleteChatCompletely(targetChatId)
                    ChatsDbDao.notifyChatUpdated(targetChatId)
                    ChatsDbDao.notifyChatMetaUpdated()
                }
            }
            "chat_archive_sync" -> if (isSelfSync) {
                val isArchived = body.optBoolean("isArchived", false)
                val arr = body.optJSONArray("chatIds")
                val ids = LinkedHashSet<String>()
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val cid = arr.optString(i, "").trim()
                        if (cid.isNotBlank() && cid != "0") ids += cid
                    }
                }
                val singleCid = body.optString("chatId", "").trim()
                if (singleCid.isNotBlank() && singleCid != "0") ids += singleCid
                if (ids.isNotEmpty()) {
                    ChatsDbDao.setChatsArchived(ids, isArchived)
                }
            }
            "archive_settings_sync" -> if (isSelfSync) {
                val keep = body.optBoolean("keepChatsArchived", false)
                val auto = body.optBoolean("autoArchiveUnknown", false)
                val updatedAtMs = body.optLong("updatedAtMs", 0L)
                com.anongram.app.features.chats.archive.ArchiveSettingsStore.applyFromSync(
                    context = context,
                    keepChatsArchived = keep,
                    autoArchiveUnknown = auto,
                    updatedAtMs = updatedAtMs
                )
            }
            "blacklist_sync" -> if (isSelfSync) {
                val senderDevId = body.optString("senderDeviceId", "").trim().lowercase()
                val action = body.optString("action", "").trim().lowercase()
                val updatedAtMs = body.optLong("updatedAtMs", 0L)
                val applyBlockAction: () -> Unit = {
                    when (action) {
                        "block" -> {
                            val pid = body.optString("peerId", "").trim()
                            if (pid.isNotBlank()) {
                                com.anongram.app.features.chats.user_profile.data.BlockedUsersStore.applyFromSync(
                                    context = context,
                                    peerId = pid,
                                    blocked = true,
                                    updatedAtMs = updatedAtMs
                                )
                            }
                        }
                        "unblock" -> {
                            val pid = body.optString("peerId", "").trim()
                            if (pid.isNotBlank()) {
                                com.anongram.app.features.chats.user_profile.data.BlockedUsersStore.applyFromSync(
                                    context = context,
                                    peerId = pid,
                                    blocked = false,
                                    updatedAtMs = updatedAtMs
                                )
                            }
                        }
                        "snapshot" -> {
                            val arr = body.optJSONArray("peerIds")
                            val ids = LinkedHashSet<String>()
                            if (arr != null) {
                                for (i in 0 until arr.length()) {
                                    val s = arr.optString(i, "").trim()
                                    if (s.isNotBlank()) ids += s
                                }
                            }
                            if (ids.isNotEmpty()) {
                                com.anongram.app.features.chats.user_profile.data.BlockedUsersStore.applySnapshotFromSync(
                                    context = context,
                                    peerIds = ids,
                                    updatedAtMs = updatedAtMs
                                )
                            }
                        }
                    }
                }
                if (creds.isMaster && senderDevId.isNotBlank() && senderDevId != creds.deviceId.lowercase()) {
                    syncScope.launch {
                        val pendingPol = com.anongram.app.features.settings.devices.remote.data.PendingDevicePolicyQueue
                            .getPendingPolicy(context, creds.publicId, senderDevId)
                        val allowed = if (pendingPol != null) {
                            pendingPol.canEditPrivacy
                        } else {
                            val snap = DeviceLinkCoordinator.fetchDevicesSnapshot(context).getOrNull()
                            val dev = snap?.devices?.firstOrNull { it.deviceIdHex.equals(senderDevId, ignoreCase = true) }
                            dev?.policy?.canEditPrivacy ?: true
                        }
                        if (allowed) {
                            applyBlockAction()
                        }
                    }
                } else {
                    applyBlockAction()
                }
            }
            NotificationReadReceipts.KIND -> if (!isSelfSync && envelopeGroupId.isEmpty()) {
                val policy = com.anongram.app.features.settings.privacy.data.PrivacyPolicyStore.state.value
                val groupId = body.optString("receiptGroupId").trim()
                val blocked = com.anongram.app.features.chats.user_profile.data.BlockedUsersStore.isBlocked(senderId)
                if (!blocked && (groupId.isNotEmpty() || policy.readReceiptsEnabled)) {
                    val chatId = if (groupId.isEmpty()) {
                        incomingMessages.resolveAuthorizedChatId("", false, senderId)
                    } else {
                        val group = com.anongram.app.features.chats.group.data.DbGroupRepository.groupsFlow.value[groupId]
                            ?: return@withLock null
                        val allowed = if (group.deliveryDevices == "LEGACY") {
                            group.members.any { it.id.removePrefix("dm_").equals(senderId, ignoreCase = true) }
                        } else {
                            val roster = GroupRosterTrust.current(group) ?: return@withLock null
                            roster.key(senderId, authenticatedSenderDeviceId) != null
                        }
                        groupId.takeIf { !group.viewerBanned && allowed }
                    }
                    val ids = body.optJSONArray("readIds")
                    if (chatId != null && ids != null && ids.length() in 1..NotificationReadReceipts.MAX_IDS) {
                        val readIds = (0 until ids.length()).map { ids.optString(it).trim() }
                            .filter { it.isNotEmpty() && it.length <= 256 }.distinct()
                        if (readIds.isNotEmpty()) {
                            if (!ChatsDbDao.markOutgoingMessagesReadInChat(chatId, readIds)) return@withLock null
                            peerSignals.emitReadReceipt(PeerReadReceiptEvent(senderId, readIds, readIds.last(), groupId))
                        }
                    }
                }
            }
            "chat_read_sync" -> if (isSelfSync) {
                val readUpToMs = body.optLong("readUpToMs", System.currentTimeMillis())
                val arr = body.optJSONArray("chatIds")
                val ids = LinkedHashSet<String>()
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val cid = arr.optString(i, "").trim()
                        if (cid.isNotBlank()) ids += cid
                    }
                }
                val singleCid = body.optString("chatId", "").trim()
                if (singleCid.isNotBlank()) ids += singleCid
                ids.forEach { cid ->
                    ChatsDbDao.markChatReadUpTo(cid, readUpToMs)
                }
            }
            "chat_pin_sync" -> {
                val targetChatId = incomingMessages.resolveAuthorizedChatId(
                    rawChatId = body.optString("chatId", ""),
                    isSelfSync = isSelfSync,
                    senderId = senderId,
                    envelopeGroupId = envelopeGroupId
                )
                val pinGroup = targetChatId?.let {
                    com.anongram.app.features.chats.group.data.DbGroupRepository.groupsFlow.value[it]
                }
                if (pinGroup != null && (!pinGroup.members.any { it.id.equals(senderId, ignoreCase = true) } ||
                    !com.anongram.app.features.chats.group.data.DbGroupRepository.effectivePermissionsFor(pinGroup, senderId).pinMessages)) {
                    return@withLock null
                }
                if (targetChatId != null && !targetChatId.startsWith("otp_")) {
                    val arr = body.optJSONArray("pinnedIds")
                    val ids = ArrayList<String>()
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            val mid = arr.optString(i, "").trim()
                            if (mid.isNotBlank() && mid !in ids) ids += mid
                        }
                    }
                    if (targetChatId == "0") {
                        if (isSelfSync) ChatsDbDao.applySavedPins(body.optLong("updatedAtMs"),body.optString("savedPinDevice",senderDeviceId),ids)
                    } else ChatsDbDao.savePinnedMessageIds(targetChatId,ids)
                }
            }
            "chat_draft_sync" -> if (isSelfSync) {
                val cid = body.optString("chatId", "").trim()
                val senderDevId = body.optString("senderDeviceId", senderDeviceId).trim().lowercase()
                if (cid.isNotBlank() && !cid.startsWith("otp_")) {
                    val allowed = if (!creds.isMaster) {
                        com.anongram.app.features.settings.devices.remote.data.LocalDevicePermissionsStore.current().canSyncDrafts
                    } else if (senderDevId.isNotBlank()) {
                        val pendingPol = com.anongram.app.features.settings.devices.remote.data.PendingDevicePolicyQueue
                            .getPendingPolicy(context, creds.publicId, senderDevId)
                        if (pendingPol != null) {
                            pendingPol.canSyncDrafts
                        } else {
                            linkedDeviceSync.isDraftSyncAllowed(context, senderDevId)
                        }
                    } else {
                        false
                    }
                    if (allowed) {
                        com.anongram.app.features.drafts.ChatDraftsRepository.instance.applyRemoteDraft(
                            chatId = cid,
                            text = body.optString("text", ""),
                            replyToMessageId = body.optString("replyToMessageId", "").ifBlank { null },
                            replyToSubIndex = if (body.has("replyToSubIndex")) body.optInt("replyToSubIndex") else null,
                            replySnippet = body.optString("replySnippet", "").ifBlank { null },
                            updatedAtMs = body.optLong("updatedAtMs", System.currentTimeMillis()),
                            allowedByDevicePolicy = true
                        )
                    }
                }
            }
        }

        // Помечаем применённым и возвращаем serverSeq для ACK СТРОГО ПОСЛЕ записи в SQLCipher БД!
        delivery?.applied()
        dedup.markApplied(serverSeq, clientMsgId)
        savedReceipt?.let { event ->
            syncScope.launch {
                if (directory.loadCredentials(context) == creds && AnonGramEncryptedDb.activeAccountScope == expectedScope) {
                    linkedDeviceSync.sendSiblingEncryptedControl(context, JSONObject()
                        .put("kind","saved_ack_v2")
                        .put("eventKey",event.key)
                        .put("revision",event.revision), targetDeviceIdFilter = authenticatedSenderDeviceId)
                }
            }
        }
        if (serverSeq > 0L) {
            saveAppliedSeq(context, creds.publicId, creds.deviceId, dedup.lastAppliedSeq)
            return@withLock serverSeq
        }
        return@withLock null
    }
}
