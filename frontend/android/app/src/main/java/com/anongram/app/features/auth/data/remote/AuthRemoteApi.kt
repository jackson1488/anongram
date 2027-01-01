package com.anongram.app.features.auth.data.remote

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * Исключение HTTP API с кодом статуса и очищенным кодом ошибки сервера.
 */
class HttpApiException(
    val statusCode: Int,
    override val message: String,
    val retryAfterSeconds: Long = 0
) : Exception(message)

/**
 * Результат проверки существования аккаунта по логину (`@handle`) или `Public Key`.
 */
data class AccountLookupResult(
    val exists: Boolean,
    val burned: Boolean = false,
    val publicId: String? = null,
    val handle: String? = null
)

data class ResumableMediaUploadInit(
    val uploadId: String,
    val uploadToken: String,
    val chunkSize: Int,
    val uploadedBytes: Long,
    val totalSize: Long
)

data class ResumableMediaChunkOutcome(
    val uploadedBytes: Long,
    val conflictOffset: Boolean = false
)

/**
 * Клиент REST API авторизации, регистрации, поиска, QR device-link и управления устройствами.
 * Все пути, параметры и JSON-поля строго синхронизированы с `backend-rust`.
 */
object AuthRemoteApi {

    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 15_000

    fun isNetworkFailure(throwable: Throwable?): Boolean {
        var cur = throwable
        while (cur != null) {
            if (cur is IOException) return true
            if (cur is HttpApiException && cur.statusCode >= 500) return true
            cur = cur.cause
        }
        return false
    }

    suspend fun fetchChallenge(
        context: Context,
        publicId: String,
        action: String,
        timeoutMs: Int? = null
    ): Result<String> = withContext(Dispatchers.IO) {
        val path = "/api/v1/auth/challenge?publicId=${urlEncode(publicId)}&action=${urlEncode(action)}"
        getJson(context, path, timeoutMs = timeoutMs).mapCatching { json ->
            json.optString("nonce", "").ifBlank {
                throw IllegalStateException("missing_nonce")
            }
        }
    }

    /**
     * Получает доверенное серверное время (мс UTC) из ответа challenge/meta или HTTP-заголовка Date.
     * Возвращает null, если сеть недоступна или dev-режим симулирует оффлайн.
     */
    suspend fun fetchServerTimeMs(
        context: Context,
        publicId: String = "time_sync"
    ): Long? = withContext(Dispatchers.IO) {
        if (!com.anongram.app.features.settings.dev.data.DevModeStore.isNetworkEnabled(context)) {
            return@withContext null
        }
        runCatching {
            val baseUrl = ServerConfigStore.getApiBaseUrl(context).trimEnd('/')
            val path = "/api/v1/auth/challenge?publicId=${urlEncode(publicId.ifBlank { "time_sync" })}&action=burn_cooldown"
            val conn = (URL("$baseUrl$path").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 5_000
                readTimeout = 5_000
                setRequestProperty("Accept", "application/json")
            }
            try {
                val code = conn.responseCode
                val raw = readStream(if (code in 200..299) conn.inputStream else conn.errorStream)
                if (code in 200..299 && raw.isNotBlank()) {
                    val json = runCatching { JSONObject(raw) }.getOrNull()
                    if (json != null) {
                        val msField = json.optLong("serverTimeMs", 0L)
                        if (msField > 1_000_000_000_000L) return@runCatching msField
                        val unixSec = json.optLong("now_unix", json.optLong("nowUnix", 0L))
                        if (unixSec > 1_000_000_000L) return@runCatching unixSec * 1000L
                    }
                }
                val headerDateMs = conn.date
                if (headerDateMs > 1_000_000_000_000L) headerDateMs else null
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
    }

    suspend fun checkHandle(
        context: Context,
        normalizedHandle: String
    ): Result<JSONObject> = withContext(Dispatchers.IO) {
        getJson(context, "/api/v1/handle/check?handle=${urlEncode(normalizedHandle)}")
    }

    suspend fun searchDirectory(
        context: Context,
        query: String
    ): Result<JSONArray> = withContext(Dispatchers.IO) {
        getJson(context, "/api/v1/search?q=${urlEncode(query)}").map { json ->
            json.optJSONArray("results") ?: JSONArray()
        }
    }

    suspend fun resolveKey(
        context: Context,
        keyOrId: String
    ): Result<AccountLookupResult> = withContext(Dispatchers.IO) {
        val res = getJson(context, "/api/v1/account/resolve-key?key=${urlEncode(keyOrId)}")
        res.fold(
            onSuccess = { json ->
                Result.success(
                    AccountLookupResult(
                        exists = json.optBoolean("exists", true),
                        burned = false,
                        publicId = json.optString("publicId", "").ifBlank { null }
                    )
                )
            },
            onFailure = { err ->
                when {
                    err is HttpApiException && err.statusCode == 404 ->
                        Result.success(AccountLookupResult(exists = false))
                    err is HttpApiException && err.statusCode == 410 ->
                        Result.success(AccountLookupResult(exists = false, burned = true))
                    else -> Result.failure(err)
                }
            }
        )
    }

    suspend fun lookupAccountByLogin(
        context: Context,
        loginInput: String
    ): Result<AccountLookupResult> = withContext(Dispatchers.IO) {
        val clean = loginInput.trim()
        if (clean.isEmpty()) return@withContext Result.success(AccountLookupResult(exists = false))

        val strippedHex = clean.removePrefix("0x").removePrefix("0X")
        val looksLikeHex = strippedHex.length >= 16 && strippedHex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }

        if (looksLikeHex && !clean.startsWith("@")) {
            val resolved = resolveKey(context, strippedHex.lowercase())
            if (resolved.isSuccess && (resolved.getOrNull()?.exists == true || resolved.getOrNull()?.burned == true)) {
                return@withContext resolved
            }
            val hits = searchDirectory(context, strippedHex.lowercase()).getOrElse {
                return@withContext resolved
            }
            for (i in 0 until hits.length()) {
                val obj = hits.optJSONObject(i) ?: continue
                val pid = obj.optString("publicId", "")
                val mvk = obj.optString("masterEd25519Hex", "")
                if (pid.equals(strippedHex, ignoreCase = true) || mvk.equals(strippedHex, ignoreCase = true)) {
                    return@withContext Result.success(
                        AccountLookupResult(
                            exists = true,
                            publicId = pid,
                            handle = obj.optString("handle", "").trim()
                                .takeIf { !obj.isNull("handle") && it.isNotBlank() && !it.equals("null", true) }
                        )
                    )
                }
            }
            return@withContext Result.success(AccountLookupResult(exists = false))
        }

        // Поиск по никнейму (@handle)
        val rawHandle = clean.removePrefix("@")
        val hits = searchDirectory(context, rawHandle).getOrElse { err ->
            return@withContext Result.failure(err)
        }
        val targetNorm = rawHandle.lowercase()
        for (i in 0 until hits.length()) {
            val obj = hits.optJSONObject(i) ?: continue
            val h = if (obj.isNull("handle")) "" else obj.optString("handle", "").trim().takeUnless { it.equals("null", true) }.orEmpty()
            if (h.removePrefix("@").equals(targetNorm, ignoreCase = true)) {
                val pid = if (obj.isNull("publicId")) null else obj.optString("publicId", "").trim().takeIf { it.isNotBlank() && !it.equals("null", true) }
                return@withContext Result.success(
                    AccountLookupResult(
                        exists = true,
                        publicId = pid,
                        handle = h.ifBlank { null }
                    )
                )
            }
        }
        Result.success(AccountLookupResult(exists = false))
    }

    suspend fun registerAccount(
        context: Context,
        publicId: String,
        passportBlobBase64: String,
        nonce: String,
        ed25519Hex: String,
        mldsaBase64: String,
        handle: String?,
        liteAuthTokenHex: String?,
        deviceIdHex: String,
        deviceName: String
    ): Result<JSONObject> = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("publicId", publicId)
            put("passportBlobBase64", passportBlobBase64)
            put("nonce", nonce)
            put("signature", JSONObject().apply {
                put("ed25519Hex", ed25519Hex)
                put("mldsaBase64", mldsaBase64)
            })
            if (!handle.isNullOrBlank()) put("handle", handle)
            if (!liteAuthTokenHex.isNullOrBlank()) put("liteAuthTokenHex", liteAuthTokenHex)
            if (deviceIdHex.isNotBlank()) put("deviceIdHex", deviceIdHex)
            if (deviceName.isNotBlank()) put("deviceName", deviceName)
        }
        postJson(context, "/api/v1/account/register", body)
    }

    suspend fun recoverLite(
        context: Context,
        publicId: String?,
        handle: String?,
        liteAuthTokenHex: String,
        newDeviceIdHex: String,
        newDevicePkHex: String,
        newDeviceName: String
    ): Result<JSONObject> = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            if (!publicId.isNullOrBlank()) put("publicId", publicId)
            if (!handle.isNullOrBlank()) put("handle", handle)
            put("liteAuthTokenHex", liteAuthTokenHex)
            put("newDeviceIdHex", newDeviceIdHex)
            put("newDevicePkHex", newDevicePkHex)
            if (newDeviceName.isNotBlank()) put("newDeviceName", newDeviceName)
        }
        postJson(context, "/api/v1/account/recover-lite", body)
    }

    suspend fun fetchPassport(
        context: Context,
        publicId: String
    ): Result<JSONObject> = withContext(Dispatchers.IO) {
        getJson(context, "/api/v1/passport/${urlEncode(publicId)}")
    }

    suspend fun postPassport(
        context: Context,
        publicId: String,
        passportBlobBase64: String,
        nonce: String,
        ed25519Hex: String,
        mldsaBase64: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("publicId", publicId)
            put("passportBlobBase64", passportBlobBase64)
            put("nonce", nonce)
            put("signature", JSONObject().apply {
                put("ed25519Hex", ed25519Hex)
                put("mldsaBase64", mldsaBase64)
            })
        }
        postJson(context, "/api/v1/passport", body).map { Unit }
    }

    suspend fun burnAccount(
        context: Context,
        publicId: String,
        nonce: String,
        ed25519Hex: String,
        mldsaBase64: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("publicId", publicId)
            put("nonce", nonce)
            put("signature", JSONObject().apply {
                put("ed25519Hex", ed25519Hex)
                put("mldsaBase64", mldsaBase64)
            })
        }
        postJson(context, "/api/v1/account/burn", body).map { Unit }
    }

    suspend fun initDeviceLink(
        context: Context,
        ephemeralKemPkB64: String,
        deviceName: String,
        platform: String = "android",
        appVersion: String = ""
    ): Result<JSONObject> = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("ephemeralKemPkB64", ephemeralKemPkB64)
            put("deviceName", deviceName)
            if (platform.isNotBlank()) put("platform", platform)
            if (appVersion.isNotBlank()) put("appVersion", appVersion)
        }
        postJson(context, "/api/v1/device-link/init", body)
    }

    suspend fun fetchLinkSession(
        context: Context,
        sessionId: String
    ): Result<JSONObject> = withContext(Dispatchers.IO) {
        getJson(context, "/api/v1/device-link/session/${urlEncode(sessionId)}")
    }

    suspend fun rejectDeviceLink(
        context: Context,
        sessionId: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("sessionId", sessionId)
        }
        postJson(context, "/api/v1/device-link/reject", body).map { Unit }
    }

    suspend fun approveDeviceLink(
        context: Context,
        sessionId: String,
        publicId: String,
        nonce: String,
        ed25519Hex: String,
        mldsaBase64: String,
        passportBlobBase64: String,
        newDeviceIdHex: String,
        newDevicePkHex: String,
        newDeviceName: String,
        encryptedArchiveB64: String,
        platform: String = "",
        appVersion: String = "",
        acceptSecretChats: Boolean = true,
        acceptCalls: Boolean = true
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("sessionId", sessionId)
            put("publicId", publicId)
            put("nonce", nonce)
            put("signature", JSONObject().apply {
                put("ed25519Hex", ed25519Hex)
                put("mldsaBase64", mldsaBase64)
            })
            put("passportBlobBase64", passportBlobBase64)
            put("newDeviceIdHex", newDeviceIdHex)
            put("newDevicePkHex", newDevicePkHex)
            if (newDeviceName.isNotBlank()) put("newDeviceName", newDeviceName)
            if (platform.isNotBlank()) put("platform", platform)
            if (appVersion.isNotBlank()) put("appVersion", appVersion)
            put("acceptSecretChats", acceptSecretChats)
            put("acceptCalls", acceptCalls)
            put("encryptedArchiveB64", encryptedArchiveB64)
        }
        postJson(context, "/api/v1/device-link/approve", body).map { Unit }
    }

    suspend fun approveDeviceLinkDelegated(
        context: Context,
        sessionId: String,
        publicId: String,
        nonce: String,
        approverDeviceIdHex: String,
        approverEd25519Hex: String,
        newDeviceIdHex: String,
        newDevicePkHex: String,
        newDeviceName: String,
        encryptedArchiveB64: String,
        platform: String = "",
        appVersion: String = "",
        acceptSecretChats: Boolean = true,
        acceptCalls: Boolean = true
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("sessionId", sessionId)
            put("publicId", publicId)
            put("nonce", nonce)
            put("approverDeviceIdHex", approverDeviceIdHex)
            put("approverEd25519Hex", approverEd25519Hex)
            put("newDeviceIdHex", newDeviceIdHex)
            put("newDevicePkHex", newDevicePkHex)
            if (newDeviceName.isNotBlank()) put("newDeviceName", newDeviceName)
            if (platform.isNotBlank()) put("platform", platform)
            if (appVersion.isNotBlank()) put("appVersion", appVersion)
            put("acceptSecretChats", acceptSecretChats)
            put("acceptCalls", acceptCalls)
            put("encryptedArchiveB64", encryptedArchiveB64)
        }
        postJson(context, "/api/v1/device-link/approve", body).map { Unit }
    }

    suspend fun fetchAccountDevices(
        context: Context,
        publicId: String
    ): Result<JSONObject> = withContext(Dispatchers.IO) {
        val clean = publicId.trim().removePrefix("0x").lowercase()
        val headers = buildSignedReadHeaders(context, "devices_list", clean)
        getJson(context, "/api/v1/account/${urlEncode(clean)}/devices", headers)
    }

    suspend fun updateDeviceCapabilities(
        context: Context,
        publicId: String,
        deviceIdHex: String,
        acceptSecretChats: Boolean,
        acceptCalls: Boolean,
        nonce: String,
        ed25519Hex: String,
        mldsaBase64: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("publicId", publicId)
            put("deviceIdHex", deviceIdHex)
            put("acceptSecretChats", acceptSecretChats)
            put("acceptCalls", acceptCalls)
            put("nonce", nonce)
            put("signature", JSONObject().apply {
                put("ed25519Hex", ed25519Hex)
                put("mldsaBase64", mldsaBase64)
            })
        }
        postJson(context, "/api/v1/device/capabilities", body).map { Unit }
    }

    suspend fun setDevicePermissions(
        context: Context,
        publicId: String,
        targetDeviceIdHex: String,
        canSend: Boolean,
        canDeleteEveryone: Boolean,
        canManageDevices: Boolean,
        nonce: String,
        ed25519Hex: String,
        mldsaBase64: String,
        policy: com.anongram.app.features.settings.devices.remote.domain.DeviceRemotePolicy? = null
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("publicId", publicId)
            put("targetDeviceId", targetDeviceIdHex)
            put("canSend", policy?.canSend ?: canSend)
            put("canDeleteEveryone", policy?.canDeleteMessages ?: canDeleteEveryone)
            put("canManageDevices", policy?.canManageDevices ?: canManageDevices)
            if (policy != null) {
                put("acceptCalls", policy.acceptCalls)
                put("canDeleteMessages", policy.canDeleteMessages)
                put("canClearHistory", policy.canClearHistory)
                put("canForwardMessages", policy.canForwardMessages)
                put("canDeleteContacts", policy.canDeleteContacts)
                put("canEditContacts", policy.canEditContacts)
                put("canEditPrivacy", policy.canEditPrivacy)
                put("canEditProfile", policy.canEditProfile)
                put("canEditAvatars", policy.canEditAvatars)
                put("canSyncDrafts", policy.canSyncDrafts)
                put("sessionExpiresAtSec", policy.sessionExpiresAtSec)
                put("policyJson", policy.toJsonString())
            }
            put("nonce", nonce)
            put("signature", JSONObject().apply {
                put("ed25519Hex", ed25519Hex)
                put("mldsaBase64", mldsaBase64)
            })
        }
        postJson(context, "/api/v1/devices/permissions", body).map { Unit }
    }

    suspend fun activateOfflineCert(
        context: Context,
        cert: com.anongram.app.features.transfer.offline.domain.OfflineDeviceCert,
        nonce: String,
        deviceNonceEd25519Hex: String
    ): Result<JSONObject> = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("publicId", cert.publicId)
            put("deviceIdHex", cert.deviceIdHex)
            put("devicePkHex", cert.devicePkHex)
            put("deviceName", cert.deviceName)
            put("platform", cert.platform)
            put("appVersion", cert.appVersion)
            put("issuedAt", cert.issuedAtSec)
            put("expiresAt", cert.expiresAtSec)
            put("canSend", cert.canSend)
            put("canDeleteEveryone", cert.canDeleteEveryone)
            put("canManageDevices", cert.canManageDevices)
            put("certEd25519Hex", cert.certEd25519Hex)
            if (cert.certMldsaBase64.isNotBlank()) {
                put("certMldsaBase64", cert.certMldsaBase64)
            }
            cert.delegationCert?.let { put("delegationCert", it.toJson()) }
            put("nonce", nonce)
            put("deviceNonceEd25519Hex", deviceNonceEd25519Hex)
        }
        postJson(context, "/api/v1/devices/activate-offline-cert", body)
    }

    suspend fun selfLogoutLinkedDevice(
        context: Context,
        publicId: String,
        deviceIdHex: String,
        nonce: String,
        ed25519Hex: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("publicId", publicId)
            put("deviceIdHex", deviceIdHex)
            put("nonce", nonce)
            put("ed25519Hex", ed25519Hex)
        }
        postJson(context, "/api/v1/device/self-logout", body).map { Unit }
    }

    suspend fun revokeOtherDevices(
        context: Context,
        publicId: String,
        keepDeviceIdHex: String,
        nonce: String,
        ed25519Hex: String,
        mldsaBase64: String,
        passportBlobBase64: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("publicId", publicId)
            put("keepDeviceIdHex", keepDeviceIdHex)
            put("nonce", nonce)
            put("signature", JSONObject().apply {
                put("ed25519Hex", ed25519Hex)
                put("mldsaBase64", mldsaBase64)
            })
            put("passportBlobBase64", passportBlobBase64)
        }
        postJson(context, "/api/v1/device/revoke-others", body).map { Unit }
    }

    suspend fun updateSessionAutoTerminateTtl(
        context: Context,
        publicId: String,
        ttlSecs: Long,
        nonce: String,
        ed25519Hex: String,
        mldsaBase64: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("publicId", publicId)
            put("ttlSecs", ttlSecs)
            put("nonce", nonce)
            put("signature", JSONObject().apply {
                put("ed25519Hex", ed25519Hex)
                put("mldsaBase64", mldsaBase64)
            })
        }
        postJson(context, "/api/v1/account/session-ttl", body).map { Unit }
    }

    suspend fun deleteSessionHistory(
        context: Context,
        publicId: String,
        deviceIds: List<String>,
        nonce: String,
        ed25519Hex: String,
        mldsaBase64: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("publicId", publicId)
            put("deviceIds", org.json.JSONArray().apply { deviceIds.forEach { put(it) } })
            put("nonce", nonce)
            put("signature", JSONObject().apply {
                put("ed25519Hex", ed25519Hex)
                put("mldsaBase64", mldsaBase64)
            })
        }
        postJson(context, "/api/v1/device/history/delete", body).map { Unit }
    }

    suspend fun pollDeviceLink(
        context: Context,
        sessionId: String
    ): Result<JSONObject> = withContext(Dispatchers.IO) {
        getJson(context, "/api/v1/device-link/poll/${urlEncode(sessionId)}")
    }

    suspend fun ackDeviceLink(
        context: Context,
        sessionId: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("sessionId", sessionId)
        }
        postJson(context, "/api/v1/device-link/ack", body).map { Unit }
    }

    suspend fun uploadTransferChunk(
        context: Context,
        sessionId: String,
        publicId: String,
        seq: Long,
        kind: String,
        isFinal: Boolean,
        encryptedChunkB64: String
    ): Result<JSONObject> = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("publicId", publicId)
            put("seq", seq)
            put("kind", kind)
            put("isFinal", isFinal)
            put("encryptedChunkB64", encryptedChunkB64)
        }
        postJson(context, "/api/v1/device-link/chunk/${urlEncode(sessionId)}", body)
    }

    suspend fun fetchTransferChunks(
        context: Context,
        sessionId: String,
        afterSeq: Long = -1L,
        limit: Int = 6
    ): Result<JSONObject> = withContext(Dispatchers.IO) {
        getJson(
            context,
            "/api/v1/device-link/chunks/${urlEncode(sessionId)}?afterSeq=$afterSeq&limit=$limit"
        )
    }

    suspend fun ackTransferChunks(
        context: Context,
        sessionId: String,
        upToSeq: Long
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("sessionId", sessionId)
            put("upToSeq", upToSeq)
        }
        postJson(context, "/api/v1/device-link/chunk-ack", body).map { Unit }
    }

    suspend fun revokeDevice(
        context: Context,
        publicId: String,
        revokedDeviceIdHex: String,
        nonce: String,
        ed25519Hex: String,
        mldsaBase64: String,
        passportBlobBase64: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("publicId", publicId)
            put("revokedDeviceIdHex", revokedDeviceIdHex)
            put("nonce", nonce)
            put("signature", JSONObject().apply {
                put("ed25519Hex", ed25519Hex)
                put("mldsaBase64", mldsaBase64)
            })
            put("passportBlobBase64", passportBlobBase64)
        }
        postJson(context, "/api/v1/device/revoke", body).map { Unit }
    }

    data class RemoteAccountProfileMeta(
        val publicId: String = "",
        val masterVkHex: String = "",
        val displayName: String = "",
        val handle: String = "",
        val bio: String = "",
        val birthday: String = "",
        val avatarSpec: String,
        val avatarsJson: String,
        val profileAppearanceJson: String,
        val updatedAt: Long,
        val online: Boolean = false,
        val lastSeenSec: Long = 0L,
        val hideLastSeen: Boolean = false,
        val hideAvatar: Boolean = false,
        val hideBio: Boolean = false,
        val hideBirthday: Boolean = false,
        val allowVoice: Boolean = true,
        val allowVideo: Boolean = true,
        val allowCalls: Boolean = true,
        val allowTyping: Boolean = true,
        val blocked: Boolean = false
    )

    private fun JSONObject.optNonNullString(key: String): String {
        if (isNull(key)) return ""
        val v = optString(key, "").trim()
        return if (v.equals("null", ignoreCase = true)) "" else v
    }

    suspend fun fetchAccountProfileMeta(
        context: Context,
        publicId: String,
        viewerPublicId: String = ""
    ): Result<RemoteAccountProfileMeta> = withContext(Dispatchers.IO) {
        val clean = publicId.trim().removePrefix("dm_").removePrefix("p2p_").removePrefix("0x").lowercase()
        val cleanViewer = viewerPublicId.trim().removePrefix("0x").lowercase()
        val suffix = if (cleanViewer.isNotBlank()) "?viewer=${urlEncode(cleanViewer)}" else ""
        val headers = buildSignedReadHeaders(context, "profile_view", clean)
        getJson(context, "/api/v1/account/${urlEncode(clean)}/avatar$suffix", headers).map { json ->
            RemoteAccountProfileMeta(
                publicId = json.optNonNullString("publicId").ifBlank { clean },
                masterVkHex = json.optNonNullString("masterVkHex"),
                displayName = json.optNonNullString("displayName"),
                handle = json.optNonNullString("handle"),
                bio = json.optNonNullString("bio"),
                birthday = json.optNonNullString("birthday"),
                avatarSpec = json.optNonNullString("avatarSpec"),
                avatarsJson = json.optNonNullString("avatarsJson"),
                profileAppearanceJson = json.optNonNullString("profileAppearanceJson"),
                updatedAt = json.optLong("avatarUpdatedAt", 0L),
                online = json.optBoolean("online", false),
                lastSeenSec = json.optLong("lastSeenSec", 0L),
                hideLastSeen = json.optBoolean("hideLastSeen", false),
                hideAvatar = json.optBoolean("hideAvatar", false),
                hideBio = json.optBoolean("hideBio", false),
                hideBirthday = json.optBoolean("hideBirthday", false),
                allowVoice = json.optBoolean("allowVoice", true),
                allowVideo = json.optBoolean("allowVideo", true),
                allowCalls = json.optBoolean("allowCalls", true),
                allowTyping = json.optBoolean("allowTyping", true),
                blocked = json.optBoolean("blocked", false)
            )
        }
    }

    suspend fun fetchAccountAvatar(
        context: Context,
        publicId: String
    ): Result<Pair<String, Long>> = fetchAccountProfileMeta(context, publicId).map { meta ->
        meta.avatarSpec to meta.updatedAt
    }

    suspend fun fetchKeyProof(
        context: Context,
        publicId: String
    ): Result<JSONObject> = withContext(Dispatchers.IO) {
        val cleanId = publicId.trim().lowercase().removePrefix("dm_").removePrefix("p2p_")
        getJson(context, "/api/v1/account/${urlEncode(cleanId)}/key-proof")
    }

    suspend fun setInactivityTtl(
        context: Context,
        publicId: String,
        deviceIdHex: String,
        inactivityTtlSecs: Long,
        nonce: String,
        ed25519Hex: String,
        mldsaBase64: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("publicId", publicId)
            if (deviceIdHex.isNotBlank()) put("deviceIdHex", deviceIdHex)
            put("inactivityTtlSecs", inactivityTtlSecs)
            put("nonce", nonce)
            put("ed25519Hex", ed25519Hex)
            if (mldsaBase64.isNotBlank()) put("mldsaBase64", mldsaBase64)
        }
        postJson(context, "/api/v1/account/inactivity-ttl", body).map { Unit }
    }

    suspend fun publishAccountAvatar(
        context: Context,
        publicId: String,
        deviceIdHex: String,
        avatarSpec: String,
        nonce: String,
        ed25519Hex: String,
        mldsaBase64: String,
        avatarsJson: String = ""
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("publicId", publicId)
            if (deviceIdHex.isNotBlank()) put("deviceIdHex", deviceIdHex)
            put("avatarSpec", avatarSpec)
            if (avatarsJson.isNotBlank()) put("avatarsJson", avatarsJson)
            put("nonce", nonce)
            put("ed25519Hex", ed25519Hex)
            if (mldsaBase64.isNotBlank()) put("mldsaBase64", mldsaBase64)
        }
        postJson(context, "/api/v1/account/avatar", body).map { Unit }
    }

    suspend fun publishAccountAppearance(
        context: Context,
        publicId: String,
        deviceIdHex: String,
        profileAppearanceJson: String,
        nonce: String,
        ed25519Hex: String,
        mldsaBase64: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("publicId", publicId)
            if (deviceIdHex.isNotBlank()) put("deviceIdHex", deviceIdHex)
            put("profileAppearanceJson", profileAppearanceJson)
            put("nonce", nonce)
            put("ed25519Hex", ed25519Hex)
            if (mldsaBase64.isNotBlank()) put("mldsaBase64", mldsaBase64)
        }
        postJson(context, "/api/v1/account/appearance", body).map { Unit }
    }

    suspend fun publishAccountProfile(
        context: Context,
        publicId: String,
        deviceIdHex: String,
        nonce: String,
        ed25519Hex: String,
        mldsaBase64: String,
        displayName: String? = null,
        handle: String? = null,
        bio: String? = null,
        birthday: String? = null,
        hideLastSeen: Boolean? = null,
        hideAvatar: Boolean? = null,
        hideBio: Boolean? = null,
        hideBirthday: Boolean? = null,
        allowVoice: Boolean? = null,
        allowVideo: Boolean? = null,
        allowCalls: Boolean? = null,
        allowTyping: Boolean? = null,
        invitePolicy: String? = null
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("publicId", publicId)
            if (deviceIdHex.isNotBlank()) put("deviceIdHex", deviceIdHex)
            displayName?.let { put("displayName", it) }
            handle?.let { put("handle", it) }
            bio?.let { put("bio", it) }
            birthday?.let { put("birthday", it) }
            hideLastSeen?.let { put("hideLastSeen", it) }
            hideAvatar?.let { put("hideAvatar", it) }
            hideBio?.let { put("hideBio", it) }
            hideBirthday?.let { put("hideBirthday", it) }
            allowVoice?.let { put("allowVoice", it) }
            allowVideo?.let { put("allowVideo", it) }
            allowCalls?.let { put("allowCalls", it) }
            allowTyping?.let { put("allowTyping", it) }
            invitePolicy?.let { put("invitePolicy", it) }
            put("nonce", nonce)
            put("ed25519Hex", ed25519Hex)
            if (mldsaBase64.isNotBlank()) put("mldsaBase64", mldsaBase64)
        }
        postJson(context, "/api/v1/account/profile", body).map { Unit }
    }

    suspend fun sendRelayEnvelopeHttp(
        context: Context,
        publicId: String,
        deviceIdHex: String,
        envelope: JSONObject,
        nonce: String,
        ed25519Hex: String,
        mldsaBase64: String
    ): Result<JSONObject> = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("publicId", publicId)
            if (deviceIdHex.isNotBlank()) put("deviceIdHex", deviceIdHex)
            put("envelope", envelope)
            put("nonce", nonce)
            put("ed25519Hex", ed25519Hex)
            if (mldsaBase64.isNotBlank()) put("mldsaBase64", mldsaBase64)
        }
        postJson(context, "/api/v1/relay/send", body)
    }

    data class RelayPullPage(
        val envelopes: List<JSONObject>,
        val hasMore: Boolean,
        val nextNonce: String? = null
    )

    suspend fun pullRelayEnvelopesHttp(
        context: Context,
        publicId: String,
        deviceIdHex: String,
        nonce: String,
        ed25519Hex: String,
        mldsaBase64: String,
        sinceSeq: Long? = null,
        ackUpTo: Long? = null,
        ackSeqs: List<Long>? = null,
        ackOnly: Boolean = false
    ): Result<RelayPullPage> = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("publicId", publicId)
            if (deviceIdHex.isNotBlank()) put("deviceIdHex", deviceIdHex)
            put("nonce", nonce)
            put("wantNextChallenge", true)
            if (ackOnly) put("ackOnly", true)
            put("ed25519Hex", ed25519Hex)
            if (mldsaBase64.isNotBlank()) put("mldsaBase64", mldsaBase64)
            if (sinceSeq != null) put("sinceSeq", sinceSeq)
            if (ackUpTo != null && ackUpTo > 0L) put("ackUpTo", ackUpTo)
            if (!ackSeqs.isNullOrEmpty()) {
                val arr = org.json.JSONArray()
                ackSeqs.filter { it > 0L }.distinct().forEach { arr.put(it) }
                if (arr.length() > 0) put("ackSeqs", arr)
            }
        }
        postJson(context, "/api/v1/relay/pull", body).map { resp ->
            val arr = resp.optJSONArray("envelopes") ?: org.json.JSONArray()
            val list = buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let(::add)
                }
            }
            RelayPullPage(
                envelopes = list,
                hasMore = resp.optBoolean("hasMore", false),
                nextNonce = resp.optJSONObject("nextChallenge")?.optString("nonce")?.takeIf(String::isNotBlank)
            )
        }
    }

    suspend fun uploadEncryptedMedia(
        context: Context,
        publicId: String,
        deviceIdHex: String,
        nonce: String,
        signatureHex: String,
        expectedAcks: Int,
        cipherBytes: ByteArray
    ): Result<String> = uploadEncryptedMediaStream(
        context = context,
        publicId = publicId,
        deviceIdHex = deviceIdHex,
        nonce = nonce,
        signatureHex = signatureHex,
        expectedAcks = expectedAcks,
        totalLength = cipherBytes.size.toLong()
    ) { os ->
        os.write(cipherBytes)
    }

    suspend fun uploadEncryptedMediaFile(
        context: Context,
        publicId: String,
        deviceIdHex: String,
        nonce: String,
        signatureHex: String,
        expectedAcks: Int,
        cipherFile: java.io.File,
        cancelTag: String? = null,
        onProgress: ((bytesSent: Long, totalBytes: Long) -> Unit)? = null
    ): Result<String> {
        val total = cipherFile.length()
        return uploadEncryptedMediaStream(
            context = context,
            publicId = publicId,
            deviceIdHex = deviceIdHex,
            nonce = nonce,
            signatureHex = signatureHex,
            expectedAcks = expectedAcks,
            totalLength = total,
            cancelTag = cancelTag
        ) { os ->
            var sent = 0L
            onProgress?.invoke(0L, total)
            java.io.BufferedInputStream(java.io.FileInputStream(cipherFile), 64 * 1024).use { fis ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    if (com.anongram.app.features.chats.media.MediaUploadTracker.isMessageCancelled(cancelTag)) {
                        throw kotlinx.coroutines.CancellationException("upload_cancelled")
                    }
                    val n = fis.read(buf)
                    if (n <= 0) break
                    os.write(buf, 0, n)
                    sent += n
                    onProgress?.invoke(sent, total)
                }
            }
        }
    }

    private suspend fun uploadEncryptedMediaStream(
        context: Context,
        publicId: String,
        deviceIdHex: String,
        nonce: String,
        signatureHex: String,
        expectedAcks: Int,
        totalLength: Long,
        cancelTag: String? = null,
        writeBody: (java.io.OutputStream) -> Unit
    ): Result<String> = withContext(Dispatchers.IO) {
        if (!com.anongram.app.features.settings.dev.data.DevModeStore.isNetworkEnabled(context)) {
            return@withContext Result.failure(IOException("dev_simulated_offline"))
        }
        if (com.anongram.app.features.chats.media.MediaUploadTracker.isMessageCancelled(cancelTag)) {
            return@withContext Result.failure(kotlinx.coroutines.CancellationException("upload_cancelled"))
        }
        runCatching {
            val baseUrl = ServerConfigStore.getApiBaseUrl(context).trimEnd('/')
            val conn = (URL("$baseUrl/api/v1/media/upload").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 20_000
                readTimeout = 900_000
                doOutput = true
                setRequestProperty("Content-Type", "application/octet-stream")
                setRequestProperty("Accept", "application/json")
                setRequestProperty("X-AnonGram-PublicId", publicId)
                setRequestProperty("X-AnonGram-DeviceId", deviceIdHex)
                setRequestProperty("X-AnonGram-Nonce", nonce)
                setRequestProperty("X-AnonGram-Signature", signatureHex)
                setRequestProperty("X-AnonGram-Expected-Acks", expectedAcks.coerceIn(1, 32).toString())
            }
            com.anongram.app.features.chats.media.MediaUploadTracker.attachHttpConnection(cancelTag, conn)
            try {
                conn.setFixedLengthStreamingMode(totalLength)
                conn.outputStream.use { os ->
                    writeBody(os)
                    os.flush()
                }
                val code = conn.responseCode
                val raw = readStream(if (code in 200..299) conn.inputStream else conn.errorStream)
                if (code !in 200..299) {
                    throw HttpApiException(code, parseErrorMessage(raw, code))
                }
                JSONObject(raw).optString("blobId", "").ifBlank {
                    throw IllegalStateException("missing_blob_id")
                }
            } finally {
                com.anongram.app.features.chats.media.MediaUploadTracker.detachHttpConnection(cancelTag, conn)
                conn.disconnect()
            }
        }
    }

    suspend fun initResumableMediaUpload(
        context: Context,
        publicId: String,
        deviceIdHex: String,
        nonce: String,
        signatureHex: String,
        totalSize: Long,
        expectedAcks: Int
    ): Result<ResumableMediaUploadInit> = withContext(Dispatchers.IO) {
        if (!com.anongram.app.features.settings.dev.data.DevModeStore.isNetworkEnabled(context)) {
            return@withContext Result.failure(IOException("dev_simulated_offline"))
        }
        runCatching {
            val baseUrl = ServerConfigStore.getApiBaseUrl(context).trimEnd('/')
            val conn = (URL("$baseUrl/api/v1/media/upload/init").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                doOutput = true
                setRequestProperty("Accept", "application/json")
                setRequestProperty("X-AnonGram-PublicId", publicId)
                setRequestProperty("X-AnonGram-DeviceId", deviceIdHex)
                setRequestProperty("X-AnonGram-Nonce", nonce)
                setRequestProperty("X-AnonGram-Signature", signatureHex)
                setRequestProperty("X-AnonGram-Total-Size", totalSize.toString())
                setRequestProperty("X-AnonGram-Expected-Acks", expectedAcks.coerceIn(1, 32).toString())
                setFixedLengthStreamingMode(0)
            }
            try {
                conn.outputStream.use {}
                val code = conn.responseCode
                val raw = readStream(if (code in 200..299) conn.inputStream else conn.errorStream)
                if (code !in 200..299) {
                    throw HttpApiException(code, parseErrorMessage(raw, code))
                }
                val j = JSONObject(raw)
                ResumableMediaUploadInit(
                    uploadId = j.getString("uploadId"),
                    uploadToken = j.getString("uploadToken"),
                    chunkSize = j.optInt("chunkSize", 4 * 1024 * 1024).coerceAtLeast(256 * 1024),
                    uploadedBytes = j.optLong("uploadedBytes", 0L),
                    totalSize = j.optLong("totalSize", totalSize)
                )
            } finally {
                conn.disconnect()
            }
        }
    }

    suspend fun getResumableMediaUploadStatus(
        context: Context,
        uploadId: String,
        uploadToken: String
    ): Result<Long> = withContext(Dispatchers.IO) {
        getJson(
            context = context,
            path = "/api/v1/media/upload/${urlEncode(uploadId)}/status",
            extraHeaders = mapOf("X-AnonGram-Upload-Token" to uploadToken)
        ).map { it.optLong("uploadedBytes", 0L) }
    }

    suspend fun uploadResumableMediaChunk(
        context: Context,
        uploadId: String,
        uploadToken: String,
        offset: Long,
        chunkLen: Long,
        cipherFile: java.io.File,
        cancelTag: String? = null,
        onChunkProgress: ((sentInChunk: Long) -> Unit)? = null
    ): Result<ResumableMediaChunkOutcome> = withContext(Dispatchers.IO) {
        if (!com.anongram.app.features.settings.dev.data.DevModeStore.isNetworkEnabled(context)) {
            return@withContext Result.failure(IOException("dev_simulated_offline"))
        }
        if (com.anongram.app.features.chats.media.MediaUploadTracker.isMessageCancelled(cancelTag)) {
            return@withContext Result.failure(kotlinx.coroutines.CancellationException("upload_cancelled"))
        }
        runCatching {
            val baseUrl = ServerConfigStore.getApiBaseUrl(context).trimEnd('/')
            val conn = (URL("$baseUrl/api/v1/media/upload/${urlEncode(uploadId)}/chunk").openConnection() as HttpURLConnection).apply {
                requestMethod = "PUT"
                connectTimeout = 20_000
                readTimeout = 120_000
                doOutput = true
                setRequestProperty("Content-Type", "application/octet-stream")
                setRequestProperty("Accept", "application/json")
                setRequestProperty("X-AnonGram-Upload-Token", uploadToken)
                setRequestProperty("X-AnonGram-Offset", offset.toString())
            }
            com.anongram.app.features.chats.media.MediaUploadTracker.attachHttpConnection(cancelTag, conn)
            try {
                conn.setFixedLengthStreamingMode(chunkLen)
                conn.outputStream.use { os ->
                    java.io.RandomAccessFile(cipherFile, "r").use { raf ->
                        raf.seek(offset)
                        val buf = ByteArray(64 * 1024)
                        var remaining = chunkLen
                        var sent = 0L
                        while (remaining > 0L) {
                            if (com.anongram.app.features.chats.media.MediaUploadTracker.isMessageCancelled(cancelTag)) {
                                throw kotlinx.coroutines.CancellationException("upload_cancelled")
                            }
                            val toRead = minOf(buf.size.toLong(), remaining).toInt()
                            val n = raf.read(buf, 0, toRead)
                            if (n <= 0) break
                            os.write(buf, 0, n)
                            sent += n
                            remaining -= n
                            onChunkProgress?.invoke(sent)
                        }
                    }
                    os.flush()
                }
                val code = conn.responseCode
                val raw = readStream(if (code in 200..299) conn.inputStream else conn.errorStream)
                if (code == 409) {
                    val j = runCatching { JSONObject(raw) }.getOrNull()
                    return@runCatching ResumableMediaChunkOutcome(
                        uploadedBytes = j?.optLong("uploadedBytes", 0L) ?: 0L,
                        conflictOffset = true
                    )
                }
                if (code !in 200..299) {
                    throw HttpApiException(code, parseErrorMessage(raw, code))
                }
                val j = JSONObject(raw)
                ResumableMediaChunkOutcome(
                    uploadedBytes = j.optLong("uploadedBytes", offset + chunkLen),
                    conflictOffset = false
                )
            } finally {
                com.anongram.app.features.chats.media.MediaUploadTracker.detachHttpConnection(cancelTag, conn)
                conn.disconnect()
            }
        }
    }

    suspend fun finishResumableMediaUpload(
        context: Context,
        uploadId: String,
        uploadToken: String
    ): Result<String> = withContext(Dispatchers.IO) {
        if (!com.anongram.app.features.settings.dev.data.DevModeStore.isNetworkEnabled(context)) {
            return@withContext Result.failure(IOException("dev_simulated_offline"))
        }
        runCatching {
            val baseUrl = ServerConfigStore.getApiBaseUrl(context).trimEnd('/')
            val conn = (URL("$baseUrl/api/v1/media/upload/${urlEncode(uploadId)}/finish").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = 60_000
                doOutput = true
                setRequestProperty("Accept", "application/json")
                setRequestProperty("X-AnonGram-Upload-Token", uploadToken)
                setFixedLengthStreamingMode(0)
            }
            try {
                conn.outputStream.use {}
                val code = conn.responseCode
                val raw = readStream(if (code in 200..299) conn.inputStream else conn.errorStream)
                if (code !in 200..299) {
                    throw HttpApiException(code, parseErrorMessage(raw, code))
                }
                JSONObject(raw).optString("blobId", "").ifBlank {
                    throw IllegalStateException("missing_blob_id")
                }
            } finally {
                conn.disconnect()
            }
        }
    }

    suspend fun downloadEncryptedMediaToFile(
        context: Context,
        blobId: String,
        destFile: java.io.File,
        cancelDownloadFileId: String? = null
    ): Result<java.io.File> = withContext(Dispatchers.IO) {
        if (!com.anongram.app.features.settings.dev.data.DevModeStore.isNetworkEnabled(context)) {
            return@withContext Result.failure(IOException("dev_simulated_offline"))
        }
        if (com.anongram.app.features.transfer.RelayMediaTransferManager.isDownloadCancelled(cancelDownloadFileId)) {
            return@withContext Result.failure(kotlinx.coroutines.CancellationException("download_cancelled"))
        }
        runCatching {
            val baseUrl = ServerConfigStore.getApiBaseUrl(context).trimEnd('/')
            val conn = (URL("$baseUrl/api/v1/media/${urlEncode(blobId)}").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 20_000
                readTimeout = 180_000
            }
            com.anongram.app.features.transfer.RelayMediaTransferManager.attachDownloadConnection(cancelDownloadFileId, conn)
            try {
                val code = conn.responseCode
                if (code !in 200..299) {
                    val raw = readStream(conn.errorStream)
                    throw HttpApiException(code, parseErrorMessage(raw, code))
                }
                destFile.parentFile?.mkdirs()
                conn.inputStream.use { input ->
                    java.io.BufferedOutputStream(java.io.FileOutputStream(destFile), 64 * 1024).use { output ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            if (com.anongram.app.features.transfer.RelayMediaTransferManager.isDownloadCancelled(cancelDownloadFileId)) {
                                throw kotlinx.coroutines.CancellationException("download_cancelled")
                            }
                            val n = input.read(buf)
                            if (n <= 0) break
                            output.write(buf, 0, n)
                        }
                        output.flush()
                    }
                }
                destFile
            } finally {
                com.anongram.app.features.transfer.RelayMediaTransferManager.detachDownloadConnection(cancelDownloadFileId, conn)
                conn.disconnect()
            }
        }
    }

    suspend fun downloadEncryptedMedia(
        context: Context,
        blobId: String
    ): Result<ByteArray> = withContext(Dispatchers.IO) {
        if (!com.anongram.app.features.settings.dev.data.DevModeStore.isNetworkEnabled(context)) {
            return@withContext Result.failure(IOException("dev_simulated_offline"))
        }
        runCatching {
            val baseUrl = ServerConfigStore.getApiBaseUrl(context).trimEnd('/')
            val conn = (URL("$baseUrl/api/v1/media/${urlEncode(blobId)}").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 15_000
                readTimeout = 60_000
            }
            try {
                val code = conn.responseCode
                if (code !in 200..299) {
                    val raw = readStream(conn.errorStream)
                    throw HttpApiException(code, parseErrorMessage(raw, code))
                }
                conn.inputStream.use { it.readBytes() }
            } finally {
                conn.disconnect()
            }
        }
    }

    suspend fun downloadEncryptedMediaRange(
        context: Context,
        blobId: String,
        startByte: Long,
        endByte: Long,
        cancelDownloadFileId: String? = null
    ): Result<ByteArray> = withContext(Dispatchers.IO) {
        if (!com.anongram.app.features.settings.dev.data.DevModeStore.isNetworkEnabled(context)) {
            return@withContext Result.failure(IOException("dev_simulated_offline"))
        }
        runCatching {
            if (!cancelDownloadFileId.isNullOrBlank() &&
                com.anongram.app.features.transfer.RelayMediaTransferManager.isDownloadCancelled(cancelDownloadFileId)
            ) {
                throw kotlinx.coroutines.CancellationException("Download cancelled")
            }
            val baseUrl = ServerConfigStore.getApiBaseUrl(context).trimEnd('/')
            val conn = (URL("$baseUrl/api/v1/media/${urlEncode(blobId)}").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 15_000
                readTimeout = 45_000
                setRequestProperty("Range", "bytes=$startByte-$endByte")
            }
            if (!cancelDownloadFileId.isNullOrBlank()) {
                com.anongram.app.features.transfer.RelayMediaTransferManager.attachDownloadConnection(
                    cancelDownloadFileId,
                    conn
                )
            }
            try {
                val code = conn.responseCode
                if (code !in 200..299) {
                    val raw = readStream(conn.errorStream)
                    throw HttpApiException(code, parseErrorMessage(raw, code))
                }
                conn.inputStream.use { it.readBytes() }
            } finally {
                if (!cancelDownloadFileId.isNullOrBlank()) {
                    com.anongram.app.features.transfer.RelayMediaTransferManager.detachDownloadConnection(
                        cancelDownloadFileId,
                        conn
                    )
                }
                conn.disconnect()
            }
        }
    }

    suspend fun ackEncryptedMedia(
        context: Context,
        blobId: String,
        publicId: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val body = JSONObject().apply { put("publicId", publicId) }
        postJson(context, "/api/v1/media/${urlEncode(blobId)}/ack", body).map { Unit }
    }

    /**
     * Формирует лёгкие Ed25519-заголовки авторизации для защищённых `GET` и Dev-AI запросов
     * без лишнего HTTP round-trip на `/auth/challenge` (окно действия подписи ±90 с).
     */
    fun buildSignedReadHeaders(
        context: Context,
        action: String,
        target: String
    ): Map<String, String> = runCatching {
        val vault = com.anongram.app.features.auth.data.crypto.KeystoreVault(context.applicationContext)
        val identity = vault.loadIdentity() ?: return@runCatching emptyMap()
        val callerPid = identity.publicId.trim().lowercase()
        if (callerPid.isBlank()) return@runCatching emptyMap()
        val isMaster = vault.isMasterDevice()
        val deviceId = vault.loadDeviceIdHex().trim().lowercase().ifBlank {
            if (isMaster) "master" else ""
        }
        if (deviceId.isBlank()) return@runCatching emptyMap()

        val tsStr = (System.currentTimeMillis() / 1000L).toString()
        val msg = com.anongram.app.features.auth.data.crypto.KeyGenerator.buildAuthSigningMessage(
            action = action,
            publicId = callerPid,
            nonce = tsStr,
            extra = target.trim().lowercase()
        )
        val sigHex = if (isMaster) {
            val phrase = vault.loadSeedPhrase() ?: return@runCatching emptyMap()
            val seed32 = com.anongram.app.features.auth.data.crypto.KeyGenerator
                .deriveMasterEd25519SigningSeed(phrase, expectedMasterVkHex = identity.masterVkHex)
            try {
                com.anongram.app.features.auth.data.crypto.KeyGenerator.bytesToHex(
                    com.anongram.app.features.auth.data.crypto.KeyGenerator.signEd25519(seed32, msg)
                )
            } finally {
                seed32.fill(0)
            }
        } else {
            val devSeedHex = vault.loadDeviceSeedHex()?.trim().orEmpty()
            if (devSeedHex.length != 64) return@runCatching emptyMap()
            val seed32 = com.anongram.app.features.auth.data.crypto.KeyGenerator.hexToBytes(devSeedHex)
            try {
                com.anongram.app.features.auth.data.crypto.KeyGenerator.bytesToHex(
                    com.anongram.app.features.auth.data.crypto.KeyGenerator.signEd25519(seed32, msg)
                )
            } finally {
                seed32.fill(0)
            }
        }
        mapOf(
            "X-AnonGram-PublicId" to callerPid,
            "X-AnonGram-DeviceId" to deviceId,
            "X-AnonGram-Ts" to tsStr,
            "X-AnonGram-Sig" to sigHex
        )
    }.getOrDefault(emptyMap())

    private fun getJson(
        context: Context,
        path: String,
        extraHeaders: Map<String, String> = emptyMap(),
        timeoutMs: Int? = null
    ): Result<JSONObject> = runCatching {
        if (!com.anongram.app.features.settings.dev.data.DevModeStore.isNetworkEnabled(context)) {
            throw IOException("dev_simulated_offline")
        }
        val baseUrl = ServerConfigStore.getApiBaseUrl(context).trimEnd('/')
        val conn = (URL("$baseUrl$path").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = timeoutMs ?: CONNECT_TIMEOUT_MS
            readTimeout = timeoutMs ?: READ_TIMEOUT_MS
            setRequestProperty("Accept", "application/json")
            extraHeaders.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        try {
            val code = conn.responseCode
            val raw = readStream(if (code in 200..299) conn.inputStream else conn.errorStream)
            if (code !in 200..299) {
                throw HttpApiException(code, parseErrorMessage(raw, code))
            }
            if (raw.isBlank()) JSONObject() else JSONObject(raw)
        } finally {
            conn.disconnect()
        }
    }

    private fun postJson(context: Context, path: String, body: JSONObject): Result<JSONObject> = runCatching {
        if (!com.anongram.app.features.settings.dev.data.DevModeStore.isNetworkEnabled(context)) {
            throw IOException("dev_simulated_offline")
        }
        val baseUrl = ServerConfigStore.getApiBaseUrl(context).trimEnd('/')
        val conn = (URL("$baseUrl$path").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json")
        }
        try {
            val payloadBytes = body.toString().toByteArray(StandardCharsets.UTF_8)
            conn.setFixedLengthStreamingMode(payloadBytes.size)
            conn.outputStream.use { os ->
                os.write(payloadBytes)
                os.flush()
            }
            val code = conn.responseCode
            val raw = readStream(if (code in 200..299) conn.inputStream else conn.errorStream)
            if (code !in 200..299) {
                val retry = if (code == 429) runCatching { JSONObject(raw).optLong("retryAfterSeconds") }.getOrDefault(0L) else 0L
                throw HttpApiException(code, parseErrorMessage(raw, code), retry)
            }
            if (raw.isBlank()) JSONObject() else JSONObject(raw)
        } finally {
            conn.disconnect()
        }
    }

    private fun readStream(stream: java.io.InputStream?): String {
        if (stream == null) return ""
        return stream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
    }

    private fun parseErrorMessage(raw: String, code: Int): String {
        val trimmed = raw.trim()
        if (trimmed.isNotEmpty()) {
            val obj = runCatching { JSONObject(trimmed) }.getOrNull()
            val msg = obj?.optString("error", "")?.takeIf { it.isNotBlank() }
                ?: obj?.optString("message", "")?.takeIf { it.isNotBlank() }
            if (msg != null) return msg
            return trimmed.take(160)
        }
        return "HTTP $code"
    }

    private fun urlEncode(value: String): String = URLEncoder.encode(value, "UTF-8")
}
