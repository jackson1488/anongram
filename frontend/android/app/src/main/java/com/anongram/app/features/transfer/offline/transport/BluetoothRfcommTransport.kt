package com.anongram.app.features.transfer.offline.transport

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.ParcelUuid
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.util.UUID
import kotlin.coroutines.resume

/**
 * Надёжный оффлайн Bluetooth-транспорт без предварительного сопряжения (Android 10–15):
 *
 * 1. **BLE L2CAP CoC (`listenUsingInsecureL2capChannel` / `createInsecureL2capChannel(psm)`)** —
 *    работает напрямую поверх случайных BLE RPA-адресов без сопряжения и без Classic MAC!
 *    Получатель рекламирует в BLE `ServiceData` (короткий 16-битный UUID `0xFE9A`) 8-байтный токен
 *    отпечатка `fp` + 2-байтный динамический `PSM`.
 * 2. **Classic RFCOMM fallback** — резерв для уже сопряжённых телефонов/ПК (с фильтром наушников/часов
 *    и жёстким таймаутом 3.5 с на сокет).
 */
class BluetoothRfcommTransport(private val context: Context) {

    private var l2capServerSocket: BluetoothServerSocket? = null
    private var rfcommServerSocket: BluetoothServerSocket? = null
    private var activeSocket: BluetoothSocket? = null
    private var advertiseCallback: AdvertiseCallback? = null

    private fun adapter(): BluetoothAdapter? {
        val mgr = context.applicationContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        return mgr?.adapter
    }

    @SuppressLint("MissingPermission")
    suspend fun startReceiver(fingerprintHex: String): UUID? = withContext(Dispatchers.IO) {
        val bt = adapter() ?: return@withContext null
        if (!bt.isEnabled) return@withContext null

        val serviceUuid = deriveServiceUuid(fingerprintHex)
        val fpToken8 = deriveFpToken8(fingerprintHex)

        // 1. Открываем BLE L2CAP CoC сервер (API 29+, работает без сопряжения на всех современных Android!)
        var l2capPsm = 0
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val l2 = runCatching { bt.listenUsingInsecureL2capChannel() }.getOrNull()
            if (l2 != null) {
                l2capServerSocket = l2
                l2capPsm = l2.psm
                Log.i(TAG, "Started BLE L2CAP CoC listener on PSM=$l2capPsm")
            }
        }

        // 2. Параллельно открываем Classic RFCOMM сервер для уже сопряжённых устройств
        val rf = runCatching {
            bt.listenUsingInsecureRfcommWithServiceRecord("AnonGramOfflineLink", serviceUuid)
        }.getOrNull()
        if (rf != null) {
            rfcommServerSocket = rf
        }

        if (l2capServerSocket == null && rfcommServerSocket == null) {
            return@withContext null
        }

        // 3. Запускаем BLE-маяк с 16-битным ServiceData = [8 bytes fpToken] + [2 bytes PSM]
        // (помещается в стандартный 31-байтный Legacy Advertising пакет — виден на 100% чипов!)
        if (l2capPsm > 0) {
            runCatching {
                val adv = bt.bluetoothLeAdvertiser
                if (adv != null) {
                    val payload = ByteArray(10)
                    System.arraycopy(fpToken8, 0, payload, 0, 8)
                    payload[8] = ((l2capPsm ushr 8) and 0xFF).toByte()
                    payload[9] = (l2capPsm and 0xFF).toByte()

                    val settings = AdvertiseSettings.Builder()
                        .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
                        .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
                        .setConnectable(true)
                        .build()
                    val data = AdvertiseData.Builder()
                        .addServiceUuid(BLE_DISCOVERY_PARCEL_UUID)
                        .addServiceData(BLE_DISCOVERY_PARCEL_UUID, payload)
                        .setIncludeDeviceName(false)
                        .setIncludeTxPowerLevel(false)
                        .build()
                    val cb = object : AdvertiseCallback() {
                        override fun onStartFailure(errorCode: Int) {
                            Log.w(TAG, "BLE advertise failed: code=$errorCode")
                        }
                    }
                    advertiseCallback = cb
                    adv.startAdvertising(settings, data, cb)
                }
            }
        }

        serviceUuid
    }

    @SuppressLint("MissingPermission")
    suspend fun acceptIncomingClient(timeoutMs: Int = 180_000): BluetoothSocket? = withContext(Dispatchers.IO) {
        val l2 = l2capServerSocket
        val rf = rfcommServerSocket
        if (l2 == null && rf == null) return@withContext null

        val result = kotlinx.coroutines.CompletableDeferred<BluetoothSocket?>()

        val threads = mutableListOf<Thread>()
        if (l2 != null) {
            threads += Thread({
                val s = runCatching { l2.accept(timeoutMs) }.getOrNull()
                if (s != null) {
                    activeSocket = s
                    result.complete(s)
                }
            }, "AnonGramL2capAccept").apply { isDaemon = true; start() }
        }
        if (rf != null) {
            threads += Thread({
                val s = runCatching { rf.accept(timeoutMs) }.getOrNull()
                if (s != null) {
                    activeSocket = s
                    result.complete(s)
                }
            }, "AnonGramRfcommAccept").apply { isDaemon = true; start() }
        }

        val sock = withTimeoutOrNull(timeoutMs.toLong()) { result.await() }
        if (sock == null) {
            runCatching { l2?.close() }
            runCatching { rf?.close() }
        }
        sock
    }

    @SuppressLint("MissingPermission")
    suspend fun connectToReceiver(
        serviceUuid: UUID,
        fingerprintHex: String = ""
    ): BluetoothSocket? = withContext(Dispatchers.IO) {
        val bt = adapter() ?: return@withContext null
        if (!bt.isEnabled) return@withContext null

        // 1. Приоритет: BLE-поиск L2CAP CoC (API 29+) — работает без сопряжения на случайном BLE RPA-адресе!
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && fingerprintHex.isNotBlank()) {
            val expectedToken8 = deriveFpToken8(fingerprintHex)
            val foundL2cap = scanForBleL2capPeer(bt, expectedToken8, timeoutMs = 4_500L)
            if (foundL2cap != null) {
                val (dev, psm) = foundL2cap
                Log.i(TAG, "Discovered BLE L2CAP peer ${dev.address} PSM=$psm, connecting...")
                val sock = connectL2capWithTimeout(bt, dev, psm, timeoutMs = 5_000L)
                if (sock != null) {
                    activeSocket = sock
                    return@withContext sock
                }
            }
        }

        // 2. Резерв: Classic RFCOMM ТОЛЬКО по уже сопряжённым телефонам/ПК (исключаем наушники, часы, колонки)
        val phoneOrPcBonded = runCatching { bt.bondedDevices }.getOrNull().orEmpty()
            .filter { dev ->
                val major = runCatching { dev.bluetoothClass?.majorDeviceClass }.getOrNull()
                major == null ||
                    major == BluetoothClass.Device.Major.PHONE ||
                    major == BluetoothClass.Device.Major.COMPUTER ||
                    major == BluetoothClass.Device.Major.UNCATEGORIZED
            }
            .take(3)

        for (device in phoneOrPcBonded) {
            val sock = connectRfcommWithTimeout(bt, device, serviceUuid, timeoutMs = 3_500L)
            if (sock != null) {
                activeSocket = sock
                return@withContext sock
            }
        }
        null
    }

    @SuppressLint("MissingPermission")
    private suspend fun scanForBleL2capPeer(
        bt: BluetoothAdapter,
        expectedToken8: ByteArray,
        timeoutMs: Long
    ): Pair<BluetoothDevice, Int>? = withTimeoutOrNull(timeoutMs) {
        val scanner = bt.bluetoothLeScanner ?: return@withTimeoutOrNull null
        suspendCancellableCoroutine<Pair<BluetoothDevice, Int>?> { cont ->
            // Сканируем без жёсткого аппаратного фильтра (часть Xiaomi/Mediatek чипов пропускают 16-бит фильтры),
            // фильтруем точно по ServiceData [8-byte fpToken + 2-byte PSM] в onScanResult!
            val settings = ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .build()
            val cb = object : ScanCallback() {
                override fun onScanResult(callbackType: Int, result: ScanResult?) {
                    val rec = result?.scanRecord ?: return
                    val dev = result.device ?: return
                    val data = rec.getServiceData(BLE_DISCOVERY_PARCEL_UUID) ?: return
                    if (data.size >= 10 && matchesPrefix(data, expectedToken8)) {
                        val psm = ((data[8].toInt() and 0xFF) shl 8) or (data[9].toInt() and 0xFF)
                        if (psm > 0 && cont.isActive) {
                            runCatching { scanner.stopScan(this) }
                            cont.resume(dev to psm)
                        }
                    }
                }

                override fun onScanFailed(errorCode: Int) {
                    Log.w(TAG, "BLE scan failed: code=$errorCode")
                    if (cont.isActive) cont.resume(null)
                }
            }
            cont.invokeOnCancellation { runCatching { scanner.stopScan(cb) } }
            runCatching { scanner.startScan(null, settings, cb) }
                .onFailure { if (cont.isActive) cont.resume(null) }
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun connectL2capWithTimeout(
        bt: BluetoothAdapter,
        device: BluetoothDevice,
        psm: Int,
        timeoutMs: Long
    ): BluetoothSocket? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val rawSock = runCatching { device.createInsecureL2capChannel(psm) }.getOrNull() ?: return null
        val connected = withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine<Boolean> { cont ->
                cont.invokeOnCancellation { runCatching { rawSock.close() } }
                val t = Thread({
                    val ok = runCatching {
                        runCatching { bt.cancelDiscovery() }
                        rawSock.connect()
                        true
                    }.getOrDefault(false)
                    if (!ok) runCatching { rawSock.close() }
                    if (cont.isActive) cont.resume(ok)
                }, "AnonGramL2capConnect")
                t.isDaemon = true
                t.start()
            }
        } ?: false
        if (!connected) {
            runCatching { rawSock.close() }
            return null
        }
        return rawSock
    }

    @SuppressLint("MissingPermission")
    private suspend fun connectRfcommWithTimeout(
        bt: BluetoothAdapter,
        device: BluetoothDevice,
        serviceUuid: UUID,
        timeoutMs: Long
    ): BluetoothSocket? {
        val rawSock = runCatching {
            device.createInsecureRfcommSocketToServiceRecord(serviceUuid)
        }.getOrNull() ?: return null

        val connected = withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine<Boolean> { cont ->
                cont.invokeOnCancellation { runCatching { rawSock.close() } }
                val t = Thread({
                    val ok = runCatching {
                        runCatching { bt.cancelDiscovery() }
                        rawSock.connect()
                        true
                    }.getOrDefault(false)
                    if (!ok) runCatching { rawSock.close() }
                    if (cont.isActive) cont.resume(ok)
                }, "AnonGramBtConnect")
                t.isDaemon = true
                t.start()
            }
        } ?: false

        if (!connected) {
            runCatching { rawSock.close() }
            return null
        }
        return rawSock
    }

    @SuppressLint("MissingPermission")
    fun close() {
        advertiseCallback?.let { cb ->
            runCatching { adapter()?.bluetoothLeAdvertiser?.stopAdvertising(cb) }
        }
        advertiseCallback = null
        runCatching { activeSocket?.close() }
        activeSocket = null
        runCatching { l2capServerSocket?.close() }
        l2capServerSocket = null
        runCatching { rfcommServerSocket?.close() }
        rfcommServerSocket = null
    }

    private fun matchesPrefix(data: ByteArray, prefix8: ByteArray): Boolean {
        for (i in 0 until 8) {
            if (data[i] != prefix8[i]) return false
        }
        return true
    }

    companion object {
        private const val TAG = "AnonGramBtP2p"

        // Короткий 16-битный BLE Service UUID (0xFE9A) для компактного 31-байтного рекламного пакета
        val BLE_DISCOVERY_PARCEL_UUID: ParcelUuid by lazy {
            ParcelUuid.fromString("0000FE9A-0000-1000-8000-00805F9B34FB")
        }

        fun deriveServiceUuid(fingerprintHex: String): UUID {
            val seed = "anongram/offline-bt-link/v1|${fingerprintHex.trim().lowercase()}"
                .toByteArray(StandardCharsets.UTF_8)
            return UUID.nameUUIDFromBytes(seed)
        }

        fun deriveFpToken8(fingerprintHex: String): ByteArray {
            val uuid = deriveServiceUuid(fingerprintHex)
            return ByteBuffer.allocate(8)
                .putLong(uuid.mostSignificantBits)
                .array()
        }
    }
}
