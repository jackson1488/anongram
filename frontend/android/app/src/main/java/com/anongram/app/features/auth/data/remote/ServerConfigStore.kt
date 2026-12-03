package com.anongram.app.features.auth.data.remote

import android.content.Context
import com.anongram.app.features.auth.data.crypto.KeyGenerator
import com.anongram.app.features.auth.data.crypto.NativeAuthBridgeAdapter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.URI
import java.nio.charset.StandardCharsets

/**
 * Активная конфигурация адресов API и WebSocket-релея AnonGram.
 */
data class EndpointRotationState(
    val apiBaseUrl: String,
    val wsUrl: String,
    val version: Long
)

/**
 * Хранилище и верификатор динамической ротации адреса API / WebSocket-сервера.
 *
 * По умолчанию используется боевой сервер:
 * - API: `https://api.anongram.kairat.engineer`
 * - WS: `wss://api.anongram.kairat.engineer/ws`
 *
 * Поддерживает подписанную ротацию (`RotateServerEndpoint`) с защитой от отката версий (`version > currentVersion`).
 */
object ServerConfigStore {

    const val DEFAULT_API_BASE_URL = "https://api.anongram.kairat.engineer"
    const val DEFAULT_WS_URL = "wss://api.anongram.kairat.engineer/ws"
    private const val PREFS_NAME = "anongram_server_config"
    private const val KEY_API_URL = "api_base_url"
    private const val KEY_WS_URL = "ws_url"
    private const val KEY_VERSION = "endpoint_version"

    private val _state = MutableStateFlow(
        EndpointRotationState(
            apiBaseUrl = DEFAULT_API_BASE_URL,
            wsUrl = DEFAULT_WS_URL,
            version = 0L
        )
    )
    val state: StateFlow<EndpointRotationState> = _state.asStateFlow()

    @Volatile
    private var loadedFromPrefs = false

    fun ensureLoaded(context: Context) {
        if (loadedFromPrefs) return
        synchronized(this) {
            if (loadedFromPrefs) return
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val api = prefs.getString(KEY_API_URL, DEFAULT_API_BASE_URL) ?: DEFAULT_API_BASE_URL
            val ws = prefs.getString(KEY_WS_URL, DEFAULT_WS_URL) ?: DEFAULT_WS_URL
            val ver = prefs.getLong(KEY_VERSION, 0L)
            _state.value = EndpointRotationState(apiBaseUrl = api, wsUrl = ws, version = ver)
            loadedFromPrefs = true
        }
    }

    fun getApiBaseUrl(context: Context? = null): String {
        if (context != null) ensureLoaded(context)
        return _state.value.apiBaseUrl
    }

    fun getWsUrl(context: Context? = null): String {
        if (context != null) ensureLoaded(context)
        return _state.value.wsUrl
    }

    fun getVersion(context: Context? = null): Long {
        if (context != null) ensureLoaded(context)
        return _state.value.version
    }

    /**
     * Проверяет подпись Ed25519 и монотонность версии (`version > currentVersion`),
     * после чего переключает активный эндпоинт API и WebSocket.
     */
    fun applySignedEndpointRotation(
        newEndpoint: String,
        version: Long,
        signaturePayload: ByteArray,
        verifyingKey: ByteArray,
        context: Context? = null
    ): Result<EndpointRotationState> {
        if (context != null) ensureLoaded(context)

        val current = _state.value
        if (version <= current.version) {
            return Result.failure(
                IllegalArgumentException("Откат версии эндпоинта отклонён: $version <= ${current.version}")
            )
        }

        val cleanEndpoint = newEndpoint.trim().trimEnd('/')
        val uri = runCatching { URI(cleanEndpoint) }.getOrNull()
            ?: return Result.failure(IllegalArgumentException("Некорректный URL эндпоинта"))
        if (!uri.scheme.equals("https", ignoreCase = true) || uri.host.isNullOrBlank()) {
            return Result.failure(IllegalArgumentException("Эндпоинт должен использовать HTTPS и корректный хост"))
        }

        val canonicalMessage = "anongram/endpoint-rotate/v1|$version|$cleanEndpoint"
            .toByteArray(StandardCharsets.UTF_8)

        val verified = KeyGenerator.verifyEd25519Signature(
            publicKey = verifyingKey,
            message = canonicalMessage,
            signature = signaturePayload
        )
        if (!verified) {
            return Result.failure(SecurityException("Невалидная подпись ротации эндпоинта"))
        }

        NativeAuthBridgeAdapter.rotateServerEndpoint(cleanEndpoint, version, signaturePayload, verifyingKey)

        val wsUrl = cleanEndpoint.replaceFirst(Regex("^https://", RegexOption.IGNORE_CASE), "wss://") + "/ws"
        val updated = EndpointRotationState(
            apiBaseUrl = cleanEndpoint,
            wsUrl = wsUrl,
            version = version
        )
        _state.value = updated

        if (context != null) {
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_API_URL, updated.apiBaseUrl)
                .putString(KEY_WS_URL, updated.wsUrl)
                .putLong(KEY_VERSION, updated.version)
                .apply()
        }
        return Result.success(updated)
    }

    internal fun resetForTesting() {
        loadedFromPrefs = false
        _state.value = EndpointRotationState(
            apiBaseUrl = DEFAULT_API_BASE_URL,
            wsUrl = DEFAULT_WS_URL,
            version = 0L
        )
    }
}
