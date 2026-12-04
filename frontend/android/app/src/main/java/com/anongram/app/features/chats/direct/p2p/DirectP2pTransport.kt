package com.anongram.app.features.chats.direct.p2p

import com.anongram.app.core.db.schema.p2p.P2pDbDao
import com.anongram.app.core.db.schema.p2p.P2pMessageRow
import com.anongram.app.core.db.schema.p2p.P2pSessionRow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

enum class P2pConnectionState {
    IDLE,
    LISTENING,
    CONNECTED
}

data class DirectP2pStatus(
    val state: P2pConnectionState = P2pConnectionState.IDLE,
    val localEndpoint: String = "",
    val remoteEndpoint: String = "",
    val qrUri: String = ""
)

/**
 * Прямой E2EE Peer-to-Peer транспорт без участия сервера (`features/chats/direct/p2p/`):
 * - Открывает локальный TCP-сокет (`ServerSocket(0)`) и формирует QR-ссылку `anongram://direct-p2p?...`;
 * - Все пакеты шифруются симметричным `AES-256-GCM` ключом, выведенным из пары публичных ключей;
 * - Сообщения сохраняются строго в изолированную таблицу `p2p_messages` (`P2pDbDao`),
 *   поэтому Direct и P2P работают одновременно без перемешивания историй.
 */
class DirectP2pTransport(
    private val myPublicIdHex: String,
    private val peerPublicIdHex: String,
    private val peerTitle: String
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val rng = SecureRandom()
    private val p2pChatId = P2pDbDao.p2pChatIdForPeer(peerPublicIdHex)
    private val sharedKey = deriveSharedKey(myPublicIdHex, peerPublicIdHex)
    private val sessionToken = UUID.randomUUID().toString().replace("-", "").take(12)

    private val _status = MutableStateFlow(DirectP2pStatus())
    val status: StateFlow<DirectP2pStatus> = _status.asStateFlow()

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var activeSocket: Socket? = null

    @Volatile
    private var activeOut: DataOutputStream? = null

    private var acceptJob: Job? = null
    private var readJob: Job? = null

    fun startListening() {
        if (acceptJob?.isActive == true) return
        acceptJob = scope.launch {
            runCatching {
                val ss = ServerSocket(0)
                serverSocket = ss
                val localIp = detectLocalIpv4().ifBlank { "127.0.0.1" }
                val port = ss.localPort
                val ep = "$localIp:$port"
                val qr = "anongram://direct-p2p?pk=${myPublicIdHex.trim().lowercase()}&ip=$localIp&port=$port&tok=$sessionToken"
                _status.value = DirectP2pStatus(
                    state = P2pConnectionState.LISTENING,
                    localEndpoint = ep,
                    qrUri = qr
                )
                while (isActive && !ss.isClosed) {
                    val sock = ss.accept()
                    attachSocket(sock, "${sock.inetAddress.hostAddress}:${sock.port}")
                }
            }
        }
    }

    fun connectToPeer(host: String, port: Int, onResult: (Boolean) -> Unit = {}) {
        scope.launch {
            val ok = runCatching {
                val sock = Socket()
                sock.connect(InetSocketAddress(host, port), 5000)
                attachSocket(sock, "$host:$port")
                true
            }.getOrDefault(false)
            onResult(ok)
        }
    }

    private fun attachSocket(sock: Socket, remoteEp: String) {
        readJob?.cancel()
        runCatching { activeSocket?.close() }
        activeSocket = sock
        activeOut = DataOutputStream(sock.getOutputStream())
        _status.value = _status.value.copy(
            state = P2pConnectionState.CONNECTED,
            remoteEndpoint = remoteEp
        )
        P2pDbDao.upsertSession(
            P2pSessionRow(
                p2pChatId = p2pChatId,
                peerPublicId = peerPublicIdHex,
                peerTitle = peerTitle,
                lastEndpoint = remoteEp,
                lastPreview = "",
                lastTs = System.currentTimeMillis(),
                unreadCount = 0
            )
        )

        readJob = scope.launch {
            runCatching {
                val input = DataInputStream(sock.getInputStream())
                while (isActive && !sock.isClosed) {
                    val len = input.readInt()
                    if (len <= 0 || len > 4 * 1024 * 1024) break
                    val frame = ByteArray(len)
                    input.readFully(frame)
                    val plain = decryptFrame(frame) ?: continue
                    val json = JSONObject(String(plain, StandardCharsets.UTF_8))
                    val msgId = json.optString("id", UUID.randomUUID().toString())
                    val body = json.optString("body", "")
                    val ts = json.optLong("ts", System.currentTimeMillis())
                    if (body.isNotBlank()) {
                        P2pDbDao.insertMessage(
                            P2pMessageRow(
                                messageId = msgId,
                                p2pChatId = p2pChatId,
                                isOutgoing = false,
                                body = body,
                                createdAt = ts,
                                isDelivered = true
                            )
                        )
                        P2pDbDao.upsertSession(
                            P2pSessionRow(
                                p2pChatId = p2pChatId,
                                peerPublicId = peerPublicIdHex,
                                peerTitle = peerTitle,
                                lastEndpoint = remoteEp,
                                lastPreview = body.take(80),
                                lastTs = ts,
                                unreadCount = 0
                            )
                        )
                    }
                }
            }
            if (_status.value.state == P2pConnectionState.CONNECTED) {
                _status.value = _status.value.copy(
                    state = if (serverSocket != null) P2pConnectionState.LISTENING else P2pConnectionState.IDLE,
                    remoteEndpoint = ""
                )
            }
        }
    }

    fun sendMessage(text: String) {
        val clean = text.trim()
        if (clean.isBlank()) return
        val msgId = UUID.randomUUID().toString()
        val ts = System.currentTimeMillis()
        scope.launch {
            val payload = JSONObject().apply {
                put("id", msgId)
                put("body", clean)
                put("ts", ts)
            }.toString().toByteArray(StandardCharsets.UTF_8)

            val delivered = runCatching {
                val out = activeOut ?: return@runCatching false
                val frame = encryptFrame(payload)
                synchronized(out) {
                    out.writeInt(frame.size)
                    out.write(frame)
                    out.flush()
                }
                true
            }.getOrDefault(false)

            P2pDbDao.insertMessage(
                P2pMessageRow(
                    messageId = msgId,
                    p2pChatId = p2pChatId,
                    isOutgoing = true,
                    body = clean,
                    createdAt = ts,
                    isDelivered = delivered
                )
            )
            P2pDbDao.upsertSession(
                P2pSessionRow(
                    p2pChatId = p2pChatId,
                    peerPublicId = peerPublicIdHex,
                    peerTitle = peerTitle,
                    lastEndpoint = _status.value.remoteEndpoint.ifBlank { _status.value.localEndpoint },
                    lastPreview = clean.take(80),
                    lastTs = ts,
                    unreadCount = 0
                )
            )
        }
    }

    fun close() {
        acceptJob?.cancel()
        readJob?.cancel()
        runCatching { activeSocket?.close() }
        runCatching { serverSocket?.close() }
        activeSocket = null
        activeOut = null
        serverSocket = null
    }

    private fun encryptFrame(plain: ByteArray): ByteArray {
        val iv = ByteArray(12).also { rng.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(sharedKey, "AES"), GCMParameterSpec(128, iv))
        val ct = cipher.doFinal(plain)
        return ByteArray(12 + ct.size).apply {
            System.arraycopy(iv, 0, this, 0, 12)
            System.arraycopy(ct, 0, this, 12, ct.size)
        }
    }

    private fun decryptFrame(frame: ByteArray): ByteArray? = runCatching {
        if (frame.size <= 12) return null
        val iv = frame.copyOfRange(0, 12)
        val ct = frame.copyOfRange(12, frame.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(sharedKey, "AES"), GCMParameterSpec(128, iv))
        cipher.doFinal(ct)
    }.getOrNull()

    companion object {
        fun deriveSharedKey(aRaw: String, bRaw: String): ByteArray {
            val a = aRaw.trim().lowercase().removePrefix("dm_").removePrefix("p2p_")
            val b = bRaw.trim().lowercase().removePrefix("dm_").removePrefix("p2p_")
            val (first, second) = if (a <= b) a to b else b to a
            return MessageDigest.getInstance("SHA-256")
                .digest("anongram-p2p-v1|$first|$second".toByteArray(StandardCharsets.UTF_8))
        }

        private fun detectLocalIpv4(): String = runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return ""
            for (iface in ifaces) {
                if (!iface.isUp || iface.isLoopback) continue
                for (addr in iface.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val host = addr.hostAddress.orEmpty()
                        if (host.startsWith("192.168.") || host.startsWith("10.") || host.startsWith("172.")) {
                            return host
                        }
                    }
                }
            }
            ""
        }.getOrDefault("")
    }
}
