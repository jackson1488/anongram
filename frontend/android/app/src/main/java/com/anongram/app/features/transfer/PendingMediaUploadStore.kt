package com.anongram.app.features.transfer

import android.content.Context
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import java.io.File

/**
 * Персистентное (Keystore AES-256-GCM) хранилище локальных E2EE-задач на выгрузку больших медиа/файлов.
 *
 * Позволяет:
 * 1) Сразу зашифровать файл в чанковый `AGST` один раз на диск (`_upload_stage/<fileId>.agst`).
 * 2) При отсутствии интернета или обрыве связи сохранить задачу локально (`uploadId`, `uploadToken`,
 *    `uploadedBytes`, `mediaKeyB64`), не теряя уже отправленные чанки и не удаляя загрузку.
 * 3) При появлении сети мгновенно возобновить передачу ровно с места остановки без повторного шифрования.
 */
object PendingMediaUploadStore {

    private const val PREFS_NAME = "anongram_pending_media_uploads_v1"
    private const val KEY_ITEMS_ENC = "items_enc"
    private const val STAGE_DIR_REL = "media_enc/_upload_stage"
    private val ioLock = Any()

    data class StagedUploadRecord(
        val fileId: String,
        val messageId: String,
        val stagePath: String,
        val mediaKeyB64: String,
        val plainTotalLen: Long,
        val sealedLen: Long,
        val uploadId: String = "",
        val uploadToken: String = "",
        val uploadedBytes: Long = 0L,
        val expectedAcks: Int = 1,
        val categoryFolder: String = "files",
        val mimeType: String = "application/octet-stream",
        val durationMs: Long = 0L,
        val thumbB64: String = "",
        val createdAtMs: Long = System.currentTimeMillis()
    )

    fun stageFileFor(context: Context, fileId: String): File {
        val dir = File(context.applicationContext.filesDir, STAGE_DIR_REL).apply { mkdirs() }
        val safeId = fileId.replace(Regex("[^a-zA-Z0-9._-]"), "_").take(64).ifEmpty { "stage" }
        return File(dir, "$safeId.agst")
    }

    fun get(context: Context, fileId: String): StagedUploadRecord? {
        if (fileId.isBlank()) return null
        val appCtx = context.applicationContext
        synchronized(ioLock) {
            return readAllLocked(appCtx).firstOrNull { it.fileId == fileId }
        }
    }

    fun listByMessageId(context: Context, messageId: String): List<StagedUploadRecord> {
        if (messageId.isBlank()) return emptyList()
        val appCtx = context.applicationContext
        synchronized(ioLock) {
            return readAllLocked(appCtx).filter { it.messageId == messageId }
        }
    }

    fun upsert(context: Context, record: StagedUploadRecord) {
        if (record.fileId.isBlank()) return
        val appCtx = context.applicationContext
        synchronized(ioLock) {
            val cur = readAllLocked(appCtx).toMutableList()
            val idx = cur.indexOfFirst { it.fileId == record.fileId }
            if (idx >= 0) cur[idx] = record else cur.add(record)
            writeAllLocked(appCtx, cur)
        }
    }

    fun updateSessionProgress(
        context: Context,
        fileId: String,
        uploadId: String,
        uploadToken: String,
        uploadedBytes: Long
    ) {
        if (fileId.isBlank()) return
        val appCtx = context.applicationContext
        synchronized(ioLock) {
            val cur = readAllLocked(appCtx).toMutableList()
            val idx = cur.indexOfFirst { it.fileId == fileId }
            if (idx >= 0) {
                cur[idx] = cur[idx].copy(
                    uploadId = uploadId,
                    uploadToken = uploadToken,
                    uploadedBytes = uploadedBytes.coerceAtLeast(0L)
                )
                writeAllLocked(appCtx, cur)
            }
        }
    }

    fun removeAndDeleteStage(context: Context, fileId: String) {
        if (fileId.isBlank()) return
        val appCtx = context.applicationContext
        var removedPath: String? = null
        synchronized(ioLock) {
            val cur = readAllLocked(appCtx).toMutableList()
            val idx = cur.indexOfFirst { it.fileId == fileId }
            if (idx >= 0) {
                removedPath = cur.removeAt(idx).stagePath
                writeAllLocked(appCtx, cur)
            }
        }
        removedPath?.let { path ->
            runCatching {
                val f = File(path)
                if (f.exists()) f.delete()
            }
        }
        runCatching {
            val fallback = stageFileFor(appCtx, fileId)
            if (fallback.exists()) fallback.delete()
        }
    }

    fun removeByMessageIdAndCleanup(context: Context, messageId: String) {
        if (messageId.isBlank()) return
        val appCtx = context.applicationContext
        val removed = mutableListOf<String>()
        synchronized(ioLock) {
            val cur = readAllLocked(appCtx)
            val keep = mutableListOf<StagedUploadRecord>()
            cur.forEach { rec ->
                if (rec.messageId == messageId) removed += rec.stagePath else keep += rec
            }
            if (removed.isNotEmpty()) {
                writeAllLocked(appCtx, keep)
            }
        }
        removed.forEach { path ->
            runCatching {
                val f = File(path)
                if (f.exists()) f.delete()
            }
        }
    }

    private fun readAllLocked(context: Context): List<StagedUploadRecord> {
        val enc = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_ITEMS_ENC, null) ?: return emptyList()
        val raw = KeystoreVault(context).decryptAuxString(enc) ?: return emptyList()
        return parseJson(raw)
    }

    private fun writeAllLocked(context: Context, items: List<StagedUploadRecord>) {
        val raw = encodeJson(items)
        val enc = KeystoreVault(context).encryptAuxString(raw)
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_ITEMS_ENC, enc)
            .commit()
    }

    internal fun encodeJson(items: List<StagedUploadRecord>): String {
        val list = items.map { r ->
            buildMap<String, Any?> {
                put("fileId", r.fileId)
                put("messageId", r.messageId)
                put("stagePath", r.stagePath)
                put("mediaKeyB64", r.mediaKeyB64)
                put("plainTotalLen", r.plainTotalLen)
                put("sealedLen", r.sealedLen)
                put("uploadId", r.uploadId)
                put("uploadToken", r.uploadToken)
                put("uploadedBytes", r.uploadedBytes)
                put("expectedAcks", r.expectedAcks)
                put("category", r.categoryFolder)
                put("mimeType", r.mimeType)
                put("durationMs", r.durationMs)
                if (r.thumbB64.isNotBlank()) put("thumbB64", r.thumbB64)
                put("createdAtMs", r.createdAtMs)
            }
        }
        return TransferJson.stringify(mapOf("items" to list))
    }

    internal fun parseJson(raw: String): List<StagedUploadRecord> {
        return runCatching {
            val root = TransferJson.parseObject(raw)
            val arr = root["items"] as? List<*> ?: return@runCatching emptyList()
            arr.mapNotNull { entry ->
                val o = entry as? Map<*, *> ?: return@mapNotNull null
                val fileId = o["fileId"]?.toString().orEmpty()
                val stagePath = o["stagePath"]?.toString().orEmpty()
                val mediaKeyB64 = o["mediaKeyB64"]?.toString().orEmpty()
                if (fileId.isBlank() || stagePath.isBlank() || mediaKeyB64.isBlank()) {
                    null
                } else {
                    StagedUploadRecord(
                        fileId = fileId,
                        messageId = o["messageId"]?.toString().orEmpty(),
                        stagePath = stagePath,
                        mediaKeyB64 = mediaKeyB64,
                        plainTotalLen = (o["plainTotalLen"] as? Number)?.toLong() ?: 0L,
                        sealedLen = (o["sealedLen"] as? Number)?.toLong() ?: 0L,
                        uploadId = o["uploadId"]?.toString().orEmpty(),
                        uploadToken = o["uploadToken"]?.toString().orEmpty(),
                        uploadedBytes = (o["uploadedBytes"] as? Number)?.toLong() ?: 0L,
                        expectedAcks = (o["expectedAcks"] as? Number)?.toInt() ?: 1,
                        categoryFolder = o["category"]?.toString() ?: "files",
                        mimeType = o["mimeType"]?.toString() ?: "application/octet-stream",
                        durationMs = (o["durationMs"] as? Number)?.toLong() ?: 0L,
                        thumbB64 = o["thumbB64"]?.toString().orEmpty(),
                        createdAtMs = (o["createdAtMs"] as? Number)?.toLong() ?: 0L
                    )
                }
            }
        }.getOrDefault(emptyList())
    }
}
