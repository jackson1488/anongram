package com.anongram.app.features.nearby.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import com.anongram.app.features.nearby.domain.NearbyContactPacket
import com.anongram.app.features.nearby.domain.NearbyDiscoveredPeer
import com.anongram.app.features.nearby.domain.NearbyEphemeralEnvelope
import com.anongram.app.features.nearby.domain.NearbyEphemeralHello
import com.anongram.app.features.nearby.domain.NearbyEphemeralKeyPair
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
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Локальный Wi-Fi / LAN транспорт обмена контактами без интернета и Google Play Services:
 * - Объявляется через `NsdManager` (`_anongram._tcp.`) ТОЛЬКО с эфемерным 6-символьным beaconCode;
 * - Постоянный публичный ключ никогда не попадает в mDNS TXT/ServiceName — он передаётся только после TCP-соединения.
 */
class WifiLanNearbyTransport(
    context: Context,
    initialLocalPacket: NearbyContactPacket,
    private val onIncomingPacket: (NearbyDiscoveredPeer, NearbyContactPacket) -> Unit,
    private val onPeerLost: ((String) -> Unit)? = null
) {
    private val appContext = context.applicationContext
    private val nsdManager = appContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private val wifiManager = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var localPacket: NearbyContactPacket = initialLocalPacket

    @Volatile
    private var ephemeralKeyPair: NearbyEphemeralKeyPair = NearbyEphemeralKeyPair.generate()

    private val localBeacon get() = localPacket.sessionNonce.take(6).uppercase()
    private val localServiceName get() = "AG-$localBeacon"

    private fun localHello(): NearbyEphemeralHello = NearbyEphemeralHello(
        beaconCode = localBeacon,
        sessionNonce = localPacket.sessionNonce,
        ephemeralX25519Hex = ephemeralKeyPair.publicKeyHex
    )

    fun updateLocalPacket(packet: NearbyContactPacket) {
        localPacket = packet
    }

    private val peersMap = ConcurrentHashMap<String, NearbyDiscoveredPeer>()
    private val _peers = MutableStateFlow<List<NearbyDiscoveredPeer>>(emptyList())
    val peers: StateFlow<List<NearbyDiscoveredPeer>> = _peers.asStateFlow()

    private val started = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private var udpSendJob: Job? = null
    private var udpRecvJob: Job? = null
    private var udpRecvSocket: DatagramSocket? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var registrationListener: NsdManager.RegistrationListener? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private val resolveMutex = Mutex()
    private val tcpRetryCount = 2

    fun getLocalTcpPort(): Int = serverSocket?.localPort ?: 0

    fun getLocalIpv4(): String? = resolveLocalSiteIpv4()

    fun start() {
        if (!started.compareAndSet(false, true)) return
        ephemeralKeyPair = NearbyEphemeralKeyPair.generate()
        runCatching {
            multicastLock = wifiManager?.createMulticastLock("anongram_nsd_lock")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }
        acceptJob = scope.launch {
            runCatching {
                val ss = ServerSocket(0)
                serverSocket = ss
                registerNsd(ss.localPort)
                discoverNsd()
                startUdpDiscovery(ss.localPort)
                while (started.get() && !ss.isClosed) {
                    val client = ss.accept()
                    launch { handleIncomingClient(client) }
                }
            }
        }
    }

    fun stop() {
        if (!started.compareAndSet(true, false)) return
        acceptJob?.cancel()
        acceptJob = null
        udpSendJob?.cancel()
        udpSendJob = null
        udpRecvJob?.cancel()
        udpRecvJob = null
        runCatching { udpRecvSocket?.close() }
        udpRecvSocket = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        registrationListener?.let { listener ->
            runCatching { nsdManager?.unregisterService(listener) }
        }
        registrationListener = null
        discoveryListener?.let { listener ->
            runCatching { nsdManager?.stopServiceDiscovery(listener) }
        }
        discoveryListener = null
        runCatching {
            if (multicastLock?.isHeld == true) multicastLock?.release()
        }
        multicastLock = null
        peersMap.clear()
        _peers.value = emptyList()
        ephemeralKeyPair.zeroize()
    }

    suspend fun connectAndExchange(peer: NearbyDiscoveredPeer): Result<NearbyContactPacket> =
        withContext(Dispatchers.IO) {
            runCatching {
                val rawHost = peer.host?.trim()?.takeIf { it.isNotBlank() } ?: error("Missing Wi-Fi host")
                val host = rawHost.substringBefore('%')
                var lastErr: Throwable? = null
                for (attempt in 0 until tcpRetryCount) {
                    val res = runCatching {
                        val socket = Socket()
                        socket.tcpNoDelay = true
                        socket.soTimeout = 5500
                        socket.connect(InetSocketAddress(host, peer.port), 2400)
                        socket.use { s ->
                            val writer = BufferedWriter(OutputStreamWriter(s.getOutputStream(), Charsets.UTF_8))
                            val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
                            val remoteEphHex = peer.ephemeralX25519Hex?.takeIf { it.length == 64 } ?: run {
                                writer.write("PEEK\n")
                                writer.flush()
                                val helloLine = reader.readLine() ?: error("Empty hello from nearby peer")
                                val hello = NearbyEphemeralHello.parseJsonOrNull(helloLine)
                                    ?: error("Invalid ephemeral hello from nearby peer")
                                hello.ephemeralX25519Hex
                            }
                            val outPacket = peer.previewPkHex?.takeIf { it.isNotBlank() }?.let { pk ->
                                localPacket.filteredForPeer(appContext, pk)
                            } ?: localPacket
                            val envelope = NearbyEphemeralEnvelope.sealPacket(
                                senderKeyPair = ephemeralKeyPair,
                                recipientEphHex = remoteEphHex,
                                packet = outPacket
                            ) ?: error("Failed to seal nearby E2EE envelope")
                            writer.write(envelope.toJsonLine())
                            writer.write("\n")
                            writer.flush()

                            val line = reader.readLine() ?: error("Empty response from nearby peer")
                            val respEnv = NearbyEphemeralEnvelope.parseJsonOrNull(line)
                                ?: error("Invalid E2EE envelope from nearby peer")
                            respEnv.decryptPacket(ephemeralKeyPair)
                                ?: error("Failed to decrypt nearby E2EE contact packet")
                        }
                    }
                    if (res.isSuccess) return@runCatching res.getOrThrow()
                    lastErr = res.exceptionOrNull()
                    if (attempt == 0) delay(150L)
                }
                throw lastErr ?: IllegalStateException("Wi-Fi exchange failed")
            }
        }

    private fun handleIncomingClient(socket: Socket) {
        runCatching {
            socket.soTimeout = 5000
            socket.use { s ->
                val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
                val writer = BufferedWriter(OutputStreamWriter(s.getOutputStream(), Charsets.UTF_8))
                while (true) {
                    val line = reader.readLine() ?: return
                    val trimmed = line.trim()
                    if (trimmed == "PEEK" || trimmed.startsWith("PEEK:")) {
                        writer.write(localHello().toJsonLine())
                        writer.write("\n")
                        val clientEphHex = trimmed.substringAfter(':', "").trim().lowercase()
                        if (clientEphHex.length == 64) {
                            val previewEnv = NearbyEphemeralEnvelope.sealPacket(
                                senderKeyPair = ephemeralKeyPair,
                                recipientEphHex = clientEphHex,
                                packet = localPacket.toPreviewCopy()
                            )
                            if (previewEnv != null) {
                                writer.write(previewEnv.toJsonLine())
                                writer.write("\n")
                            }
                        }
                        writer.flush()
                        continue
                    }
                    val env = NearbyEphemeralEnvelope.parseJsonOrNull(line) ?: return
                    val remote = env.decryptPacket(ephemeralKeyPair) ?: return

                    val replyPacket = localPacket.filteredForPeer(appContext, remote.pkHex)
                    val replyEnv = NearbyEphemeralEnvelope.sealPacket(
                        senderKeyPair = ephemeralKeyPair,
                        recipientEphHex = env.senderEphHex,
                        packet = replyPacket
                    ) ?: return
                    writer.write(replyEnv.toJsonLine())
                    writer.write("\n")
                    writer.flush()

                    val hostAddr = s.inetAddress?.hostAddress
                    val beacon = remote.sessionNonce.take(6).uppercase()
                    val peer = NearbyDiscoveredPeer(
                        id = "wifi_$beacon",
                        beaconCode = beacon,
                        label = remote.displayName.ifBlank { "Wi-Fi • $beacon" },
                        transport = NearbyTransportKind.WIFI,
                        host = hostAddr,
                        port = s.port,
                        previewName = remote.displayName.takeIf { it.isNotBlank() },
                        previewHandle = remote.handle,
                        previewAvatarSpec = remote.avatarSpec,
                        previewBio = remote.bio,
                        previewPkHex = remote.pkHex,
                        ephemeralX25519Hex = env.senderEphHex
                    )
                    onIncomingPacket(peer, remote)
                    return
                }
            }
        }
    }

    private fun peekPeerPreview(peer: NearbyDiscoveredPeer) {
        val host = peer.host ?: return
        if (peer.port <= 0) return
        scope.launch {
            val delays = longArrayOf(0L, 500L, 1_200L)
            var result: Pair<NearbyEphemeralHello, NearbyContactPacket?>? = null
            for (waitMs in delays) {
                if (!started.get()) return@launch
                if (waitMs > 0L) delay(waitMs)
                result = runCatching {
                    val socket = Socket()
                    socket.soTimeout = 2500
                    socket.connect(InetSocketAddress(host, peer.port), 2200)
                    socket.use { s ->
                        val writer = BufferedWriter(OutputStreamWriter(s.getOutputStream(), Charsets.UTF_8))
                        writer.write("PEEK:${ephemeralKeyPair.publicKeyHex}\n")
                        writer.flush()
                        val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
                        val helloLine = reader.readLine() ?: return@runCatching null
                        val hello = NearbyEphemeralHello.parseJsonOrNull(helloLine) ?: return@runCatching null
                        val envLine = reader.readLine()
                        val previewPkt = envLine?.let { NearbyEphemeralEnvelope.parseJsonOrNull(it) }
                            ?.decryptPacket(ephemeralKeyPair)
                        hello to previewPkt
                    }
                }.getOrNull()
                if (result != null) break
            }
            val (hello, pkt) = result ?: return@launch
            peersMap[peer.id]?.let { current ->
                peersMap[peer.id] = current.copy(
                    label = pkt?.displayName?.ifBlank { current.label } ?: current.label,
                    previewName = pkt?.displayName?.takeIf { it.isNotBlank() } ?: current.previewName,
                    previewHandle = pkt?.handle ?: current.previewHandle,
                    previewAvatarSpec = pkt?.avatarSpec ?: current.previewAvatarSpec,
                    previewPkHex = pkt?.pkHex ?: current.previewPkHex,
                    ephemeralX25519Hex = hello.ephemeralX25519Hex
                )
                _peers.value = peersMap.values.toList()
            }
        }
    }

    private fun registerNsd(port: Int) {
        val manager = nsdManager ?: return
        val info = NsdServiceInfo().apply {
            serviceName = localServiceName
            serviceType = SERVICE_TYPE
            setPort(port)
            resolveLocalSiteIpv4()?.let { ip4 ->
                runCatching { setAttribute("ip4", ip4) }
            }
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {}
            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {}
            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
        }
        registrationListener = listener
        runCatching {
            manager.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
        }
    }

    private fun discoverNsd() {
        val manager = nsdManager ?: return
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {}
            override fun onServiceFound(service: NsdServiceInfo) {
                if (service.serviceName == localServiceName) return
                if (!service.serviceName.startsWith("AG-")) return
                resolveServiceCompat(manager, service)
            }

            override fun onServiceLost(service: NsdServiceInfo) {
                val beacon = service.serviceName.removePrefix("AG-")
                if (peersMap.remove("wifi_$beacon") != null) {
                    _peers.value = peersMap.values.toList()
                }
                onPeerLost?.invoke(beacon)
            }

            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
        }
        discoveryListener = listener
        runCatching {
            manager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        }
    }

    @Suppress("DEPRECATION")
    private fun resolveServiceCompat(manager: NsdManager, service: NsdServiceInfo) {
        scope.launch {
            resolveMutex.withLock {
                if (!started.get()) return@withLock
                val deferred = CompletableDeferred<NsdServiceInfo?>()
                val issued = runCatching {
                    manager.resolveService(
                        service,
                        object : NsdManager.ResolveListener {
                            override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                                if (!deferred.isCompleted) deferred.complete(null)
                            }
                            override fun onServiceResolved(resolved: NsdServiceInfo) {
                                if (!deferred.isCompleted) deferred.complete(resolved)
                            }
                        }
                    )
                    true
                }.getOrDefault(false)
                if (!issued) return@withLock
                val resolved = withTimeoutOrNull(2500L) { deferred.await() } ?: return@withLock
                val txtIp4 = runCatching {
                    resolved.attributes["ip4"]?.let { String(it, Charsets.UTF_8) }?.trim()
                }.getOrNull()?.takeIf { isValidIpv4(it) }
                val api34Ipv4 = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    runCatching {
                        resolved.hostAddresses.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }?.hostAddress
                    }.getOrNull()
                } else null
                val rawResolvedHost = resolved.host?.let { addr ->
                    if (addr is Inet4Address && !addr.isLoopbackAddress) addr.hostAddress
                    else null
                }
                val fallbackHost = resolved.host?.hostAddress?.takeIf { !it.startsWith("fe80:", ignoreCase = true) }
                val host = txtIp4 ?: api34Ipv4 ?: rawResolvedHost ?: fallbackHost ?: return@withLock
                val beacon = resolved.serviceName.removePrefix("AG-")
                if (beacon == localBeacon || resolved.port <= 0) return@withLock
                registerOrUpdateWifiPeer(beacon = beacon, host = host, port = resolved.port)
            }
        }
    }

    private fun registerOrUpdateWifiPeer(beacon: String, host: String, port: Int) {
        if (beacon.isBlank() || beacon == localBeacon || port !in 1..65535) return
        val id = "wifi_$beacon"
        val existing = peersMap[id]
        val peer = if (existing != null) {
            existing.copy(host = host, port = port)
        } else {
            NearbyDiscoveredPeer(
                id = id,
                beaconCode = beacon,
                label = "Wi-Fi • $beacon",
                transport = NearbyTransportKind.WIFI,
                host = host,
                port = port
            )
        }
        peersMap[id] = peer
        _peers.value = peersMap.values.toList()
        if (existing == null || existing.ephemeralX25519Hex == null) {
            peekPeerPreview(peer)
        }
    }

    private fun startUdpDiscovery(tcpPort: Int) {
        udpRecvJob?.cancel()
        udpSendJob?.cancel()
        udpRecvJob = scope.launch {
            runCatching {
                val sock = MulticastSocket(UDP_DISCOVERY_PORT).apply {
                    reuseAddress = true
                    broadcast = true
                    soTimeout = 1500
                    runCatching { joinGroup(InetAddress.getByName(UDP_MULTICAST_GROUP)) }
                }
                udpRecvSocket = sock
                val buf = ByteArray(512)
                while (started.get() && isActive) {
                    val pkt = DatagramPacket(buf, buf.size)
                    val got = runCatching {
                        sock.receive(pkt)
                        true
                    }.getOrDefault(false)
                    if (!got) continue
                    val raw = String(pkt.data, 0, pkt.length, Charsets.UTF_8).trim()
                    val json = runCatching { JSONObject(raw) }.getOrNull() ?: continue
                    val beacon = json.optString("b", "").uppercase()
                    val remotePort = json.optInt("p", 0)
                    if (beacon.isBlank() || beacon == localBeacon || remotePort !in 1..65535) continue
                    val pktAddr = pkt.address?.takeIf { it is Inet4Address && !it.isLoopbackAddress }?.hostAddress
                    val payloadIp4 = json.optString("ip4", "").takeIf { isValidIpv4(it) }
                    val bestHost = pktAddr ?: payloadIp4 ?: continue
                    registerOrUpdateWifiPeer(beacon = beacon, host = bestHost, port = remotePort)
                }
            }
        }

        udpSendJob = scope.launch {
            val sock = runCatching { DatagramSocket().apply { broadcast = true } }.getOrNull() ?: return@launch
            try {
                while (started.get() && isActive) {
                    val payload = JSONObject().apply {
                        put("b", localBeacon)
                        put("p", tcpPort)
                        resolveLocalSiteIpv4()?.let { put("ip4", it) }
                    }.toString().toByteArray(Charsets.UTF_8)

                    val targets = buildSet {
                        add("255.255.255.255")
                        add(UDP_MULTICAST_GROUP)
                        computeBroadcastAddress()?.let { add(it) }
                    }
                    for (target in targets) {
                        runCatching {
                            val addr = InetAddress.getByName(target)
                            sock.send(DatagramPacket(payload, payload.size, addr, UDP_DISCOVERY_PORT))
                        }
                    }
                    delay(1_400L)
                }
            } finally {
                runCatching { sock.close() }
            }
        }
    }

    private fun resolveLocalSiteIpv4(): String? = runCatching {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val activeNet = cm?.activeNetwork
        val lp = activeNet?.let { cm.getLinkProperties(it) }
        val cmIpv4 = lp?.linkAddresses?.firstOrNull { la ->
            val addr = la.address
            addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress
        }?.address?.hostAddress
        if (!cmIpv4.isNullOrBlank()) return@runCatching cmIpv4

        val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching null
        while (interfaces.hasMoreElements()) {
            val ni = interfaces.nextElement()
            if (!ni.isUp || ni.isLoopback) continue
            val addrs = ni.inetAddresses
            while (addrs.hasMoreElements()) {
                val addr = addrs.nextElement()
                if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                    return@runCatching addr.hostAddress
                }
            }
        }
        null
    }.getOrNull()

    @Suppress("DEPRECATION")
    private fun computeBroadcastAddress(): String? = runCatching {
        val dhcp = wifiManager?.dhcpInfo ?: return@runCatching null
        if (dhcp.ipAddress == 0) return@runCatching null
        val mask = if (dhcp.netmask != 0) dhcp.netmask else 0x00FFFFFF
        val broadcast = (dhcp.ipAddress and mask) or mask.inv()
        val bytes = ByteArray(4) { i -> ((broadcast shr (i * 8)) and 0xFF).toByte() }
        InetAddress.getByAddress(bytes).hostAddress
    }.getOrNull()

    private fun isValidIpv4(ip: String): Boolean {
        val parts = ip.split('.')
        if (parts.size != 4) return false
        return parts.all { p -> p.toIntOrNull()?.let { it in 0..255 } == true }
    }

    companion object {
        const val SERVICE_TYPE = "_anongram._tcp."
        const val UDP_DISCOVERY_PORT = 47821
        const val UDP_MULTICAST_GROUP = "239.255.77.88"
    }
}
