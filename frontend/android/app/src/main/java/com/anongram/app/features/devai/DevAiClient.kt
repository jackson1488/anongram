package com.anongram.app.features.devai

import android.content.Context
import com.anongram.app.features.auth.data.remote.ServerConfigStore
import com.anongram.app.features.settings.dev.data.DevModeStore
import kotlinx.coroutines.Dispatchers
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
                val conn = (URL("$baseUrl/api/v1/dev-ai/models").openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 10_000
                    readTimeout = 10_000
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
        modelOverride: String? = null
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            DevModeStore.ensureInitialized(context)
            val state = DevModeStore.state.value
            val model = modelOverride?.takeIf { it.isNotBlank() } ?: state.selectedModel
            val customUrl = state.customEndpointUrl.trim().trimEnd('/')

            val msgsJson = JSONArray().apply {
                put(
                    JSONObject()
                        .put("role", "system")
                        .put(
                            "content",
                            "You are AnonGram Dev AI assistant running inside the AnonGram encrypted messenger Dev Mode. " +
                                "Reply concisely in the user's language (Russian or English)."
                        )
                )
                history.takeLast(14).forEach { msg ->
                    put(
                        JSONObject()
                            .put("role", msg.role)
                            .put("content", msg.content)
                    )
                }
            }

            if (customUrl.isNotBlank()) {
                val endpoint = if (customUrl.endsWith("/chat/completions")) {
                    customUrl
                } else {
                    "$customUrl/chat/completions"
                }
                val payload = JSONObject()
                    .put("model", model)
                    .put("messages", msgsJson)
                    .put("temperature", 0.7)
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
                val payload = JSONObject()
                    .put("model", model)
                    .put("messages", msgsJson)
                    .put("temperature", 0.7)
                    .put("max_tokens", 1024)
                val conn = (URL("$baseUrl/api/v1/dev-ai/chat").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    doOutput = true
                    connectTimeout = 15_000
                    readTimeout = 60_000
                    setRequestProperty("Content-Type", "application/json")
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
}
