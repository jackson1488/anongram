package com.anongram.app.features.transfer.sync

import android.content.Context
import com.anongram.app.core.db.schema.chats.ChatsDbDao
import com.anongram.app.core.db.schema.chats.PersistedChatMeta
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import com.anongram.app.features.chats.media.data.MediaVaultCategory
import com.anongram.app.features.chats.media.data.MediaVaultManager
import com.anongram.app.features.chats.messages.domain.ChatMessage
import com.anongram.app.features.chats.messages.domain.MessageDirection
import com.anongram.app.features.chats.messages.domain.MessageStatus
import com.anongram.app.features.contacts.data.InMemoryContactRepository
import com.anongram.app.features.settings.data_storage.data.AutoDownloadPreferences
import com.anongram.app.features.transfer.EphemeralMediaDescriptor
import com.anongram.app.features.transfer.PendingMediaDownloadStore
import com.anongram.app.features.transfer.RelayMediaTransferManager
import com.anongram.app.features.transfer.RelayWsSyncClient
import com.anongram.app.features.transfer.TransferArchiveSerializer
import java.io.ByteArrayInputStream
import java.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/** Applies an already authenticated message to local chat storage and dispatches its UI effects. */
internal class IncomingMessages(
    private val syncScope: CoroutineScope,
    private val loadCredentials: (Context) -> RelayWsSyncClient.Credentials?,
    private val isForeground: () -> Boolean,
    private val activeChatId: () -> String?,
    private val rememberReceivedMessage: (String) -> Unit,
    private val mirrorGroupMessage: (Context, PersistedChatMeta, ChatMessage) -> Unit,
    private val sendPeerReadReceipt: (String, String) -> Unit,
    private val sha256Tag: (String) -> String
) {
    fun resolveAuthorizedChatId(
        rawChatId: String,
        isSelfSync: Boolean,
        senderId: String,
        envelopeGroupId: String = ""
    ): String? {
        val cleanRaw = rawChatId.trim()
        if (envelopeGroupId.isNotEmpty()) {
            if (cleanRaw != envelopeGroupId || cleanRaw == "0" || cleanRaw.startsWith("otp_")) return null
            val group = com.anongram.app.features.chats.group.data.DbGroupRepository.groupsFlow.value[cleanRaw]
                ?: return null
            return cleanRaw.takeUnless { group.viewerBanned }
        }
        if (isSelfSync) {
            return cleanRaw.takeIf { it.isNotBlank() && !it.startsWith("otp_") }
        }
        if (cleanRaw == "0") return null
        val cleanSender = senderId.trim().lowercase()
        if (cleanSender.isBlank()) return null
        val existingChats = ChatsDbDao.loadAllChatMeta()
        val groups = com.anongram.app.features.chats.group.data.DbGroupRepository.groupsFlow.value
        val matched = existingChats.values.firstOrNull {
            !it.chatType.startsWith("group", ignoreCase = true) && (
                it.chatId == "dm_$cleanSender" ||
                    it.fingerprint.removePrefix("0x").removePrefix("0X").equals(cleanSender, ignoreCase = true)
                )
        }?.chatId
        val resolved = matched ?: "dm_$cleanSender"
        return resolved.takeIf { !it.startsWith("otp_") && it !in groups &&
            existingChats[it]?.chatType?.startsWith("group", ignoreCase = true) != true }
    }

    fun applyIncomingMessageUpsert(
        context: Context,
        body: JSONObject,
        isSelfSync: Boolean,
        peerSenderPublicId: String,
        envelopeGroupId: String = "",
        historicalGroupDelivery: Boolean = false
    ) {
        val rawChatId = body.optString("chatId", "").ifBlank { return }
        if (rawChatId.startsWith("otp_") || (rawChatId == "0" && !isSelfSync)) return
        val groupId = if (isSelfSync && envelopeGroupId.isEmpty()) body.optString("groupId", "").trim() else envelopeGroupId
        if (groupId == "0" || (rawChatId == "0" && groupId.isNotBlank())) return
        val existingChats = ChatsDbDao.loadAllChatMeta()
        val chatId = resolveAuthorizedChatId(rawChatId, isSelfSync, peerSenderPublicId, envelopeGroupId) ?: return
        if (groupId.isNotBlank() && chatId != groupId) return

        if (isSelfSync && groupId.isNotBlank()) {
            if (com.anongram.app.core.db.AnonGramGroupsDb.isGroupDeletedTombstone(groupId)) return
            val policy = com.anongram.app.features.chats.group.data.DbGroupRepository.groupsFlow.value[groupId]?.deliveryDevices
            if (policy == "MASTER_ONLY" && loadCredentials(context)?.isMaster != true) return
        }
        val mObj = body.optJSONObject("msg") ?: return
        val payload = runCatching { JSONObject(mObj.optString("payloadRaw", "{}")) }.getOrNull() ?: return
        val groupPeer = peerSenderPublicId.takeIf { !isSelfSync && groupId.isNotBlank() }
        if (groupId.isNotBlank()) {
            val repository = com.anongram.app.features.chats.group.data.DbGroupRepository
            val group = repository.groupsFlow.value[groupId]
            if (group?.viewerBanned == true) return
            if (groupPeer != null && !historicalGroupDelivery) {
                if (group == null) return
                val permissions = repository.effectivePermissionsFor(group, groupPeer)
                val serviceAction = payload.optString("serviceAction")
                if (payload.optBoolean("isSystemEvent") || serviceAction.isNotBlank()) {
                    val authorized = when (serviceAction) {
                        "GROUP_CREATED" -> group.members.any {
                            it.id.equals(groupPeer, ignoreCase = true) &&
                                it.role == com.anongram.app.features.chats.group.domain.GroupMemberRole.OWNER
                        }
                        "TITLE_CHANGED", "AVATAR_UPDATED", "AVATAR_REMOVED" -> permissions.changeGroupInfo
                        "MEMBER_REMOVED" -> permissions.removeMembers
                        "MSG_DELETED_ADMIN" -> permissions.moderateMessages
                        "MEMBER_JOINED_LINK", "MEMBER_LEFT" -> true
                        else -> false
                    }
                    if (!authorized || !payload.optBoolean("isSystemEvent") || mObj.optBoolean("isEdited") ||
                        mObj.optString("text").isNotEmpty() || payload.has("attachment")
                    ) return
                } else {
                    val attachment = payload.optJSONObject("attachment")?.let(ChatsDbDao::decodeAttachmentJson)
                    if (!permissions.allowsMessage(mObj.optString("text"), attachment)) return
                }
            }
        }
        val msgId = mObj.optString("id", "").ifBlank { return }
        val isEdited = mObj.optBoolean("isEdited", false)
        if (groupPeer != null && (msgId.startsWith("group_join_") || msgId.startsWith("group_welcome_"))) return
        if (!ChatsDbDao.canReceiveMessage(chatId, msgId, groupPeer, isEdited)) return
        val msgEpochMs = mObj.optLong("epochMs", System.currentTimeMillis())
        if (ChatsDbDao.isMessageDeletedTombstone(chatId, msgId)) return
        val clearedBefore = ChatsDbDao.getChatClearedBefore(chatId)
        if (clearedBefore > 0L && msgEpochMs <= clearedBefore) return

        if (chatId == "0" && isSelfSync) {
            val incoming = runCatching { JSONObject(mObj.optString("payloadRaw", "{}")) }.getOrNull()
            val at = incoming?.optLong("savedUpdatedAt") ?: 0L
            val revision = incoming?.optString("savedUpdateId").orEmpty()
            val local = ChatsDbDao.savedRevision(msgId)
            if (local.first > at || (local.first == at && local.second > revision)) return
        }

        val attachmentIds = mutableMapOf<String, String>()
        payload.optJSONObject("attachment")?.let { attachment ->
            ChatsDbDao.visitAttachmentUris(attachment) { item, field ->
                val receivedId = MediaVaultManager.extractFileId(item.optString(field))
                if (receivedId == null) {
                    item.remove(field)
                } else {
                    val localId = attachmentIds.getOrPut(receivedId) {
                        if (isSelfSync) receivedId else
                            "received-" + sha256Tag(JSONArray(listOf(chatId, peerSenderPublicId, receivedId)).toString())
                    }
                    item.put(field, MediaVaultManager.buildVaultUri(localId))
                }
            }
        }
        val decoded = ChatsDbDao.decodeMessage(
            id = msgId,
            senderId = mObj.optString("direction", "OUTGOING"),
            body = mObj.optString("text", ""),
            replyToId = mObj.optString("replyToId", "").ifEmpty { null },
            statusOrd = mObj.optInt("statusOrd", 2),
            payloadRaw = payload.toString(),
            createdAt = msgEpochMs,
            isEdited = isEdited
        )
        val metaObj = body.optJSONObject("chatMeta")
        val senderMeta = body.optJSONObject("senderMeta")
        val incomingSenderName = senderMeta?.optString("name", "")?.trim()
            ?.takeIf { it.isNotBlank() && !it.equals("null", true) }
            ?: senderMeta?.optString("handle", "")?.trim()?.removePrefix("@")
                ?.takeIf { it.isNotBlank() && !it.equals("null", true) }
        val incomingSenderAvatarSpec = senderMeta?.optString("avatarSpec", "")?.trim()
            ?.takeIf { it.isNotBlank() && !it.equals("null", true) }
        val isTargetChatOpen = !isSelfSync && isForeground() && activeChatId()?.let {
            it.equals(chatId, ignoreCase = true) ||
                (groupId.isBlank() && com.anongram.app.features.chats.direct.PeerPresenceStore.matchesPeer(it, chatId))
        } == true
        val previousMessage = ChatsDbDao.loadMessage(chatId, decoded.id)
        val cleanMsg = decoded.let { m ->
            val base = m.copy(
                forwardedFrom = null,
                savedOrigin = m.savedOrigin.takeIf { isSelfSync && chatId == "0" },
                savedTags = if (isSelfSync && chatId == "0") m.savedTags else emptySet(),
                savedUpdatedAt = if (isSelfSync && chatId == "0") m.savedUpdatedAt else 0L,
                savedUpdateId = if (isSelfSync && chatId == "0") m.savedUpdateId else ""
            )
            if (isSelfSync) {
                // Сообщение уже прошло через сервер — у сиблинга (Master <-> Linked) никогда не должно висеть в «часах».
                if (base.direction == MessageDirection.OUTGOING &&
                    (base.status == MessageStatus.SENDING || base.status == MessageStatus.FAILED)
                ) {
                    base.copy(status = MessageStatus.SENT)
                } else {
                    base
                }
            } else {
                val groupMember = if (groupId.isNotBlank()) {
                    com.anongram.app.features.chats.group.data.DbGroupRepository.groupsFlow.value[groupId]
                        ?.members
                        ?.firstOrNull {
                            it.id.trim().lowercase().removePrefix("dm_") == peerSenderPublicId.lowercase()
                        }
                } else null
                val peerMeta = com.anongram.app.features.chats.direct.PeerPresenceStore.peerStates.value[peerSenderPublicId.lowercase()]
                val resolvedSenderName = groupMember?.name?.takeIf { it.isNotBlank() && !it.equals(peerSenderPublicId.take(10),true) }
                    ?: incomingSenderName
                    ?: peerMeta?.displayName?.takeIf { it.isNotBlank() }
                    ?: base.senderName
                val resolvedSenderAvatar = if (base.isSystemEvent || base.serviceAction != null) {
                    base.senderAvatarUri
                } else if (peerMeta?.peerHidesAvatar == true) {
                    null
                } else {
                    incomingSenderAvatarSpec
                        ?: peerMeta?.avatarSpec?.takeIf { it.isNotBlank() }
                        ?: groupMember?.avatarUri?.takeIf { it.isNotBlank() }
                        ?: base.senderAvatarUri
                }
                if (groupId.isNotBlank() && (!resolvedSenderName.isNullOrBlank() || !resolvedSenderAvatar.isNullOrBlank())) {
                    com.anongram.app.features.chats.direct.PeerPresenceStore.applyFullPeerSnapshot(
                        publicId = peerSenderPublicId,
                        displayName = resolvedSenderName,
                        avatarSpec = if (base.isSystemEvent || base.serviceAction != null) null else resolvedSenderAvatar
                    )
                }
                val isSvc = base.isSystemEvent || base.serviceAction != null
                base.copy(
                    direction = MessageDirection.INCOMING,
                    status = MessageStatus.READ,
                    isUnread = !isSvc && !isTargetChatOpen && (previousMessage?.isUnread ?: true),
                    senderId = if (groupId.isNotBlank()) peerSenderPublicId else base.senderId,
                    senderName = if (groupId.isNotBlank()) resolvedSenderName else base.senderName,
                    senderAvatarUri = if (groupId.isNotBlank()) resolvedSenderAvatar else base.senderAvatarUri
                )
            }
        }

        // Zero-Knowledge клиентская проверка приватности для входящих ГС и видеокружочков
        if (!isSelfSync && peerSenderPublicId.isNotBlank()) {
            com.anongram.app.features.chats.direct.PeerPresenceStore.markActive(peerSenderPublicId)
            val isContact = InMemoryContactRepository.contactsFlow.value.any {
                it.publicIdHex.equals(peerSenderPublicId, ignoreCase = true) ||
                    it.id.equals(peerSenderPublicId, ignoreCase = true)
            }
            val att = cleanMsg.attachment
            if (att is com.anongram.app.features.chats.messages.domain.MessageAttachment.Voice &&
                com.anongram.app.features.settings.privacy.data.PrivacyPolicyStore.shouldDeclineIncomingVoice(peerSenderPublicId, isContact)
            ) {
                return
            }
            if (att is com.anongram.app.features.chats.messages.domain.MessageAttachment.VideoCircle &&
                com.anongram.app.features.settings.privacy.data.PrivacyPolicyStore.shouldDeclineIncomingVideo(peerSenderPublicId, isContact)
            ) {
                return
            }
        }

        val dedupKey = "${chatId}|${cleanMsg.id}|${cleanMsg.isEdited}|${cleanMsg.text.hashCode()}|${cleanMsg.attachment?.hashCode() ?: 0}"
        val alreadyStored = previousMessage != null
        if (!ChatsDbDao.upsertMessage(chatId, cleanMsg, groupPeer)) return
        rememberReceivedMessage(dedupKey)

        val existing = existingChats[chatId]
        if (!isSelfSync && groupId.isNotBlank()) {
            val groupObj = com.anongram.app.features.chats.group.data.DbGroupRepository.groupsFlow.value[groupId]
            val groupAvatar = com.anongram.app.features.chats.group.data.GroupAvatarStore.primarySpecFor(groupId)
                .takeIf { it.isNotBlank() } ?: existing?.avatarUri
            val isSvc = cleanMsg.isSystemEvent || cleanMsg.serviceAction != null
            val resolvedMeta = PersistedChatMeta(
                chatId = chatId,
                title = groupObj?.title?.takeIf { it.isNotBlank() } ?: existing?.title ?: "Group",
                chatType = "group",
                fingerprint = existing?.fingerprint ?: groupId,
                lastPreview = cleanMsg.text.ifBlank { if (isSvc) "" else "Медиа" },
                lastTs = maxOf(cleanMsg.epochMs, existing?.lastTs ?: 0L),
                unreadCount = (existing?.unreadCount ?: 0) + if (isTargetChatOpen || isSvc || alreadyStored) 0 else 1,
                isPinned = existing?.isPinned ?: false,
                isArchived = existing?.isArchived ?: false,
                mutedUntilMs = existing?.mutedUntilMs,
                isDeleted = false,
                avatarUri = groupAvatar
            )
            ChatsDbDao.upsertChatMeta(resolvedMeta)
        } else if (!isSelfSync) {
            val senderAvatarSpec = senderMeta?.optString("avatarSpec", "")?.trim()
                ?.takeIf { it.isNotBlank() && !it.equals("null", true) }
            if (senderAvatarSpec != null) {
                InMemoryContactRepository.updateAvatarByPublicId(peerSenderPublicId, senderAvatarSpec)
            }
            val senderName = senderMeta?.optString("name", "")?.trim()
                ?.takeIf { it.isNotBlank() && !it.equals("null", true) }
                ?: senderMeta?.optString("handle", "")?.trim()?.removePrefix("@")
                    ?.takeIf { it.isNotBlank() && !it.equals("null", true) }
                ?: existing?.title
                ?: "Anon ${peerSenderPublicId.take(6).uppercase()}"
            val savedContact = InMemoryContactRepository.findByKeyOrId(peerSenderPublicId)
                ?: InMemoryContactRepository.findByKeyOrId(chatId)
            com.anongram.app.features.chats.archive.ArchiveSettingsStore.ensureInitialized(context)
            val archiveCfg = com.anongram.app.features.chats.archive.ArchiveSettingsStore.state.value
            val nowMs = System.currentTimeMillis()
            val isChatMuted = existing?.mutedUntilMs?.let { it == Long.MAX_VALUE || it > nowMs } == true
            val resolvedArchived = when {
                existing != null && existing.isArchived -> archiveCfg.keepChatsArchived || isChatMuted
                existing == null && savedContact == null -> archiveCfg.autoArchiveUnknown
                else -> false
            }
            val resolvedMeta = PersistedChatMeta(
                chatId = chatId,
                title = savedContact?.name?.takeIf { it.isNotBlank() }
                    ?: existing?.title?.takeIf { it.isNotBlank() && !it.startsWith("Anon ") }
                    ?: senderName,
                chatType = "direct",
                fingerprint = peerSenderPublicId,
                lastPreview = cleanMsg.text.ifBlank { "Медиа" },
                lastTs = maxOf(cleanMsg.epochMs, existing?.lastTs ?: 0L),
                unreadCount = if (isTargetChatOpen) 0 else (existing?.unreadCount ?: 0) + if (alreadyStored) 0 else 1,
                isPinned = existing?.isPinned ?: false,
                isArchived = resolvedArchived,
                mutedUntilMs = existing?.mutedUntilMs,
                isDeleted = false,
                avatarUri = senderAvatarSpec ?: savedContact?.avatarUri ?: existing?.avatarUri
            )
            ChatsDbDao.upsertChatMeta(resolvedMeta)
        } else if (metaObj != null || existing == null) {
            val incomingTs = metaObj?.optLong("lastTs", cleanMsg.epochMs) ?: cleanMsg.epochMs
            val defaultTitle = when {
                chatId == "0" -> "Избранное"
                chatId == "dev_alice" -> "Алиса"
                chatId == "dev_bob" -> "Боб"
                chatId == "dev_alice_bob" -> "Алиса и Боб"
                else -> "Чат"
            }
            val resolvedMeta = PersistedChatMeta(
                chatId = chatId,
                title = metaObj?.optString("title", existing?.title ?: defaultTitle) ?: (existing?.title ?: defaultTitle),
                chatType = metaObj?.optString("chatType", existing?.chatType ?: "direct") ?: (existing?.chatType ?: "direct"),
                fingerprint = metaObj?.optString("fingerprint", existing?.fingerprint ?: "0x0000") ?: (existing?.fingerprint ?: "0x0000"),
                lastPreview = metaObj?.optString("lastPreview", cleanMsg.text)?.ifBlank { cleanMsg.text } ?: cleanMsg.text,
                lastTs = maxOf(incomingTs, existing?.lastTs ?: 0L),
                unreadCount = existing?.unreadCount ?: 0,
                isPinned = metaObj?.optBoolean("isPinned", existing?.isPinned ?: (chatId == "0")) ?: (existing?.isPinned ?: (chatId == "0")),
                isArchived = metaObj?.optBoolean("isArchived", existing?.isArchived ?: false) ?: (existing?.isArchived ?: false),
                mutedUntilMs = existing?.mutedUntilMs,
                isDeleted = false,
                avatarUri = TransferArchiveSerializer.portableAvatar(metaObj?.optString("avatarUri"))
                    ?: existing?.avatarUri
            )
            if (existing == null || incomingTs >= existing.lastTs) ChatsDbDao.upsertChatMeta(resolvedMeta)
        }

        // The encrypted receive path already serializes these upserts. Only
        // a new accepted message can play a local sound, never retry/history/edit.
        val shouldPlayIncoming = !isSelfSync && !cleanMsg.isEdited &&
            !cleanMsg.isSystemEvent && cleanMsg.serviceAction == null && !alreadyStored

        val blobs = body.optJSONArray("mediaBlobs")
        if (blobs != null) {
            for (i in 0 until blobs.length()) {
                val item = blobs.optJSONObject(i) ?: continue
                val fileId = attachmentIds[item.optString("fileId", "")] ?: continue
                if (MediaVaultManager.getIndexedMetadata(fileId) != null) continue
                val catFolder = item.optString("category", "files")
                val cat = MediaVaultCategory.entries.firstOrNull { it.folderName == catFolder }
                    ?: MediaVaultCategory.FILES
                val mime = item.optString("mimeType", "application/octet-stream")
                val dur = item.optLong("durationMs", 0L)
                val bytes = runCatching { Base64.getDecoder().decode(item.optString("b64", "")) }.getOrNull()
                    ?: continue
                MediaVaultManager.encryptAndStore(
                    context = context,
                    chatId = chatId,
                    category = cat,
                    source = ByteArrayInputStream(bytes),
                    mimeType = mime,
                    durationMs = dur,
                    fileId = fileId
                )
            }
        }

        val myPidForAck = KeystoreVault(context).loadIdentity()?.publicId?.lowercase().orEmpty()
        val relayMedia = body.optJSONArray("mediaRelay")
        val notificationMedia = mutableListOf<EphemeralMediaDescriptor>()
        if (relayMedia != null) {
            for (i in 0 until relayMedia.length()) {
                val item = relayMedia.optJSONObject(i) ?: continue
                val fileId = attachmentIds[item.optString("fileId", "")] ?: continue
                val blobId = item.optString("blobId", "")
                val mediaKeyB64 = item.optString("mediaKeyB64", "")
                if (blobId.isBlank() || mediaKeyB64.isBlank()) continue
                if (MediaVaultManager.getIndexedMetadata(fileId) != null) continue
                val catFolder = item.optString("category", "files")
                val cat = MediaVaultCategory.entries.firstOrNull { it.folderName == catFolder }
                    ?: MediaVaultCategory.FILES
                val mime = item.optString("mimeType", "application/octet-stream")
                val dur = item.optLong("durationMs", 0L)
                val sizeBytes = item.optLong("sizeBytes", 0L)
                val thumbB64 = item.optString("thumbB64", "")
                val desc = EphemeralMediaDescriptor(
                    fileId = fileId,
                    blobId = blobId,
                    mediaKeyB64 = mediaKeyB64,
                    categoryFolder = catFolder,
                    mimeType = mime,
                    durationMs = dur,
                    sizeBytes = sizeBytes,
                    thumbB64 = thumbB64,
                    chatId = chatId,
                    myPublicId = myPidForAck
                )
                notificationMedia.add(desc)
                PendingMediaDownloadStore.enqueue(desc)
                if (AutoDownloadPreferences.shouldAutoDownload(context, cat, sizeBytes)) {
                    syncScope.launch {
                        RelayMediaTransferManager.downloadAndStoreBlob(context, desc)
                    }
                }
            }
        }

        if (shouldPlayIncoming && ChatsDbDao.hasMessageInChat(chatId, cleanMsg.id)) {
            val posted = !isTargetChatOpen && runCatching {
                val meta = ChatsDbDao.loadAllChatMeta()[chatId] ?: return@runCatching false
                com.anongram.app.features.push.messages.ChatMessageNotifications.post(
                    context, meta, cleanMsg, notificationMedia
                )
            }.getOrDefault(false)
            if (!posted && isForeground()) {
                com.anongram.app.features.settings.notifications.sound.MessageSoundPlayer
                    .playMessage(context,chatId,cleanMsg.id,outgoing=false)
            }
        }
        if (!isSelfSync && groupId.isNotBlank() && loadCredentials(context)?.isMaster == true &&
            com.anongram.app.features.chats.group.data.DbGroupRepository.groupsFlow.value[groupId]?.deliveryDevices == "LEGACY") {
            val snapshot = ChatsDbDao.loadAllChatMeta()[chatId]
            if (snapshot != null) mirrorGroupMessage(context, snapshot, cleanMsg)
        }
        ChatsDbDao.notifyChatUpdated(chatId)
        if (isTargetChatOpen) {
            sendPeerReadReceipt(chatId, cleanMsg.id)
        }
    }
}
