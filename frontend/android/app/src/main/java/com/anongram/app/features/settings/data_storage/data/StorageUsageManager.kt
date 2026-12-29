package com.anongram.app.features.settings.data_storage.data

import android.content.Context
import android.os.Environment
import android.os.StatFs
import com.anongram.app.core.db.schema.chats.ChatsDbDao
import com.anongram.app.core.theme.AnonGramThemes
import com.anongram.app.core.theme.SharedPrefsThemeRepository
import com.anongram.app.features.auth.data.wipe.AccountWipeManager
import com.anongram.app.features.chats.media.data.IndexedMediaEntry
import com.anongram.app.features.chats.media.data.MediaVaultCategory
import com.anongram.app.features.chats.media.data.MediaVaultManager
import com.anongram.app.features.settings.data_storage.domain.ChatStorageSummary
import com.anongram.app.features.settings.data_storage.domain.DetailedStorageReport
import com.anongram.app.features.settings.data_storage.domain.StorageBucket
import java.io.File
import com.anongram.app.features.chats.media.voice.stt.tinyasr.TinyAsrStorage
import kotlinx.coroutines.runBlocking

data class StorageStats(
    val cacheBytes: Long,
    val dataBytes: Long
) {
    val totalBytes: Long get() = cacheBytes + dataBytes
}

/**
 * Подсчёт реального размера кэша и локальных данных AnonGram на диске и их безопасная очистка.
 */
object StorageUsageManager {

    fun calculateUsage(context: Context): StorageStats {
        val appContext = context.applicationContext
        val cacheDirs = listOfNotNull(
            appContext.cacheDir,
            appContext.codeCacheDir,
            appContext.externalCacheDir
        ).distinctBy { it.absolutePath }

        val cacheBytes = cacheDirs.sumOf { dirSize(it) }
        val dataDir = appContext.filesDir?.parentFile
        val totalAppDataBytes = if (dataDir != null && dataDir.exists()) dirSize(dataDir) else 0L
        val dataBytes = (totalAppDataBytes - cacheBytes).coerceAtLeast(0L)
        return StorageStats(cacheBytes = cacheBytes, dataBytes = dataBytes)
    }

    fun calculateDetailedReport(context: Context): DetailedStorageReport {
        val base = calculateUsage(context)
        val allEntries = MediaVaultManager.listAllIndexed(limit = 1000)
        val chatMeta = ChatsDbDao.loadAllChatMeta()

        val bucketTotals = mutableMapOf<StorageBucket, Long>()
        StorageBucket.entries.forEach { bucketTotals[it] = 0L }

        val byChat = linkedMapOf<String, MutableList<IndexedMediaEntry>>()
        for (entry in allEntries) {
            val bucket = bucketForEntry(entry)
            bucketTotals[bucket] = (bucketTotals[bucket] ?: 0L) + entry.sizeBytes
            if (entry.chatId != "__profile_avatar__") {
                byChat.getOrPut(entry.chatId) { mutableListOf() }.add(entry)
            }
        }
        val installedModules = scanInstalledModules(context)
        bucketTotals[StorageBucket.MODULES] = installedModules.sumOf { it.sizeBytes }
        bucketTotals[StorageBucket.OTHER_CACHE] = (bucketTotals[StorageBucket.OTHER_CACHE] ?: 0L) + base.cacheBytes

        val chatSummaries = byChat.map { (chatId, list) ->
            val meta = chatMeta[chatId]
            val title = when {
                chatId == "0" -> "Избранное"
                !meta?.title.isNullOrBlank() -> meta!!.title
                else -> "Чат ${chatId.take(8)}"
            }
            val perBucket = mutableMapOf<StorageBucket, Long>()
            for (e in list) {
                val b = bucketForEntry(e)
                perBucket[b] = (perBucket[b] ?: 0L) + e.sizeBytes
            }
            val peerPid = chatId.removePrefix("dm_").lowercase()
            val contactAv = com.anongram.app.features.contacts.data.InMemoryContactRepository
                .findByKeyOrId(peerPid)?.avatarUri
                ?: com.anongram.app.features.contacts.data.InMemoryContactRepository
                    .findByKeyOrId(chatId)?.avatarUri
            ChatStorageSummary(
                chatId = chatId,
                title = title,
                avatarUri = meta?.avatarUri?.takeIf { it.isNotBlank() && !it.equals("null", true) } ?: contactAv,
                totalBytes = list.sumOf { it.sizeBytes },
                bytesByBucket = perBucket,
                entries = list
            )
        }.sortedByDescending { it.totalBytes }

        val deviceTotal = runCatching {
            val stat = StatFs(Environment.getDataDirectory().path)
            stat.blockCountLong * stat.blockSizeLong
        }.getOrDefault(0L)

        return DetailedStorageReport(
            totalCacheBytes = base.cacheBytes,
            totalDataBytes = base.dataBytes,
            deviceTotalBytes = deviceTotal,
            bytesByBucket = bucketTotals,
            chatSummaries = chatSummaries,
            allEntriesNewestFirst = allEntries.filter { it.chatId != "__profile_avatar__" },
            installedModules = installedModules
        )
    }

    fun scanInstalledModules(context: Context): List<com.anongram.app.features.settings.data_storage.domain.InstalledModuleStorageItem> {
        val appCtx = context.applicationContext
        val results = mutableListOf<com.anongram.app.features.settings.data_storage.domain.InstalledModuleStorageItem>()

        // 1. Внешние пакеты (Whisper, Vosk, Офлайн-перевод) из filesDir/anongram_modules/<id>/
        val modulesDir = File(appCtx.filesDir, "anongram_modules")
        if (modulesDir.exists() && modulesDir.isDirectory) {
            modulesDir.listFiles()?.forEach { child ->
                // TinyASR is managed as a tree of its real component files below.
                if(child.name=="tinyasr-v1")return@forEach
                val sz = dirSize(child)
                if (sz > 1024L) {
                    val spec = com.anongram.app.core.assets.ModuleAssetManifest.findById(child.name)
                    results += com.anongram.app.features.settings.data_storage.domain.InstalledModuleStorageItem(
                        id = "mod_ext_${child.name}",
                        title = spec?.titleRu ?: child.name,
                        subtitle = spec?.category?.name ?: "Module",
                        path = child.absolutePath,
                        sizeBytes = sz
                    )
                }
            }
        }

        // 2. Нативные .so модули (llama, whisper, vosk, translate-kit)
        val nativeDir = File(appCtx.filesDir, "native_libs/arm64-v8a")
        if (nativeDir.exists() && nativeDir.isDirectory) {
            nativeDir.listFiles()?.forEach { f ->
                val sz = dirSize(f)
                if (sz > 1024L) {
                    results += com.anongram.app.features.settings.data_storage.domain.InstalledModuleStorageItem(
                        id = "mod_so_${f.name}",
                        title = f.name,
                        subtitle = "Native Engine (.so)",
                        path = f.absolutePath,
                        sizeBytes = sz
                    )
                }
            }
        }

        // 3. Локальные AI-модели (.gguf)
        listOf("models", "ai_models", "local_ai", "gguf").forEach { dirName ->
            val d = File(appCtx.filesDir, dirName)
            if (d.exists() && d.isDirectory) {
                d.listFiles()?.forEach { f ->
                    val sz = dirSize(f)
                    if (sz > 1024L) {
                        results += com.anongram.app.features.settings.data_storage.domain.InstalledModuleStorageItem(
                            id = "mod_ai_${dirName}_${f.name}",
                            title = f.name,
                            subtitle = "Local AI Model",
                            path = f.absolutePath,
                            sizeBytes = sz
                        )
                    }
                }
            }
        }

        // 4. ML Kit (переводчик / распознавание)
        listOfNotNull(appCtx.noBackupFilesDir, appCtx.filesDir).forEach { root ->
            root.listFiles()?.forEach { f ->
                val nameLower = f.name.lowercase()
                if (nameLower.contains("mlkit") || nameLower.contains("translate")) {
                    val sz = dirSize(f)
                    if (sz > 1024L) {
                        results += com.anongram.app.features.settings.data_storage.domain.InstalledModuleStorageItem(
                            id = "mod_mlkit_${f.absolutePath.hashCode()}",
                            title = "ML Kit · ${f.name}",
                            subtitle = "ML Kit / Translation",
                            path = f.absolutePath,
                            sizeBytes = sz
                        )
                    }
                }
            }
        }

        val ru=com.anongram.app.core.i18n.LanguageSettingsStore.language.value ==
            com.anongram.app.core.i18n.AppLanguage.RU
        results += TinyAsrStorage.items(appCtx,ru)
        return results.sortedByDescending { it.sizeBytes }
    }

    fun deleteInstalledModules(context: Context, moduleIds: Set<String>) {
        if (moduleIds.isEmpty()) return
        val installed = scanInstalledModules(context)
        val tiny=installed.filter{it.groupId==TinyAsrStorage.GROUP}
        val selectedTiny=tiny.filter{it.id in moduleIds}
        if(selectedTiny.isNotEmpty()) {
            if(selectedTiny.size==tiny.size)runBlocking { TinyAsrStorage.deleteAll(context) }
            else selectedTiny.forEach{TinyAsrStorage.deleteItem(context,it.id)}
        }
        installed.filter { it.id in moduleIds && it.groupId!=TinyAsrStorage.GROUP }.forEach { item ->
            val f = File(item.path)
            if (f.isDirectory) deleteChildren(f)
            runCatching { f.delete() }
        }
        runCatching {
            com.anongram.app.core.assets.ExternalAssetManager.getInstance(context).refreshAllStates()
        }
    }

    fun clearSelectedBuckets(context: Context, buckets: Set<StorageBucket>): DetailedStorageReport {
        if (StorageBucket.OTHER_CACHE in buckets) {
            clearCache(context)
        }
        if (StorageBucket.MODULES in buckets) {
            val allModIds = scanInstalledModules(context).map { it.id }.toSet()
            deleteInstalledModules(context, allModIds)
        }
        val entries = MediaVaultManager.listAllIndexed(limit = 5000)
        val toDelete = entries.filter { bucketForEntry(it) in buckets }.map { it.fileId }
        MediaVaultManager.deleteMediaFiles(toDelete)
        return calculateDetailedReport(context)
    }

    fun clearChatSelectedBuckets(context: Context, chatId: String, buckets: Set<StorageBucket>): DetailedStorageReport {
        val entries = MediaVaultManager.listByChat(chatId, limit = 5000)
        val toDelete = entries.filter { bucketForEntry(it) in buckets }.map { it.fileId }
        MediaVaultManager.deleteMediaFiles(toDelete)
        return calculateDetailedReport(context)
    }

    fun bucketForEntry(entry: IndexedMediaEntry): StorageBucket {
        if (entry.chatId == "__profile_avatar__") return StorageBucket.PROFILE_AVATARS
        return when (entry.category) {
            MediaVaultCategory.VIDEO, MediaVaultCategory.VIDEO_NOTES -> StorageBucket.VIDEO
            MediaVaultCategory.PHOTO -> StorageBucket.PHOTOS
            MediaVaultCategory.MUSIC -> StorageBucket.MUSIC
            MediaVaultCategory.VOICE -> StorageBucket.VOICE
            MediaVaultCategory.FILES -> StorageBucket.FILES
        }
    }

    fun clearCache(context: Context): StorageStats {
        val appContext = context.applicationContext
        listOfNotNull(
            appContext.cacheDir,
            appContext.codeCacheDir,
            appContext.externalCacheDir
        ).forEach { dir ->
            deleteChildren(dir)
        }
        return calculateUsage(appContext)
    }

    fun clearAllLocalData(context: Context): StorageStats {
        val appContext = context.applicationContext
        // Полная локальная очистка (БД, ключи AndroidKeyStore, PasscodeStore, медиа, prefs)
        // без удаления аккаунта на сервере (/api/v1/account/burn не вызывается).
        AccountWipeManager.wipeDeviceLocally(appContext)
        clearCache(appContext)
        appContext.filesDir?.let { deleteChildren(it) }
        appContext.getExternalFilesDir(null)?.let { deleteChildren(it) }
        val dataDir = appContext.filesDir?.parentFile
        File(dataDir, "databases").takeIf { it.exists() }?.let { deleteChildren(it) }
        File(dataDir, "shared_prefs").takeIf { it.exists() }?.let { prefsDir ->
            prefsDir.listFiles()?.forEach { file ->
                if (file.isFile) {
                    val prefName = file.nameWithoutExtension
                    appContext.getSharedPreferences(prefName, Context.MODE_PRIVATE)
                        .edit()
                        .clear()
                        .commit()
                }
            }
            deleteChildren(prefsDir)
        }
        SharedPrefsThemeRepository(appContext).saveThemeId(AnonGramThemes.SYSTEM_VIOLET_THEME_ID)
        return calculateUsage(appContext)
    }

    fun formatSize(bytes: Long, isRu: Boolean): String {
        val kb = 1024.0
        val mb = kb * 1024.0
        val gb = mb * 1024.0
        return when {
            bytes >= gb -> String.format(java.util.Locale.US, "%.2f %s", bytes / gb, if (isRu) "ГБ" else "GB")
            bytes >= mb -> String.format(java.util.Locale.US, "%.1f %s", bytes / mb, if (isRu) "МБ" else "MB")
            bytes >= kb -> String.format(java.util.Locale.US, "%.0f %s", bytes / kb, if (isRu) "КБ" else "KB")
            else -> "$bytes ${if (isRu) "Б" else "B"}"
        }
    }

    private fun dirSize(file: File?): Long {
        if (file == null || !file.exists()) return 0L
        if (file.isFile) return file.length()
        val children = file.listFiles() ?: return 0L
        var sum = 0L
        for (child in children) {
            sum += dirSize(child)
        }
        return sum
    }

    private fun deleteChildren(dir: File) {
        if (!dir.exists() || !dir.isDirectory) return
        dir.listFiles()?.forEach { child ->
            if (child.isDirectory) {
                deleteChildren(child)
            }
            child.delete()
        }
    }
}
