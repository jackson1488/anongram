package com.anongram.app.features.nearby.data

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.ParcelUuid
import com.anongram.app.core.permissions.PermissionUtils
import com.anongram.app.features.nearby.domain.NearbyContactPacket
import com.anongram.app.features.nearby.domain.NearbyDiscoveredPeer
import com.anongram.app.features.nearby.domain.NearbyTransportKind
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Нативный BLE-транспорт обмена контактами с чанковой передачей реальных аватаров (128x128 JPEG ~2–5 КБ),
 * фоновой предзагрузкой превью при появлении пира рядом и Classic Bluetooth RFCOMM фолбэком:
 * - В эфире транслируется только случайный 6-символьный эфемерный beacon (без постоянного ключа);
 * - При обнаружении соседа выполняется лёгкий `REQ_PEEK` (имя/монограмма + реальная аватарка, без SAS-окна);
 * - Полный обмен (`REQ_FULL` / чанки с `masterVkHex`, `bio`) вызывает взаимное подтверждение по 4-значному SAS-коду.
 */
@SuppressLint("MissingPermission")
class BleNearbyTransport(
    context: Context,
    initialLocalPacket: NearbyContactPacket,
    private val onIncomingPacket: (NearbyDiscoveredPeer, NearbyContactPacket) -> Unit
) {
    private val appContext = context.applicationContext
    private val bluetoothManager = appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val adapter: BluetoothAdapter? get() = bluetoothManager?.adapter
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var localPacket: NearbyContactPacket = initialLocalPacket

    private val localBeacon: String get() = localPacket.sessionNonce.take(6).uppercase()

    private val peersMap = ConcurrentHashMap<String, NearbyDiscoveredPeer>()
    private val _peers = MutableStateFlow<List<NearbyDiscoveredPeer>>(emptyList())
    val peers: StateFlow<List<NearbyDiscoveredPeer>> = _peers.asStateFlow()

    private val _isBluetoothEnabled = MutableStateFlow(adapter?.isEnabled == true)
    val isBluetoothEnabled: StateFlow<Boolean> = _isBluetoothEnabled.asStateFlow()

    private val _isBleAdvertisingSupported = MutableStateFlow(true)
    val isBleAdvertisingSupported: StateFlow<Boolean> = _isBleAdvertisingSupported.asStateFlow()

    private val started = AtomicBoolean(false)
    private var advertiser: BluetoothLeAdvertiser? = null
    private var scanner: BluetoothLeScanner? = null
    private var gattServer: BluetoothGattServer? = null
    private var advertiseCallback: AdvertiseCallback? = null
    private var scanCallback: ScanCallback? = null
    private var rfcommServerSocket: BluetoothServerSocket? = null
    private var rfcommJob: Job? = null

    private val incomingWriteBuffers = ConcurrentHashMap<String, ByteArray>()
    private val chunkAssemblers = ConcurrentHashMap<String, ChunkAssembler>()
    private val clientMtuMap = ConcurrentHashMap<String, Int>()
    private val deviceLocks = ConcurrentHashMap<String, Mutex>()
    private val notifyQueueLock = Mutex()
    private val peekedAddrs = ConcurrentHashMap.newKeySet<String>()

    private fun lockForAddress(addr: String): Mutex =
        deviceLocks.getOrPut(addr.uppercase()) { Mutex() }

    @Volatile
    private var activeNotifyDeferred: CompletableDeferred<Boolean>? = null

    fun updateLocalPacket(packet: NearbyContactPacket) {
        localPacket = packet
    }

    fun currentBeaconCode(): String = localBeacon

    fun getLocalBtMacHint(): String? = runCatching {
        val raw = adapter?.address?.trim().orEmpty()
        if (raw.isNotBlank() && raw != "02:00:00:00:00:00" && BluetoothAdapter.checkBluetoothAddress(raw)) raw else null
    }.getOrNull()

    fun refreshAdapterState() {
        _isBluetoothEnabled.value = adapter?.isEnabled == true
    }

    fun start(): Boolean {
        refreshAdapterState()
        val bt = adapter
        if (bt == null || !bt.isEnabled || !PermissionUtils.hasNearbyBluetoothPermissions(appContext)) {
            return false
        }
        if (!started.compareAndSet(false, true)) return true

        startGattServer()
        val advStarted = startAdvertising(bt)
        _isBleAdvertisingSupported.value = advStarted
        startRfcommFallback(bt)
        startScanning(bt)
        return true
    }

    fun stop() {
        if (!started.compareAndSet(true, false)) return
        rfcommJob?.cancel()
        rfcommJob = null
        runCatching { rfcommServerSocket?.close() }
        rfcommServerSocket = null

        if (PermissionUtils.hasNearbyBluetoothPermissions(appContext)) {
            advertiseCallback?.let { cb -> runCatching { advertiser?.stopAdvertising(cb) } }
            scanCallback?.let { cb -> runCatching { scanner?.stopScan(cb) } }
            runCatching { gattServer?.close() }
        }
        advertiseCallback = null
        scanCallback = null
        gattServer = null
        incomingWriteBuffers.clear()
        chunkAssemblers.clear()
        clientMtuMap.clear()
        peekedAddrs.clear()
        peersMap.clear()
        _peers.value = emptyList()
    }

    private fun startGattServer() {
        val mgr = bluetoothManager ?: return
        var notifyCharacteristic: BluetoothGattCharacteristic? = null

        val callback = object : BluetoothGattServerCallback() {
            override fun onMtuChanged(device: BluetoothDevice, mtu: Int) {
                clientMtuMap[device.address] = mtu
            }

            override fun onNotificationSent(device: BluetoothDevice, status: Int) {
                activeNotifyDeferred?.complete(status == BluetoothGatt.GATT_SUCCESS)
            }

            override fun onDescriptorWriteRequest(
                device: BluetoothDevice,
                requestId: Int,
                descriptor: BluetoothGattDescriptor,
                preparedWrite: Boolean,
                responseNeeded: Boolean,
                offset: Int,
                value: ByteArray?
            ) {
                if (responseNeeded) {
                    gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value)
                }
            }

            override fun onCharacteristicReadRequest(
                device: BluetoothDevice,
                requestId: Int,
                offset: Int,
                characteristic: BluetoothGattCharacteristic
            ) {
                if (characteristic.uuid == CHAR_EXCHANGE_UUID) {
                    val bytes = localPacket.toPreviewCopy().toJsonLine().toByteArray(Charsets.UTF_8)
                    val slice = if (offset >= bytes.size) ByteArray(0)
                    else bytes.copyOfRange(offset, bytes.size)
                    gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, slice)
                } else {
                    gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_FAILURE, offset, null)
                }
            }

            override fun onCharacteristicWriteRequest(
                device: BluetoothDevice,
                requestId: Int,
                characteristic: BluetoothGattCharacteristic,
                preparedWrite: Boolean,
                responseNeeded: Boolean,
                offset: Int,
                value: ByteArray?
            ) {
                if (characteristic.uuid != CHAR_EXCHANGE_UUID || value == null) {
                    if (responseNeeded) {
                        gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_FAILURE, offset, null)
                    }
                    return
                }
                val addr = device.address
                val combined = if (preparedWrite) {
                    val prev = incomingWriteBuffers[addr] ?: ByteArray(0)
                    (prev + value).also { incomingWriteBuffers[addr] = it }
                } else {
                    value
                }
                if (responseNeeded) {
                    gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value)
                }
                if (!preparedWrite) {
                    val msg = String(combined, Charsets.UTF_8)
                    handleServerIncomingMessage(device, notifyCharacteristic, msg)
                }
            }

            override fun onExecuteWrite(device: BluetoothDevice, requestId: Int, execute: Boolean) {
                val addr = device.address
                val data = incomingWriteBuffers.remove(addr)
                gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null)
                if (execute && data != null) {
                    handleServerIncomingMessage(device, notifyCharacteristic, String(data, Charsets.UTF_8))
                }
            }
        }

        gattServer = runCatching {
            mgr.openGattServer(appContext, callback)?.also { server ->
                val service = BluetoothGattService(SERVICE_UUID, BluetoothGattService.SERVICE_TYPE_PRIMARY)
                val ch = BluetoothGattCharacteristic(
                    CHAR_EXCHANGE_UUID,
                    BluetoothGattCharacteristic.PROPERTY_READ or
                        BluetoothGattCharacteristic.PROPERTY_WRITE or
                        BluetoothGattCharacteristic.PROPERTY_NOTIFY,
                    BluetoothGattCharacteristic.PERMISSION_READ or BluetoothGattCharacteristic.PERMISSION_WRITE
                )
                val cccd = BluetoothGattDescriptor(
                    CCCD_UUID,
                    BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE
                )
                ch.addDescriptor(cccd)
                notifyCharacteristic = ch
                service.addCharacteristic(ch)
                server.addService(service)
            }
        }.getOrNull()
    }

    private fun handleServerIncomingMessage(
        device: BluetoothDevice,
        ch: BluetoothGattCharacteristic?,
        rawMsg: String
    ) {
        val addr = device.address
        val trimmed = rawMsg.trim()
        if (trimmed == CMD_REQ_PEEK) {
            scope.launch {
                val pktJson = localPacket.toPreviewCopy().toJsonLine()
                pushServerPayloadViaNotify(device, ch, pktJson)
            }
            return
        }
        if (trimmed == CMD_REQ_FULL) {
            scope.launch {
                val knownPk = peersMap["ble_$addr"]?.previewPkHex.orEmpty()
                val pktJson = (if (knownPk.isNotBlank()) localPacket.filteredForPeer(appContext, knownPk) else localPacket).toJsonLine()
                pushServerPayloadViaNotify(device, ch, pktJson)
            }
            return
        }

        val assembled = acceptFrame("srv_$addr", trimmed) ?: return
        val parsed = NearbyContactPacket.parseJsonOrNull(assembled) ?: return
        val beacon = parsed.sessionNonce.take(6).uppercase()
        val existingPeer = peersMap["ble_$addr"]
        val updatedPeer = NearbyDiscoveredPeer(
            id = "ble_$addr",
            beaconCode = beacon,
            label = parsed.displayName.ifBlank { existingPeer?.label ?: "Bluetooth • $beacon" },
            transport = NearbyTransportKind.BLUETOOTH,
            bleAddress = addr,
            signalDbm = existingPeer?.signalDbm,
            previewName = parsed.displayName.takeIf { it.isNotBlank() },
            previewHandle = parsed.handle,
            previewAvatarSpec = parsed.avatarSpec,
            previewBio = parsed.bio,
            previewPkHex = parsed.pkHex
        )
        peersMap[updatedPeer.id] = updatedPeer
        _peers.value = peersMap.values.toList()
        if (!parsed.isPreviewOnly) {
            onIncomingPacket(updatedPeer, parsed)
        }
    }

    private suspend fun pushServerPayloadViaNotify(
        device: BluetoothDevice,
        ch: BluetoothGattCharacteristic?,
        payload: String
    ) {
        val server = gattServer ?: return
        val characteristic = ch ?: return
        val mtu = (clientMtuMap[device.address] ?: 185).coerceAtLeast(120)
        val chunkLimit = (mtu - 28).coerceIn(80, 420)
        val chunks = NearbyContactPacket.splitChunks(payload, chunkLimit)
        notifyQueueLock.withLock {
            for (chunk in chunks) {
                val bytes = chunk.toByteArray(Charsets.UTF_8)
                val waitAck = CompletableDeferred<Boolean>()
                activeNotifyDeferred = waitAck
                val ok = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    server.notifyCharacteristicChanged(device, characteristic, false, bytes) ==
                        android.bluetooth.BluetoothStatusCodes.SUCCESS
                } else {
                    @Suppress("DEPRECATION")
                    characteristic.value = bytes
                    @Suppress("DEPRECATION")
                    server.notifyCharacteristicChanged(device, characteristic, false)
                }
                if (ok) {
                    withTimeoutOrNull(260L) { waitAck.await() }
                }
                activeNotifyDeferred = null
            }
        }
    }

    private fun acceptFrame(channelKey: String, msg: String): String? {
        if (msg.startsWith("{") && msg.endsWith("}")) {
            chunkAssemblers.remove(channelKey)
            return msg
        }
        if (!msg.startsWith("AGF|")) return null
        val parts = msg.split("|", limit = 4)
        if (parts.size != 4) return null
        val idx = parts[1].toIntOrNull() ?: return null
        val total = parts[2].toIntOrNull() ?: return null
        if (total <= 0 || total > 256 || idx !in 0 until total) return null
        val asm = chunkAssemblers.getOrPut(channelKey) { ChunkAssembler(total) }
        if (asm.total != total) {
            chunkAssemblers[channelKey] = ChunkAssembler(total).also { it.put(idx, parts[3]) }
            return null
        }
        val completed = asm.put(idx, parts[3])
        if (completed != null) {
            chunkAssemblers.remove(channelKey)
        }
        return completed
    }

    private class ChunkAssembler(val total: Int) {
        private val slots = arrayOfNulls<String>(total)
        private var received = 0

        @Synchronized
        fun put(index: Int, chunk: String): String? {
            if (slots[index] == null) {
                slots[index] = chunk
                received++
            }
            if (received < total) return null
            return buildString {
                for (i in 0 until total) append(slots[i].orEmpty())
            }
        }
    }

    private fun startAdvertising(bt: BluetoothAdapter): Boolean {
        val adv = bt.bluetoothLeAdvertiser ?: return false
        advertiser = adv
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
            .setConnectable(true)
            .build()
        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .addServiceUuid(ParcelUuid(SERVICE_UUID))
            .addServiceData(ParcelUuid(SERVICE_UUID), localBeacon.toByteArray(Charsets.UTF_8))
            .build()
        val cb = object : AdvertiseCallback() {}
        advertiseCallback = cb
        return runCatching {
            adv.startAdvertising(settings, data, cb)
            true
        }.getOrDefault(false)
    }

    private fun startRfcommFallback(bt: BluetoothAdapter) {
        rfcommJob?.cancel()
        rfcommJob = scope.launch {
            val serverSock = runCatching {
                bt.listenUsingInsecureRfcommWithServiceRecord("AnonGramNearby", SERVICE_UUID)
            }.getOrNull() ?: return@launch
            rfcommServerSocket = serverSock
            while (started.get()) {
                val sock = runCatching { serverSock.accept() }.getOrNull() ?: break
                launch {
                    runCatching {
                        sock.use { s ->
                            val reader = BufferedReader(InputStreamReader(s.inputStream, Charsets.UTF_8))
                            val writer = BufferedWriter(OutputStreamWriter(s.outputStream, Charsets.UTF_8))
                            val line = reader.readLine() ?: return@runCatching
                            if (line.trim() == CMD_REQ_PEEK) {
                                writer.write(localPacket.toPreviewCopy().toJsonLine())
                                writer.write("\n")
                                writer.flush()
                                return@runCatching
                            }
                            val remote = NearbyContactPacket.parseJsonOrNull(line) ?: return@runCatching
                            writer.write(localPacket.toJsonLine())
                            writer.write("\n")
                            writer.flush()
                            val addr = s.remoteDevice?.address ?: remote.sessionNonce.take(6)
                            val beacon = remote.sessionNonce.take(6).uppercase()
                            val peer = NearbyDiscoveredPeer(
                                id = "ble_$addr",
                                beaconCode = beacon,
                                label = remote.displayName.ifBlank { "Bluetooth • $beacon" },
                                transport = NearbyTransportKind.BLUETOOTH,
                                bleAddress = addr,
                                previewName = remote.displayName.takeIf { it.isNotBlank() },
                                previewHandle = remote.handle,
                                previewAvatarSpec = remote.avatarSpec,
                                previewBio = remote.bio,
                                previewPkHex = remote.pkHex
                            )
                            onIncomingPacket(peer, remote)
                        }
                    }
                }
            }
        }
    }

    private fun startScanning(bt: BluetoothAdapter) {
        val sc = bt.bluetoothLeScanner ?: return
        scanner = sc
        val filter = ScanFilter.Builder()
            .setServiceUuid(ParcelUuid(SERVICE_UUID))
            .build()
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val device = result.device ?: return
                val addr = device.address ?: return
                val rawData = result.scanRecord?.getServiceData(ParcelUuid(SERVICE_UUID))
                val beacon = rawData?.let { String(it, Charsets.UTF_8) }
                    ?.take(6)?.uppercase()
                    ?: addr.replace(":", "").takeLast(6)
                if (beacon == localBeacon) return
                val existing = peersMap["ble_$addr"]
                val peer = (existing ?: NearbyDiscoveredPeer(
                    id = "ble_$addr",
                    beaconCode = beacon,
                    label = "Bluetooth • $beacon",
                    transport = NearbyTransportKind.BLUETOOTH,
                    bleAddress = addr
                )).copy(signalDbm = result.rssi)
                peersMap[peer.id] = peer
                _peers.value = peersMap.values.toList()

                if (existing?.previewPkHex == null && peekedAddrs.add(addr)) {
                    scope.launch {
                        val res = lockForAddress(addr).withLock {
                            runGattSession(peer, isPeekOnly = true)
                        }
                        val pkt = res.getOrNull()
                        if (pkt != null) {
                            peersMap[peer.id]?.let { cur ->
                                peersMap[peer.id] = cur.copy(
                                    label = pkt.displayName.ifBlank { cur.label },
                                    previewName = pkt.displayName.takeIf { it.isNotBlank() },
                                    previewHandle = pkt.handle,
                                    previewAvatarSpec = pkt.avatarSpec,
                                    previewPkHex = pkt.pkHex
                                )
                                _peers.value = peersMap.values.toList()
                            }
                        } else {
                            delay(900L)
                            peekedAddrs.remove(addr)
                        }
                    }
                }
            }
        }
        scanCallback = cb
        runCatching { sc.startScan(listOf(filter), settings, cb) }
    }

    suspend fun connectAndExchange(peer: NearbyDiscoveredPeer): Result<NearbyContactPacket> {
        val addr = peer.bleAddress ?: return Result.failure(IllegalArgumentException("Missing BLE address"))
        return lockForAddress(addr).withLock {
            val first = runGattSession(peer, isPeekOnly = false)
            if (first.isSuccess) return@withLock first
            delay(250L)
            runGattSession(peer, isPeekOnly = false)
        }
    }

    /**
     * Прямое подключение по Bluetooth (BLE GATT по beaconCode или Classic RFCOMM по MAC-подсказке из QR).
     * Если Bluetooth отклонён/недоступен или устройство не найдено — возвращает failure, чтобы вызывающий код
     * откатился на обычную оффлайн-карточку контакта без Bluetooth.
     */
    suspend fun connectByBeaconOrMac(
        beaconCode: String,
        btMac: String? = null
    ): Result<NearbyContactPacket> {
        val bt = adapter
        if (bt == null || !bt.isEnabled || !PermissionUtils.hasNearbyBluetoothPermissions(appContext)) {
            return Result.failure(IllegalStateException("Bluetooth unavailable or declined"))
        }
        if (!started.get()) {
            start()
        }
        val cleanBeacon = beaconCode.trim().uppercase()
        val cleanMac = btMac?.trim()?.takeIf {
            it.isNotBlank() && it != "02:00:00:00:00:00" && BluetoothAdapter.checkBluetoothAddress(it)
        }

        var matched: NearbyDiscoveredPeer? = null
        val deadline = System.currentTimeMillis() + 2_800L
        while (System.currentTimeMillis() < deadline) {
            matched = peersMap.values.firstOrNull { peer ->
                (cleanBeacon.isNotBlank() && peer.beaconCode.equals(cleanBeacon, ignoreCase = true)) ||
                    (!cleanMac.isNullOrBlank() && peer.bleAddress.equals(cleanMac, ignoreCase = true))
            }
            if (matched != null) break
            delay(200L)
        }

        if (matched != null) {
            val gattRes = runGattSession(matched, isPeekOnly = false)
            if (gattRes.isSuccess) return gattRes
        }

        if (!cleanMac.isNullOrBlank()) {
            val rfcommRes = connectViaRfcomm(bt, cleanMac)
            if (rfcommRes.isSuccess) return rfcommRes
        }
        return Result.failure(IllegalStateException("Bluetooth QR peer not reachable"))
    }

    private suspend fun connectViaRfcomm(
        bt: BluetoothAdapter,
        mac: String
    ): Result<NearbyContactPacket> = withContext(Dispatchers.IO) {
        withTimeoutOrNull(5_000L) {
            runCatching {
                val device = bt.getRemoteDevice(mac)
                val sock = device.createInsecureRfcommSocketToServiceRecord(SERVICE_UUID)
                sock.use { s ->
                    s.connect()
                    val writer = BufferedWriter(OutputStreamWriter(s.outputStream, Charsets.UTF_8))
                    writer.write(localPacket.toJsonLine())
                    writer.write("\n")
                    writer.flush()
                    val reader = BufferedReader(InputStreamReader(s.inputStream, Charsets.UTF_8))
                    val line = reader.readLine() ?: error("Empty RFCOMM response")
                    NearbyContactPacket.parseJsonOrNull(line) ?: error("Invalid RFCOMM contact packet")
                }
            }
        } ?: Result.failure(IllegalStateException("RFCOMM timeout"))
    }

    private suspend fun runGattSession(
        peer: NearbyDiscoveredPeer,
        isPeekOnly: Boolean
    ): Result<NearbyContactPacket> {
        val addr = peer.bleAddress ?: return Result.failure(IllegalArgumentException("Missing BLE address"))
        val bt = adapter ?: return Result.failure(IllegalStateException("Bluetooth unavailable"))
        if (!bt.isEnabled) return Result.failure(IllegalStateException("Bluetooth disabled"))
        val device = runCatching { bt.getRemoteDevice(addr) }.getOrNull()
            ?: return Result.failure(IllegalArgumentException("Device not found"))

        val incomingDeferred = CompletableDeferred<Result<NearbyContactPacket>>()
        var writeDeferred: CompletableDeferred<Boolean>? = null
        var activeMtu = 185
        var gattRef: BluetoothGatt? = null

        val cb = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                if (status != BluetoothGatt.GATT_SUCCESS && newState != BluetoothProfile.STATE_CONNECTED) {
                    if (!incomingDeferred.isCompleted) {
                        incomingDeferred.complete(Result.failure(IllegalStateException("BLE connect failed ($status)")))
                    }
                    return
                }
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    runCatching { gatt.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH) }
                    gatt.requestMtu(512)
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED && !incomingDeferred.isCompleted) {
                    incomingDeferred.complete(Result.failure(IllegalStateException("Disconnected")))
                }
            }

            override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
                activeMtu = mtu.coerceAtLeast(64)
                gatt.discoverServices()
            }

            override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    incomingDeferred.complete(Result.failure(IllegalStateException("BLE services failed ($status)")))
                    return
                }
                val ch = gatt.getService(SERVICE_UUID)?.getCharacteristic(CHAR_EXCHANGE_UUID)
                if (ch == null) {
                    incomingDeferred.complete(Result.failure(IllegalStateException("AnonGram service not found")))
                    return
                }
                gatt.setCharacteristicNotification(ch, true)
                val cccd = ch.getDescriptor(CCCD_UUID)
                if (cccd != null) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        gatt.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                    } else {
                        @Suppress("DEPRECATION")
                        cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                        @Suppress("DEPRECATION")
                        gatt.writeDescriptor(cccd)
                    }
                } else {
                    startCommandFlow(gatt, ch)
                }
            }

            override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
                val ch = descriptor.characteristic
                startCommandFlow(gatt, ch)
            }

            private fun startCommandFlow(gatt: BluetoothGatt, ch: BluetoothGattCharacteristic) {
                scope.launch {
                    val cmd = if (isPeekOnly) CMD_REQ_PEEK else CMD_REQ_FULL
                    sendChunkedClientWrite(gatt, ch, cmd)
                    if (!isPeekOnly) {
                        val outPkt = peer.previewPkHex?.takeIf { it.isNotBlank() }?.let { pk ->
                            localPacket.filteredForPeer(appContext, pk)
                        } ?: localPacket
                        val localJson = outPkt.toJsonLine()
                        val chunkLimit = (activeMtu - 28).coerceIn(80, 420)
                        for (frame in NearbyContactPacket.splitChunks(localJson, chunkLimit)) {
                            sendChunkedClientWrite(gatt, ch, frame)
                        }
                    }
                }
            }

            private suspend fun sendChunkedClientWrite(
                gatt: BluetoothGatt,
                ch: BluetoothGattCharacteristic,
                text: String
            ): Boolean {
                val bytes = text.toByteArray(Charsets.UTF_8)
                val waitWrite = CompletableDeferred<Boolean>()
                writeDeferred = waitWrite
                val issued = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    gatt.writeCharacteristic(ch, bytes, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) ==
                        android.bluetooth.BluetoothStatusCodes.SUCCESS
                } else {
                    @Suppress("DEPRECATION")
                    ch.value = bytes
                    @Suppress("DEPRECATION")
                    ch.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                    @Suppress("DEPRECATION")
                    gatt.writeCharacteristic(ch)
                }
                if (!issued) {
                    writeDeferred = null
                    return false
                }
                val ok = withTimeoutOrNull(1800L) { waitWrite.await() } ?: false
                writeDeferred = null
                return ok
            }

            override fun onCharacteristicWrite(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                status: Int
            ) {
                writeDeferred?.complete(status == BluetoothGatt.GATT_SUCCESS)
            }

            @Suppress("DEPRECATION")
            override fun onCharacteristicChanged(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic
            ) {
                handleNotify(characteristic.value)
            }

            override fun onCharacteristicChanged(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                value: ByteArray
            ) {
                handleNotify(value)
            }

            private fun handleNotify(bytes: ByteArray?) {
                if (bytes == null || incomingDeferred.isCompleted) return
                val text = String(bytes, Charsets.UTF_8)
                val assembled = acceptFrame("cli_${addr}_${isPeekOnly}", text) ?: return
                val parsed = NearbyContactPacket.parseJsonOrNull(assembled)
                if (parsed != null) {
                    incomingDeferred.complete(Result.success(parsed))
                } else {
                    incomingDeferred.complete(Result.failure(IllegalStateException("Invalid peer BLE packet")))
                }
            }
        }

        val timeoutMs = if (isPeekOnly) 4_800L else 9_000L
        gattRef = device.connectGatt(appContext, false, cb, BluetoothDevice.TRANSPORT_LE)
        return try {
            withTimeoutOrNull(timeoutMs) { incomingDeferred.await() }
                ?: Result.failure(IllegalStateException("BLE exchange timeout"))
        } finally {
            runCatching { gattRef?.disconnect() }
            runCatching { gattRef?.close() }
        }
    }

    companion object {
        val SERVICE_UUID: UUID = UUID.fromString("0000A901-0000-1000-8000-00805F9B34FB")
        val CHAR_EXCHANGE_UUID: UUID = UUID.fromString("0000A902-0000-1000-8000-00805F9B34FB")
        val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805F9B34FB")
        private const val CMD_REQ_PEEK = "AG_REQ_PEEK"
        private const val CMD_REQ_FULL = "AG_REQ_FULL"
    }
}
