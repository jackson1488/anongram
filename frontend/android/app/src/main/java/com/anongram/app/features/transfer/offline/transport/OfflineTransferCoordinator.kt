package com.anongram.app.features.transfer.offline.transport

import android.content.Context
import android.os.Build
import android.util.Log
import com.anongram.app.core.db.schema.chats.ChatsDbDao
import com.anongram.app.core.i18n.AppLanguage
import com.anongram.app.core.i18n.LanguageSettingsStore
import com.anongram.app.core.ui.AnonToastController
import com.anongram.app.features.auth.data.MultiAccountStore
import com.anongram.app.features.auth.data.crypto.KeyGenerator
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import com.anongram.app.features.auth.data.crypto.NativeAuthBridgeAdapter
import com.anongram.app.features.auth.data.remote.AuthRemoteApi
import com.anongram.app.features.auth.data.transfer.DeviceLinkCoordinator
import com.anongram.app.features.auth.data.transfer.TransferCipher
import com.anongram.app.features.auth.domain.model.UserIdentity
import com.anongram.app.features.auth.domain.repository.LinkedDeviceBundle
import com.anongram.app.features.chats.media.data.MediaVaultManager
import com.anongram.app.features.profile.avatar.ProfileAvatarStore
import com.anongram.app.features.profile.data.ProfileMetaStore
import com.anongram.app.features.transfer.StreamedTransferManager
import com.anongram.app.features.transfer.TransferArchiveSerializer
import com.anongram.app.features.transfer.offline.crypto.OfflineCertSigner
import com.anongram.app.features.transfer.offline.data.OfflineIssuedDevicesStore
import com.anongram.app.features.transfer.offline.domain.DelegationCert
import com.anongram.app.features.transfer.offline.domain.OfflineChannelKind
import com.anongram.app.features.transfer.offline.domain.OfflineDeviceCert
import com.anongram.app.features.transfer.offline.domain.OfflineLinkUri
import com.anongram.app.features.transfer.offline.domain.OfflineTransferProgress
import com.anongram.app.features.transfer.offline.domain.OfflineTransferStage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import kotlin.math.ceil

/**
 * Оркестратор оффлайн-входа и прямой передачи аккаунта/чатов/медиа (SHAREit-стиль):
 * - Автовыбор канала: Wi-Fi Direct (`LocalOnlyHotspot`) → Локальный Wi-Fi LAN → Bluetooth RFCOMM;
 * - Потоковая перешифровка: Master/B шифрует одноразовым ключом туннеля (`X25519 + ML-KEM` + `AES-256-GCM`),
 *   устройство B расшифровывает в RAM и сразу перешифровывает СВОИМ локальным ключом Keystore B в SQLCipher БД и MediaVault;
 * - Автоматическая активация `OfflineDeviceCert` на сервере при выходе в интернет и авто-досылка `PendingRevocations`.
 */
object OfflineTransferCoordinator {

    private const val TAG = "AnonGramOfflineP2p"
    private const val CHAT_BATCH_SIZE = 35
    private const val MEDIA_PART_BYTES = 256 * 1024 // 256 KB E2EE чанк для потоковой перешифровки

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _receiverProgress = MutableStateFlow(OfflineTransferProgress())
    val receiverProgress: StateFlow<OfflineTransferProgress> = _receiverProgress.asStateFlow()

    private val _senderProgress = MutableStateFlow(OfflineTransferProgress())
    val senderProgress: StateFlow<OfflineTransferProgress> = _senderProgress.asStateFlow()

    private var activeHotspot: LocalHotspotP2pTransport? = null
    private var activeBt: BluetoothRfcommTransport? = null
    private var receiverJob: Job? = null

    private var activeHostHotspot: LocalHotspotP2pTransport? = null
    private var activeHostBt: BluetoothRfcommTransport? = null
    private var hostJob: Job? = null

    /**
     * `true` в коротком окне между `onLoginWithBundle` и сохранением `OfflineDeviceCert` + `applyBootstrapImmediate`,
     * чтобы `MultiDeviceChatSyncManager` не подключался к WS до сохранения сертификата оффлайн-устройства.
     */
    @Volatile
    var isImportingOfflineBootstrap: Boolean = false
        private set

    fun isReceiverTransferActive(): Boolean {
        val st = _receiverProgress.value.stage
        return st == OfflineTransferStage.CONNECTING ||
            st == OfflineTransferStage.TRANSFERRING ||
            st == OfflineTransferStage.IMPORTING
    }

    fun isMasterHostTransferActive(): Boolean {
        val st = _senderProgress.value.stage
        return st == OfflineTransferStage.CONNECTING ||
            st == OfflineTransferStage.TRANSFERRING ||
            st == OfflineTransferStage.IMPORTING
    }

    fun resetSenderProgress() {
        _senderProgress.value = OfflineTransferProgress()
    }

    fun stopMasterHost(force: Boolean = false) {
        if (!force && isMasterHostTransferActive()) {
            Log.i(TAG, "stopMasterHost(force=false) skipped: active transfer in progress")
            return
        }
        hostJob?.cancel()
        hostJob = null
        activeHostHotspot?.close()
        activeHostHotspot = null
        activeHostBt?.close()
        activeHostBt = null
        _senderProgress.value = OfflineTransferProgress()
    }

    fun stopReceiver(force: Boolean = false) {
        if (!force && isReceiverTransferActive()) {
            Log.i(TAG, "stopReceiver(force=false) skipped: active transfer continues in background scope")
            return
        }
        receiverJob?.cancel()
        receiverJob = null
        activeHotspot?.close()
        activeHotspot = null
        activeBt?.close()
        activeBt = null
        _receiverProgress.value = OfflineTransferProgress()
    }

    /**
     * Запускает сторону получателя в app-level [scope], который НЕ отменяется при размонтировании
     * [OfflineQrLoginScreen] сразу после `onLoginWithBundle` (`_authState = Authenticated`)!
     */
    fun startReceiverAsync(
        context: Context,
        onUriReady: (OfflineLinkUri, OfflineChannelKind) -> Unit,
        onLoginWithBundle: suspend (LinkedDeviceBundle) -> Result<UserIdentity>,
        onCompleted: () -> Unit
    ) {
        val appCtx = context.applicationContext
        stopReceiver(force = true)
        receiverJob = scope.launch {
            startReceiverAndAwaitTransferInternal(
                appCtx = appCtx,
                onUriReady = onUriReady,
                onLoginWithBundle = onLoginWithBundle,
                onCompleted = onCompleted
            )
        }
    }

    /**
     * Запускает сторону получателя (устройство B): поднимает временную Wi-Fi точку + LAN + Bluetooth BLE L2CAP,
     * возвращает локальный QR URI и ждёт подключения от Master (или делегированного B).
     */
    suspend fun startReceiverAndAwaitTransfer(
        context: Context,
        onUriReady: (OfflineLinkUri, OfflineChannelKind) -> Unit,
        onLoginWithBundle: suspend (LinkedDeviceBundle) -> Result<UserIdentity>,
        onCompleted: () -> Unit
    ) {
        startReceiverAsync(context, onUriReady, onLoginWithBundle, onCompleted)
        receiverJob?.join()
    }

    private suspend fun startReceiverAndAwaitTransferInternal(
        appCtx: Context,
        onUriReady: (OfflineLinkUri, OfflineChannelKind) -> Unit,
        onLoginWithBundle: suspend (LinkedDeviceBundle) -> Result<UserIdentity>,
        onCompleted: () -> Unit
    ) = withContext(Dispatchers.IO) {
        _receiverProgress.value = OfflineTransferProgress(stage = OfflineTransferStage.PREPARING_HOTSPOT)

        val nativeKem = NativeAuthBridgeAdapter.generateLinkKemKeypairJson()?.let {
            runCatching { JSONObject(it) }.getOrNull()
        }
        val kemPkB64: String
        val kemSkB64: String
        if (nativeKem != null &&
            nativeKem.optString("publicKeyBase64").isNotBlank() &&
            nativeKem.optString("secretKeyBase64").isNotBlank()
        ) {
            kemPkB64 = nativeKem.getString("publicKeyBase64")
            kemSkB64 = nativeKem.getString("secretKeyBase64")
        } else {
            val fallback = TransferCipher.generateEphemeralKeyPair()
            kemPkB64 = fallback.publicKeyB64
            kemSkB64 = fallback.privateKeyB64
        }

        // Коммитмент отпечатка публичного KEM-ключа (SHA-256 -> 32 hex):
        // полный ML-KEM+X25519 ключ (~2 КБ) передаётся 0-м фреймом туннеля и сверяется с `fp` (anti-MITM),
        // чтобы QR-код оставался сверхкомпактным (~150 байт) и никогда не переполнялся.
        val fpHex = KeyGenerator.sha256Hex(kemPkB64.toByteArray(StandardCharsets.UTF_8)).take(32)
        val deviceName = "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}"

        val wifiTransport = LocalHotspotP2pTransport(appCtx)
        val btTransport = BluetoothRfcommTransport(appCtx)
        activeHotspot = wifiTransport
        activeBt = btTransport

        val wifiEp = runCatching { wifiTransport.startReceiver(fpHex) }.getOrNull()
        val btUuid = runCatching { btTransport.startReceiver(fpHex) }.getOrNull()

        val primaryChannel = when {
            wifiEp != null && wifiEp.hotspotSsid.isNotBlank() -> OfflineChannelKind.WIFI_DIRECT
            wifiEp != null && wifiEp.lanHost.isNotBlank() && wifiEp.port > 0 -> OfflineChannelKind.LAN_TCP
            else -> OfflineChannelKind.BLUETOOTH_RFCOMM
        }

        val linkUri = OfflineLinkUri(
            fingerprintHex = fpHex,
            kemPublicKeyB64 = "",
            deviceName = deviceName,
            hotspotSsid = wifiEp?.hotspotSsid.orEmpty(),
            hotspotPass = wifiEp?.hotspotPass.orEmpty(),
            lanHost = wifiEp?.lanHost.orEmpty(),
            lanPort = wifiEp?.port ?: 0,
            btServiceUuid = btUuid?.toString().orEmpty()
        )

        _receiverProgress.value = OfflineTransferProgress(
            stage = OfflineTransferStage.WAITING_FOR_PEER,
            channelKind = primaryChannel
        )
        withContext(Dispatchers.Main) {
            onUriReady(linkUri, primaryChannel)
        }

        val acceptedLock = Any()
        var accepted = false
        val transferDoneSignal = kotlinx.coroutines.CompletableDeferred<Boolean>()

        suspend fun handleStream(input: InputStream, output: OutputStream, channel: OfflineChannelKind) {
            val framed = LocalHotspotP2pTransport.FramedSocketChannel(input, output)
            // Фрейм 0 (B -> Master): отправляем JSON-рукопожатие с полным KEM-ключом и параметрами Wi-Fi точки
            // (как в SHAREit: Master может подключиться сначала по Bluetooth и затем апгрейдиться на Wi-Fi Direct!)
            val handshakeJson = JSONObject().apply {
                put("kemPkB64", kemPkB64)
                put("ssid", wifiEp?.hotspotSsid.orEmpty())
                put("pass", wifiEp?.hotspotPass.orEmpty())
                put("lan", wifiEp?.lanHost.orEmpty())
                put("port", wifiEp?.port ?: 0)
            }.toString().toByteArray(StandardCharsets.UTF_8)
            runCatching { framed.writeFrame(handshakeJson) }.onFailure { return }

            // Ждём Фрейм 1 от отправителя; если Master подключился по Bluetooth только ради рукопожатия и ушёл на Wi-Fi Direct,
            // он пришлёт пустой фрейм (длина 0) и закроет BT — тогда BT-обработчик просто выйдет, а Wi-Fi Direct продолжит приём!
            val sealedHeaderFrame = framed.readFrame() ?: return
            if (sealedHeaderFrame.isEmpty()) return

            synchronized(acceptedLock) {
                if (accepted) return
                accepted = true
            }
            _receiverProgress.value = OfflineTransferProgress(
                stage = OfflineTransferStage.TRANSFERRING,
                channelKind = channel
            )
            val startMs = System.currentTimeMillis()
            var receivedBytes = 0L
            val rxDir = File(appCtx.cacheDir, "offline_rx_$fpHex").apply { mkdirs() }
            var completedOk = false
            try {
                receivedBytes += sealedHeaderFrame.size
                val headerPlain = NativeAuthBridgeAdapter.openTransferArchive(kemSkB64, sealedHeaderFrame)
                    ?: TransferCipher.openWithEphemeralPrivateKey(kemSkB64, sealedHeaderFrame)
                val envelope = JSONObject(String(headerPlain, StandardCharsets.UTF_8))
                val bootstrapRaw = envelope.getString("bootstrapJson")
                val totalExpectedBytes = envelope.optLong("totalEstimatedBytes", sealedHeaderFrame.size.toLong())
                val certJson = envelope.optJSONObject("offlineDeviceCert")
                val delegationJson = envelope.optJSONObject("delegationCert")
                val streamKeyB64 = envelope.optString("streamKeyB64", "")
                val streamSessionId = envelope.optString("streamSessionId", "").ifBlank { fpHex }

                _receiverProgress.value = OfflineTransferProgress(
                    stage = OfflineTransferStage.IMPORTING,
                    channelKind = channel,
                    bytesTransferred = receivedBytes,
                    totalBytes = totalExpectedBytes.coerceAtLeast(receivedBytes)
                )

                val bootstrap = TransferArchiveSerializer.deserializeBootstrap(bootstrapRaw)
                Log.i(TAG, "RX($channel): Bootstrap decrypted, chats=${bootstrap.chatSkeletons.size}, contacts=${bootstrap.contacts.size}, calling onLoginWithBundle")
                isImportingOfflineBootstrap = true
                try {
                    onLoginWithBundle(bootstrap.bundle).getOrThrow()

                    val vault = KeystoreVault(appCtx)
                    if (certJson != null) {
                        vault.savePendingOfflineCertJson(certJson.toString())
                    }
                    if (delegationJson != null) {
                        vault.saveDelegationCertJson(delegationJson.toString())
                    }
                    StreamedTransferManager.applyBootstrapImmediate(appCtx, bootstrap)
                    MultiAccountStore.syncCurrentIdentity(appCtx)
                } finally {
                    isImportingOfflineBootstrap = false
                }
                Log.i(TAG, "RX($channel): Bootstrap applied, sending ACK_BOOTSTRAP")

                // Подтверждаем отправителю, что Bootstrap и БД успешно инициализированы
                framed.writeAck(LocalHotspotP2pTransport.ACK_BOOTSTRAP)

                // Последующие потоковые фреймы: [1 byte type: 1=CHAT_BATCH, 2=MEDIA_PART] + [ciphertext]
                var chunkSeq = 0L
                var importedMsgCount = 0
                var importedMediaCount = 0
                while (true) {
                    val frame = framed.readFrame() ?: break
                    if (frame.isEmpty()) break
                    receivedBytes += frame.size
                    val elapsedSec = ((System.currentTimeMillis() - startMs).coerceAtLeast(1L)) / 1000f
                    val speedMb = (receivedBytes / (1024f * 1024f)) / elapsedSec
                    _receiverProgress.value = OfflineTransferProgress(
                        stage = OfflineTransferStage.TRANSFERRING,
                        channelKind = channel,
                        bytesTransferred = receivedBytes,
                        totalBytes = totalExpectedBytes.coerceAtLeast(receivedBytes),
                        mbPerSec = speedMb
                    )
                    if (streamKeyB64.isNotBlank() && frame.size > 1) {
                        val typeByte = frame[0].toInt()
                        val kind = if (typeByte == 2) "MEDIA_PART" else "CHAT_BATCH"
                        val cipherB64 = Base64.getEncoder().encodeToString(frame.copyOfRange(1, frame.size))
                        val rawChunk = runCatching {
                            TransferArchiveSerializer.decryptStreamChunk(
                                streamKeyB64 = streamKeyB64,
                                sessionId = streamSessionId,
                                seq = chunkSeq,
                                kind = kind,
                                encryptedB64 = cipherB64
                            )
                        }.getOrNull()
                        chunkSeq++
                        if (rawChunk != null) {
                            if (typeByte == 1) {
                                val (chatId, _, msgs) = TransferArchiveSerializer.deserializeChatBatchPayload(rawChunk)
                                val sanitized = msgs.map { it.copy(forwardedFrom = null) }
                                if (chatId.isNotBlank() && sanitized.isNotEmpty()) {
                                    ChatsDbDao.upsertMessagesBatch(chatId, sanitized)
                                    ChatsDbDao.notifyChatUpdated(chatId)
                                    ChatsDbDao.notifyChatMetaUpdated()
                                    importedMsgCount += sanitized.size
                                }
                            } else if (typeByte == 2) {
                                val part = TransferArchiveSerializer.deserializeMediaPartPayload(rawChunk)
                                if (part.fileId.isNotBlank()) {
                                    val partFile = File(rxDir, "${part.fileId}.part")
                                    if (part.partIndex == 0 && partFile.exists()) {
                                        partFile.delete()
                                    }
                                    FileOutputStream(partFile, part.partIndex > 0).use { fos ->
                                        fos.write(part.data)
                                    }
                                    if (part.partIndex >= part.totalParts - 1) {
                                        partFile.inputStream().use { fis ->
                                            MediaVaultManager.encryptAndStore(
                                                context = appCtx,
                                                chatId = part.chatId.ifBlank { "default" },
                                                category = part.category,
                                                source = fis,
                                                mimeType = part.mimeType,
                                                durationMs = part.durationMs,
                                                fileId = part.fileId
                                            )
                                        }
                                        partFile.delete()
                                        importedMediaCount++
                                        if (part.chatId == "__profile_avatar__" && bootstrap.profileAvatarsJson.isNotBlank()) {
                                            ProfileAvatarStore.importRawJsonAndReload(appCtx, bootstrap.profileAvatarsJson)
                                        } else if (part.chatId.isNotBlank()) {
                                            ChatsDbDao.notifyChatUpdated(part.chatId)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Подтверждаем отправителю полное завершение записи чатов и медиа
                runCatching { framed.writeAck(LocalHotspotP2pTransport.ACK_DONE) }
                Log.i(TAG, "RX($channel): Transfer DONE bytes=$receivedBytes msgs=$importedMsgCount media=$importedMediaCount")

                ChatsDbDao.notifyChatMetaUpdated()
                MultiAccountStore.notifySessionChanged()
                _receiverProgress.value = OfflineTransferProgress(
                    stage = OfflineTransferStage.DONE,
                    channelKind = channel,
                    bytesTransferred = receivedBytes,
                    totalBytes = receivedBytes
                )
                completedOk = true
                scope.launch { activatePendingOfflineCertIfNeeded(appCtx) }
                val doneMsg = if (LanguageSettingsStore.language.value == AppLanguage.RU) {
                    "Чаты и медиа перенесены оффлайн"
                } else {
                    "Chats & media imported offline"
                }
                AnonToastController.show(doneMsg)
                withContext(Dispatchers.Main) {
                    onCompleted()
                }
            } catch (t: Throwable) {
                Log.e(TAG, "RX($channel): Offline transfer error", t)
                _receiverProgress.value = OfflineTransferProgress(
                    stage = OfflineTransferStage.ERROR,
                    channelKind = channel,
                    errorMessage = t.message ?: "offline_transfer_failed"
                )
            } finally {
                runCatching { rxDir.deleteRecursively() }
                transferDoneSignal.complete(completedOk)
            }
        }

        val wifiAcceptJob = launch {
            val sock = wifiTransport.acceptIncomingClient() ?: return@launch
            val ch = if (wifiEp?.hotspotSsid?.isNotBlank() == true) {
                OfflineChannelKind.WIFI_DIRECT
            } else {
                OfflineChannelKind.LAN_TCP
            }
            handleStream(sock.getInputStream(), sock.getOutputStream(), ch)
        }
        val btAcceptJob = launch {
            val btSock = btTransport.acceptIncomingClient() ?: return@launch
            handleStream(btSock.inputStream, btSock.outputStream, OfflineChannelKind.BLUETOOTH_RFCOMM)
        }
        // Ждём завершения успешного переноса по ЛЮБОМУ из каналов (Wi-Fi Direct, LAN или Bluetooth)
        val timeoutJob = launch {
            kotlinx.coroutines.delay(185_000L)
            transferDoneSignal.complete(false)
        }
        transferDoneSignal.await()
        timeoutJob.cancel()
        wifiAcceptJob.cancel()
        btAcceptJob.cancel()
        activeHotspot?.close()
        activeHotspot = null
        activeBt?.close()
        activeBt = null
    }

    /**
     * Отправитель (Master или делегированное не-мастер устройство с `canManageDevices=true`):
     * подписывает `OfflineDeviceCert`, записывает устройство в локальный реестр и гонит E2EE-поток напрямую на B!
     */
    suspend fun sendAccountOfflineToPeer(
        context: Context,
        target: OfflineLinkUri,
        includeChatsHistory: Boolean = true,
        allowManageDevices: Boolean = false
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val vault = KeystoreVault(appCtx)
        val identity = vault.loadIdentity()
            ?: return@withContext Result.failure(IllegalStateException("no_active_session"))

        val isMaster = vault.isMasterDevice()
        val myDelegation = vault.loadDelegationCert()
        if (!isMaster && myDelegation == null) {
            return@withContext Result.failure(IllegalStateException("device_linking_restricted"))
        }

        _senderProgress.value = OfflineTransferProgress(stage = OfflineTransferStage.CONNECTING)

        // 1. Генерируем уникальный deviceSeedHex для нового устройства B (мастер-сид не передаётся!)
        val deviceSeedBytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val deviceSeedHex = KeyGenerator.bytesToHex(deviceSeedBytes)
        val devicePkBytes = KeyGenerator.deriveEd25519PublicKey(deviceSeedBytes)
        val devicePkHex = KeyGenerator.bytesToHex(devicePkBytes)
        val deviceIdHex = KeyGenerator.deriveDeviceIdHex(devicePkHex)
        deviceSeedBytes.fill(0)

        val nowSec = System.currentTimeMillis() / 1000L
        val offlineCert: OfflineDeviceCert
        var childDelegationForTarget: DelegationCert? = null

        if (isMaster) {
            val seedPhrase = vault.loadSeedPhrase()
                ?: return@withContext Result.failure(IllegalStateException("missing_master_seed"))
            offlineCert = OfflineCertSigner.signDirectOfflineCert(
                seedPhrase = seedPhrase,
                publicId = identity.publicId,
                deviceIdHex = deviceIdHex,
                devicePkHex = devicePkHex,
                deviceName = target.deviceName,
                canManageDevices = allowManageDevices,
                nowSec = nowSec
            )
            if (allowManageDevices) {
                childDelegationForTarget = OfflineCertSigner.signDelegationCert(
                    seedPhrase = seedPhrase,
                    publicId = identity.publicId,
                    targetDeviceIdHex = deviceIdHex,
                    targetDevicePkHex = devicePkHex,
                    nowSec = nowSec
                )
            }
        } else {
            val myDeviceSeedHex = vault.loadDeviceSeedHex()
                ?: return@withContext Result.failure(IllegalStateException("missing_device_seed"))
            offlineCert = OfflineCertSigner.signChildOfflineCert(
                parentDeviceSeedHex = myDeviceSeedHex,
                parentDelegationCert = myDelegation!!,
                childDeviceIdHex = deviceIdHex,
                childDevicePkHex = devicePkHex,
                childDeviceName = target.deviceName,
                nowSec = nowSec
            )
        }

        // 2. Быстрый SHAREit-алгоритм без зависаний:
        //    a) Мгновенный LAN TCP + UDP-поиск в локальной сети (<= 600 мс);
        //    b) Если в QR есть Wi-Fi Direct / Hotspot SSID — СРАЗУ прямое подключение по Wi-Fi Direct (30–80 МБ/с);
        //    c) Иначе быстрый Bluetooth RFCOMM (BLE 2.5с + только телефоны/ПК с жёстким таймаутом 3.5с),
        //       и после Frame 0 — опциональный апгрейд на Wi-Fi Direct либо мгновенная передача по Bluetooth.
        val wifiTransport = LocalHotspotP2pTransport(appCtx)
        val btTransport = BluetoothRfcommTransport(appCtx)
        var chosenChannel: OfflineChannelKind = OfflineChannelKind.WIFI_DIRECT
        var activeChannel: LocalHotspotP2pTransport.FramedSocketChannel? = null

        try {
            val fastLan = wifiTransport.tryFastLanConnect(
                lanHost = target.lanHost,
                port = target.lanPort,
                fingerprintHex = target.fingerprintHex,
                timeoutMs = 300
            )
            if (fastLan != null) {
                activeChannel = LocalHotspotP2pTransport.FramedSocketChannel(
                    fastLan.getInputStream(),
                    fastLan.getOutputStream()
                )
                chosenChannel = OfflineChannelKind.LAN_TCP
            } else {
                // Если получатель уже передал SSID Wi-Fi Direct точки в QR — подключаемся напрямую (SHAREit-стиль!)
                if (target.hotspotSsid.isNotBlank()) {
                    val wifiConn = wifiTransport.connectToReceiver(
                        hotspotSsid = target.hotspotSsid,
                        hotspotPass = target.hotspotPass,
                        lanHost = target.lanHost,
                        port = target.lanPort,
                        hotspotTimeoutMs = 35_000L
                    )
                    if (wifiConn != null) {
                        activeChannel = LocalHotspotP2pTransport.FramedSocketChannel(
                            wifiConn.first.getInputStream(),
                            wifiConn.first.getOutputStream()
                        )
                        chosenChannel = if (wifiConn.second) OfflineChannelKind.WIFI_DIRECT else OfflineChannelKind.LAN_TCP
                    }
                }
                // Резервный Bluetooth BLE L2CAP CoC (без сопряжения!) + Classic RFCOMM fallback
                if (activeChannel == null && target.btServiceUuid.isNotBlank()) {
                    val btUuid = runCatching { UUID.fromString(target.btServiceUuid) }.getOrNull()
                    val btSock = btUuid?.let { btTransport.connectToReceiver(it, target.fingerprintHex) }
                    if (btSock != null) {
                        activeChannel = LocalHotspotP2pTransport.FramedSocketChannel(
                            btSock.inputStream,
                            btSock.outputStream
                        )
                        chosenChannel = OfflineChannelKind.BLUETOOTH_RFCOMM
                    }
                }
            }

            var framedChannel = activeChannel
                ?: return@withContext Result.failure(
                    IllegalStateException(
                        "Устройство недоступно по Wi-Fi Direct / LAN / Bluetooth — убедитесь, что Wi-Fi и Bluetooth включены на обоих устройствах"
                    )
                )

            // Фрейм 0 (B -> Master): получаем публичный KEM-ключ (+ актуальные Wi-Fi Direct реквизиты)
            // и строго сверяем SHA-256(kemPkB64) с anti-MITM отпечатком из QR!
            val peerKemPkB64 = if (target.kemPublicKeyB64.isNotBlank()) {
                target.kemPublicKeyB64
            } else {
                val pkFrame = framedChannel.readFrame()
                    ?: return@withContext Result.failure(IllegalStateException("missing_peer_kem_key"))
                val frameText = String(pkFrame, StandardCharsets.UTF_8).trim()
                val handshakeObj = runCatching {
                    if (frameText.startsWith("{")) JSONObject(frameText) else null
                }.getOrNull()
                val rawPk = handshakeObj?.optString("kemPkB64", "")?.trim()?.ifBlank { frameText } ?: frameText
                val actualFp = KeyGenerator.sha256Hex(rawPk.toByteArray(StandardCharsets.UTF_8))
                if (!actualFp.startsWith(target.fingerprintHex, ignoreCase = true)) {
                    return@withContext Result.failure(SecurityException("offline_mitm_fingerprint_mismatch"))
                }
                // SHAREit-апгрейд: подключились по BLE L2CAP -> пробуем перебросить поток на скоростной Wi-Fi Direct,
                // ТОЛЬКО если этот SSID ещё не проваливался выше (иначе не дёргаем диалог второй раз!).
                if (chosenChannel == OfflineChannelKind.BLUETOOTH_RFCOMM && handshakeObj != null) {
                    val advSsid = handshakeObj.optString("ssid", "").trim()
                    val advPass = handshakeObj.optString("pass", "").trim()
                    val advLan = handshakeObj.optString("lan", "").trim()
                    val advPort = handshakeObj.optInt("port", 0)
                    val isNewSsid = advSsid.isNotBlank() && !advSsid.equals(target.hotspotSsid, ignoreCase = true)
                    val isNewLan = advLan.isNotBlank() && !advLan.equals(target.lanHost, ignoreCase = true)
                    if (advPort > 0 && (isNewSsid || isNewLan)) {
                        val upgraded = wifiTransport.connectToReceiver(
                            hotspotSsid = if (isNewSsid) advSsid else "",
                            hotspotPass = advPass,
                            lanHost = advLan,
                            port = advPort,
                            hotspotTimeoutMs = 25_000L
                        )
                        if (upgraded != null) {
                            val wifiFramed = LocalHotspotP2pTransport.FramedSocketChannel(
                                upgraded.first.getInputStream(),
                                upgraded.first.getOutputStream()
                            )
                            // Считываем Frame 0 с нового Wi-Fi сокета и закрываем контрольный BT-канал пустым фреймом
                            val wifiHandshakeOk = wifiFramed.readFrame() != null
                            if (wifiHandshakeOk) {
                                runCatching { framedChannel.writeFrame(ByteArray(0)) }
                                btTransport.close()
                                framedChannel = wifiFramed
                                chosenChannel = if (upgraded.second) OfflineChannelKind.WIFI_DIRECT else OfflineChannelKind.LAN_TCP
                            }
                        }
                    }
                }
                rawPk
            }

            // 3. Собираем полный Bootstrap + чаты + медиа через StreamedTransferManager
            ProfileMetaStore.ensureLoaded(appCtx)
            val meta = ProfileMetaStore.profileFlow.value
            val bundle = LinkedDeviceBundle(
                publicId = identity.publicId,
                nickname = meta?.displayName?.ifBlank { identity.nickname } ?: identity.nickname,
                avatarUri = identity.avatarUri,
                masterVkHex = identity.masterVkHex,
                pqMasterVkHex = identity.pqMasterVkHex,
                handle = meta?.username?.ifBlank { identity.handle } ?: identity.handle,
                deviceIdHex = deviceIdHex,
                deviceSeedHex = deviceSeedHex,
                mldsaVkBase64 = identity.mldsaVkBase64
            )
            val plan = StreamedTransferManager.buildTransferPayload(
                context = appCtx,
                bundle = bundle,
                includeChatsHistory = includeChatsHistory,
                acceptSecretChats = true
            )
            val streamKeyB64 = plan.bootstrap.streamKeyB64.ifBlank { TransferArchiveSerializer.generateStreamKeyB64() }
            val bootstrapJson = TransferArchiveSerializer.serializeBootstrap(plan.bootstrap)

            val estMediaBytes = plan.mediaFiles.sumOf { it.sizeBytes.coerceAtLeast(1L) }
            val estChatBytes = plan.chatBundles.sumOf { it.messages.size.toLong() * 320L }
            val totalEstBytes = bootstrapJson.toByteArray(StandardCharsets.UTF_8).size.toLong() + estChatBytes + estMediaBytes

            val headerObj = JSONObject().apply {
                put("bootstrapJson", bootstrapJson)
                put("offlineDeviceCert", offlineCert.toJson())
                childDelegationForTarget?.let { put("delegationCert", it.toJson()) }
                put("streamKeyB64", streamKeyB64)
                put("streamSessionId", target.fingerprintHex)
                put("totalEstimatedBytes", totalEstBytes)
            }.toString().toByteArray(StandardCharsets.UTF_8)

            val sealedHeader = NativeAuthBridgeAdapter.sealTransferArchive(peerKemPkB64, headerObj)
                ?: TransferCipher.sealForEphemeralPublicKey(peerKemPkB64, headerObj)

            val linkMethodStr = when (chosenChannel) {
                OfflineChannelKind.WIFI_DIRECT -> "wifi_direct"
                OfflineChannelKind.LAN_TCP -> "lan"
                OfflineChannelKind.BLUETOOTH_RFCOMM -> "bluetooth"
            }
            OfflineIssuedDevicesStore.recordOfflineIssuedDevice(appCtx, offlineCert, linkMethodStr)

            val startMs = System.currentTimeMillis()
            var sentBytes = 0L
            fun reportProgress() {
                val elapsedSec = ((System.currentTimeMillis() - startMs).coerceAtLeast(1L)) / 1000f
                _senderProgress.value = OfflineTransferProgress(
                    stage = OfflineTransferStage.TRANSFERRING,
                    channelKind = chosenChannel,
                    bytesTransferred = sentBytes,
                    totalBytes = totalEstBytes.coerceAtLeast(sentBytes),
                    mbPerSec = (sentBytes / (1024f * 1024f)) / elapsedSec
                )
            }

            reportProgress()
            Log.i(TAG, "TX($chosenChannel): Sending sealedHeader (${sealedHeader.size} B), chats=${plan.chatBundles.size}, media=${plan.mediaFiles.size}")
            framedChannel.writeFrame(sealedHeader)
            sentBytes += sealedHeader.size
            reportProgress()

            // Ждём подтверждение ACK_BOOTSTRAP от получателя (гарантирует успешную инициализацию БД B)
            val bootAck = framedChannel.readAck()
            Log.i(TAG, "TX($chosenChannel): Received bootAck=$bootAck")
            if (bootAck != LocalHotspotP2pTransport.ACK_BOOTSTRAP) {
                return@withContext Result.failure(IllegalStateException("receiver_bootstrap_ack_failed"))
            }

            var seq = 0L
            // 4. Стримим чанки чатов (зашифровано одноразовым streamKeyB64)
            for (chat in plan.chatBundles) {
                if (chat.messages.isEmpty()) continue
                val batches = chat.messages.chunked(CHAT_BATCH_SIZE)
                batches.forEachIndexed { bIdx, slice ->
                    val plain = TransferArchiveSerializer.serializeChatBatchPayload(
                        chatId = chat.meta.chatId,
                        isLastForChat = (bIdx == batches.lastIndex),
                        messages = slice
                    )
                    val encB64 = TransferArchiveSerializer.encryptStreamChunk(
                        streamKeyB64 = streamKeyB64,
                        sessionId = target.fingerprintHex,
                        seq = seq,
                        kind = "CHAT_BATCH",
                        plaintext = plain
                    )
                    val cipherRaw = Base64.getDecoder().decode(encB64)
                    val typedFrame = ByteArray(1 + cipherRaw.size).also {
                        it[0] = 1.toByte()
                        System.arraycopy(cipherRaw, 0, it, 1, cipherRaw.size)
                    }
                    framedChannel.writeFrame(typedFrame)
                    seq++
                    sentBytes += typedFrame.size
                    reportProgress()
                }
            }

            // 5. Стримим медиафайлы по 256 KB
            val sortedMedia = plan.mediaFiles.sortedBy { if (it.chatId == "__profile_avatar__") 0 else 1 }
            val buf = ByteArray(MEDIA_PART_BYTES)
            for (media in sortedMedia) {
                val totalParts = ceil(media.sizeBytes.coerceAtLeast(1L) / MEDIA_PART_BYTES.toDouble())
                    .toInt().coerceAtLeast(1)
                val decStream = MediaVaultManager.openDecryptedStream(media.fileId) ?: continue
                decStream.use { input ->
                    var partIndex = 0
                    while (true) {
                        val read = readFullChunk(input, buf)
                        if (read <= 0) break
                        val slice = if (read == buf.size) buf else buf.copyOf(read)
                        val isLast = read < buf.size || partIndex >= totalParts - 1
                        val effectiveTotal = if (isLast) partIndex + 1 else totalParts
                        val payload = TransferArchiveSerializer.serializeMediaPartPayload(
                            fileId = media.fileId,
                            chatId = media.chatId,
                            category = media.category,
                            mimeType = media.mimeType,
                            durationMs = media.durationMs,
                            partIndex = partIndex,
                            totalParts = effectiveTotal,
                            data = slice
                        )
                        val encB64 = TransferArchiveSerializer.encryptStreamChunk(
                            streamKeyB64 = streamKeyB64,
                            sessionId = target.fingerprintHex,
                            seq = seq,
                            kind = "MEDIA_PART",
                            plaintext = payload
                        )
                        val cipherRaw = Base64.getDecoder().decode(encB64)
                        val typedFrame = ByteArray(1 + cipherRaw.size).also {
                            it[0] = 2.toByte()
                            System.arraycopy(cipherRaw, 0, it, 1, cipherRaw.size)
                        }
                        framedChannel.writeFrame(typedFrame)
                        seq++
                        partIndex++
                        sentBytes += typedFrame.size
                        reportProgress()
                    }
                }
            }

            // Финальный маркер конца потока (длина 0) + ожидание ACK_DONE от B, чтобы сокет не закрылся раньше времени
            framedChannel.writeFrame(ByteArray(0))
            runCatching { framedChannel.readAck() }

            _senderProgress.value = OfflineTransferProgress(
                stage = OfflineTransferStage.DONE,
                channelKind = chosenChannel,
                bytesTransferred = sentBytes,
                totalBytes = sentBytes
            )
            Result.success(Unit)
        } catch (t: Throwable) {
            _senderProgress.value = OfflineTransferProgress(
                stage = OfflineTransferStage.ERROR,
                channelKind = chosenChannel,
                errorMessage = t.message ?: "offline_send_failed"
            )
            Result.failure(t)
        } finally {
            wifiTransport.close()
            btTransport.close()
        }
    }

    /**
     * Запускает Master-хост в app-level [scope], чтобы переключение тумблеров или рекомпозиция
     * не перезапускали Wi-Fi Direct / LAN / BLE L2CAP и не рвали активную передачу!
     */
    fun hostMasterAndSendToPeerAsync(
        context: Context,
        includeChatsHistoryProvider: () -> Boolean,
        allowManageDevicesProvider: () -> Boolean,
        onUriReady: (OfflineLinkUri, OfflineChannelKind, String) -> Unit,
        onCompleted: () -> Unit
    ) {
        val appCtx = context.applicationContext
        stopMasterHost(force = true)
        hostJob = scope.launch {
            hostMasterAndSendToPeerInternal(
                appCtx = appCtx,
                includeChatsHistoryProvider = includeChatsHistoryProvider,
                allowManageDevicesProvider = allowManageDevicesProvider,
                onUriReady = onUriReady,
                onCompleted = onCompleted
            )
        }
    }

    /**
     * SHAREit-режим Master-хоста (обратное направление):
     * Master (или делегированное устройство B) поднимает Wi-Fi Direct GO + LocalOnlyHotspot + LAN TCP + BLE L2CAP CoC,
     * показывает QR (`role=host`) и 4-значный PIN, а новое устройство C (телефон или WayDroid за NAT!)
     * подключается исходящим соединением и мгновенно забирает аккаунт + чаты + медиа!
     */
    suspend fun hostMasterAndSendToPeer(
        context: Context,
        includeChatsHistory: Boolean = true,
        allowManageDevices: Boolean = false,
        onUriReady: (OfflineLinkUri, OfflineChannelKind, String) -> Unit,
        onCompleted: () -> Unit
    ) {
        hostMasterAndSendToPeerAsync(
            context = context,
            includeChatsHistoryProvider = { includeChatsHistory },
            allowManageDevicesProvider = { allowManageDevices },
            onUriReady = onUriReady,
            onCompleted = onCompleted
        )
        hostJob?.join()
    }

    private suspend fun hostMasterAndSendToPeerInternal(
        appCtx: Context,
        includeChatsHistoryProvider: () -> Boolean,
        allowManageDevicesProvider: () -> Boolean,
        onUriReady: (OfflineLinkUri, OfflineChannelKind, String) -> Unit,
        onCompleted: () -> Unit
    ) = withContext(Dispatchers.IO) {

        val vault = KeystoreVault(appCtx)
        val identity = vault.loadIdentity()
        if (identity == null) {
            _senderProgress.value = OfflineTransferProgress(
                stage = OfflineTransferStage.ERROR,
                errorMessage = "no_active_session"
            )
            return@withContext
        }
        val isMaster = vault.isMasterDevice()
        val myDelegation = vault.loadDelegationCert()
        if (!isMaster && myDelegation == null) {
            _senderProgress.value = OfflineTransferProgress(
                stage = OfflineTransferStage.ERROR,
                errorMessage = "device_linking_restricted"
            )
            return@withContext
        }

        _senderProgress.value = OfflineTransferProgress(stage = OfflineTransferStage.PREPARING_HOTSPOT)

        val sessionSeed = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val sessionFp = KeyGenerator.bytesToHex(sessionSeed).lowercase()
        val shortPin = OfflineLinkUri.deriveShortPin(sessionFp)
        val myDeviceName = "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}"

        val wifiTransport = LocalHotspotP2pTransport(appCtx)
        val btTransport = BluetoothRfcommTransport(appCtx)
        activeHostHotspot = wifiTransport
        activeHostBt = btTransport

        val wifiEp = runCatching {
            wifiTransport.startReceiver(
                fingerprintHex = sessionFp,
                hostDeviceNameForLanDiscovery = myDeviceName
            )
        }.getOrNull()
        val btUuid = runCatching { btTransport.startReceiver(sessionFp) }.getOrNull()

        val primaryChannel = when {
            wifiEp != null && wifiEp.hotspotSsid.isNotBlank() -> OfflineChannelKind.WIFI_DIRECT
            wifiEp != null && wifiEp.lanHost.isNotBlank() && wifiEp.port > 0 -> OfflineChannelKind.LAN_TCP
            else -> OfflineChannelKind.BLUETOOTH_RFCOMM
        }

        val hostUri = OfflineLinkUri(
            fingerprintHex = sessionFp,
            deviceName = myDeviceName,
            hotspotSsid = wifiEp?.hotspotSsid.orEmpty(),
            hotspotPass = wifiEp?.hotspotPass.orEmpty(),
            lanHost = wifiEp?.lanHost.orEmpty(),
            lanPort = wifiEp?.port ?: 0,
            btServiceUuid = btUuid?.toString().orEmpty(),
            role = OfflineLinkUri.ROLE_MASTER_HOST
        )

        _senderProgress.value = OfflineTransferProgress(
            stage = OfflineTransferStage.WAITING_FOR_PEER,
            channelKind = primaryChannel
        )
        withContext(Dispatchers.Main) {
            onUriReady(hostUri, primaryChannel, shortPin)
        }

        val acceptedLock = Any()
        var accepted = false
        val transferDoneSignal = kotlinx.coroutines.CompletableDeferred<Boolean>()

        suspend fun handlePeerClient(input: InputStream, output: OutputStream, channel: OfflineChannelKind) {
            val framed = LocalHotspotP2pTransport.FramedSocketChannel(input, output)
            // Фрейм 0 (новое устройство -> Master): {"kemPkB64":..., "deviceName":..., "sessionFp":..., "pin":...}
            val helloBytes = framed.readFrame() ?: return
            if (helloBytes.isEmpty()) return
            val helloObj = runCatching { JSONObject(String(helloBytes, StandardCharsets.UTF_8)) }.getOrNull() ?: return
            val peerKemPkB64 = helloObj.optString("kemPkB64", "").trim()
            val peerDeviceName = helloObj.optString("deviceName", "").trim().ifBlank { "Android Device" }
            val peerFp = helloObj.optString("sessionFp", "").trim().lowercase()
            val peerPin = helloObj.optString("pin", "").trim()

            val authOk = peerKemPkB64.isNotBlank() && (
                (peerFp.length >= 16 && sessionFp.startsWith(peerFp, ignoreCase = true)) ||
                    (peerPin.length == 4 && peerPin == shortPin)
                )
            if (!authOk) {
                runCatching { framed.writeFrame(ByteArray(0)) }
                return
            }

            synchronized(acceptedLock) {
                if (accepted) return
                accepted = true
            }

            _senderProgress.value = OfflineTransferProgress(
                stage = OfflineTransferStage.TRANSFERRING,
                channelKind = channel
            )

            var ok = false
            try {
                val deviceSeedBytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
                val deviceSeedHex = KeyGenerator.bytesToHex(deviceSeedBytes)
                val devicePkBytes = KeyGenerator.deriveEd25519PublicKey(deviceSeedBytes)
                val devicePkHex = KeyGenerator.bytesToHex(devicePkBytes)
                val deviceIdHex = KeyGenerator.deriveDeviceIdHex(devicePkHex)
                deviceSeedBytes.fill(0)

                val nowSec = System.currentTimeMillis() / 1000L
                val includeChatsHistory = includeChatsHistoryProvider()
                val allowManageDevices = allowManageDevicesProvider()
                val offlineCert: OfflineDeviceCert
                var childDelegationForTarget: DelegationCert? = null
                if (isMaster) {
                    val seedPhrase = vault.loadSeedPhrase()
                        ?: throw IllegalStateException("missing_master_seed")
                    offlineCert = OfflineCertSigner.signDirectOfflineCert(
                        seedPhrase = seedPhrase,
                        publicId = identity.publicId,
                        deviceIdHex = deviceIdHex,
                        devicePkHex = devicePkHex,
                        deviceName = peerDeviceName,
                        canManageDevices = allowManageDevices,
                        nowSec = nowSec
                    )
                    if (allowManageDevices) {
                        childDelegationForTarget = OfflineCertSigner.signDelegationCert(
                            seedPhrase = seedPhrase,
                            publicId = identity.publicId,
                            targetDeviceIdHex = deviceIdHex,
                            targetDevicePkHex = devicePkHex,
                            nowSec = nowSec
                        )
                    }
                } else {
                    val myDeviceSeedHex = vault.loadDeviceSeedHex()
                        ?: throw IllegalStateException("missing_device_seed")
                    offlineCert = OfflineCertSigner.signChildOfflineCert(
                        parentDeviceSeedHex = myDeviceSeedHex,
                        parentDelegationCert = myDelegation!!,
                        childDeviceIdHex = deviceIdHex,
                        childDevicePkHex = devicePkHex,
                        childDeviceName = peerDeviceName,
                        nowSec = nowSec
                    )
                }

                ProfileMetaStore.ensureLoaded(appCtx)
                val meta = ProfileMetaStore.profileFlow.value
                val bundle = LinkedDeviceBundle(
                    publicId = identity.publicId,
                    nickname = meta?.displayName?.ifBlank { identity.nickname } ?: identity.nickname,
                    avatarUri = identity.avatarUri,
                    masterVkHex = identity.masterVkHex,
                    pqMasterVkHex = identity.pqMasterVkHex,
                    handle = meta?.username?.ifBlank { identity.handle } ?: identity.handle,
                    deviceIdHex = deviceIdHex,
                    deviceSeedHex = deviceSeedHex,
                    mldsaVkBase64 = identity.mldsaVkBase64
                )
                val plan = StreamedTransferManager.buildTransferPayload(
                    context = appCtx,
                    bundle = bundle,
                    includeChatsHistory = includeChatsHistory,
                    acceptSecretChats = true
                )
                val streamKeyB64 = plan.bootstrap.streamKeyB64.ifBlank { TransferArchiveSerializer.generateStreamKeyB64() }
                val bootstrapJson = TransferArchiveSerializer.serializeBootstrap(plan.bootstrap)
                val estMediaBytes = plan.mediaFiles.sumOf { it.sizeBytes.coerceAtLeast(1L) }
                val estChatBytes = plan.chatBundles.sumOf { it.messages.size.toLong() * 320L }
                val totalEstBytes = bootstrapJson.toByteArray(StandardCharsets.UTF_8).size.toLong() + estChatBytes + estMediaBytes

                val headerObj = JSONObject().apply {
                    put("bootstrapJson", bootstrapJson)
                    put("offlineDeviceCert", offlineCert.toJson())
                    childDelegationForTarget?.let { put("delegationCert", it.toJson()) }
                    put("streamKeyB64", streamKeyB64)
                    put("streamSessionId", sessionFp)
                    put("totalEstimatedBytes", totalEstBytes)
                }.toString().toByteArray(StandardCharsets.UTF_8)

                val sealedHeader = NativeAuthBridgeAdapter.sealTransferArchive(peerKemPkB64, headerObj)
                    ?: TransferCipher.sealForEphemeralPublicKey(peerKemPkB64, headerObj)

                val linkMethodStr = when (channel) {
                    OfflineChannelKind.WIFI_DIRECT -> "wifi_direct"
                    OfflineChannelKind.LAN_TCP -> "lan"
                    OfflineChannelKind.BLUETOOTH_RFCOMM -> "bluetooth"
                }
                OfflineIssuedDevicesStore.recordOfflineIssuedDevice(appCtx, offlineCert, linkMethodStr)

                val startMs = System.currentTimeMillis()
                var sentBytes = 0L
                fun reportProgress() {
                    val elapsedSec = ((System.currentTimeMillis() - startMs).coerceAtLeast(1L)) / 1000f
                    _senderProgress.value = OfflineTransferProgress(
                        stage = OfflineTransferStage.TRANSFERRING,
                        channelKind = channel,
                        bytesTransferred = sentBytes,
                        totalBytes = totalEstBytes.coerceAtLeast(sentBytes),
                        mbPerSec = (sentBytes / (1024f * 1024f)) / elapsedSec
                    )
                }

                reportProgress()
                framed.writeFrame(sealedHeader)
                sentBytes += sealedHeader.size
                reportProgress()

                val bootAck = framed.readAck()
                if (bootAck != LocalHotspotP2pTransport.ACK_BOOTSTRAP) {
                    throw IllegalStateException("receiver_bootstrap_ack_failed")
                }

                var seq = 0L
                for (chat in plan.chatBundles) {
                    if (chat.messages.isEmpty()) continue
                    val batches = chat.messages.chunked(CHAT_BATCH_SIZE)
                    batches.forEachIndexed { bIdx, slice ->
                        val plain = TransferArchiveSerializer.serializeChatBatchPayload(
                            chatId = chat.meta.chatId,
                            isLastForChat = (bIdx == batches.lastIndex),
                            messages = slice
                        )
                        val encB64 = TransferArchiveSerializer.encryptStreamChunk(
                            streamKeyB64 = streamKeyB64,
                            sessionId = sessionFp,
                            seq = seq,
                            kind = "CHAT_BATCH",
                            plaintext = plain
                        )
                        val cipherRaw = Base64.getDecoder().decode(encB64)
                        val typedFrame = ByteArray(1 + cipherRaw.size).also {
                            it[0] = 1.toByte()
                            System.arraycopy(cipherRaw, 0, it, 1, cipherRaw.size)
                        }
                        framed.writeFrame(typedFrame)
                        seq++
                        sentBytes += typedFrame.size
                        reportProgress()
                    }
                }

                val sortedMedia = plan.mediaFiles.sortedBy { if (it.chatId == "__profile_avatar__") 0 else 1 }
                val buf = ByteArray(MEDIA_PART_BYTES)
                for (media in sortedMedia) {
                    val totalParts = ceil(media.sizeBytes.coerceAtLeast(1L) / MEDIA_PART_BYTES.toDouble())
                        .toInt().coerceAtLeast(1)
                    val decStream = MediaVaultManager.openDecryptedStream(media.fileId) ?: continue
                    decStream.use { mIn ->
                        var partIndex = 0
                        while (true) {
                            val read = readFullChunk(mIn, buf)
                            if (read <= 0) break
                            val slice = if (read == buf.size) buf else buf.copyOf(read)
                            val isLast = read < buf.size || partIndex >= totalParts - 1
                            val effectiveTotal = if (isLast) partIndex + 1 else totalParts
                            val payload = TransferArchiveSerializer.serializeMediaPartPayload(
                                fileId = media.fileId,
                                chatId = media.chatId,
                                category = media.category,
                                mimeType = media.mimeType,
                                durationMs = media.durationMs,
                                partIndex = partIndex,
                                totalParts = effectiveTotal,
                                data = slice
                            )
                            val encB64 = TransferArchiveSerializer.encryptStreamChunk(
                                streamKeyB64 = streamKeyB64,
                                sessionId = sessionFp,
                                seq = seq,
                                kind = "MEDIA_PART",
                                plaintext = payload
                            )
                            val cipherRaw = Base64.getDecoder().decode(encB64)
                            val typedFrame = ByteArray(1 + cipherRaw.size).also {
                                it[0] = 2.toByte()
                                System.arraycopy(cipherRaw, 0, it, 1, cipherRaw.size)
                            }
                            framed.writeFrame(typedFrame)
                            seq++
                            partIndex++
                            sentBytes += typedFrame.size
                            reportProgress()
                        }
                    }
                }

                framed.writeFrame(ByteArray(0))
                runCatching { framed.readAck() }

                _senderProgress.value = OfflineTransferProgress(
                    stage = OfflineTransferStage.DONE,
                    channelKind = channel,
                    bytesTransferred = sentBytes,
                    totalBytes = sentBytes
                )
                ok = true
                withContext(Dispatchers.Main) { onCompleted() }
            } catch (t: Throwable) {
                _senderProgress.value = OfflineTransferProgress(
                    stage = OfflineTransferStage.ERROR,
                    channelKind = channel,
                    errorMessage = t.message ?: "offline_host_send_failed"
                )
            } finally {
                transferDoneSignal.complete(ok)
            }
        }

        val wifiAcceptJob = launch {
            while (!transferDoneSignal.isCompleted) {
                val sock = wifiTransport.acceptIncomingClient() ?: break
                val ch = if (wifiEp?.hotspotSsid?.isNotBlank() == true &&
                    sock.localAddress?.hostAddress?.startsWith("192.168.49.") == true
                ) {
                    OfflineChannelKind.WIFI_DIRECT
                } else {
                    OfflineChannelKind.LAN_TCP
                }
                handlePeerClient(sock.getInputStream(), sock.getOutputStream(), ch)
                if (transferDoneSignal.isCompleted) break
            }
        }
        val btAcceptJob = launch {
            while (!transferDoneSignal.isCompleted) {
                val btSock = btTransport.acceptIncomingClient() ?: break
                handlePeerClient(btSock.inputStream, btSock.outputStream, OfflineChannelKind.BLUETOOTH_RFCOMM)
                if (transferDoneSignal.isCompleted) break
            }
        }
        val timeoutJob = launch {
            kotlinx.coroutines.delay(185_000L)
            transferDoneSignal.complete(false)
        }
        transferDoneSignal.await()
        timeoutJob.cancel()
        wifiAcceptJob.cancel()
        btAcceptJob.cancel()
        activeHostHotspot?.close()
        activeHostHotspot = null
        activeHostBt?.close()
        activeHostBt = null
    }

    /**
     * Запускает исходящее подключение к Master-хосту в app-level [scope], чтобы размонтирование
     * [OfflineQrLoginScreen] после `onLoginWithBundle` НЕ прерывало докачку чатов и медиа!
     */
    fun connectToMasterHostAndReceiveAsync(
        context: Context,
        hostTarget: OfflineLinkUri,
        manualPin: String = "",
        onLoginWithBundle: suspend (LinkedDeviceBundle) -> Result<UserIdentity>,
        onCompleted: () -> Unit,
        onError: (String) -> Unit = {}
    ) {
        val appCtx = context.applicationContext
        stopReceiver(force = true)
        receiverJob = scope.launch {
            val res = connectToMasterHostAndReceiveInternal(
                appCtx = appCtx,
                hostTarget = hostTarget,
                manualPin = manualPin,
                onLoginWithBundle = onLoginWithBundle,
                onCompleted = onCompleted
            )
            res.onFailure { err ->
                withContext(Dispatchers.Main) {
                    onError(err.message ?: "offline_connect_master_failed")
                }
            }
        }
    }

    /**
     * Клиентская сторона для Master-хоста (новое устройство B / WayDroid подключается к Master
     * по QR-коду `role=host` ИЛИ по локальному `IP:порт` + 4-значный PIN).
     */
    suspend fun connectToMasterHostAndReceive(
        context: Context,
        hostTarget: OfflineLinkUri,
        manualPin: String = "",
        onLoginWithBundle: suspend (LinkedDeviceBundle) -> Result<UserIdentity>,
        onCompleted: () -> Unit
    ): Result<Unit> = connectToMasterHostAndReceiveInternal(
        appCtx = context.applicationContext,
        hostTarget = hostTarget,
        manualPin = manualPin,
        onLoginWithBundle = onLoginWithBundle,
        onCompleted = onCompleted
    )

    private suspend fun connectToMasterHostAndReceiveInternal(
        appCtx: Context,
        hostTarget: OfflineLinkUri,
        manualPin: String = "",
        onLoginWithBundle: suspend (LinkedDeviceBundle) -> Result<UserIdentity>,
        onCompleted: () -> Unit
    ): Result<Unit> = withContext(Dispatchers.IO) {
        _receiverProgress.value = OfflineTransferProgress(stage = OfflineTransferStage.CONNECTING)

        val nativeKem = NativeAuthBridgeAdapter.generateLinkKemKeypairJson()?.let {
            runCatching { JSONObject(it) }.getOrNull()
        }
        val kemPkB64: String
        val kemSkB64: String
        if (nativeKem != null &&
            nativeKem.optString("publicKeyBase64").isNotBlank() &&
            nativeKem.optString("secretKeyBase64").isNotBlank()
        ) {
            kemPkB64 = nativeKem.getString("publicKeyBase64")
            kemSkB64 = nativeKem.getString("secretKeyBase64")
        } else {
            val fallback = TransferCipher.generateEphemeralKeyPair()
            kemPkB64 = fallback.publicKeyB64
            kemSkB64 = fallback.privateKeyB64
        }

        val myDeviceName = "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}"
        val wifiTransport = LocalHotspotP2pTransport(appCtx)
        val btTransport = BluetoothRfcommTransport(appCtx)
        var chosenChannel = OfflineChannelKind.LAN_TCP
        var framed: LocalHotspotP2pTransport.FramedSocketChannel? = null
        val rxDir = File(appCtx.cacheDir, "offline_host_rx_${System.currentTimeMillis()}").apply { mkdirs() }

        try {
            // 1. Мгновенный исходящий LAN TCP / UDP (WayDroid 192.168.240.112 -> Xiaomi 192.168.1.5:port за ~15 мс!)
            val fastLan = wifiTransport.tryFastLanConnect(
                lanHost = hostTarget.lanHost,
                port = hostTarget.lanPort,
                fingerprintHex = hostTarget.fingerprintHex,
                timeoutMs = 800
            )
            if (fastLan != null) {
                framed = LocalHotspotP2pTransport.FramedSocketChannel(
                    fastLan.getInputStream(),
                    fastLan.getOutputStream()
                )
                chosenChannel = OfflineChannelKind.LAN_TCP
            } else {
                // 2. Wi-Fi Direct / LocalOnlyHotspot (35 с для диалога Android «Подключить»)
                if (hostTarget.hotspotSsid.isNotBlank() && hostTarget.lanPort > 0) {
                    val wifiConn = wifiTransport.connectToReceiver(
                        hotspotSsid = hostTarget.hotspotSsid,
                        hotspotPass = hostTarget.hotspotPass,
                        lanHost = hostTarget.lanHost,
                        port = hostTarget.lanPort,
                        hotspotTimeoutMs = 35_000L
                    )
                    if (wifiConn != null) {
                        framed = LocalHotspotP2pTransport.FramedSocketChannel(
                            wifiConn.first.getInputStream(),
                            wifiConn.first.getOutputStream()
                        )
                        chosenChannel = if (wifiConn.second) OfflineChannelKind.WIFI_DIRECT else OfflineChannelKind.LAN_TCP
                    }
                }
                // 3. BLE L2CAP CoC (без сопряжения!) + Classic RFCOMM fallback
                if (framed == null && hostTarget.btServiceUuid.isNotBlank()) {
                    val btUuid = runCatching { UUID.fromString(hostTarget.btServiceUuid) }.getOrNull()
                    val btSock = btUuid?.let { btTransport.connectToReceiver(it, hostTarget.fingerprintHex) }
                    if (btSock != null) {
                        framed = LocalHotspotP2pTransport.FramedSocketChannel(
                            btSock.inputStream,
                            btSock.outputStream
                        )
                        chosenChannel = OfflineChannelKind.BLUETOOTH_RFCOMM
                    }
                }
            }

            val channel = framed
                ?: throw IllegalStateException(
                    "Не удалось подключиться к Master по LAN / Wi-Fi Direct / Bluetooth. Проверьте IP, PIN и Wi-Fi."
                )

            // Фрейм 0 (новое устройство -> Master)
            val helloBytes = JSONObject().apply {
                put("kemPkB64", kemPkB64)
                put("deviceName", myDeviceName)
                if (hostTarget.fingerprintHex.isNotBlank()) put("sessionFp", hostTarget.fingerprintHex)
                if (manualPin.isNotBlank()) put("pin", manualPin.trim())
            }.toString().toByteArray(StandardCharsets.UTF_8)
            channel.writeFrame(helloBytes)

            val sealedHeaderFrame = channel.readFrame()
                ?: throw IllegalStateException("master_rejected_or_disconnected")
            if (sealedHeaderFrame.isEmpty()) {
                throw SecurityException("Неверный PIN-код или сессия Master устарела")
            }

            _receiverProgress.value = OfflineTransferProgress(
                stage = OfflineTransferStage.TRANSFERRING,
                channelKind = chosenChannel
            )
            val startMs = System.currentTimeMillis()
            var receivedBytes = sealedHeaderFrame.size.toLong()

            val headerPlain = NativeAuthBridgeAdapter.openTransferArchive(kemSkB64, sealedHeaderFrame)
                ?: TransferCipher.openWithEphemeralPrivateKey(kemSkB64, sealedHeaderFrame)
            val envelope = JSONObject(String(headerPlain, StandardCharsets.UTF_8))
            val bootstrapRaw = envelope.getString("bootstrapJson")
            val totalExpectedBytes = envelope.optLong("totalEstimatedBytes", receivedBytes)
            val certJson = envelope.optJSONObject("offlineDeviceCert")
            val delegationJson = envelope.optJSONObject("delegationCert")
            val streamKeyB64 = envelope.optString("streamKeyB64", "")
            val streamSessionId = envelope.optString("streamSessionId", "").ifBlank { hostTarget.fingerprintHex }

            _receiverProgress.value = OfflineTransferProgress(
                stage = OfflineTransferStage.IMPORTING,
                channelKind = chosenChannel,
                bytesTransferred = receivedBytes,
                totalBytes = totalExpectedBytes.coerceAtLeast(receivedBytes)
            )

            val bootstrap = TransferArchiveSerializer.deserializeBootstrap(bootstrapRaw)
            Log.i(TAG, "RX-HOST($chosenChannel): Bootstrap decrypted, chats=${bootstrap.chatSkeletons.size}, contacts=${bootstrap.contacts.size}")
            isImportingOfflineBootstrap = true
            try {
                onLoginWithBundle(bootstrap.bundle).getOrThrow()

                val vault = KeystoreVault(appCtx)
                if (certJson != null) {
                    vault.savePendingOfflineCertJson(certJson.toString())
                }
                if (delegationJson != null) {
                    vault.saveDelegationCertJson(delegationJson.toString())
                }
                StreamedTransferManager.applyBootstrapImmediate(appCtx, bootstrap)
                MultiAccountStore.syncCurrentIdentity(appCtx)
            } finally {
                isImportingOfflineBootstrap = false
            }
            Log.i(TAG, "RX-HOST($chosenChannel): Bootstrap applied, sending ACK_BOOTSTRAP")

            channel.writeAck(LocalHotspotP2pTransport.ACK_BOOTSTRAP)

            var chunkSeq = 0L
            var importedMsgCount = 0
            while (true) {
                val frame = channel.readFrame() ?: break
                if (frame.isEmpty()) break
                receivedBytes += frame.size
                val elapsedSec = ((System.currentTimeMillis() - startMs).coerceAtLeast(1L)) / 1000f
                val speedMb = (receivedBytes / (1024f * 1024f)) / elapsedSec
                _receiverProgress.value = OfflineTransferProgress(
                    stage = OfflineTransferStage.TRANSFERRING,
                    channelKind = chosenChannel,
                    bytesTransferred = receivedBytes,
                    totalBytes = totalExpectedBytes.coerceAtLeast(receivedBytes),
                    mbPerSec = speedMb
                )
                if (streamKeyB64.isNotBlank() && frame.size > 1) {
                    val typeByte = frame[0].toInt()
                    val kind = if (typeByte == 2) "MEDIA_PART" else "CHAT_BATCH"
                    val cipherB64 = Base64.getEncoder().encodeToString(frame.copyOfRange(1, frame.size))
                    val rawChunk = runCatching {
                        TransferArchiveSerializer.decryptStreamChunk(
                            streamKeyB64 = streamKeyB64,
                            sessionId = streamSessionId,
                            seq = chunkSeq,
                            kind = kind,
                            encryptedB64 = cipherB64
                        )
                    }.getOrNull()
                    chunkSeq++
                    if (rawChunk != null) {
                        if (typeByte == 1) {
                            val (chatId, _, msgs) = TransferArchiveSerializer.deserializeChatBatchPayload(rawChunk)
                            val sanitized = msgs.map { it.copy(forwardedFrom = null) }
                            if (chatId.isNotBlank() && sanitized.isNotEmpty()) {
                                ChatsDbDao.upsertMessagesBatch(chatId, sanitized)
                                ChatsDbDao.notifyChatUpdated(chatId)
                                ChatsDbDao.notifyChatMetaUpdated()
                                importedMsgCount += sanitized.size
                            }
                        } else if (typeByte == 2) {
                            val part = TransferArchiveSerializer.deserializeMediaPartPayload(rawChunk)
                            if (part.fileId.isNotBlank()) {
                                val partFile = File(rxDir, "${part.fileId}.part")
                                if (part.partIndex == 0 && partFile.exists()) {
                                    partFile.delete()
                                }
                                FileOutputStream(partFile, part.partIndex > 0).use { fos ->
                                    fos.write(part.data)
                                }
                                if (part.partIndex >= part.totalParts - 1) {
                                    partFile.inputStream().use { fis ->
                                        MediaVaultManager.encryptAndStore(
                                            context = appCtx,
                                            chatId = part.chatId.ifBlank { "default" },
                                            category = part.category,
                                            source = fis,
                                            mimeType = part.mimeType,
                                            durationMs = part.durationMs,
                                            fileId = part.fileId
                                        )
                                    }
                                    partFile.delete()
                                    if (part.chatId == "__profile_avatar__" && bootstrap.profileAvatarsJson.isNotBlank()) {
                                        ProfileAvatarStore.importRawJsonAndReload(appCtx, bootstrap.profileAvatarsJson)
                                    } else if (part.chatId.isNotBlank()) {
                                        ChatsDbDao.notifyChatUpdated(part.chatId)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            runCatching { channel.writeAck(LocalHotspotP2pTransport.ACK_DONE) }
            Log.i(TAG, "RX-HOST($chosenChannel): Transfer DONE bytes=$receivedBytes msgs=$importedMsgCount")
            ChatsDbDao.notifyChatMetaUpdated()
            MultiAccountStore.notifySessionChanged()
            _receiverProgress.value = OfflineTransferProgress(
                stage = OfflineTransferStage.DONE,
                channelKind = chosenChannel,
                bytesTransferred = receivedBytes,
                totalBytes = receivedBytes
            )
            scope.launch { activatePendingOfflineCertIfNeeded(appCtx) }
            val doneMsg = if (LanguageSettingsStore.language.value == AppLanguage.RU) {
                "Чаты и медиа перенесены оффлайн"
            } else {
                "Chats & media imported offline"
            }
            AnonToastController.show(doneMsg)
            withContext(Dispatchers.Main) { onCompleted() }
            Result.success(Unit)
        } catch (t: Throwable) {
            Log.e(TAG, "RX-HOST($chosenChannel): Connect Master failed", t)
            _receiverProgress.value = OfflineTransferProgress(
                stage = OfflineTransferStage.ERROR,
                channelKind = chosenChannel,
                errorMessage = t.message ?: "offline_connect_master_failed"
            )
            Result.failure(t)
        } finally {
            runCatching { rxDir.deleteRecursively() }
            wifiTransport.close()
            btTransport.close()
        }
    }

    private fun readFullChunk(input: InputStream, buf: ByteArray): Int {
        var total = 0
        while (total < buf.size) {
            val n = input.read(buf, total, buf.size - total)
            if (n < 0) break
            total += n
        }
        return total
    }

    /**
     * Автоматически активирует ожидающий `OfflineDeviceCert` на сервере при выходе в сеть.
     * Если Master успел отозвать устройство заранее (`403 device_revoked`), возвращает `"device_revoked"`.
     */
    suspend fun activatePendingOfflineCertIfNeeded(context: Context): String? = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val vault = KeystoreVault(appCtx)
        val rawCert = vault.loadPendingOfflineCertJson() ?: return@withContext null
        val cert = runCatching { OfflineDeviceCert.fromJson(JSONObject(rawCert)) }.getOrNull() ?: return@withContext null
        val deviceSeedHex = vault.loadDeviceSeedHex() ?: return@withContext null

        val nonce = AuthRemoteApi.fetchChallenge(appCtx, cert.publicId, "activate_offline_cert").getOrNull()
            ?: return@withContext null
        val nonceSigHex = OfflineCertSigner.signActivationChallenge(
            deviceSeedHex = deviceSeedHex,
            publicId = cert.publicId,
            deviceIdHex = cert.deviceIdHex,
            nonce = nonce
        )

        val res = AuthRemoteApi.activateOfflineCert(
            context = appCtx,
            cert = cert,
            nonce = nonce,
            deviceNonceEd25519Hex = nonceSigHex
        )
        res.fold(
            onSuccess = {
                vault.clearPendingOfflineCertJson()
                "activated"
            },
            onFailure = { err ->
                val msg = err.message.orEmpty()
                if (msg.contains("device_revoked", ignoreCase = true) ||
                    msg.contains("parent_device_revoked", ignoreCase = true)
                ) {
                    "device_revoked"
                } else {
                    null
                }
            }
        )
    }

    /**
     * Досылает на сервер отложенные оффлайн-отзывы устройств (`PendingRevocations`) с Master.
     */
    suspend fun flushPendingRevocationsIfNeeded(context: Context) = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val vault = KeystoreVault(appCtx)
        if (!vault.isMasterDevice()) return@withContext
        OfflineIssuedDevicesStore.ensureLoaded(appCtx)
        val pending = OfflineIssuedDevicesStore.pendingRevocations.value
        for (devId in pending.toList()) {
            val res = DeviceLinkCoordinator.revokeLinkedDevice(appCtx, devId)
            if (res.isSuccess) {
                OfflineIssuedDevicesStore.markOfflineRevocationConfirmed(appCtx, devId)
            }
        }
        val pendingHistDel = OfflineIssuedDevicesStore.pendingHistoryDeletes.value
        if (pendingHistDel.isNotEmpty()) {
            val delRes = DeviceLinkCoordinator.deleteRevokedSessionHistory(appCtx, pendingHistDel)
            if (delRes.isSuccess) {
                OfflineIssuedDevicesStore.clearPendingHistoryDeletes(appCtx, pendingHistDel)
            }
        }
    }
}
