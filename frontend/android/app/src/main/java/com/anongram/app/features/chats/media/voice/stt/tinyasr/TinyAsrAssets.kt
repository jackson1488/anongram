package com.anongram.app.features.chats.media.voice.stt.tinyasr

import android.content.Context
import com.anongram.app.core.assets.AssetDownloadState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.coroutines.joinAll
import com.anongram.app.features.settings.data_storage.data.NetworkTrafficTracker
import com.anongram.app.features.settings.data_storage.data.TrafficCategory
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.GZIPInputStream

data class TinyAsrModelFiles(val model: String, val vad: String, val para: String?)
data class TinyAsrLidFiles(val lid: String, val vad: String)

/** Only immutable, bundled SHA-256 entries are trusted. No audio or transcript leaves the device. */
object TinyAsrAssets {
    val languages: List<String> = TinyAsrCatalog.languageCodes
    val packs = TinyAsrCatalog.packs
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = mutableMapOf<String, Deferred<File?>>()
    private var deletingAll=false
    private val mutableStates = MutableStateFlow<Map<String, AssetDownloadState>>(emptyMap())
    val states: StateFlow<Map<String, AssetDownloadState>> = mutableStates.asStateFlow()
    private const val MAX_UNPACKED = 256L * 1024L * 1024L

    fun normalizeLanguage(value: String): String? {
        val tag = value.trim().replace('_', '-')
        languages.firstOrNull { it.replace('_', '-').equals(tag, true) }?.let { return it }
        val base = tag.substringBefore('-').lowercase(Locale.ROOT)
        val alias = when (base) {
            "nb", "no" -> "no-Bokmål"
            "nn" -> "no-Nynorsk"
            "kmr", "ku" -> "ku-Kurmanji"
            "ckb" -> "ku-Sorani"
            "iw" -> "he"
            "in" -> "id"
            "zh" -> if (tag.contains("Hant", true) || tag.endsWith("-TW", true)) "zh-Hant" else "zh-Hans"
            else -> base
        }
        return languages.firstOrNull { it.equals(alias, true) } ?: languages.firstOrNull {
            it.substringBefore('-').equals(alias, true)
        }
    }

    fun languageLabel(code: String, isRussian: Boolean): String {
        val locale = if (isRussian) Locale.forLanguageTag("ru") else Locale.ENGLISH
        val tag = code.replace('_', '-')
        val base = when (tag) {
            "no-Bokmål" -> "nb"
            "no-Nynorsk" -> "nn"
            "ku-Kurmanji" -> "kmr"
            "ku-Sorani" -> "ckb"
            else -> tag.substringBefore('-')
        }
        val label = when (tag) {
            "no-Bokmål" -> if (isRussian) "Норвежский (букмол)" else "Norwegian (Bokmål)"
            "no-Nynorsk" -> if (isRussian) "Норвежский (нюнорск)" else "Norwegian (Nynorsk)"
            "ku-Kurmanji" -> if (isRussian) "Курдский (курманджи)" else "Kurdish (Kurmanji)"
            "ku-Sorani" -> if (isRussian) "Курдский (сорани)" else "Kurdish (Sorani)"
            else -> Locale.forLanguageTag(base).getDisplayLanguage(locale).ifBlank { base }
        }
        val suffix = when (tag) {
            "no-Bokmål", "no-Nynorsk", "ku-Kurmanji", "ku-Sorani" -> ""
            "zh-Hans" -> if (isRussian) " (упрощённый)" else " (simplified)"
            "zh-Hant" -> if (isRussian) " (традиционный)" else " (traditional)"
            "ja-Hira" -> if (isRussian) " (хирагана)" else " (Hiragana)"
            "ja-Kana" -> if (isRussian) " (катакана)" else " (Katakana)"
            "uz-Cyrl" -> if (isRussian) " (кириллица)" else " (Cyrillic)"
            "uz-Latn" -> if (isRussian) " (латиница)" else " (Latin)"
            "uz-Latin-Russian" -> if (isRussian) " (латиница + русский)" else " (Latin + Russian)"
            "sr-latn" -> if (isRussian) " (латиница)" else " (Latin)"
            "hi-Deva", "mr-Deva" -> if (isRussian) " (деванагари)" else " (Devanagari)"
            "ar-Levantine" -> if (isRussian) " (левантийский)" else " (Levantine)"
            "ar-Gulf" -> if (isRussian) " (Персидский залив)" else " (Gulf)"
            else -> tag.substringAfter('-', "").let {
                if (it.isEmpty()) "" else {
                    val regional = if (it.length == 2) Locale.Builder().setRegion(it).build().getDisplayCountry(locale) else it
                    " ($regional)"
                }
            }
        }
        return label.replaceFirstChar { it.titlecase(locale) } + suffix
    }

    private fun root(context: Context) = File(context.applicationContext.filesDir, "anongram_modules/tinyasr-v1")
    private fun dir(context: Context, pack: TinyAsrPack) = File(root(context), pack.outputName)
    private fun installed(context: Context, pack: TinyAsrPack): File? {
        val directory = dir(context, pack)
        val file = File(directory, pack.outputName)
        return file.takeIf { it.isFile && it.length() in 1L..MAX_UNPACKED &&
            File(directory, ".verified-${pack.sha256}").isFile }
    }

    fun refresh(context: Context) {
        synchronized(jobs) {
            if (jobs.isEmpty()) root(context).listFiles()?.filter { it.name.startsWith("stage-") }?.forEach { it.deleteRecursively() }
            packs.forEach { pack ->
                if (jobs[pack.filename]?.isActive != true) {
                    set(pack, installed(context, pack)?.let { AssetDownloadState.Installed(it.length()) } ?: AssetDownloadState.NotInstalled)
                }
            }
        }
    }

    fun startDownload(context: Context, pack: TinyAsrPack) {
        if (pack !in packs) return
        val app = context.applicationContext
        job(app, pack, true)
    }

    fun cancelDownload(pack: TinyAsrPack) {
        synchronized(jobs) { jobs[pack.filename]?.cancel() }
    }

    fun deletePack(context: Context, pack: TinyAsrPack) {
        TinyAsrBootstrap.markManuallyManaged(context)
        synchronized(jobs) {
            if (jobs[pack.filename]?.isActive == true) return
            dir(context, pack).deleteRecursively()
            set(pack, AssetDownloadState.NotInstalled)
        }
    }

    suspend fun ensureReady(context: Context, language: String, allowDownload: Boolean): TinyAsrModelFiles? {
        val code = normalizeLanguage(language) ?: return null
        val pack = TinyAsrCatalog.packFor(code) ?: return null
        val model = ensure(context, pack, allowDownload) ?: return null
        val vad = ensure(context, TinyAsrCatalog.vad, allowDownload) ?: return null
        val para = ensure(context, TinyAsrCatalog.para, allowDownload)
        return TinyAsrModelFiles(model.absolutePath, vad.absolutePath, para?.absolutePath)
    }

    suspend fun ensureLid(context: Context, allowDownload: Boolean): TinyAsrLidFiles? {
        val lid = ensure(context, TinyAsrCatalog.lid, allowDownload) ?: return null
        val vad = ensure(context, TinyAsrCatalog.vad, allowDownload) ?: return null
        return TinyAsrLidFiles(lid.absolutePath, vad.absolutePath)
    }

    /** The first-run payload deliberately excludes all language models. */
    suspend fun ensureBase(context:Context):Boolean =
        ensureLid(context,true)!=null && ensure(context,TinyAsrCatalog.para,true)!=null

    fun storageDirectory(context:Context,pack:TinyAsrPack):File=dir(context,pack)

    suspend fun deleteAll(context:Context) {
        TinyAsrBootstrap.markManuallyManaged(context)
        val running=synchronized(jobs) {
            deletingAll=true
            jobs.values.toList().also { list -> list.forEach { it.cancel() } }
        }
        try {
            running.joinAll()
            synchronized(jobs) {
                packs.forEach { pack ->
                    dir(context,pack).deleteRecursively()
                    set(pack,AssetDownloadState.NotInstalled)
                }
                root(context).listFiles()?.filter{it.name.startsWith("stage-")}?.forEach{it.deleteRecursively()}
            }
        } finally { synchronized(jobs) { deletingAll=false } }
    }

    private suspend fun ensure(context: Context, pack: TinyAsrPack, download: Boolean): File? {
        installed(context, pack)?.let { return it }
        val deferred = job(context.applicationContext, pack, download) ?: return null
        return try { deferred.await() } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
            null
        }
    }

    private fun set(pack: TinyAsrPack, value: AssetDownloadState) {
        mutableStates.update { it + (pack.filename to value) }
    }

    private fun job(context: Context, pack: TinyAsrPack, download: Boolean): Deferred<File?>? = synchronized(jobs) {
        if(deletingAll)return@synchronized null
        val existing = jobs[pack.filename]
        if (existing != null && !existing.isCompleted) return@synchronized existing
        if (!download) return@synchronized null
        val task = scope.async(start = CoroutineStart.LAZY) {
            try {
                install(context, pack)
            } catch (e: CancellationException) {
                set(pack, AssetDownloadState.NotInstalled)
                throw e
            } catch (_: Exception) {
                set(pack, AssetDownloadState.Error("Model download or verification failed"))
                null
            }
        }
        jobs[pack.filename] = task
        task.invokeOnCompletion {
            synchronized(jobs) {
                if (jobs[pack.filename] === task) jobs.remove(pack.filename)
            }
        }
        task.start()
        task
    }

    private suspend fun install(context: Context, pack: TinyAsrPack): File {
        installed(context, pack)?.let { return it }
        val root = root(context).apply { mkdirs() }
        val stage = File(root, "stage-" + java.util.UUID.randomUUID()).apply { check(mkdir()) }
        try {
            val compressed = File(stage, "compressed.gz")
            set(pack, AssetDownloadState.Downloading(0f, 0L, pack.bytes))
            val digest = MessageDigest.getInstance("SHA-256")
            val connection = openHttps(pack.url)
            var pendingTraffic=0L
            try {
                require(connection.contentLengthLong < 0 || connection.contentLengthLong == pack.bytes)
                connection.inputStream.buffered().use { input ->
                    compressed.outputStream().buffered().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var bytes = 0L
                        var last = 0L
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            bytes += count
                            pendingTraffic+=count
                            if(pendingTraffic>=1024*1024) {
                                NetworkTrafficTracker.recordReceived(context,TrafficCategory.TINY_ASR,pendingTraffic)
                                pendingTraffic=0
                            }
                            require(bytes <= pack.bytes)
                            digest.update(buffer, 0, count)
                            output.write(buffer, 0, count)
                            if (bytes - last >= 256 * 1024) {
                                last = bytes
                                set(pack, AssetDownloadState.Downloading((bytes.toDouble() / pack.bytes).toFloat(), bytes, pack.bytes))
                            }
                        }
                        require(bytes == pack.bytes)
                    }
                }
            } finally {
                if(pendingTraffic>0) NetworkTrafficTracker.recordReceived(context,TrafficCategory.TINY_ASR,pendingTraffic)
                connection.disconnect()
            }
            require(digest.digest().joinToString("") { "%02x".format(it) } == pack.sha256)
            set(pack, AssetDownloadState.Extracting)
            val extracted = File(stage, pack.outputName)
            GZIPInputStream(compressed.inputStream().buffered()).use { input ->
                extracted.outputStream().buffered().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var bytes = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        bytes += count
                        require(bytes <= MAX_UNPACKED)
                        output.write(buffer, 0, count)
                    }
                    require(bytes > 0)
                }
            }
            check(compressed.delete())
            check(File(stage, ".verified-${pack.sha256}").createNewFile())
            currentCoroutineContext().ensureActive()
            val finalDir = dir(context, pack)
            finalDir.deleteRecursively()
            check(stage.renameTo(finalDir))
            val result = File(finalDir, pack.outputName)
            set(pack, AssetDownloadState.Installed(result.length()))
            return result
        } finally {
            stage.deleteRecursively()
        }
    }

    private fun openHttps(initial: String): HttpURLConnection {
        var url = URL(initial)
        repeat(7) {
            require(url.protocol == "https")
            val connection = (url.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 15_000
                readTimeout = 15_000
                setRequestProperty("Accept-Encoding", "identity")
                setRequestProperty("User-Agent", "AnonGram-Android")
            }
            val status = connection.responseCode
            if (status in 200..299) return connection
            val next = connection.getHeaderField("Location")
            connection.disconnect()
            require(status in 300..399 && !next.isNullOrBlank())
            url = URL(url, next)
        }
        error("Too many redirects")
    }
}
