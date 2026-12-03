package com.anongram.app.features.settings.dev.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class DevModeState(
    val enabled: Boolean = false,
    val selectedModel: String = "DeepSeek-V4-Flash",
    val aliceModel: String = "DeepSeek-V4-Flash",
    val bobModel: String = "qwen4-max",
    val groupModel: String = "glm-5.3",
    val streamingEnabled: Boolean = true,
    val randomMediaEnabled: Boolean = true,
    val multiVoiceTtsEnabled: Boolean = true,
    val customEndpointUrl: String = "",
    val customApiKey: String = "",
    val availableModels: List<String> = DEFAULT_MODELS
) {
    companion object {
        val DEFAULT_MODELS = listOf(
            "DeepSeek-V4-Flash",
            "gpt-4o-mini",
            "qwen4-max",
            "glm-5.3",
            "deepai-gemini",
            "or-free",
            "auto",
            "qwen3.8:27b",
            "llama3.1:8b",
            "glm-4.7-flash"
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
            val fallbackModel = prefs.getString(KEY_MODEL, "DeepSeek-V4-Flash")
                ?.takeIf { it.isNotBlank() } ?: "DeepSeek-V4-Flash"
            _state.value = DevModeState(
                enabled = prefs.getBoolean(KEY_ENABLED, false),
                selectedModel = fallbackModel,
                aliceModel = prefs.getString(KEY_ALICE_MODEL, fallbackModel)?.takeIf { it.isNotBlank() }
                    ?: fallbackModel,
                bobModel = prefs.getString(KEY_BOB_MODEL, "qwen4-max")?.takeIf { it.isNotBlank() }
                    ?: "qwen4-max",
                groupModel = prefs.getString(KEY_GROUP_MODEL, "glm-5.3")?.takeIf { it.isNotBlank() }
                    ?: "glm-5.3",
                streamingEnabled = prefs.getBoolean(KEY_STREAMING, true),
                randomMediaEnabled = prefs.getBoolean(KEY_RANDOM_MEDIA, true),
                multiVoiceTtsEnabled = prefs.getBoolean(KEY_MULTI_VOICE, true),
                customEndpointUrl = prefs.getString(KEY_ENDPOINT, "") ?: "",
                customApiKey = prefs.getString(KEY_API_KEY, "") ?: ""
            )
            initialized = true
        }
    }

    fun isEnabled(): Boolean = _state.value.enabled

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
}
