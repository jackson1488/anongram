package com.anongram.app.features.chats.media.voice.stt.tinyasr

import android.content.Context
import android.os.Build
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
import kotlinx.coroutines.flow.asStateFlow
import com.anongram.app.features.settings.data_storage.data.NetworkTrafficTracker
import com.anongram.app.features.settings.data_storage.data.TrafficCategory
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** Executable code must match a release-pinned hash and size before any load operation. */
object TinyAsrModuleManager {
    private data class NativeRelease(val filename: String, val url: String, val bytes: Long, val sha256: String)

    // Updated at release time with actual CI artifacts. Missing metadata means unavailable, not unverified download.
    private val releases: Map<String, NativeRelease> = mapOf(
        "arm64-v8a" to NativeRelease(
            filename = "libanongram_tinyasr.so",
            url = "https://raw.githubusercontent.com/jackson1488/anongram-assets/009fa20e19da231d61e74fe4ab4f35675fb15d0d/tinyasr/native/arm64-v8a/libanongram_tinyasr.so",
            bytes = 1_689_448L,
            sha256 = "08cd432e078e3769d9a700d423fa57fc3687fce7ada5a359d69f492329e2fa90",
        )
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutableState = MutableStateFlow<AssetDownloadState>(AssetDownloadState.NotInstalled)
    val state = mutableState.asStateFlow()
    private var active: Deferred<String?>? = null
    private var deletingAll=false

    val available: Boolean get() = release() != null
    private fun release(): NativeRelease? =
        Build.SUPPORTED_ABIS.firstNotNullOfOrNull { releases[it] }

    private fun target(context: Context, spec: NativeRelease): File =
        File(File(context.applicationContext.filesDir, "native_libs/tinyasr-v1"), spec.filename)

    private fun verified(file: File, spec: NativeRelease): Boolean {
        if (!file.isFile || file.length() != spec.bytes || spec.sha256.length != 64) return false
        return runCatching {
            val md = MessageDigest.getInstance("SHA-256")
            file.inputStream().buffered().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    md.update(buffer, 0, count)
                }
            }
            md.digest().joinToString("") { "%02x".format(it) } == spec.sha256
        }.getOrDefault(false)
    }

    fun refresh(context: Context) {
        if (!available) return
        scope.async {
            synchronized(this@TinyAsrModuleManager) {
                if (active?.isActive == true) return@synchronized
                val spec = release() ?: return@synchronized
                val file = target(context, spec)
                mutableState.value = if (verified(file, spec)) AssetDownloadState.Installed(file.length()) else AssetDownloadState.NotInstalled
            }
        }
    }

    fun startDownload(context: Context) { job(context.applicationContext, true) }
    @Synchronized fun cancelDownload() { active?.cancel() }
    fun storageFile(context:Context):File?=release()?.let{target(context,it)}
    suspend fun cancelAndDelete(context:Context) {
        val running=synchronized(this) { deletingAll=true;active?.also{it.cancel()} }
        try { running?.join();deleteNative(context) }
        finally { synchronized(this) { deletingAll=false } }
    }
    @Synchronized fun deleteNative(context: Context) {
        TinyAsrBootstrap.markManuallyManaged(context)
        // A running recognizer may hold a loaded .so; removing the directory entry does not unload it.
        if (active?.isActive == true) return
        val spec = release() ?: return
        val file=target(context,spec)
        file.delete()
        file.parentFile?.listFiles()?.filter { it.name.startsWith("tinyasr-engine-") && it.name.endsWith(".part") }?.forEach { it.delete() }
        mutableState.value = AssetDownloadState.NotInstalled
    }

    suspend fun ensureNative(context: Context, allowDownload: Boolean): String? {
        val deferred = job(context.applicationContext, allowDownload) ?: return null
        return try { deferred.await() } catch (_: CancellationException) {
            currentCoroutineContext().ensureActive()
            null
        }
    }

    @Synchronized
    private fun job(context: Context, allowDownload: Boolean): Deferred<String?>? {
        if(deletingAll)return null
        val spec = release() ?: return null
        active?.let { if (!it.isCompleted) return it }
        val task = scope.async(start = CoroutineStart.LAZY) {
            val dest = target(context, spec)
            if (verified(dest, spec)) {
                mutableState.value = AssetDownloadState.Installed(dest.length())
                return@async dest.absolutePath
            }
            if (!allowDownload) return@async null
            try {
                download(context,dest, spec)
                mutableState.value = AssetDownloadState.Installed(dest.length())
                dest.absolutePath
            } catch (e: CancellationException) {
                mutableState.value = AssetDownloadState.NotInstalled
                throw e
            } catch (_: Exception) {
                mutableState.value = AssetDownloadState.Error("Engine download or verification failed")
                null
            }
        }
        active = task
        task.invokeOnCompletion {
            synchronized(this) { if (active === task) active = null }
        }
        task.start()
        return task
    }

    private suspend fun download(context: Context,dest: File, spec: NativeRelease) {
        require(spec.bytes in 1L..64L * 1024L * 1024L)
        val parent = checkNotNull(dest.parentFile).apply { mkdirs() }
        val part = File.createTempFile("tinyasr-engine-", ".part", parent)
        try {
            val connection = open(URL(spec.url))
            var pendingTraffic=0L
            try {
                require(connection.contentLengthLong < 0 || connection.contentLengthLong == spec.bytes)
                connection.inputStream.buffered().use { input ->
                    part.outputStream().buffered().use { output ->
                        var received = 0L
                        var last = -256 * 1024L
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = input.read(buffer)
                            if (n < 0) break
                            received += n
                            pendingTraffic+=n
                            if(pendingTraffic>=1024*1024) {
                                NetworkTrafficTracker.recordReceived(context,TrafficCategory.TINY_ASR,pendingTraffic)
                                pendingTraffic=0
                            }
                            require(received <= spec.bytes)
                            output.write(buffer, 0, n)
                            if (received - last >= 256 * 1024L) {
                                last = received
                                mutableState.value = AssetDownloadState.Downloading(
                                    (received.toDouble() / spec.bytes).toFloat(), received, spec.bytes)
                            }
                        }
                        require(received == spec.bytes)
                    }
                }
            } finally {
                if(pendingTraffic>0) NetworkTrafficTracker.recordReceived(context,TrafficCategory.TINY_ASR,pendingTraffic)
                connection.disconnect()
            }
            require(verified(part, spec))
            // Make executable payload immutable before installing; no world-writable dynamic code.
            require(part.setReadOnly())
            currentCoroutineContext().ensureActive()
            if (dest.exists()) require(dest.delete())
            check(part.renameTo(dest))
        } finally { part.delete() }
    }

    private fun open(initial: URL): HttpURLConnection {
        var url = initial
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
