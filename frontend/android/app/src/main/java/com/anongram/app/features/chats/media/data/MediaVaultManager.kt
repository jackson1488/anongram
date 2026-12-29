package com.anongram.app.features.chats.media.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.util.LruCache
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.features.chats.messages.domain.MessageAttachment
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.CipherOutputStream
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

enum class MediaVaultCategory(val folderName: String) {
    VOICE("voice"),
    MUSIC("music"),
    VIDEO_NOTES("video_notes"),
    VIDEO("video"),
    PHOTO("photo"),
    FILES("files")
}

data class IndexedMediaEntry(
    val fileId: String,
    val chatId: String,
    val category: MediaVaultCategory,
    val encPath: String,
    val mimeType: String,
    val sizeBytes: Long,
    val durationMs: Long,
    val createdAt: Long
)

/**
 * Модульное шифрованное хранилище медиафайлов AnonGram.
 *
 * - Сортировка по папкам: `filesDir/media_enc/<category>/<chat_id>/<file_id>.enc`
 * - Потоковое шифрование (AES-256-CTR) без загрузки целых видео в RAM и без BLOB в SQLite
 * - Ключи/IV и метаданные хранятся в зашифрованной `anongram.db` (`media_index`)
 * - Миниатюры фото кэшируются в RAM (`LruCache`) для плавного скролла 120 FPS
 */
object MediaVaultManager {

    /** Local unsent recordings are vault assets, never ordinary chat cache. */
    internal const val VOICE_DRAFT_CHAT_ID = "__voice_capture_drafts__"
    private const val ROOT_DIR = "media_enc"
    private const val TRANSFORMATION = "AES/CTR/NoPadding"
    private const val KEY_BYTES = 32
    private const val IV_BYTES = 16
    private const val BUFFER_SIZE = 64 * 1024

    private val thumbCache = object : LruCache<String, ByteArray>(16 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ByteArray): Int = value.size
    }

    init {
        com.anongram.app.core.db.AnonGramEncryptedDb.addScopeResetListener { _, _ ->
            thumbCache.evictAll()
        }
    }

    private val fileIdPattern = Regex("[a-zA-Z0-9][a-zA-Z0-9_-]{0,127}")
    private val folderNames = MediaVaultCategory.entries.map { it.folderName }.toSet()

    fun isValidFileId(fileId: String): Boolean = fileIdPattern.matches(fileId)

    private fun sanitizeSegment(raw: String): String =
        raw.replace(Regex("[^a-zA-Z0-9._-]"), "_").take(64)
            .takeUnless { it.isEmpty() || it == "." || it == ".." } ?: "default"

    private fun accountMediaRoot(context: Context): File {
        val base = File(context.applicationContext.filesDir, ROOT_DIR)
        val scope = com.anongram.app.core.db.AnonGramEncryptedDb.activeAccountScope
        return if (scope == "default") base else File(base, "acct_$scope")
    }

    private fun indexedFile(path: String, context: Context? = AnonGramEncryptedDb.getAppContextOrNull()): File? {
        val appContext = context ?: return null
        return runCatching {
            val filesDir = appContext.applicationContext.filesDir.absoluteFile
            val logicalRoot = accountMediaRoot(appContext).absoluteFile
            val root = File(filesDir.canonicalFile, logicalRoot.relativeTo(filesDir).path)
            val absolutePath = File(path).absolutePath
            val relative = when {
                absolutePath.startsWith(logicalRoot.path + File.separator) ->
                    absolutePath.removePrefix(logicalRoot.path + File.separator)
                absolutePath.startsWith(root.path + File.separator) ->
                    absolutePath.removePrefix(root.path + File.separator)
                else -> return@runCatching null
            }
            val parts = relative.split(File.separatorChar)
            val file = File(root, relative)
            file.takeIf {
                root.canonicalFile == root && parts.size == 3 && parts[0] in folderNames &&
                    parts[1] == sanitizeSegment(parts[1]) && parts[2].endsWith(".enc") &&
                    file.canonicalFile == file
            }
        }.getOrNull()
    }

    fun encryptAndStore(
        context: Context,
        chatId: String,
        category: MediaVaultCategory,
        source: InputStream,
        mimeType: String = "application/octet-stream",
        durationMs: Long = 0L,
        fileId: String = UUID.randomUUID().toString(),
        knownTotalBytes: Long = 0L,
        onProgress: ((writtenBytes: Long, totalBytes: Long) -> Unit)? = null
    ): IndexedMediaEntry? {
        if (!isValidFileId(fileId)) return null
        val scope = AnonGramEncryptedDb.activeAccountScope
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return null
        val dir = File(File(accountMediaRoot(context), category.folderName), sanitizeSegment(chatId))
        val outFile = indexedFile(File(dir, "${UUID.randomUUID()}.enc").absolutePath, context) ?: return null
        val keyNonce = ByteArray(KEY_BYTES + IV_BYTES).also { SecureRandom().nextBytes(it) }
        val keySpec = SecretKeySpec(keyNonce, 0, KEY_BYTES, "AES")
        val ivSpec = IvParameterSpec(keyNonce, KEY_BYTES, IV_BYTES)

        var totalBytes = 0L
        var lastReported = -1L
        return runCatching {
            if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) return@runCatching null
            val cipher = Cipher.getInstance(TRANSFORMATION).apply {
                init(Cipher.ENCRYPT_MODE, keySpec, ivSpec)
            }
            if (knownTotalBytes > 0L) onProgress?.invoke(0L, knownTotalBytes)
            CipherOutputStream(FileOutputStream(outFile), cipher).use { cos ->
                val buf = ByteArray(BUFFER_SIZE)
                while (true) {
                    val read = source.read(buf)
                    if (read <= 0) break
                    cos.write(buf, 0, read)
                    totalBytes += read
                    if (knownTotalBytes > 0L && (totalBytes - lastReported >= 512L * 1024L || totalBytes >= knownTotalBytes)) {
                        lastReported = totalBytes
                        onProgress?.invoke(totalBytes, knownTotalBytes)
                    }
                }
            }
            if (totalBytes > 0L) onProgress?.invoke(totalBytes, knownTotalBytes.coerceAtLeast(totalBytes))

            val now = System.currentTimeMillis()
            val cv = ContentValues().apply {
                put("file_id", fileId)
                put("chat_id", chatId)
                put("media_type", category.folderName)
                put("enc_path", outFile.absolutePath)
                put("mime_type", mimeType)
                put("size_bytes", totalBytes)
                put("duration_ms", durationMs)
                put("key_nonce", keyNonce)
                put("created_at", now)
            }
            if (scope != AnonGramEncryptedDb.activeAccountScope ||
                db.insert("media_index", SQLiteDatabase.CONFLICT_IGNORE, cv) == -1L
            ) {
                outFile.delete()
                return@runCatching null
            }

            IndexedMediaEntry(
                fileId = fileId,
                chatId = chatId,
                category = category,
                encPath = outFile.absolutePath,
                mimeType = mimeType,
                sizeBytes = totalBytes,
                durationMs = durationMs,
                createdAt = now
            )
        }.onFailure { err ->
            android.util.Log.w("MediaVaultManager", "encryptAndStore failed fileId=$fileId cat=$category", err)
            runCatching { if (outFile.exists()) outFile.delete() }
        }.getOrNull()
    }

    fun openDecryptedStream(fileId: String): InputStream? {
        thumbCache.get(fileId)?.let { return ByteArrayInputStream(it) }
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return null
        var encPath: String? = null
        var keyNonce: ByteArray? = null
        db.query(
            "SELECT enc_path, key_nonce FROM media_index WHERE file_id = ? LIMIT 1",
            arrayOf(fileId)
        ).use { c ->
            if (c.moveToFirst()) {
                encPath = c.getString(0)
                keyNonce = c.getBlob(1)
            }
        }
        val path = encPath ?: return null
        val kn = keyNonce ?: return null
        if (kn.size < KEY_BYTES + IV_BYTES) return null
        val file = indexedFile(path) ?: return null
        if (!file.isFile) return null

        val cipher = Cipher.getInstance(TRANSFORMATION).apply {
            init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(kn, 0, KEY_BYTES, "AES"),
                IvParameterSpec(kn, KEY_BYTES, IV_BYTES)
            )
        }
        return CipherInputStream(FileInputStream(file), cipher)
    }

    fun openSeekableSource(fileId: String): SeekableAesCtrSource? {
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return null
        var encPath: String? = null
        var keyNonce: ByteArray? = null
        db.query(
            "SELECT enc_path, key_nonce FROM media_index WHERE file_id = ? LIMIT 1",
            arrayOf(fileId)
        ).use { c ->
            if (c.moveToFirst()) {
                encPath = c.getString(0)
                keyNonce = c.getBlob(1)
            }
        }
        val path = encPath ?: return null
        val kn = keyNonce ?: return null
        if (kn.size < KEY_BYTES + IV_BYTES) return null
        val file = indexedFile(path) ?: return null
        if (!file.isFile) return null
        return SeekableAesCtrSource(
            file = file,
            key = kn.copyOfRange(0, KEY_BYTES),
            baseIv = kn.copyOfRange(KEY_BYTES, KEY_BYTES + IV_BYTES)
        )
    }

    fun openMediaDataSource(uriOrFileId: String?): VaultMediaDataSource? {
        val fid = extractFileId(uriOrFileId) ?: uriOrFileId?.takeIf { !it.contains("://") } ?: return null
        return openSeekableSource(fid)?.let { VaultMediaDataSource(it) }
    }

    fun decryptToBytes(
        fileId: String,
        cacheInRam: Boolean = true,
        maxBytes: Int = 32 * 1024 * 1024
    ): ByteArray? {
        thumbCache.get(fileId)?.let { return it }
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return null
        var sizeBytes = -1L
        runCatching {
            db.query("SELECT size_bytes FROM media_index WHERE file_id = ? LIMIT 1", arrayOf(fileId)).use { c ->
                if (c.moveToFirst()) sizeBytes = c.getLong(0)
            }
        }
        if (sizeBytes > maxBytes) return null
        val bytes = openDecryptedStream(fileId)?.use { it.readBytes() } ?: return null
        if (cacheInRam && bytes.size <= 4 * 1024 * 1024) {
            thumbCache.put(fileId, bytes)
        }
        return bytes
    }

    fun listByChatAndCategory(chatId: String, category: MediaVaultCategory): List<IndexedMediaEntry> {
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return emptyList()
        return runCatching {
            val out = mutableListOf<IndexedMediaEntry>()
            db.query(
                "SELECT file_id, chat_id, media_type, enc_path, mime_type, size_bytes, duration_ms, created_at " +
                    "FROM media_index WHERE chat_id = ? AND media_type = ? ORDER BY created_at DESC",
                arrayOf(chatId, category.folderName)
            ).use { c ->
                while (c.moveToNext()) {
                    out += IndexedMediaEntry(
                        fileId = c.getString(0),
                        chatId = c.getString(1),
                        category = category,
                        encPath = c.getString(3),
                        mimeType = c.getString(4),
                        sizeBytes = c.getLong(5),
                        durationMs = c.getLong(6),
                        createdAt = c.getLong(7)
                    )
                }
            }
            out
        }.getOrDefault(emptyList())
    }

    fun getTotalBytesByCategory(): Map<MediaVaultCategory, Long> {
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return emptyMap()
        return runCatching {
            val map = linkedMapOf<MediaVaultCategory, Long>()
            db.query(
                "SELECT media_type, SUM(size_bytes) FROM media_index WHERE chat_id != ? GROUP BY media_type",
                arrayOf(VOICE_DRAFT_CHAT_ID)
            ).use { c ->
                while (c.moveToNext()) {
                    val cat = MediaVaultCategory.entries.firstOrNull { it.folderName == c.getString(0) }
                        ?: continue
                    map[cat] = c.getLong(1)
                }
            }
            map
        }.getOrDefault(emptyMap())
    }

    fun clearCategory(context: Context, category: MediaVaultCategory) {
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return
        runCatching {
            db.query("SELECT file_id, enc_path FROM media_index WHERE media_type = ? AND chat_id != ?", arrayOf(category.folderName, VOICE_DRAFT_CHAT_ID)).use { rows ->
                while (rows.moveToNext()) {
                    thumbCache.remove(rows.getString(0))
                    indexedFile(rows.getString(1), context)?.let { com.anongram.app.core.db.SecureWipeEngine.shredFile(it) }
                }
            }
            db.delete("media_index", "media_type = ? AND chat_id != ?", arrayOf(category.folderName, VOICE_DRAFT_CHAT_ID))
        }
    }

    const val VAULT_URI_PREFIX = "content://com.anongram.app.vault/"

    fun buildVaultUri(fileId: String): String = "$VAULT_URI_PREFIX$fileId"

    fun extractFileId(uri: String?): String? {
        if (uri.isNullOrBlank()) return null
        val prefix = when {
            uri.startsWith(VAULT_URI_PREFIX) -> VAULT_URI_PREFIX
            uri.startsWith("vault://") -> "vault://"
            else -> return null
        }
        return uri.removePrefix(prefix).substringBefore("?").takeIf(::isValidFileId)
    }

    fun getMimeType(fileId: String): String? {
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return null
        return runCatching {
            db.query("SELECT mime_type FROM media_index WHERE file_id = ? LIMIT 1", arrayOf(fileId)).use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
    }

    fun getIndexedMetadata(fileId: String): IndexedMediaEntry? {
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return null
        return runCatching {
            db.query(
                "SELECT chat_id, media_type, enc_path, mime_type, size_bytes, duration_ms, created_at FROM media_index WHERE file_id = ? LIMIT 1",
                arrayOf(fileId)
            ).use { c ->
                if (!c.moveToFirst()) return@use null
                val folder = c.getString(1)
                val cat = MediaVaultCategory.entries.firstOrNull { it.folderName == folder }
                    ?: MediaVaultCategory.FILES
                IndexedMediaEntry(
                    fileId = fileId,
                    chatId = c.getString(0),
                    category = cat,
                    encPath = c.getString(2),
                    mimeType = c.getString(3),
                    sizeBytes = c.getLong(4),
                    durationMs = c.getLong(5),
                    createdAt = c.getLong(6)
                )
            }
        }.getOrNull()
    }

    fun deleteMediaFile(fileId: String) {
        thumbCache.remove(fileId)
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return
        runCatching {
            var encPath: String? = null
            db.query("SELECT enc_path FROM media_index WHERE file_id = ? LIMIT 1", arrayOf(fileId)).use { c ->
                if (c.moveToFirst()) encPath = c.getString(0)
            }
            encPath?.let { indexedFile(it) }?.let { com.anongram.app.core.db.SecureWipeEngine.shredFile(it) }
            db.delete("media_index", "file_id = ?", arrayOf(fileId))
        }
    }

    fun clearChatMedia(context: Context, chatId: String) {
        val db = AnonGramEncryptedDb.getDbOrNull()
        if (db != null) {
            runCatching {
                db.query("SELECT file_id, enc_path FROM media_index WHERE chat_id = ?", arrayOf(chatId)).use { c ->
                    while (c.moveToNext()) {
                        thumbCache.remove(c.getString(0))
                        indexedFile(c.getString(1), context)?.let { com.anongram.app.core.db.SecureWipeEngine.shredFile(it) }
                    }
                }
                db.delete("media_index", "chat_id = ?", arrayOf(chatId))
            }
        }
    }

    fun listAllIndexed(limit: Int = 600): List<IndexedMediaEntry> {
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return emptyList()
        return runCatching {
            val out = mutableListOf<IndexedMediaEntry>()
            db.query(
                "SELECT file_id, chat_id, media_type, enc_path, mime_type, size_bytes, duration_ms, created_at " +
                    "FROM media_index WHERE chat_id != ? ORDER BY created_at DESC LIMIT ?",
                arrayOf(VOICE_DRAFT_CHAT_ID, limit.toString())
            ).use { c ->
                while (c.moveToNext()) {
                    val cat = MediaVaultCategory.entries.firstOrNull { it.folderName == c.getString(2) }
                        ?: MediaVaultCategory.FILES
                    out += IndexedMediaEntry(
                        fileId = c.getString(0),
                        chatId = c.getString(1),
                        category = cat,
                        encPath = c.getString(3),
                        mimeType = c.getString(4),
                        sizeBytes = c.getLong(5),
                        durationMs = c.getLong(6),
                        createdAt = c.getLong(7)
                    )
                }
            }
            out
        }.getOrDefault(emptyList())
    }

    fun listByChat(chatId: String, limit: Int = 500): List<IndexedMediaEntry> {
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return emptyList()
        return runCatching {
            val out = mutableListOf<IndexedMediaEntry>()
            db.query(
                "SELECT file_id, chat_id, media_type, enc_path, mime_type, size_bytes, duration_ms, created_at " +
                    "FROM media_index WHERE chat_id = ? ORDER BY created_at DESC LIMIT ?",
                arrayOf(chatId, limit.toString())
            ).use { c ->
                while (c.moveToNext()) {
                    val cat = MediaVaultCategory.entries.firstOrNull { it.folderName == c.getString(2) }
                        ?: MediaVaultCategory.FILES
                    out += IndexedMediaEntry(
                        fileId = c.getString(0),
                        chatId = c.getString(1),
                        category = cat,
                        encPath = c.getString(3),
                        mimeType = c.getString(4),
                        sizeBytes = c.getLong(5),
                        durationMs = c.getLong(6),
                        createdAt = c.getLong(7)
                    )
                }
            }
            out
        }.getOrDefault(emptyList())
    }

    fun deleteMediaFiles(fileIds: Collection<String>) {
        fileIds.forEach { deleteMediaFile(it) }
    }

    fun clearChatCategories(chatId: String, categories: Set<MediaVaultCategory>) {
        if (categories.isEmpty()) return
        val entries = listByChat(chatId, limit = 2000).filter { it.category in categories }
        entries.forEach { deleteMediaFile(it.fileId) }
    }

    fun enforceCacheLimits(maxCacheGb: Int, directDays: Int, groupDays: Int) {
        val all = listAllIndexed(limit = 5000).filter { it.chatId != "__profile_avatar__" }
        if (all.isEmpty()) return
        val now = System.currentTimeMillis()
        val chatMeta = com.anongram.app.core.db.schema.chats.ChatsDbDao.loadAllChatMeta()
        val remaining = mutableListOf<IndexedMediaEntry>()
        for (entry in all) {
            val isGroup = chatMeta[entry.chatId]?.chatType?.startsWith("group") == true
            val ttlDays = if (isGroup) groupDays else directDays
            if (ttlDays > 0 && (now - entry.createdAt) > ttlDays * 86_400_000L) {
                deleteMediaFile(entry.fileId)
            } else {
                remaining += entry
            }
        }
        if (maxCacheGb > 0) {
            val maxBytes = maxCacheGb.toLong() * 1024L * 1024L * 1024L
            var total = remaining.sumOf { it.sizeBytes }
            // remaining отсортирован от новых к старым — удаляем самые старые с конца
            var idx = remaining.lastIndex
            while (total > maxBytes && idx >= 0) {
                val oldest = remaining[idx]
                deleteMediaFile(oldest.fileId)
                total -= oldest.sizeBytes
                idx--
            }
        }
    }

    private val recentUriVaultDedup = java.util.concurrent.ConcurrentHashMap<String, Pair<String, Long>>()

    fun encryptFromUri(
        context: Context,
        chatId: String,
        category: MediaVaultCategory,
        uriString: String?,
        durationMs: Long = 0L,
        onProgress: ((writtenBytes: Long, totalBytes: Long) -> Unit)? = null
    ): String? {
        if (uriString.isNullOrBlank()) return uriString
        if (uriString.startsWith(VAULT_URI_PREFIX) || uriString.startsWith("android.resource://")) {
            return uriString
        }
        val dedupKey = "$chatId|${category.name}|$uriString"
        val nowMs = System.currentTimeMillis()
        recentUriVaultDedup[dedupKey]?.let { (cachedVaultUri, ts) ->
            val cachedId = extractFileId(cachedVaultUri)
            if (nowMs - ts < 30_000L && cachedId != null && getIndexedMetadata(cachedId) != null) {
                return cachedVaultUri
            }
        }
        val appCtx = context.applicationContext
        val parsed = runCatching { Uri.parse(uriString) }.getOrNull() ?: return uriString
        val inferredFromExt = when (uriString.substringBefore("?").substringAfterLast('.', "").lowercase()) {
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "mp4", "m4v" -> "video/mp4"
            "mov" -> "video/quicktime"
            "mkv" -> "video/x-matroska"
            "webm" -> "video/webm"
            "3gp" -> "video/3gpp"
            "mp3" -> "audio/mpeg"
            "m4a", "aac" -> "audio/mp4"
            "ogg", "opus" -> "audio/ogg"
            "pdf" -> "application/pdf"
            else -> null
        }
        val mime = runCatching { appCtx.contentResolver.getType(parsed) }.getOrNull()
            ?: inferredFromExt
            ?: when (category) {
                MediaVaultCategory.PHOTO -> "image/jpeg"
                MediaVaultCategory.VIDEO, MediaVaultCategory.VIDEO_NOTES -> "video/mp4"
                MediaVaultCategory.VOICE -> "audio/mp4"
                MediaVaultCategory.MUSIC -> "audio/mpeg"
                MediaVaultCategory.FILES -> "application/octet-stream"
            }
        var tempCacheFile: File? = null
        var knownSourceSize = -1L
        val stream: InputStream = when (parsed.scheme) {
            "content" -> {
                runCatching {
                    appCtx.contentResolver.openAssetFileDescriptor(parsed, "r")?.use { afd ->
                        if (afd.length > 0L) knownSourceSize = afd.length
                    }
                }
                runCatching { appCtx.contentResolver.openInputStream(parsed) }.getOrNull()
            }
            "file", null -> parsed.path?.let { path ->
                val f = File(path)
                if (f.exists() && f.isFile) {
                    knownSourceSize = f.length()
                    val isInCache = runCatching {
                        f.canonicalPath.startsWith(appCtx.cacheDir.canonicalPath + File.separator)
                    }.getOrDefault(false)
                    if (isInCache) tempCacheFile = f
                    FileInputStream(f)
                } else null
            }
            else -> null
        } ?: return uriString

        val vaultRoot = File(appCtx.filesDir, ROOT_DIR).apply { mkdirs() }
        if (knownSourceSize > 0L && vaultRoot.usableSpace > 0L && vaultRoot.usableSpace < knownSourceSize + 4L * 1024L * 1024L) {
            runCatching { stream.close() }
            return uriString
        }

        val entry = stream.use { s ->
            encryptAndStore(
                context = appCtx,
                chatId = chatId,
                category = category,
                source = s,
                mimeType = mime,
                durationMs = durationMs,
                knownTotalBytes = knownSourceSize.coerceAtLeast(0L),
                onProgress = onProgress
            )
        }
        if (entry != null) {
            runCatching { tempCacheFile?.delete() }
            val resultUri = "$VAULT_URI_PREFIX${entry.fileId}"
            recentUriVaultDedup[dedupKey] = resultUri to System.currentTimeMillis()
            return resultUri
        }
        return uriString
    }

    fun encryptAttachment(
        context: Context,
        chatId: String,
        att: MessageAttachment?,
        onProgress: ((itemUri: String, writtenBytes: Long, totalBytes: Long) -> Unit)? = null
    ): MessageAttachment? {
        if (att == null) return null
        fun enc(cat: MediaVaultCategory, uri: String?): String? =
            encryptFromUri(context, chatId, cat, uri) { w, t ->
                if (!uri.isNullOrBlank()) onProgress?.invoke(uri, w, t)
            }
        return when (att) {
            is MessageAttachment.Photo -> {
                val cat = if (att.isVideo) MediaVaultCategory.VIDEO else MediaVaultCategory.PHOTO
                att.copy(
                    uri = enc(cat, att.uri),
                    coverUri = encryptFromUri(context, chatId, MediaVaultCategory.PHOTO, att.coverUri)
                )
            }
            is MessageAttachment.MediaAlbum -> att.copy(
                items = att.items.map { item ->
                    val cat = if (item.isVideo) MediaVaultCategory.VIDEO else MediaVaultCategory.PHOTO
                    item.copy(
                        uri = enc(cat, item.uri) ?: item.uri,
                        coverUri = encryptFromUri(context, chatId, MediaVaultCategory.PHOTO, item.coverUri)
                    )
                }
            )
            is MessageAttachment.File -> att.copy(
                uri = enc(MediaVaultCategory.FILES, att.uri)
            )
            is MessageAttachment.FileGroup -> att.copy(
                items = att.items.map { it.copy(uri = enc(MediaVaultCategory.FILES, it.uri)) }
            )
            is MessageAttachment.Music -> att.copy(
                uri = enc(MediaVaultCategory.MUSIC, att.uri)
            )
            is MessageAttachment.MusicGroup -> att.copy(
                items = att.items.map { it.copy(uri = enc(MediaVaultCategory.MUSIC, it.uri)) }
            )
            is MessageAttachment.Voice -> att.copy(
                uri = enc(MediaVaultCategory.VOICE, att.uri)
            )
            is MessageAttachment.VideoCircle -> att.copy(
                uri = enc(MediaVaultCategory.VIDEO_NOTES, att.uri)
            )
            else -> att
        }
    }
}
