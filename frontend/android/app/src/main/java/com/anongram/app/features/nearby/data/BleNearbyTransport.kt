package com.anongram.app.features.nearby.data

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Нативный BLE-транспорт обмена контактами (Advertise + Scan + GATT) без Google Play Services:
 * - Рекламирует только [SERVICE_UUID] + 6-символьный эфемерный beacon (постоянный pk не светится в эфире);
 * - Обмен [NearbyContactPacket] происходит через защищённое чтение/запись характеристики [CHAR_EXCHANGE_UUID].
 */
@SuppressLint("MissingPermission")
class BleNearbyTransport(
    context: Context,
    private val localPacket: NearbyContactPacket,
    private val onIncomingPacket: (NearbyDiscoveredPeer, NearbyContactPacket) -> Unit
) {
    private val appContext = context.applicationContext
    private val bluetoothManager = appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val adapter: BluetoothAdapter? get() = bluetoothManager?.adapter

    private val localBeacon = localPacket.sessionNonce.take(6).uppercase()
    private val localBytes = localPacket.toJsonLine().toByteArray(Charsets.UTF_8)

    private val peersMap = ConcurrentHashMap<String, NearbyDiscoveredPeer>()
    private val _peers = MutableStateFlow<List<NearbyDiscoveredPeer>>(emptyList())
    val peers: StateFlow<List<NearbyDiscoveredPeer>> = _peers.asStateFlow()

    private val _isBluetoothEnabled = MutableStateFlow(adapter?.isEnabled == true)
    val isBluetoothEnabled: StateFlow<Boolean> = _isBluetoothEnabled.asStateFlow()

    private val started = AtomicBoolean(false)
    private var advertiser: BluetoothLeAdvertiser? = null
    private var scanner: BluetoothLeScanner? = null
    private var gattServer: BluetoothGattServer? = null
    private var advertiseCallback: AdvertiseCallback? = null
    private var scanCallback: ScanCallback? = null
    private val incomingWriteBuffers = ConcurrentHashMap<String, ByteArray>()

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
        startAdvertising(bt)
        startScanning(bt)
        return true
    }

    fun stop() {
        if (!started.compareAndSet(true, false)) return
        if (PermissionUtils.hasNearbyBluetoothPermissions(appContext)) {
            advertiseCallback?.let { cb ->
                runCatching { advertiser?.stopAdvertising(cb) }
            }
            scanCallback?.let { cb ->
                runCatching { scanner?.stopScan(cb) }
            }
            runCatching { gattServer?.close() }
        }
        advertiseCallback = null
        scanCallback = null
        gattServer = null
        incomingWriteBuffers.clear()
        peersMap.clear()
        _peers.value = emptyList()
    }

    private fun startGattServer() {
        val mgr = bluetoothManager ?: return
        val callback = object : BluetoothGattServerCallback() {
            override fun onCharacteristicReadRequest(
                device: BluetoothDevice,
                requestId: Int,
                offset: Int,
                characteristic: BluetoothGattCharacteristic
            ) {
                if (characteristic.uuid == CHAR_EXCHANGE_UUID) {
                    val slice = if (offset >= localBytes.size) ByteArray(0)
                    else localBytes.copyOfRange(offset, localBytes.size)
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
                    val parsed = NearbyContactPacket.parseJsonOrNull(String(combined, Charsets.UTF_8))
                    if (parsed != null) {
                        val beacon = parsed.sessionNonce.take(6).uppercase()
                        onIncomingPacket(
                            NearbyDiscoveredPeer(
                                id = "ble_${addr}",
                                beaconCode = beacon,
                                label = parsed.displayName.ifBlank { "Bluetooth • $beacon" },
                                transport = NearbyTransportKind.BLUETOOTH,
                                bleAddress = addr
                            ),
                            parsed
                        )
                    }
                }
            }

            override fun onExecuteWrite(device: BluetoothDevice, requestId: Int, execute: Boolean) {
                val addr = device.address
                val data = incomingWriteBuffers.remove(addr)
                gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null)
                if (execute && data != null) {
                    val parsed = NearbyContactPacket.parseJsonOrNull(String(data, Charsets.UTF_8))
                    if (parsed != null) {
                        val beacon = parsed.sessionNonce.take(6).uppercase()
                        onIncomingPacket(
                            NearbyDiscoveredPeer(
                                id = "ble_${addr}",
                                beaconCode = beacon,
                                label = parsed.displayName.ifBlank { "Bluetooth • $beacon" },
                                transport = NearbyTransportKind.BLUETOOTH,
                                bleAddress = addr
                            ),
                            parsed
                        )
                    }
                }
            }
        }

        gattServer = runCatching {
            mgr.openGattServer(appContext, callback)?.also { server ->
                val service = BluetoothGattService(SERVICE_UUID, BluetoothGattService.SERVICE_TYPE_PRIMARY)
                val ch = BluetoothGattCharacteristic(
                    CHAR_EXCHANGE_UUID,
                    BluetoothGattCharacteristic.PROPERTY_READ or BluetoothGattCharacteristic.PROPERTY_WRITE,
                    BluetoothGattCharacteristic.PERMISSION_READ or BluetoothGattCharacteristic.PERMISSION_WRITE
                )
                service.addCharacteristic(ch)
                server.addService(service)
            }
        }.getOrNull()
    }

    private fun startAdvertising(bt: BluetoothAdapter) {
        val adv = bt.bluetoothLeAdvertiser ?: return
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
        runCatching { adv.startAdvertising(settings, data, cb) }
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
                val peer = NearbyDiscoveredPeer(
                    id = "ble_$addr",
                    beaconCode = beacon,
                    label = "Bluetooth • $beacon",
                    transport = NearbyTransportKind.BLUETOOTH,
                    bleAddress = addr,
                    signalDbm = result.rssi
                )
                peersMap[peer.id] = peer
                _peers.value = peersMap.values.toList()
            }
        }
        scanCallback = cb
        runCatching { sc.startScan(listOf(filter), settings, cb) }
    }

    suspend fun connectAndExchange(peer: NearbyDiscoveredPeer): Result<NearbyContactPacket> {
        val addr = peer.bleAddress ?: return Result.failure(IllegalArgumentException("Missing BLE address"))
        val bt = adapter ?: return Result.failure(IllegalStateException("Bluetooth unavailable"))
        if (!bt.isEnabled) return Result.failure(IllegalStateException("Bluetooth disabled"))
        val device = runCatching { bt.getRemoteDevice(addr) }.getOrNull()
            ?: return Result.failure(IllegalArgumentException("Device not found"))

        val deferred = CompletableDeferred<Result<NearbyContactPacket>>()
        var gattRef: BluetoothGatt? = null

        val cb = object : BluetoothGattCallback() {
            private var remotePacket: NearbyContactPacket? = null

            override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                if (status != BluetoothGatt.GATT_SUCCESS && newState != BluetoothProfile.STATE_CONNECTED) {
                    deferred.complete(Result.failure(IllegalStateException("BLE connect failed ($status)")))
                    return
                }
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    gatt.requestMtu(512)
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED && !deferred.isCompleted) {
                    deferred.complete(Result.failure(IllegalStateException("Disconnected")))
                }
            }

            override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
                gatt.discoverServices()
            }

            override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    deferred.complete(Result.failure(IllegalStateException("BLE services failed ($status)")))
                    return
                }
                val ch = gatt.getService(SERVICE_UUID)?.getCharacteristic(CHAR_EXCHANGE_UUID)
                if (ch == null) {
                    deferred.complete(Result.failure(IllegalStateException("AnonGram service not found")))
                    return
                }
                gatt.readCharacteristic(ch)
            }

            @Suppress("DEPRECATION")
            override fun onCharacteristicRead(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                status: Int
            ) {
                handleRead(gatt, characteristic, characteristic.value, status)
            }

            override fun onCharacteristicRead(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                value: ByteArray,
                status: Int
            ) {
                handleRead(gatt, characteristic, value, status)
            }

            @Suppress("DEPRECATION")
            private fun handleRead(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                value: ByteArray?,
                status: Int
            ) {
                if (status != BluetoothGatt.GATT_SUCCESS || value == null) {
                    deferred.complete(Result.failure(IllegalStateException("BLE read failed ($status)")))
                    return
                }
                val parsed = NearbyContactPacket.parseJsonOrNull(String(value, Charsets.UTF_8))
                if (parsed == null) {
                    deferred.complete(Result.failure(IllegalStateException("Invalid peer BLE packet")))
                    return
                }
                remotePacket = parsed
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    gatt.writeCharacteristic(
                        characteristic,
                        localBytes,
                        BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                    )
                } else {
                    characteristic.value = localBytes
                    characteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                    gatt.writeCharacteristic(characteristic)
                }
            }

            override fun onCharacteristicWrite(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                status: Int
            ) {
                val pkt = remotePacket
                if (status == BluetoothGatt.GATT_SUCCESS && pkt != null) {
                    deferred.complete(Result.success(pkt))
                } else {
                    deferred.complete(Result.failure(IllegalStateException("BLE write failed ($status)")))
                }
            }
        }

        gattRef = device.connectGatt(appContext, false, cb, BluetoothDevice.TRANSPORT_LE)
        return try {
            withTimeoutOrNull(9_000L) { deferred.await() }
                ?: Result.failure(IllegalStateException("BLE exchange timeout"))
        } finally {
            runCatching { gattRef?.disconnect() }
            runCatching { gattRef?.close() }
        }
    }

    companion object {
        val SERVICE_UUID: UUID = UUID.fromString("0000A901-0000-1000-8000-00805F9B34FB")
        val CHAR_EXCHANGE_UUID: UUID = UUID.fromString("0000A902-0000-1000-8000-00805F9B34FB")
    }
}
