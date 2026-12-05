package com.anongram.app.features.settings.dev.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class DevModeState(
    val enabled: Boolean = true,
    val selectedModel: String = "DeepSeek-V4-Flash",
    val aliceModel: String = "DeepSeek-V4-Flash",
    val bobModel: String = "qwen3.8-flash",
    val groupModel: String = "qwen3.8-omni-flash",
    val streamingEnabled: Boolean = true,
    val randomMediaEnabled: Boolean = true,
    val multiVoiceTtsEnabled: Boolean = true,
    val networkEnabled: Boolean = true,
    val passcodeRemovedInDev: Boolean = false,
    val customEndpointUrl: String = "",
    val customApiKey: String = "",
    val availableModels: List<String> = DEFAULT_MODELS
) {
    companion object {
        val DEFAULT_MODELS = listOf(
            "DeepSeek-V4-Flash",
            "qwen3.8-flash",
            "qwen3.8-omni-flash",
            "deepseek-v4.1-flash",
            "gemini-4-argon",
            "deepseek-v4-1-flash",
            "auto"
        )

        val DEPRECATED_MODELS = setOf(
            "qwen4-max",
            "glm-5.3",
            "gpt-4o-mini",
            "deepai-gemini",
            "or-free",
            "qwen3.8:27b",
            "llama3.1:8b",
            "glm-4.7-flash",
            "deepseek-v4-flash"
        )
    }
}

/**
 * Хранилище временного режима разработчика (`Dev Mode`).
 * Выключатель позволяет тестировать UI регистрации/Орба и реальный AI-чат
 * (включая загрузку фото/видео/кружков/голосовых/гео для интеграционных тестов)
 * без зашивания API-ключей в APK.
 */
object DevModeStore {
    private const val PREFS = "anongram_dev_mode_prefs"
    private const val KEY_ENABLED = "dev_mode_enabled"
    private const val KEY_MODEL = "dev_mode_model"
    private const val KEY_ALICE_MODEL = "dev_mode_alice_model"
    private const val KEY_BOB_MODEL = "dev_mode_bob_model"
    private const val KEY_GROUP_MODEL = "dev_mode_group_model"
    private const val KEY_STREAMING = "dev_mode_streaming"
    private const val KEY_RANDOM_MEDIA = "dev_mode_random_media"
    private const val KEY_MULTI_VOICE = "dev_mode_multi_voice"
    private const val KEY_ENDPOINT = "dev_mode_endpoint"
    private const val KEY_API_KEY = "dev_mode_api_key"
    private const val KEY_NETWORK_ENABLED = "dev_mode_network_enabled"
    private const val KEY_PASSCODE_REMOVED_DEV = "dev_mode_passcode_removed"

    @Volatile
    private var initialized = false
    @Volatile
    private var appContext: Context? = null

    private val _state = MutableStateFlow(DevModeState())
    val state: StateFlow<DevModeState> = _state.asStateFlow()

    fun getAppContextOrNull(): Context? = appContext

    fun ensureInitialized(context: Context) {
        appContext = context.applicationContext
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            fun resolveActive(raw: String?, fallback: String): String {
                val clean = raw?.trim()?.takeIf { it.isNotBlank() } ?: return fallback
                return if (clean in DevModeState.DEPRECATED_MODELS) fallback else clean
            }
            val customUrl = prefs.getString(KEY_ENDPOINT, "") ?: ""
            val isRelay = customUrl.isBlank()
            val fallbackModel = if (isRelay) {
                resolveActive(prefs.getString(KEY_MODEL, "DeepSeek-V4-Flash"), "DeepSeek-V4-Flash")
            } else {
                prefs.getString(KEY_MODEL, "DeepSeek-V4-Flash")?.takeIf { it.isNotBlank() } ?: "DeepSeek-V4-Flash"
            }
            val aliceM = if (isRelay) {
                resolveActive(prefs.getString(KEY_ALICE_MODEL, fallbackModel), fallbackModel)
            } else {
                prefs.getString(KEY_ALICE_MODEL, fallbackModel)?.takeIf { it.isNotBlank() } ?: fallbackModel
            }
            val bobM = if (isRelay) {
                resolveActive(prefs.getString(KEY_BOB_MODEL, "qwen3.8-flash"), "qwen3.8-flash")
            } else {
                prefs.getString(KEY_BOB_MODEL, "qwen3.8-flash")?.takeIf { it.isNotBlank() } ?: "qwen3.8-flash"
            }
            val groupM = if (isRelay) {
                resolveActive(prefs.getString(KEY_GROUP_MODEL, "qwen3.8-omni-flash"), "qwen3.8-omni-flash")
            } else {
                prefs.getString(KEY_GROUP_MODEL, "qwen3.8-omni-flash")?.takeIf { it.isNotBlank() } ?: "qwen3.8-omni-flash"
            }
            if (isRelay) {
                prefs.edit()
                    .putString(KEY_MODEL, fallbackModel)
                    .putString(KEY_ALICE_MODEL, aliceM)
                    .putString(KEY_BOB_MODEL, bobM)
                    .putString(KEY_GROUP_MODEL, groupM)
                    .apply()
            }
            _state.value = DevModeState(
                enabled = prefs.getBoolean(KEY_ENABLED, true),
                selectedModel = fallbackModel,
                aliceModel = aliceM,
                bobModel = bobM,
                groupModel = groupM,
                streamingEnabled = prefs.getBoolean(KEY_STREAMING, true),
                randomMediaEnabled = prefs.getBoolean(KEY_RANDOM_MEDIA, true),
                multiVoiceTtsEnabled = prefs.getBoolean(KEY_MULTI_VOICE, true),
                networkEnabled = prefs.getBoolean(KEY_NETWORK_ENABLED, true),
                passcodeRemovedInDev = prefs.getBoolean(KEY_PASSCODE_REMOVED_DEV, false),
                customEndpointUrl = customUrl,
                customApiKey = prefs.getString(KEY_API_KEY, "") ?: ""
            )
            initialized = true
        }
    }

    fun isEnabled(): Boolean = _state.value.enabled

    fun isNetworkEnabled(context: Context? = appContext): Boolean {
        if (context != null) ensureInitialized(context)
        val st = _state.value
        return if (!st.enabled) true else st.networkEnabled
    }

    fun isPasscodeSuppressedInDev(context: Context? = appContext): Boolean {
        if (context != null) ensureInitialized(context)
        return _state.value.enabled && _state.value.passcodeRemovedInDev
    }

    fun modelForSession(sessionId: String): String {
        val st = _state.value
        return when (sessionId) {
            "dev_alice" -> st.aliceModel
            "dev_bob" -> st.bobModel
            "dev_group" -> st.groupModel
            else -> st.selectedModel
        }
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        ensureInitialized(context)
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_ENABLED, enabled).apply()
        _state.update { it.copy(enabled = enabled) }
    }

    fun setSelectedModel(context: Context, model: String) {
        ensureInitialized(context)
        val trimmed = model.trim().ifBlank { "DeepSeek-V4-Flash" }
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_MODEL, trimmed).apply()
        _state.update { it.copy(selectedModel = trimmed) }
    }

    fun setBotModel(context: Context, botKey: String, model: String) {
        ensureInitialized(context)
        val trimmed = model.trim().ifBlank { "DeepSeek-V4-Flash" }
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        when (botKey) {
            "alice" -> {
                prefs.edit().putString(KEY_ALICE_MODEL, trimmed).putString(KEY_MODEL, trimmed).apply()
                _state.update { it.copy(aliceModel = trimmed, selectedModel = trimmed) }
            }
            "bob" -> {
                prefs.edit().putString(KEY_BOB_MODEL, trimmed).apply()
                _state.update { it.copy(bobModel = trimmed) }
            }
            "group" -> {
                prefs.edit().putString(KEY_GROUP_MODEL, trimmed).apply()
                _state.update { it.copy(groupModel = trimmed) }
            }
        }
    }

    fun setStreamingEnabled(context: Context, enabled: Boolean) {
        ensureInitialized(context)
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_STREAMING, enabled).apply()
        _state.update { it.copy(streamingEnabled = enabled) }
    }

    fun setRandomMediaEnabled(context: Context, enabled: Boolean) {
        ensureInitialized(context)
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_RANDOM_MEDIA, enabled).apply()
        _state.update { it.copy(randomMediaEnabled = enabled) }
    }

    fun setMultiVoiceTtsEnabled(context: Context, enabled: Boolean) {
        ensureInitialized(context)
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_MULTI_VOICE, enabled).apply()
        _state.update { it.copy(multiVoiceTtsEnabled = enabled) }
    }

    fun setCustomEndpoint(context: Context, url: String, apiKey: String) {
        ensureInitialized(context)
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_ENDPOINT, url.trim())
            .putString(KEY_API_KEY, apiKey.trim())
            .apply()
        _state.update {
            it.copy(customEndpointUrl = url.trim(), customApiKey = apiKey.trim())
        }
    }

    fun updateAvailableModels(models: List<String>) {
        if (models.isEmpty()) return
        _state.update { current ->
            val merged = (models + current.selectedModel).distinct()
            current.copy(availableModels = merged)
        }
    }

    fun setNetworkEnabled(context: Context, enabled: Boolean) {
        ensureInitialized(context)
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_NETWORK_ENABLED, enabled).apply()
        _state.update { it.copy(networkEnabled = enabled) }
    }

    fun setPasscodeRemovedInDev(context: Context, removed: Boolean) {
        ensureInitialized(context)
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_PASSCODE_REMOVED_DEV, removed).apply()
        _state.update { it.copy(passcodeRemovedInDev = removed) }
    }
}
