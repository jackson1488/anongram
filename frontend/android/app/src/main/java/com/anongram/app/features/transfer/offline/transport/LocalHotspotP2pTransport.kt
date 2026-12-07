package com.anongram.app.features.transfer.offline.transport

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.net.wifi.p2p.WifiP2pGroup
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.Collections
import kotlin.coroutines.resume

/**
 * Высокоскоростной локальный транспорт в стиле SHAREit (30–80 МБ/с без интернета и без роутера):
 * - Получатель (B) поднимает Wi-Fi Direct Autonomous Group Owner (`WifiP2pManager.createGroup`, работает
 *   даже при включённом Wi-Fi!) с фолбэком на `LocalOnlyHotspot`, TCP-сервер и UDP-маяк в LAN (`47891`);
 * - Отправитель (Master / делегированное B) пробует мгновенный LAN/UDP-поиск, затем Bluetooth-рукопожатие
 *   с апгрейдом на Wi-Fi Direct (`WifiNetworkSpecifier`) и 3-кратным retry после `onAvailable`.
 */
class LocalHotspotP2pTransport(private val context: Context) {

    data class ReceiverEndpoint(
        val hotspotSsid: String,
        val hotspotPass: String,
        val lanHost: String,
        val port: Int
    )

    private var hotspotReservation: WifiManager.LocalOnlyHotspotReservation? = null
    private var wifiP2pManager: WifiP2pManager? = null
    private var wifiP2pChannel: WifiP2pManager.Channel? = null
    private var createdWifiDirectGroup: Boolean = false
    private var serverSocket: ServerSocket? = null
    private var activeClientSocket: Socket? = null
    private var boundNetworkCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile
    private var processBoundToP2p: Boolean = false
    @Volatile
    private var udpResponderSocket: DatagramSocket? = null

    @SuppressLint("MissingPermission")
    suspend fun startReceiver(
        fingerprintHex: String = "",
        hostDeviceNameForLanDiscovery: String = ""
    ): ReceiverEndpoint = withContext(Dispatchers.IO) {
        val srv = ServerSocket(0)
        srv.reuseAddress = true
        serverSocket = srv
        val port = srv.localPort

        if (fingerprintHex.isNotBlank()) {
            startUdpLanResponder(fingerprintHex, port, hostDeviceNameForLanDiscovery)
        }

        var ssid = ""
        var pass = ""

        // 1. SHAREit-приоритет: Wi-Fi Direct Autonomous Group Owner (работает параллельно с Wi-Fi, IP = 192.168.49.1)
        val p2pCreds = startWifiDirectGroupOwner()
        if (p2pCreds != null) {
            ssid = p2pCreds.first
            pass = p2pCreds.second
        }

        // 2. Фолбэк: Android LocalOnlyHotspot (если Wi-Fi Direct не поднялся)
        if (ssid.isBlank() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            if (wm != null) {
                val res = withTimeoutOrNull(3_000L) {
                    suspendCancellableCoroutine<WifiManager.LocalOnlyHotspotReservation?> { cont ->
                        runCatching {
                            wm.startLocalOnlyHotspot(
                                object : WifiManager.LocalOnlyHotspotCallback() {
                                    override fun onStarted(reservation: WifiManager.LocalOnlyHotspotReservation?) {
                                        if (cont.isActive) cont.resume(reservation)
                                    }

                                    override fun onFailed(reason: Int) {
                                        if (cont.isActive) cont.resume(null)
                                    }

                                    override fun onStopped() = Unit
                                },
                                Handler(Looper.getMainLooper())
                            )
                        }.onFailure {
                            if (cont.isActive) cont.resume(null)
                        }
                    }
                }
                if (res != null) {
                    hotspotReservation = res
                    @Suppress("DEPRECATION")
                    val cfg = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        val sc = res.softApConfiguration
                        (sc.ssid.orEmpty()) to (sc.passphrase.orEmpty())
                    } else {
                        val wc = res.wifiConfiguration
                        (wc?.SSID.orEmpty()) to (wc?.preSharedKey.orEmpty())
                    }
                    ssid = cfg.first.trim('"')
                    pass = cfg.second.trim('"')
                }
            }
        }

        val lanIp = findBestLocalIpv4()
        ReceiverEndpoint(
            hotspotSsid = ssid,
            hotspotPass = pass,
            lanHost = lanIp,
            port = port
        )
    }

    @SuppressLint("MissingPermission")
    private suspend fun startWifiDirectGroupOwner(): Pair<String, String>? {
        val mgr = context.applicationContext.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
            ?: return null
        val ch = runCatching {
            mgr.initialize(context.applicationContext, Looper.getMainLooper(), null)
        }.getOrNull() ?: return null
        wifiP2pManager = mgr
        wifiP2pChannel = ch

        // Проверяем, нет ли уже активной Wi-Fi Direct группы (чтобы не дёргать removeGroup впустую на HyperOS)
        val existingGroup: WifiP2pGroup? = withTimeoutOrNull(600L) {
            suspendCancellableCoroutine<WifiP2pGroup?> { cont ->
                runCatching {
                    mgr.requestGroupInfo(ch) { g -> if (cont.isActive) cont.resume(g) }
                }.onFailure { if (cont.isActive) cont.resume(null) }
            }
        }
        val existingSsid = existingGroup?.networkName?.trim().orEmpty()
        val existingPass = existingGroup?.passphrase?.trim().orEmpty()
        if (existingGroup?.isGroupOwner == true && existingSsid.isNotBlank() && existingPass.isNotBlank()) {
            createdWifiDirectGroup = false
            return existingSsid to existingPass
        }
        if (existingGroup != null) {
            withTimeoutOrNull(1_000L) {
                suspendCancellableCoroutine<Unit> { cont ->
                    runCatching {
                        mgr.removeGroup(ch, object : WifiP2pManager.ActionListener {
                            override fun onSuccess() { if (cont.isActive) cont.resume(Unit) }
                            override fun onFailure(reason: Int) { if (cont.isActive) cont.resume(Unit) }
                        })
                    }.onFailure { if (cont.isActive) cont.resume(Unit) }
                }
            }
            // Xiaomi HyperOS требует ~350 мс на освобождение p2p-интерфейса после removeGroup, иначе createGroup вернёт BUSY
            delay(350L)
        }

        val created = withTimeoutOrNull(3_500L) {
            suspendCancellableCoroutine<Boolean> { cont ->
                runCatching {
                    mgr.createGroup(ch, object : WifiP2pManager.ActionListener {
                        override fun onSuccess() { if (cont.isActive) cont.resume(true) }
                        override fun onFailure(reason: Int) { if (cont.isActive) cont.resume(false) }
                    })
                }.onFailure { if (cont.isActive) cont.resume(false) }
            }
        } ?: false
        if (!created) return null
        createdWifiDirectGroup = true

        // Запрашиваем SSID и пароль созданной Wi-Fi Direct группы (до 4 с для медленных чипов)
        repeat(14) {
            val group: WifiP2pGroup? = withTimeoutOrNull(450L) {
                suspendCancellableCoroutine<WifiP2pGroup?> { cont ->
                    runCatching {
                        mgr.requestGroupInfo(ch) { g ->
                            if (cont.isActive) cont.resume(g)
                        }
                    }.onFailure { if (cont.isActive) cont.resume(null) }
                }
            }
            val netName = group?.networkName?.trim().orEmpty()
            val netPass = group?.passphrase?.trim().orEmpty()
            if (netName.isNotBlank() && netPass.isNotBlank()) {
                return netName to netPass
            }
            delay(280L)
        }
        return null
    }

    private fun startUdpLanResponder(fingerprintHex: String, tcpPort: Int, hostDeviceName: String = "") {
        val fp = fingerprintHex.trim().lowercase()
        val cleanName = hostDeviceName.replace("|", " ").trim().take(36)
        val t = Thread({
            runCatching {
                val ds = DatagramSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    bind(InetSocketAddress(UDP_DISCOVERY_PORT))
                    soTimeout = 180_000
                }
                udpResponderSocket = ds
                val buf = ByteArray(256)
                while (!ds.isClosed) {
                    val pkt = DatagramPacket(buf, buf.size)
                    ds.receive(pkt)
                    val msg = String(pkt.data, pkt.offset, pkt.length, StandardCharsets.UTF_8).trim()
                    if (msg.startsWith("ANONGRAM_P2P_PROBE|") && msg.substringAfter("|").equals(fp, ignoreCase = true)) {
                        val reply = "ANONGRAM_P2P_HERE|$fp|$tcpPort".toByteArray(StandardCharsets.UTF_8)
                        val outPkt = DatagramPacket(reply, reply.size, pkt.address, pkt.port)
                        runCatching { ds.send(outPkt) }
                    } else if (cleanName.isNotBlank() && msg == "ANONGRAM_P2P_HOST_DISCOVER") {
                        // Автообнаружение Master-хоста в локальной сети (без раскрытия секретного fp — только имя и порт!)
                        val reply = "ANONGRAM_P2P_HOST_HERE|$tcpPort|$cleanName".toByteArray(StandardCharsets.UTF_8)
                        val outPkt = DatagramPacket(reply, reply.size, pkt.address, pkt.port)
                        runCatching { ds.send(outPkt) }
                    }
                }
            }
        }, "AnonGramP2pUdpResp")
        t.isDaemon = true
        t.start()
    }

    suspend fun acceptIncomingClient(timeoutMs: Int = 180_000): Socket? = withContext(Dispatchers.IO) {
        val srv = serverSocket ?: return@withContext null
        runCatching {
            srv.soTimeout = timeoutMs
            val sock = srv.accept()
            sock.tcpNoDelay = true
            sock.soTimeout = 30_000
            sock.receiveBufferSize = 256 * 1024
            sock.sendBufferSize = 256 * 1024
            activeClientSocket = sock
            sock
        }.getOrNull()
    }

    /**
     * Быстрая проверка локального LAN TCP (300 мс) + UDP-broadcast обнаружение в той же сети (450 мс)
     * без системного диалога Wi-Fi Direct.
     */
    suspend fun tryFastLanConnect(
        lanHost: String,
        port: Int,
        fingerprintHex: String = "",
        timeoutMs: Int = 350
    ): Socket? = withContext(Dispatchers.IO) {
        if (port > 0 && lanHost.isNotBlank()) {
            val lanSock = runCatching {
                val s = Socket()
                s.tcpNoDelay = true
                s.soTimeout = 30_000
                s.sendBufferSize = 256 * 1024
                s.receiveBufferSize = 256 * 1024
                s.connect(InetSocketAddress(lanHost, port), timeoutMs)
                s
            }.getOrNull()
            if (lanSock != null) {
                activeClientSocket = lanSock
                return@withContext lanSock
            }
        }
        // UDP-broadcast поиск пира в локальной сети (находит реальный IP, даже если интерфейсов несколько)
        val fp = fingerprintHex.trim().lowercase()
        if (fp.isNotBlank()) {
            val discovered = runCatching {
                DatagramSocket().use { ds ->
                    ds.broadcast = true
                    ds.soTimeout = 450
                    val probe = "ANONGRAM_P2P_PROBE|$fp".toByteArray(StandardCharsets.UTF_8)
                    val pkt = DatagramPacket(probe, probe.size, InetAddress.getByName("255.255.255.255"), UDP_DISCOVERY_PORT)
                    ds.send(pkt)
                    val replyBuf = ByteArray(256)
                    val replyPkt = DatagramPacket(replyBuf, replyBuf.size)
                    ds.receive(replyPkt)
                    val text = String(replyPkt.data, replyPkt.offset, replyPkt.length, StandardCharsets.UTF_8).trim()
                    val parts = text.split("|")
                    if (parts.size >= 3 && parts[0] == "ANONGRAM_P2P_HERE" && parts[1].equals(fp, true)) {
                        val discPort = parts[2].toIntOrNull() ?: port
                        val discHost = replyPkt.address.hostAddress.orEmpty()
                        if (discHost.isNotBlank() && discPort > 0) discHost to discPort else null
                    } else null
                }
            }.getOrNull()
            if (discovered != null) {
                val lanSock = runCatching {
                    val s = Socket()
                    s.tcpNoDelay = true
                    s.soTimeout = 30_000
                    s.sendBufferSize = 256 * 1024
                    s.receiveBufferSize = 256 * 1024
                    s.connect(InetSocketAddress(discovered.first, discovered.second), 600)
                    s
                }.getOrNull()
                if (lanSock != null) {
                    activeClientSocket = lanSock
                    return@withContext lanSock
                }
            }
        }
        null
    }

    suspend fun connectToReceiver(
        hotspotSsid: String,
        hotspotPass: String,
        lanHost: String,
        port: Int,
        hotspotTimeoutMs: Long = 35_000L
    ): Pair<Socket, Boolean>? = withContext(Dispatchers.IO) {
        if (port <= 0) return@withContext null

        // 1. Быстрая попытка по локальному Wi-Fi LAN (если уже в одной сети, 350 мс)
        tryFastLanConnect(lanHost, port, timeoutMs = 350)?.let { lanSock ->
            return@withContext lanSock to false
        }

        // 2. Прямое подключение к временной Wi-Fi Direct / Hotspot точке (`WifiNetworkSpecifier`)
        //    Таймаут 35 с — достаточно, чтобы Android нашёл сеть, показал диалог «Подключить» и получил DHCP!
        if (hotspotSsid.isNotBlank() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            if (cm != null) {
                val specBuilder = WifiNetworkSpecifier.Builder().setSsid(hotspotSsid)
                if (hotspotPass.isNotBlank()) {
                    specBuilder.setWpa2Passphrase(hotspotPass)
                }
                val request = NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .setNetworkSpecifier(specBuilder.build())
                    .build()

                val p2pNetwork = withTimeoutOrNull(hotspotTimeoutMs) {
                    suspendCancellableCoroutine<Network?> { cont ->
                        val cb = object : ConnectivityManager.NetworkCallback() {
                            override fun onAvailable(network: Network) {
                                if (cont.isActive) cont.resume(network)
                            }

                            override fun onUnavailable() {
                                if (cont.isActive) cont.resume(null)
                            }
                        }
                        boundNetworkCallback = cb
                        runCatching { cm.requestNetwork(request, cb) }
                            .onFailure { if (cont.isActive) cont.resume(null) }
                    }
                }
                if (p2pNetwork != null) {
                    // КРИТИЧНО для Xiaomi HyperOS / MIUI: привязываем процесс к p2pNetwork на время передачи,
                    // иначе ядро маршрутизирует TCP к 192.168.49.1 через мобильную сеть / старый Wi-Fi!
                    runCatching {
                        cm.bindProcessToNetwork(p2pNetwork)
                        processBoundToP2p = true
                    }
                    // Даём 400 мс на инициализацию ARP/DHCP шлюза Group Owner
                    delay(400L)
                    val linkProps = runCatching { cm.getLinkProperties(p2pNetwork) }.getOrNull()
                    val dynamicGateways = buildList {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            linkProps?.dhcpServerAddress?.hostAddress
                                ?.takeIf { it.isNotBlank() && it != "0.0.0.0" }
                                ?.let { add(it) }
                        }
                        linkProps?.routes?.forEach { r ->
                            val gw = r.gateway?.hostAddress?.takeIf { it.isNotBlank() && it != "0.0.0.0" && !it.contains(":") }
                            if (gw != null) add(gw)
                        }
                        linkProps?.linkAddresses?.forEach { la ->
                            val addr = la.address
                            if (addr is Inet4Address && !addr.isLoopbackAddress) {
                                val parts = addr.hostAddress?.split(".")
                                if (parts != null && parts.size == 4) {
                                    add("${parts[0]}.${parts[1]}.${parts[2]}.1")
                                }
                            }
                        }
                    }
                    val candidates = buildList {
                        addAll(dynamicGateways)
                        add("192.168.49.1")
                        add("192.168.43.1")
                        add("192.168.137.1")
                        if (lanHost.isNotBlank()) add(lanHost)
                    }.distinct()
                    // До 4 раундов по 500 мс после onAvailable, чтобы надёжно поймать готовый сокет GO
                    repeat(4) { attempt ->
                        if (attempt > 0) delay(500L)
                        for (host in candidates) {
                            val sock = runCatching {
                                val s = p2pNetwork.socketFactory.createSocket()
                                s.tcpNoDelay = true
                                s.soTimeout = 30_000
                                s.sendBufferSize = 256 * 1024
                                s.receiveBufferSize = 256 * 1024
                                s.connect(InetSocketAddress(host, port), 1_500)
                                s
                            }.getOrNull()
                            if (sock != null) {
                                activeClientSocket = sock
                                return@withContext sock to true
                            }
                        }
                    }
                }
            }
        }
        null
    }

    fun close() {
        runCatching { udpResponderSocket?.close() }
        udpResponderSocket = null
        runCatching { activeClientSocket?.close() }
        activeClientSocket = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        runCatching { hotspotReservation?.close() }
        hotspotReservation = null
        if (createdWifiDirectGroup) {
            val mgr = wifiP2pManager
            val ch = wifiP2pChannel
            if (mgr != null && ch != null) {
                runCatching { mgr.removeGroup(ch, null) }
            }
            createdWifiDirectGroup = false
        }
        wifiP2pChannel = null
        wifiP2pManager = null
        val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (processBoundToP2p) {
            runCatching { cm?.bindProcessToNetwork(null) }
            processBoundToP2p = false
        }
        boundNetworkCallback?.let { cb ->
            runCatching { cm?.unregisterNetworkCallback(cb) }
        }
        boundNetworkCallback = null
    }

    /**
     * Постоянный фреймовый канал поверх одного сокета (TCP или Bluetooth RFCOMM).
     *
     * КРИТИЧНО: создаёт ОДИН `BufferedInputStream` и ОДИН `BufferedOutputStream` на всё время жизни
     * соединения, чтобы ни один прочитанный наперёд байт последующих фреймов не терялся!
     */
    class FramedSocketChannel(
        input: InputStream,
        output: OutputStream
    ) {
        private val dis = DataInputStream(BufferedInputStream(input, 64 * 1024))
        private val dos = DataOutputStream(BufferedOutputStream(output, 64 * 1024))

        fun writeFrame(payload: ByteArray) {
            dos.writeInt(payload.size)
            if (payload.isNotEmpty()) {
                // Пишем порциями по 16 КБ — безопасно для BLE L2CAP CoC (и быстро для TCP)
                var offset = 0
                val chunk = 16 * 1024
                while (offset < payload.size) {
                    val toWrite = minOf(chunk, payload.size - offset)
                    dos.write(payload, offset, toWrite)
                    offset += toWrite
                    if (offset < payload.size) {
                        dos.flush()
                    }
                }
            }
            dos.flush()
        }

        fun readFrame(maxBytes: Int = 32 * 1024 * 1024): ByteArray? {
            val len = runCatching { dis.readInt() }.getOrNull() ?: return null
            if (len == 0) return ByteArray(0)
            if (len < 0 || len > maxBytes) return null
            val buf = ByteArray(len)
            runCatching { dis.readFully(buf) }.getOrNull() ?: return null
            return buf
        }

        fun writeAck(code: Byte) {
            dos.writeByte(code.toInt())
            dos.flush()
        }

        fun readAck(): Byte? = runCatching { dis.readByte() }.getOrNull()
    }

    companion object {
        const val UDP_DISCOVERY_PORT: Int = 47891
        const val ACK_BOOTSTRAP: Byte = 0x01
        const val ACK_DONE: Byte = 0x02

        fun writeFrame(out: OutputStream, payload: ByteArray) {
            val dos = DataOutputStream(out)
            dos.writeInt(payload.size)
            if (payload.isNotEmpty()) {
                dos.write(payload)
            }
            dos.flush()
        }

        fun readFrame(input: InputStream, maxBytes: Int = 32 * 1024 * 1024): ByteArray? {
            val dis = DataInputStream(input)
            val len = runCatching { dis.readInt() }.getOrNull() ?: return null
            if (len == 0) return ByteArray(0)
            if (len < 0 || len > maxBytes) return null
            val buf = ByteArray(len)
            runCatching { dis.readFully(buf) }.getOrNull() ?: return null
            return buf
        }

        /**
         * Ищет ближайший запущенный Master-хост (SHAREit) в локальной Wi-Fi сети по UDP-broadcast.
         * Возвращает `(ip, port, deviceName)` или `null`.
         */
        suspend fun discoverLanMasterHost(timeoutMs: Int = 700): Triple<String, Int, String>? = withContext(Dispatchers.IO) {
            runCatching {
                DatagramSocket().use { ds ->
                    ds.broadcast = true
                    ds.soTimeout = timeoutMs
                    val probe = "ANONGRAM_P2P_HOST_DISCOVER".toByteArray(StandardCharsets.UTF_8)
                    val pkt = DatagramPacket(probe, probe.size, InetAddress.getByName("255.255.255.255"), UDP_DISCOVERY_PORT)
                    ds.send(pkt)
                    val replyBuf = ByteArray(256)
                    val replyPkt = DatagramPacket(replyBuf, replyBuf.size)
                    ds.receive(replyPkt)
                    val text = String(replyPkt.data, replyPkt.offset, replyPkt.length, StandardCharsets.UTF_8).trim()
                    val parts = text.split("|")
                    if (parts.size >= 3 && parts[0] == "ANONGRAM_P2P_HOST_HERE") {
                        val port = parts[1].toIntOrNull() ?: 0
                        val host = replyPkt.address.hostAddress.orEmpty()
                        val name = parts[2].ifBlank { "Master" }
                        if (host.isNotBlank() && port in 1..65535) Triple(host, port, name) else null
                    } else null
                }
            }.getOrNull()
        }

        fun findBestLocalIpv4(): String {
            return runCatching {
                val interfaces = Collections.list(NetworkInterface.getNetworkInterfaces())
                var wlanIp = ""
                var p2pOrApIp = ""
                var fallback = ""
                for (intf in interfaces) {
                    if (!intf.isUp || intf.isLoopback) continue
                    val name = intf.name.lowercase()
                    for (addr in Collections.list(intf.inetAddresses)) {
                        if (addr is Inet4Address && !addr.isLoopbackAddress) {
                            val ip = addr.hostAddress.orEmpty()
                            if (ip.isBlank() || ip.startsWith("169.254.")) continue
                            when {
                                // Приоритет: реальный LAN-интерфейс (wlan0 / eth0) для мгновенного подключения в одной Wi-Fi сети
                                (name.startsWith("wlan") || name.startsWith("eth")) && !ip.startsWith("192.168.49.") -> {
                                    if (wlanIp.isBlank()) wlanIp = ip
                                }
                                name.startsWith("ap") || name.startsWith("swlan") || name.startsWith("p2p") -> {
                                    if (p2pOrApIp.isBlank()) p2pOrApIp = ip
                                }
                                else -> {
                                    if (fallback.isBlank()) fallback = ip
                                }
                            }
                        }
                    }
                }
                wlanIp.ifBlank { p2pOrApIp.ifBlank { fallback } }
            }.getOrDefault("")
        }
    }
}
