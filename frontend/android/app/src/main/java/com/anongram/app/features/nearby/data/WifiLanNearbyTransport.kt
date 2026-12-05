package com.anongram.app.features.nearby.data

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import com.anongram.app.features.nearby.domain.NearbyContactPacket
import com.anongram.app.features.nearby.domain.NearbyDiscoveredPeer
import com.anongram.app.features.nearby.domain.NearbyTransportKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetSocketAddress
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
    private val onIncomingPacket: (NearbyDiscoveredPeer, NearbyContactPacket) -> Unit
) {
    private val appContext = context.applicationContext
    private val nsdManager = appContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private val wifiManager = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var localPacket: NearbyContactPacket = initialLocalPacket

    private val localBeacon get() = localPacket.sessionNonce.take(6).uppercase()
    private val localServiceName get() = "AG-$localBeacon"

    fun updateLocalPacket(packet: NearbyContactPacket) {
        localPacket = packet
    }

    private val peersMap = ConcurrentHashMap<String, NearbyDiscoveredPeer>()
    private val _peers = MutableStateFlow<List<NearbyDiscoveredPeer>>(emptyList())
    val peers: StateFlow<List<NearbyDiscoveredPeer>> = _peers.asStateFlow()

    private val started = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var registrationListener: NsdManager.RegistrationListener? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null

    fun start() {
        if (!started.compareAndSet(false, true)) return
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
    }

    suspend fun connectAndExchange(peer: NearbyDiscoveredPeer): Result<NearbyContactPacket> =
        withContext(Dispatchers.IO) {
            runCatching {
                val host = peer.host ?: error("Missing Wi-Fi host")
                val socket = Socket()
                socket.soTimeout = 5000
                socket.connect(InetSocketAddress(host, peer.port), 4500)
                socket.use { s ->
                    val writer = BufferedWriter(OutputStreamWriter(s.getOutputStream(), Charsets.UTF_8))
                    writer.write(localPacket.toJsonLine())
                    writer.write("\n")
                    writer.flush()

                    val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
                    val line = reader.readLine() ?: error("Empty response from nearby peer")
                    NearbyContactPacket.parseJsonOrNull(line) ?: error("Invalid contact packet")
                }
            }
        }

    private fun handleIncomingClient(socket: Socket) {
        runCatching {
            socket.soTimeout = 5000
            socket.use { s ->
                val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
                val line = reader.readLine() ?: return
                val writer = BufferedWriter(OutputStreamWriter(s.getOutputStream(), Charsets.UTF_8))
                if (line.trim() == "PEEK") {
                    writer.write(localPacket.toPreviewCopy().toJsonLine())
                    writer.write("\n")
                    writer.flush()
                    return
                }
                val remote = NearbyContactPacket.parseJsonOrNull(line) ?: return

                writer.write(localPacket.toJsonLine())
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
                    previewPkHex = remote.pkHex
                )
                onIncomingPacket(peer, remote)
            }
        }
    }

    private fun peekPeerPreview(peer: NearbyDiscoveredPeer) {
        val host = peer.host ?: return
        if (peer.port <= 0) return
        scope.launch {
            val preview = runCatching {
                val socket = Socket()
                socket.soTimeout = 2500
                socket.connect(InetSocketAddress(host, peer.port), 2200)
                socket.use { s ->
                    val writer = BufferedWriter(OutputStreamWriter(s.getOutputStream(), Charsets.UTF_8))
                    writer.write("PEEK\n")
                    writer.flush()
                    val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
                    val line = reader.readLine() ?: return@runCatching null
                    NearbyContactPacket.parseJsonOrNull(line)
                }
            }.getOrNull() ?: return@launch

            peersMap[peer.id]?.let { current ->
                peersMap[peer.id] = current.copy(
                    label = preview.displayName.ifBlank { current.label },
                    previewName = preview.displayName.takeIf { it.isNotBlank() },
                    previewHandle = preview.handle,
                    previewAvatarSpec = preview.avatarSpec,
                    previewPkHex = preview.pkHex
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
        runCatching {
            manager.resolveService(
                service,
                object : NsdManager.ResolveListener {
                    override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
                    override fun onServiceResolved(resolved: NsdServiceInfo) {
                        val host = resolved.host?.hostAddress ?: return
                        val beacon = resolved.serviceName.removePrefix("AG-")
                        if (beacon == localBeacon) return
                        val peer = NearbyDiscoveredPeer(
                            id = "wifi_$beacon",
                            beaconCode = beacon,
                            label = "Wi-Fi • $beacon",
                            transport = NearbyTransportKind.WIFI,
                            host = host,
                            port = resolved.port
                        )
                        peersMap[peer.id] = peer
                        _peers.value = peersMap.values.toList()
                        peekPeerPreview(peer)
                    }
                }
            )
        }
    }

    companion object {
        const val SERVICE_TYPE = "_anongram._tcp."
    }
}
