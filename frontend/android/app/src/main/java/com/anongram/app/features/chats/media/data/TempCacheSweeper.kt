package com.anongram.app.features.chats.media.data

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File

/**
 * Безопасная очистка временных незашифрованных медиафайлов в `cacheDir` по TTL:
 * - `shared_cache/` (файлы, отданные наружу через Share Sheet): удаляются через 20 минут,
 *   чтобы внешнее приложение успело прочитать файл даже если пользователь оставил экран «Поделиться».
 * - Зависшие черновики/промежуточные файлы (`edited_*`, `send_img_*`, `send_vid_*`, `video_cover_*`,
 *   `video_circle_*`, `voice_*`, `stt_sys_*`, `share_avatar_*`): удаляются через 30 минут.
 */
object TempCacheSweeper {

    const val DEFAULT_SHARE_TTL_MS = 20 * 60_000L
    const val DEFAULT_TEMP_TTL_MS = 30 * 60_000L
    const val DEFAULT_STREAM_CACHE_TTL_MS = 6 * 60 * 60_000L

    private val tempPrefixes = listOf(
        "edited_",
        "send_img_",
        "send_vid_",
        "video_cover_",
        "video_circle_",
        "voice_",
        "stt_sys_",
        "share_avatar_"
    )

    private val ioScope = CoroutineScope(Dispatchers.IO)

    fun sweepStaleCachesAsync(context: Context) {
        val cacheDir = context.applicationContext.cacheDir
        ioScope.launch {
            runCatching { sweepStaleCaches(cacheDir) }
        }
    }

    fun sweepShareCache(
        cacheDir: File,
        nowMs: Long = System.currentTimeMillis(),
        maxAgeMs: Long = DEFAULT_SHARE_TTL_MS
    ): Int {
        val shareDir = File(cacheDir, "shared_cache")
        if (!shareDir.exists() || !shareDir.isDirectory) return 0
        var removed = 0
        shareDir.listFiles()?.forEach { child ->
            if (child.isFile && (nowMs - child.lastModified()) >= maxAgeMs) {
                if (child.delete()) removed += 1
            }
        }
        return removed
    }

    fun sweepStaleCaches(
        cacheDir: File,
        nowMs: Long = System.currentTimeMillis(),
        maxShareAgeMs: Long = DEFAULT_SHARE_TTL_MS,
        maxTempAgeMs: Long = DEFAULT_TEMP_TTL_MS
    ): Int {
        if (!cacheDir.exists() || !cacheDir.isDirectory) return 0
        var removed = sweepShareCache(cacheDir, nowMs, maxShareAgeMs)
        val streamDir = File(cacheDir, "stream_cache")
        if (streamDir.exists() && streamDir.isDirectory) {
            streamDir.listFiles()?.forEach { child ->
                if (child.isFile && (nowMs - child.lastModified()) >= DEFAULT_STREAM_CACHE_TTL_MS) {
                    if (child.delete()) removed += 1
                }
            }
        }
        cacheDir.listFiles()?.forEach { file ->
            if (!file.isFile) return@forEach
            val name = file.name
            val isTempMedia = tempPrefixes.any { name.startsWith(it) }
            if (isTempMedia && (nowMs - file.lastModified()) >= maxTempAgeMs) {
                if (file.delete()) removed += 1
            }
        }
        return removed
    }
}
