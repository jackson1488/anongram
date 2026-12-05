package com.anongram.app.features.transfer

import com.anongram.app.features.settings.dev.data.DevModeStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentLinkedQueue
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Кодек фреймов RFC 6455 (WebSocket) без сторонних библиотек — работает и в Android, и в JVM-тестах.
 */
internal object WsFrameCodec {

    const val OP_CONTINUATION = 0x0
    const val OP_TEXT = 0x1
    const val OP_BINARY = 0x2
    const val OP_CLOSE = 0x8
    const val OP_PING = 0x9
    const val OP_PONG = 0xA
    private const val WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
    private const val MAX_FRAME_BYTES = 24 * 1024 * 1024
    private val rng = SecureRandom()

    data class Frame(
        val fin: Boolean,
        val opcode: Int,
        val payload: ByteArray
    )

    fun computeAcceptKey(clientKeyBase64: String): String {
        val digest = MessageDigest.getInstance("SHA-1")
            .digest((clientKeyBase64.trim() + WS_GUID).toByteArray(StandardCharsets.US_ASCII))
        return Base64.getEncoder().encodeToString(digest)
    }

    fun writeFrame(
        out: OutputStream,
        opcode: Int,
        payload: ByteArray,
        masked: Boolean = true
    ) {
        val len = payload.size
        val b0 = 0x80 or (opcode and 0x0F)
        val maskBit = if (masked) 0x80 else 0x00

        val header = ByteArrayOutputStream(14)
        header.write(b0)
        when {
            len <= 125 -> header.write(maskBit or len)
            len <= 65535 -> {
                header.write(maskBit or 126)
                header.write((len ushr 8) and 0xFF)
                header.write(len and 0xFF)
            }
            else -> {
                header.write(maskBit or 127)
                val l = len.toLong()
                for (shift in 56 downTo 0 step 8) {
                    header.write(((l ushr shift) and 0xFF).toInt())
                }
            }
        }

        if (masked) {
            val mask = ByteArray(4).also { rng.nextBytes(it) }
            header.write(mask)
            out.write(header.toByteArray())
            val maskedPayload = ByteArray(len)
            for (i in 0 until len) {
                maskedPayload[i] = (payload[i].toInt() xor mask[i and 3].toInt()).toByte()
            }
            out.write(maskedPayload)
        } else {
            out.write(header.toByteArray())
            out.write(payload)
        }
        out.flush()
    }

    fun readFrame(input: InputStream): Frame? {
        val b0 = input.read()
        if (b0 < 0) return null
        val b1 = input.read()
        if (b1 < 0) return null

        val fin = (b0 and 0x80) != 0
        val opcode = b0 and 0x0F
        val masked = (b1 and 0x80) != 0
        val len7 = b1 and 0x7F

        val payloadLen: Long = when (len7) {
            126 -> {
                val hi = readByteOrThrow(input)
                val lo = readByteOrThrow(input)
                ((hi shl 8) or lo).toLong()
            }
            127 -> {
                var acc = 0L
                for (i in 0 until 8) {
                    acc = (acc shl 8) or readByteOrThrow(input).toLong()
                }
                acc
            }
            else -> len7.toLong()
        }
        if (payloadLen < 0 || payloadLen > MAX_FRAME_BYTES) {
            throw IllegalStateException("WS frame exceeds safety limit: $payloadLen")
        }

        val mask = if (masked) readFully(input, 4) else null
        val payload = readFully(input, payloadLen.toInt())
        if (mask != null) {
            for (i in payload.indices) {
                payload[i] = (payload[i].toInt() xor mask[i and 3].toInt()).toByte()
            }
        }
        return Frame(fin = fin, opcode = opcode, payload = payload)
    }

    private fun readByteOrThrow(input: InputStream): Int {
        val v = input.read()
        if (v < 0) throw EOFException("Unexpected EOF in WebSocket header")
        return v
    }

    private fun readFully(input: InputStream, size: Int): ByteArray {
        val buf = ByteArray(size)
        var off = 0
        while (off < size) {
            val n = input.read(buf, off, size - off)
            if (n < 0) throw EOFException("Unexpected EOF in WebSocket payload ($off/$size)")
            off += n
        }
        return buf
    }
}

/**
 * Постоянный TLS WebSocket-клиент к релею AnonGram (`wss://.../ws`).
 *
 * - Выполняет `auth_init -> auth_challenge -> auth_verify -> auth_ack`;
 * - Поддерживает heartbeat (`ping` каждые 25 с) и автоматический переконнект;
 * - Буферизует исходящие `multi_envelope` в локальной очереди на время кратковременных обрывов.
 */
internal class RelayWsSyncClient(
    private val wsUrlProvider: () -> String,
    private val credentialsProvider: () -> Credentials?,
    private val challengeSigner: (Credentials, String) -> AuthSignature?,
    private val onEnvelope: (JSONObject) -> Unit,
    private val onRevoked: (String) -> Unit,
    private val onConnected: () -> Unit = {}
) {

    data class Credentials(
        val publicId: String,
        val deviceId: String,
        val isMaster: Boolean
    )

    data class AuthSignature(
        val ed25519Hex: String,
        val mldsaBase64: String
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val outbox = ConcurrentLinkedQueue<String>()
    private val writeLock = Any()
    private val flushLock = Any()

    @Volatile
    private var activeSocket: Socket? = null

    @Volatile
    private var activeOut: OutputStream? = null

    @Volatile
    private var started = false

    private val _isAuthed = MutableStateFlow(false)
    val isAuthed: StateFlow<Boolean> = _isAuthed.asStateFlow()

    private var connectionJob: Job? = null

    fun start() {
        if (started) return
        started = true
        scope.launch {
            DevModeStore.state
                .map { !it.enabled || it.networkEnabled }
                .distinctUntilChanged()
                .collectLatest { netOn ->
                    if (!netOn) {
                        _isAuthed.value = false
                        closeActiveSocket()
                    }
                }
        }
        connectionJob = scope.launch {
            var backoffMs = 1_000L
            while (isActive && started) {
                if (!DevModeStore.isNetworkEnabled()) {
                    _isAuthed.value = false
                    delay(1_000L)
                    continue
                }
                val creds = credentialsProvider()
                if (creds == null) {
                    _isAuthed.value = false
                    delay(2_000L)
                    continue
                }
                val connectedCleanly = runCatching {
                    runSession(wsUrlProvider(), creds)
                }.getOrDefault(false)
                _isAuthed.value = false
                if (!started) break
                backoffMs = if (connectedCleanly) 1_500L else (backoffMs * 2).coerceAtMost(15_000L)
                delay(backoffMs)
            }
        }
    }

    fun stop() {
        started = false
        _isAuthed.value = false
        connectionJob?.cancel()
        closeActiveSocket()
        outbox.clear()
        scope.cancel()
    }

    fun enqueueJson(obj: JSONObject) {
        val raw = obj.toString()
        if (outbox.size >= 128) {
            outbox.poll()
        }
        outbox.offer(raw)
        if (_isAuthed.value) {
            scope.launch { flushOutbox() }
        }
    }

    private fun sendTextNow(raw: String): Boolean {
        val out = activeOut ?: return false
        return synchronized(writeLock) {
            runCatching {
                WsFrameCodec.writeFrame(
                    out = out,
                    opcode = WsFrameCodec.OP_TEXT,
                    payload = raw.toByteArray(StandardCharsets.UTF_8),
                    masked = true
                )
                true
            }.getOrDefault(false)
        }
    }

    private fun flushOutbox() {
        synchronized(flushLock) {
            while (_isAuthed.value) {
                val next = outbox.peek() ?: break
                if (sendTextNow(next)) {
                    outbox.poll()
                } else {
                    break
                }
            }
        }
    }

    private fun closeActiveSocket() {
        synchronized(writeLock) {
            runCatching { activeOut?.close() }
            runCatching { activeSocket?.close() }
            activeOut = null
            activeSocket = null
        }
    }

    private fun runSession(wsUrl: String, creds: Credentials): Boolean {
        val uri = URI(wsUrl)
        val isTls = uri.scheme.equals("wss", ignoreCase = true)
        val host = uri.host ?: return false
        val port = if (uri.port > 0) uri.port else if (isTls) 443 else 80
        val rawPath = buildString {
            append(uri.rawPath?.ifEmpty { "/" } ?: "/")
            if (!uri.rawQuery.isNullOrBlank()) {
                append('?')
                append(uri.rawQuery)
            }
        }

        val socket: Socket = if (isTls) {
            val ssl = SSLSocketFactory.getDefault().createSocket() as SSLSocket
            ssl.sslParameters = ssl.sslParameters.apply {
                serverNames = listOf(SNIHostName(host))
            }
            ssl.connect(InetSocketAddress(host, port), 10_000)
            ssl.soTimeout = 70_000
            ssl.startHandshake()
            ssl
        } else {
            Socket().apply {
                connect(InetSocketAddress(host, port), 10_000)
                soTimeout = 70_000
            }
        }
        socket.tcpNoDelay = true
        activeSocket = socket

        val input = socket.getInputStream()
        val output = socket.getOutputStream()
        activeOut = output

        var pingJob: Job? = null
        try {
            val keyBytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
            val wsKey = Base64.getEncoder().encodeToString(keyBytes)
            val hostHeader = if ((isTls && port == 443) || (!isTls && port == 80)) host else "$host:$port"
            val req = buildString {
                append("GET ").append(rawPath).append(" HTTP/1.1\r\n")
                append("Host: ").append(hostHeader).append("\r\n")
                append("Upgrade: websocket\r\n")
                append("Connection: Upgrade\r\n")
                append("Sec-WebSocket-Key: ").append(wsKey).append("\r\n")
                append("Sec-WebSocket-Version: 13\r\n")
                append("\r\n")
            }
            output.write(req.toByteArray(StandardCharsets.US_ASCII))
            output.flush()

            val headerText = readHttpHeader(input) ?: return false
            val lines = headerText.split("\r\n")
            val statusLine = lines.firstOrNull().orEmpty()
            if (!statusLine.contains("101")) return false
            val acceptLine = lines.firstOrNull {
                it.startsWith("sec-websocket-accept:", ignoreCase = true)
            }?.substringAfter(':')?.trim().orEmpty()
            if (acceptLine != WsFrameCodec.computeAcceptKey(wsKey)) return false

            sendTextNow(
                JSONObject().apply {
                    put("type", "auth_init")
                    put("publicId", creds.publicId)
                    put("deviceId", creds.deviceId)
                }.toString()
            )

            pingJob = scope.launch {
                while (isActive && started) {
                    delay(25_000L)
                    if (_isAuthed.value) {
                        sendTextNow(JSONObject().put("type", "ping").toString())
                    }
                }
            }

            val fragBuffer = ByteArrayOutputStream()
            var fragOpcode = -1

            while (started) {
                val frame = WsFrameCodec.readFrame(input) ?: break
                when (frame.opcode) {
                    WsFrameCodec.OP_PING -> {
                        synchronized(writeLock) {
                            runCatching {
                                WsFrameCodec.writeFrame(output, WsFrameCodec.OP_PONG, frame.payload, masked = true)
                            }
                        }
                    }
                    WsFrameCodec.OP_PONG -> Unit
                    WsFrameCodec.OP_CLOSE -> break
                    WsFrameCodec.OP_TEXT, WsFrameCodec.OP_BINARY, WsFrameCodec.OP_CONTINUATION -> {
                        val assembled: ByteArray? = if (frame.opcode == WsFrameCodec.OP_CONTINUATION) {
                            fragBuffer.write(frame.payload)
                            if (frame.fin) {
                                val full = fragBuffer.toByteArray()
                                fragBuffer.reset()
                                fragOpcode = -1
                                full
                            } else null
                        } else if (!frame.fin) {
                            fragBuffer.reset()
                            fragOpcode = frame.opcode
                            fragBuffer.write(frame.payload)
                            null
                        } else {
                            frame.payload
                        }

                        if (assembled != null) {
                            val jsonStr = String(assembled, StandardCharsets.UTF_8)
                            handleServerText(jsonStr, creds)
                        }
                    }
                }
            }
            return true
        } finally {
            pingJob?.cancel()
            _isAuthed.value = false
            closeActiveSocket()
        }
    }

    private fun handleServerText(raw: String, creds: Credentials) {
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return
        when (obj.optString("type")) {
            "auth_challenge" -> {
                val nonce = obj.optString("nonce", "")
                if (nonce.isBlank()) return
                val sig = challengeSigner(creds, nonce) ?: return
                sendTextNow(
                    JSONObject().apply {
                        put("type", "auth_verify")
                        put("publicId", creds.publicId)
                        put("deviceId", creds.deviceId)
                        put("ed25519Hex", sig.ed25519Hex)
                        if (sig.mldsaBase64.isNotBlank()) {
                            put("mldsaBase64", sig.mldsaBase64)
                        }
                    }.toString()
                )
            }
            "auth_ack" -> {
                _isAuthed.value = true
                flushOutbox()
                onConnected()
            }
            "device_revoked" -> {
                val targetId = obj.optString("deviceId", "")
                if (targetId.isBlank() || targetId.equals(creds.deviceId, ignoreCase = true)) {
                    _isAuthed.value = false
                    started = false
                    onRevoked("device_revoked")
                }
            }
            "auth_error" -> {
                val err = obj.optString("error", "")
                if (err == "device_revoked" || err == "account_burned") {
                    _isAuthed.value = false
                    started = false
                    onRevoked(err)
                }
            }
            "envelope", "profile_avatar_updated", "profile_appearance_updated",
            "typing", "read_receipt", "account_deleted",
            "peer_presence", "peer_privacy_updated", "peer_handle_updated",
            "peer_profile_updated", "presence_snapshot", "profile_sync_ack",
            "peer_acl_updated" -> onEnvelope(obj)
        }
    }

    private fun readHttpHeader(input: InputStream): String? {
        val buf = ByteArrayOutputStream(512)
        var state = 0
        while (buf.size() < 16_384) {
            val b = input.read()
            if (b < 0) return null
            buf.write(b)
            state = when {
                state == 0 && b == '\r'.code -> 1
                state == 1 && b == '\n'.code -> 2
                state == 2 && b == '\r'.code -> 3
                state == 3 && b == '\n'.code -> {
                    return String(buf.toByteArray(), StandardCharsets.US_ASCII)
                }
                b == '\r'.code -> 1
                else -> 0
            }
        }
        return null
    }
}
