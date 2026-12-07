package com.anongram.app.features.devai

import android.content.Context
import com.anongram.app.features.auth.data.remote.ServerConfigStore
import com.anongram.app.features.settings.dev.data.DevModeStore
import com.anongram.app.features.transfer.TransferJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

data class DevAiHistoryItem(
    val role: String,
    val content: String
)

/**
 * Чистый JVM-совместимый парсер SSE-строк формата OpenAI (`data: {...}` / `[DONE]`).
 */
object SseParser {
    @Suppress("UNCHECKED_CAST")
    fun extractDeltaFromLine(rawLine: String): String? {
        val line = rawLine.trim()
        if (!line.startsWith("data:")) return null
        val payload = line.removePrefix("data:").trim()
        if (payload.isEmpty() || payload == "[DONE]") return null
        val root = runCatching { TransferJson.parseObject(payload) }.getOrNull() ?: return null
        val choices = root["choices"] as? List<Any?>
        val firstChoice = choices?.firstOrNull() as? Map<String, Any?>
        val delta = firstChoice?.get("delta") as? Map<String, Any?>
        val deltaText = delta?.get("content") as? String
        if (!deltaText.isNullOrEmpty()) return deltaText
        val msg = firstChoice?.get("message") as? Map<String, Any?>
        val msgText = msg?.get("content") as? String
        if (!msgText.isNullOrEmpty()) return msgText
        val reply = root["reply"] as? String
        if (!reply.isNullOrEmpty()) return reply
        return (root["delta"] as? String)?.takeIf { it.isNotEmpty() }
    }

    fun isDoneLine(rawLine: String): Boolean {
        val line = rawLine.trim()
        return line == "data: [DONE]" || line == "data:[DONE]"
    }
}

/**
 * Сетевой клиент AI-чата для Dev Mode.
 * По умолчанию ходит на relay-прокси (`/api/v1/dev-ai`) без хранения API-ключей в APK,
 * либо на явно заданный разработчиком custom OpenAI-compatible URL в настройках Dev Mode.
 */
object DevAiClient {

    suspend fun fetchModels(context: Context): Result<List<String>> = withContext(Dispatchers.IO) {
        runCatching {
            DevModeStore.ensureInitialized(context)
            val state = DevModeStore.state.value
            val customUrl = state.customEndpointUrl.trim().trimEnd('/')
            if (customUrl.isNotBlank()) {
                val url = if (customUrl.endsWith("/models")) customUrl else "$customUrl/models"
                val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 10_000
                    readTimeout = 10_000
                    if (state.customApiKey.isNotBlank()) {
                        setRequestProperty("Authorization", "Bearer ${state.customApiKey.trim()}")
                    }
                }
                val code = conn.responseCode
                val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader()?.use(BufferedReader::readText).orEmpty()
                if (code !in 200..299) error("HTTP $code")
                val arr = JSONObject(body).optJSONArray("data") ?: JSONArray()
                buildList {
                    for (i in 0 until arr.length()) {
                        val id = arr.optJSONObject(i)?.optString("id").orEmpty().trim()
                        if (id.isNotBlank()) add(id)
                    }
                }.also { if (it.isNotEmpty()) DevModeStore.updateAvailableModels(it) }
            } else {
                val baseUrl = ServerConfigStore.getApiBaseUrl(context).trimEnd('/')
                val authHeaders = com.anongram.app.features.auth.data.remote.AuthRemoteApi
                    .buildSignedReadHeaders(context, "dev_ai", "dev_ai")
                val conn = (URL("$baseUrl/api/v1/dev-ai/models").openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 10_000
                    readTimeout = 10_000
                    authHeaders.forEach { (k, v) -> setRequestProperty(k, v) }
                }
                val code = conn.responseCode
                val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader()?.use(BufferedReader::readText).orEmpty()
                if (code !in 200..299) error("HTTP $code")
                val arr = JSONObject(body).optJSONArray("models") ?: JSONArray()
                buildList {
                    for (i in 0 until arr.length()) {
                        val id = arr.optString(i).trim()
                        if (id.isNotBlank()) add(id)
                    }
                }.also { if (it.isNotEmpty()) DevModeStore.updateAvailableModels(it) }
            }
        }
    }

    suspend fun sendChatCompletion(
        context: Context,
        history: List<DevAiHistoryItem>,
        modelOverride: String? = null,
        systemPromptOverride: String? = null
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            DevModeStore.ensureInitialized(context)
            val state = DevModeStore.state.value
            val model = modelOverride?.takeIf { it.isNotBlank() } ?: state.selectedModel
            val customUrl = state.customEndpointUrl.trim().trimEnd('/')
            val systemPrompt = systemPromptOverride ?: defaultSystemPrompt()

            val msgsJson = buildMessagesArray(systemPrompt, history)

            if (customUrl.isNotBlank()) {
                val endpoint = if (customUrl.endsWith("/chat/completions")) {
                    customUrl
                } else {
                    "$customUrl/chat/completions"
                }
                val payload = JSONObject()
                    .put("model", model)
                    .put("messages", msgsJson)
                    .put("temperature", 0.75)
                    .put("max_tokens", 1024)
                    .put("stream", false)
                val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    doOutput = true
                    connectTimeout = 15_000
                    readTimeout = 60_000
                    setRequestProperty("Content-Type", "application/json")
                    if (state.customApiKey.isNotBlank()) {
                        setRequestProperty("Authorization", "Bearer ${state.customApiKey.trim()}")
                    }
                }
                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use {
                    it.write(payload.toString())
                    it.flush()
                }
                val code = conn.responseCode
                val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader()?.use(BufferedReader::readText).orEmpty()
                if (code !in 200..299) error("AI HTTP $code: $body")
                JSONObject(body)
                    .optJSONArray("choices")
                    ?.optJSONObject(0)
                    ?.optJSONObject("message")
                    ?.optString("content")
                    ?.trim()
                    ?.takeIf { it.isNotBlank() }
                    ?: "..."
            } else {
                val baseUrl = ServerConfigStore.getApiBaseUrl(context).trimEnd('/')
                val authHeaders = com.anongram.app.features.auth.data.remote.AuthRemoteApi
                    .buildSignedReadHeaders(context, "dev_ai", "dev_ai")
                val payload = JSONObject()
                    .put("model", model)
                    .put("messages", msgsJson)
                    .put("temperature", 0.75)
                    .put("max_tokens", 1024)
                val conn = (URL("$baseUrl/api/v1/dev-ai/chat").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    doOutput = true
                    connectTimeout = 15_000
                    readTimeout = 60_000
                    setRequestProperty("Content-Type", "application/json")
                    authHeaders.forEach { (k, v) -> setRequestProperty(k, v) }
                }
                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use {
                    it.write(payload.toString())
                    it.flush()
                }
                val code = conn.responseCode
                val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader()?.use(BufferedReader::readText).orEmpty()
                if (code !in 200..299) error("Relay AI HTTP $code: $body")
                JSONObject(body)
                    .optString("reply")
                    .trim()
                    .takeIf { it.isNotBlank() }
                    ?: "..."
            }
        }
    }

    /**
     * Потоковая генерация токенов (SSE `stream = true`) через relay (`/api/v1/dev-ai/chat/stream`)
     * или прямой OpenAI-compatible URL. При ошибке потока без токенов делает мягкий fallback на обычный запрос.
     */
    fun streamChatCompletion(
        context: Context,
        history: List<DevAiHistoryItem>,
        modelOverride: String? = null,
        systemPromptOverride: String? = null
    ): Flow<String> = flow {
        DevModeStore.ensureInitialized(context)
        val state = DevModeStore.state.value
        val model = modelOverride?.takeIf { it.isNotBlank() } ?: state.selectedModel
        val customUrl = state.customEndpointUrl.trim().trimEnd('/')
        val systemPrompt = systemPromptOverride ?: defaultSystemPrompt()
        val msgsJson = buildMessagesArray(systemPrompt, history)

        var emittedAny = false
        val streamAttempt = runCatching {
            val endpoint = if (customUrl.isNotBlank()) {
                if (customUrl.endsWith("/chat/completions")) customUrl else "$customUrl/chat/completions"
            } else {
                val baseUrl = ServerConfigStore.getApiBaseUrl(context).trimEnd('/')
                "$baseUrl/api/v1/dev-ai/chat/stream"
            }
            val payload = JSONObject()
                .put("model", model)
                .put("messages", msgsJson)
                .put("temperature", 0.75)
                .put("max_tokens", 1024)
                .put("stream", true)

            val relayAuthHeaders = if (customUrl.isBlank()) {
                com.anongram.app.features.auth.data.remote.AuthRemoteApi
                    .buildSignedReadHeaders(context, "dev_ai", "dev_ai")
            } else {
                emptyMap()
            }
            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 15_000
                readTimeout = 30_000
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "text/event-stream")
                if (customUrl.isNotBlank() && state.customApiKey.isNotBlank()) {
                    setRequestProperty("Authorization", "Bearer ${state.customApiKey.trim()}")
                }
                relayAuthHeaders.forEach { (k, v) -> setRequestProperty(k, v) }
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use {
                it.write(payload.toString())
                it.flush()
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                val errBody = conn.errorStream?.bufferedReader()?.use(BufferedReader::readText).orEmpty()
                conn.disconnect()
                error("SSE HTTP $code: $errBody")
            }
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    if (SseParser.isDoneLine(line)) break
                    val delta = SseParser.extractDeltaFromLine(line)
                    if (!delta.isNullOrEmpty()) {
                        emittedAny = true
                        emit(delta)
                    }
                }
            }
            conn.disconnect()
        }

        if (!emittedAny) {
            val fallback = sendChatCompletion(
                context = context,
                history = history,
                modelOverride = model,
                systemPromptOverride = systemPrompt
            ).getOrThrow()
            if (fallback.isNotEmpty()) emit(fallback)
        }
    }.flowOn(Dispatchers.IO)

    private fun defaultSystemPrompt(): String =
        "You are AnonGram Dev AI assistant running inside the AnonGram encrypted messenger Dev Mode. " +
            "Reply naturally in the user's language (Russian or English)."

    private fun buildMessagesArray(systemPrompt: String, history: List<DevAiHistoryItem>): JSONArray =
        JSONArray().apply {
            put(
                JSONObject()
                    .put("role", "system")
                    .put("content", systemPrompt)
            )
            history.takeLast(14).forEach { msg ->
                put(
                    JSONObject()
                        .put("role", msg.role)
                        .put("content", msg.content)
                )
            }
        }
}
