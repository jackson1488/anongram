package com.anongram.app.features.services.ai.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.anongram.llama.LlamaNativeBridge
import com.anongram.llama.LlamaTokenListener
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class LocalAiState(
    val engineMode: AiEngineMode = AiEngineMode.LOCAL_GGUF,
    val activeModelId: String = AiCatalog.presets[3].id,
    val installedModels: List<InstalledAiModel> = emptyList(),
    val cloudProviders: List<CloudProviderProfile> = emptyList(),
    val activeCloudProviderId: String = "iishko",
    val activeCloudModelId: String = "auto",
    val webToolsEnabled: Boolean = true,
    val isFetchingCloudModels: Boolean = false,
    val cloudModelsError: String? = null,
    val downloadingModelId: String? = null,
    val downloadProgress: Float = 0f,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val downloadError: String? = null,
    val reasoningLevel: AiReasoningLevel = AiReasoningLevel.MEDIUM,
    val temperature: Float = 0.7f,
    val cpuThreads: Int = 4,
    val contextLength: Int = 2048,
    val maxTokens: Int = 1024,
    val systemPromptPreset: AiSystemPromptPreset = AiSystemPromptPreset.DEFAULT,
    val customSystemPrompt: String = "",
    val sessions: List<AiChatSession> = emptyList(),
    val activeSessionId: String = "",
    val isGenerating: Boolean = false
) {
    val activeCloudProvider: CloudProviderProfile?
        get() = cloudProviders.firstOrNull { it.id == activeCloudProviderId }
            ?: cloudProviders.firstOrNull()

    val activeCloudModel: CloudModelInfo?
        get() {
            val prov = activeCloudProvider ?: return null
            return prov.models.firstOrNull { it.id == activeCloudModelId }
                ?: prov.models.firstOrNull()
        }

    val activeModelDisplayName: String
        get() = if (engineMode == AiEngineMode.CLOUD_OPENAI) {
            val prov = activeCloudProvider
            val mod = activeCloudModel
            if (mod != null && prov != null) {
                "${mod.displayName} · ${prov.name}"
            } else {
                activeCloudModelId
            }
        } else {
            installedModels.firstOrNull { it.id == activeModelId }?.displayName
                ?: AiCatalog.presets.firstOrNull { it.id == activeModelId }?.displayName
                ?: activeModelId
        }

    val activeSession: AiChatSession?
        get() = sessions.firstOrNull { it.id == activeSessionId }

    val totalInstalledBytes: Long
        get() = installedModels.sumOf { it.sizeBytes }

    fun presetText(preset: AiSystemPromptPreset, isRussian: Boolean): String = when (preset) {
        AiSystemPromptPreset.DEFAULT -> if (isRussian) {
            "Ты — локальный ИИ-помощник AnonGram. Отвечай точно, понятно и уважай приватность пользователя."
        } else {
            "You are AnonGram Local AI assistant. Answer accurately, clearly, and respect user privacy."
        }
        AiSystemPromptPreset.CODER -> if (isRussian) {
            "Ты — опытный инженер-программист. Пиши чистый, безопасный и рабочий код, кратко объясняя ключевые решения."
        } else {
            "You are a senior software engineer. Write clean, safe, working code and briefly explain key decisions."
        }
        AiSystemPromptPreset.ANALYST -> if (isRussian) {
            "Ты — системный аналитик. Разбирай задачу по шагам, проверяй факты, риски и крайние случаи."
        } else {
            "You are a systems analyst. Break down problems step by step, verify facts, risks, and edge cases."
        }
        AiSystemPromptPreset.TRANSLATOR -> if (isRussian) {
            "Ты — точный переводчик. Переводи естественно, сохраняя смысл, терминологию и стиль оригинала."
        } else {
            "You are an accurate translator. Translate naturally while preserving meaning, terminology, and tone."
        }
        AiSystemPromptPreset.CONCISE -> if (isRussian) {
            "Отвечай максимально кратко и по делу, без воды и лишних вступлений."
        } else {
            "Answer as concisely and directly as possible without filler."
        }
        AiSystemPromptPreset.CUSTOM -> customSystemPrompt
    }

    fun effectiveSystemPrompt(isRussian: Boolean): String =
        if (systemPromptPreset == AiSystemPromptPreset.CUSTOM) customSystemPrompt.trim()
        else presetText(systemPromptPreset, isRussian)
}

object LocalAiStore {
    private const val PREFS_NAME = "anongram_local_ai_prefs"
    private const val KEY_ENGINE_MODE = "engine_mode"
    private const val KEY_ACTIVE_MODEL = "active_model_id"
    private const val KEY_ACTIVE_CLOUD_PROVIDER = "active_cloud_provider_id"
    private const val KEY_ACTIVE_CLOUD_MODEL = "active_cloud_model_id"
    private const val KEY_WEB_TOOLS = "web_tools_enabled"
    private const val KEY_REASONING = "reasoning_level"
    private const val KEY_TEMP = "temperature"
    private const val KEY_THREADS = "cpu_threads"
    private const val KEY_CTX = "context_length"
    private const val KEY_MAX_TOKENS = "max_tokens"
    private const val KEY_PROMPT_PRESET = "prompt_preset"
    private const val KEY_CUSTOM_PROMPT = "custom_prompt"
    private const val KEY_SESSIONS_JSON = "sessions_json"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow(LocalAiState())
    val state: StateFlow<LocalAiState> = _state.asStateFlow()

    @Volatile
    private var initialized = false
    private var downloadJob: Job? = null
    private var generationJob: Job? = null

    fun ensureInitialized(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val dbReady = com.anongram.app.core.db.schema.ai.AiDbDao.isAvailable()
            val dbSettings = if (dbReady) {
                com.anongram.app.core.db.schema.ai.AiDbDao.getAllSettings().ifEmpty {
                    val migrated = migrateLegacySettings(prefs)
                    if (migrated.isNotEmpty()) {
                        com.anongram.app.core.db.schema.ai.AiDbDao.putSettingsBatch(migrated)
                        clearLegacySettingsPrefs(prefs)
                    }
                    migrated
                }
            } else emptyMap()

            fun readStr(key: String, default: String): String =
                if (dbReady) (dbSettings[key] ?: prefs.getString(key, default) ?: default)
                else (prefs.getString(key, default) ?: default)

            fun readBool(key: String, default: Boolean): Boolean =
                if (dbReady) (dbSettings[key]?.toBooleanStrictOrNull() ?: prefs.getBoolean(key, default))
                else prefs.getBoolean(key, default)

            fun readFloat(key: String, default: Float): Float =
                if (dbReady) (dbSettings[key]?.toFloatOrNull() ?: prefs.getFloat(key, default))
                else prefs.getFloat(key, default)

            fun readInt(key: String, default: Int): Int =
                if (dbReady) (dbSettings[key]?.toIntOrNull() ?: prefs.getInt(key, default))
                else prefs.getInt(key, default)

            val engineMode = runCatching {
                AiEngineMode.valueOf(readStr(KEY_ENGINE_MODE, AiEngineMode.LOCAL_GGUF.name))
            }.getOrDefault(AiEngineMode.LOCAL_GGUF)
            val reasoning = runCatching {
                AiReasoningLevel.valueOf(readStr(KEY_REASONING, AiReasoningLevel.MEDIUM.name))
            }.getOrDefault(AiReasoningLevel.MEDIUM)
            val preset = runCatching {
                AiSystemPromptPreset.valueOf(readStr(KEY_PROMPT_PRESET, AiSystemPromptPreset.DEFAULT.name))
            }.getOrDefault(AiSystemPromptPreset.DEFAULT)

            val cloudProviders = CloudAiConfigStore.loadProfiles(context)
            val savedSessions = if (dbReady) {
                if (com.anongram.app.core.db.schema.ai.AiDbDao.hasChats()) {
                    com.anongram.app.core.db.schema.ai.AiDbDao.loadSessions()
                } else {
                    val legacySessions = parseSessions(prefs.getString(KEY_SESSIONS_JSON, null))
                    if (legacySessions.isNotEmpty()) {
                        com.anongram.app.core.db.schema.ai.AiDbDao.saveSessions(legacySessions)
                        prefs.edit().remove(KEY_SESSIONS_JSON).apply()
                    }
                    legacySessions
                }
            } else {
                parseSessions(prefs.getString(KEY_SESSIONS_JSON, null))
            }
            val initialSession = savedSessions.firstOrNull() ?: AiChatSession(
                id = UUID.randomUUID().toString(),
                title = ""
            )
            val sessions = if (savedSessions.isEmpty()) listOf(initialSession) else savedSessions

            _state.update {
                it.copy(
                    engineMode = engineMode,
                    activeModelId = readStr(KEY_ACTIVE_MODEL, it.activeModelId),
                    cloudProviders = cloudProviders,
                    activeCloudProviderId = readStr(KEY_ACTIVE_CLOUD_PROVIDER, it.activeCloudProviderId),
                    activeCloudModelId = readStr(KEY_ACTIVE_CLOUD_MODEL, it.activeCloudModelId),
                    webToolsEnabled = readBool(KEY_WEB_TOOLS, true),
                    reasoningLevel = reasoning,
                    temperature = readFloat(KEY_TEMP, 0.7f).coerceIn(0f, 1.5f),
                    cpuThreads = readInt(KEY_THREADS, 4).coerceIn(1, 8),
                    contextLength = readInt(KEY_CTX, 2048).coerceIn(512, 8192),
                    maxTokens = readInt(KEY_MAX_TOKENS, 1024).coerceIn(256, 4096),
                    systemPromptPreset = preset,
                    customSystemPrompt = readStr(KEY_CUSTOM_PROMPT, ""),
                    sessions = sessions,
                    activeSessionId = initialSession.id
                )
            }
            refreshInstalledModels(context)
            if (dbReady) {
                runCatching { context.applicationContext.deleteSharedPreferences(PREFS_NAME) }
            }
            initialized = true
        }
    }

    private fun migrateLegacySettings(prefs: android.content.SharedPreferences): Map<String, String> {
        val map = linkedMapOf<String, String>()
        listOf(
            KEY_ENGINE_MODE, KEY_ACTIVE_MODEL, KEY_ACTIVE_CLOUD_PROVIDER,
            KEY_ACTIVE_CLOUD_MODEL, KEY_REASONING, KEY_PROMPT_PRESET, KEY_CUSTOM_PROMPT
        ).forEach { k ->
            prefs.getString(k, null)?.let { map[k] = it }
        }
        if (prefs.contains(KEY_WEB_TOOLS)) map[KEY_WEB_TOOLS] = prefs.getBoolean(KEY_WEB_TOOLS, true).toString()
        if (prefs.contains(KEY_TEMP)) map[KEY_TEMP] = prefs.getFloat(KEY_TEMP, 0.7f).toString()
        if (prefs.contains(KEY_THREADS)) map[KEY_THREADS] = prefs.getInt(KEY_THREADS, 4).toString()
        if (prefs.contains(KEY_CTX)) map[KEY_CTX] = prefs.getInt(KEY_CTX, 2048).toString()
        if (prefs.contains(KEY_MAX_TOKENS)) map[KEY_MAX_TOKENS] = prefs.getInt(KEY_MAX_TOKENS, 1024).toString()
        return map
    }

    private fun clearLegacySettingsPrefs(prefs: android.content.SharedPreferences) {
        prefs.edit()
            .remove(KEY_ENGINE_MODE)
            .remove(KEY_ACTIVE_MODEL)
            .remove(KEY_ACTIVE_CLOUD_PROVIDER)
            .remove(KEY_ACTIVE_CLOUD_MODEL)
            .remove(KEY_WEB_TOOLS)
            .remove(KEY_REASONING)
            .remove(KEY_TEMP)
            .remove(KEY_THREADS)
            .remove(KEY_CTX)
            .remove(KEY_MAX_TOKENS)
            .remove(KEY_PROMPT_PRESET)
            .remove(KEY_CUSTOM_PROMPT)
            .apply()
    }

    private fun saveSettings(context: Context, vararg pairs: Pair<String, Any>) {
        if (com.anongram.app.core.db.schema.ai.AiDbDao.isAvailable()) {
            com.anongram.app.core.db.schema.ai.AiDbDao.putSettingsBatch(
                pairs.associate { (k, v) -> k to v.toString() }
            )
            val editor = prefs(context).edit()
            pairs.forEach { (k, _) -> editor.remove(k) }
            editor.apply()
            return
        }
        val editor = prefs(context).edit()
        pairs.forEach { (k, v) ->
            when (v) {
                is Boolean -> editor.putBoolean(k, v)
                is Float -> editor.putFloat(k, v)
                is Int -> editor.putInt(k, v)
                else -> editor.putString(k, v.toString())
            }
        }
        editor.apply()
    }

    private fun modelsDir(context: Context): File =
        File(context.applicationContext.filesDir, "ai_models").apply { mkdirs() }

    fun refreshInstalledModels(context: Context) {
        val dir = modelsDir(context)
        val files = dir.listFiles()?.filter { it.isFile && it.name.endsWith(".gguf", ignoreCase = true) }
            ?: emptyList()
        val installed = files.map { file ->
            val preset = AiCatalog.presets.firstOrNull { it.filename.equals(file.name, ignoreCase = true) }
            InstalledAiModel(
                id = preset?.id ?: "file_${file.name}",
                displayName = preset?.displayName ?: file.name.removeSuffix(".gguf"),
                filename = file.name,
                sizeBytes = file.length(),
                repoId = preset?.repoId,
                supportsThinking = preset?.supportsThinking ?: file.name.contains("qwen3", ignoreCase = true) ||
                    file.name.contains("r1", ignoreCase = true),
                supportsVision = preset?.supportsVision ?: file.name.contains("vlm", ignoreCase = true)
            )
        }.sortedBy { it.displayName }

        _state.update { curr ->
            val nextActive = if (installed.any { it.id == curr.activeModelId }) {
                curr.activeModelId
            } else {
                installed.firstOrNull()?.id ?: curr.activeModelId
            }
            curr.copy(installedModels = installed, activeModelId = nextActive)
        }
    }

    fun selectModel(context: Context, modelId: String) {
        ensureInitialized(context)
        saveSettings(
            context,
            KEY_ENGINE_MODE to AiEngineMode.LOCAL_GGUF.name,
            KEY_ACTIVE_MODEL to modelId
        )
        _state.update { it.copy(engineMode = AiEngineMode.LOCAL_GGUF, activeModelId = modelId) }
    }

    fun selectCloudModel(context: Context, providerId: String, modelId: String) {
        ensureInitialized(context)
        saveSettings(
            context,
            KEY_ENGINE_MODE to AiEngineMode.CLOUD_OPENAI.name,
            KEY_ACTIVE_CLOUD_PROVIDER to providerId,
            KEY_ACTIVE_CLOUD_MODEL to modelId
        )
        _state.update {
            it.copy(
                engineMode = AiEngineMode.CLOUD_OPENAI,
                activeCloudProviderId = providerId,
                activeCloudModelId = modelId
            )
        }
    }

    fun setWebToolsEnabled(context: Context, enabled: Boolean) {
        ensureInitialized(context)
        saveSettings(context, KEY_WEB_TOOLS to enabled)
        _state.update { it.copy(webToolsEnabled = enabled) }
    }

    fun upsertCloudProvider(context: Context, profile: CloudProviderProfile, activate: Boolean = false) {
        ensureInitialized(context)
        val current = _state.value.cloudProviders.toMutableList()
        val idx = current.indexOfFirst { it.id == profile.id }
        if (idx >= 0) {
            current[idx] = profile
        } else {
            current.add(0, profile)
        }
        CloudAiConfigStore.saveProfiles(context, current)
        val firstModelId = profile.models.firstOrNull()?.id ?: _state.value.activeCloudModelId
        if (activate) {
            saveSettings(
                context,
                KEY_ENGINE_MODE to AiEngineMode.CLOUD_OPENAI.name,
                KEY_ACTIVE_CLOUD_PROVIDER to profile.id,
                KEY_ACTIVE_CLOUD_MODEL to firstModelId
            )
        }
        _state.update { st ->
            st.copy(
                cloudProviders = current,
                engineMode = if (activate) AiEngineMode.CLOUD_OPENAI else st.engineMode,
                activeCloudProviderId = if (activate) profile.id else st.activeCloudProviderId,
                activeCloudModelId = if (activate) firstModelId else st.activeCloudModelId
            )
        }
    }

    fun deleteCloudProvider(context: Context, providerId: String) {
        ensureInitialized(context)
        val filtered = _state.value.cloudProviders.filterNot { it.id == providerId }
        CloudAiConfigStore.saveProfiles(context, filtered)
        _state.update { st ->
            val fallback = filtered.firstOrNull()
            val nextMode = if (st.activeCloudProviderId == providerId && fallback == null) {
                AiEngineMode.LOCAL_GGUF
            } else {
                st.engineMode
            }
            st.copy(
                cloudProviders = filtered,
                engineMode = nextMode,
                activeCloudProviderId = if (st.activeCloudProviderId == providerId) (fallback?.id ?: "") else st.activeCloudProviderId,
                activeCloudModelId = if (st.activeCloudProviderId == providerId) (fallback?.models?.firstOrNull()?.id ?: "") else st.activeCloudModelId
            )
        }
    }

    fun importCloudJsonConfig(context: Context, rawJson: String): Result<List<CloudProviderProfile>> {
        ensureInitialized(context)
        return runCatching {
            val parsed = CloudAiConfigStore.importOpenCodeJson(rawJson)
            if (parsed.isEmpty()) error("No valid OpenAI-compatible providers found in JSON")
            parsed.forEachIndexed { idx, p ->
                upsertCloudProvider(context, p, activate = idx == 0)
            }
            parsed
        }
    }

    fun fetchCloudModels(context: Context, providerId: String) {
        ensureInitialized(context)
        val profile = _state.value.cloudProviders.firstOrNull { it.id == providerId } ?: return
        if (profile.baseUrl.isBlank()) return
        _state.update { it.copy(isFetchingCloudModels = true, cloudModelsError = null) }
        scope.launch {
            val res = OpenAiCompatibleClient.fetchModels(profile.baseUrl, profile.apiKey)
            res.onSuccess { fetched ->
                val merged = if (fetched.isEmpty()) {
                    profile.models
                } else {
                    val existingMap = profile.models.associateBy { it.id }
                    fetched.map { f ->
                        existingMap[f.id]?.let { existing ->
                            f.copy(
                                displayName = existing.displayName,
                                supportsVision = existing.supportsVision || f.supportsVision
                            )
                        } ?: f
                    }
                }
                upsertCloudProvider(context, profile.copy(models = merged), activate = false)
                _state.update { it.copy(isFetchingCloudModels = false, cloudModelsError = null) }
            }.onFailure { err ->
                _state.update { it.copy(isFetchingCloudModels = false, cloudModelsError = err.message ?: "Error") }
            }
        }
    }

    fun downloadPreset(context: Context, preset: AiModelPreset) {
        startDownload(
            context = context,
            id = preset.id,
            filename = preset.filename,
            url = preset.downloadUrl
        )
    }

    fun downloadHfFile(context: Context, repoId: String, hfFile: HfModelFile) {
        val id = "hf_${repoId}_${hfFile.filename}"
        startDownload(
            context = context,
            id = id,
            filename = hfFile.filename,
            url = hfFile.downloadUrl
        )
    }

    private fun startDownload(context: Context, id: String, filename: String, url: String) {
        ensureInitialized(context)
        downloadJob?.cancel()
        val destFile = File(modelsDir(context), filename)
        _state.update {
            it.copy(
                downloadingModelId = id,
                downloadProgress = 0f,
                downloadedBytes = 0L,
                totalBytes = 0L,
                downloadError = null
            )
        }
        downloadJob = scope.launch {
            if (!com.anongram.app.core.assets.NativeModuleManager.isInstalled(
                    context,
                    com.anongram.app.core.assets.NativeModuleManager.LLAMA_SO
                )
            ) {
                val engineOk = com.anongram.app.core.assets.NativeModuleManager.ensureDownloaded(
                    context,
                    com.anongram.app.core.assets.NativeModuleManager.LLAMA_SO
                )
                if (!engineOk) {
                    _state.update {
                        it.copy(
                            downloadingModelId = null,
                            downloadProgress = 0f,
                            downloadError = "Failed to download llama.cpp engine"
                        )
                    }
                    return@launch
                }
            }
            val res = HuggingFaceClient.downloadFile(url, destFile) { down, total ->
                val p = if (total > 0L) (down.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
                _state.update {
                    it.copy(downloadProgress = p, downloadedBytes = down, totalBytes = total)
                }
            }
            res.onSuccess {
                refreshInstalledModels(context)
                val matchedId = _state.value.installedModels
                    .firstOrNull { it.filename.equals(filename, ignoreCase = true) }?.id ?: id
                selectModel(context, matchedId)
                _state.update { it.copy(downloadingModelId = null, downloadProgress = 0f, downloadError = null) }
            }.onFailure { err ->
                if (err !is java.util.concurrent.CancellationException) {
                    _state.update {
                        it.copy(downloadingModelId = null, downloadProgress = 0f, downloadError = err.message ?: "Error")
                    }
                }
            }
        }
    }

    fun cancelDownload() {
        downloadJob?.cancel()
        downloadJob = null
        _state.update { it.copy(downloadingModelId = null, downloadProgress = 0f) }
    }

    fun deleteInstalledModel(context: Context, model: InstalledAiModel) {
        ensureInitialized(context)
        File(modelsDir(context), model.filename).delete()
        refreshInstalledModels(context)
    }

    fun importLocalGguf(context: Context, uri: Uri) {
        ensureInitialized(context)
        scope.launch(Dispatchers.IO) {
            val name = queryDisplayName(context, uri)
                ?.takeIf { it.endsWith(".gguf", ignoreCase = true) }
                ?: "imported_${System.currentTimeMillis()}.gguf"
            val dest = File(modelsDir(context), name)
            runCatching {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    dest.outputStream().use { out -> input.copyTo(out) }
                }
            }.onSuccess {
                refreshInstalledModels(context)
                val imported = _state.value.installedModels
                    .firstOrNull { it.filename.equals(name, ignoreCase = true) }
                if (imported != null) {
                    selectModel(context, imported.id)
                }
            }
        }
    }

    fun setReasoningLevel(context: Context, level: AiReasoningLevel) {
        ensureInitialized(context)
        saveSettings(context, KEY_REASONING to level.name)
        _state.update { it.copy(reasoningLevel = level) }
    }

    fun setTemperature(context: Context, temp: Float) {
        ensureInitialized(context)
        val clamped = temp.coerceIn(0f, 1.5f)
        saveSettings(context, KEY_TEMP to clamped)
        _state.update { it.copy(temperature = clamped) }
    }

    fun setCpuThreads(context: Context, threads: Int) {
        ensureInitialized(context)
        val clamped = threads.coerceIn(1, 8)
        saveSettings(context, KEY_THREADS to clamped)
        _state.update { it.copy(cpuThreads = clamped) }
    }

    fun setContextLength(context: Context, ctxLen: Int) {
        ensureInitialized(context)
        val clamped = ctxLen.coerceIn(512, 8192)
        saveSettings(context, KEY_CTX to clamped)
        _state.update { it.copy(contextLength = clamped) }
    }

    fun setMaxTokens(context: Context, maxTokens: Int) {
        ensureInitialized(context)
        val clamped = maxTokens.coerceIn(256, 4096)
        saveSettings(context, KEY_MAX_TOKENS to clamped)
        _state.update { it.copy(maxTokens = clamped) }
    }

    fun setSystemPromptPreset(context: Context, preset: AiSystemPromptPreset) {
        ensureInitialized(context)
        saveSettings(context, KEY_PROMPT_PRESET to preset.name)
        _state.update { it.copy(systemPromptPreset = preset) }
    }

    fun setCustomSystemPrompt(context: Context, text: String) {
        ensureInitialized(context)
        saveSettings(
            context,
            KEY_PROMPT_PRESET to AiSystemPromptPreset.CUSTOM.name,
            KEY_CUSTOM_PROMPT to text
        )
        _state.update {
            it.copy(systemPromptPreset = AiSystemPromptPreset.CUSTOM, customSystemPrompt = text)
        }
    }

    fun newChat(context: Context) {
        ensureInitialized(context)
        val current = _state.value.activeSession
        if (current != null && current.messages.isEmpty()) return
        val fresh = AiChatSession(id = UUID.randomUUID().toString(), title = "")
        _state.update { st ->
            st.copy(sessions = listOf(fresh) + st.sessions, activeSessionId = fresh.id)
        }
        persistSessions(context)
    }

    fun selectChat(sessionId: String) {
        _state.update { it.copy(activeSessionId = sessionId) }
    }

    fun togglePinChat(context: Context, sessionId: String) {
        ensureInitialized(context)
        _state.update { st ->
            st.copy(
                sessions = st.sessions.map { s ->
                    if (s.id == sessionId) s.copy(isPinned = !s.isPinned) else s
                }
            )
        }
        persistSessions(context)
    }

    fun deleteChat(context: Context, sessionId: String) {
        ensureInitialized(context)
        _state.update { st ->
            val remaining = st.sessions.filterNot { it.id == sessionId }
            val nextList = if (remaining.isEmpty()) {
                listOf(AiChatSession(id = UUID.randomUUID().toString(), title = ""))
            } else remaining
            val nextActive = if (st.activeSessionId == sessionId) nextList.first().id else st.activeSessionId
            st.copy(sessions = nextList, activeSessionId = nextActive)
        }
        persistSessions(context)
    }

    fun sendMessage(
        context: Context,
        prompt: String,
        attachments: List<AiAttachment>,
        isRussian: Boolean,
        overrideReasoning: AiReasoningLevel? = null
    ) {
        ensureInitialized(context)
        val cleanPrompt = prompt.trim()
        if (cleanPrompt.isEmpty() && attachments.isEmpty()) return

        val activeId = _state.value.activeSessionId
        val userMsg = AiMessage(
            id = UUID.randomUUID().toString(),
            isUser = true,
            content = cleanPrompt,
            attachments = attachments
        )
        val assistantMsgId = UUID.randomUUID().toString()
        val assistantPlaceholder = AiMessage(
            id = assistantMsgId,
            isUser = false,
            content = ""
        )

        _state.update { st ->
            st.copy(
                isGenerating = true,
                sessions = st.sessions.map { s ->
                    if (s.id != activeId) s
                    else {
                        val nextTitle = if (s.title.isBlank()) {
                            (cleanPrompt.ifBlank { attachments.firstOrNull()?.name ?: "AI" }).take(36)
                        } else s.title
                        s.copy(
                            title = nextTitle,
                            updatedAtMs = System.currentTimeMillis(),
                            messages = s.messages + userMsg + assistantPlaceholder
                        )
                    }
                }
            )
        }

        launchAssistantResponse(
            context = context,
            sessionId = activeId,
            assistantMsgId = assistantMsgId,
            userPrompt = cleanPrompt,
            attachments = attachments,
            isRussian = isRussian,
            reasoning = overrideReasoning ?: _state.value.reasoningLevel,
            customThinking = null
        )
    }

    fun regenerateMessage(context: Context, assistantMsgId: String, isRussian: Boolean) {
        ensureInitialized(context)
        val session = _state.value.activeSession ?: return
        val idx = session.messages.indexOfFirst { it.id == assistantMsgId }
        if (idx <= 0) return
        val prevUser = session.messages.subList(0, idx).lastOrNull { it.isUser } ?: return

        _state.update { st ->
            st.copy(
                isGenerating = true,
                sessions = st.sessions.map { s ->
                    if (s.id != session.id) s
                    else s.copy(
                        messages = s.messages.map { m ->
                            if (m.id == assistantMsgId) m.copy(content = "", thinking = "", thinkingDurationSec = 0f)
                            else m
                        }
                    )
                }
            )
        }

        launchAssistantResponse(
            context = context,
            sessionId = session.id,
            assistantMsgId = assistantMsgId,
            userPrompt = prevUser.content,
            attachments = prevUser.attachments,
            isRussian = isRussian,
            reasoning = _state.value.reasoningLevel,
            customThinking = null
        )
    }

    fun editThinkingAndRegenerate(
        context: Context,
        assistantMsgId: String,
        newThinking: String,
        isRussian: Boolean
    ) {
        ensureInitialized(context)
        val session = _state.value.activeSession ?: return
        val idx = session.messages.indexOfFirst { it.id == assistantMsgId }
        if (idx <= 0) return
        val prevUser = session.messages.subList(0, idx).lastOrNull { it.isUser } ?: return

        _state.update { st ->
            st.copy(
                isGenerating = true,
                sessions = st.sessions.map { s ->
                    if (s.id != session.id) s
                    else s.copy(
                        messages = s.messages.map { m ->
                            if (m.id == assistantMsgId) m.copy(content = "", thinking = newThinking)
                            else m
                        }
                    )
                }
            )
        }

        launchAssistantResponse(
            context = context,
            sessionId = session.id,
            assistantMsgId = assistantMsgId,
            userPrompt = prevUser.content,
            attachments = prevUser.attachments,
            isRussian = isRussian,
            reasoning = _state.value.reasoningLevel,
            customThinking = newThinking
        )
    }

    fun editUserMessageAndRegenerate(
        context: Context,
        userMsgId: String,
        newText: String,
        isRussian: Boolean
    ) {
        ensureInitialized(context)
        val session = _state.value.activeSession ?: return
        val idx = session.messages.indexOfFirst { it.id == userMsgId }
        if (idx < 0) return
        val oldMsg = session.messages[idx]
        val assistantMsgId = UUID.randomUUID().toString()
        val updatedMessages = session.messages.take(idx) +
            oldMsg.copy(content = newText.trim()) +
            AiMessage(id = assistantMsgId, isUser = false, content = "")

        _state.update { st ->
            st.copy(
                isGenerating = true,
                sessions = st.sessions.map { s ->
                    if (s.id != session.id) s else s.copy(messages = updatedMessages)
                }
            )
        }

        launchAssistantResponse(
            context = context,
            sessionId = session.id,
            assistantMsgId = assistantMsgId,
            userPrompt = newText.trim(),
            attachments = oldMsg.attachments,
            isRussian = isRussian,
            reasoning = _state.value.reasoningLevel,
            customThinking = null
        )
    }

    fun stopGeneration(context: Context) {
        if (_state.value.engineMode == AiEngineMode.LOCAL_GGUF) {
            try {
                LlamaNativeBridge.nativeRequestStop()
            } catch (_: Throwable) {
            }
        }
        generationJob?.cancel()
        generationJob = null
        _state.update { it.copy(isGenerating = false) }
        persistSessions(context)
    }

    private fun buildCoreSystemPrompt(isRussian: Boolean): String {
        val today = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
        return buildString {
            append("[Core System Rules]\n")
            append("Current date: $today.\n")
            append("You are the AnonGram on-device AI assistant. Answer clearly, accurately, and in the user's language.")
            if (isRussian) {
                append("\nAlways reply in Russian unless the user writes in another language.")
            }
        }
    }

    private fun parseThinkingAndAnswer(raw: String): Pair<String, String> {
        val startIdx = raw.indexOf("<think>")
        if (startIdx == -1) {
            return "" to raw.trimStart()
        }
        val afterStart = raw.substring(startIdx + "<think>".length)
        val endIdx = afterStart.indexOf("</think>")
        return if (endIdx == -1) {
            afterStart.trim() to ""
        } else {
            val thought = afterStart.substring(0, endIdx).trim()
            val answer = afterStart.substring(endIdx + "</think>".length).trimStart()
            thought to answer
        }
    }

    private fun launchAssistantResponse(
        context: Context,
        sessionId: String,
        assistantMsgId: String,
        userPrompt: String,
        attachments: List<AiAttachment>,
        isRussian: Boolean,
        reasoning: AiReasoningLevel,
        customThinking: String?
    ) {
        generationJob?.cancel()
        generationJob = scope.launch {
            val st = _state.value
            val resolvedCloudOrLocalAttachments = attachments.map { att ->
                if (att.isImage || !att.textContent.isNullOrBlank()) {
                    att
                } else {
                    val parsed = DocumentParser.extractText(
                        context = context,
                        uri = Uri.parse(att.uriString),
                        isImage = false,
                        mimeType = att.mimeType,
                        fileName = att.name
                    )
                    if (parsed != null) att.copy(textContent = parsed) else att
                }
            }
            if (st.engineMode == AiEngineMode.CLOUD_OPENAI) {
                val provider = st.activeCloudProvider
                val model = st.activeCloudModel
                if (provider == null || model == null || provider.baseUrl.isBlank() || provider.apiKey.isBlank()) {
                    val msg = if (isRussian) {
                        "Не задан API-ключ или провайдер. Откройте «Модули → ИИ Сервисы» и добавьте ключ или импортируйте JSON."
                    } else {
                        "API key or provider is not configured. Open Modules → AI Services to add a key or import JSON."
                    }
                    updateAssistantMessage(sessionId, assistantMsgId) { it.copy(content = msg) }
                    _state.update { it.copy(isGenerating = false) }
                    persistSessions(context)
                    return@launch
                }

                val coreSys = buildCoreSystemPrompt(isRussian = isRussian)
                val userSys = st.effectiveSystemPrompt(isRussian).trim()
                val fullSys = buildString {
                    append(coreSys)
                    if (userSys.isNotBlank()) {
                        append("\n\n[User Instructions]\n").append(userSys)
                    }
                    if (!customThinking.isNullOrBlank()) {
                        append("\n\nUse the following reasoning steps to form your final answer:\n").append(customThinking)
                    }
                }
                val historyMsgs = _state.value.sessions
                    .firstOrNull { it.id == sessionId }
                    ?.messages
                    ?.filter { it.id != assistantMsgId }
                    .orEmpty()

                val startNs = System.nanoTime()
                val steps = mutableListOf<String>()
                try {
                    AiAgentRunner.runCloudTurn(
                        context = context,
                        provider = provider,
                        model = model,
                        systemPrompt = fullSys,
                        historyMessages = historyMsgs,
                        userPrompt = userPrompt,
                        attachments = resolvedCloudOrLocalAttachments,
                        temperature = st.temperature,
                        maxTokens = st.maxTokens,
                        webToolsEnabled = st.webToolsEnabled,
                        isRussian = isRussian,
                        onToolStep = { label ->
                            steps.add(label)
                            val snapshot = steps.toList()
                            updateAssistantMessage(sessionId, assistantMsgId) { m ->
                                m.copy(toolSteps = snapshot)
                            }
                        },
                        onStreamUpdate = { rawContent, rawReasoning ->
                            val (tagThink, tagAnswer) = parseThinkingAndAnswer(rawContent)
                            val combinedThink = listOf(rawReasoning.trim(), tagThink)
                                .filter { it.isNotBlank() }
                                .joinToString("\n\n")
                            val finalAnswer = if (tagThink.isNotEmpty() || rawContent.contains("<think>")) tagAnswer else rawContent
                            val elapsedSec = ((System.nanoTime() - startNs) / 1_000_000_000f)
                            updateAssistantMessage(sessionId, assistantMsgId) { m ->
                                m.copy(
                                    thinking = customThinking ?: combinedThink,
                                    thinkingDurationSec = if (combinedThink.isNotEmpty() || customThinking != null) elapsedSec else 0f,
                                    content = finalAnswer
                                )
                            }
                        }
                    )
                } catch (ce: kotlinx.coroutines.CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    val errText = if (isRussian) {
                        "Ошибка облачного ИИ (${provider.name}): ${e.message ?: "неизвестная ошибка"}"
                    } else {
                        "Cloud AI error (${provider.name}): ${e.message ?: "unknown error"}"
                    }
                    updateAssistantMessage(sessionId, assistantMsgId) { m ->
                        if (m.content.isBlank()) m.copy(content = errText) else m
                    }
                } finally {
                    _state.update { it.copy(isGenerating = false) }
                    persistSessions(context)
                }
                return@launch
            }

            val installed = st.installedModels.firstOrNull { it.id == st.activeModelId }
                ?: st.installedModels.firstOrNull()

            if (installed == null) {
                val msg = if (isRussian) {
                    "Нет скачанной GGUF-модели. Откройте «Модули» и загрузите модель."
                } else {
                    "No GGUF model installed. Open Modules to download a model."
                }
                updateAssistantMessage(sessionId, assistantMsgId) { it.copy(content = msg) }
                _state.update { it.copy(isGenerating = false) }
                persistSessions(context)
                return@launch
            }

            val modelFile = File(modelsDir(context), installed.filename)
            if (!modelFile.exists()) {
                refreshInstalledModels(context)
                val msg = if (isRussian) "Файл модели не найден: ${installed.filename}" else "Model file not found: ${installed.filename}"
                updateAssistantMessage(sessionId, assistantMsgId) { it.copy(content = msg) }
                _state.update { it.copy(isGenerating = false) }
                persistSessions(context)
                return@launch
            }

            val llamaReady = com.anongram.app.core.assets.NativeModuleManager.ensureLlamaReady(context)
            if (!llamaReady) {
                val msg = if (isRussian) "Не удалось загрузить движок llama.cpp из anongram-assets." else "Failed to load llama.cpp engine from anongram-assets."
                updateAssistantMessage(sessionId, assistantMsgId) { it.copy(content = msg) }
                _state.update { it.copy(isGenerating = false) }
                persistSessions(context)
                return@launch
            }

            val coreSys = buildCoreSystemPrompt(isRussian = isRussian)
            val userSys = st.effectiveSystemPrompt(isRussian).trim()
            val sysBuilder = StringBuilder(coreSys)
            if (userSys.isNotBlank()) {
                sysBuilder.append("\n\n[User Instructions]\n").append(userSys)
            }
            if (installed.supportsThinking) {
                when {
                    customThinking != null -> {
                        if (sysBuilder.isNotEmpty()) sysBuilder.append("\n\n")
                        sysBuilder.append("Use the following reasoning steps to form your final answer:\n$customThinking")
                    }
                    reasoning == AiReasoningLevel.OFF -> {
                        if (sysBuilder.isNotEmpty()) sysBuilder.append("\n")
                        sysBuilder.append("/no_think")
                    }
                    reasoning == AiReasoningLevel.HIGH -> {
                        if (sysBuilder.isNotEmpty()) sysBuilder.append("\n")
                        sysBuilder.append("Think deeply and step by step inside <think>...</think> before answering.")
                    }
                    else -> Unit
                }
            } else if (customThinking != null) {
                if (sysBuilder.isNotEmpty()) sysBuilder.append("\n\n")
                sysBuilder.append("Follow these reasoning steps:\n$customThinking")
            }

            val resolvedAttachments = attachments.map { att ->
                if (!att.textContent.isNullOrBlank()) {
                    att
                } else {
                    val parsed = DocumentParser.extractText(
                        context = context,
                        uri = Uri.parse(att.uriString),
                        isImage = att.isImage,
                        mimeType = att.mimeType,
                        fileName = att.name
                    )
                    if (parsed != null) att.copy(textContent = parsed) else att
                }
            }

            val sessionMsgs = st.sessions.firstOrNull { it.id == sessionId }?.messages.orEmpty()
            val historyUntilPrompt = sessionMsgs
                .takeWhile { it.id != assistantMsgId }
                .filter { it.content.isNotBlank() || it.attachments.isNotEmpty() }

            val rolesList = mutableListOf<String>()
            val contentsList = mutableListOf<String>()
            if (sysBuilder.isNotEmpty()) {
                rolesList.add("system")
                contentsList.add(sysBuilder.toString())
            }
            historyUntilPrompt.takeLast(10).forEachIndexed { index, msg ->
                val isLastUser = msg.isUser && index == historyUntilPrompt.takeLast(10).lastIndex
                val msgAtts = if (isLastUser && resolvedAttachments.isNotEmpty()) resolvedAttachments else msg.attachments
                val text = buildString {
                    append(msg.content)
                    if (msg.isUser && msgAtts.isNotEmpty()) {
                        msgAtts.forEach { att ->
                            if (!att.textContent.isNullOrBlank()) {
                                val tag = if (att.isImage) "OCR text from image: ${att.name}" else "File: ${att.name}"
                                append("\n\n[$tag]\n")
                                append(att.textContent.take(6000))
                            } else if (att.isImage) {
                                append("\n[Image attached: ${att.name} — no text detected via OCR; local text-only GGUF model cannot inspect raw image pixels. State this honestly if asked about visual contents.]")
                            } else {
                                append("\n[File attached: ${att.name} — unsupported binary format or empty document.]")
                            }
                        }
                    }
                }.trim()
                if (text.isNotEmpty()) {
                    rolesList.add(if (msg.isUser) "user" else "assistant")
                    contentsList.add(text)
                }
            }
            if (rolesList.none { it == "user" }) {
                rolesList.add("user")
                contentsList.add(userPrompt)
            }

            val startNs = System.nanoTime()
            try {
                val resultCode = withContext(Dispatchers.IO) {
                    val loaded = LlamaNativeBridge.nativeLoadModel(
                        modelPath = modelFile.absolutePath,
                        nCtx = st.contextLength,
                        nThreads = st.cpuThreads
                    )
                    if (!loaded) return@withContext -100

                    val maxTokens = if (reasoning == AiReasoningLevel.HIGH) {
                        maxOf(st.maxTokens, 1536)
                    } else {
                        st.maxTokens
                    }

                    val rawSb = StringBuilder()
                    var lastUiUpdateMs = 0L

                    val code = LlamaNativeBridge.nativeGenerate(
                        roles = rolesList.toTypedArray(),
                        contents = contentsList.toTypedArray(),
                        temperature = st.temperature,
                        maxTokens = maxTokens,
                        listener = LlamaTokenListener { token ->
                            rawSb.append(token)
                            val nowMs = System.currentTimeMillis()
                            if (lastUiUpdateMs == 0L || nowMs - lastUiUpdateMs >= 40L) {
                                lastUiUpdateMs = nowMs
                                val (parsedThink, parsedAnswer) = parseThinkingAndAnswer(rawSb.toString())
                                val elapsedSec = ((System.nanoTime() - startNs) / 1_000_000_000f)
                                updateAssistantMessage(sessionId, assistantMsgId) { m ->
                                    m.copy(
                                        thinking = customThinking ?: parsedThink,
                                        thinkingDurationSec = if (parsedThink.isNotEmpty() || customThinking != null) elapsedSec else 0f,
                                        content = parsedAnswer
                                    )
                                }
                            }
                        }
                    )

                    val (finalThink, finalAnswer) = parseThinkingAndAnswer(rawSb.toString())
                    val totalSec = ((System.nanoTime() - startNs) / 1_000_000_000f)
                    updateAssistantMessage(sessionId, assistantMsgId) { m ->
                        m.copy(
                            thinking = customThinking ?: finalThink,
                            thinkingDurationSec = if (finalThink.isNotEmpty() || customThinking != null) totalSec else 0f,
                            content = finalAnswer.ifBlank { m.content }
                        )
                    }
                    code
                }

                if (resultCode < 0) {
                    val errMsg = if (isRussian) {
                        "Не удалось запустить модель (${installed.displayName}, код $resultCode). Попробуйте перезагрузить модель или уменьшить длину контекста."
                    } else {
                        "Failed to run model (${installed.displayName}, code $resultCode). Try reloading or lowering context length."
                    }
                    updateAssistantMessage(sessionId, assistantMsgId) { m ->
                        if (m.content.isBlank()) m.copy(content = errMsg) else m
                    }
                }
            } finally {
                _state.update { it.copy(isGenerating = false) }
                persistSessions(context)
            }
        }
    }

    private fun updateAssistantMessage(
        sessionId: String,
        messageId: String,
        transform: (AiMessage) -> AiMessage
    ) {
        _state.update { st ->
            st.copy(
                sessions = st.sessions.map { s ->
                    if (s.id != sessionId) s
                    else s.copy(messages = s.messages.map { m -> if (m.id == messageId) transform(m) else m })
                }
            )
        }
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
    }

    fun readAttachmentFromUri(context: Context, uri: Uri, isImageHint: Boolean): AiAttachment {
        val resolver = context.contentResolver
        val mime = resolver.getType(uri) ?: if (isImageHint) "image/*" else "application/octet-stream"
        val isImage = isImageHint || mime.startsWith("image/")
        val name = queryDisplayName(context, uri) ?: uri.lastPathSegment ?: "file"
        val textContent = if (!isImage && isReadableText(name, mime)) {
            runCatching {
                resolver.openInputStream(uri)?.bufferedReader()?.use { reader ->
                    val buf = CharArray(8192)
                    val read = reader.read(buf)
                    if (read > 0) String(buf, 0, read) else null
                }
            }.getOrNull()
        } else null

        return AiAttachment(
            id = UUID.randomUUID().toString(),
            name = name,
            uriString = uri.toString(),
            isImage = isImage,
            mimeType = mime,
            textContent = textContent
        )
    }

    private fun isReadableText(name: String, mime: String): Boolean {
        if (mime.startsWith("text/")) return true
        val ext = name.substringAfterLast('.', "").lowercase()
        return ext in setOf(
            "txt", "md", "json", "xml", "csv", "tsv", "log", "kt", "kts", "java", "py", "js", "ts",
            "c", "cpp", "h", "hpp", "rs", "go", "sh", "bat", "ps1", "yaml", "yml", "toml", "ini",
            "conf", "properties", "env", "sql", "gradle", "pro", "html", "css", "svg"
        )
    }

    private fun persistSessions(context: Context) {
        val currentSessions = _state.value.sessions
        if (com.anongram.app.core.db.schema.ai.AiDbDao.isAvailable()) {
            com.anongram.app.core.db.schema.ai.AiDbDao.saveSessions(currentSessions)
            prefs(context).edit().remove(KEY_SESSIONS_JSON).apply()
            return
        }
        val arr = JSONArray()
        currentSessions.take(30).forEach { s ->
            val sObj = JSONObject().apply {
                put("id", s.id)
                put("title", s.title)
                put("isPinned", s.isPinned)
                put("updatedAtMs", s.updatedAtMs)
                val msgsArr = JSONArray()
                s.messages.takeLast(60).forEach { m ->
                    msgsArr.put(
                        JSONObject().apply {
                            put("id", m.id)
                            put("isUser", m.isUser)
                            put("content", m.content)
                            put("thinking", m.thinking)
                            put("thinkingDurationSec", m.thinkingDurationSec.toDouble())
                            put("timestampMs", m.timestampMs)
                        }
                    )
                }
                put("messages", msgsArr)
            }
            arr.put(sObj)
        }
        prefs(context).edit().putString(KEY_SESSIONS_JSON, arr.toString()).apply()
    }

    private fun parseSessions(raw: String?): List<AiChatSession> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val sObj = arr.getJSONObject(i)
                    val msgsArr = sObj.optJSONArray("messages") ?: JSONArray()
                    val msgs = buildList {
                        for (j in 0 until msgsArr.length()) {
                            val mObj = msgsArr.getJSONObject(j)
                            add(
                                AiMessage(
                                    id = mObj.getString("id"),
                                    isUser = mObj.getBoolean("isUser"),
                                    content = mObj.optString("content", ""),
                                    thinking = mObj.optString("thinking", ""),
                                    thinkingDurationSec = mObj.optDouble("thinkingDurationSec", 0.0).toFloat(),
                                    timestampMs = mObj.optLong("timestampMs", System.currentTimeMillis())
                                )
                            )
                        }
                    }
                    add(
                        AiChatSession(
                            id = sObj.getString("id"),
                            title = sObj.optString("title", ""),
                            isPinned = sObj.optBoolean("isPinned", false),
                            updatedAtMs = sObj.optLong("updatedAtMs", System.currentTimeMillis()),
                            messages = msgs
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }
}
