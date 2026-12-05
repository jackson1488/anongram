package com.anongram.app.features.transfer

import android.content.Context
import android.util.LruCache
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.core.db.schema.chats.ChatsDbDao
import com.anongram.app.core.db.schema.chats.PersistedChatMeta
import com.anongram.app.features.auth.data.crypto.KeyGenerator
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import com.anongram.app.features.auth.data.crypto.NativeAuthBridgeAdapter
import com.anongram.app.features.auth.data.remote.AuthRemoteApi
import com.anongram.app.features.auth.data.remote.ServerConfigStore
import com.anongram.app.features.auth.data.transfer.DeviceLinkCoordinator
import com.anongram.app.features.auth.data.wipe.AccountWipeManager
import com.anongram.app.features.chats.media.data.MediaVaultCategory
import com.anongram.app.features.chats.media.data.MediaVaultManager
import com.anongram.app.features.chats.messages.domain.ChatMessage
import com.anongram.app.features.chats.messages.domain.MessageAttachment
import com.anongram.app.features.chats.messages.domain.MessageDirection
import com.anongram.app.features.chats.messages.domain.MessageStatus
import com.anongram.app.features.contacts.data.InMemoryContactRepository
import com.anongram.app.features.profile.avatar.ProfileAvatarStore
import com.anongram.app.features.profile.data.ProfileMetaStore
import com.anongram.app.features.settings.data_storage.data.AutoDownloadPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.concurrent.atomic.AtomicReference

/**
 * Координатор реальновременной E2EE-синхронизации чатов, медиафайлов (`vault://`)
 * и мгновенного отзыва сеанса (`device_revoked`) между устройствами одного аккаунта по `/ws`.
 */
object MultiDeviceChatSyncManager {

    private const val SHIELD_LEVEL = "x25519_aes256gcm"
    private const val MAX_INLINE_MEDIA_BYTES = 6 * 1024 * 1024
    private const val MAX_TOTAL_MEDIA_BYTES = 8 * 1024 * 1024

    private val syncScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val clientRef = AtomicReference<RelayWsSyncClient?>(null)
    private val recentMessageCache = LruCache<String, Boolean>(512)

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var onDeviceRevokedCallback: ((String) -> Unit)? = null

    @Volatile
    private var cachedSiblings: List<Pair<String, ByteArray>> = emptyList()

    @Volatile
    private var lastSiblingsRefreshMs: Long = 0L

    /**
     * Запускает или переиспользует постоянный WebSocket-клиент для активной сессии
     * (и Master, и привязанные устройства).
     */
    fun ensureStarted(context: Context, onRevoked: (String) -> Unit) {
        val appCtx = context.applicationContext
        appContext = appCtx
        com.anongram.app.features.settings.privacy.data.PrivacyPolicyStore.load(appCtx)
        com.anongram.app.features.chats.direct.DeletedAccountsStore.load(appCtx)
        onDeviceRevokedCallback = onRevoked
        AccountWipeManager.onVolatileLockHook = { stop() }

        if (clientRef.get() != null) return

        val client = RelayWsSyncClient(
            wsUrlProvider = { ServerConfigStore.getWsUrl(appCtx) },
            credentialsProvider = { loadCredentials(appCtx) },
            challengeSigner = { creds, nonce -> signWsChallenge(appCtx, creds, nonce) },
            onEnvelope = { envelope -> handleIncomingEnvelope(appCtx, envelope) },
            onRevoked = { reason ->
                stop()
                onDeviceRevokedCallback?.invoke(reason)
            },
            onConnected = {
                syncScope.launch {
                    sendPresencePingNow(isAppForeground)
                    publishFullProfileSync(appCtx)
                    publishPeerAclForKnownPeers(appCtx)
                    queryKnownPeersPresence(appCtx)
                    flushPendingOutboxForActiveAccount(appCtx)
                }
            },
            onAuthError = { err ->
                if (err == "account_not_found") {
                    syncScope.launch {
                        val outcome = com.anongram.app.features.auth.registration.data.PendingRegistrationSyncManager
                            .syncIfPending(appCtx)
                        if (outcome is com.anongram.app.features.auth.registration.data.PendingSyncOutcome.Registered) {
                            triggerPostOfflineSyncIfStarted(appCtx)
                        }
                    }
                }
            },
            onEnvelopeAckResult = { trackingId, ok, err ->
                handleEnvelopeAckResult(appCtx, trackingId, ok, err)
            }
        )
        if (clientRef.compareAndSet(null, client)) {
            client.start()
            syncScope.launch {
                val pendingOutcome = com.anongram.app.features.auth.registration.data.PendingRegistrationSyncManager
                    .syncIfPending(appCtx)
                refreshSiblings(appCtx, force = true)
                restoreOwnProfileFromServerIfEmpty(appCtx)
                publishOwnAvatarUpdate(appCtx, onlyIfChanged = true)
                publishOwnAppearanceUpdate(appCtx, onlyIfChanged = true)
                publishFullProfileSync(appCtx)
                syncPeerProfilesFromServer(appCtx)
                if (pendingOutcome is com.anongram.app.features.auth.registration.data.PendingSyncOutcome.Registered) {
                    flushPendingOutboxForActiveAccount(appCtx)
                }
            }
        }
    }

    private val _peerTypingFlow = kotlinx.coroutines.flow.MutableSharedFlow<Triple<String, Boolean, String?>>(extraBufferCapacity = 32)
    val peerTypingFlow: kotlinx.coroutines.flow.SharedFlow<Triple<String, Boolean, String?>> = _peerTypingFlow

    private val _typingPeers = kotlinx.coroutines.flow.MutableStateFlow<Map<String, String>>(emptyMap())
    val typingPeers: kotlinx.coroutines.flow.StateFlow<Map<String, String>> = _typingPeers
    private val typingClearJobs = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.Job>()

    @Volatile
    private var activeOpenChatId: String? = null

    fun setActiveOpenChat(chatId: String?) {
        activeOpenChatId = chatId
    }

    private val _peerReadFlow = kotlinx.coroutines.flow.MutableSharedFlow<Pair<String, String>>(extraBufferCapacity = 32)
    val peerReadFlow: kotlinx.coroutines.flow.SharedFlow<Pair<String, String>> = _peerReadFlow

    fun sendPeerTyping(targetPublicId: String, isTyping: Boolean, activity: String = "") {
        val cleanId = targetPublicId.trim().lowercase().removePrefix("dm_").removePrefix("p2p_").removePrefix("0x")
        if (cleanId.isBlank() || cleanId == "0") return
        val client = clientRef.get() ?: return
        client.enqueueJson(
            JSONObject().apply {
                put("type", "typing")
                put("to", cleanId)
                put("isTyping", isTyping)
                if (activity.isNotBlank()) put("activity", activity)
            }
        )
    }

    fun sendPeerReadReceipt(targetPublicId: String, lastReadId: String) {
        if (!com.anongram.app.features.settings.privacy.data.PrivacyPolicyStore.state.value.readReceiptsEnabled) {
            return
        }
        val cleanId = targetPublicId.trim().lowercase().removePrefix("dm_").removePrefix("p2p_").removePrefix("0x")
        if (cleanId.isBlank() || cleanId == "0") return
        val client = clientRef.get() ?: return
        client.enqueueJson(
            JSONObject().apply {
                put("type", "read_receipt")
                put("to", cleanId)
                put("lastReadId", lastReadId)
                put("readAt", System.currentTimeMillis() / 1000L)
            }
        )
    }

    fun publishChatActionForPeer(context: Context, chatId: String, kind: String) {
        val appCtx = context.applicationContext
        val client = clientRef.get() ?: return
        syncScope.launch {
            val vault = KeystoreVault(appCtx)
            val myPublicId = vault.loadIdentity()?.publicId?.trim()?.lowercase().orEmpty()
            val myDeviceId = vault.loadDeviceIdHex()?.trim()?.lowercase().orEmpty()
            if (myPublicId.isBlank() || myDeviceId.isBlank()) return@launch
            val peerPublicId = resolvePeerPublicId(chatId, ChatsDbDao.loadAllChatMeta()[chatId], myPublicId) ?: return@launch
            val peerTargets = getPeerTargets(appCtx, peerPublicId)
            if (peerTargets.isEmpty()) return@launch
            val bodyJson = JSONObject().apply {
                put("kind", kind) // "chat_clear" | "chat_delete"
                put("chatId", chatId)
            }.toString().toByteArray(StandardCharsets.UTF_8)
            val aad = "$myPublicId|$myDeviceId|$peerPublicId".toByteArray(StandardCharsets.UTF_8)
            val sealed = MultiDeviceWsCipher.sealForDevices(bodyJson, aad, peerTargets) ?: return@launch
            val wrapsArr = JSONArray().apply {
                sealed.wraps.forEach { w ->
                    put(JSONObject().apply {
                        put("targetDeviceId", w.targetDeviceId)
                        put("wrappedCekB64", w.wrappedCekB64)
                    })
                }
            }
            client.enqueueJson(
                JSONObject().apply {
                    put("type", "multi_envelope")
                    put("targetPublicId", peerPublicId)
                    put("ciphertextB64", sealed.ciphertextB64)
                    put("wraps", wrapsArr)
                }
            )
        }
    }

    @Volatile
    private var isAppForeground: Boolean = true
    private var presenceHeartbeatJob: kotlinx.coroutines.Job? = null

    fun setForegroundOnline(context: Context, online: Boolean) {
        isAppForeground = online
        com.anongram.app.features.settings.privacy.data.PrivacyPolicyStore.load(context)
        sendPresencePingNow(online)
        presenceHeartbeatJob?.cancel()
        if (online) {
            presenceHeartbeatJob = syncScope.launch {
                while (isAppForeground) {
                    kotlinx.coroutines.delay(25_000L)
                    if (isAppForeground) sendPresencePingNow(true)
                }
            }
        }
    }

    private fun sendPresencePingNow(online: Boolean) {
        val client = clientRef.get() ?: return
        val policy = com.anongram.app.features.settings.privacy.data.PrivacyPolicyStore.state.value
        val hideLastSeen = policy.ruleOf(com.anongram.app.features.settings.privacy.data.PrivacyRuleKey.LAST_SEEN).audience ==
            com.anongram.app.features.settings.privacy.data.PrivacyAudience.NOBODY
        client.enqueueJson(
            JSONObject().apply {
                put("type", "presence_ping")
                put("online", online)
                put("hideLastSeen", hideLastSeen)
            }
        )
    }

    fun publishHandleUpdate(context: Context, rawHandle: String) {
        val clean = rawHandle.trim().removePrefix("@")
            .filter { it.isLetterOrDigit() || it == '_' || it == '-' || it == '.' }
            .take(32)
        if (clean.isEmpty()) {
            runCatching { KeystoreVault(context).updateHandle(null) }
            com.anongram.app.features.profile.data.ProfileMetaStore.saveFields(context, username = "")
            clientRef.get()?.enqueueJson(
                JSONObject().apply {
                    put("type", "profile_handle_sync")
                    put("handle", "")
                }
            )
            publishFullProfileSync(context)
            return
        }
        if (clean.length < 2) return
        val formatted = "@$clean"
        runCatching { KeystoreVault(context).updateHandle(formatted) }
        com.anongram.app.features.profile.data.ProfileMetaStore.saveFields(context, username = formatted)
        clientRef.get()?.enqueueJson(
            JSONObject().apply {
                put("type", "profile_handle_sync")
                put("handle", formatted)
            }
        )
        publishFullProfileSync(context)
    }

    fun publishFullProfileSync(context: Context) {
        val appCtx = context.applicationContext
        val client = clientRef.get() ?: return
        com.anongram.app.features.settings.privacy.data.PrivacyPolicyStore.load(appCtx)
        ProfileMetaStore.ensureLoaded(appCtx)
        val policy = com.anongram.app.features.settings.privacy.data.PrivacyPolicyStore.state.value
        val hideLastSeen = policy.ruleOf(com.anongram.app.features.settings.privacy.data.PrivacyRuleKey.LAST_SEEN).audience ==
            com.anongram.app.features.settings.privacy.data.PrivacyAudience.NOBODY
        val hideAvatar = policy.ruleOf(com.anongram.app.features.settings.privacy.data.PrivacyRuleKey.PROFILE_PHOTOS).audience ==
            com.anongram.app.features.settings.privacy.data.PrivacyAudience.NOBODY
        val hideBio = policy.ruleOf(com.anongram.app.features.settings.privacy.data.PrivacyRuleKey.BIO).audience ==
            com.anongram.app.features.settings.privacy.data.PrivacyAudience.NOBODY
        val hideBirthday = policy.ruleOf(com.anongram.app.features.settings.privacy.data.PrivacyRuleKey.BIRTHDAY).audience ==
            com.anongram.app.features.settings.privacy.data.PrivacyAudience.NOBODY
        val allowVoice = policy.ruleOf(com.anongram.app.features.settings.privacy.data.PrivacyRuleKey.VOICE_MESSAGES).audience !=
            com.anongram.app.features.settings.privacy.data.PrivacyAudience.NOBODY
        val allowVideo = policy.ruleOf(com.anongram.app.features.settings.privacy.data.PrivacyRuleKey.VIDEO_MESSAGES).audience !=
            com.anongram.app.features.settings.privacy.data.PrivacyAudience.NOBODY
        val allowCalls = policy.ruleOf(com.anongram.app.features.settings.privacy.data.PrivacyRuleKey.CALLS).audience !=
            com.anongram.app.features.settings.privacy.data.PrivacyAudience.NOBODY
        val allowTyping = policy.ruleOf(com.anongram.app.features.settings.privacy.data.PrivacyRuleKey.TYPING).audience !=
            com.anongram.app.features.settings.privacy.data.PrivacyAudience.NOBODY

        val vault = KeystoreVault(appCtx)
        val identity = vault.loadIdentity()
        val stored = ProfileMetaStore.profileFlow.value
        val prefs = appCtx.getSharedPreferences("anongram_profile_meta", Context.MODE_PRIVATE)

        val rawHandle = stored?.username ?: prefs.getString("handle", null)
            ?: identity?.handle ?: vault.loadHandle() ?: ""
        val rawName = stored?.displayName?.takeIf { it.isNotBlank() }
            ?: prefs.getString("display_name", null)?.takeIf { it.isNotBlank() }
            ?: identity?.nickname?.takeIf { it.isNotBlank() && !it.equals("Anonymous", true) }
            ?: rawHandle.removePrefix("@")
        val rawBio = stored?.bio ?: prefs.getString("bio", null).orEmpty()
        val rawBirthday = stored?.birthday ?: prefs.getString("birthday", null).orEmpty()

        client.enqueueJson(
            JSONObject().apply {
                put("type", "profile_full_sync")
                put("displayName", rawName)
                put("handle", rawHandle)
                put("bio", rawBio)
                put("birthday", rawBirthday)
                put("hideLastSeen", hideLastSeen)
                put("hideAvatar", hideAvatar)
                put("hideBio", hideBio)
                put("hideBirthday", hideBirthday)
                put("allowVoice", allowVoice)
                put("allowVideo", allowVideo)
                put("allowCalls", allowCalls)
                put("allowTyping", allowTyping)
                put("online", isAppForeground)
            }
        )
    }

    fun publishPeerAclForPeer(context: Context, rawPeerId: String) {
        val appCtx = context.applicationContext
        val client = clientRef.get() ?: return
        val clean = rawPeerId.trim().lowercase().removePrefix("dm_").removePrefix("p2p_").removePrefix("0x")
        if (clean.length < 16 || !clean.all { it in '0'..'9' || it in 'a'..'f' }) return
        com.anongram.app.features.settings.privacy.data.PrivacyPolicyStore.load(appCtx)
        com.anongram.app.features.chats.user_profile.data.BlockedUsersStore.ensureInitialized(appCtx)
        val isContact = InMemoryContactRepository.contactsFlow.value.any {
            com.anongram.app.features.chats.direct.PeerPresenceStore.matchesPeer(
                it.publicIdHex.ifBlank { it.id },
                clean
            )
        }
        val blocked = com.anongram.app.features.chats.user_profile.data.BlockedUsersStore.blockedIds.value.any {
            com.anongram.app.features.chats.direct.PeerPresenceStore.matchesPeer(it, clean)
        }
        val allowVoice = !blocked && com.anongram.app.features.settings.privacy.data.PrivacyPolicyStore.isAllowedForPeer(
            com.anongram.app.features.settings.privacy.data.PrivacyRuleKey.VOICE_MESSAGES, clean, isContact
        )
        val allowVideo = !blocked && com.anongram.app.features.settings.privacy.data.PrivacyPolicyStore.isAllowedForPeer(
            com.anongram.app.features.settings.privacy.data.PrivacyRuleKey.VIDEO_MESSAGES, clean, isContact
        )
        val allowCalls = !blocked && com.anongram.app.features.settings.privacy.data.PrivacyPolicyStore.isAllowedForPeer(
            com.anongram.app.features.settings.privacy.data.PrivacyRuleKey.CALLS, clean, isContact
        )
        val allowTyping = !blocked && com.anongram.app.features.settings.privacy.data.PrivacyPolicyStore.isAllowedForPeer(
            com.anongram.app.features.settings.privacy.data.PrivacyRuleKey.TYPING, clean, isContact
        )
        val hideLastSeen = blocked || !com.anongram.app.features.settings.privacy.data.PrivacyPolicyStore.isAllowedForPeer(
            com.anongram.app.features.settings.privacy.data.PrivacyRuleKey.LAST_SEEN, clean, isContact
        )
        val hideAvatar = blocked || !com.anongram.app.features.settings.privacy.data.PrivacyPolicyStore.isAllowedForPeer(
            com.anongram.app.features.settings.privacy.data.PrivacyRuleKey.PROFILE_PHOTOS, clean, isContact
        )
        val hideBio = blocked || !com.anongram.app.features.settings.privacy.data.PrivacyPolicyStore.isAllowedForPeer(
            com.anongram.app.features.settings.privacy.data.PrivacyRuleKey.BIO, clean, isContact
        )
        val hideBirthday = blocked || !com.anongram.app.features.settings.privacy.data.PrivacyPolicyStore.isAllowedForPeer(
            com.anongram.app.features.settings.privacy.data.PrivacyRuleKey.BIRTHDAY, clean, isContact
        )
        client.enqueueJson(
            JSONObject().apply {
                put("type", "peer_acl_sync")
                put("targetPublicId", clean)
                put("allowVoice", allowVoice)
                put("allowVideo", allowVideo)
                put("allowCalls", allowCalls)
                put("allowTyping", allowTyping)
                put("hideLastSeen", hideLastSeen)
                put("hideAvatar", hideAvatar)
                put("hideBio", hideBio)
                put("hideBirthday", hideBirthday)
                put("blocked", blocked)
            }
        )
    }

    fun publishPeerAclForKnownPeers(context: Context) {
        val appCtx = context.applicationContext
        val myPid = KeystoreVault(appCtx).loadIdentity()?.publicId?.trim()?.lowercase().orEmpty()
        val ids = linkedSetOf<String>()
        if (AnonGramEncryptedDb.isUnlocked()) {
            ChatsDbDao.loadAllChatMeta().values.forEach { m ->
                listOf(m.chatId, m.fingerprint).forEach { raw ->
                    val c = raw.trim().lowercase().removePrefix("dm_").removePrefix("p2p_").removePrefix("0x")
                    if (c.length in 16..64 && c.all { ch -> ch in '0'..'9' || ch in 'a'..'f' } && c != myPid) {
                        ids += c
                    }
                }
            }
        }
        InMemoryContactRepository.contactsFlow.value.forEach { contact ->
            listOf(contact.publicIdHex, contact.fingerprint, contact.id).forEach { raw ->
                val c = raw.trim().lowercase().removePrefix("dm_").removePrefix("p2p_").removePrefix("0x")
                if (c.length in 16..64 && c.all { ch -> ch in '0'..'9' || ch in 'a'..'f' } && c != myPid) {
                    ids += c
                }
            }
        }
        ids.forEach { publishPeerAclForPeer(appCtx, it) }
    }

    private fun isAccountBurnedError(err: Throwable?): Boolean {
        val http = err as? com.anongram.app.features.auth.data.remote.HttpApiException
        if (http != null && http.statusCode == 410) return true
        val msg = err?.message.orEmpty()
        return msg.contains("account_burned", ignoreCase = true) ||
            msg.contains("410")
    }

    private fun handlePeerAccountDeleted(
        context: Context,
        rawPublicId: String,
        rawMasterVkHex: String = ""
    ) {
        val pid = rawPublicId.trim().removePrefix("dm_").removePrefix("p2p_").removePrefix("0x").lowercase()
        val vk = rawMasterVkHex.trim().removePrefix("dm_").removePrefix("p2p_").removePrefix("0x").lowercase()
        if (pid.isBlank() && vk.isBlank()) return
        if (pid.isNotBlank() && vk.isNotBlank()) {
            com.anongram.app.features.chats.direct.PeerPresenceStore.registerAlias(pid, vk)
        }
        if (pid.isNotBlank()) {
            com.anongram.app.features.chats.direct.DeletedAccountsStore.markDeleted(context, pid)
        }
        if (vk.isNotBlank()) {
            com.anongram.app.features.chats.direct.DeletedAccountsStore.markDeleted(context, vk)
        }
        com.anongram.app.features.chats.direct.PeerPresenceStore.markAccountDeleted(pid, vk)
        com.anongram.app.features.profile.appearance.ProfileAppearanceStore.clearPeerAppearance(pid, vk)
        syncScope.launch {
            InMemoryContactRepository.wipeDeletedPeerByPublicId(pid, vk)
            if (AnonGramEncryptedDb.isUnlocked()) {
                ChatsDbDao.purgeDeletedPeerData(pid, vk)
            }
        }
    }

    suspend fun refreshSinglePeerProfileFromServer(context: Context, rawPeerId: String) {
        val candidatePid = rawPeerId.trim().lowercase().removePrefix("dm_").removePrefix("p2p_").removePrefix("0x")
        if (candidatePid.length !in 16..64 || !candidatePid.all { it in '0'..'9' || it in 'a'..'f' }) return
        val appCtx = context.applicationContext
        val myPid = KeystoreVault(appCtx).loadIdentity()?.publicId?.trim()?.lowercase().orEmpty()
        if (candidatePid == myPid) return
        val metaRes = AuthRemoteApi.fetchAccountProfileMeta(appCtx, candidatePid, myPid)
        if (metaRes.isFailure && isAccountBurnedError(metaRes.exceptionOrNull())) {
            handlePeerAccountDeleted(appCtx, candidatePid)
            return
        }
        val remoteMeta = metaRes.getOrNull() ?: return
        val canonicalPid = remoteMeta.publicId.ifBlank { candidatePid }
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
        val spec = if (remoteMeta.hideAvatar || remoteMeta.blocked) null else remoteMeta.avatarSpec.trim().takeIf { it.isNotBlank() && !it.equals("null", true) }
        InMemoryContactRepository.updateAvatarByPublicId(canonicalPid, spec)
        InMemoryContactRepository.updateHandleByPublicId(canonicalPid, if (remoteMeta.blocked) "" else remoteMeta.handle)
        if (AnonGramEncryptedDb.isUnlocked()) {
            ChatsDbDao.updatePeerAvatar(canonicalPid, spec, remoteMeta.masterVkHex)
            if (!remoteMeta.blocked) {
                val bestTitle = remoteMeta.displayName.takeIf { it.isNotBlank() }
                    ?: remoteMeta.handle.removePrefix("@").takeIf { it.isNotBlank() }
                if (bestTitle != null) {
                    ChatsDbDao.updatePeerTitleIfNotContact(canonicalPid, remoteMeta.masterVkHex, bestTitle)
                }
            }
        }
        if (remoteMeta.profileAppearanceJson.isNotBlank()) {
            com.anongram.app.features.profile.appearance.ProfileAppearanceStore.applyRemotePeerAppearance(canonicalPid, remoteMeta.profileAppearanceJson)
            com.anongram.app.features.profile.appearance.ProfileAppearanceStore.applyRemotePeerAppearance("dm_$canonicalPid", remoteMeta.profileAppearanceJson)
        }
    }

    fun queryPeerPresence(peerIds: Collection<String>) {
        val client = clientRef.get() ?: return
        val clean = peerIds.map {
            it.trim().lowercase().removePrefix("dm_").removePrefix("p2p_").removePrefix("0x")
        }.filter { it.length in 16..64 && it.all { c -> c in '0'..'9' || c in 'a'..'f' } }.distinct()
        if (clean.isEmpty()) return
        client.enqueueJson(
            JSONObject().apply {
                put("type", "presence_query")
                put("peers", JSONArray(clean))
            }
        )
    }

    private fun queryKnownPeersPresence(context: Context) {
        val myPid = KeystoreVault(context).loadIdentity()?.publicId?.trim()?.lowercase().orEmpty()
        val ids = linkedSetOf<String>()
        if (AnonGramEncryptedDb.isUnlocked()) {
            ChatsDbDao.loadAllChatMeta().values.forEach { m ->
                listOf(m.chatId, m.fingerprint).forEach { raw ->
                    val c = raw.trim().lowercase().removePrefix("dm_").removePrefix("p2p_").removePrefix("0x")
                    if (c.length in 16..64 && c.all { ch -> ch in '0'..'9' || ch in 'a'..'f' } && c != myPid) {
                        ids += c
                    }
                }
            }
        }
        InMemoryContactRepository.contactsFlow.value.forEach { contact ->
            listOf(contact.publicIdHex, contact.fingerprint, contact.id).forEach { raw ->
                val c = raw.trim().lowercase().removePrefix("dm_").removePrefix("p2p_").removePrefix("0x")
                if (c.length in 16..64 && c.all { ch -> ch in '0'..'9' || ch in 'a'..'f' } && c != myPid) {
                    ids += c
                }
            }
        }
        if (ids.isNotEmpty()) {
            queryPeerPresence(ids)
        }
    }

    fun publishPrivacySync(context: Context) {
        val client = clientRef.get() ?: return
        com.anongram.app.features.settings.privacy.data.PrivacyPolicyStore.load(context)
        val policy = com.anongram.app.features.settings.privacy.data.PrivacyPolicyStore.state.value
        val hideLastSeen = policy.ruleOf(com.anongram.app.features.settings.privacy.data.PrivacyRuleKey.LAST_SEEN).audience ==
            com.anongram.app.features.settings.privacy.data.PrivacyAudience.NOBODY
        val hideAvatar = policy.ruleOf(com.anongram.app.features.settings.privacy.data.PrivacyRuleKey.PROFILE_PHOTOS).audience ==
            com.anongram.app.features.settings.privacy.data.PrivacyAudience.NOBODY
        val hideBio = policy.ruleOf(com.anongram.app.features.settings.privacy.data.PrivacyRuleKey.BIO).audience ==
            com.anongram.app.features.settings.privacy.data.PrivacyAudience.NOBODY
        val hideBirthday = policy.ruleOf(com.anongram.app.features.settings.privacy.data.PrivacyRuleKey.BIRTHDAY).audience ==
            com.anongram.app.features.settings.privacy.data.PrivacyAudience.NOBODY
        val allowVoice = policy.ruleOf(com.anongram.app.features.settings.privacy.data.PrivacyRuleKey.VOICE_MESSAGES).audience !=
            com.anongram.app.features.settings.privacy.data.PrivacyAudience.NOBODY
        val allowVideo = policy.ruleOf(com.anongram.app.features.settings.privacy.data.PrivacyRuleKey.VIDEO_MESSAGES).audience !=
            com.anongram.app.features.settings.privacy.data.PrivacyAudience.NOBODY
        val allowCalls = policy.ruleOf(com.anongram.app.features.settings.privacy.data.PrivacyRuleKey.CALLS).audience !=
            com.anongram.app.features.settings.privacy.data.PrivacyAudience.NOBODY
        val allowTyping = policy.ruleOf(com.anongram.app.features.settings.privacy.data.PrivacyRuleKey.TYPING).audience !=
            com.anongram.app.features.settings.privacy.data.PrivacyAudience.NOBODY
        client.enqueueJson(
            JSONObject().apply {
                put("type", "privacy_sync")
                put("hideLastSeen", hideLastSeen)
                put("hideAvatar", hideAvatar)
                put("hideBio", hideBio)
                put("hideBirthday", hideBirthday)
                put("allowVoice", allowVoice)
                put("allowVideo", allowVideo)
                put("allowCalls", allowCalls)
                put("allowTyping", allowTyping)
            }
        )
    }

    fun stop() {
        clientRef.getAndSet(null)?.stop()
        cachedSiblings = emptyList()
        lastSiblingsRefreshMs = 0L
        PendingMediaDownloadStore.resetMemory()
    }

    private suspend fun restoreOwnProfileFromServerIfEmpty(context: Context) {
        val vault = KeystoreVault(context)
        val identity = vault.loadIdentity() ?: return
        val publicId = identity.publicId.trim().lowercase()
        if (publicId.isBlank()) return
        val meta = AuthRemoteApi.fetchAccountProfileMeta(context, publicId).getOrNull() ?: return
        ProfileMetaStore.ensureLoaded(context)
        val cur = ProfileMetaStore.profileFlow.value
        val curName = cur?.displayName?.trim().orEmpty()
        val isGenericName = curName.isBlank() ||
            curName.equals("Anon", true) ||
            curName.equals("AnonUser", true) ||
            curName.equals("Пользователь", true) ||
            curName.startsWith("Anon_", ignoreCase = true)
        val srvName = meta.displayName.trim().takeIf { it.isNotBlank() && !it.equals("null", true) }
        val srvHandle = meta.handle.trim().takeIf { it.isNotBlank() && !it.equals("null", true) }
        val srvBio = meta.bio.trim().takeIf { it.isNotBlank() && !it.equals("null", true) }
        val srvBday = meta.birthday.trim().takeIf { it.isNotBlank() && !it.equals("null", true) }

        val resolvedName = if (isGenericName && srvName != null) srvName else null
        val resolvedHandle = if (cur?.username.isNullOrBlank() && srvHandle != null) srvHandle else null
        val resolvedBio = if (cur?.bio.isNullOrBlank() && srvBio != null) srvBio else null
        val resolvedBday = if (cur?.birthday.isNullOrBlank() && srvBday != null) srvBday else null

        if (resolvedName != null || resolvedHandle != null || resolvedBio != null || resolvedBday != null) {
            ProfileMetaStore.saveFields(
                context = context,
                displayName = resolvedName,
                username = resolvedHandle,
                bio = resolvedBio,
                birthday = resolvedBday
            )
            resolvedName?.let { vault.updateNickname(it) }
            resolvedHandle?.let { vault.updateHandle(it) }
            com.anongram.app.features.auth.data.MultiAccountStore.syncCurrentIdentity(context)
        }

        ProfileAvatarStore.restoreFromServerIfEmpty(
            context = context,
            primarySpec = meta.avatarSpec,
            avatarsJson = meta.avatarsJson
        )
        com.anongram.app.features.profile.appearance.ProfileAppearanceStore.restoreMyAppearanceFromServerIfEmpty(
            context = context,
            rawJson = meta.profileAppearanceJson
        )
    }

    private suspend fun syncPeerProfilesFromServer(context: Context) {
        if (!AnonGramEncryptedDb.isUnlocked()) return
        val myPid = KeystoreVault(context).loadIdentity()?.publicId?.trim()?.lowercase().orEmpty()
        val peerPids = linkedSetOf<String>()
        ChatsDbDao.loadAllChatMeta().values.forEach { m ->
            val candidate = when {
                m.chatId.startsWith("dm_") -> m.chatId.removePrefix("dm_")
                else -> m.fingerprint.removePrefix("0x")
            }.trim().lowercase()
            if (candidate.length in 32..64 && candidate.all { it in '0'..'9' || it in 'a'..'f' } && candidate != myPid) {
                peerPids += candidate
            }
        }
        InMemoryContactRepository.contactsFlow.value.forEach { c ->
            val candidate = c.publicIdHex.ifBlank { c.fingerprint.removePrefix("0x") }.trim().lowercase()
            if (candidate.length in 32..64 && candidate.all { it in '0'..'9' || it in 'a'..'f' } && candidate != myPid) {
                peerPids += candidate
            }
        }
        for (pid in peerPids) {
            val metaRes = AuthRemoteApi.fetchAccountProfileMeta(context, pid, myPid)
            if (metaRes.isFailure && isAccountBurnedError(metaRes.exceptionOrNull())) {
                handlePeerAccountDeleted(context, pid)
                continue
            }
            val remoteMeta = metaRes.getOrNull() ?: continue
            val canonicalPid = remoteMeta.publicId.ifBlank { pid }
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
            ChatsDbDao.updatePeerAvatar(canonicalPid, spec, remoteMeta.masterVkHex)
            val bestTitle = remoteMeta.displayName.takeIf { it.isNotBlank() }
                ?: remoteMeta.handle.removePrefix("@").takeIf { it.isNotBlank() }
            if (bestTitle != null) {
                ChatsDbDao.updatePeerTitleIfNotContact(canonicalPid, remoteMeta.masterVkHex, bestTitle)
            }
            if (remoteMeta.profileAppearanceJson.isNotBlank()) {
                com.anongram.app.features.profile.appearance.ProfileAppearanceStore.applyRemotePeerAppearance(canonicalPid, remoteMeta.profileAppearanceJson)
                com.anongram.app.features.profile.appearance.ProfileAppearanceStore.applyRemotePeerAppearance("dm_$canonicalPid", remoteMeta.profileAppearanceJson)
            }
        }
    }

    fun publishOwnAvatarUpdate(context: Context, onlyIfChanged: Boolean = false) {
        val appCtx = context.applicationContext
        syncScope.launch {
            val vault = KeystoreVault(appCtx)
            val identity = vault.loadIdentity() ?: return@launch
            val publicId = identity.publicId.trim().lowercase()
            if (publicId.isBlank()) return@launch
            ProfileAvatarStore.ensureLoaded(appCtx)
            val currentAvatar = ProfileAvatarStore.avatar.value
            val spec = ProfileAvatarStore.encodeContactAvatarSpec(currentAvatar, appCtx).orEmpty()
            val avatarsJson = ProfileAvatarStore.encodeAllAvatarsForServer(appCtx)

            val prefs = appCtx.getSharedPreferences("anongram_avatar_sync_state", Context.MODE_PRIVATE)
            val prefKey = "synced_av_$publicId"
            val currentDigest = "${spec.length}:${spec.hashCode()}:${avatarsJson.hashCode()}"
            if (onlyIfChanged && prefs.getString(prefKey, null) == currentDigest) {
                return@launch
            }

            val nonce = AuthRemoteApi.fetchChallenge(appCtx, publicId, "set_avatar").getOrNull() ?: return@launch
            val isMaster = vault.isMasterDevice()
            val deviceIdHex = if (isMaster) "" else vault.loadDeviceIdHex().lowercase()
            val actorTag = if (deviceIdHex.isBlank()) "master" else deviceIdHex
            val payload = KeyGenerator.buildAuthSigningMessage(
                action = "set_avatar",
                publicId = publicId,
                nonce = nonce,
                extra = "$actorTag:${spec.length}"
            )

            var edHex = ""
            var mlB64 = ""
            if (isMaster) {
                val phrase = vault.loadSeedPhrase() ?: return@launch
                val hybrid = KeyGenerator.signHybridWithSeedPhrase(phrase, payload)
                edHex = hybrid.ed25519Hex
                mlB64 = hybrid.mldsaBase64
            } else {
                val seedHex = vault.loadDeviceSeedHex() ?: return@launch
                val bytes = runCatching { KeyGenerator.hexToBytes(seedHex) }.getOrNull() ?: return@launch
                edHex = KeyGenerator.bytesToHex(KeyGenerator.signEd25519(bytes, payload))
            }

            val res = AuthRemoteApi.publishAccountAvatar(
                context = appCtx,
                publicId = publicId,
                deviceIdHex = deviceIdHex,
                avatarSpec = spec,
                nonce = nonce,
                ed25519Hex = edHex,
                mldsaBase64 = mlB64,
                avatarsJson = avatarsJson
            )
            if (res.isSuccess) {
                prefs.edit().putString(prefKey, currentDigest).apply()
            }
        }
    }

    fun publishOwnAppearanceUpdate(context: Context, onlyIfChanged: Boolean = false) {
        val appCtx = context.applicationContext
        syncScope.launch {
            val vault = KeystoreVault(appCtx)
            val identity = vault.loadIdentity() ?: return@launch
            val publicId = identity.publicId.trim().lowercase()
            if (publicId.isBlank()) return@launch
            val appearanceStore = com.anongram.app.features.profile.appearance.ProfileAppearanceStore
            appearanceStore.ensureLoaded(appCtx)
            val appearanceJson = appearanceStore.encodeAppearanceJson(appearanceStore.myAppearance.value)

            val prefs = appCtx.getSharedPreferences("anongram_avatar_sync_state", Context.MODE_PRIVATE)
            val prefKey = "synced_app_$publicId"
            val currentDigest = "${appearanceJson.length}:${appearanceJson.hashCode()}"
            if (onlyIfChanged && prefs.getString(prefKey, null) == currentDigest) {
                return@launch
            }

            val nonce = AuthRemoteApi.fetchChallenge(appCtx, publicId, "set_appearance").getOrNull() ?: return@launch
            val isMaster = vault.isMasterDevice()
            val deviceIdHex = if (isMaster) "" else vault.loadDeviceIdHex().lowercase()
            val actorTag = if (deviceIdHex.isBlank()) "master" else deviceIdHex
            val payload = KeyGenerator.buildAuthSigningMessage(
                action = "set_appearance",
                publicId = publicId,
                nonce = nonce,
                extra = "$actorTag:${appearanceJson.length}"
            )

            var edHex = ""
            var mlB64 = ""
            if (isMaster) {
                val phrase = vault.loadSeedPhrase() ?: return@launch
                val hybrid = KeyGenerator.signHybridWithSeedPhrase(phrase, payload)
                edHex = hybrid.ed25519Hex
                mlB64 = hybrid.mldsaBase64
            } else {
                val seedHex = vault.loadDeviceSeedHex() ?: return@launch
                val bytes = runCatching { KeyGenerator.hexToBytes(seedHex) }.getOrNull() ?: return@launch
                edHex = KeyGenerator.bytesToHex(KeyGenerator.signEd25519(bytes, payload))
            }

            val res = AuthRemoteApi.publishAccountAppearance(
                context = appCtx,
                publicId = publicId,
                deviceIdHex = deviceIdHex,
                profileAppearanceJson = appearanceJson,
                nonce = nonce,
                ed25519Hex = edHex,
                mldsaBase64 = mlB64
            )
            if (res.isSuccess) {
                prefs.edit().putString(prefKey, currentDigest).apply()
            }
        }
    }

    /**
     * Отправляет новое или отредактированное сообщение (включая зашифрованные медиа-блобы)
     * всем остальным активным устройствам текущего аккаунта.
     */
    fun triggerPostOfflineSyncIfStarted(context: Context) {
        val appCtx = context.applicationContext
        if (clientRef.get() == null) return
        syncScope.launch {
            refreshSiblings(appCtx, force = true)
            restoreOwnProfileFromServerIfEmpty(appCtx)
            publishOwnAvatarUpdate(appCtx, onlyIfChanged = false)
            publishOwnAppearanceUpdate(appCtx, onlyIfChanged = false)
            publishFullProfileSync(appCtx)
            flushPendingOutboxForActiveAccount(appCtx)
        }
    }

    private fun handleEnvelopeAckResult(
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
        if (kind == "sib_only" || kind == "peer") {
            if (ok) {
                PendingOutboxStore.removeAndMarkDelivered(appCtx, scope, chatId, messageId, recordReceipt = true)
                AnonBackgroundSyncScheduler.emitDelivered(DeliveredMessageNotice(scope, chatId, messageId))
            } else {
                PendingOutboxStore.markAttempt(appCtx, scope, chatId, messageId, err ?: "ws_delivery_failed")
                AnonBackgroundSyncScheduler.enqueueImmediate(appCtx)
            }
        }
    }

    private suspend fun flushPendingOutboxForActiveAccount(context: Context) {
        val appCtx = context.applicationContext
        val creds = loadCredentials(appCtx) ?: return
        val accountScope = AnonGramEncryptedDb.normalizeScope(creds.publicId)
        val items = PendingOutboxStore.listForAccount(appCtx, accountScope)
        if (items.isEmpty()) return
        val siblingTargets = getSiblingTargets(appCtx)
        var anyDeferred = false
        for (item in items) {
            val body = runCatching { JSONObject(item.baseBodyJson) }.getOrNull() ?: continue
            val peerId = item.peerPublicId?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
            if (siblingTargets.isNotEmpty()) {
                val track = if (peerId == null) "${accountScope}|${item.chatId}|${item.messageId}|sib_only" else null
                sealAndSend(creds.publicId, "anongram/md-sync/v1", siblingTargets, body, trackingId = track)
            }
            if (peerId != null) {
                val pTargets = getPeerTargets(appCtx, peerId)
                if (pTargets.isNotEmpty()) {
                    sealAndSend(
                        recipientPublicId = peerId,
                        aadPrefix = "anongram/p2p-sync/v1",
                        targets = pTargets,
                        body = body,
                        trackingId = "${accountScope}|${item.chatId}|${item.messageId}|peer"
                    )
                } else {
                    PendingOutboxStore.markAttempt(appCtx, accountScope, item.chatId, item.messageId, "peer_devices_unavailable")
                    anyDeferred = true
                }
            } else if (siblingTargets.isEmpty()) {
                PendingOutboxStore.removeAndMarkDelivered(appCtx, accountScope, item.chatId, item.messageId, recordReceipt = true)
                AnonBackgroundSyncScheduler.emitDelivered(DeliveredMessageNotice(accountScope, item.chatId, item.messageId))
            }
        }
        if (anyDeferred) {
            AnonBackgroundSyncScheduler.enqueueImmediate(appCtx)
        }
    }

    fun publishMessageUpsert(chatId: String, message: ChatMessage) {
        if (chatId.startsWith("otp_") || com.anongram.app.features.devai.DevAiChatEngine.isDevSession(chatId)) return
        val ctx = appContext ?: AnonGramEncryptedDb.getAppContextOrNull() ?: return
        val dedupKey = "${chatId}|${message.id}|${message.isEdited}|${message.text.hashCode()}|${message.attachment?.hashCode() ?: 0}"
        if (recentMessageCache.get(dedupKey) == true) return
        recentMessageCache.put(dedupKey, true)

        syncScope.launch {
            val creds = loadCredentials(ctx) ?: return@launch
            val accountScope = AnonGramEncryptedDb.normalizeScope(creds.publicId)
            val meta = ChatsDbDao.loadAllChatMeta()[chatId]
            val peerPublicId = resolvePeerPublicId(chatId, meta, creds.publicId)
            val siblingTargets = getSiblingTargets(ctx)
            val peerTargets = if (peerPublicId != null) getPeerTargets(ctx, peerPublicId) else emptyList()

            val sanitizedMsg = if (message.forwardedFrom != null) {
                message.copy(forwardedFrom = null)
            } else {
                message
            }
            val payloadJson = ChatsDbDao.encodeMessagePayload(sanitizedMsg)

            val mediaBlobs = JSONArray()
            val mediaRelay = JSONArray()
            var totalInlineBytes = 0
            val expectedAcks = (siblingTargets.size + peerTargets.size).coerceAtLeast(1)
            val edSeedForMedia = loadMyEd25519Seed(ctx)
            for (ref in collectMediaRefs(sanitizedMsg.attachment)) {
                val info = MediaVaultManager.getIndexedMetadata(ref.fileId)
                val maxAllowedBytes = 64L * 1024L * 1024L
                if (info != null && info.sizeBytes > maxAllowedBytes) continue
                val bytes = MediaVaultManager.decryptToBytes(
                    fileId = ref.fileId,
                    cacheInRam = false,
                    maxBytes = maxAllowedBytes.toInt()
                ) ?: continue
                val cat = info?.category ?: ref.category
                val catFolder = cat.folderName
                val mime = info?.mimeType ?: ref.defaultMime
                val dur = info?.durationMs ?: 0L
                val thumbB64 = if (cat == MediaVaultCategory.PHOTO || cat == MediaVaultCategory.VIDEO) {
                    RelayMediaTransferManager.generateMicroThumbB64(
                        context = ctx,
                        plainBytes = bytes,
                        isVideo = cat == MediaVaultCategory.VIDEO,
                        vaultUri = MediaVaultManager.buildVaultUri(ref.fileId)
                    )
                } else ""

                val uploaded = if (edSeedForMedia != null) {
                    RelayMediaTransferManager.uploadEncryptedBlob(
                        context = ctx,
                        publicId = creds.publicId,
                        deviceIdHex = creds.deviceId,
                        ed25519Seed = edSeedForMedia,
                        plainBytes = bytes,
                        fileId = ref.fileId,
                        categoryFolder = catFolder,
                        mimeType = mime,
                        durationMs = dur,
                        expectedAcks = expectedAcks,
                        thumbB64 = thumbB64
                    )
                } else null

                if (uploaded != null) {
                    mediaRelay.put(
                        JSONObject().apply {
                            put("fileId", uploaded.fileId)
                            put("blobId", uploaded.blobId)
                            put("mediaKeyB64", uploaded.mediaKeyB64)
                            put("category", uploaded.categoryFolder)
                            put("mimeType", uploaded.mimeType)
                            put("durationMs", uploaded.durationMs)
                            put("sizeBytes", uploaded.sizeBytes)
                            if (uploaded.thumbB64.isNotBlank()) put("thumbB64", uploaded.thumbB64)
                        }
                    )
                } else if (bytes.size <= MAX_INLINE_MEDIA_BYTES &&
                    totalInlineBytes + bytes.size <= MAX_TOTAL_MEDIA_BYTES
                ) {
                    totalInlineBytes += bytes.size
                    mediaBlobs.put(
                        JSONObject().apply {
                            put("fileId", ref.fileId)
                            put("category", catFolder)
                            put("mimeType", mime)
                            put("durationMs", dur)
                            put("b64", Base64.getEncoder().encodeToString(bytes))
                        }
                    )
                }
            }
            edSeedForMedia?.fill(0)

            val senderProfile = ProfileMetaStore.profileFlow.value
            val senderIdentity = runCatching { KeystoreVault(ctx).loadIdentity() }.getOrNull()
            val senderName = senderProfile?.displayName?.takeIf { it.isNotBlank() && !it.equals("null", true) }
                ?: senderIdentity?.nickname?.takeIf { it.isNotBlank() && !it.equals("null", true) }
                ?: senderIdentity?.handle?.removePrefix("@")?.takeIf { it.isNotBlank() }
                ?: "Anon ${creds.publicId.take(6).uppercase()}"
            val senderHandle = senderIdentity?.handle?.takeIf { it.isNotBlank() && !it.equals("null", true) }
                ?: senderProfile?.username?.takeIf { it.isNotBlank() && !it.equals("null", true) }
            val senderAvatarSpec = (ProfileAvatarStore.avatar.value as? com.anongram.app.features.profile.avatar.ProfileAvatar.Emoji)?.let {
                "emoji|${it.emoji}|${it.bgStartArgb}|${it.bgEndArgb}"
            }

            val baseBody = JSONObject().apply {
                put("kind", "chat_msg_upsert")
                put("chatId", chatId)
                put("senderMeta", JSONObject().apply {
                    put("publicId", creds.publicId)
                    put("name", senderName)
                    if (!senderHandle.isNullOrBlank()) put("handle", senderHandle)
                    if (!senderAvatarSpec.isNullOrBlank()) put("avatarSpec", senderAvatarSpec)
                })
                if (meta != null) {
                    put("chatMeta", JSONObject().apply {
                        put("title", meta.title)
                        put("chatType", meta.chatType)
                        put("fingerprint", meta.fingerprint)
                        put("lastPreview", meta.lastPreview)
                        put("lastTs", meta.lastTs)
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
                if (mediaRelay.length() > 0) {
                    put("mediaRelay", mediaRelay)
                }
                if (mediaBlobs.length() > 0) {
                    put("mediaBlobs", mediaBlobs)
                }
            }

            val isOutgoing = sanitizedMsg.direction == MessageDirection.OUTGOING
            val needsOutbox = isOutgoing && !sanitizedMsg.isEdited && (peerPublicId != null || siblingTargets.isNotEmpty())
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

            val clientAuthed = clientRef.get()?.isAuthed?.value == true
            val regPending = com.anongram.app.features.auth.registration.data.PendingRegistrationSyncManager
                .isPending(ctx, creds.publicId)

            if (regPending || !com.anongram.app.features.settings.dev.data.DevModeStore.isNetworkEnabled()) {
                if (needsOutbox) AnonBackgroundSyncScheduler.enqueueImmediate(ctx)
                return@launch
            }

            if (siblingTargets.isNotEmpty()) {
                val trackSib = if (isOutgoing && peerPublicId == null) "${accountScope}|${chatId}|${sanitizedMsg.id}|sib_only" else null
                sealAndSend(
                    recipientPublicId = creds.publicId,
                    aadPrefix = "anongram/md-sync/v1",
                    targets = siblingTargets,
                    body = baseBody,
                    trackingId = trackSib
                )
            }
            if (peerPublicId != null && isOutgoing) {
                if (peerTargets.isNotEmpty() && clientAuthed) {
                    sealAndSend(
                        recipientPublicId = peerPublicId,
                        aadPrefix = "anongram/p2p-sync/v1",
                        targets = peerTargets,
                        body = baseBody,
                        trackingId = "${accountScope}|${chatId}|${sanitizedMsg.id}|peer"
                    )
                } else {
                    AnonBackgroundSyncScheduler.enqueueImmediate(ctx)
                }
            }
        }
    }

    fun publishMessageDelete(chatId: String, messageId: String) {
        if (chatId.startsWith("otp_")) return
        val ctx = appContext ?: AnonGramEncryptedDb.getAppContextOrNull() ?: return
        syncScope.launch {
            val creds = loadCredentials(ctx) ?: return@launch
            val targets = getSiblingTargets(ctx)
            if (targets.isEmpty()) return@launch
            val body = JSONObject().apply {
                put("kind", "chat_msg_delete")
                put("chatId", chatId)
                put("messageId", messageId)
            }
            sealAndSend(
                recipientPublicId = creds.publicId,
                aadPrefix = "anongram/md-sync/v1",
                targets = targets,
                body = body
            )
        }
    }

    fun publishChatClear(chatId: String) {
        if (chatId.startsWith("otp_")) return
        val ctx = appContext ?: AnonGramEncryptedDb.getAppContextOrNull() ?: return
        syncScope.launch {
            val creds = loadCredentials(ctx) ?: return@launch
            val targets = getSiblingTargets(ctx)
            if (targets.isEmpty()) return@launch
            val body = JSONObject().apply {
                put("kind", "chat_clear")
                put("chatId", chatId)
            }
            sealAndSend(
                recipientPublicId = creds.publicId,
                aadPrefix = "anongram/md-sync/v1",
                targets = targets,
                body = body
            )
        }
    }

    private fun sealAndSend(
        recipientPublicId: String,
        aadPrefix: String,
        targets: List<Pair<String, ByteArray>>,
        body: JSONObject,
        trackingId: String? = null
    ) {
        val cleanRecipient = recipientPublicId.trim().lowercase()
        val aad = "$aadPrefix|$cleanRecipient".toByteArray(StandardCharsets.UTF_8)
        val plain = body.toString().toByteArray(StandardCharsets.UTF_8)
        val sealed = MultiDeviceWsCipher.sealForDevices(plain, aad, targets) ?: return
        val frame = JSONObject().apply {
            put("type", "multi_envelope")
            put("recipientId", cleanRecipient)
            put("shieldLevel", SHIELD_LEVEL)
            put("ciphertextB64", sealed.ciphertextB64)
            put("wraps", JSONArray().apply {
                sealed.wraps.forEach { w ->
                    put(JSONObject().apply {
                        put("targetDeviceId", w.targetDeviceId)
                        put("wrappedCekB64", w.wrappedCekB64)
                    })
                }
            })
        }
        appContext?.let { ctx ->
            com.anongram.app.features.settings.data_storage.data.NetworkTrafficTracker.recordSent(
                ctx,
                com.anongram.app.features.settings.data_storage.data.TrafficCategory.MESSAGES,
                plain.size.toLong()
            )
        }
        clientRef.get()?.enqueueJson(frame, trackingId = trackingId)
    }

    private fun resolvePeerPublicId(
        chatId: String,
        meta: PersistedChatMeta?,
        myPublicId: String
    ): String? {
        if (chatId == "0" || chatId.startsWith("dev_") || chatId.startsWith("otp_")) return null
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

    private val cachedPeerTargets = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, List<Pair<String, ByteArray>>>>()

    private suspend fun getPeerTargets(
        context: Context,
        peerPublicId: String
    ): List<Pair<String, ByteArray>> {
        val key = peerPublicId.trim().lowercase()
        val now = System.currentTimeMillis()
        val cached = cachedPeerTargets[key]
        if (cached != null && cached.second.isNotEmpty() && now - cached.first < 60_000L) {
            if (now - cached.first > 20_000L) {
                syncScope.launch { fetchAndCachePeerTargets(context, key) }
            }
            return cached.second
        }
        return fetchAndCachePeerTargets(context, key)
    }

    private suspend fun fetchAndCachePeerTargets(
        context: Context,
        cleanPeerKey: String
    ): List<Pair<String, ByteArray>> {
        val devJson = AuthRemoteApi.fetchAccountDevices(context, cleanPeerKey).getOrNull()
            ?: return cachedPeerTargets[cleanPeerKey]?.second.orEmpty()
        val arr = devJson.optJSONArray("devices") ?: return emptyList()
        val list = buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                if (o.optBoolean("revoked", false)) continue
                val devId = o.optString("deviceIdHex", o.optString("device_id", "")).trim().lowercase()
                val pkHex = o.optString("devicePkHex", o.optString("ed25519VkHex", "")).trim()
                val pkBytes = runCatching { KeyGenerator.hexToBytes(pkHex) }.getOrNull()
                if (devId.isNotBlank() && pkBytes != null && pkBytes.size == 32) {
                    add(devId to pkBytes)
                }
            }
        }
        if (list.isNotEmpty()) {
            cachedPeerTargets[cleanPeerKey] = System.currentTimeMillis() to list
        }
        return list
    }

    private fun handleIncomingEnvelope(context: Context, envelope: JSONObject) {
        val msgType = envelope.optString("type")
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
                    handlePeerAccountDeleted(context, pid, vk)
                    continue
                }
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
                    if (metaRes.isFailure && isAccountBurnedError(metaRes.exceptionOrNull())) {
                        handlePeerAccountDeleted(context, pid, vk)
                        return@launch
                    }
                    val remoteMeta = metaRes.getOrNull()
                    if (remoteMeta != null) {
                        val canonicalPid = remoteMeta.publicId.ifBlank { pid }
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
        if (msgType == "peer_profile_updated") {
            val pid = envelope.optString("publicId", "").trim().lowercase()
            val vk = envelope.optString("masterVkHex", "").trim().lowercase()
            if (pid.isBlank()) return
            if (vk.isNotBlank()) {
                com.anongram.app.features.chats.direct.PeerPresenceStore.registerAlias(pid, vk)
            }
            val hideAvatar = envelope.optBoolean("hideAvatar", false)
            val avatarSpec = if (hideAvatar) "" else envelope.optString("avatarSpec", "").trim()
            val displayName = envelope.optString("displayName", "").trim()
            val handle = envelope.optString("handle", "").trim()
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
                allowTyping = if (envelope.has("allowTyping")) envelope.optBoolean("allowTyping", true) else null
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
            handlePeerAccountDeleted(context, pid, vk)
            return
        }
        if (msgType == "typing") {
            val from = envelope.optString("from", "").trim().lowercase()
            val vk = envelope.optString("fromMasterVkHex", "").trim().lowercase()
            if (from.isNotBlank()) {
                if (vk.isNotBlank()) {
                    com.anongram.app.features.chats.direct.PeerPresenceStore.registerAlias(from, vk)
                }
                com.anongram.app.features.chats.direct.PeerPresenceStore.markActive(from, masterVkHex = vk)
                val isTyping = envelope.optBoolean("isTyping", true)
                val activity = envelope.optString("activity", "").ifBlank { null }
                typingClearJobs.remove(from)?.cancel()
                if (isTyping) {
                    val label = activity ?: "typing"
                    _typingPeers.value = _typingPeers.value.toMutableMap().apply {
                        put(from, label)
                        if (vk.isNotBlank()) put(vk, label)
                    }
                    typingClearJobs[from] = syncScope.launch {
                        kotlinx.coroutines.delay(2200L)
                        _typingPeers.value = _typingPeers.value.toMutableMap().apply {
                            remove(from)
                            if (vk.isNotBlank()) remove(vk)
                        }
                    }
                } else {
                    _typingPeers.value = _typingPeers.value.toMutableMap().apply {
                        remove(from)
                        if (vk.isNotBlank()) remove(vk)
                    }
                }
                _peerTypingFlow.tryEmit(Triple(from, isTyping, activity))
            }
            return
        }
        if (msgType == "read_receipt") {
            val from = envelope.optString("from", "").trim().lowercase()
            val vk = envelope.optString("fromMasterVkHex", "").trim().lowercase()
            if (from.isNotBlank()) {
                if (vk.isNotBlank()) {
                    com.anongram.app.features.chats.direct.PeerPresenceStore.registerAlias(from, vk)
                }
                com.anongram.app.features.chats.direct.PeerPresenceStore.markActive(from, masterVkHex = vk)
                if (com.anongram.app.features.settings.privacy.data.PrivacyPolicyStore.state.value.readReceiptsEnabled) {
                    val lastReadId = envelope.optString("lastReadId", "")
                    _peerReadFlow.tryEmit(from to lastReadId)
                    syncScope.launch {
                        if (AnonGramEncryptedDb.isUnlocked()) {
                            ChatsDbDao.markOutgoingMessagesReadByPeer(from, vk)
                        }
                    }
                }
            }
            return
        }
        if (msgType == "profile_appearance_updated") {
            val pid = envelope.optString("publicId", "").trim().lowercase()
            if (pid.isBlank()) return
            val appearanceJson = envelope.optString("profileAppearanceJson", "").trim()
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
        syncScope.launch {
            val creds = loadCredentials(context) ?: return@launch
            val senderId = envelope.optString("senderId", "").trim().lowercase()
            val senderDeviceId = envelope.optString("senderDeviceId", "").trim().lowercase()
            if (senderId.isBlank()) return@launch
            val isSelfSync = senderId.equals(creds.publicId, ignoreCase = true)
            if (isSelfSync && senderDeviceId.equals(creds.deviceId, ignoreCase = true)) {
                return@launch
            }
            if (!AnonGramEncryptedDb.isUnlocked()) return@launch

            val myEdSeed = loadMyEd25519Seed(context) ?: return@launch
            val wrappedCekB64 = envelope.optString("wrappedCekB64", "")
            val ciphertextB64 = envelope.optString("ciphertextB64", "")
            val aadPrefix = if (isSelfSync) "anongram/md-sync/v1" else "anongram/p2p-sync/v1"
            val aad = "$aadPrefix|${creds.publicId}".toByteArray(StandardCharsets.UTF_8)
            val plainBytes = MultiDeviceWsCipher.openForDevice(
                myDeviceId = creds.deviceId,
                myEd25519Seed32 = myEdSeed,
                wrappedCekB64 = wrappedCekB64,
                ciphertextB64 = ciphertextB64,
                aad = aad
            )
            myEdSeed.fill(0)
            plainBytes ?: return@launch
            com.anongram.app.features.settings.data_storage.data.NetworkTrafficTracker.recordReceived(
                context,
                com.anongram.app.features.settings.data_storage.data.TrafficCategory.MESSAGES,
                plainBytes.size.toLong()
            )

            val body = runCatching {
                JSONObject(String(plainBytes, StandardCharsets.UTF_8))
            }.getOrNull() ?: return@launch

            when (body.optString("kind")) {
                "chat_msg_upsert" -> applyIncomingMessageUpsert(
                    context = context,
                    body = body,
                    isSelfSync = isSelfSync,
                    peerSenderPublicId = senderId
                )
                "chat_msg_delete" -> if (isSelfSync) {
                    val chatId = body.optString("chatId", "")
                    val messageId = body.optString("messageId", "")
                    if (chatId.isNotBlank() && messageId.isNotBlank()) {
                        ChatsDbDao.markMessageDeleted(messageId)
                        ChatsDbDao.notifyChatUpdated(chatId)
                    }
                }
                "chat_clear" -> {
                    val rawChatId = body.optString("chatId", "")
                    val targetChatId = if (isSelfSync) {
                        rawChatId
                    } else {
                        val existingChats = ChatsDbDao.loadAllChatMeta()
                        existingChats.values.firstOrNull {
                            it.chatId == "dm_$senderId" ||
                                it.fingerprint.removePrefix("0x").equals(senderId, ignoreCase = true)
                        }?.chatId ?: "dm_$senderId"
                    }
                    if (targetChatId.isNotBlank()) {
                        ChatsDbDao.clearChatMessages(targetChatId)
                        ChatsDbDao.notifyChatUpdated(targetChatId)
                    }
                }
                "chat_delete" -> {
                    val rawChatId = body.optString("chatId", "")
                    val targetChatId = if (isSelfSync) {
                        rawChatId
                    } else {
                        val existingChats = ChatsDbDao.loadAllChatMeta()
                        existingChats.values.firstOrNull {
                            it.chatId == "dm_$senderId" ||
                                it.fingerprint.removePrefix("0x").equals(senderId, ignoreCase = true)
                        }?.chatId ?: "dm_$senderId"
                    }
                    if (targetChatId.isNotBlank()) {
                        ChatsDbDao.deleteChatMeta(targetChatId)
                        ChatsDbDao.notifyChatUpdated(targetChatId)
                    }
                }
            }
        }
    }

    private fun applyIncomingMessageUpsert(
        context: Context,
        body: JSONObject,
        isSelfSync: Boolean,
        peerSenderPublicId: String
    ) {
        val rawChatId = body.optString("chatId", "").ifBlank { return }
        if (rawChatId.startsWith("otp_")) return
        val existingChats = ChatsDbDao.loadAllChatMeta()
        val chatId = if (isSelfSync) {
            rawChatId
        } else {
            existingChats.values.firstOrNull {
                it.chatId == "dm_$peerSenderPublicId" ||
                    it.fingerprint.removePrefix("0x").equals(peerSenderPublicId, ignoreCase = true)
            }?.chatId ?: "dm_$peerSenderPublicId"
        }

        val blobs = body.optJSONArray("mediaBlobs")
        if (blobs != null) {
            for (i in 0 until blobs.length()) {
                val item = blobs.optJSONObject(i) ?: continue
                val fileId = item.optString("fileId", "")
                if (fileId.isBlank()) continue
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
        if (relayMedia != null) {
            for (i in 0 until relayMedia.length()) {
                val item = relayMedia.optJSONObject(i) ?: continue
                val fileId = item.optString("fileId", "")
                val blobId = item.optString("blobId", "")
                val mediaKeyB64 = item.optString("mediaKeyB64", "")
                if (fileId.isBlank() || blobId.isBlank() || mediaKeyB64.isBlank()) continue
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
                PendingMediaDownloadStore.enqueue(desc)
                if (isSelfSync || AutoDownloadPreferences.shouldAutoDownload(context, cat, sizeBytes)) {
                    syncScope.launch {
                        RelayMediaTransferManager.downloadAndStoreBlob(context, desc)
                    }
                }
            }
        }

        val mObj = body.optJSONObject("msg") ?: return
        val msgId = mObj.optString("id", "").ifBlank { return }
        val decoded = ChatsDbDao.decodeMessage(
            id = msgId,
            senderId = mObj.optString("direction", "OUTGOING"),
            body = mObj.optString("text", ""),
            replyToId = mObj.optString("replyToId", "").ifEmpty { null },
            statusOrd = mObj.optInt("statusOrd", 2),
            payloadRaw = mObj.optString("payloadRaw", "{}"),
            createdAt = mObj.optLong("epochMs", System.currentTimeMillis()),
            isEdited = mObj.optBoolean("isEdited", false)
        )
        val isTargetChatOpen = !isSelfSync && activeOpenChatId?.let {
            com.anongram.app.features.chats.direct.PeerPresenceStore.matchesPeer(it, chatId) ||
                it.equals(chatId, ignoreCase = true)
        } == true
        val cleanMsg = decoded.let { m ->
            val base = if (m.forwardedFrom != null) m.copy(forwardedFrom = null) else m
            if (isSelfSync) base else base.copy(
                direction = MessageDirection.INCOMING,
                status = MessageStatus.READ,
                isUnread = !isTargetChatOpen
            )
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
        recentMessageCache.put(dedupKey, true)

        val metaObj = body.optJSONObject("chatMeta")
        val senderMeta = body.optJSONObject("senderMeta")
        val existing = existingChats[chatId]
        if (!isSelfSync) {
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
            val resolvedMeta = PersistedChatMeta(
                chatId = chatId,
                title = savedContact?.name?.takeIf { it.isNotBlank() }
                    ?: existing?.title?.takeIf { it.isNotBlank() && !it.startsWith("Anon ") }
                    ?: senderName,
                chatType = "direct",
                fingerprint = peerSenderPublicId,
                lastPreview = cleanMsg.text.ifBlank { "Медиа" },
                lastTs = maxOf(cleanMsg.epochMs, existing?.lastTs ?: 0L),
                unreadCount = if (isTargetChatOpen) 0 else (existing?.unreadCount ?: 0) + 1,
                isPinned = existing?.isPinned ?: false,
                isArchived = false,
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
                isDeleted = false
            )
            ChatsDbDao.upsertChatMeta(resolvedMeta)
        }

        ChatsDbDao.upsertMessage(chatId, cleanMsg)
        ChatsDbDao.notifyChatUpdated(chatId)
        if (isTargetChatOpen) {
            sendPeerReadReceipt(chatId, cleanMsg.id)
        }
    }

    private suspend fun getSiblingTargets(context: Context): List<Pair<String, ByteArray>> {
        val now = System.currentTimeMillis()
        if (cachedSiblings.isEmpty() || now - lastSiblingsRefreshMs > 15_000L) {
            refreshSiblings(context, force = false)
        }
        return cachedSiblings
    }

    private suspend fun refreshSiblings(context: Context, force: Boolean) {
        val now = System.currentTimeMillis()
        if (!force && now - lastSiblingsRefreshMs < 5_000L) return
        val creds = loadCredentials(context) ?: return
        val snapshot = DeviceLinkCoordinator.fetchDevicesSnapshot(context).getOrNull() ?: return
        val siblings = snapshot.devices.mapNotNull { dev ->
            if (dev.revoked || dev.deviceIdHex.equals(creds.deviceId, ignoreCase = true)) {
                null
            } else {
                val edPub = runCatching { KeyGenerator.hexToBytes(dev.ed25519VkHex) }.getOrNull()
                if (edPub != null && edPub.size == 32) {
                    dev.deviceIdHex.lowercase() to edPub
                } else null
            }
        }
        cachedSiblings = siblings
        lastSiblingsRefreshMs = System.currentTimeMillis()
    }

    private fun loadCredentials(context: Context): RelayWsSyncClient.Credentials? {
        val vault = KeystoreVault(context)
        if (!vault.hasSession()) return null
        val identity = vault.loadIdentity() ?: return null
        val deviceId = vault.loadDeviceIdHex().ifBlank { return null }.lowercase()
        return RelayWsSyncClient.Credentials(
            publicId = identity.publicId.lowercase(),
            deviceId = deviceId,
            isMaster = vault.isMasterDevice()
        )
    }

    private fun loadMyEd25519Seed(context: Context): ByteArray? {
        val vault = KeystoreVault(context)
        val identity = vault.loadIdentity() ?: return null
        return if (vault.isMasterDevice()) {
            val phrase = vault.loadSeedPhrase() ?: return null
            KeyGenerator.deriveMasterEd25519SigningSeed(
                seedPhrase = phrase,
                passphrase = "",
                expectedMasterVkHex = identity.masterVkHex
            )
        } else {
            val hex = vault.loadDeviceSeedHex() ?: return null
            runCatching { KeyGenerator.hexToBytes(hex) }.getOrNull()?.takeIf { it.size == 32 }
        }
    }

    private fun signWsChallenge(
        context: Context,
        creds: RelayWsSyncClient.Credentials,
        nonce: String
    ): RelayWsSyncClient.AuthSignature? {
        val vault = KeystoreVault(context)
        val payload = KeyGenerator.buildAuthSigningMessage(
            action = "ws_auth",
            publicId = creds.publicId,
            nonce = nonce,
            extra = creds.deviceId
        )
        return if (creds.isMaster) {
            val phrase = vault.loadSeedPhrase() ?: return null
            val hybrid = KeyGenerator.signHybridWithSeedPhrase(phrase, payload)
            RelayWsSyncClient.AuthSignature(
                ed25519Hex = hybrid.ed25519Hex,
                mldsaBase64 = hybrid.mldsaBase64
            )
        } else {
            val seedHex = vault.loadDeviceSeedHex() ?: return null
            val nativeJson = NativeAuthBridgeAdapter.signWithDeviceSeedHex(seedHex, payload)
            val parsedEdHex = nativeJson?.let { raw ->
                runCatching {
                    val obj = JSONObject(raw)
                    obj.optString("ed25519Hex", obj.optString("signatureHex", ""))
                }.getOrNull()
            }?.takeIf { it.length == 128 }
            val edHex = parsedEdHex ?: run {
                val bytes = runCatching { KeyGenerator.hexToBytes(seedHex) }.getOrNull() ?: return null
                KeyGenerator.bytesToHex(KeyGenerator.signEd25519(bytes, payload))
            }
            RelayWsSyncClient.AuthSignature(ed25519Hex = edHex, mldsaBase64 = "")
        }
    }

    private data class MediaRef(
        val fileId: String,
        val category: MediaVaultCategory,
        val defaultMime: String
    )

    private fun collectMediaRefs(att: MessageAttachment?): List<MediaRef> {
        if (att == null) return emptyList()
        val out = mutableListOf<MediaRef>()
        fun addIfVault(uri: String?, cat: MediaVaultCategory, mime: String) {
            val fid = MediaVaultManager.extractFileId(uri) ?: return
            if (out.none { it.fileId == fid }) {
                out += MediaRef(fid, cat, mime)
            }
        }
        when (att) {
            is MessageAttachment.Photo -> {
                addIfVault(
                    att.uri,
                    if (att.isVideo) MediaVaultCategory.VIDEO else MediaVaultCategory.PHOTO,
                    if (att.isVideo) "video/mp4" else "image/jpeg"
                )
                addIfVault(att.coverUri, MediaVaultCategory.PHOTO, "image/jpeg")
            }
            is MessageAttachment.MediaAlbum -> att.items.forEach { item ->
                addIfVault(
                    item.uri,
                    if (item.isVideo) MediaVaultCategory.VIDEO else MediaVaultCategory.PHOTO,
                    if (item.isVideo) "video/mp4" else "image/jpeg"
                )
                addIfVault(item.coverUri, MediaVaultCategory.PHOTO, "image/jpeg")
            }
            is MessageAttachment.Voice -> addIfVault(att.uri, MediaVaultCategory.VOICE, "audio/mp4")
            is MessageAttachment.VideoCircle -> addIfVault(att.uri, MediaVaultCategory.VIDEO_NOTES, "video/mp4")
            is MessageAttachment.File -> addIfVault(att.uri, MediaVaultCategory.FILES, "application/octet-stream")
            is MessageAttachment.FileGroup -> att.items.forEach {
                addIfVault(it.uri, MediaVaultCategory.FILES, "application/octet-stream")
            }
            is MessageAttachment.Music -> addIfVault(att.uri, MediaVaultCategory.MUSIC, "audio/mpeg")
            is MessageAttachment.MusicGroup -> att.items.forEach {
                addIfVault(it.uri, MediaVaultCategory.MUSIC, "audio/mpeg")
            }
            else -> Unit
        }
        return out
    }
}
