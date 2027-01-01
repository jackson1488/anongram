package com.anongram.app.features.transfer

import android.content.Context
import com.anongram.app.features.chats.group.crypto.GroupKeyReceipts
import com.anongram.app.features.chats.group.crypto.GroupRosterTrust
import com.anongram.app.features.chats.group.crypto.GroupSenderKeyCipher
import com.anongram.app.core.crypto.NativeCryptoBridge
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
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
import com.anongram.app.features.chats.saved.data.SavedSyncEvent
import com.anongram.app.features.chats.saved.data.SavedSyncJournal
import com.anongram.app.features.contacts.data.InMemoryContactRepository
import com.anongram.app.features.profile.avatar.ProfileAvatarStore
import com.anongram.app.features.profile.data.ProfileMetaStore
import com.anongram.app.features.settings.data_storage.data.AutoDownloadPreferences
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Координатор реальновременной E2EE-синхронизации чатов, медиафайлов (`vault://`)
 * и мгновенного отзыва сеанса (`device_revoked`) между устройствами одного аккаунта по `/ws`.
 */
object MultiDeviceChatSyncManager {

    private const val SHIELD_LEVEL = "dr_v1"
    private const val MAX_INLINE_MEDIA_BYTES = 6 * 1024 * 1024
    private const val MAX_TOTAL_MEDIA_BYTES = 8 * 1024 * 1024

    private val syncScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val clientRef = AtomicReference<RelayWsSyncClient?>(null)
    private val recentMessageCache = LruCache<String, Boolean>(512)
    private val outboxFlushMutex = Mutex()
    private val savedFlushMutex = Mutex()
    private val mediaOutboxPrepareMutex = Mutex()
    private val mediaUploadInProgress = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    private val outboxFlushInFlight = AtomicBoolean(false)
    private val outboxFlushPending = AtomicBoolean(false)
    private val outboxForceHttp = AtomicBoolean(false)
    private var periodicProfilePullJob: kotlinx.coroutines.Job? = null
    private var periodicHttpPullJob: kotlinx.coroutines.Job? = null
    private var wsAuthedObserverJob: kotlinx.coroutines.Job? = null
    private val httpPullMutex = Mutex()
    private var httpPullCursor: HttpPullCursor? = null

    private data class HttpPullCursor(
        val credentials: RelayWsSyncClient.Credentials,
        val endpoint: String,
        var nextNonce: String? = null,
        var nonceDeadline: Long = 0L,
        val acks: MutableSet<Long> = linkedSetOf()
    )
    private val networkCallbackRef = AtomicReference<ConnectivityManager.NetworkCallback?>(null)

    private val _wsReadyFlow = MutableStateFlow(false)
    val wsReadyFlow: StateFlow<Boolean> = _wsReadyFlow.asStateFlow()

    private val _wsHealthyFlow = MutableStateFlow(true)
    val wsHealthyFlow: StateFlow<Boolean> = _wsHealthyFlow.asStateFlow()

    private val _channelStateFlow = MutableStateFlow(SyncChannelState.CONNECTING)
    val channelStateFlow: StateFlow<SyncChannelState> = _channelStateFlow.asStateFlow()

    private val _deviceNetworkOnlineFlow = MutableStateFlow(true)
    val deviceNetworkOnlineFlow: StateFlow<Boolean> = _deviceNetworkOnlineFlow.asStateFlow()
    private var wsUnhealthyJob: kotlinx.coroutines.Job? = null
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
                    clientRef.get()?.sendAckEnvelopes(listOf(ackedSeq))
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

    private fun checkSystemNetworkOnline(context: Context): Boolean {
        return runCatching {
            val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return true
            val active = cm.activeNetwork
            if (active != null) {
                val caps = cm.getNetworkCapabilities(active)
                if (caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                    return true
                }
            }
            @Suppress("DEPRECATION")
            cm.allNetworks.any { net ->
                val caps = cm.getNetworkCapabilities(net)
                caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            }
        }.getOrDefault(true)
    }

    private fun registerNetworkCallbackIfNeeded(appCtx: Context) {
        if (networkCallbackRef.get() != null) return
        _deviceNetworkOnlineFlow.value = checkSystemNetworkOnline(appCtx)
        val cm = appCtx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                _deviceNetworkOnlineFlow.value = true
                clientRef.get()?.notifyNetworkAvailable()
                triggerPostOfflineSyncIfStarted(appCtx)
                RelayMediaTransferManager.retryEligiblePendingDownloads(appCtx)
            }

            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                val hasNet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                val wasOffline = !_deviceNetworkOnlineFlow.value
                _deviceNetworkOnlineFlow.value = hasNet
                if (hasNet) {
                    clientRef.get()?.notifyNetworkAvailable()
                    if (wasOffline) {
                        triggerPostOfflineSyncIfStarted(appCtx)
                    }
                    if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                    ) {
                        RelayMediaTransferManager.retryEligiblePendingDownloads(appCtx)
                    }
                } else {
                    clientRef.get()?.notifyNetworkLost()
                }
            }

            override fun onLost(network: Network) {
                val cm = appCtx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                val active = cm?.activeNetwork
                val stillOnline = if (active == null) false else checkSystemNetworkOnline(appCtx)
                _deviceNetworkOnlineFlow.value = stillOnline
                if (!stillOnline) {
                    clientRef.get()?.notifyNetworkLost()
                }
            }
        }
        if (networkCallbackRef.compareAndSet(null, cb)) {
            runCatching { cm.registerDefaultNetworkCallback(cb) }
                .onFailure { networkCallbackRef.compareAndSet(cb, null) }
        }
    }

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
        onDeviceRevokedCallback = onRevoked
        AccountWipeManager.onVolatileLockHook = {
            com.anongram.app.features.push.service.AnonChatSyncService.stop(appCtx)
            stop()
        }
        registerNetworkCallbackIfNeeded(appCtx)
        com.anongram.app.features.chats.group.data.DbGroupRepository.init(appCtx)
        com.anongram.app.features.chats.group.data.DbGroupRepository.syncFromServer(appCtx)
        syncScope.launch { publishHybridPrekeyIfNeeded(appCtx) }

        if (clientRef.get() != null) return

        val client = RelayWsSyncClient(
            wsUrlProvider = { ServerConfigStore.getWsUrl(appCtx) },
            credentialsProvider = { loadCredentials(appCtx) },
            challengeSigner = { creds, nonce -> signWsChallenge(appCtx, creds, nonce) },
            onEnvelope = { envelope -> handleIncomingEnvelope(appCtx, envelope) },
            onRevoked = { reason ->
                syncScope.launch {
                    // Защита от гонки при оффлайн-входе: если сертификат устройства ещё не активирован,
                    // сначала пробуем активировать его на сервере и только при реальном отзыве выходим.
                    var waitChecks = 0
                    while (com.anongram.app.features.transfer.offline.transport.OfflineTransferCoordinator.isImportingOfflineBootstrap && waitChecks < 30) {
                        kotlinx.coroutines.delay(150L)
                        waitChecks++
                    }
                    val hasPendingCert = !KeystoreVault(appCtx).loadPendingOfflineCertJson().isNullOrBlank()
                    if (hasPendingCert) {
                        val act = com.anongram.app.features.transfer.offline.transport.OfflineTransferCoordinator
                            .activatePendingOfflineCertIfNeeded(appCtx)
                        if (act == "activated") {
                            clientRef.get()?.forceReconnectIfNeeded()
                            return@launch
                        }
                    }
                    stop()
                    onDeviceRevokedCallback?.invoke(reason)
                }
            },
            onConnected = {
                syncScope.launch {
                    com.anongram.app.features.chats.group.data.DbGroupRepository.syncFromServer(appCtx)
                    publishHybridPrekeyIfNeeded(appCtx)
                    loadCredentials(appCtx)?.let {
                        // Запрашиваем все неподтверждённые конверты с 0, чтобы ни один пропущенный serverSeq не потерялся.
                        clientRef.get()?.sendSyncSince(0L)
                        if (!it.isMaster && AnonGramEncryptedDb.isUnlocked()) {
                            val me = it
                            val device = DeviceLinkCoordinator.fetchDevicesSnapshot(appCtx).getOrNull()
                                ?.devices?.firstOrNull { d -> d.deviceIdHex.equals(me.deviceId,true) && !d.revoked }
                            if (device != null && device.addedAtSec > 0 && loadCredentials(appCtx) == me) {
                                val from = device.addedAtSec * 1000L
                                val prefs = appCtx.getSharedPreferences("history_sync_v1",Context.MODE_PRIVATE)
                                val last = prefs.getLong(me.publicId + me.deviceId,0L)
                                if (System.currentTimeMillis() - last > 60000L) {
                                    requestHistoryCatchUpFromMaster(appCtx,maxOf(from,last - 60000L))
                                }
                            }
                        }
                    }
                    sendPresencePingNow(isAppForeground)
                    pullOwnProfileFromServer(appCtx)
                    publishPeerAclForKnownPeers(appCtx)
                    queryKnownPeersPresence(appCtx)
                    flushPendingOutboxNow(appCtx)
                    RelayMediaTransferManager.retryEligiblePendingDownloads(appCtx)
                    StreamedTransferManager.resumePendingReceiverLoopIfNeeded(appCtx)
                    com.anongram.app.features.transfer.offline.transport.OfflineTransferCoordinator
                        .flushPendingRevocationsIfNeeded(appCtx)
                    com.anongram.app.features.settings.devices.remote.data.PendingDevicePolicyQueue
                        .flushIfNeeded(appCtx)
                    activeOpenChatId?.let { ChatsDbDao.notifyChatUpdated(it) }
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
                } else if (err.contains("device", ignoreCase = true) || err.contains("auth", ignoreCase = true)) {
                    syncScope.launch {
                        val act = com.anongram.app.features.transfer.offline.transport.OfflineTransferCoordinator
                            .activatePendingOfflineCertIfNeeded(appCtx)
                        if (act == "device_revoked") {
                            stop()
                            onDeviceRevokedCallback?.invoke("device_revoked")
                        } else if (act == "activated") {
                            clientRef.get()?.forceReconnectIfNeeded()
                        }
                    }
                }
            },
            onEnvelopeAckResult = { trackingId, ok, err ->
                handleEnvelopeAckResult(appCtx, trackingId, ok, err)
            }
        )
        if (clientRef.compareAndSet(null, client)) {
            wsAuthedObserverJob?.cancel()
            wsAuthedObserverJob = syncScope.launch {
                client.isAuthed.collect { authed ->
                    _wsReadyFlow.value = authed
                    if (authed) {
                        wsUnhealthyJob?.cancel()
                        _wsHealthyFlow.value = true
                        _channelStateFlow.value = SyncChannelState.AUTHED
                    } else {
                        if (_channelStateFlow.value == SyncChannelState.AUTHED) {
                            _channelStateFlow.value = if (_deviceNetworkOnlineFlow.value && com.anongram.app.features.settings.dev.data.DevModeStore.isNetworkEnabled()) {
                                SyncChannelState.CONNECTING
                            } else {
                                SyncChannelState.OFFLINE
                            }
                        }
                        wsUnhealthyJob?.cancel()
                        wsUnhealthyJob = syncScope.launch {
                            kotlinx.coroutines.delay(10_000L)
                            if (!_wsReadyFlow.value) {
                                _wsHealthyFlow.value = false
                            }
                        }
                    }
                }
            }
            syncScope.launch {
                com.anongram.app.features.settings.privacy.data.PrivacyPolicyStore.load(appCtx)
                com.anongram.app.features.chats.direct.DeletedAccountsStore.load(appCtx)
                com.anongram.app.features.chats.user_profile.data.BlockedUsersStore.ensureInitialized(appCtx)
                com.anongram.app.features.chats.archive.ArchiveSettingsStore.ensureInitialized(appCtx)
                com.anongram.app.features.settings.devices.remote.data.LocalDevicePermissionsStore
                    .refreshForActiveAccount(appCtx)
                com.anongram.app.features.settings.devices.remote.data.PendingDevicePolicyQueue
                    .reloadForActiveAccount(appCtx)
                runCatching {
                    val curScope = AnonGramEncryptedDb.normalizeScope(loadCredentials(appCtx)?.publicId)
                    if (curScope != "default" && AnonGramEncryptedDb.activeAccountScope == curScope) {
                        AnonGramEncryptedDb.ensureOpenWithoutPasscode(appCtx)
                    }
                }
                // Ждём завершения сохранения OfflineDeviceCert / Bootstrap, если прямо сейчас идёт оффлайн-вход
                var waitChecks = 0
                while (com.anongram.app.features.transfer.offline.transport.OfflineTransferCoordinator.isImportingOfflineBootstrap && waitChecks < 30) {
                    kotlinx.coroutines.delay(150L)
                    waitChecks++
                }
                val pendingOutcome = com.anongram.app.features.auth.registration.data.PendingRegistrationSyncManager
                    .syncIfPending(appCtx)
                val offlineAct = com.anongram.app.features.transfer.offline.transport.OfflineTransferCoordinator
                    .activatePendingOfflineCertIfNeeded(appCtx)
                if (offlineAct == "device_revoked") {
                    stop()
                    onDeviceRevokedCallback?.invoke("device_revoked")
                    return@launch
                }
                client.start()
                if (offlineAct == "activated") {
                    client.forceReconnectIfNeeded()
                }
                com.anongram.app.features.transfer.offline.transport.OfflineTransferCoordinator
                    .flushPendingRevocationsIfNeeded(appCtx)
                refreshSiblings(appCtx, force = true)
                pullOwnProfileFromServer(appCtx)
                syncPeerProfilesFromServer(appCtx)
                if (pendingOutcome is com.anongram.app.features.auth.registration.data.PendingSyncOutcome.Registered) {
                    publishOwnAvatarUpdate(appCtx, onlyIfChanged = true)
                    publishOwnAppearanceUpdate(appCtx, onlyIfChanged = true)
                    publishFullProfileSync(appCtx)
                    flushPendingOutboxNow(appCtx)
                }
            }
            periodicProfilePullJob?.cancel()
            periodicProfilePullJob = syncScope.launch {
                while (clientRef.get() === client) {
                    kotlinx.coroutines.delay(90_000L)
                    if (isAppForeground && com.anongram.app.features.settings.dev.data.DevModeStore.isNetworkEnabled()) {
                        pullOwnProfileFromServer(appCtx)
                        publishHybridPrekeyIfNeeded(appCtx)
                    }
                }
            }
            periodicHttpPullJob?.cancel()
            periodicHttpPullJob = syncScope.launch {
                var tick = 0
                while (clientRef.get() === client) {
                    kotlinx.coroutines.delay(3_500L)
                    tick++
                    if (isAppForeground && com.anongram.app.features.settings.dev.data.DevModeStore.isNetworkEnabled()) {
                        val wsAuthed = isWsReady()
                        if (!wsAuthed) {
                            client.forceReconnectIfNeeded()
                            pullOfflineEnvelopesHttpFallback(appCtx)
                        } else if (tick % 4 == 0) {
                            client.forceReconnectIfNeeded()
                            pullOfflineEnvelopesHttpFallback(appCtx)
                        }
                        if (tick % 4 == 0) flushPendingOutboxNow(appCtx)
                    }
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

    data class PeerReadReceiptEvent(
        val from: String,
        val readIds: List<String>,
        val lastReadId: String,
        val groupId: String = ""
    )

    private val _peerReadFlow = kotlinx.coroutines.flow.MutableSharedFlow<PeerReadReceiptEvent>(extraBufferCapacity = 32)
    val peerReadFlow: kotlinx.coroutines.flow.SharedFlow<PeerReadReceiptEvent> = _peerReadFlow

    private val lastTypingSent = java.util.concurrent.ConcurrentHashMap<String, Pair<Boolean, Long>>()

    fun sendPeerTyping(targetPublicId: String, isTyping: Boolean, activity: String = "") {
        val cleanId = targetPublicId.trim().lowercase().removePrefix("dm_").removePrefix("p2p_").removePrefix("0x")
        if (cleanId.isBlank() || cleanId == "0") return
        val client = clientRef.get() ?: return
        // Один сигнал на чат: повтор "печатает" не чаще раз в 2.5 с, "перестал" — один раз.
        // Статусы разных чатов независимы, поэтому можно печатать в нескольких чатах сразу.
        val now = System.currentTimeMillis()
        val prev = lastTypingSent[cleanId]
        if (isTyping) {
            if (prev != null && prev.first && now - prev.second < 2_500L) return
        } else {
            if (prev != null && !prev.first) return
        }
        lastTypingSent[cleanId] = isTyping to now
        client.enqueueJson(
            JSONObject().apply {
                put("type", "typing")
                put("to", cleanId)
                put("isTyping", isTyping)
                if (activity.isNotBlank()) put("activity", activity)
            }
        )
    }

    internal fun queueNotificationReadReceipts(
        context: Context,
        chat: PersistedChatMeta,
        messages: List<ChatMessage>
    ): Boolean {
        val creds = loadCredentials(context) ?: return false
        return NotificationReadReceipts.enqueue(
            context, creds.publicId, chat, resolvePeerPublicId(chat.chatId, chat, creds.publicId), messages
        )
    }

    fun sendPeerReadReceipt(
        targetPublicId: String,
        lastReadId: String,
        readIds: List<String> = emptyList()
    ) {
        val policy = com.anongram.app.features.settings.privacy.data.PrivacyPolicyStore.state.value
        if (!policy.readReceiptsEnabled) {
            return
        }
        val cleanId = targetPublicId.trim().lowercase().removePrefix("dm_").removePrefix("p2p_").removePrefix("0x")
        if (cleanId.isBlank() || cleanId == "0") return
        val isGroup = com.anongram.app.features.chats.group.data.DbGroupRepository.groupsFlow.value.containsKey(cleanId) ||
            ChatsDbDao.loadAllChatMeta()[cleanId]?.chatType?.startsWith("group", ignoreCase = true) == true
        if (policy.hideReadTime && !isGroup) {
            val isContact = InMemoryContactRepository.findByKeyOrId(cleanId) != null
            if (!com.anongram.app.features.settings.privacy.data.PrivacyPolicyStore.isAllowedForPeer(
                    com.anongram.app.features.settings.privacy.data.PrivacyRuleKey.LAST_SEEN,
                    cleanId,
                    isContact
                )
            ) return
        }
        val client = clientRef.get() ?: return
        val effectiveIds = buildList {
            readIds.forEach { id ->
                val clean = id.trim()
                if (clean.isNotEmpty() && clean !in this) add(clean)
            }
            val cleanLast = lastReadId.trim()
            if (cleanLast.isNotEmpty() && cleanLast !in this) add(cleanLast)
        }.takeLast(150)
        if (effectiveIds.isEmpty()) return
        val idsArr = JSONArray().apply { effectiveIds.forEach { put(it) } }
        client.enqueueJson(
            JSONObject().apply {
                put("type", "read_receipt")
                put("to", cleanId)
                if (isGroup) put("groupId", cleanId)
                put("lastReadId", effectiveIds.last())
                put("readIds", idsArr)
                put("readAt", System.currentTimeMillis() / 1000L)
            }
        )
    }

    /**
     * Гарантированный foreground catch-up: работает даже при отключённом фоне / FGS.
     * Сразу вытягивает все накопленные конверты по HTTPS и досылает исходящую очередь.
     */
    fun triggerForegroundCatchUp(context: Context) {
        val appCtx = context.applicationContext
        if (!com.anongram.app.features.settings.dev.data.DevModeStore.isNetworkEnabled()) return
        com.anongram.app.features.chats.group.data.DbGroupRepository.syncFromServer(appCtx)
        syncScope.launch {
            pullOfflineEnvelopesHttpFallback(appCtx)
            flushPendingOutboxNow(appCtx, forceHttp = !isWsReady())
        }
    }

    /**
     * Запрашивает недостающую историю чатов у Master-устройства (для не-мастер устройств).
     */
    /**
     * Отправляет конкретному связанному устройству подписанный [DelegationCert] (или команду очистки),
     * когда Master включает/выключает для него индивидуальное право «Подключать новые устройства».
     */
    fun sendDeviceDelegationUpdate(
        context: Context,
        targetDeviceIdHex: String,
        delegationCertJson: String?
    ) {
        val appCtx = context.applicationContext
        val cleanTarget = targetDeviceIdHex.trim().lowercase()
        if (cleanTarget.isBlank()) return
        syncScope.launch {
            val creds = loadCredentials(appCtx) ?: return@launch
            if (!creds.isMaster) return@launch
            refreshSiblings(appCtx, force = true)
            val targets = getSiblingTargets(appCtx).filter { it.first.equals(cleanTarget, true) }
            if (targets.isEmpty()) return@launch
            val bodyJson = JSONObject().apply {
                put("kind", "device_delegation_update")
                put("targetDeviceId", cleanTarget)
                if (!delegationCertJson.isNullOrBlank()) {
                    put("delegationCertJson", delegationCertJson)
                } else {
                    put("delegationCertJson", "")
                }
            }.toString().toByteArray(StandardCharsets.UTF_8)
            val aad = "anongram/md-sync/v1|${creds.publicId}".toByteArray(StandardCharsets.UTF_8)
            val sealed = sealDeviceFrame(appCtx, creds.publicId, bodyJson, aad, targets) ?: return@launch
            val wrapsArr = JSONArray().apply {
                sealed.wraps.forEach { w ->
                    put(JSONObject().apply {
                        put("targetDeviceId", w.targetDeviceId)
                        put("wrappedCekB64", w.wrappedCekB64)
                    })
                }
            }
            val frame = JSONObject().apply {
                put("type", "multi_envelope")
                put("recipientId", creds.publicId)
                put("shieldLevel", SHIELD_LEVEL)
                put("ciphertextB64", sealed.ciphertextB64)
                put("wraps", wrapsArr)
            }
            val client = clientRef.get()
            if (client != null && isWsReady()) {
                client.enqueueJson(frame)
            } else {
                sendEnvelopeHttpFallback(appCtx, creds, frame)
            }
        }
    }

    /**
     * Zero-Knowledge E2EE синхронизация добавления/обновления контакта между Master и связанными устройствами.
     * Сервер получает исключительно шифротекст `multi_envelope` и никогда не видит данные контактов.
     */
    fun publishContactUpsert(
        context: Context,
        contact: com.anongram.app.features.contacts.common.Contact
    ) {
        val appCtx = context.applicationContext
        if (!com.anongram.app.features.settings.dev.data.DevModeStore.isNetworkEnabled()) return
        syncScope.launch {
            val creds = loadCredentials(appCtx) ?: return@launch
            refreshSiblings(appCtx, force = false)
            val targets = getSiblingTargets(appCtx)
            if (targets.isEmpty()) return@launch
            val contactObj = JSONObject().apply {
                put("id", contact.id)
                put("name", contact.name)
                put("fingerprint", contact.fingerprint)
                put("publicIdHex", contact.publicIdHex)
                put("handle", contact.handle ?: "")
                put("bio", contact.bio ?: "")
                put("note", contact.note)
                put("avatarUri", contact.avatarUri ?: "")
                put("isSasVerified", contact.isSasVerified)
            }
            val bodyJson = JSONObject().apply {
                put("kind", "contact_upsert")
                put("senderDeviceId", creds.deviceId)
                put("contact", contactObj)
            }.toString().toByteArray(StandardCharsets.UTF_8)
            val aad = "anongram/md-sync/v1|${creds.publicId}".toByteArray(StandardCharsets.UTF_8)
            val sealed = sealDeviceFrame(appCtx, creds.publicId, bodyJson, aad, targets) ?: return@launch
            val wrapsArr = JSONArray().apply {
                sealed.wraps.forEach { w ->
                    put(JSONObject().apply {
                        put("targetDeviceId", w.targetDeviceId)
                        put("wrappedCekB64", w.wrappedCekB64)
                    })
                }
            }
            val frame = JSONObject().apply {
                put("type", "multi_envelope")
                put("recipientId", creds.publicId)
                put("shieldLevel", SHIELD_LEVEL)
                put("ciphertextB64", sealed.ciphertextB64)
                put("wraps", wrapsArr)
            }
            val client = clientRef.get()
            if (client != null && isWsReady()) {
                client.enqueueJson(frame)
            } else {
                sendEnvelopeHttpFallback(appCtx, creds, frame)
            }
        }
    }

    /**
     * Zero-Knowledge E2EE синхронизация удаления контакта между устройствами аккаунта.
     * На не-мастер устройстве с запрещённым `canDeleteContacts` отправка заблокирована локально,
     * а Master дополнительно перепроверяет политику отправителя перед удалением.
     */
    fun publishContactDelete(
        context: Context,
        ids: Set<String>
    ) {
        if (ids.isEmpty()) return
        val appCtx = context.applicationContext
        if (!com.anongram.app.features.settings.dev.data.DevModeStore.isNetworkEnabled()) return
        if (!com.anongram.app.features.settings.devices.remote.data.LocalDevicePermissionsStore.current().canDeleteContacts) {
            return
        }
        syncScope.launch {
            val creds = loadCredentials(appCtx) ?: return@launch
            refreshSiblings(appCtx, force = false)
            val targets = getSiblingTargets(appCtx)
            if (targets.isEmpty()) return@launch
            val idsArr = JSONArray().apply {
                ids.forEach { id -> if (id.isNotBlank()) put(id.trim()) }
            }
            val bodyJson = JSONObject().apply {
                put("kind", "contact_delete")
                put("senderDeviceId", creds.deviceId)
                put("ids", idsArr)
            }.toString().toByteArray(StandardCharsets.UTF_8)
            val aad = "anongram/md-sync/v1|${creds.publicId}".toByteArray(StandardCharsets.UTF_8)
            val sealed = sealDeviceFrame(appCtx, creds.publicId, bodyJson, aad, targets) ?: return@launch
            val wrapsArr = JSONArray().apply {
                sealed.wraps.forEach { w ->
                    put(JSONObject().apply {
                        put("targetDeviceId", w.targetDeviceId)
                        put("wrappedCekB64", w.wrappedCekB64)
                    })
                }
            }
            val frame = JSONObject().apply {
                put("type", "multi_envelope")
                put("recipientId", creds.publicId)
                put("shieldLevel", SHIELD_LEVEL)
                put("ciphertextB64", sealed.ciphertextB64)
                put("wraps", wrapsArr)
            }
            val client = clientRef.get()
            if (client != null && isWsReady()) {
                client.enqueueJson(frame)
            } else {
                sendEnvelopeHttpFallback(appCtx, creds, frame)
            }
        }
    }

    private val draftSyncJobs = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.Job>()

    @Volatile
    private var cachedDraftAllowedSiblingIds: Set<String> = emptySet()

    /**
     * Мгновенно обновляет локальный кэш устройств с разрешённой синхронизацией черновиков,
     * когда Master переключает тумблер «Синхронизация черновиков» для конкретного устройства.
     */
    fun updateCachedSiblingDraftSync(deviceIdHex: String, allowed: Boolean) {
        val clean = deviceIdHex.trim().lowercase()
        if (clean.isEmpty()) return
        cachedDraftAllowedSiblingIds = if (allowed) {
            cachedDraftAllowedSiblingIds + clean
        } else {
            cachedDraftAllowedSiblingIds - clean
        }
    }

    /**
     * Досылает все текущие непустые локальные черновики конкретному устройству,
     * когда Master только что включил для него «Синхронизация черновиков».
     */
    fun pushExistingDraftsToDevice(context: Context, targetDeviceIdHex: String) {
        val cleanTarget = targetDeviceIdHex.trim().lowercase()
        if (cleanTarget.isEmpty()) return
        val appCtx = context.applicationContext
        syncScope.launch {
            kotlinx.coroutines.delay(450L)
            val drafts = com.anongram.app.features.drafts.ChatDraftsRepository.instance.drafts.value.values
            for (draft in drafts) {
                if (draft.isEmpty) continue
                val cid = draft.chatId.trim()
                if (cid.isEmpty() || cid.startsWith("otp_") || cid.startsWith("dev_")) continue
                val body = JSONObject().apply {
                    put("kind", "chat_draft_sync")
                    put("chatId", cid)
                    put("text", draft.text)
                    draft.replyToMessageId?.let { put("replyToMessageId", it) }
                    draft.replyToSubIndex?.let { put("replyToSubIndex", it) }
                    draft.replySnippet?.let { put("replySnippet", it) }
                    put("updatedAtMs", draft.updatedAtEpochMs)
                }
                sendSiblingEncryptedControl(
                    appCtx = appCtx,
                    body = body,
                    ephemeral = false,
                    targetDeviceIdFilter = cleanTarget,
                    replaceMsgTag = "draft_$cid"
                )
            }
        }
    }

    /**
     * Общий Zero-Knowledge E2EE-отправитель служебных команд синка сиблингам аккаунта.
     * Если `ephemeral = true`, пакет отправляется ТОЛЬКО по активному WebSocket и не ложится в offline_envelopes.
     */
    private suspend fun sendSiblingEncryptedControl(
        appCtx: Context,
        body: JSONObject,
        ephemeral: Boolean = false,
        targetDeviceIdFilter: String? = null,
        allowedDeviceIds: Set<String>? = null,
        replaceMsgTag: String? = null
    ) {
        if (!com.anongram.app.features.settings.dev.data.DevModeStore.isNetworkEnabled()) return
        val client = clientRef.get()
        if (ephemeral && (client == null || !isWsReady())) return
        val creds = loadCredentials(appCtx) ?: return
        val group = com.anongram.app.features.chats.group.data.DbGroupRepository.groupsFlow.value[body.optString("chatId")]
        if (group?.deliveryDevices == "MASTER_ONLY") return
        refreshSiblings(appCtx, force = false)
        val allTargets = getSiblingTargets(appCtx)
        val targets = allTargets.filter { (devId, _) ->
            val matchSingle = targetDeviceIdFilter.isNullOrBlank() || devId.equals(targetDeviceIdFilter, ignoreCase = true)
            val matchSet = allowedDeviceIds == null || devId.lowercase() in allowedDeviceIds
            matchSingle && matchSet
        }
        if (targets.isEmpty()) return
        if (!body.has("senderDeviceId")) {
            body.put("senderDeviceId", creds.deviceId)
        }
        val bodyBytes = body.toString().toByteArray(StandardCharsets.UTF_8)
        val aad = "anongram/md-sync/v1|${creds.publicId}".toByteArray(StandardCharsets.UTF_8)
        val sealed = sealDeviceFrame(appCtx, creds.publicId, bodyBytes, aad, targets) ?: return
        val wrapsArr = JSONArray().apply {
            sealed.wraps.forEach { w ->
                put(JSONObject().apply {
                    put("targetDeviceId", w.targetDeviceId)
                    put("wrappedCekB64", w.wrappedCekB64)
                })
            }
        }
        val frame = JSONObject().apply {
            put("type", "multi_envelope")
            put("recipientId", creds.publicId)
            put("shieldLevel", SHIELD_LEVEL)
            put("ciphertextB64", sealed.ciphertextB64)
            put("wraps", wrapsArr)
            if (ephemeral) put("ephemeral", true)
            if (!replaceMsgTag.isNullOrBlank()) {
                put("clientMsgTag", replaceMsgTag)
                put("retractMsgTag", replaceMsgTag)
            }
        }
        if (client != null && isWsReady()) {
            client.enqueueJson(frame)
        } else if (!ephemeral) {
            sendEnvelopeHttpFallback(appCtx, creds, frame)
        }
    }

    /**
     * E2EE-синхронизация архивации/разархивации чатов между устройствами аккаунта.
     */
    fun publishChatArchiveSync(
        chatIds: Collection<String>,
        isArchived: Boolean,
        updatedAtMs: Long = System.currentTimeMillis()
    ) {
        val cleanIds = chatIds.map { it.trim() }.filter { it.isNotEmpty() && it != "0" && !it.startsWith("otp_") }.distinct()
        if (cleanIds.isEmpty()) return
        val appCtx = appContext ?: AnonGramEncryptedDb.getAppContextOrNull() ?: return
        syncScope.launch {
            val body = JSONObject().apply {
                put("kind", "chat_archive_sync")
                put("chatIds", JSONArray(cleanIds))
                put("isArchived", isArchived)
                put("updatedAtMs", updatedAtMs)
            }
            sendSiblingEncryptedControl(appCtx, body)
        }
    }

    /**
     * E2EE-синхронизация настроек архива (`keepChatsArchived`, `autoArchiveUnknown`).
     */
    fun publishArchiveSettingsSync(
        context: Context,
        keepChatsArchived: Boolean,
        autoArchiveUnknown: Boolean,
        updatedAtMs: Long = System.currentTimeMillis(),
        targetDeviceId: String? = null
    ) {
        val appCtx = context.applicationContext
        syncScope.launch {
            val body = JSONObject().apply {
                put("kind", "archive_settings_sync")
                put("keepChatsArchived", keepChatsArchived)
                put("autoArchiveUnknown", autoArchiveUnknown)
                put("updatedAtMs", updatedAtMs)
            }
            sendSiblingEncryptedControl(appCtx, body, targetDeviceIdFilter = targetDeviceId)
        }
    }

    /**
     * E2EE-синхронизация добавления/удаления из «Чёрного списка».
     */
    fun publishBlacklistSync(
        context: Context,
        peerId: String,
        blocked: Boolean,
        updatedAtMs: Long = System.currentTimeMillis()
    ) {
        val cleanPeer = com.anongram.app.features.chats.user_profile.data.BlockedUsersStore.normalizePeerId(peerId)
        if (cleanPeer.isEmpty() || cleanPeer == "0") return
        val appCtx = context.applicationContext
        if (!com.anongram.app.features.settings.devices.remote.data.LocalDevicePermissionsStore.current().canEditPrivacy) {
            return
        }
        syncScope.launch {
            val body = JSONObject().apply {
                put("kind", "blacklist_sync")
                put("action", if (blocked) "block" else "unblock")
                put("peerId", cleanPeer)
                put("updatedAtMs", updatedAtMs)
            }
            sendSiblingEncryptedControl(appCtx, body)
        }
    }

    /**
     * Отправляет полный снимок «Чёрного списка» конкретному связанному устройству (при history catch-up).
     */
    suspend fun publishBlacklistSnapshotToDevice(
        context: Context,
        targetDeviceId: String
    ) {
        val appCtx = context.applicationContext
        com.anongram.app.features.chats.user_profile.data.BlockedUsersStore.ensureInitialized(appCtx)
        val blocked = com.anongram.app.features.chats.user_profile.data.BlockedUsersStore.blockedIds.value
        if (blocked.isEmpty()) return
        val body = JSONObject().apply {
            put("kind", "blacklist_sync")
            put("action", "snapshot")
            put("peerIds", JSONArray(blocked.toList()))
            put("updatedAtMs", System.currentTimeMillis())
        }
        sendSiblingEncryptedControl(appCtx, body, targetDeviceIdFilter = targetDeviceId)
    }

    /**
     * E2EE-синхронизация статуса прочтения чатов (сбрасывает счётчик непрочитанных на других устройствах).
     */
    fun publishChatReadSync(
        chatIds: Collection<String>,
        readUpToMs: Long = System.currentTimeMillis()
    ) {
        val cleanIds = chatIds.map { it.trim() }.filter { it.isNotEmpty() && it != "0" && !it.startsWith("otp_") }.distinct()
        if (cleanIds.isEmpty()) return
        val appCtx = appContext ?: AnonGramEncryptedDb.getAppContextOrNull() ?: return
        syncScope.launch {
            val body = JSONObject().apply {
                put("kind", "chat_read_sync")
                put("chatIds", JSONArray(cleanIds))
                put("readUpToMs", readUpToMs)
            }
            sendSiblingEncryptedControl(appCtx, body)
        }
    }

    /**
     * E2EE-синхронизация черновиков по живому WebSocket (с debounce ~700мс, ephemeral = true).
     * Управляется Master-устройством индивидуально для каждого связанного устройства (`policy.canSyncDrafts`, дефолт OFF):
     * - На связанном устройстве ничего не шлёт, если `canSyncDrafts == false`.
     * - На Master шифрует и отправляет конверт ТОЛЬКО тем устройствам, у которых `canSyncDrafts == true`.
     */
    fun scheduleDraftSync(
        draft: com.anongram.app.features.drafts.ChatDraft,
        immediate: Boolean = false
    ) {
        val cid = draft.chatId.trim()
        if (cid.isEmpty() || cid.startsWith("otp_") || cid.startsWith("dev_")) return
        val appCtx = appContext ?: AnonGramEncryptedDb.getAppContextOrNull() ?: return
        val creds = loadCredentials(appCtx) ?: return
        if (!creds.isMaster && !com.anongram.app.features.settings.devices.remote.data.LocalDevicePermissionsStore.current().canSyncDrafts) {
            return
        }
        draftSyncJobs.remove(cid)?.cancel()
        val job = syncScope.launch {
            if (!immediate) {
                kotlinx.coroutines.delay(550L)
            }
            if (!creds.isMaster && !com.anongram.app.features.settings.devices.remote.data.LocalDevicePermissionsStore.current().canSyncDrafts) {
                return@launch
            }
            refreshSiblings(appCtx, force = false)
            val allowedTargets = cachedDraftAllowedSiblingIds
            if (allowedTargets.isEmpty()) return@launch
            val body = JSONObject().apply {
                put("kind", "chat_draft_sync")
                put("chatId", cid)
                put("text", draft.text)
                draft.replyToMessageId?.let { put("replyToMessageId", it) }
                draft.replyToSubIndex?.let { put("replyToSubIndex", it) }
                draft.replySnippet?.let { put("replySnippet", it) }
                put("updatedAtMs", draft.updatedAtEpochMs)
            }
            sendSiblingEncryptedControl(
                appCtx = appCtx,
                body = body,
                ephemeral = false,
                allowedDeviceIds = allowedTargets,
                replaceMsgTag = "draft_$cid"
            )
        }
        draftSyncJobs[cid] = job
    }

    fun requestHistoryCatchUpFromMaster(context: Context, sinceEpochMs: Long = 0L) {
        val appCtx = context.applicationContext
        if (!com.anongram.app.features.settings.dev.data.DevModeStore.isNetworkEnabled()) return
        syncScope.launch {
            val creds = loadCredentials(appCtx) ?: return@launch
            if (creds.isMaster) return@launch
            val keys = verifiedDeviceKeys(appCtx,creds.publicId) ?: return@launch
            val siblings = getSiblingTargets(appCtx).filter { keys.optString(it.first) == keys.optString("_master") }
            if (siblings.isEmpty()) return@launch
            val bodyJson = JSONObject().apply {
                put("kind", "history_gap_request")
                put("requesterDeviceId", creds.deviceId)
                put("sinceEpochMs", sinceEpochMs)
            }.toString().toByteArray(StandardCharsets.UTF_8)
            val aad = "anongram/md-sync/v1|${creds.publicId}".toByteArray(StandardCharsets.UTF_8)
            val sealed = sealDeviceFrame(appCtx, creds.publicId, bodyJson, aad, siblings) ?: return@launch
            val wrapsArr = JSONArray().apply {
                sealed.wraps.forEach { w ->
                    put(JSONObject().apply {
                        put("targetDeviceId", w.targetDeviceId)
                        put("wrappedCekB64", w.wrappedCekB64)
                    })
                }
            }
            val frame = JSONObject().apply {
                put("type", "multi_envelope")
                put("recipientId", creds.publicId)
                put("shieldLevel", SHIELD_LEVEL)
                put("ciphertextB64", sealed.ciphertextB64)
                put("wraps", wrapsArr)
            }
            val client = clientRef.get()
            if (client != null && isWsReady()) {
                client.enqueueJson(frame)
            } else {
                sendEnvelopeHttpFallback(appCtx, creds, frame)
            }
        }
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
            val body = JSONObject().apply {
                put("kind", kind)
                put("chatId", chatId)
            }
            val frame = buildMultiEnvelopeFrame(
                peerPublicId, "anongram/p2p-sync/v1", peerTargets, body, context = appCtx
            ) ?: return@launch
            client.enqueueJson(frame)
        }
    }

    @Volatile
    private var isAppForeground: Boolean = false
    private var presenceHeartbeatJob: kotlinx.coroutines.Job? = null

    internal fun isUiForeground(): Boolean = isAppForeground

    fun setForegroundOnline(context: Context, online: Boolean) {
        isAppForeground = online
        com.anongram.app.features.settings.privacy.data.PrivacyPolicyStore.load(context)
        sendPresencePingNow(online)
        presenceHeartbeatJob?.cancel()
        if (!online && !com.anongram.app.features.push.data.PushSettingsStore.isForegroundServiceEnabled(context)) {
            stop()
            return
        }
        if (online) {
            if (clientRef.get() == null) {
                onDeviceRevokedCallback?.let { ensureStarted(context, it) }
            }
            activeOpenChatId?.let(ChatsDbDao::notifyChatUpdated)
            clientRef.get()?.forceReconnectIfNeeded()
            syncScope.launch {
                pullOfflineEnvelopesHttpFallback(context.applicationContext)
                flushPendingOutboxNow(context.applicationContext)
            }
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

    fun isWsReady(): Boolean = clientRef.get()?.isAuthed?.value == true

    fun isLocalOnline(): Boolean =
        com.anongram.app.features.settings.dev.data.DevModeStore.isNetworkEnabled() &&
            _deviceNetworkOnlineFlow.value &&
            _channelStateFlow.value != SyncChannelState.OFFLINE

    fun publishHandleUpdate(context: Context, rawHandle: String) {
        val appCtx = context.applicationContext
        val clean = rawHandle.trim().removePrefix("@")
            .filter { it.isLetterOrDigit() || it == '_' || it == '-' || it == '.' }
            .take(32)
        if (clean.isEmpty()) {
            runCatching { KeystoreVault(appCtx).updateHandle(null) }
            com.anongram.app.features.profile.data.ProfileMetaStore.saveFields(appCtx, username = "")
            if (isWsReady()) {
                clientRef.get()?.enqueueJson(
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
            clientRef.get()?.enqueueJson(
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

        val client = clientRef.get()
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
                    put("online", isAppForeground)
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
            msg.contains("HTTP 410", ignoreCase = true)
    }

    private fun handlePeerAccountDeleted(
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
        val client = clientRef.get()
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

    private suspend fun pullOwnProfileFromServer(context: Context) {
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

    fun stop() {
        periodicProfilePullJob?.cancel()
        periodicProfilePullJob = null
        periodicHttpPullJob?.cancel()
        periodicHttpPullJob = null
        wsAuthedObserverJob?.cancel()
        wsAuthedObserverJob = null
        _wsReadyFlow.value = false
        val cb = networkCallbackRef.getAndSet(null)
        if (cb != null) {
            appContext?.let { ctx ->
                val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                runCatching { cm?.unregisterNetworkCallback(cb) }
            }
        }
        clientRef.getAndSet(null)?.stop()
        cachedSiblings = emptyList()
        cachedDraftAllowedSiblingIds = emptySet()
        draftSyncJobs.values.forEach { it.cancel() }
        draftSyncJobs.clear()
        lastSiblingsRefreshMs = 0L
        PendingMediaDownloadStore.resetMemory()
    }

    private suspend fun restoreOwnProfileFromServerIfEmpty(context: Context) {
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

    /**
     * Отправляет новое или отредактированное сообщение (включая зашифрованные медиа-блобы)
     * всем остальным активным устройствам текущего аккаунта.
     */
    fun triggerPostOfflineSyncIfStarted(context: Context) {
        val appCtx = context.applicationContext
        if (clientRef.get() == null) return
        com.anongram.app.features.chats.group.data.DbGroupRepository.syncFromServer(appCtx)
        syncScope.launch {
            refreshSiblings(appCtx, force = true)
            pullOwnProfileFromServer(appCtx)
            pullOfflineEnvelopesHttpFallback(appCtx)
            flushPendingOutboxForActiveAccount(appCtx)
            syncSavedMessages(appCtx)
            RelayMediaTransferManager.retryEligiblePendingDownloads(appCtx)
        }
    }

    internal fun retryGroupInbox(context: Context) {
        syncScope.launch { pullOfflineEnvelopesHttpFallback(context.applicationContext) }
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

    internal suspend fun flushNotificationReadReceiptsFromWorker(context: Context) {
        flushPendingOutboxForActiveAccount(context, onlyReadReceipts = true)
    }

    private suspend fun flushPendingOutboxForActiveAccount(context: Context, onlyReadReceipts: Boolean = false) {
        outboxFlushMutex.withLock {
            val appCtx = context.applicationContext
            val creds = loadCredentials(appCtx) ?: return
            val accountScope = AnonGramEncryptedDb.normalizeScope(creds.publicId)
            val items = PendingOutboxStore.listForAccount(appCtx, accountScope)
            if (items.isEmpty()) return
            if (onlyReadReceipts && (!AnonGramEncryptedDb.isUnlocked() ||
                    AnonGramEncryptedDb.activeAccountScope != accountScope)) return
            val siblingTargets = if (onlyReadReceipts) emptyList() else getSiblingTargets(appCtx)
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
                    val prepared = preparePendingOutboxBodyForSend(appCtx, body)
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
                    if (route == "own" && targets.isEmpty() && hasFreshSiblingSnapshot() &&
                        !body.has("_sealedCommand")) {
                        PendingOutboxStore.removeAndMarkDelivered(appCtx, accountScope, item.chatId, item.messageId, recordReceipt = false)
                        continue
                    }
                    val persistedFrame = body.optJSONObject("_sealedCommand")
                    val frame = persistedFrame ?: buildMultiEnvelopeFrame(
                        recipientPublicId = recipient,
                        aadPrefix = if (route == "own") "anongram/md-sync/v1" else "anongram/p2p-sync/v1",
                        targets = targets, body = body, context = appCtx, expectedSender = creds.publicId
                    )
                    if (frame == null) {
                        anyDeferred = true
                        continue
                    }
                    if (persistedFrame == null) {
                        val stored = JSONObject(body.toString()).put("_deliveryRoute", route).put("_sealedCommand", frame)
                        PendingOutboxStore.enqueue(appCtx, item.copy(baseBodyJson = stored.toString()))
                    }
                    val client = clientRef.get()
                    if (wsReady && !forceHttp && item.attemptCount == 0 && client != null) {
                        val ticket = when {
                            readReceipt -> "${NotificationReadReceipts.KIND}|${frame.optJSONArray("wraps")?.length() ?: 0}"
                            route == "own" -> "sib_only"
                            else -> "peer"
                        }
                        client.enqueueJson(frame, trackingId = "$accountScope|${item.chatId}|${item.messageId}|$ticket")
                        PendingOutboxStore.markAttempt(appCtx, accountScope, item.chatId, item.messageId, "ws_sent_awaiting_ack")
                    } else if (sendEnvelopeHttpFallback(appCtx, creds, frame, requireAllTargets = readReceipt)) {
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
                        sealAndSend(creds.publicId, "anongram/md-sync/v1", siblingTargets, body, trackingId = track)

                    } else {
                        val frame = buildMultiEnvelopeFrame(creds.publicId, "anongram/md-sync/v1", siblingTargets, body)
                        if (frame != null) {
                            val ok = sendEnvelopeHttpFallback(appCtx, creds, frame)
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
                            sealAndSend(
                                recipientPublicId = peerId,
                                aadPrefix = "anongram/p2p-sync/v1",
                                targets = pTargets,
                                body = body,
                                trackingId = "${accountScope}|${item.chatId}|${item.messageId}|peer"
                            )
                            PendingOutboxStore.markAttempt(appCtx, accountScope, item.chatId, item.messageId, "ws_sent_awaiting_ack")
                        } else {
                            val frame = buildMultiEnvelopeFrame(peerId, "anongram/p2p-sync/v1", pTargets, body)
                            if (frame != null && sendEnvelopeHttpFallback(appCtx, creds, frame)) {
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
                    if (item.chatId == "0" && !hasFreshSiblingSnapshot()) {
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
            val creds = loadCredentials(ctx) ?: return false
            val scope = AnonGramEncryptedDb.normalizeScope(creds.publicId)
            val db = AnonGramEncryptedDb.getDbOrNull() ?: return false
            val scopeEvent = AnonGramEncryptedDb.scopeStateFlow.value
            fun stillActive(): Boolean = AnonGramEncryptedDb.scopeStateFlow.value == scopeEvent &&
                scope == AnonGramEncryptedDb.activeAccountScope && AnonGramEncryptedDb.getDbOrNull() === db &&
                loadCredentials(ctx) == creds
            if (!stillActive()) return false
            if (com.anongram.app.features.auth.registration.data.PendingRegistrationSyncManager.isPending(ctx,creds.publicId)) return true
            val targets = getSiblingTargets(ctx)
            if (!stillActive() || !hasFreshSiblingSnapshot()) return true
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
                        val attached = if (collectMediaRefs(message.attachment).isEmpty()) true else
                            mediaOutboxPrepareMutex.withLock {
                                if (!stillActive()) return@withLock false
                                try {
                                    attachMediaArraysForAttachment(ctx,creds,message.id,message.attachment,
                                        expectedAcks = 1,mediaRelay = mediaRelay,mediaBlobs = mediaBlobs)
                                } catch (ce: kotlinx.coroutines.CancellationException) {
                                    // A user may cancel the message's media upload. The delete
                                    // tombstone will supersede this revision on the next pass.
                                    if (com.anongram.app.features.chats.media.MediaUploadTracker.isMessageCancelled(message.id)) false else throw ce
                                }
                            }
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
                    val frame = buildMultiEnvelopeFrame(creds.publicId,"anongram/md-sync/v1",listOf(target),body,
                        context = ctx, expectedSender = creds.publicId)
                    if (!stillActive()) return
                    journal.recordAttempt(target.first,event,System.currentTimeMillis())
                    if (frame != null) {
                        val client = clientRef.get()
                        if (client != null && isWsReady()) {
                            client.enqueueJson(frame)
                            kotlinx.coroutines.delay(100L)
                        } else {
                            sendEnvelopeHttpFallback(ctx,creds,frame)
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
    private fun applySavedSyncCommand(context: Context, body: JSONObject, myPublicId: String): Boolean {
        return when (body.optString("kind")) {
            "chat_msg_upsert" -> {
                val message = body.optJSONObject("msg") ?: return false
                val id = message.optString("id")
                val epochMs = message.optLong("epochMs")
                val payloadRaw = message.optString("payloadRaw","{}")
                val payload = runCatching { JSONObject(payloadRaw) }.getOrNull() ?: return false
                val incoming = payload.optLong("savedUpdatedAt") to payload.optString("savedUpdateId")
                if (ChatsDbDao.isMessageDeletedTombstone("0",id) || epochMs <= ChatsDbDao.getChatClearedBefore("0")) return true
                applyIncomingMessageUpsert(context,body,true,myPublicId)
                val current = ChatsDbDao.savedRevision(id)
                if (!ChatsDbDao.hasMessageInChat("0",id) || !SavedSyncEvent.isAtLeast(current,incoming)) return false
                if (current != incoming) return true
                val decoded = ChatsDbDao.decodeMessage(id,message.optString("direction","OUTGOING"),
                    message.optString("text"),message.optString("replyToId").ifBlank { null },
                    message.optInt("statusOrd",1),payloadRaw,epochMs,message.optBoolean("isEdited"))
                collectMediaRefs(decoded.attachment).all { MediaVaultManager.getIndexedMetadata(it.fileId) != null }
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

    internal suspend fun buildMultiEnvelopeFrame(
        recipientPublicId: String,
        aadPrefix: String,
        targets: List<Pair<String, ByteArray>>,
        body: JSONObject,
        plainBytes: ByteArray? = null,
        context: Context? = appContext,
        expectedSender: String? = null
    ): JSONObject? {
        if (targets.isEmpty()) return null
        val cleanRecipient = recipientPublicId.trim().lowercase()
        val aad = "$aadPrefix|$cleanRecipient".toByteArray(StandardCharsets.UTF_8)
        val plain = plainBytes ?: body.toString().toByteArray(StandardCharsets.UTF_8)
        val app = context ?: return null
        val sealed = sealDeviceFrame(app, cleanRecipient, plain, aad, targets, expectedSender)
            ?: return null
        val envelopeId = java.util.UUID.randomUUID().toString()
        return JSONObject().apply {
            put("type", "multi_envelope")
            put("clientMsgId", envelopeId)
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
            val kind = body.optString("kind", "")
            val bodyChatId = body.optString("chatId", "")
            if (bodyChatId.isNotBlank() && !(bodyChatId == "0" && aadPrefix == "anongram/md-sync/v1")) {
                when (kind) {
                    "chat_msg_upsert" -> {
                        val msgId = body.optJSONObject("msg")?.optString("id", "").orEmpty()
                        if (msgId.isNotBlank()) {
                            put("clientMsgTag", sha256Tag("msg|$bodyChatId|$msgId"))
                        }
                        put("chatTag", sha256Tag("chat|$bodyChatId"))
                        if (msgId.isNotBlank() && aadPrefix == "anongram/p2p-sync/v1" && bodyChatId.startsWith("dm_")) {
                            val message = body.optJSONObject("msg")
                            val payload = message?.optString("payloadRaw")?.let { raw -> runCatching { JSONObject(raw) }.getOrNull() }
                            if (message != null && payload != null && !payload.optBoolean("isSystemEvent") &&
                                !payload.has("attachment") && !message.optBoolean("isEdited")) {
                                kotlinx.coroutines.withTimeoutOrNull(2500) {
                                    try {
                                        com.anongram.app.features.push.wake.LockedPreview.attach(
                                            app, cleanRecipient, envelopeId, message.optString("text"), getJSONArray("wraps")
                                        )
                                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                        throw cancelled
                                    } catch (_: Exception) {
                                        // Preview availability must not prevent delivery of the original message.
                                    }
                                }
                            }
                        }
                    }
                    "chat_msg_delete_everyone" -> {
                        val msgId = body.optString("messageId", "")
                        if (msgId.isNotBlank()) {
                            put("retractMsgTag", sha256Tag("msg|$bodyChatId|$msgId"))
                        }
                    }
                    "chat_clear_everyone", "chat_delete_everyone" -> {
                        put("retractChatTag", sha256Tag("chat|$bodyChatId"))
                        val beforeMs = body.optLong("beforeEpochMs", System.currentTimeMillis())
                        put("retractBeforeTs", (beforeMs / 1000L) + 1L)
                    }
                }
            }
        }
    }

    private fun sha256Tag(input: String): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(input.toByteArray(StandardCharsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(32)
    }

    private suspend fun sealDeviceFrame(
        ctx: Context, peer: String, plain: ByteArray, aad: ByteArray,
        targets: List<Pair<String,ByteArray>>, expectedSender: String? = null
    ): MultiDeviceWsCipher.SealedEnvelope? {
        val me = loadCredentials(ctx) ?: return null
        if (expectedSender != null && me.publicId != expectedSender) return null
        val keys = verifiedDeviceKeys(ctx,peer) ?: return null
        val verified = targets.filter { (id, vk) ->
            id.matches(Regex("[0-9a-f]{32}")) && keys.optString(id).equals(KeyGenerator.bytesToHex(vk),true)
        }
        if (verified.isEmpty() || loadCredentials(ctx) != me) return null
        val seed = loadMyEd25519Seed(ctx) ?: return null
        return try {
            DeviceRatchets.seal(me,seed,peer,plain,aad,verified) { id, vk ->
                if (keys.optString("_master").equals(KeyGenerator.bytesToHex(vk),true))
                    fetchHybridPrekeyBytes(ctx,peer)
                else fetchHybridPrekeyBytes(ctx,peer,id,vk)
            }
        } finally { seed.fill(0) }
    }

    private suspend fun sendEnvelopeHttpFallback(
        context: Context,
        creds: RelayWsSyncClient.Credentials,
        envelopeFrame: JSONObject,
        requireAllTargets: Boolean = false
    ): Boolean {
        val nonce = AuthRemoteApi.fetchChallenge(context, creds.publicId, "relay_send").getOrNull() ?: return false
        val vault = KeystoreVault(context)
        val deviceIdHex = if (creds.isMaster && envelopeFrame.optString("type") != "group_envelope") ""
            else creds.deviceId.lowercase()
        val actorTag = if (deviceIdHex.isBlank()) "master" else deviceIdHex
        val payload = KeyGenerator.buildAuthSigningMessage(
            action = "relay_send",
            publicId = creds.publicId,
            nonce = nonce,
            extra = actorTag
        )
        var edHex = ""
        var mlB64 = ""
        if (creds.isMaster) {
            val phrase = vault.loadSeedPhrase() ?: return false
            val hybrid = KeyGenerator.signHybridWithSeedPhrase(phrase, payload)
            edHex = hybrid.ed25519Hex
            mlB64 = hybrid.mldsaBase64
        } else {
            val seedHex = vault.loadDeviceSeedHex() ?: return false
            val bytes = runCatching { KeyGenerator.hexToBytes(seedHex) }.getOrNull() ?: return false
            edHex = KeyGenerator.bytesToHex(KeyGenerator.signEd25519(bytes, payload))
        }
        val result = AuthRemoteApi.sendRelayEnvelopeHttp(
            context = context,
            publicId = creds.publicId,
            deviceIdHex = deviceIdHex,
            envelope = envelopeFrame,
            nonce = nonce,
            ed25519Hex = edHex,
            mldsaBase64 = mlB64
        )
        val sent = result.getOrNull()?.let { response ->
            !requireAllTargets || NotificationReadReceipts.relayAccepted(
                response, envelopeFrame.optJSONArray("wraps")?.length() ?: 0
            )
        } == true
        if (envelopeFrame.optString("type") == "group_envelope") {
            val groupId = envelopeFrame.optString("groupId")
            val error = result.exceptionOrNull() as? com.anongram.app.features.auth.data.remote.HttpApiException
            if (error?.message == "group_slow_mode") {
                updateGroupSendDeadline(creds.publicId, groupId, error.retryAfterSeconds)
            } else if (error?.message == "stale_group_epoch") {
                com.anongram.app.features.chats.group.data.DbGroupRepository.syncFromServer(context)
            } else if ((result.getOrNull()?.optInt("queuedCount") ?: 0) > 0) {
                if (envelopeFrame.optString("shieldLevel") != "pq_v2_group_control") {
                    updateGroupSendDeadline(creds.publicId, groupId)
                } else {
                    val snapshot = com.anongram.app.features.chats.group.data.DbGroupRepository.groupsFlow.value[groupId]
                    if (snapshot != null && snapshot.deliveryDevices != "LEGACY") {
                        GroupKeyReceipts.relayAccepted(groupId, snapshot.epoch, "${creds.publicId}/${creds.deviceId}", envelopeFrame.optString("clientMsgId"))
                    }
                }
            }
        }
        if (sent) {
            _wsHealthyFlow.value = true
        }
        return sent
    }

    private val lastOfflineGroupRefreshMs = java.util.concurrent.atomic.AtomicLong(0L)

    suspend fun backgroundTick(context: Context) {
        val appCtx = context.applicationContext
        if (!com.anongram.app.features.settings.dev.data.DevModeStore.isNetworkEnabled()) return
        clientRef.get()?.forceReconnectIfNeeded()
        if (!isWsReady() && AnonGramEncryptedDb.isUnlocked()) {
            val now = android.os.SystemClock.elapsedRealtime()
            val previous = lastOfflineGroupRefreshMs.get()
            if ((previous == 0L || now - previous >= 30_000) &&
                lastOfflineGroupRefreshMs.compareAndSet(previous, now)) {
                com.anongram.app.features.chats.group.data.DbGroupRepository.syncFromServer(appCtx)
            }
        }
        pullOfflineEnvelopesHttpFallback(appCtx)
        flushPendingOutboxNow(appCtx)
        RelayMediaTransferManager.retryEligiblePendingDownloads(appCtx)
    }

    internal suspend fun pullNotificationInbox(context: Context): Boolean =
        pullOfflineEnvelopesHttpFallback(context)

    private suspend fun signAndPull(
        context: Context, cursor: HttpPullCursor, ackOnly: Boolean = false
    ): AuthRemoteApi.RelayPullPage? {
        val creds = cursor.credentials
        if (loadCredentials(context) != creds ||
            ServerConfigStore.getApiBaseUrl(context) != cursor.endpoint) return null
        val vault = KeystoreVault(context)
        val deviceIdHex = if (creds.isMaster) "" else creds.deviceId.lowercase()
        val nonce = cursor.nextNonce?.takeIf {
            android.os.SystemClock.elapsedRealtime() < cursor.nonceDeadline
        } ?: AuthRemoteApi.fetchChallenge(context, creds.publicId, "relay_pull").getOrNull() ?: return null
        cursor.nextNonce = null
        if (loadCredentials(context) != creds ||
            ServerConfigStore.getApiBaseUrl(context) != cursor.endpoint) return null
        val payload = KeyGenerator.buildAuthSigningMessage(
            action = "relay_pull",
            publicId = creds.publicId,
            nonce = nonce,
            extra = deviceIdHex.ifBlank { "master" }
        )
        val edHex: String
        val mlB64: String
        if (creds.isMaster) {
            val phrase = vault.loadSeedPhrase() ?: return null
            val hybrid = KeyGenerator.signHybridWithSeedPhrase(phrase, payload)
            edHex = hybrid.ed25519Hex
            mlB64 = hybrid.mldsaBase64
        } else {
            val seedHex = vault.loadDeviceSeedHex() ?: return null
            val bytes = runCatching { KeyGenerator.hexToBytes(seedHex) }.getOrNull() ?: return null
            try { edHex = KeyGenerator.bytesToHex(KeyGenerator.signEd25519(bytes, payload)) }
            finally { bytes.fill(0) }
            mlB64 = ""
        }
        val sentAcks = cursor.acks.take(200)
        return AuthRemoteApi.pullRelayEnvelopesHttp(
            context, creds.publicId, deviceIdHex, nonce, edHex, mlB64,
            sinceSeq = 0L, ackSeqs = sentAcks, ackOnly = ackOnly
        ).getOrNull()?.also { response ->
            cursor.nextNonce = response.nextNonce
            cursor.nonceDeadline = android.os.SystemClock.elapsedRealtime() + 90_000
            cursor.acks.removeAll(sentAcks.toSet())
        }
    }

    private suspend fun pullOfflineEnvelopesHttpFallback(context: Context): Boolean = httpPullMutex.withLock {
        if (!com.anongram.app.features.settings.dev.data.DevModeStore.isNetworkEnabled(context)) return@withLock true
        if (!AnonGramEncryptedDb.isUnlocked()) return@withLock false
        val creds = loadCredentials(context) ?: return@withLock false
        val scope = AnonGramEncryptedDb.scopeStateFlow.value
        val endpoint = ServerConfigStore.getApiBaseUrl(context)
        val cursor = httpPullCursor?.takeIf { it.credentials == creds && it.endpoint == endpoint }
            ?: HttpPullCursor(creds, endpoint).also { httpPullCursor = it }

        for (pageIndex in 0 until 25) {
            val page = signAndPull(context, cursor)
            if (page == null) {
                if (!isWsReady()) _channelStateFlow.value = SyncChannelState.OFFLINE
                return@withLock false
            }
            if (loadCredentials(context) != creds || AnonGramEncryptedDb.scopeStateFlow.value != scope) break
            _wsHealthyFlow.value = true
            _channelStateFlow.value = if (isWsReady()) SyncChannelState.AUTHED else SyncChannelState.DEGRADED
            if (page.envelopes.isEmpty()) break

            val acked = mutableListOf<Long>()
            for (envelope in page.envelopes) {
                if (AnonGramEncryptedDb.scopeStateFlow.value != scope) break
                try {
                    if (envelope.optString("groupId").isNotBlank()) {
                        com.anongram.app.features.chats.group.data.DbGroupRepository.init(context)
                    }
                    processEncryptedEnvelopeSequentially(context, envelope)?.takeIf { it > 0L }?.let(acked::add)
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // An unapplied envelope stays queued for the next sync.
                }
            }
            if (acked.isEmpty()) break
            val wsClient = clientRef.get()
            if (wsClient != null && isWsReady()) wsClient.sendAckEnvelopes(acked)
            else cursor.acks.addAll(acked)
            if (!page.hasMore) break
        }
        if (cursor.acks.isNotEmpty()) {
            syncScope.launch {
                kotlinx.coroutines.delay(100)
                httpPullMutex.withLock {
                    if (httpPullCursor === cursor && cursor.acks.isNotEmpty()) {
                        signAndPull(context, cursor, ackOnly = true)
                    }
                }
            }
        }
        true
    }

    fun publishMessageUpsert(chatId: String, message: ChatMessage, forceRetry: Boolean = false) {
        if (chatId.startsWith("otp_") || com.anongram.app.features.devai.DevAiChatEngine.isDevSession(chatId)) return
        val ctx = appContext ?: AnonGramEncryptedDb.getAppContextOrNull() ?: return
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
                flushPendingOutboxNow(ctx)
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
                val cancelScope = loadCredentials(ctx)?.publicId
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
            val creds = loadCredentials(ctx) ?: return@launch
            val accountScope = AnonGramEncryptedDb.normalizeScope(creds.publicId)
            val meta = ChatsDbDao.loadAllChatMeta()[chatId]
            val peerPublicId = resolvePeerPublicId(chatId, meta, creds.publicId)
            val activeGroup = com.anongram.app.features.chats.group.data.DbGroupRepository.groupsFlow.value[chatId]
            val roster = activeGroup?.let(GroupRosterTrust::current)
            if (activeGroup != null && roster?.key(creds.publicId, creds.deviceId) == null) return@launch
            val siblingTargets = if (activeGroup != null) emptyList() else getSiblingTargets(ctx)
            val peerTargets = if (peerPublicId != null) getPeerTargets(ctx, peerPublicId) else emptyList()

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
                put("senderMeta", buildSenderMetaJson(ctx, creds))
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
            val needsOutbox = isOutgoing && (!sanitizedMsg.isEdited || chatId == "0") && (peerPublicId != null || siblingTargets.isNotEmpty() || (chatId == "0" && !hasFreshSiblingSnapshot()))
            val hasMediaAttachments = collectMediaRefs(sanitizedMsg.attachment).isNotEmpty()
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
            mediaUploadInProgress[sanitizedMsg.id] = true
            val allMediaAttached = try {
                attachMediaArraysForAttachment(
                    ctx = ctx,
                    creds = creds,
                    messageId = sanitizedMsg.id,
                    attachment = sanitizedMsg.attachment,
                    expectedAcks = expectedAcks,
                    mediaRelay = mediaRelay,
                    mediaBlobs = mediaBlobs
                )
            } finally {
                mediaUploadInProgress.remove(sanitizedMsg.id)
            }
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

            val clientAuthed = clientRef.get()?.isAuthed?.value == true
            val regPending = com.anongram.app.features.auth.registration.data.PendingRegistrationSyncManager
                .isPending(ctx, creds.publicId)

            if (regPending || !com.anongram.app.features.settings.dev.data.DevModeStore.isNetworkEnabled()) {
                if (needsOutbox) AnonBackgroundSyncScheduler.enqueueImmediate(ctx)
                return@launch
            }

            if (activeGroup != null && isOutgoing) {
                sendGroupJsonBody(ctx, chatId, baseBody, sanitizedMsg.id.takeUnless { sanitizedMsg.isEdited }.orEmpty())
                return@launch
            }

            if (!clientAuthed) {
                if (needsOutbox) {
                    flushPendingOutboxNow(ctx, forceHttp = true)
                    AnonBackgroundSyncScheduler.enqueueImmediate(ctx)
                }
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
                if (trackSib != null) {
                    syncScope.launch {
                        kotlinx.coroutines.delay(650L)
                        val stillPending = PendingOutboxStore.listForAccount(ctx, accountScope)
                            .any { it.chatId == chatId && it.messageId == sanitizedMsg.id }
                        if (stillPending && com.anongram.app.features.settings.dev.data.DevModeStore.isNetworkEnabled()) {
                            clientRef.get()?.notifyNetworkAvailable()
                            flushPendingOutboxNow(ctx, forceHttp = true)
                        }
                    }
                }
            }
            if (chatId == "0" && needsOutbox && siblingTargets.isEmpty()) {
                AnonBackgroundSyncScheduler.enqueueImmediate(ctx)
            }
            if (peerPublicId != null && isOutgoing) {
                if (peerTargets.isNotEmpty()) {
                    sealAndSend(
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
                            clientRef.get()?.notifyNetworkAvailable()
                            flushPendingOutboxNow(ctx, forceHttp = true)
                        }
                    }
                } else {
                    flushPendingOutboxNow(ctx, forceHttp = true)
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
        val ctx = appContext ?: AnonGramEncryptedDb.getAppContextOrNull() ?: return
        if (chatId == "0") {
            flushPendingOutboxNow(ctx)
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
        val ctx = appContext ?: AnonGramEncryptedDb.getAppContextOrNull() ?: return
        if (chatId == "0") {
            flushPendingOutboxNow(ctx)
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
        val ctx = appContext ?: AnonGramEncryptedDb.getAppContextOrNull() ?: return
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
        val ctx = appContext ?: AnonGramEncryptedDb.getAppContextOrNull() ?: return
        val deduped = pinnedIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val savedDevice = if (cleanChatId == "0") loadCredentials(ctx)?.deviceId.orEmpty() else ""
        if (cleanChatId == "0") {
            ChatsDbDao.applySavedPins(updatedAtMs, savedDevice, deduped)
            flushPendingOutboxNow(ctx)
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
        val creds = loadCredentials(ctx) ?: return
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
            if (canSend) sendGroupJsonBody(ctx, chatId, body)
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
            scheduleOutboxHttpFallback(ctx, accountScope, chatId, id)
        }
        flushPendingOutboxNow(ctx)
        AnonBackgroundSyncScheduler.enqueueImmediate(ctx)
    }

    private fun scheduleOutboxHttpFallback(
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
                clientRef.get()?.notifyNetworkAvailable()
                flushPendingOutboxNow(ctx, forceHttp = true)
            }
        }
    }

    private suspend fun sealAndSend(
        recipientPublicId: String,
        aadPrefix: String,
        targets: List<Pair<String, ByteArray>>,
        body: JSONObject,
        trackingId: String? = null
    ) {
        val plain = body.toString().toByteArray(StandardCharsets.UTF_8)
        val frame = buildMultiEnvelopeFrame(
            recipientPublicId = recipientPublicId,
            aadPrefix = aadPrefix,
            targets = targets,
            body = body,
            plainBytes = plain
        ) ?: return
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

    private val _groupSendDeadlines = kotlinx.coroutines.flow.MutableStateFlow<Map<Pair<String, String>, Long>>(emptyMap())
    val groupSendDeadlines: kotlinx.coroutines.flow.StateFlow<Map<Pair<String, String>, Long>> = _groupSendDeadlines

    private fun updateGroupSendDeadline(publicId: String, groupId: String, seconds: Long? = null) {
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

    private val pendingGroupCommands =
        java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.CompletableDeferred<JSONObject>>()

    internal suspend fun sendGroupCommandOverWs(path: String, body: JSONObject): JSONObject? {
        val client = clientRef.get() ?: return null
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

    private fun handleIncomingEnvelope(context: Context, envelope: JSONObject) {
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
            val credentials = loadCredentials(context) ?: return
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
            clientRef.get()?.enqueueJson(JSONObject()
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
            val credentials = loadCredentials(context) ?: return
            val snapshot = com.anongram.app.features.chats.group.data.DbGroupRepository.groupsFlow.value[feedbackGroupId]
            if (msgType == "ack" && snapshot != null && snapshot.deliveryDevices != "LEGACY" &&
                (envelope.optInt("queuedCount") > 0 || envelope.optBoolean("alreadyAccepted"))) {
                GroupKeyReceipts.relayAccepted(feedbackGroupId, snapshot.epoch, "${credentials.publicId}/${credentials.deviceId}", envelope.optString("clientMsgId"))
            }
            if (envelope.optString("error") == "stale_group_epoch") {
                com.anongram.app.features.chats.group.data.DbGroupRepository.syncFromServer(context)
            }
            if (msgType == "ack" && envelope.optInt("queuedCount") > 0 && !envelope.optBoolean("groupControl")) {
                updateGroupSendDeadline(credentials.publicId, feedbackGroupId)
            } else if (envelope.optString("error") == "group_slow_mode") {
                updateGroupSendDeadline(credentials.publicId, feedbackGroupId, envelope.optLong("retryAfterSeconds"))
            }
            return
        }
        if (msgType == "group_updated") {
            if (!AnonGramEncryptedDb.isUnlocked()) return
            val groups = com.anongram.app.features.chats.group.data.DbGroupRepository
            val session = AnonGramEncryptedDb.scopeStateFlow.value
            val myPid = loadCredentials(context)?.publicId?.trim()?.lowercase() ?: return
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
            val myPid = loadCredentials(context)?.publicId?.lowercase().orEmpty()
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
                    publishHybridPrekeyIfNeeded(context)
                    com.anongram.app.features.chats.group.data.DbGroupRepository.syncFromServer(context)
                }
            }
            val policyObj = envelope.optJSONObject("policy")
            if (policyObj != null) {
                val targetId = envelope.optString("deviceId", "").trim().lowercase()
                val creds = loadCredentials(context)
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
                    handlePeerAccountDeleted(context, pid, vk)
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
                    if (metaRes.isFailure && isAccountBurnedError(metaRes.exceptionOrNull())) {
                        handlePeerAccountDeleted(context, pid, vk)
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
            val creds = loadCredentials(context)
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
            val myPid = loadCredentials(context)?.publicId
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
            handlePeerAccountDeleted(context, pid, vk)
            return
        }
        if (msgType == "typing") {
            val from = envelope.optString("from", "").trim().lowercase()
            val vk = envelope.optString("fromMasterVkHex", "").trim().lowercase()
            val groupId = envelope.optString("groupId", "").trim()
            if (from.isNotBlank() &&
                !com.anongram.app.features.chats.user_profile.data.BlockedUsersStore.isBlocked(from, vk)
            ) {
                if (vk.isNotBlank()) {
                    com.anongram.app.features.chats.direct.PeerPresenceStore.registerAlias(from, vk)
                }
                com.anongram.app.features.chats.direct.PeerPresenceStore.markActive(from, masterVkHex = vk)
                val isTyping = envelope.optBoolean("isTyping", true)
                val activity = envelope.optString("activity", "").ifBlank { null }
                val chatKey = if (groupId.isNotBlank()) groupId else from
                typingClearJobs.remove(chatKey)?.cancel()
                if (isTyping) {
                    val label = activity ?: "typing"
                    _typingPeers.value = _typingPeers.value.toMutableMap().apply {
                        put(chatKey, label)
                        if (groupId.isBlank() && vk.isNotBlank()) put(vk, label)
                    }
                    typingClearJobs[chatKey] = syncScope.launch {
                        kotlinx.coroutines.delay(2400L)
                        _typingPeers.value = _typingPeers.value.toMutableMap().apply {
                            remove(chatKey)
                            if (groupId.isBlank() && vk.isNotBlank()) remove(vk)
                        }
                    }
                } else {
                    _typingPeers.value = _typingPeers.value.toMutableMap().apply {
                        remove(chatKey)
                        if (groupId.isBlank() && vk.isNotBlank()) remove(vk)
                    }
                }
                val emitActivity = if (groupId.isNotBlank()) "group_from:$from|${activity.orEmpty()}" else activity
                _peerTypingFlow.tryEmit(Triple(chatKey, isTyping, emitActivity))
            }
            return
        }
        if (msgType == "read_receipt") {
            val from = envelope.optString("from", "").trim().lowercase()
            val vk = envelope.optString("fromMasterVkHex", "").trim().lowercase()
            val groupId = envelope.optString("groupId", "").trim().lowercase()
            val myId = appContext?.let { runCatching { loadCredentials(it)?.publicId?.trim()?.lowercase() }.getOrNull() }.orEmpty()
            if (from.isNotBlank() &&
                from != myId &&
                !com.anongram.app.features.chats.user_profile.data.BlockedUsersStore.isBlocked(from, vk)
            ) {
                if (vk.isNotBlank()) {
                    com.anongram.app.features.chats.direct.PeerPresenceStore.registerAlias(from, vk)
                }
                com.anongram.app.features.chats.direct.PeerPresenceStore.markActive(from, masterVkHex = vk)
                if (groupId.isNotBlank() || com.anongram.app.features.settings.privacy.data.PrivacyPolicyStore.state.value.readReceiptsEnabled) {
                    val lastReadId = envelope.optString("lastReadId", "").trim()
                    val idsArr = envelope.optJSONArray("readIds")
                    val readIds = buildList {
                        if (idsArr != null) {
                            for (i in 0 until idsArr.length()) {
                                val id = idsArr.optString(i, "").trim()
                                if (id.isNotEmpty() && id !in this) add(id)
                            }
                        }
                        if (lastReadId.isNotEmpty() && lastReadId !in this) {
                            add(lastReadId)
                        }
                    }
                    if (readIds.isNotEmpty()) {
                        _peerReadFlow.tryEmit(PeerReadReceiptEvent(from, readIds, lastReadId, groupId))
                        syncScope.launch {
                            if (AnonGramEncryptedDb.isUnlocked()) {
                                ChatsDbDao.markOutgoingMessagesReadByPeer(from, vk, readIds, lastReadId, groupId)
                            }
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
            val myPid = loadCredentials(context)?.publicId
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
            val myPid = loadCredentials(context)?.publicId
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
                    pullOfflineEnvelopesHttpFallback(context)
                }
            }
            return
        }
        incomingEnvelopeChannel.trySend(context.applicationContext to envelope)
    }

    /**
     * Строго последовательная обработка одного зашифрованного конверта (WS или HTTP).
     * Возвращает `serverSeq` ТОЛЬКО после того, как сообщение реально записано в локальную SQLCipher БД.
     * Если БД заблокирована, аккаунт переключён или расшифровка не удалась — возвращает `null` (ACK не уходит).
     */
    private suspend fun processEncryptedEnvelopeSequentially(
        context: Context,
        envelope: JSONObject
    ): Long? = incomingEnvelopeMutex.withLock {
        val creds = loadCredentials(context) ?: return@withLock null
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
                val keys = verifiedDeviceKeys(context,senderId) ?: return@withLock null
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
            if (applySavedSyncCommand(context, body, creds.publicId)) {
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
                applyIncomingMessageUpsert(
                    context = context,
                    body = body,
                    isSelfSync = isSelfSync,
                    peerSenderPublicId = senderId,
                    envelopeGroupId = envelopeGroupId,
                    historicalGroupDelivery = historicalGroupDelivery
                )
            }
            "history_page_v1", "history_complete_v1" -> if (isSelfSync && !creds.isMaster) {
                val signed = verifiedDeviceKeys(context,creds.publicId) ?: return@withLock null
                if (senderDeviceId != "master" && signed.optString(senderDeviceId) != signed.optString("_master"))
                    return@withLock null
                val page = body.optJSONArray("items")
                if (page != null && page.length() in 1..32) {
                    for (index in 0 until page.length()) {
                        val item = page.optJSONObject(index) ?: continue
                        applyIncomingMessageUpsert(context,item,true,creds.publicId)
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
                    flushPendingOutboxNow(context)
                    AnonBackgroundSyncScheduler.enqueueImmediate(context)
                    syncScope.launch {
                        serveHistoryGapToLinkedDevice(context, creds, requesterDevId, sinceEpochMs)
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
                    val targetChatId = resolveAuthorizedChatId(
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
                    val targetChatId = resolveAuthorizedChatId(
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
                val targetChatId = resolveAuthorizedChatId(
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
                        resolveAuthorizedChatId("", false, senderId)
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
                            _peerReadFlow.tryEmit(PeerReadReceiptEvent(senderId, readIds, readIds.last(), groupId))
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
                val targetChatId = resolveAuthorizedChatId(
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
                            if (cachedDraftAllowedSiblingIds.isEmpty()) {
                                refreshSiblings(context, force = false)
                            }
                            senderDevId in cachedDraftAllowedSiblingIds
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
                if (loadCredentials(context) == creds && AnonGramEncryptedDb.activeAccountScope == expectedScope) {
                    sendSiblingEncryptedControl(context, JSONObject()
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

    private suspend fun serveHistoryGapToLinkedDevice(
        context: Context,
        creds: RelayWsSyncClient.Credentials,
        requesterDeviceId: String,
        sinceEpochMs: Long
    ) {
        if (!AnonGramEncryptedDb.isUnlocked()) return
        val targets = getSiblingTargets(context).filter { it.first.equals(requesterDeviceId, ignoreCase = true) }
        if (targets.isEmpty()) return
        // Досылаем актуальные настройки архива и снимок Чёрного списка при catch-up
        com.anongram.app.features.chats.archive.ArchiveSettingsStore.ensureInitialized(context)
        val archCfg = com.anongram.app.features.chats.archive.ArchiveSettingsStore.state.value
        publishArchiveSettingsSync(
            context = context,
            keepChatsArchived = archCfg.keepChatsArchived,
            autoArchiveUnknown = archCfg.autoArchiveUnknown,
            updatedAtMs = archCfg.updatedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
            targetDeviceId = requesterDeviceId
        )
        publishBlacklistSnapshotToDevice(context, requesterDeviceId)
        val asOf = System.currentTimeMillis()
        val allChats = ChatsDbDao.loadAllChatMeta()
        suspend fun send(body: JSONObject): Boolean {
            if (loadCredentials(context) != creds || !AnonGramEncryptedDb.isUnlocked()) return false
            val allowed = getSiblingTargets(context).filter { it.first == requesterDeviceId }
            if (allowed.isEmpty()) return false
            val frame = buildMultiEnvelopeFrame(creds.publicId,"anongram/md-sync/v1",allowed,body,
                context = context, expectedSender = creds.publicId) ?: return false
            val client = clientRef.get()
            if (client != null && isWsReady()) {
                client.enqueueJson(frame)
                kotlinx.coroutines.delay(300)
                return true
            }
            return sendEnvelopeHttpFallback(context,creds,frame)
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
                if (loadCredentials(context) != creds || !AnonGramEncryptedDb.isUnlocked()) return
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

    private fun syncItem(meta: PersistedChatMeta, message: ChatMessage): JSONObject {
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

    private fun resolveAuthorizedChatId(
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

    private fun applyIncomingMessageUpsert(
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
        val isTargetChatOpen = !isSelfSync && isAppForeground && activeOpenChatId?.let {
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
        recentMessageCache.put(dedupKey, true)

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
            if (!posted && isAppForeground) {
                com.anongram.app.features.settings.notifications.sound.MessageSoundPlayer
                    .playMessage(context,chatId,cleanMsg.id,outgoing=false)
            }
        }
        if (!isSelfSync && groupId.isNotBlank() && loadCredentials(context)?.isMaster == true &&
            com.anongram.app.features.chats.group.data.DbGroupRepository.groupsFlow.value[groupId]?.deliveryDevices == "LEGACY") {
            val snapshot = ChatsDbDao.loadAllChatMeta()[chatId]
            if (snapshot != null) syncScope.launch { sendSiblingEncryptedControl(context,syncItem(snapshot,cleanMsg)) }
        }
        ChatsDbDao.notifyChatUpdated(chatId)
        if (isTargetChatOpen) {
            sendPeerReadReceipt(chatId, cleanMsg.id)
        }
    }

    private fun hasFreshSiblingSnapshot(): Boolean = lastSiblingsRefreshMs > 0L && System.currentTimeMillis() - lastSiblingsRefreshMs in 0L..15_000L

    private suspend fun getSiblingTargets(context: Context): List<Pair<String, ByteArray>> {
        val now = System.currentTimeMillis()
        if (cachedSiblings.isEmpty() || now - lastSiblingsRefreshMs > 15_000L) {
            refreshSiblings(context, force = false)
        }
        return if (System.currentTimeMillis() - lastSiblingsRefreshMs in 0L..15_000L) cachedSiblings else emptyList()
    }

    private val passportVersionLock = Any()
    private val passportCache = java.util.concurrent.ConcurrentHashMap<String,Pair<Long,JSONObject>>()

    internal suspend fun verifiedDeviceKeys(context: Context, publicId: String): JSONObject? {
        val now = android.os.SystemClock.elapsedRealtime()
        passportCache[publicId]?.takeIf { now - it.first in 0L..10000L }?.let { return it.second }
        val raw = AuthRemoteApi.fetchPassport(context, publicId).getOrNull()
            ?.optString("blobBase64") ?: return null
        val blob = runCatching { Base64.getDecoder().decode(raw) }.getOrNull() ?: return null
        val signed = com.anongram.app.core.crypto.NativeCryptoBridge.verifiedDevices(publicId, blob)
            ?.let { JSONObject(it) } ?: return null
        val version = signed.getLong("version")
        val versions = context.getSharedPreferences("verified_device_versions", Context.MODE_PRIVATE)
        synchronized(passportVersionLock) {
            val previous = versions.getLong(publicId, 0L)
            if (version < previous) return null
            if (version > previous && !versions.edit().putLong(publicId, version).commit()) return null
        }
        val keys = signed.getJSONObject("keys").put("_master",signed.getString("master")).put("_version", version)
            .put("_passportDigest", KeyGenerator.bytesToHex(java.security.MessageDigest.getInstance("SHA-256").digest(blob)))
        if (passportCache.size > 512) passportCache.clear()
        passportCache[publicId] = now to keys
        com.anongram.app.features.push.wake.LockedPreview.rememberVerifiedDevices(context, publicId, keys)
        return keys
    }

    private suspend fun refreshSiblings(context: Context, force: Boolean) {
        val now = System.currentTimeMillis()
        if (!force && now - lastSiblingsRefreshMs < 5_000L) return
        val creds = loadCredentials(context) ?: return
        val snapshot = DeviceLinkCoordinator.fetchDevicesSnapshot(context).getOrNull() ?: return
        val keys = verifiedDeviceKeys(context, creds.publicId) ?: return
        val siblings = snapshot.devices.mapNotNull { dev ->
            if (!keys.optString(dev.deviceIdHex.lowercase()).equals(dev.ed25519VkHex, true)) return@mapNotNull null
            if (dev.revoked || dev.deviceIdHex.equals(creds.deviceId, ignoreCase = true)) {
                null
            } else {
                val edPub = runCatching { KeyGenerator.hexToBytes(dev.ed25519VkHex) }.getOrNull()
                if (edPub != null && edPub.size == 32) {
                    dev.deviceIdHex.lowercase() to edPub
                } else null
            }
        }
        if (loadCredentials(context)?.publicId != creds.publicId) return
        cachedSiblings = siblings
        cachedDraftAllowedSiblingIds = snapshot.devices
            .filter { !it.revoked && !it.deviceIdHex.equals(creds.deviceId, ignoreCase = true) }
            .filter { dev ->
                val pendingPol = com.anongram.app.features.settings.devices.remote.data.PendingDevicePolicyQueue
                    .getPendingPolicy(context, creds.publicId, dev.deviceIdHex)
                dev.role.equals("master", ignoreCase = true) ||
                    (pendingPol?.canSyncDrafts ?: dev.policy.canSyncDrafts)
            }
            .map { it.deviceIdHex.lowercase() }
            .toSet()
        lastSiblingsRefreshMs = System.currentTimeMillis()
    }

    /**
     * Загружает все `vault://`-вложения сообщения в ретранслятор (с ретраями и трекингом прогресса)
     * или в inline-`mediaBlobs` (<= 6 МБ). Возвращает `true`, если ни одно вложение не потеряно.
     */
    private suspend fun attachMediaArraysForAttachment(
        ctx: Context,
        creds: RelayWsSyncClient.Credentials,
        messageId: String,
        attachment: MessageAttachment?,
        expectedAcks: Int,
        mediaRelay: JSONArray,
        mediaBlobs: JSONArray
    ): Boolean {
        val refs = collectMediaRefs(attachment)
        if (refs.isEmpty()) return true
        val edSeed = loadMyEd25519Seed(ctx)
        var totalInlineBytes = 0
        var allAttached = true
        try {
            val networkAvailable = com.anongram.app.features.settings.dev.data.DevModeStore.isNetworkEnabled(ctx)
            for (ref in refs) {
                val info = MediaVaultManager.getIndexedMetadata(ref.fileId)
                if (info == null) {
                    allAttached = false
                    continue
                }
                val maxAllowedBytes = 1024L * 1024L * 1024L
                if (info.sizeBytes <= 0L || info.sizeBytes > maxAllowedBytes) {
                    allAttached = false
                    continue
                }
                val cat = info.category
                val catFolder = cat.folderName
                val mime = info.mimeType.ifBlank { ref.defaultMime }
                val dur = info.durationMs
                val vaultUri = MediaVaultManager.buildVaultUri(ref.fileId)
                val isVisualFile = cat == MediaVaultCategory.FILES &&
                    (mime.startsWith("image/", ignoreCase = true) || mime.startsWith("video/", ignoreCase = true))
                val isVideoThumb = cat == MediaVaultCategory.VIDEO ||
                    (cat == MediaVaultCategory.FILES && mime.startsWith("video/", ignoreCase = true))
                val thumbB64 = if (cat == MediaVaultCategory.PHOTO || cat == MediaVaultCategory.VIDEO || isVisualFile) {
                    RelayMediaTransferManager.generateMicroThumbB64(
                        context = ctx,
                        plainBytes = null,
                        isVideo = isVideoThumb,
                        vaultUri = vaultUri
                    )
                } else ""

                var uploaded: EphemeralMediaDescriptor? = null
                if (edSeed != null) {
                    val attempts = if (!networkAvailable) 1 else if (info.sizeBytes > MAX_INLINE_MEDIA_BYTES) 2 else 2
                    for (attempt in 1..attempts) {
                        if (com.anongram.app.features.chats.media.MediaUploadTracker.isMessageCancelled(messageId)) {
                            PendingMediaUploadStore.removeAndDeleteStage(ctx, ref.fileId)
                            return false
                        }
                        uploaded = try {
                            RelayMediaTransferManager.uploadEncryptedVaultBlob(
                                context = ctx,
                                publicId = creds.publicId,
                                deviceIdHex = creds.deviceId,
                                ed25519Seed = edSeed,
                                fileId = ref.fileId,
                                plainTotalLen = info.sizeBytes,
                                categoryFolder = catFolder,
                                mimeType = mime,
                                durationMs = dur,
                                expectedAcks = expectedAcks,
                                thumbB64 = thumbB64,
                                cancelTag = messageId,
                                onEncryptProgress = { done, total ->
                                    com.anongram.app.features.chats.media.MediaUploadTracker.updateEncryptProgress(
                                        messageId = messageId,
                                        uri = vaultUri,
                                        processedBytes = done,
                                        totalBytes = total
                                    )
                                },
                                onProgress = { sent, total ->
                                    val frac = if (total > 0L) sent.toFloat() / total.toFloat() else 0f
                                    com.anongram.app.features.chats.media.MediaUploadTracker.updateUploadProgress(
                                        messageId = messageId,
                                        uri = vaultUri,
                                        progress = frac,
                                        processedBytes = sent,
                                        totalBytes = total
                                    )
                                }
                            )
                        } catch (ce: kotlinx.coroutines.CancellationException) {
                            PendingMediaUploadStore.removeAndDeleteStage(ctx, ref.fileId)
                            throw ce
                        } catch (_: Exception) {
                            if (com.anongram.app.features.chats.media.MediaUploadTracker.isMessageCancelled(messageId)) {
                                PendingMediaUploadStore.removeAndDeleteStage(ctx, ref.fileId)
                                return false
                            }
                            null
                        }
                        if (com.anongram.app.features.chats.media.MediaUploadTracker.isMessageCancelled(messageId)) {
                            PendingMediaUploadStore.removeAndDeleteStage(ctx, ref.fileId)
                            return false
                        }
                        if (uploaded != null || !com.anongram.app.features.settings.dev.data.DevModeStore.isNetworkEnabled(ctx)) break
                        if (attempt < attempts) kotlinx.coroutines.delay(600L * attempt)
                    }
                }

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
                } else if (info.sizeBytes <= MAX_INLINE_MEDIA_BYTES &&
                    totalInlineBytes + info.sizeBytes <= MAX_TOTAL_MEDIA_BYTES
                ) {
                    val bytes = MediaVaultManager.decryptToBytes(
                        fileId = ref.fileId,
                        cacheInRam = false,
                        maxBytes = MAX_INLINE_MEDIA_BYTES
                    )
                    if (bytes != null) {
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
                    } else {
                        allAttached = false
                    }
                } else {
                    allAttached = false
                }
            }
        } finally {
            edSeed?.fill(0)
        }
        return allAttached
    }

    /**
     * Повторно прикрепляет E2EE-медиа для отложенного сообщения в `PendingOutboxStore`,
     * у которого при первичной отправке не было сети для выгрузки на ретранслятор.
     */
    suspend fun preparePendingOutboxBodyForSend(context: Context, bodyObj: JSONObject): Boolean {
        if (!bodyObj.optBoolean("_needsMediaUpload", false)) return true
        if (!AnonGramEncryptedDb.isUnlocked()) return false
        val mObj = bodyObj.optJSONObject("msg") ?: return false
        val msgId = mObj.optString("id", "")
        if (msgId.isNotBlank() && mediaUploadInProgress.containsKey(msgId)) return false
        if (com.anongram.app.features.chats.media.MediaUploadTracker.isMessageCancelled(msgId)) return false
        return mediaOutboxPrepareMutex.withLock {
            if (msgId.isNotBlank() && mediaUploadInProgress.containsKey(msgId)) return@withLock false
            if (msgId.isNotBlank()) mediaUploadInProgress[msgId] = true
            try {
                val appCtx = context.applicationContext
                val creds = loadCredentials(appCtx) ?: return@withLock false
                val chatId = bodyObj.optString("chatId", "")
                val decoded = ChatsDbDao.decodeMessage(
                    id = msgId,
                    senderId = mObj.optString("direction", "OUTGOING"),
                    body = mObj.optString("text", ""),
                    replyToId = mObj.optString("replyToId", "").ifEmpty { null },
                    statusOrd = mObj.optInt("statusOrd", 1),
                    payloadRaw = mObj.optString("payloadRaw", "{}"),
                    createdAt = mObj.optLong("epochMs", System.currentTimeMillis()),
                    isEdited = mObj.optBoolean("isEdited", false)
                )
                val meta = ChatsDbDao.loadAllChatMeta()[chatId]
                val peerPid = resolvePeerPublicId(chatId, meta, creds.publicId)
                val sibCount = getSiblingTargets(appCtx).size
                val peerCount = if (peerPid != null) getPeerTargets(appCtx, peerPid).size else 0
                val mediaRelay = JSONArray()
                val mediaBlobs = JSONArray()
                com.anongram.app.features.chats.media.MediaUploadTracker.bindContext(appCtx) { c, active ->
                    if (active) com.anongram.app.features.chats.media.MediaUploadService.startOrSync(c)
                }
                com.anongram.app.features.chats.media.MediaUploadTracker.markMessageUploadingInitial(
                    messageId = msgId,
                    attachment = decoded.attachment,
                    phase = com.anongram.app.features.chats.media.UploadPhase.UPLOADING
                )
                val ok = attachMediaArraysForAttachment(
                    ctx = appCtx,
                    creds = creds,
                    messageId = msgId,
                    attachment = decoded.attachment,
                    expectedAcks = (sibCount + peerCount).coerceAtLeast(1),
                    mediaRelay = mediaRelay,
                    mediaBlobs = mediaBlobs
                )
                if (ok || com.anongram.app.features.chats.media.MediaUploadTracker.isMessageCancelled(msgId)) {
                    PendingMediaUploadStore.removeByMessageIdAndCleanup(appCtx, msgId)
                    com.anongram.app.features.chats.media.MediaUploadTracker.completeMessageUploads(msgId)
                } else {
                    com.anongram.app.features.chats.media.MediaUploadTracker.markMessageWaitingForNetwork(msgId)
                }
                if (!ok) return@withLock false
                if (mediaRelay.length() > 0) bodyObj.put("mediaRelay", mediaRelay) else bodyObj.remove("mediaRelay")
                if (mediaBlobs.length() > 0) bodyObj.put("mediaBlobs", mediaBlobs) else bodyObj.remove("mediaBlobs")
                bodyObj.remove("_needsMediaUpload")
                true
            } finally {
                if (msgId.isNotBlank()) mediaUploadInProgress.remove(msgId)
            }
        }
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

    internal fun loadMyEd25519Seed(context: Context): ByteArray? {
        val vault = KeystoreVault(context)
        val identity = vault.loadIdentity() ?: return null
        if (vault.isMasterDevice()) {
            vault.resolveMasterSigningSeedHex()?.let { hex ->
                runCatching { KeyGenerator.hexToBytes(hex) }.getOrNull()?.takeIf { it.size == 32 }?.let {
                    return it
                }
            }
            val phrase = vault.loadSeedPhrase()
            if (phrase != null) {
                return KeyGenerator.deriveMasterEd25519SigningSeed(
                    seedPhrase = phrase,
                    passphrase = "",
                    expectedMasterVkHex = identity.masterVkHex
                )
            }
        }
        val hex = vault.loadDeviceSeedHex() ?: return null
        return runCatching { KeyGenerator.hexToBytes(hex) }.getOrNull()?.takeIf { it.size == 32 }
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

    // The cache index is SHA-256 of the canonical hybrid master VK (checked in JNI).
    private data class VerifiedPrekey(val bytes: ByteArray, val until: Long)
    private val hybridPrekeyCache = java.util.concurrent.ConcurrentHashMap<String, VerifiedPrekey>()
    private val publishLock = Mutex()

    @Volatile
    private var publishedHybridPkForId: String? = null

    suspend fun publishHybridPrekeyIfNeeded(context: Context) {
        publishLock.withLock { publishCurrentPrekey(context) }
    }

    private suspend fun publishCurrentPrekey(context: Context) {
        if (!com.anongram.app.features.settings.dev.data.DevModeStore.isNetworkEnabled(context)) return
        val vault = KeystoreVault(context)
        val creds = loadCredentials(context) ?: return
        val (pk, expiry) = vault.publicationKey() ?: return
        if (pk.size != 1600) return
        val pkTag = "${creds.publicId}:${creds.deviceId}:${pk.copyOfRange(0, 8).joinToString("") { "%02x".format(it) }}"
        if (publishedHybridPkForId == pkTag) return

        val x25519Hex = pk.copyOfRange(0, 32).joinToString("") { "%02x".format(it) }
        val mlkemB64 = Base64.getEncoder().encodeToString(pk.copyOfRange(32, 1600))
        runCatching {
            val nonce = com.anongram.app.features.auth.data.remote.AuthRemoteApi
                .fetchChallenge(context, creds.publicId, "update_prekeys")
                .getOrThrow()
            if (loadCredentials(context) != creds) return
            if (!creds.isMaster) {
                val seed = loadMyEd25519Seed(context) ?: return
                try {
                    val encoded = Base64.getEncoder().encodeToString(pk)
                    val transcript = "ANONGRAM_LINKED_KEM_V1|${creds.publicId}|${creds.deviceId}|$expiry|$encoded"
                    val challenge = KeyGenerator.buildAuthSigningMessage("update_prekeys",creds.publicId,nonce,transcript)
                    val linked = JSONObject().apply {
                        put("publicId",creds.publicId)
                        put("deviceId",creds.deviceId)
                        put("expiresAt",expiry)
                        put("pk",encoded)
                        put("nonce",nonce)
                        put("proof",KeyGenerator.bytesToHex(KeyGenerator.signEd25519(seed,transcript.toByteArray())))
                        put("auth",KeyGenerator.bytesToHex(KeyGenerator.signEd25519(seed,challenge)))
                    }
                    if (postSignedKey(context,"linked-prekeys",linked)) publishedHybridPkForId = pkTag
                } finally { seed.fill(0) }
                return
            }
            val phrase = vault.loadSeedPhrase() ?: return
            val msg = com.anongram.app.features.auth.data.crypto.KeyGenerator.buildAuthSigningMessage(
                action = "update_prekeys",
                publicId = creds.publicId,
                nonce = nonce,
                extra = "$x25519Hex:$mlkemB64:$expiry"
            )
            val sig = KeyGenerator.signHybridWithSeedPhrase(phrase, msg)
            val signed = KeyGenerator.signHybridWithSeedPhrase(phrase,
                "ANONGRAM_PREKEY_V1|${creds.publicId}|$x25519Hex|$mlkemB64|$expiry".toByteArray())
            if (signed.mldsaBase64.isBlank() || sig.mldsaBase64.isBlank()) return
            val body = JSONObject().apply {
                put("publicId", creds.publicId)
                put("x25519Hex", x25519Hex)
                put("mlkemBase64", mlkemB64)
                put("expiresAt", expiry)
                put("prekeySignature", JSONObject().apply {
                    put("ed25519Hex", signed.ed25519Hex)
                    put("mldsaBase64", signed.mldsaBase64)
                })
                put("nonce", nonce)
                put("signature", JSONObject().apply {
                    put("ed25519Hex", sig.ed25519Hex)
                    put("mldsaBase64", sig.mldsaBase64)
                })
            }
            if (postSignedKey(context,"prekeys",body)) publishedHybridPkForId = pkTag
        }
    }

    private fun postSignedKey(context: Context,path: String,body: JSONObject): Boolean {
        val baseUrl = ServerConfigStore.getApiBaseUrl(context).trimEnd('/')
        val conn = java.net.URL("$baseUrl/api/v1/$path").openConnection() as javax.net.ssl.HttpsURLConnection
        return try {
            conn.instanceFollowRedirects = false
            conn.requestMethod = "POST"
            conn.connectTimeout = 6000
            conn.readTimeout = 8000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type","application/json")
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            conn.responseCode in 200..299
        } finally { conn.disconnect() }
    }

    private fun fetchHybridPrekeyBytes(context: Context, publicId: String, device: String? = null, vk: ByteArray? = null): ByteArray? {
        val clean = publicId.trim().lowercase().removePrefix("dm_").removePrefix("p2p_")
        if (!clean.matches(Regex("[0-9a-f]{64}"))) return null
        val now = System.currentTimeMillis() / 1000L
        val cacheId = if (device == null) clean else "$clean/$device/${KeyGenerator.bytesToHex(vk ?: return null)}"
        hybridPrekeyCache[cacheId]?.takeIf { now < it.until }?.let { return it.bytes }
        return runCatching {
            val baseUrl = ServerConfigStore.getApiBaseUrl(context).trimEnd('/')
            val path = if (device == null) "prekeys/$clean" else "linked-prekeys/$clean/$device"
            val conn = java.net.URL("$baseUrl/api/v1/$path").openConnection() as javax.net.ssl.HttpsURLConnection
            val raw = try {
                conn.instanceFollowRedirects = false
                conn.connectTimeout = 5000
                conn.readTimeout = 5000
                if (conn.responseCode != 200) return null
                conn.inputStream.use { input ->
                    val buf = ByteArray(16385)
                    var size = 0
                    while (size < buf.size) {
                        val n = input.read(buf, size, buf.size - size)
                        if (n < 0) break
                        size += n
                    }
                    if (size == buf.size) return null
                    buf.copyOf(size)
                }
            } finally { conn.disconnect() }
            if (device != null) {
                val data = JSONObject(String(raw, Charsets.UTF_8))
                val until = data.getLong("expiresAt")
                if (until <= now || until > now + 604800L) return null
                val pk = data.getString("pk")
                val signed = "ANONGRAM_LINKED_KEM_V1|$clean|$device|$until|$pk"
                if (!KeyGenerator.verifyEd25519Signature(vk ?: return null,signed.toByteArray(),
                        KeyGenerator.hexToBytes(data.getString("proof")))) return null
                val bytes = Base64.getDecoder().decode(pk).takeIf { it.size == 1600 } ?: return null
                if (hybridPrekeyCache.size >= 1024) hybridPrekeyCache.clear()
                hybridPrekeyCache[cacheId] = VerifiedPrekey(bytes,minOf(until,now+300))
                return bytes
            }
            val result = com.anongram.app.core.crypto.NativeCryptoBridge.verifiedPrekey(clean, raw)
                ?.takeIf { it.size == 1608 } ?: return null
            val expiry = java.nio.ByteBuffer.wrap(result).long
            val pk = result.copyOfRange(8, result.size)
            if (hybridPrekeyCache.size >= 1024) hybridPrekeyCache.clear()
            hybridPrekeyCache[clean] = VerifiedPrekey(pk, minOf(expiry, now + 300))
            pk
        }.getOrNull()
    }

    private fun buildSenderMetaJson(ctx: Context, creds: RelayWsSyncClient.Credentials): JSONObject {
        val senderProfile = ProfileMetaStore.profileFlow.value
        val senderIdentity = runCatching { KeystoreVault(ctx).loadIdentity() }.getOrNull()
        val senderName = senderProfile?.displayName?.takeIf { it.isNotBlank() && !it.equals("null", true) }
            ?: senderIdentity?.nickname?.takeIf { it.isNotBlank() && !it.equals("null", true) }
            ?: senderIdentity?.handle?.removePrefix("@")?.takeIf { it.isNotBlank() }
            ?: "Anon ${creds.publicId.take(6).uppercase()}"
        val senderHandle = senderIdentity?.handle?.takeIf { it.isNotBlank() && !it.equals("null", true) }
            ?: senderProfile?.username?.takeIf { it.isNotBlank() && !it.equals("null", true) }
        val hideMyAvatar = com.anongram.app.features.settings.privacy.data.PrivacyPolicyStore.shouldStripFromServerPassport(
            com.anongram.app.features.settings.privacy.data.PrivacyRuleKey.PROFILE_PHOTOS
        )
        val senderAvatarSpec = if (!hideMyAvatar) {
            ProfileAvatarStore.encodeContactAvatarSpec(ProfileAvatarStore.avatar.value, ctx)?.takeIf { it.isNotBlank() }
        } else {
            null
        }
        return JSONObject().apply {
            put("publicId", creds.publicId)
            put("name", senderName)
            if (!senderHandle.isNullOrBlank()) put("handle", senderHandle)
            if (!senderAvatarSpec.isNullOrBlank()) put("avatarSpec", senderAvatarSpec)
        }
    }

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
        val creds = loadCredentials(appCtx) ?: return
        val senderMeta = buildSenderMetaJson(appCtx, creds)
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
                        val prekey = if (record.getBoolean("master")) fetchHybridPrekeyBytes(context, member)
                        else fetchHybridPrekeyBytes(context, member, device, KeyGenerator.hexToBytes(key))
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

    private fun sendGroupJsonBody(
        context: Context,
        groupId: String,
        body: JSONObject,
        clientMsgIdHint: String = "",
        groupOverride: com.anongram.app.features.chats.group.domain.GroupDetailsUi? = null
    ) {
        val appCtx = context.applicationContext
        val creds = loadCredentials(appCtx) ?: return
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
                    if (latest == null || GroupRosterTrust.current(latest)?.digest != roster.digest || loadCredentials(appCtx) != creds) return false
                    val client = clientRef.get()
                    if (client != null && isWsReady()) {
                        client.enqueueJson(frame)
                        return true
                    }
                    return sendEnvelopeHttpFallback(appCtx, creds, frame)
                }
                fun frame(level: String, ciphertext: String, id: String, wraps: JSONArray? = null): JSONObject? {
                    val seed = loadMyEd25519Seed(appCtx) ?: return null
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
                            if (!GroupKeyReceipts.remember(groupId, roster.epoch, chainId, sha256Tag(sealed.ciphertextB64), envelope) ||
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
