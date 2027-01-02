package com.anongram.app.features.transfer

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.LruCache
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.core.db.schema.chats.ChatsDbDao
import com.anongram.app.core.db.schema.chats.PersistedChatMeta
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import com.anongram.app.features.auth.data.remote.ServerConfigStore
import com.anongram.app.features.auth.data.transfer.DeviceLinkCoordinator
import com.anongram.app.features.auth.data.wipe.AccountWipeManager
import com.anongram.app.features.chats.group.data.DbGroupRepository
import com.anongram.app.features.chats.messages.domain.ChatMessage
import com.anongram.app.features.transfer.sync.DeviceDirectory
import com.anongram.app.features.transfer.sync.GroupMessageSender
import com.anongram.app.features.transfer.sync.GroupSendDeadlines
import com.anongram.app.features.transfer.sync.HistorySync
import com.anongram.app.features.transfer.sync.IncomingEnvelopes
import com.anongram.app.features.transfer.sync.IncomingMessages
import com.anongram.app.features.transfer.sync.LinkedDeviceSync
import com.anongram.app.features.transfer.sync.OutgoingMedia
import com.anongram.app.features.transfer.sync.OutgoingMessages
import com.anongram.app.features.transfer.sync.PeerSignals
import com.anongram.app.features.transfer.sync.ProfileSync
import com.anongram.app.features.transfer.sync.RelayFrames
import com.anongram.app.features.transfer.sync.RelayInbox
import com.anongram.app.features.transfer.sync.RelayOutbox
import com.anongram.app.features.transfer.sync.SocketEvents
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Координатор реальновременной E2EE-синхронизации чатов, медиафайлов (`vault://`)
 * и мгновенного отзыва сеанса (`device_revoked`) между устройствами одного аккаунта по `/ws`.
 */
object MultiDeviceChatSyncManager {

    private val syncScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val clientRef = AtomicReference<RelayWsSyncClient?>(null)
    private val recentMessageCache = LruCache<String, Boolean>(512)
    private var periodicProfilePullJob: kotlinx.coroutines.Job? = null
    private var periodicHttpPullJob: kotlinx.coroutines.Job? = null
    private var wsAuthedObserverJob: kotlinx.coroutines.Job? = null
    private val directory = DeviceDirectory(syncScope)
    private val groupDeadlines = GroupSendDeadlines()
    private val profileSync = ProfileSync(syncScope, clientRef::get, ::isUiForeground)
    private val peerSignals = PeerSignals(syncScope, directory, clientRef::get) { appContext }
    private val relayFrames = RelayFrames(directory, clientRef::get, { appContext }, groupDeadlines) {
        _wsHealthyFlow.value = true
    }
    private val linkedDeviceSync = LinkedDeviceSync(
        syncScope = syncScope,
        currentClient = clientRef::get,
        currentContext = { appContext },
        loadCredentials = directory::loadCredentials,
        verifiedDeviceKeys = directory::verifiedDeviceKeys,
        sealDeviceFrame = { context, peer, plain, aad, targets ->
            relayFrames.sealDeviceFrame(context, peer, plain, aad, targets)
        },
        sendEnvelopeHttpFallback = { context, credentials, frame ->
            relayFrames.sendEnvelopeHttpFallback(context, credentials, frame)
        }
    )
    private val incomingMessages = IncomingMessages(
        syncScope = syncScope,
        loadCredentials = directory::loadCredentials,
        isForeground = ::isUiForeground,
        activeChatId = { activeOpenChatId },
        rememberReceivedMessage = { key -> recentMessageCache.put(key, true) },
        mirrorGroupMessage = { context, snapshot, message -> mirrorGroupMessage(context, snapshot, message) },
        sendPeerReadReceipt = { chatId, messageId -> peerSignals.sendPeerReadReceipt(chatId, messageId) },
        sha256Tag = relayFrames::sha256Tag
    )
    private val outgoingMedia = OutgoingMedia(
        loadCredentials = directory::loadCredentials,
        loadMyEd25519Seed = directory::loadMyEd25519Seed,
        expectedAcknowledgements = ::expectedAcknowledgements
    )
    private val historySync = HistorySync(
        directory, relayFrames, linkedDeviceSync, outgoingMedia, incomingMessages, clientRef::get
    )
    private val outbox = RelayOutbox(
        syncScope = syncScope,
        currentClient = clientRef::get,
        loadCredentials = directory::loadCredentials,
        linkedDevices = linkedDeviceSync,
        media = outgoingMedia,
        getPeerTargets = directory::getPeerTargets,
        buildFrame = { recipient, aadPrefix, targets, body, context, expectedSender ->
            relayFrames.buildMultiEnvelopeFrame(
                recipient, aadPrefix, targets, body,
                context = context ?: appContext, expectedSender = expectedSender
            )
        },
        sendOverWebSocket = relayFrames::sealAndSend,
        sendOverHttp = relayFrames::sendEnvelopeHttpFallback,
        syncSavedMessages = historySync::syncSavedMessages
    )
    private val groupSender = GroupMessageSender(syncScope, directory, relayFrames, clientRef::get)
    private val outgoingMessages = OutgoingMessages(
        syncScope, directory, relayFrames, linkedDeviceSync, outgoingMedia, groupSender, outbox,
        recentMessageCache, clientRef::get, { appContext }
    )
    private val incomingEnvelopes = IncomingEnvelopes(
        syncScope, directory, historySync, linkedDeviceSync, incomingMessages, peerSignals, outbox, clientRef::get
    )
    private val relayInbox = RelayInbox(
        backgroundScope = syncScope,
        loadCredentials = directory::loadCredentials,
        applyEnvelope = { context, envelope ->
            if (envelope.optString("groupId").isNotBlank()) {
                DbGroupRepository.init(context)
            }
            incomingEnvelopes.processEncryptedEnvelopeSequentially(context, envelope)
        },
        acknowledgeOverWebSocket = { sequences ->
            val client = clientRef.get()
            if (client != null && isWsReady()) {
                client.sendAckEnvelopes(sequences)
                true
            } else {
                false
            }
        },
        onPullResult = { success ->
            val socketReady = isWsReady()
            if (success) {
                _wsHealthyFlow.value = true
                _channelStateFlow.value = if (socketReady) SyncChannelState.AUTHED else SyncChannelState.DEGRADED
            } else if (!socketReady) {
                _channelStateFlow.value = SyncChannelState.OFFLINE
            }
        }
    )
    private val socketEvents = SocketEvents(
        syncScope, directory, profileSync, peerSignals, groupDeadlines, incomingEnvelopes, relayInbox, clientRef::get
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
    private fun mirrorGroupMessage(context: Context, snapshot: PersistedChatMeta, message: ChatMessage) {
        syncScope.launch {
            linkedDeviceSync.sendSiblingEncryptedControl(context, historySync.syncItem(snapshot, message))
        }
    }

    private suspend fun expectedAcknowledgements(
        context: Context, chatId: String, credentials: RelayWsSyncClient.Credentials
    ): Int {
        val meta = ChatsDbDao.loadAllChatMeta()[chatId]
        val peer = outgoingMessages.resolvePeerPublicId(chatId, meta, credentials.publicId)
        val siblings = linkedDeviceSync.getSiblingTargets(context).size
        val peers = if (peer != null) directory.getPeerTargets(context, peer).size else 0
        return (siblings + peers).coerceAtLeast(1)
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
            credentialsProvider = { directory.loadCredentials(appCtx) },
            challengeSigner = { creds, nonce -> directory.signWsChallenge(appCtx, creds, nonce) },
            onEnvelope = { envelope -> socketEvents.handleIncomingEnvelope(appCtx, envelope) },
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
                    directory.loadCredentials(appCtx)?.let {
                        // Запрашиваем все неподтверждённые конверты с 0, чтобы ни один пропущенный serverSeq не потерялся.
                        clientRef.get()?.sendSyncSince(0L)
                        if (!it.isMaster && AnonGramEncryptedDb.isUnlocked()) {
                            val me = it
                            val device = DeviceLinkCoordinator.fetchDevicesSnapshot(appCtx).getOrNull()
                                ?.devices?.firstOrNull { d -> d.deviceIdHex.equals(me.deviceId,true) && !d.revoked }
                            if (device != null && device.addedAtSec > 0 && directory.loadCredentials(appCtx) == me) {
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
                    profileSync.pullOwnProfileFromServer(appCtx)
                    publishPeerAclForKnownPeers(appCtx)
                    profileSync.queryKnownPeersPresence(appCtx)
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
                outbox.handleEnvelopeAckResult(appCtx, trackingId, ok, err)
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
                    val curScope = AnonGramEncryptedDb.normalizeScope(directory.loadCredentials(appCtx)?.publicId)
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
                linkedDeviceSync.refreshSiblings(appCtx, force = true)
                profileSync.pullOwnProfileFromServer(appCtx)
                profileSync.syncPeerProfilesFromServer(appCtx)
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
                        profileSync.pullOwnProfileFromServer(appCtx)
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
                            relayInbox.pull(appCtx)
                        } else if (tick % 4 == 0) {
                            client.forceReconnectIfNeeded()
                            relayInbox.pull(appCtx)
                        }
                        if (tick % 4 == 0) flushPendingOutboxNow(appCtx)
                    }
                }
            }
        }
    }

    val peerTypingFlow: kotlinx.coroutines.flow.SharedFlow<Triple<String, Boolean, String?>>
        get() = peerSignals.peerTypingFlow

    val typingPeers: kotlinx.coroutines.flow.StateFlow<Map<String, String>>
        get() = peerSignals.typingPeers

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

    val peerReadFlow: kotlinx.coroutines.flow.SharedFlow<PeerReadReceiptEvent>
        get() = peerSignals.peerReadFlow

    fun sendPeerTyping(targetPublicId: String, isTyping: Boolean, activity: String = "") =
        peerSignals.sendPeerTyping(targetPublicId, isTyping, activity)

    internal fun queueNotificationReadReceipts(
        context: Context,
        chat: PersistedChatMeta,
        messages: List<ChatMessage>
    ): Boolean {
        val creds = directory.loadCredentials(context) ?: return false
        return NotificationReadReceipts.enqueue(
            context, creds.publicId, chat, outgoingMessages.resolvePeerPublicId(chat.chatId, chat, creds.publicId), messages
        )
    }

    fun sendPeerReadReceipt(
        targetPublicId: String,
        lastReadId: String,
        readIds: List<String> = emptyList()
    ) =
        peerSignals.sendPeerReadReceipt(targetPublicId, lastReadId, readIds)

    /**
     * Гарантированный foreground catch-up: работает даже при отключённом фоне / FGS.
     * Сразу вытягивает все накопленные конверты по HTTPS и досылает исходящую очередь.
     */
    fun triggerForegroundCatchUp(context: Context) {
        val appCtx = context.applicationContext
        if (!com.anongram.app.features.settings.dev.data.DevModeStore.isNetworkEnabled()) return
        com.anongram.app.features.chats.group.data.DbGroupRepository.syncFromServer(appCtx)
        syncScope.launch {
            relayInbox.pull(appCtx)
            flushPendingOutboxNow(appCtx, forceHttp = !isWsReady())
        }
    }

    fun sendDeviceDelegationUpdate(
        context: Context,
        targetDeviceIdHex: String,
        delegationCertJson: String?
    ) =
        linkedDeviceSync.sendDeviceDelegationUpdate(context, targetDeviceIdHex, delegationCertJson)

    fun publishContactUpsert(
        context: Context,
        contact: com.anongram.app.features.contacts.common.Contact
    ) =
        linkedDeviceSync.publishContactUpsert(context, contact)

    fun publishContactDelete(
        context: Context,
        ids: Set<String>
    ) =
        linkedDeviceSync.publishContactDelete(context, ids)

    fun updateCachedSiblingDraftSync(deviceIdHex: String, allowed: Boolean) =
        linkedDeviceSync.updateCachedSiblingDraftSync(deviceIdHex, allowed)

    fun pushExistingDraftsToDevice(context: Context, targetDeviceIdHex: String) =
        linkedDeviceSync.pushExistingDraftsToDevice(context, targetDeviceIdHex)

    fun publishChatArchiveSync(
        chatIds: Collection<String>,
        isArchived: Boolean,
        updatedAtMs: Long = System.currentTimeMillis()
    ) =
        linkedDeviceSync.publishChatArchiveSync(chatIds, isArchived, updatedAtMs)

    fun publishArchiveSettingsSync(
        context: Context,
        keepChatsArchived: Boolean,
        autoArchiveUnknown: Boolean,
        updatedAtMs: Long = System.currentTimeMillis(),
        targetDeviceId: String? = null
    ) =
        linkedDeviceSync.publishArchiveSettingsSync(context, keepChatsArchived, autoArchiveUnknown, updatedAtMs, targetDeviceId)

    fun publishBlacklistSync(
        context: Context,
        peerId: String,
        blocked: Boolean,
        updatedAtMs: Long = System.currentTimeMillis()
    ) =
        linkedDeviceSync.publishBlacklistSync(context, peerId, blocked, updatedAtMs)

    suspend fun publishBlacklistSnapshotToDevice(
        context: Context,
        targetDeviceId: String
    ) =
        linkedDeviceSync.publishBlacklistSnapshotToDevice(context, targetDeviceId)

    fun publishChatReadSync(
        chatIds: Collection<String>,
        readUpToMs: Long = System.currentTimeMillis()
    ) =
        linkedDeviceSync.publishChatReadSync(chatIds, readUpToMs)

    fun scheduleDraftSync(
        draft: com.anongram.app.features.drafts.ChatDraft,
        immediate: Boolean = false
    ) =
        linkedDeviceSync.scheduleDraftSync(draft, immediate)

    fun requestHistoryCatchUpFromMaster(context: Context, sinceEpochMs: Long = 0L) =
        linkedDeviceSync.requestHistoryCatchUpFromMaster(context, sinceEpochMs)

    fun publishChatActionForPeer(context: Context, chatId: String, kind: String) =
        outgoingMessages.publishChatActionForPeer(context, chatId, kind)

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
                relayInbox.pull(context.applicationContext)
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

    fun publishHandleUpdate(context: Context, rawHandle: String) =
        profileSync.publishHandleUpdate(context, rawHandle)

    fun publishFullProfileSync(context: Context) =
        profileSync.publishFullProfileSync(context)

    fun publishPeerAclForPeer(context: Context, rawPeerId: String) =
        profileSync.publishPeerAclForPeer(context, rawPeerId)

    fun publishPeerAclForKnownPeers(context: Context) =
        profileSync.publishPeerAclForKnownPeers(context)

    suspend fun refreshSinglePeerProfileFromServer(context: Context, rawPeerId: String) =
        profileSync.refreshSinglePeerProfileFromServer(context, rawPeerId)

    fun queryPeerPresence(peerIds: Collection<String>) =
        profileSync.queryPeerPresence(peerIds)

    fun publishPrivacySync(context: Context) =
        profileSync.publishPrivacySync(context)

    fun publishOwnAvatarUpdate(context: Context, onlyIfChanged: Boolean = false) =
        profileSync.publishOwnAvatarUpdate(context, onlyIfChanged)

    fun publishOwnAppearanceUpdate(context: Context, onlyIfChanged: Boolean = false) =
        profileSync.publishOwnAppearanceUpdate(context, onlyIfChanged)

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
        linkedDeviceSync.reset()
        PendingMediaDownloadStore.resetMemory()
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
            linkedDeviceSync.refreshSiblings(appCtx, force = true)
            profileSync.pullOwnProfileFromServer(appCtx)
            relayInbox.pull(appCtx)
            outbox.flushPendingOutboxForActiveAccount(appCtx)
            syncSavedMessages(appCtx)
            RelayMediaTransferManager.retryEligiblePendingDownloads(appCtx)
        }
    }

    internal fun retryGroupInbox(context: Context) {
        syncScope.launch { relayInbox.pull(context.applicationContext) }
    }

    fun flushPendingOutboxNow(context: Context, forceHttp: Boolean = false) =
        outbox.flushPendingOutboxNow(context, forceHttp)

    internal suspend fun flushNotificationReadReceiptsFromWorker(context: Context) {
        outbox.flushPendingOutboxForActiveAccount(context, onlyReadReceipts = true)
    }

    internal suspend fun syncSavedMessages(context: Context): Boolean =
        historySync.syncSavedMessages(context)

    internal suspend fun buildMultiEnvelopeFrame(
        recipientPublicId: String,
        aadPrefix: String,
        targets: List<Pair<String, ByteArray>>,
        body: JSONObject,
        plainBytes: ByteArray? = null,
        context: Context? = appContext,
        expectedSender: String? = null
    ): JSONObject? =
        relayFrames.buildMultiEnvelopeFrame(recipientPublicId, aadPrefix, targets, body, plainBytes, context, expectedSender)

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
        relayInbox.pull(appCtx)
        flushPendingOutboxNow(appCtx)
        RelayMediaTransferManager.retryEligiblePendingDownloads(appCtx)
    }

    internal suspend fun pullNotificationInbox(context: Context): Boolean =
        relayInbox.pull(context)

    fun publishMessageUpsert(chatId: String, message: ChatMessage, forceRetry: Boolean = false) =
        outgoingMessages.publishMessageUpsert(chatId, message, forceRetry)

    fun publishMessageDelete(chatId: String, messageId: String, forEveryone: Boolean = false) =
        outgoingMessages.publishMessageDelete(chatId, messageId, forEveryone)

    fun publishChatClear(
        chatId: String,
        beforeEpochMs: Long = System.currentTimeMillis(),
        forEveryone: Boolean = false
    ) =
        outgoingMessages.publishChatClear(chatId, beforeEpochMs, forEveryone)

    fun publishChatDelete(
        chatId: String,
        beforeEpochMs: Long = System.currentTimeMillis(),
        forEveryone: Boolean = false
    ) =
        outgoingMessages.publishChatDelete(chatId, beforeEpochMs, forEveryone)

    fun publishChatPinSync(
        chatId: String,
        pinnedIds: List<String>,
        forPeer: Boolean = true,
        updatedAtMs: Long = System.currentTimeMillis()
    ) =
        outgoingMessages.publishChatPinSync(chatId, pinnedIds, forPeer, updatedAtMs)

    val groupSendDeadlines: kotlinx.coroutines.flow.StateFlow<Map<Pair<String, String>, Long>> =
        groupDeadlines.groupSendDeadlines

    internal suspend fun sendGroupCommandOverWs(path: String, body: JSONObject): JSONObject? =
        socketEvents.sendGroupCommandOverWs(path, body)

    internal suspend fun verifiedDeviceKeys(context: Context, publicId: String): JSONObject? =
        directory.verifiedDeviceKeys(context, publicId)

    suspend fun preparePendingOutboxBodyForSend(context: Context, bodyObj: JSONObject): Boolean =
        outgoingMedia.preparePendingOutboxBodyForSend(context, bodyObj)

    internal fun loadMyEd25519Seed(context: Context): ByteArray? =
        directory.loadMyEd25519Seed(context)

    suspend fun publishHybridPrekeyIfNeeded(context: Context) =
        directory.publishHybridPrekeyIfNeeded(context)

    fun sendGroupServiceEvent(
        context: Context,
        groupId: String,
        serviceAction: String,
        targetName: String = "",
        photoSpec: String = "",
        actorNameOverride: String = "",
        groupOverride: com.anongram.app.features.chats.group.domain.GroupDetailsUi? = null,
        skipLocalInsert: Boolean = false
    ) =
        groupSender.sendGroupServiceEvent(context, groupId, serviceAction, targetName, photoSpec, actorNameOverride, groupOverride, skipLocalInsert)
}
