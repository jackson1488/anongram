package com.anongram.app.features.transfer

import com.anongram.app.features.settings.dev.data.DevModeStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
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
    private val onConnected: () -> Unit = {},
    private val onAuthError: (String) -> Unit = {},
    private val onEnvelopeAckResult: (trackingId: String, ok: Boolean, error: String?) -> Unit = { _, _, _ -> }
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

    private data class QueuedFrame(
        val raw: String,
        val trackingId: String? = null,
        val clientMsgId: String? = null
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val outbox = ConcurrentLinkedQueue<QueuedFrame>()
    private val awaitingAckIds = ConcurrentLinkedQueue<String>()
    private val awaitingAckByClientMsgId = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val writeLock = Any()
    private val flushLock = Any()

    @Volatile
    private var activeSocket: Socket? = null

    @Volatile
    private var activeOut: OutputStream? = null

    @Volatile
    private var started = false

    @Volatile
    private var lastInboundAtMs = 0L

    private val _isAuthed = MutableStateFlow(false)
    val isAuthed: StateFlow<Boolean> = _isAuthed.asStateFlow()

    private val reconnectSignal = Channel<Unit>(Channel.CONFLATED)
    private var connectionJob: Job? = null

    fun notifyNetworkLost() {
        _isAuthed.value = false
        closeActiveSocket()
    }

    fun notifyNetworkAvailable() {
        if (!started) return
        val now = System.currentTimeMillis()
        val possiblyStale = lastInboundAtMs == 0L || (now - lastInboundAtMs) > 4_000L
        if (!_isAuthed.value || possiblyStale) {
            _isAuthed.value = false
            closeActiveSocket()
            reconnectSignal.trySend(Unit)
        }
    }

    fun forceReconnectIfNeeded() {
        if (!started) return
        val now = System.currentTimeMillis()
        val stale = _isAuthed.value && lastInboundAtMs > 0L && (now - lastInboundAtMs) > 20_000L
        if (!_isAuthed.value || stale) {
            _isAuthed.value = false
            closeActiveSocket()
            reconnectSignal.trySend(Unit)
        }
    }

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
                    } else {
                        reconnectSignal.trySend(Unit)
                    }
                }
        }
        connectionJob = scope.launch {
            var backoffMs = 1_000L
            while (isActive && started) {
                if (!DevModeStore.isNetworkEnabled()) {
                    _isAuthed.value = false
                    withTimeoutOrNull(1_000L) { reconnectSignal.receive() }
                    backoffMs = 1_000L
                    continue
                }
                val creds = credentialsProvider()
                if (creds == null) {
                    _isAuthed.value = false
                    withTimeoutOrNull(2_000L) { reconnectSignal.receive() }
                    continue
                }
                val connectedCleanly = runCatching {
                    runSession(wsUrlProvider(), creds)
                }.getOrDefault(false)
                _isAuthed.value = false
                if (!started) break
                backoffMs = if (connectedCleanly) 1_500L else (backoffMs * 2).coerceAtMost(15_000L)
                val wokenEarly = withTimeoutOrNull(backoffMs) { reconnectSignal.receive() } != null
                if (wokenEarly) {
                    backoffMs = 1_000L
                }
            }
        }
    }

    fun stop() {
        started = false
        _isAuthed.value = false
        connectionJob?.cancel()
        closeActiveSocket()
        outbox.clear()
        awaitingAckIds.clear()
        awaitingAckByClientMsgId.clear()
        scope.cancel()
    }

    fun sendAckUpTo(serverSeq: Long) {
        if (!_isAuthed.value || serverSeq <= 0L) return
        scope.launch {
            sendTextNow(
                JSONObject()
                    .put("type", "ack_up_to")
                    .put("serverSeq", serverSeq)
                    .toString()
            )
        }
    }

    fun sendAckEnvelopes(seqs: List<Long>) {
        val clean = seqs.filter { it > 0L }.distinct()
        if (!_isAuthed.value || clean.isEmpty()) return
        scope.launch {
            val arr = org.json.JSONArray()
            clean.forEach { arr.put(it) }
            sendTextNow(
                JSONObject()
                    .put("type", "ack_envelopes")
                    .put("seqs", arr)
                    .toString()
            )
        }
    }

    fun sendSyncSince(sinceSeq: Long) {
        if (!_isAuthed.value) return
        scope.launch {
            sendTextNow(
                JSONObject()
                    .put("type", "sync_since")
                    .put("sinceSeq", sinceSeq)
                    .toString()
            )
        }
    }

    fun enqueueJson(
        obj: JSONObject,
        trackingId: String? = null,
        clientMsgId: String? = obj.optString("clientMsgId", "").takeIf { it.isNotBlank() }
    ) {
        val raw = obj.toString()
        if (outbox.size >= 256) {
            outbox.poll()
        }
        outbox.offer(QueuedFrame(raw, trackingId, clientMsgId))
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
                val tid = next.trackingId
                val cid = next.clientMsgId
                if (tid != null) {
                    if (cid != null) awaitingAckByClientMsgId[cid] = tid
                    else awaitingAckIds.offer(tid)
                }
                if (sendTextNow(next.raw)) {
                    outbox.poll()
                } else {
                    if (tid != null) {
                        if (cid != null) awaitingAckByClientMsgId.remove(cid)
                        else awaitingAckIds.remove(tid)
                    }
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
        val socket: Socket = openWsSocket(wsUrl)
            socket.tcpNoDelay = true
            activeSocket = socket

            val input = socket.getInputStream()
            val output = socket.getOutputStream()
            activeOut = output

            var pingJob: Job? = null
            try {
                if (!performWsHttpUpgrade(wsUrl, input, output)) return false

                sendTextNow(
                    JSONObject().apply {
                        put("type", "auth_init")
                        put("publicId", creds.publicId)
                        put("deviceId", creds.deviceId)
                    }.toString()
                )

                lastInboundAtMs = System.currentTimeMillis()
                pingJob = scope.launch {
                    while (isActive && started) {
                        delay(5_000L)
                        if (_isAuthed.value) {
                            val now = System.currentTimeMillis()
                            if (lastInboundAtMs > 0L && (now - lastInboundAtMs) > 22_000L) {
                                _isAuthed.value = false
                                closeActiveSocket()
                                reconnectSignal.trySend(Unit)
                                break
                            }
                            if (!sendTextNow(JSONObject().put("type", "ping").toString())) {
                                _isAuthed.value = false
                                closeActiveSocket()
                                reconnectSignal.trySend(Unit)
                                break
                            }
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
                        WsFrameCodec.OP_PONG -> {
                            lastInboundAtMs = System.currentTimeMillis()
                        }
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
                while (true) {
                    val lost = awaitingAckIds.poll() ?: break
                    onEnvelopeAckResult(lost, false, "socket_closed")
                }
                closeActiveSocket()
            }
        }

    private fun handleServerText(raw: String, creds: Credentials) {
        lastInboundAtMs = System.currentTimeMillis()
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return
        val topError = obj.optString("error", "")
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
                if (obj.has("policy")) {
                    onEnvelope(obj)
                }
                _isAuthed.value = true
                flushOutbox()
                onConnected()
            }
            "ack" -> {
                if (obj.has("groupId")) onEnvelope(obj)
                val cid = obj.optString("clientMsgId", "").takeIf { it.isNotBlank() }
                val trackingId = if (cid != null) awaitingAckByClientMsgId.remove(cid) else awaitingAckIds.poll()
                if (trackingId != null) {
                    val expected = trackingId.substringAfter("|${NotificationReadReceipts.KIND}|", "").toIntOrNull()
                    val accepted = expected == null || NotificationReadReceipts.relayAccepted(obj, expected)
                    onEnvelopeAckResult(trackingId, accepted, if (accepted) null else "relay_receipt_incomplete")
                }
            }
            "device_revoked" -> {
                val targetId = obj.optString("deviceId", "")
                if (targetId.isBlank() || targetId.equals(creds.deviceId, ignoreCase = true)) {
                    _isAuthed.value = false
                    started = false
                    onRevoked("device_revoked")
                }
            }
            "account_burned" -> {
                _isAuthed.value = false
                started = false
                onRevoked("account_burned")
            }
            "auth_error" -> {
                val err = obj.optString("error", "")
                onAuthError(err)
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
            "peer_acl_updated", "self_privacy_sync", "sync_complete",
            "device_permissions_updated", "session_history_deleted",
            "group_updated", "group_deleted", "group_removed", "group_command_result",
            "group_invite_contact_check", "dev_foreground_notification" -> onEnvelope(obj)
            "" -> if (topError.isNotBlank()) {
                if (obj.has("groupId")) onEnvelope(obj)
                val cid = obj.optString("clientMsgId", "").takeIf { it.isNotBlank() }
                val trackingId = if (cid != null) awaitingAckByClientMsgId.remove(cid) else awaitingAckIds.poll()
                if (trackingId != null) {
                    onEnvelopeAckResult(trackingId, false, topError)
                }
            }
        }
    }

    companion object {
        private fun openWsSocket(wsUrl: String, timeoutMs: Int = 20_000): Socket {
            val uri = URI(wsUrl)
            require(uri.scheme.equals("wss", ignoreCase = true) && uri.rawUserInfo == null) {
                "Secure relay URL required"
            }
            val host = requireNotNull(uri.host)
            val port = if (uri.port > 0) uri.port else 443
            val transport = Socket()
            try {
                transport.connect(InetSocketAddress(host, port), 10_000)
                // Pass the original hostname to the TLS provider for SNI, Android pins and SAN matching.
                val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
                val ssl = factory.createSocket(transport, host, port, true) as SSLSocket
                ssl.sslParameters = ssl.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
                ssl.soTimeout = timeoutMs
                ssl.startHandshake()
                return ssl
            } catch (failure: Throwable) {
                runCatching { transport.close() }
                throw failure
            }
        }

        private fun performWsHttpUpgrade(
            wsUrl: String,
            input: InputStream,
            output: OutputStream
        ): Boolean {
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
            val headerText = readHttpHeaderStatic(input) ?: return false
            val lines = headerText.split("\r\n")
            val statusLine = lines.firstOrNull().orEmpty()
            if (!statusLine.contains("101")) return false
            val acceptLine = lines.firstOrNull {
                it.startsWith("sec-websocket-accept:", ignoreCase = true)
            }?.substringAfter(':')?.trim().orEmpty()
            return acceptLine == WsFrameCodec.computeAcceptKey(wsKey)
        }

        private fun readHttpHeaderStatic(input: InputStream): String? {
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

        /**
         * Короткоживущая WS-сессия для фонового воркера: авторизуется, отправляет пачку
         * конвертов и ждёт `ack` / `error` по каждому из них в FIFO-порядке.
         */
        fun sendEnvelopesOneShot(
            wsUrl: String,
            creds: Credentials,
            challengeSigner: (Credentials, String) -> AuthSignature?,
            envelopes: List<Pair<String, JSONObject>>
        ): Map<String, Result<Unit>> {
            if (envelopes.isEmpty()) return emptyMap()
            val outcomes = mutableMapOf<String, Result<Unit>>()
            val socket = openWsSocket(wsUrl, timeoutMs = 15_000)
            try {
                socket.tcpNoDelay = true
                val input = socket.getInputStream()
                val output = socket.getOutputStream()
                if (!performWsHttpUpgrade(wsUrl, input, output)) {
                    envelopes.forEach { outcomes[it.first] = Result.failure(IllegalStateException("ws_upgrade_failed")) }
                    return outcomes
                }
                fun writeJson(obj: JSONObject) {
                    WsFrameCodec.writeFrame(
                        out = output,
                        opcode = WsFrameCodec.OP_TEXT,
                        payload = obj.toString().toByteArray(StandardCharsets.UTF_8),
                        masked = true
                    )
                }
                writeJson(
                    JSONObject().apply {
                        put("type", "auth_init")
                        put("publicId", creds.publicId)
                        put("deviceId", creds.deviceId)
                    }
                )
                val ackedIds = ArrayDeque<String>()
                var authed = false
                while (outcomes.size < envelopes.size) {
                    val frame = WsFrameCodec.readFrame(input) ?: break
                    when (frame.opcode) {
                        WsFrameCodec.OP_PING -> WsFrameCodec.writeFrame(output, WsFrameCodec.OP_PONG, frame.payload, masked = true)
                        WsFrameCodec.OP_CLOSE -> break
                        WsFrameCodec.OP_TEXT -> {
                            val obj = runCatching { JSONObject(String(frame.payload, StandardCharsets.UTF_8)) }.getOrNull()
                                ?: continue
                            when (obj.optString("type")) {
                                "auth_challenge" -> {
                                    val nonce = obj.optString("nonce", "")
                                    val sig = challengeSigner(creds, nonce)
                                        ?: return outcomes.apply {
                                            envelopes.forEach {
                                                if (!containsKey(it.first)) put(it.first, Result.failure(IllegalStateException("sign_failed")))
                                            }
                                        }
                                    writeJson(
                                        JSONObject().apply {
                                            put("type", "auth_verify")
                                            put("publicId", creds.publicId)
                                            put("deviceId", creds.deviceId)
                                            put("ed25519Hex", sig.ed25519Hex)
                                            if (sig.mldsaBase64.isNotBlank()) put("mldsaBase64", sig.mldsaBase64)
                                        }
                                    )
                                }
                                "auth_ack" -> {
                                    authed = true
                                    envelopes.forEach { (id, env) ->
                                        ackedIds.addLast(id)
                                        writeJson(env)
                                    }
                                }
                                "auth_error" -> {
                                    val err = obj.optString("error", "auth_error")
                                    envelopes.forEach {
                                        if (!outcomes.containsKey(it.first)) {
                                            outcomes[it.first] = Result.failure(IllegalStateException(err))
                                        }
                                    }
                                    return outcomes
                                }
                                "ack" -> if (ackedIds.isNotEmpty()) {
                                    outcomes[ackedIds.removeFirst()] = Result.success(Unit)
                                }
                                "" -> {
                                    val err = obj.optString("error", "")
                                    if (err.isNotBlank() && authed && ackedIds.isNotEmpty()) {
                                        outcomes[ackedIds.removeFirst()] = Result.failure(IllegalStateException(err))
                                    }
                                }
                            }
                        }
                    }
                }
                envelopes.forEach { (id, _) ->
                    if (!outcomes.containsKey(id)) {
                        outcomes[id] = Result.failure(IllegalStateException("ws_eof_before_ack"))
                    }
                }
            } catch (t: Throwable) {
                envelopes.forEach { (id, _) ->
                    if (!outcomes.containsKey(id)) {
                        outcomes[id] = Result.failure(t)
                    }
                }
            } finally {
                runCatching { socket.close() }
            }
            return outcomes
        }
    }
}
