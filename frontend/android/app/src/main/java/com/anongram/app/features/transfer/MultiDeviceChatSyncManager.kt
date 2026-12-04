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
            }
        )
        if (clientRef.compareAndSet(null, client)) {
            client.start()
            syncScope.launch {
                refreshSiblings(appCtx, force = true)
                restoreOwnProfileFromServerIfEmpty(appCtx)
                publishOwnAvatarUpdate(appCtx, onlyIfChanged = true)
                publishOwnAppearanceUpdate(appCtx, onlyIfChanged = true)
                publishPrivacySync(appCtx)
                syncPeerProfilesFromServer(appCtx)
            }
        }
    }

    private val _peerTypingFlow = kotlinx.coroutines.flow.MutableSharedFlow<Triple<String, Boolean, String?>>(extraBufferCapacity = 32)
    val peerTypingFlow: kotlinx.coroutines.flow.SharedFlow<Triple<String, Boolean, String?>> = _peerTypingFlow

    private val _peerReadFlow = kotlinx.coroutines.flow.MutableSharedFlow<Pair<String, String>>(extraBufferCapacity = 32)
    val peerReadFlow: kotlinx.coroutines.flow.SharedFlow<Pair<String, String>> = _peerReadFlow

    fun sendPeerTyping(targetPublicId: String, isTyping: Boolean, activity: String = "") {
        val cleanId = targetPublicId.trim().lowercase().removePrefix("dm_").removePrefix("p2p_")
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
        val cleanId = targetPublicId.trim().lowercase().removePrefix("dm_").removePrefix("p2p_")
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
        if (clean.length < 3) return
        val formatted = "@$clean"
        runCatching { KeystoreVault(context).updateHandle(formatted) }
        com.anongram.app.features.profile.data.ProfileMetaStore.saveFields(context, username = formatted)
        clientRef.get()?.enqueueJson(
            JSONObject().apply {
                put("type", "profile_handle_sync")
                put("handle", formatted)
            }
        )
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
        client.enqueueJson(
            JSONObject().apply {
                put("type", "privacy_sync")
                put("hideLastSeen", hideLastSeen)
                put("hideAvatar", hideAvatar)
                put("hideBio", hideBio)
                put("hideBirthday", hideBirthday)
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
        val publicId = vault.loadIdentity()?.publicId?.trim()?.lowercase().orEmpty()
        if (publicId.isBlank()) return
        val meta = AuthRemoteApi.fetchAccountProfileMeta(context, publicId).getOrNull() ?: return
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
            val remoteMeta = AuthRemoteApi.fetchAccountProfileMeta(context, pid).getOrNull() ?: continue
            val spec = remoteMeta.avatarSpec.trim().takeIf { it.isNotBlank() && !it.equals("null", true) }
            if (spec != null) {
                InMemoryContactRepository.updateAvatarByPublicId(pid, spec)
                ChatsDbDao.updatePeerAvatar(pid, spec)
            }
            if (remoteMeta.profileAppearanceJson.isNotBlank()) {
                com.anongram.app.features.profile.appearance.ProfileAppearanceStore.applyRemotePeerAppearance(pid, remoteMeta.profileAppearanceJson)
                com.anongram.app.features.profile.appearance.ProfileAppearanceStore.applyRemotePeerAppearance("dm_$pid", remoteMeta.profileAppearanceJson)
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
    fun publishMessageUpsert(chatId: String, message: ChatMessage) {
        if (chatId.startsWith("otp_")) return
        val ctx = appContext ?: AnonGramEncryptedDb.getAppContextOrNull() ?: return
        val dedupKey = "${chatId}|${message.id}|${message.isEdited}|${message.text.hashCode()}|${message.attachment?.hashCode() ?: 0}"
        if (recentMessageCache.get(dedupKey) == true) return
        recentMessageCache.put(dedupKey, true)

        syncScope.launch {
            val creds = loadCredentials(ctx) ?: return@launch
            val meta = ChatsDbDao.loadAllChatMeta()[chatId]
            val peerPublicId = resolvePeerPublicId(chatId, meta, creds.publicId)
            val siblingTargets = getSiblingTargets(ctx)
            val peerTargets = if (peerPublicId != null) getPeerTargets(ctx, peerPublicId) else emptyList()
            if (siblingTargets.isEmpty() && peerTargets.isEmpty()) return@launch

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
            val senderAvatarSpec = ProfileAvatarStore.encodeContactAvatarSpec(ProfileAvatarStore.avatar.value, ctx)
                ?.takeIf { it.isNotBlank() }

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

            if (siblingTargets.isNotEmpty()) {
                sealAndSend(
                    recipientPublicId = creds.publicId,
                    aadPrefix = "anongram/md-sync/v1",
                    targets = siblingTargets,
                    body = baseBody
                )
            }
            if (peerPublicId != null && peerTargets.isNotEmpty() && sanitizedMsg.direction == MessageDirection.OUTGOING) {
                sealAndSend(
                    recipientPublicId = peerPublicId,
                    aadPrefix = "anongram/p2p-sync/v1",
                    targets = peerTargets,
                    body = baseBody
                )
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
        body: JSONObject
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
        clientRef.get()?.enqueueJson(frame)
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

    private suspend fun getPeerTargets(
        context: Context,
        peerPublicId: String
    ): List<Pair<String, ByteArray>> {
        val devJson = AuthRemoteApi.fetchAccountDevices(context, peerPublicId).getOrNull() ?: return emptyList()
        val arr = devJson.optJSONArray("devices") ?: return emptyList()
        return buildList {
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
    }

    private fun handleIncomingEnvelope(context: Context, envelope: JSONObject) {
        if (envelope.optString("type") == "peer_handle_updated") {
            val pid = envelope.optString("publicId", "").trim().lowercase()
            val newHandle = envelope.optString("handle", "").trim()
            if (pid.isNotBlank() && newHandle.isNotBlank()) {
                syncScope.launch {
                    InMemoryContactRepository.updateHandleByPublicId(pid, newHandle)
                }
            }
            return
        }
        if (envelope.optString("type") == "peer_presence") {
            val pid = envelope.optString("publicId", "").trim().lowercase()
            if (pid.isNotBlank()) {
                val isOnline = envelope.optBoolean("online", false)
                val lastSec = envelope.optLong("lastSeenSec", 0L)
                com.anongram.app.features.chats.direct.PeerPresenceStore.markActive(
                    rawPeerId = pid,
                    epochMs = if (lastSec > 0L) lastSec * 1000L else System.currentTimeMillis(),
                    online = isOnline
                )
            }
            return
        }
        if (envelope.optString("type") == "peer_privacy_updated") {
            val pid = envelope.optString("publicId", "").trim().lowercase()
            if (pid.isNotBlank()) {
                val hideLastSeen = envelope.optBoolean("hideLastSeen", false)
                val hideAvatar = envelope.optBoolean("hideAvatar", false)
                val hideBio = envelope.optBoolean("hideBio", false)
                val hideBirthday = envelope.optBoolean("hideBirthday", false)
                val lastSec = envelope.optLong("lastSeenSec", 0L)
                com.anongram.app.features.chats.direct.PeerPresenceStore.applyPeerPrivacy(
                    rawPeerId = pid,
                    hideLastSeen = hideLastSeen,
                    hideAvatar = hideAvatar,
                    hideBio = hideBio,
                    hideBirthday = hideBirthday,
                    lastSeenMs = if (lastSec > 0L) lastSec * 1000L else 0L
                )
                if (hideAvatar) {
                    syncScope.launch {
                        InMemoryContactRepository.updateAvatarByPublicId(pid, null)
                        if (AnonGramEncryptedDb.isUnlocked()) {
                            ChatsDbDao.updatePeerAvatar(pid, null)
                        }
                    }
                }
            }
            return
        }
        if (envelope.optString("type") == "account_deleted") {
            val pid = envelope.optString("publicId", "").trim().lowercase()
            if (pid.isNotBlank()) {
                com.anongram.app.features.chats.direct.DeletedAccountsStore.markDeleted(context, pid)
            }
            return
        }
        if (envelope.optString("type") == "typing") {
            val from = envelope.optString("from", "").trim().lowercase()
            if (from.isNotBlank()) {
                com.anongram.app.features.chats.direct.PeerPresenceStore.markActive(from)
                val isTyping = envelope.optBoolean("isTyping", true)
                val activity = envelope.optString("activity", "").ifBlank { null }
                _peerTypingFlow.tryEmit(Triple(from, isTyping, activity))
            }
            return
        }
        if (envelope.optString("type") == "read_receipt") {
            val from = envelope.optString("from", "").trim().lowercase()
            if (from.isNotBlank()) {
                com.anongram.app.features.chats.direct.PeerPresenceStore.markActive(from)
                if (com.anongram.app.features.settings.privacy.data.PrivacyPolicyStore.state.value.readReceiptsEnabled) {
                    val lastReadId = envelope.optString("lastReadId", "")
                    _peerReadFlow.tryEmit(from to lastReadId)
                }
            }
            return
        }
        if (envelope.optString("type") == "profile_appearance_updated") {
            val pid = envelope.optString("publicId", "").trim().lowercase()
            if (pid.isBlank()) return
            val appearanceJson = envelope.optString("profileAppearanceJson", "").trim()
            com.anongram.app.features.profile.appearance.ProfileAppearanceStore.applyRemotePeerAppearance(pid, appearanceJson)
            com.anongram.app.features.profile.appearance.ProfileAppearanceStore.applyRemotePeerAppearance("dm_$pid", appearanceJson)
            return
        }
        if (envelope.optString("type") == "profile_avatar_updated") {
            AutoDownloadPreferences.ensureLoaded(context)
            if (!AutoDownloadPreferences.state.value.autoDownloadAvatars) return
            val pid = envelope.optString("publicId", "").trim().lowercase()
            if (pid.isBlank()) return
            val spec = envelope.optString("avatarSpec", "").trim()
                .takeIf { it.isNotBlank() && !it.equals("null", true) }
            syncScope.launch {
                InMemoryContactRepository.updateAvatarByPublicId(pid, spec)
                if (AnonGramEncryptedDb.isUnlocked()) {
                    ChatsDbDao.updatePeerAvatar(pid, spec)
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
        val cleanMsg = decoded.let { m ->
            val base = if (m.forwardedFrom != null) m.copy(forwardedFrom = null) else m
            if (isSelfSync) base else base.copy(
                direction = MessageDirection.INCOMING,
                status = MessageStatus.READ,
                isUnread = true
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
                unreadCount = (existing?.unreadCount ?: 0) + 1,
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
