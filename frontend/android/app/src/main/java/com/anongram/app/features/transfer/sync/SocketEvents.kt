package com.anongram.app.features.transfer.sync

import android.content.Context
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.core.db.schema.chats.ChatsDbDao
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import com.anongram.app.features.auth.data.remote.AuthRemoteApi
import com.anongram.app.features.chats.group.crypto.GroupKeyReceipts
import com.anongram.app.features.chats.group.data.DbGroupRepository
import com.anongram.app.features.contacts.data.InMemoryContactRepository
import com.anongram.app.features.profile.avatar.ProfileAvatarStore
import com.anongram.app.features.profile.data.ProfileMetaStore
import com.anongram.app.features.settings.data_storage.data.AutoDownloadPreferences
import com.anongram.app.features.transfer.RelayWsSyncClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.json.JSONObject

/** Dispatches server events and correlates WebSocket group command responses. */
internal class SocketEvents(
    private val syncScope: CoroutineScope,
    private val directory: DeviceDirectory,
    private val profileSync: ProfileSync,
    private val peerSignals: PeerSignals,
    private val groupDeadlines: GroupSendDeadlines,
    private val incomingEnvelopes: IncomingEnvelopes,
    private val relayInbox: RelayInbox,
    private val currentClient: () -> RelayWsSyncClient?
) {
    private fun isWsReady(): Boolean = currentClient()?.isAuthed?.value == true

    private val pendingGroupCommands =
        java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.CompletableDeferred<JSONObject>>()

    internal suspend fun sendGroupCommandOverWs(path: String, body: JSONObject): JSONObject? {
        val client = currentClient() ?: return null
        if (!isWsReady()) return null
        val requestId = java.util.UUID.randomUUID().toString()
        val reply = kotlinx.coroutines.CompletableDeferred<JSONObject>()
        pendingGroupCommands[requestId] = reply
        return try {
            client.enqueueJson(JSONObject().apply {
                put("type", "group_command")
                put("requestId", requestId)
                put("path", path)
                put("body", body)
            })
            kotlinx.coroutines.withTimeoutOrNull(1500L) { reply.await() }
        } finally {
            pendingGroupCommands.remove(requestId)
        }
    }

    fun handleIncomingEnvelope(context: Context, envelope: JSONObject) {
        val msgType = envelope.optString("type")
        if (msgType == "dev_foreground_notification") {
            if (com.anongram.app.features.push.service.AnonChatSyncService.isRunning) {
                com.anongram.app.features.push.testing.NotificationTestRunner.onTransportTestReceived(context, true)
            }
            return
        }
        if (msgType == "group_invite_contact_check") {
            val requestId = envelope.optString("requestId")
            val actor = envelope.optString("actorPublicId")
            val credentials = directory.loadCredentials(context) ?: return
            if (requestId.isBlank() || actor.isBlank() || !credentials.isMaster) return
            val peers = com.anongram.app.features.chats.direct.PeerPresenceStore
            val privacy = com.anongram.app.features.settings.privacy.data.PrivacyPolicyStore
            val blockedUsers = com.anongram.app.features.chats.user_profile.data.BlockedUsersStore
            val allowed = AnonGramEncryptedDb.isUnlocked() && run {
                privacy.load(context)
                blockedUsers.ensureInitialized(context)
                val isContact = InMemoryContactRepository.getAllForExport().any {
                    peers.matchesPeer(it.publicIdHex.ifBlank { it.id }, actor)
                }
                isContact && blockedUsers.blockedIds.value.none { peers.matchesPeer(it, actor) } &&
                    privacy.isAllowedForPeer(
                        com.anongram.app.features.settings.privacy.data.PrivacyRuleKey.INVITES, actor, isContact
                    )
            }
            currentClient()?.enqueueJson(JSONObject()
                .put("type", "group_invite_contact_result")
                .put("requestId", requestId)
                .put("allowed", allowed))
            return
        }
        if (msgType == "group_command_result") {
            pendingGroupCommands.remove(envelope.optString("requestId"))?.complete(envelope)
            return
        }
        val feedbackGroupId = envelope.optString("groupId")
        if (feedbackGroupId.isNotBlank() && (msgType == "ack" || envelope.has("error"))) {
            val credentials = directory.loadCredentials(context) ?: return
            val snapshot = com.anongram.app.features.chats.group.data.DbGroupRepository.groupsFlow.value[feedbackGroupId]
            if (msgType == "ack" && snapshot != null && snapshot.deliveryDevices != "LEGACY" &&
                (envelope.optInt("queuedCount") > 0 || envelope.optBoolean("alreadyAccepted"))) {
                GroupKeyReceipts.relayAccepted(feedbackGroupId, snapshot.epoch, "${credentials.publicId}/${credentials.deviceId}", envelope.optString("clientMsgId"))
            }
            if (envelope.optString("error") == "stale_group_epoch") {
                com.anongram.app.features.chats.group.data.DbGroupRepository.syncFromServer(context)
            }
            if (msgType == "ack" && envelope.optInt("queuedCount") > 0 && !envelope.optBoolean("groupControl")) {
                groupDeadlines.updateGroupSendDeadline(credentials.publicId, feedbackGroupId)
            } else if (envelope.optString("error") == "group_slow_mode") {
                groupDeadlines.updateGroupSendDeadline(credentials.publicId, feedbackGroupId, envelope.optLong("retryAfterSeconds"))
            }
            return
        }
        if (msgType == "group_updated") {
            if (!AnonGramEncryptedDb.isUnlocked()) return
            val groups = com.anongram.app.features.chats.group.data.DbGroupRepository
            val session = AnonGramEncryptedDb.scopeStateFlow.value
            val myPid = directory.loadCredentials(context)?.publicId?.trim()?.lowercase() ?: return
            if (AnonGramEncryptedDb.normalizeScope(myPid) != session.scope) return
            val groupId = envelope.optString("groupId")
            val snapshot = runCatching {
                com.anongram.app.features.chats.group.data.GroupRemoteApi.parseGroupSnapshot(envelope.getJSONObject("group"))
            }.getOrNull()
            if (snapshot == null || snapshot.groupId.isBlank() || snapshot.groupId != groupId) {
                groups.syncFromServer(context)
                return
            }

            AnonGramEncryptedDb.withNotificationSession(session) {
                val isMember = snapshot.members.any { it.id.trim().lowercase().removePrefix("dm_") == myPid }
                if (snapshot.viewerBanned) groups.upsertFromServerSnapshot(snapshot)
                else if (isMember) groups.upsertJoinedGroupFromServerSnapshot(snapshot)
            }
            return
        }
        if (msgType == "group_deleted") {
            val gid = envelope.optString("groupId", "").trim()
            if (gid.isNotBlank()) {
                com.anongram.app.features.chats.group.data.DbGroupRepository.handleRemoteGroupDeleted(gid)
            }
            return
        }
        if (msgType == "group_removed") {
            val gid = envelope.optString("groupId", "").trim()
            val pid = envelope.optString("publicId", "").trim().lowercase()
            val myPid = directory.loadCredentials(context)?.publicId?.lowercase().orEmpty()
            if (gid.isNotBlank() && pid == myPid) {
                com.anongram.app.features.chats.group.data.DbGroupRepository.handleRemoteGroupDeleted(gid)
            }
            return
        }
        if (msgType == "session_history_deleted") {
            val arr = envelope.optJSONArray("deviceIds")
            if (arr != null && arr.length() > 0) {
                val ids = buildSet {
                    for (i in 0 until arr.length()) {
                        arr.optString(i, "").trim().lowercase().takeIf { it.isNotBlank() }?.let(::add)
                    }
                }
                if (ids.isNotEmpty()) {
                    com.anongram.app.features.transfer.offline.data.OfflineIssuedDevicesStore
                        .deleteHistoryByDeviceIds(context, ids)
                }
            }
            return
        }
        if (msgType == "device_permissions_updated" || msgType == "auth_ack") {
            if (msgType == "auth_ack") {
                syncScope.launch {
                    directory.publishHybridPrekeyIfNeeded(context)
                    com.anongram.app.features.chats.group.data.DbGroupRepository.syncFromServer(context)
                }
            }
            val policyObj = envelope.optJSONObject("policy")
            if (policyObj != null) {
                val targetId = envelope.optString("deviceId", "").trim().lowercase()
                val creds = directory.loadCredentials(context)
                if (creds != null && !creds.isMaster && (targetId.isBlank() || targetId == creds.deviceId.lowercase())) {
                    com.anongram.app.features.settings.devices.remote.data.LocalDevicePermissionsStore
                        .applyRemotePolicyJson(context, creds.publicId, policyObj)
                }
            }
            return
        }
        if (msgType == "presence_snapshot") {
            val items = envelope.optJSONArray("items") ?: return
            for (i in 0 until items.length()) {
                val item = items.optJSONObject(i) ?: continue
                val pid = item.optString("publicId", "").trim().lowercase()
                val vk = item.optString("masterVkHex", "").trim().lowercase()
                if (pid.isBlank()) continue
                if (vk.isNotBlank()) {
                    com.anongram.app.features.chats.direct.PeerPresenceStore.registerAlias(pid, vk)
                }
                if (item.optBoolean("deleted", false)) {
                    profileSync.handlePeerAccountDeleted(context, pid, vk)
                    continue
                }
                com.anongram.app.features.chats.direct.DeletedAccountsStore.unmarkActive(context, pid, vk)
                val hideAvatar = item.optBoolean("hideAvatar", false)
                val avatarSpec = if (hideAvatar) "" else item.optString("avatarSpec", "").trim()
                val displayName = item.optString("displayName", "").trim()
                val handle = item.optString("handle", "").trim()
                val lastSec = item.optLong("lastSeenSec", 0L)
                com.anongram.app.features.chats.direct.PeerPresenceStore.applyFullPeerSnapshot(
                    publicId = pid,
                    masterVkHex = vk,
                    displayName = displayName,
                    handle = handle,
                    bio = item.optString("bio", ""),
                    birthday = item.optString("birthday", ""),
                    avatarSpec = avatarSpec,
                    online = item.optBoolean("online", false),
                    lastSeenMs = if (lastSec > 0L) lastSec * 1000L else 0L,
                    hideLastSeen = item.optBoolean("hideLastSeen", false),
                    hideAvatar = hideAvatar,
                    hideBio = item.optBoolean("hideBio", false),
                    hideBirthday = item.optBoolean("hideBirthday", false),
                    allowVoice = item.optBoolean("allowVoice", true),
                    allowVideo = item.optBoolean("allowVideo", true),
                    allowCalls = item.optBoolean("allowCalls", true),
                    allowTyping = item.optBoolean("allowTyping", true),
                    invitePolicy = item.optString("invitePolicy", "EVERYBODY"),
                    isBlockedByPeer = item.optBoolean("blocked", false)
                )
                syncScope.launch {
                    val cleanSpec = avatarSpec.takeIf { it.isNotBlank() && !it.equals("null", true) }
                    InMemoryContactRepository.updateAvatarByPublicId(pid, cleanSpec)
                    InMemoryContactRepository.updateHandleByPublicId(pid, handle)
                    if (AnonGramEncryptedDb.isUnlocked()) {
                        ChatsDbDao.updatePeerAvatar(pid, cleanSpec, vk)
                        val title = displayName.takeIf { it.isNotBlank() } ?: handle.removePrefix("@").takeIf { it.isNotBlank() }
                        if (title != null) {
                            ChatsDbDao.updatePeerTitleIfNotContact(pid, vk, title)
                        }
                    }
                }
            }
            return
        }
        if (msgType == "peer_acl_updated") {
            val pid = envelope.optString("publicId", "").trim().lowercase()
            val vk = envelope.optString("masterVkHex", "").trim().lowercase()
            if (pid.isBlank()) return
            if (vk.isNotBlank()) {
                com.anongram.app.features.chats.direct.PeerPresenceStore.registerAlias(pid, vk)
            }
            val hideAvatar = envelope.optBoolean("hideAvatar", false)
            val blocked = envelope.optBoolean("blocked", false)
            com.anongram.app.features.chats.direct.PeerPresenceStore.applyPeerAcl(
                rawPeerId = pid,
                masterVkHex = vk,
                allowVoice = envelope.optBoolean("allowVoice", true),
                allowVideo = envelope.optBoolean("allowVideo", true),
                allowCalls = envelope.optBoolean("allowCalls", true),
                allowTyping = envelope.optBoolean("allowTyping", true),
                hideLastSeen = envelope.optBoolean("hideLastSeen", false),
                hideAvatar = hideAvatar,
                hideBio = envelope.optBoolean("hideBio", false),
                hideBirthday = envelope.optBoolean("hideBirthday", false),
                blocked = blocked
            )
            if (hideAvatar || blocked) {
                syncScope.launch {
                    InMemoryContactRepository.updateAvatarByPublicId(pid, null)
                    if (AnonGramEncryptedDb.isUnlocked()) {
                        ChatsDbDao.updatePeerAvatar(pid, null, vk)
                    }
                }
            } else {
                syncScope.launch {
                    val myPid = KeystoreVault(context).loadIdentity()?.publicId?.trim()?.lowercase().orEmpty()
                    val metaRes = AuthRemoteApi.fetchAccountProfileMeta(context, pid, myPid)
                    if (metaRes.isFailure && profileSync.isAccountBurnedError(metaRes.exceptionOrNull())) {
                        profileSync.handlePeerAccountDeleted(context, pid, vk)
                        return@launch
                    }
                    val remoteMeta = metaRes.getOrNull()
                    if (remoteMeta != null) {
                        val canonicalPid = remoteMeta.publicId.ifBlank { pid }
                        com.anongram.app.features.chats.direct.DeletedAccountsStore.unmarkActive(
                            context, canonicalPid, pid, vk, remoteMeta.masterVkHex
                        )
                        com.anongram.app.features.chats.direct.PeerPresenceStore.applyFullPeerSnapshot(
                            publicId = canonicalPid,
                            masterVkHex = remoteMeta.masterVkHex,
                            displayName = remoteMeta.displayName,
                            handle = remoteMeta.handle,
                            bio = remoteMeta.bio,
                            birthday = remoteMeta.birthday,
                            avatarSpec = remoteMeta.avatarSpec,
                            online = remoteMeta.online,
                            lastSeenMs = if (remoteMeta.lastSeenSec > 0L) remoteMeta.lastSeenSec * 1000L else 0L,
                            hideLastSeen = remoteMeta.hideLastSeen,
                            hideAvatar = remoteMeta.hideAvatar,
                            hideBio = remoteMeta.hideBio,
                            hideBirthday = remoteMeta.hideBirthday,
                            allowVoice = remoteMeta.allowVoice,
                            allowVideo = remoteMeta.allowVideo,
                            allowCalls = remoteMeta.allowCalls,
                            allowTyping = remoteMeta.allowTyping,
                            isBlockedByPeer = remoteMeta.blocked
                        )
                        val spec = if (remoteMeta.hideAvatar) null else remoteMeta.avatarSpec.trim().takeIf { it.isNotBlank() && !it.equals("null", true) }
                        InMemoryContactRepository.updateAvatarByPublicId(canonicalPid, spec)
                        InMemoryContactRepository.updateHandleByPublicId(canonicalPid, remoteMeta.handle)
                        if (AnonGramEncryptedDb.isUnlocked()) {
                            ChatsDbDao.updatePeerAvatar(canonicalPid, spec, remoteMeta.masterVkHex)
                        }
                    }
                }
            }
            return
        }
        if (msgType == "self_privacy_sync") {
            val pid = envelope.optString("publicId", "").trim().lowercase()
            val senderDeviceId = envelope.optString("senderDeviceId", "").trim().lowercase()
            val creds = directory.loadCredentials(context)
            if (creds != null && pid.equals(creds.publicId, ignoreCase = true) && !senderDeviceId.equals(creds.deviceId, ignoreCase = true)) {
                val policyJson = envelope.optString("policyJson", "")
                if (policyJson.isNotBlank()) {
                    com.anongram.app.features.settings.privacy.data.PrivacyPolicyStore.applyRemoteFullPolicyJson(context, policyJson)
                }
            }
            return
        }
        if (msgType == "peer_profile_updated") {
            val pid = envelope.optString("publicId", "").trim().lowercase()
            val vk = envelope.optString("masterVkHex", "").trim().lowercase()
            if (pid.isBlank()) return
            val displayName = envelope.optString("displayName", "").trim()
            val handle = envelope.optString("handle", "").trim()
            val myPid = directory.loadCredentials(context)?.publicId
            if (myPid != null && pid.equals(myPid, ignoreCase = true)) {
                syncScope.launch {
                    val vault = KeystoreVault(context)
                    val expectedScope = AnonGramEncryptedDb.normalizeScope(pid)
                    val currentPid = vault.loadIdentity()?.publicId?.trim()?.lowercase()
                    if (AnonGramEncryptedDb.activeAccountScope != expectedScope || currentPid != pid) return@launch
                    val cleanName = displayName.takeIf { it.isNotBlank() && !it.equals("null", true) }
                    val cleanHandle = handle.takeIf { !it.equals("null", true) }
                    val cleanBio = envelope.optString("bio", "").trim().takeIf { !it.equals("null", true) }
                    val cleanBday = envelope.optString("birthday", "").trim().takeIf { !it.equals("null", true) }
                    ProfileMetaStore.saveFields(
                        context = context,
                        displayName = cleanName,
                        username = cleanHandle,
                        bio = cleanBio,
                        birthday = cleanBday
                    )
                    cleanName?.let { vault.updateNickname(it) }
                    cleanHandle?.let { vault.updateHandle(it.ifBlank { null }) }
                    com.anongram.app.features.settings.privacy.data.PrivacyPolicyStore.applyRemoteSelfPrivacy(
                        context = context,
                        hideLastSeen = if (envelope.has("hideLastSeen")) envelope.optBoolean("hideLastSeen", false) else null,
                        hideAvatar = if (envelope.has("hideAvatar")) envelope.optBoolean("hideAvatar", false) else null,
                        hideBio = if (envelope.has("hideBio")) envelope.optBoolean("hideBio", false) else null,
                        hideBirthday = if (envelope.has("hideBirthday")) envelope.optBoolean("hideBirthday", false) else null,
                        allowVoice = if (envelope.has("allowVoice")) envelope.optBoolean("allowVoice", true) else null,
                        allowVideo = if (envelope.has("allowVideo")) envelope.optBoolean("allowVideo", true) else null,
                        allowCalls = if (envelope.has("allowCalls")) envelope.optBoolean("allowCalls", true) else null,
                        allowTyping = if (envelope.has("allowTyping")) envelope.optBoolean("allowTyping", true) else null
                    )
                    val rawSelfAvatar = envelope.optString("avatarSpec", "").trim()
                    if (rawSelfAvatar.isNotBlank() && !rawSelfAvatar.equals("null", true)) {
                        ProfileAvatarStore.applyRemoteSelfAvatar(context, rawSelfAvatar, null)
                    }
                    com.anongram.app.features.auth.data.MultiAccountStore.syncCurrentIdentity(context)
                }
                return
            }
            if (vk.isNotBlank()) {
                com.anongram.app.features.chats.direct.PeerPresenceStore.registerAlias(pid, vk)
            }
            val hideAvatar = envelope.optBoolean("hideAvatar", false)
            val avatarSpec = if (hideAvatar) "" else envelope.optString("avatarSpec", "").trim()
            val lastSec = envelope.optLong("lastSeenSec", 0L)
            com.anongram.app.features.chats.direct.PeerPresenceStore.applyFullPeerSnapshot(
                publicId = pid,
                masterVkHex = vk,
                displayName = displayName,
                handle = handle,
                bio = envelope.optString("bio", ""),
                birthday = envelope.optString("birthday", ""),
                avatarSpec = avatarSpec,
                online = envelope.optBoolean("online", false),
                lastSeenMs = if (lastSec > 0L) lastSec * 1000L else 0L,
                hideLastSeen = envelope.optBoolean("hideLastSeen", false),
                hideAvatar = hideAvatar,
                hideBio = envelope.optBoolean("hideBio", false),
                hideBirthday = envelope.optBoolean("hideBirthday", false),
                allowVoice = if (envelope.has("allowVoice")) envelope.optBoolean("allowVoice", true) else null,
                allowVideo = if (envelope.has("allowVideo")) envelope.optBoolean("allowVideo", true) else null,
                allowCalls = if (envelope.has("allowCalls")) envelope.optBoolean("allowCalls", true) else null,
                allowTyping = if (envelope.has("allowTyping")) envelope.optBoolean("allowTyping", true) else null,
                invitePolicy = if (envelope.has("invitePolicy")) envelope.optString("invitePolicy", "EVERYBODY") else null
            )
            syncScope.launch {
                val cleanSpec = avatarSpec.takeIf { it.isNotBlank() && !it.equals("null", true) }
                InMemoryContactRepository.updateAvatarByPublicId(pid, cleanSpec)
                InMemoryContactRepository.updateHandleByPublicId(pid, handle)
                if (AnonGramEncryptedDb.isUnlocked()) {
                    ChatsDbDao.updatePeerAvatar(pid, cleanSpec, vk)
                    val title = displayName.takeIf { it.isNotBlank() } ?: handle.removePrefix("@").takeIf { it.isNotBlank() }
                    if (title != null) {
                        ChatsDbDao.updatePeerTitleIfNotContact(pid, vk, title)
                    }
                }
            }
            return
        }
        if (msgType == "peer_handle_updated") {
            val pid = envelope.optString("publicId", "").trim().lowercase()
            val vk = envelope.optString("masterVkHex", "").trim().lowercase()
            val newHandle = envelope.optString("handle", "").trim()
            if (pid.isNotBlank()) {
                com.anongram.app.features.chats.direct.PeerPresenceStore.applyFullPeerSnapshot(
                    publicId = pid,
                    masterVkHex = vk,
                    handle = newHandle
                )
                syncScope.launch {
                    InMemoryContactRepository.updateHandleByPublicId(pid, newHandle)
                }
            }
            return
        }
        if (msgType == "peer_presence") {
            val pid = envelope.optString("publicId", "").trim().lowercase()
            val vk = envelope.optString("masterVkHex", "").trim().lowercase()
            if (pid.isNotBlank()) {
                com.anongram.app.features.chats.direct.DeletedAccountsStore.unmarkActive(context, pid, vk)
                val isOnline = envelope.optBoolean("online", false)
                val lastSec = envelope.optLong("lastSeenSec", 0L)
                val hideLs = if (envelope.has("hideLastSeen")) envelope.optBoolean("hideLastSeen", false) else null
                com.anongram.app.features.chats.direct.PeerPresenceStore.markActive(
                    rawPeerId = pid,
                    epochMs = if (lastSec > 0L) lastSec * 1000L else System.currentTimeMillis(),
                    online = isOnline,
                    masterVkHex = vk,
                    hideLastSeen = hideLs
                )
            }
            return
        }
        if (msgType == "peer_privacy_updated") {
            val pid = envelope.optString("publicId", "").trim().lowercase()
            val vk = envelope.optString("masterVkHex", "").trim().lowercase()
            if (pid.isNotBlank()) {
                val hideLastSeen = envelope.optBoolean("hideLastSeen", false)
                val hideAvatar = envelope.optBoolean("hideAvatar", false)
                val hideBio = envelope.optBoolean("hideBio", false)
                val hideBirthday = envelope.optBoolean("hideBirthday", false)
                val online = if (envelope.has("online")) envelope.optBoolean("online", false) else null
                val lastSec = envelope.optLong("lastSeenSec", 0L)
                com.anongram.app.features.chats.direct.PeerPresenceStore.applyPeerPrivacy(
                    rawPeerId = pid,
                    hideLastSeen = hideLastSeen,
                    hideAvatar = hideAvatar,
                    hideBio = hideBio,
                    hideBirthday = hideBirthday,
                    lastSeenMs = if (lastSec > 0L) lastSec * 1000L else 0L,
                    masterVkHex = vk,
                    online = online,
                    allowVoice = if (envelope.has("allowVoice")) envelope.optBoolean("allowVoice", true) else null,
                    allowVideo = if (envelope.has("allowVideo")) envelope.optBoolean("allowVideo", true) else null,
                    allowCalls = if (envelope.has("allowCalls")) envelope.optBoolean("allowCalls", true) else null,
                    allowTyping = if (envelope.has("allowTyping")) envelope.optBoolean("allowTyping", true) else null
                )
                if (hideAvatar) {
                    syncScope.launch {
                        InMemoryContactRepository.updateAvatarByPublicId(pid, null)
                        if (AnonGramEncryptedDb.isUnlocked()) {
                            ChatsDbDao.updatePeerAvatar(pid, null, vk)
                        }
                    }
                }
            }
            return
        }
        if (msgType == "account_deleted") {
            val pid = envelope.optString("publicId", "").trim().lowercase()
            val vk = envelope.optString("masterVkHex", "").trim().lowercase()
            profileSync.handlePeerAccountDeleted(context, pid, vk)
            return
        }
        if (msgType == "typing") {
            peerSignals.applyTyping(envelope)
            return
        }
        if (msgType == "read_receipt") {
            peerSignals.applyReadReceipt(envelope)
            return
        }
        if (msgType == "profile_appearance_updated") {
            val pid = envelope.optString("publicId", "").trim().lowercase()
            if (pid.isBlank()) return
            val appearanceJson = envelope.optString("profileAppearanceJson", "").trim()
            val myPid = directory.loadCredentials(context)?.publicId
            if (myPid != null && pid.equals(myPid, ignoreCase = true)) {
                com.anongram.app.features.profile.appearance.ProfileAppearanceStore.applyRemoteSelfAppearance(context, appearanceJson)
                return
            }
            com.anongram.app.features.profile.appearance.ProfileAppearanceStore.applyRemotePeerAppearance(pid, appearanceJson)
            com.anongram.app.features.profile.appearance.ProfileAppearanceStore.applyRemotePeerAppearance("dm_$pid", appearanceJson)
            return
        }
        if (msgType == "profile_avatar_updated") {
            AutoDownloadPreferences.ensureLoaded(context)
            val pid = envelope.optString("publicId", "").trim().lowercase()
            val vk = envelope.optString("masterVkHex", "").trim().lowercase()
            if (pid.isBlank()) return
            val hideAvatar = envelope.optBoolean("hideAvatar", false)
            val rawSpec = envelope.optString("avatarSpec", "").trim()
            val myPid = directory.loadCredentials(context)?.publicId
            if (myPid != null && pid.equals(myPid, ignoreCase = true)) {
                val rawAvatarsJson = envelope.optString("avatarsJson", "").trim()
                val selfSpec = if (rawSpec.equals("null", true)) "" else rawSpec
                syncScope.launch {
                    ProfileAvatarStore.applyRemoteSelfAvatar(context, selfSpec, rawAvatarsJson)
                    if (envelope.has("hideAvatar")) {
                        com.anongram.app.features.settings.privacy.data.PrivacyPolicyStore.applyRemoteSelfPrivacy(
                            context = context,
                            hideAvatar = hideAvatar
                        )
                    }
                    com.anongram.app.features.auth.data.MultiAccountStore.syncCurrentIdentity(context)
                }
                return
            }
            val isClearedOrHidden = hideAvatar || rawSpec.isBlank() || rawSpec.equals("null", true)
            val spec = if (isClearedOrHidden) null else rawSpec
            com.anongram.app.features.chats.direct.PeerPresenceStore.applyFullPeerSnapshot(
                publicId = pid,
                masterVkHex = vk,
                avatarSpec = spec.orEmpty(),
                hideAvatar = hideAvatar
            )
            syncScope.launch {
                InMemoryContactRepository.updateAvatarByPublicId(pid, spec)
                if (AnonGramEncryptedDb.isUnlocked()) {
                    ChatsDbDao.updatePeerAvatar(pid, spec, vk)
                }
            }
            return
        }
        if (msgType == "sync_complete") {
            if (envelope.optBoolean("hasMore", false)) {
                syncScope.launch {
                    relayInbox.pull(context)
                }
            }
            return
        }
        incomingEnvelopes.enqueue(context, envelope)
    }
}
