package com.anongram.app.features.transfer.sync

import android.content.Context
import com.anongram.app.core.crypto.NativeCryptoBridge
import com.anongram.app.features.auth.data.crypto.KeyGenerator
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import com.anongram.app.features.auth.data.crypto.NativeAuthBridgeAdapter
import com.anongram.app.features.auth.data.remote.AuthRemoteApi
import com.anongram.app.features.auth.data.remote.ServerConfigStore
import com.anongram.app.features.transfer.RelayWsSyncClient
import java.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

/** Verified relay identity, device lists and prekey management for synchronization. */
internal class DeviceDirectory(private val syncScope: CoroutineScope) {
    private val cachedPeerTargets = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, List<Pair<String, ByteArray>>>>()

    suspend fun getPeerTargets(
        context: Context,
        peerPublicId: String
    ): List<Pair<String, ByteArray>> {
        val key = peerPublicId.trim().lowercase()
        val now = System.currentTimeMillis()
        val cached = cachedPeerTargets[key]
        if (cached != null && cached.second.isNotEmpty() && now - cached.first < 60_000L) {
            if (now - cached.first > 20_000L) {
                syncScope.launch { fetchAndCachePeerTargets(context, key) }
            }
            return cached.second
        }
        return fetchAndCachePeerTargets(context, key)
    }

    private suspend fun fetchAndCachePeerTargets(
        context: Context,
        cleanPeerKey: String
    ): List<Pair<String, ByteArray>> {
        val devJson = AuthRemoteApi.fetchAccountDevices(context, cleanPeerKey).getOrNull()
            ?: return cachedPeerTargets[cleanPeerKey]?.second.orEmpty()
        val arr = devJson.optJSONArray("devices") ?: return emptyList()
        val list = buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                if (o.optBoolean("revoked", false)) continue
                val devId = o.optString("deviceIdHex", o.optString("device_id", "")).trim().lowercase()
                val pkHex = o.optString("devicePkHex", o.optString("ed25519VkHex", "")).trim()
                val pkBytes = runCatching { KeyGenerator.hexToBytes(pkHex) }.getOrNull()
                if (devId.isNotBlank() && pkBytes != null && pkBytes.size == 32) {
                    add(devId to pkBytes)
                }
            }
        }
        if (list.isNotEmpty()) {
            cachedPeerTargets[cleanPeerKey] = System.currentTimeMillis() to list
        }
        return list
    }

    private val passportVersionLock = Any()
    private val passportCache = java.util.concurrent.ConcurrentHashMap<String,Pair<Long,JSONObject>>()

    internal suspend fun verifiedDeviceKeys(context: Context, publicId: String): JSONObject? {
        val now = android.os.SystemClock.elapsedRealtime()
        passportCache[publicId]?.takeIf { now - it.first in 0L..10000L }?.let { return it.second }
        val raw = AuthRemoteApi.fetchPassport(context, publicId).getOrNull()
            ?.optString("blobBase64") ?: return null
        val blob = runCatching { Base64.getDecoder().decode(raw) }.getOrNull() ?: return null
        val signed = com.anongram.app.core.crypto.NativeCryptoBridge.verifiedDevices(publicId, blob)
            ?.let { JSONObject(it) } ?: return null
        val version = signed.getLong("version")
        val versions = context.getSharedPreferences("verified_device_versions", Context.MODE_PRIVATE)
        synchronized(passportVersionLock) {
            val previous = versions.getLong(publicId, 0L)
            if (version < previous) return null
            if (version > previous && !versions.edit().putLong(publicId, version).commit()) return null
        }
        val keys = signed.getJSONObject("keys").put("_master",signed.getString("master")).put("_version", version)
            .put("_passportDigest", KeyGenerator.bytesToHex(java.security.MessageDigest.getInstance("SHA-256").digest(blob)))
        if (passportCache.size > 512) passportCache.clear()
        passportCache[publicId] = now to keys
        com.anongram.app.features.push.wake.LockedPreview.rememberVerifiedDevices(context, publicId, keys)
        return keys
    }

    fun loadCredentials(context: Context): RelayWsSyncClient.Credentials? {
        val vault = KeystoreVault(context)
        if (!vault.hasSession()) return null
        val identity = vault.loadIdentity() ?: return null
        val deviceId = vault.loadDeviceIdHex().ifBlank { return null }.lowercase()
        return RelayWsSyncClient.Credentials(
            publicId = identity.publicId.lowercase(),
            deviceId = deviceId,
            isMaster = vault.isMasterDevice()
        )
    }

    internal fun loadMyEd25519Seed(context: Context): ByteArray? {
        val vault = KeystoreVault(context)
        val identity = vault.loadIdentity() ?: return null
        if (vault.isMasterDevice()) {
            vault.resolveMasterSigningSeedHex()?.let { hex ->
                runCatching { KeyGenerator.hexToBytes(hex) }.getOrNull()?.takeIf { it.size == 32 }?.let {
                    return it
                }
            }
            val phrase = vault.loadSeedPhrase()
            if (phrase != null) {
                return KeyGenerator.deriveMasterEd25519SigningSeed(
                    seedPhrase = phrase,
                    passphrase = "",
                    expectedMasterVkHex = identity.masterVkHex
                )
            }
        }
        val hex = vault.loadDeviceSeedHex() ?: return null
        return runCatching { KeyGenerator.hexToBytes(hex) }.getOrNull()?.takeIf { it.size == 32 }
    }

    fun signWsChallenge(
        context: Context,
        creds: RelayWsSyncClient.Credentials,
        nonce: String
    ): RelayWsSyncClient.AuthSignature? {
        val vault = KeystoreVault(context)
        val payload = KeyGenerator.buildAuthSigningMessage(
            action = "ws_auth",
            publicId = creds.publicId,
            nonce = nonce,
            extra = creds.deviceId
        )
        return if (creds.isMaster) {
            val phrase = vault.loadSeedPhrase() ?: return null
            val hybrid = KeyGenerator.signHybridWithSeedPhrase(phrase, payload)
            RelayWsSyncClient.AuthSignature(
                ed25519Hex = hybrid.ed25519Hex,
                mldsaBase64 = hybrid.mldsaBase64
            )
        } else {
            val seedHex = vault.loadDeviceSeedHex() ?: return null
            val nativeJson = NativeAuthBridgeAdapter.signWithDeviceSeedHex(seedHex, payload)
            val parsedEdHex = nativeJson?.let { raw ->
                runCatching {
                    val obj = JSONObject(raw)
                    obj.optString("ed25519Hex", obj.optString("signatureHex", ""))
                }.getOrNull()
            }?.takeIf { it.length == 128 }
            val edHex = parsedEdHex ?: run {
                val bytes = runCatching { KeyGenerator.hexToBytes(seedHex) }.getOrNull() ?: return null
                KeyGenerator.bytesToHex(KeyGenerator.signEd25519(bytes, payload))
            }
            RelayWsSyncClient.AuthSignature(ed25519Hex = edHex, mldsaBase64 = "")
        }
    }

    private data class VerifiedPrekey(val bytes: ByteArray, val until: Long)
    private val hybridPrekeyCache = java.util.concurrent.ConcurrentHashMap<String, VerifiedPrekey>()
    private val publishLock = Mutex()

    @Volatile
    private var publishedHybridPkForId: String? = null

    suspend fun publishHybridPrekeyIfNeeded(context: Context) {
        publishLock.withLock { publishCurrentPrekey(context) }
    }

    private suspend fun publishCurrentPrekey(context: Context) {
        if (!com.anongram.app.features.settings.dev.data.DevModeStore.isNetworkEnabled(context)) return
        val vault = KeystoreVault(context)
        val creds = loadCredentials(context) ?: return
        val (pk, expiry) = vault.publicationKey() ?: return
        if (pk.size != 1600) return
        val pkTag = "${creds.publicId}:${creds.deviceId}:${pk.copyOfRange(0, 8).joinToString("") { "%02x".format(it) }}"
        if (publishedHybridPkForId == pkTag) return

        val x25519Hex = pk.copyOfRange(0, 32).joinToString("") { "%02x".format(it) }
        val mlkemB64 = Base64.getEncoder().encodeToString(pk.copyOfRange(32, 1600))
        runCatching {
            val nonce = com.anongram.app.features.auth.data.remote.AuthRemoteApi
                .fetchChallenge(context, creds.publicId, "update_prekeys")
                .getOrThrow()
            if (loadCredentials(context) != creds) return
            if (!creds.isMaster) {
                val seed = loadMyEd25519Seed(context) ?: return
                try {
                    val encoded = Base64.getEncoder().encodeToString(pk)
                    val transcript = "ANONGRAM_LINKED_KEM_V1|${creds.publicId}|${creds.deviceId}|$expiry|$encoded"
                    val challenge = KeyGenerator.buildAuthSigningMessage("update_prekeys",creds.publicId,nonce,transcript)
                    val linked = JSONObject().apply {
                        put("publicId",creds.publicId)
                        put("deviceId",creds.deviceId)
                        put("expiresAt",expiry)
                        put("pk",encoded)
                        put("nonce",nonce)
                        put("proof",KeyGenerator.bytesToHex(KeyGenerator.signEd25519(seed,transcript.toByteArray())))
                        put("auth",KeyGenerator.bytesToHex(KeyGenerator.signEd25519(seed,challenge)))
                    }
                    if (postSignedKey(context,"linked-prekeys",linked)) publishedHybridPkForId = pkTag
                } finally { seed.fill(0) }
                return
            }
            val phrase = vault.loadSeedPhrase() ?: return
            val msg = com.anongram.app.features.auth.data.crypto.KeyGenerator.buildAuthSigningMessage(
                action = "update_prekeys",
                publicId = creds.publicId,
                nonce = nonce,
                extra = "$x25519Hex:$mlkemB64:$expiry"
            )
            val sig = KeyGenerator.signHybridWithSeedPhrase(phrase, msg)
            val signed = KeyGenerator.signHybridWithSeedPhrase(phrase,
                "ANONGRAM_PREKEY_V1|${creds.publicId}|$x25519Hex|$mlkemB64|$expiry".toByteArray())
            if (signed.mldsaBase64.isBlank() || sig.mldsaBase64.isBlank()) return
            val body = JSONObject().apply {
                put("publicId", creds.publicId)
                put("x25519Hex", x25519Hex)
                put("mlkemBase64", mlkemB64)
                put("expiresAt", expiry)
                put("prekeySignature", JSONObject().apply {
                    put("ed25519Hex", signed.ed25519Hex)
                    put("mldsaBase64", signed.mldsaBase64)
                })
                put("nonce", nonce)
                put("signature", JSONObject().apply {
                    put("ed25519Hex", sig.ed25519Hex)
                    put("mldsaBase64", sig.mldsaBase64)
                })
            }
            if (postSignedKey(context,"prekeys",body)) publishedHybridPkForId = pkTag
        }
    }

    private fun postSignedKey(context: Context,path: String,body: JSONObject): Boolean {
        val baseUrl = ServerConfigStore.getApiBaseUrl(context).trimEnd('/')
        val conn = java.net.URL("$baseUrl/api/v1/$path").openConnection() as javax.net.ssl.HttpsURLConnection
        return try {
            conn.instanceFollowRedirects = false
            conn.requestMethod = "POST"
            conn.connectTimeout = 6000
            conn.readTimeout = 8000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type","application/json")
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            conn.responseCode in 200..299
        } finally { conn.disconnect() }
    }

    fun fetchHybridPrekeyBytes(context: Context, publicId: String, device: String? = null, vk: ByteArray? = null): ByteArray? {
        val clean = publicId.trim().lowercase().removePrefix("dm_").removePrefix("p2p_")
        if (!clean.matches(Regex("[0-9a-f]{64}"))) return null
        val now = System.currentTimeMillis() / 1000L
        val cacheId = if (device == null) clean else "$clean/$device/${KeyGenerator.bytesToHex(vk ?: return null)}"
        hybridPrekeyCache[cacheId]?.takeIf { now < it.until }?.let { return it.bytes }
        return runCatching {
            val baseUrl = ServerConfigStore.getApiBaseUrl(context).trimEnd('/')
            val path = if (device == null) "prekeys/$clean" else "linked-prekeys/$clean/$device"
            val conn = java.net.URL("$baseUrl/api/v1/$path").openConnection() as javax.net.ssl.HttpsURLConnection
            val raw = try {
                conn.instanceFollowRedirects = false
                conn.connectTimeout = 5000
                conn.readTimeout = 5000
                if (conn.responseCode != 200) return null
                conn.inputStream.use { input ->
                    val buf = ByteArray(16385)
                    var size = 0
                    while (size < buf.size) {
                        val n = input.read(buf, size, buf.size - size)
                        if (n < 0) break
                        size += n
                    }
                    if (size == buf.size) return null
                    buf.copyOf(size)
                }
            } finally { conn.disconnect() }
            if (device != null) {
                val data = JSONObject(String(raw, Charsets.UTF_8))
                val until = data.getLong("expiresAt")
                if (until <= now || until > now + 604800L) return null
                val pk = data.getString("pk")
                val signed = "ANONGRAM_LINKED_KEM_V1|$clean|$device|$until|$pk"
                if (!KeyGenerator.verifyEd25519Signature(vk ?: return null,signed.toByteArray(),
                        KeyGenerator.hexToBytes(data.getString("proof")))) return null
                val bytes = Base64.getDecoder().decode(pk).takeIf { it.size == 1600 } ?: return null
                if (hybridPrekeyCache.size >= 1024) hybridPrekeyCache.clear()
                hybridPrekeyCache[cacheId] = VerifiedPrekey(bytes,minOf(until,now+300))
                return bytes
            }
            val result = com.anongram.app.core.crypto.NativeCryptoBridge.verifiedPrekey(clean, raw)
                ?.takeIf { it.size == 1608 } ?: return null
            val expiry = java.nio.ByteBuffer.wrap(result).long
            val pk = result.copyOfRange(8, result.size)
            if (hybridPrekeyCache.size >= 1024) hybridPrekeyCache.clear()
            hybridPrekeyCache[clean] = VerifiedPrekey(pk, minOf(expiry, now + 300))
            pk
        }.getOrNull()
    }
}
