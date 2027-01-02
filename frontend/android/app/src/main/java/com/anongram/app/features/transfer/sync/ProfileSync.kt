package com.anongram.app.features.transfer.sync

import android.content.Context
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.core.db.schema.chats.ChatsDbDao
import com.anongram.app.features.auth.data.crypto.KeyGenerator
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import com.anongram.app.features.auth.data.remote.AuthRemoteApi
import com.anongram.app.features.contacts.data.InMemoryContactRepository
import com.anongram.app.features.profile.avatar.ProfileAvatarStore
import com.anongram.app.features.profile.data.ProfileMetaStore
import com.anongram.app.features.transfer.RelayWsSyncClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/** Relay updates for presence, profiles, appearance and peer privacy. */
internal class ProfileSync(
    private val syncScope: CoroutineScope,
    private val currentClient: () -> RelayWsSyncClient?,
    private val isForeground: () -> Boolean
) {
    private fun isWsReady(): Boolean = currentClient()?.isAuthed?.value == true

    fun publishHandleUpdate(context: Context, rawHandle: String) {
        val appCtx = context.applicationContext
        val clean = rawHandle.trim().removePrefix("@")
            .filter { it.isLetterOrDigit() || it == '_' || it == '-' || it == '.' }
            .take(32)
        if (clean.isEmpty()) {
            runCatching { KeystoreVault(appCtx).updateHandle(null) }
            com.anongram.app.features.profile.data.ProfileMetaStore.saveFields(appCtx, username = "")
            if (isWsReady()) {
                currentClient()?.enqueueJson(
                    JSONObject().apply {
                        put("type", "profile_handle_sync")
                        put("handle", "")
                    }
                )
            } else {
                syncScope.launch { pushProfileHttpFallback(appCtx, handle = "") }
            }
            publishFullProfileSync(appCtx)
            return
        }
        if (clean.length < 2) return
        val formatted = "@$clean"
        runCatching { KeystoreVault(appCtx).updateHandle(formatted) }
        com.anongram.app.features.profile.data.ProfileMetaStore.saveFields(appCtx, username = formatted)
        if (isWsReady()) {
            currentClient()?.enqueueJson(
                JSONObject().apply {
                    put("type", "profile_handle_sync")
                    put("handle", formatted)
                }
            )
        } else {
            syncScope.launch { pushProfileHttpFallback(appCtx, handle = formatted) }
        }
        publishFullProfileSync(appCtx)
    }

    fun publishFullProfileSync(context: Context) {
        val appCtx = context.applicationContext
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
        val invitePolicy = policy.ruleOf(com.anongram.app.features.settings.privacy.data.PrivacyRuleKey.INVITES).audience.name

        val vault = KeystoreVault(appCtx)
        val identity = vault.loadIdentity()
        val stored = ProfileMetaStore.profileFlow.value
        val prefs = appCtx.getSharedPreferences(
            AnonGramEncryptedDb.scopedPrefsName("anongram_profile_meta"),
            Context.MODE_PRIVATE
        )

        val rawHandle = stored?.username ?: prefs.getString("handle", null)
            ?: identity?.handle ?: vault.loadHandle() ?: ""
        val rawName = stored?.displayName?.takeIf { it.isNotBlank() }
            ?: prefs.getString("display_name", null)?.takeIf { it.isNotBlank() }
            ?: identity?.nickname?.takeIf { it.isNotBlank() && !it.equals("Anonymous", true) }
            ?: rawHandle.removePrefix("@")
        val rawBio = stored?.bio ?: prefs.getString("bio", null).orEmpty()
        val rawBirthday = stored?.birthday ?: prefs.getString("birthday", null).orEmpty()

        val client = currentClient()
        if (client != null && isWsReady()) {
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
                    put("invitePolicy", invitePolicy)
                    put("online", isForeground())
                }
            )
        } else {
            syncScope.launch {
                pushProfileHttpFallback(
                    context = appCtx,
                    displayName = rawName,
                    handle = rawHandle,
                    bio = rawBio,
                    birthday = rawBirthday,
                    hideLastSeen = hideLastSeen,
                    hideAvatar = hideAvatar,
                    hideBio = hideBio,
                    hideBirthday = hideBirthday,
                    allowVoice = allowVoice,
                    allowVideo = allowVideo,
                    allowCalls = allowCalls,
                    allowTyping = allowTyping,
                    invitePolicy = invitePolicy
                )
            }
        }
    }

    fun publishPeerAclForPeer(context: Context, rawPeerId: String) {
        val appCtx = context.applicationContext
        val client = currentClient() ?: return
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

    fun isAccountBurnedError(err: Throwable?): Boolean {
        val http = err as? com.anongram.app.features.auth.data.remote.HttpApiException
        if (http != null && http.statusCode == 410) return true
        val msg = err?.message.orEmpty()
        return msg.contains("account_burned", ignoreCase = true) ||
            msg.contains("HTTP 410", ignoreCase = true)
    }

    fun handlePeerAccountDeleted(
        context: Context,
        rawPublicId: String,
        rawMasterVkHex: String = ""
    ) {
        val pid = rawPublicId.trim().removePrefix("dm_").removePrefix("p2p_").removePrefix("0x").lowercase()
        val vk = rawMasterVkHex.trim().removePrefix("dm_").removePrefix("p2p_").removePrefix("0x").lowercase()
        if (pid.isBlank() && vk.isBlank()) return
        val identity = runCatching { KeystoreVault(context.applicationContext).loadIdentity() }.getOrNull()
        val myPid = identity?.publicId?.trim()?.lowercase().orEmpty()
        val myVk = identity?.masterVkHex?.trim()?.lowercase().orEmpty()
        if ((pid.isNotBlank() && pid == myPid) || (vk.isNotBlank() && vk == myVk)) return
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
        com.anongram.app.features.chats.direct.DeletedAccountsStore.unmarkActive(
            appCtx, canonicalPid, candidatePid, remoteMeta.masterVkHex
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
        val client = currentClient() ?: return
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

    fun queryKnownPeersPresence(context: Context) {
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
        val appCtx = context.applicationContext
        com.anongram.app.features.settings.privacy.data.PrivacyPolicyStore.load(appCtx)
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
        val invitePolicy = policy.ruleOf(com.anongram.app.features.settings.privacy.data.PrivacyRuleKey.INVITES).audience.name
        val client = currentClient()
        if (client != null && isWsReady()) {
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
                    put("invitePolicy", invitePolicy)
                    put("policyJson", com.anongram.app.features.settings.privacy.data.PrivacyPolicyStore.exportSyncJson(appCtx))
                }
            )
        } else {
            syncScope.launch {
                pushProfileHttpFallback(
                    context = appCtx,
                    hideLastSeen = hideLastSeen,
                    hideAvatar = hideAvatar,
                    hideBio = hideBio,
                    hideBirthday = hideBirthday,
                    allowVoice = allowVoice,
                    allowVideo = allowVideo,
                    allowCalls = allowCalls,
                    allowTyping = allowTyping,
                    invitePolicy = invitePolicy
                )
            }
        }
    }

    private suspend fun pushProfileHttpFallback(
        context: Context,
        displayName: String? = null,
        handle: String? = null,
        bio: String? = null,
        birthday: String? = null,
        hideLastSeen: Boolean? = null,
        hideAvatar: Boolean? = null,
        hideBio: Boolean? = null,
        hideBirthday: Boolean? = null,
        allowVoice: Boolean? = null,
        allowVideo: Boolean? = null,
        allowCalls: Boolean? = null,
        allowTyping: Boolean? = null,
        invitePolicy: String? = null
    ) {
        if (!com.anongram.app.features.settings.dev.data.DevModeStore.isNetworkEnabled()) return
        val appCtx = context.applicationContext
        val vault = KeystoreVault(appCtx)
        val identity = vault.loadIdentity() ?: return
        val publicId = identity.publicId.trim().lowercase()
        if (publicId.isBlank()) return
        val nonce = AuthRemoteApi.fetchChallenge(appCtx, publicId, "profile_sync").getOrNull() ?: return
        val isMaster = vault.isMasterDevice()
        val deviceIdHex = if (isMaster) "" else vault.loadDeviceIdHex().lowercase()
        val actorTag = if (deviceIdHex.isBlank()) "master" else deviceIdHex
        val payload = KeyGenerator.buildAuthSigningMessage(
            action = "profile_sync",
            publicId = publicId,
            nonce = nonce,
            extra = actorTag
        )
        var edHex = ""
        var mlB64 = ""
        if (isMaster) {
            val phrase = vault.loadSeedPhrase() ?: return
            val hybrid = KeyGenerator.signHybridWithSeedPhrase(phrase, payload)
            edHex = hybrid.ed25519Hex
            mlB64 = hybrid.mldsaBase64
        } else {
            val seedHex = vault.loadDeviceSeedHex() ?: return
            val bytes = runCatching { KeyGenerator.hexToBytes(seedHex) }.getOrNull() ?: return
            edHex = KeyGenerator.bytesToHex(KeyGenerator.signEd25519(bytes, payload))
        }
        AuthRemoteApi.publishAccountProfile(
            context = appCtx,
            publicId = publicId,
            deviceIdHex = deviceIdHex,
            nonce = nonce,
            ed25519Hex = edHex,
            mldsaBase64 = mlB64,
            displayName = displayName,
            handle = handle,
            bio = bio,
            birthday = birthday,
            hideLastSeen = hideLastSeen,
            hideAvatar = hideAvatar,
            hideBio = hideBio,
            hideBirthday = hideBirthday,
            allowVoice = allowVoice,
            allowVideo = allowVideo,
            allowCalls = allowCalls,
            allowTyping = allowTyping,
            invitePolicy = invitePolicy
        )
    }

    suspend fun pullOwnProfileFromServer(context: Context) {
        val appCtx = context.applicationContext
        val vault = KeystoreVault(appCtx)
        val identity = vault.loadIdentity() ?: return
        val publicId = identity.publicId.trim().lowercase()
        if (publicId.isBlank()) return
        val meta = AuthRemoteApi.fetchAccountProfileMeta(appCtx, publicId, publicId).getOrNull() ?: return
        // Не перезаписываем профиль чужого аккаунта, если пользователь успел переключиться пока шёл HTTP-запрос.
        val expectedScope = AnonGramEncryptedDb.normalizeScope(publicId)
        val currentPid = vault.loadIdentity()?.publicId?.trim()?.lowercase()
        if (AnonGramEncryptedDb.activeAccountScope != expectedScope || currentPid != publicId) return

        ProfileMetaStore.ensureLoaded(appCtx)
        val cur = ProfileMetaStore.profileFlow.value
        val srvName = meta.displayName.trim().takeIf { it.isNotBlank() && !it.equals("null", true) }
        val srvHandle = meta.handle.trim().takeIf { !it.equals("null", true) }
        val srvBio = meta.bio.trim().takeIf { !it.equals("null", true) }
        val srvBday = meta.birthday.trim().takeIf { !it.equals("null", true) }

        val nameChanged = srvName != null && srvName != cur?.displayName.orEmpty()
        val handleChanged = srvHandle != null && srvHandle != cur?.username.orEmpty()
        val bioChanged = srvBio != null && srvBio != cur?.bio.orEmpty()
        val bdayChanged = srvBday != null && srvBday != cur?.birthday.orEmpty()
        if (nameChanged || handleChanged || bioChanged || bdayChanged) {
            ProfileMetaStore.saveFields(
                context = appCtx,
                displayName = if (nameChanged) srvName else null,
                username = if (handleChanged) srvHandle else null,
                bio = if (bioChanged) srvBio else null,
                birthday = if (bdayChanged) srvBday else null
            )
            if (nameChanged && srvName != null) vault.updateNickname(srvName)
            if (handleChanged && srvHandle != null) vault.updateHandle(srvHandle.ifBlank { null })
        }

        if (meta.avatarSpec.isNotBlank() || meta.avatarsJson.isNotBlank()) {
            ProfileAvatarStore.applyRemoteSelfAvatar(appCtx, meta.avatarSpec, meta.avatarsJson)
        }
        if (meta.profileAppearanceJson.isNotBlank()) {
            com.anongram.app.features.profile.appearance.ProfileAppearanceStore.applyRemoteSelfAppearance(
                appCtx,
                meta.profileAppearanceJson
            )
        }
        com.anongram.app.features.settings.privacy.data.PrivacyPolicyStore.applyRemoteSelfPrivacy(
            context = appCtx,
            hideLastSeen = meta.hideLastSeen,
            hideAvatar = meta.hideAvatar,
            hideBio = meta.hideBio,
            hideBirthday = meta.hideBirthday,
            allowVoice = meta.allowVoice,
            allowVideo = meta.allowVideo,
            allowCalls = meta.allowCalls,
            allowTyping = meta.allowTyping
        )
        com.anongram.app.features.auth.data.MultiAccountStore.syncCurrentIdentity(appCtx)
    }

    suspend fun restoreOwnProfileFromServerIfEmpty(context: Context) {
        val vault = KeystoreVault(context)
        val identity = vault.loadIdentity() ?: return
        val publicId = identity.publicId.trim().lowercase()
        if (publicId.isBlank()) return
        val meta = AuthRemoteApi.fetchAccountProfileMeta(context, publicId).getOrNull() ?: return
        val expectedScope = AnonGramEncryptedDb.normalizeScope(publicId)
        val currentPid = vault.loadIdentity()?.publicId?.trim()?.lowercase()
        if (AnonGramEncryptedDb.activeAccountScope != expectedScope || currentPid != publicId) return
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

    suspend fun syncPeerProfilesFromServer(context: Context) {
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
            com.anongram.app.features.chats.direct.DeletedAccountsStore.unmarkActive(
                context, canonicalPid, pid, remoteMeta.masterVkHex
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
}
