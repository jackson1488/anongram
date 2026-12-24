package com.anongram.app.core.assets

import android.content.Context
import com.anongram.llama.LlamaNativeBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Загрузчик опциональных нативных `.so` модулей из репозитория `jackson1488/anongram-assets`.
 * Ядро Rust (`libanongram_ffi.so`) всегда остаётся в APK; тяжёлые модули подгружаются по требованию.
 */
object NativeModuleManager {
    const val LLAMA_SO = "libanongram_llama.so"
    const val WHISPER_SO = "libanongram_whisper.so"
    const val VOSK_SO = "libvosk.so"
    const val TRANSLATE_KIT_SO = "libtranslate-kit.so"

    private const val BASE_URL = "https://raw.githubusercontent.com/jackson1488/anongram-assets/main/"

    // Pinned at release time, never fetch verification data alongside executable code.
    private val hashes = mapOf(
        LLAMA_SO to "a49bf9bff196b68037d29b57bf09280f51a953f2072e38ee360d99925cd455ea",
        WHISPER_SO to "3bd5f394841ddc2fe29196c54e9073fb25bc40ae630afd6e51b38d210f78f941",
        VOSK_SO to "29ddc0282af7e44c790f2a7dfbcf7ed9e557361dc1acf609142c89b792d714e1",
        TRANSLATE_KIT_SO to "7c5982ccbec2cc14c7f1fa3486251c928eba5ba18312bbe7f35fcccf54367376"
    )

    private fun verified(file: File, name: String): Boolean {
        val expected = hashes[name] ?: return false
        if (!file.isFile || file.length() !in 100_000L..32_000_000L) return false
        return runCatching {
            val digest = java.security.MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
            digest.digest().joinToString("") { "%02x".format(it) } == expected
        }.getOrDefault(false)
    }

    fun libsDir(context: Context): File =
        File(context.applicationContext.filesDir, "native_libs/arm64-v8a").apply { mkdirs() }

    fun libFile(context: Context, soName: String): File = File(libsDir(context), soName)

    fun requiredSoForCategory(category: ModuleCategory): String = when (category) {
        ModuleCategory.VOICE_WHISPER -> WHISPER_SO
        ModuleCategory.VOICE_VOSK -> VOSK_SO
        ModuleCategory.TRANSLATION -> TRANSLATE_KIT_SO
    }

    fun isInstalled(context: Context, soName: String): Boolean {
        val f = libFile(context, soName)
        return verified(f, soName)
    }

    suspend fun ensureDownloaded(context: Context, soName: String): Boolean = withContext(Dispatchers.IO) {
        val dir = libsDir(context)
        val target = File(dir, soName)
        if (soName !in hashes) return@withContext false
        if (verified(target, soName)) return@withContext true

        val part = File.createTempFile(soName, ".part", dir)
        runCatching {
            val conn = (URL("$BASE_URL$soName").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = true
                connectTimeout = 10_000
                readTimeout = 30_000
                setRequestProperty("User-Agent", "AnonGram/1.0")
            }
            try {
                if (conn.responseCode !in 200..299) return@withContext false
                conn.inputStream.use { input ->
                    part.outputStream().use { output -> input.copyTo(output) }
                }
                if (!verified(part, soName)) {
                    part.delete()
                    return@withContext false
                }
                com.anongram.app.features.settings.data_storage.data.NetworkTrafficTracker.recordReceived(
                    context,
                    com.anongram.app.features.settings.data_storage.data.TrafficCategory.MODULES,
                    part.length()
                )
                part.renameTo(target)
            } finally {
                conn.disconnect()
            }
        }.getOrElse {
            part.delete()
            false
        }
    }

    fun loadLibrary(context: Context, soName: String, fallbackLibName: String): Boolean {
        val dir = libsDir(context)
        if (soName == VOSK_SO && isInstalled(context, soName)) {
            System.setProperty("jna.library.path", dir.absolutePath)
        }
        val external = File(dir, soName)
        if (verified(external, soName)) {
            return runCatching {
                System.load(external.absolutePath)
                true
            }.getOrDefault(false)
        }
        return runCatching {
            System.loadLibrary(fallbackLibName)
            true
        }.getOrDefault(false)
    }

    suspend fun ensureLlamaReady(context: Context): Boolean {
        if (LlamaNativeBridge.isAvailable) return true
        if (!ensureDownloaded(context, LLAMA_SO)) return false
        val path = File(libsDir(context), LLAMA_SO).absolutePath
        return LlamaNativeBridge.loadFromPath(path)
    }
}
