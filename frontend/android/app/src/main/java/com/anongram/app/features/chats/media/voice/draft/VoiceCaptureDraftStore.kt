package com.anongram.app.features.chats.media.voice.draft

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.sqlite.db.SupportSQLiteDatabase
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.core.db.SecureWipeEngine
import com.anongram.app.features.chats.media.data.MediaVaultCategory
import com.anongram.app.features.chats.media.data.MediaVaultManager
import com.anongram.app.features.chats.media.voice.VoiceRecordResult
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class VoiceCaptureDraft internal constructor(
    val fileId: String,
    val chatId: String,
    val uri: Uri,
    val durationLabel: String,
    val durationMs: Long,
    val waveform: List<Int>,
    val transcript: String,
    val language: String?,
    internal val accountScope: String
)

/**
 * Local-only voice drafts. Audio stays in the encrypted vault; draft metadata
 * lives in the active account's SQLCipher secure_kv. Never uses the sync transport.
 * All methods are blocking; callers should run long audio operations on IO.
 * Saving does not consume the input file. Materialized files are private transient
 * copies; callers must shred/delete them as soon as merge or sending finishes.
 */
object VoiceCaptureDraftStore {
    private const val KEY_PREFIX = "voice_capture_draft:"
    private const val FILE_PREFIX = "voice_draft_"
    private val fileIdPattern = Regex("voice_draft_[0-9a-fA-F-]{36}")
    private var preparedCacheDirectory = false

    /** Crash recovery: temporary decrypted copies are never restored as drafts.
     * On the first use in a new process wipe any copies abandoned by the old process. */
    @Synchronized
    private fun materializationDirectory(context: Context): File {
        val directory = File(context.applicationContext.cacheDir, "voice_draft_review")
        if (!preparedCacheDirectory) {
            directory.listFiles()?.forEach { file ->
                if (file.isFile) SecureWipeEngine.shredFile(file)
            }
            preparedCacheDirectory = true
        }
        directory.mkdirs()
        return directory
    }

    private fun key(chatId: String) = KEY_PREFIX + chatId

    private fun readRaw(db: SupportSQLiteDatabase, chatId: String): String? =
        db.query("SELECT v FROM secure_kv WHERE k = ? LIMIT 1", arrayOf(key(chatId))).use {
            if (it.moveToFirst()) it.getString(0) else null
        }

    private fun decode(raw: String?, scope: String, chatId: String): VoiceCaptureDraft? {
        if (raw == null) return null
        return runCatching {
            val json = JSONObject(raw)
            if (json.getInt("version") != 1 || json.getString("chatId") != chatId) return null
            val id = json.getString("fileId")
            if (!fileIdPattern.matches(id)) return null
            val duration = json.getLong("durationMs")
            if (duration <= 0L) return null
            val wave = json.optJSONArray("waveform") ?: JSONArray()
            VoiceCaptureDraft(
                fileId = id,
                chatId = chatId,
                uri = Uri.parse(MediaVaultManager.buildVaultUri(id)),
                durationLabel = json.getString("durationLabel"),
                durationMs = duration,
                waveform = List(wave.length()) { wave.getInt(it) },
                transcript = json.optString("transcript", ""),
                language = json.optString("language", "").takeIf { it.isNotBlank() },
                accountScope = scope
            )
        }.getOrNull()
    }

    private fun encode(draft: VoiceCaptureDraft): String = JSONObject().apply {
        put("version", 1)
        put("fileId", draft.fileId)
        put("chatId", draft.chatId)
        put("durationMs", draft.durationMs)
        put("durationLabel", draft.durationLabel)
        put("waveform", JSONArray(draft.waveform))
        put("transcript", draft.transcript)
        put("language", draft.language ?: "")
    }.toString()

    private fun write(db: SupportSQLiteDatabase, draft: VoiceCaptureDraft): Boolean {
        val values = ContentValues().apply {
            put("k", key(draft.chatId))
            put("v", encode(draft))
            put("updated_at", System.currentTimeMillis())
        }
        val row = db.insert("secure_kv", SQLiteDatabase.CONFLICT_REPLACE, values)
        return row != -1L && readRaw(db, draft.chatId) == values.getAsString("v")
    }

    private fun ownedFileId(id: String): Boolean {
        if (!fileIdPattern.matches(id)) return false
        val meta = MediaVaultManager.getIndexedMetadata(id) ?: return false
        return meta.chatId == MediaVaultManager.VOICE_DRAFT_CHAT_ID &&
            meta.category == MediaVaultCategory.VOICE
    }

    private fun hasAudio(draft: VoiceCaptureDraft): Boolean {
        if (!ownedFileId(draft.fileId)) return false
        val meta = MediaVaultManager.getIndexedMetadata(draft.fileId) ?: return false
        val file = File(meta.encPath)
        return meta.sizeBytes > 0 && file.isFile && file.length() == meta.sizeBytes
    }

    private fun removeAudio(draft: VoiceCaptureDraft) {
        if (ownedFileId(draft.fileId)) MediaVaultManager.deleteMediaFile(draft.fileId)
    }

    fun save(
        context: Context,
        chatId: String,
        recording: VoiceRecordResult,
        transcript: String,
        language: String?,
        expectedAccountScope: String = AnonGramEncryptedDb.activeAccountScope
    ): VoiceCaptureDraft? = runCatching {
        if (chatId.isBlank() || recording.durationMs <= 0L ||
            !recording.file.isFile || recording.file.length() <= 0L) return null
        AnonGramEncryptedDb.withUnlockedScope { scope, db ->
            if (scope.scope != expectedAccountScope) return@withUnlockedScope null
            val old = decode(readRaw(db, chatId), scope.scope, chatId)
            val id = FILE_PREFIX + UUID.randomUUID()
            val entry = recording.file.inputStream().use { source ->
                MediaVaultManager.encryptAndStore(
                    context, MediaVaultManager.VOICE_DRAFT_CHAT_ID, MediaVaultCategory.VOICE,
                    source, "audio/mp4", recording.durationMs, id
                )
            } ?: return@withUnlockedScope null
            val draft = VoiceCaptureDraft(
                id, chatId, Uri.parse(MediaVaultManager.buildVaultUri(id)),
                recording.durationLabel, recording.durationMs, recording.waveform.toList(),
                transcript, language, scope.scope
            )
            var committed = false
            try {
                if (entry.sizeBytes != recording.file.length() || !hasAudio(draft)) return@withUnlockedScope null
                // Atomic metadata replacement; the old audio remains intact until commit.
                db.beginTransaction()
                try {
                    if (!write(db, draft)) return@withUnlockedScope null
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
                committed = true
                old?.let { runCatching { removeAudio(it) } }
                draft
            } finally {
                if (!committed) runCatching { removeAudio(draft) }
            }
        }
    }.getOrNull()

    fun load(
        context: Context,
        chatId: String,
        expectedAccountScope: String = AnonGramEncryptedDb.activeAccountScope
    ): VoiceCaptureDraft? = runCatching {
        materializationDirectory(context)
        AnonGramEncryptedDb.withUnlockedScope { scope, db ->
            if (scope.scope != expectedAccountScope) return@withUnlockedScope null
            decode(readRaw(db, chatId), scope.scope, chatId)?.takeIf(::hasAudio)
        }
    }.getOrNull()

    @Suppress("UNUSED_PARAMETER")
    fun updateTranscript(
        context: Context,
        chatId: String,
        text: String,
        language: String?,
        expectedAccountScope: String = AnonGramEncryptedDb.activeAccountScope,
        expectedFileId: String? = null
    ): Boolean =
        runCatching {
            AnonGramEncryptedDb.withUnlockedScope { scope, db ->
                if (scope.scope != expectedAccountScope) return@withUnlockedScope false
                val draft = decode(readRaw(db, chatId), scope.scope, chatId)
                    ?.takeIf(::hasAudio) ?: return@withUnlockedScope false
                if(expectedFileId!=null && draft.fileId!=expectedFileId) return@withUnlockedScope false
                write(db, draft.copy(transcript = text, language = language))
            } ?: false
        }.getOrDefault(false)

    fun materialize(context: Context, draft: VoiceCaptureDraft): VoiceRecordResult? = runCatching {
        AnonGramEncryptedDb.withUnlockedScope { scope, db ->
            if (scope.scope != draft.accountScope ||
                decode(readRaw(db, draft.chatId), scope.scope, draft.chatId)?.fileId != draft.fileId ||
                !hasAudio(draft)) return@withUnlockedScope null
            val directory = materializationDirectory(context)
            val file = File.createTempFile("review_", ".m4a", directory)
            var success = false
            try {
                val stream = MediaVaultManager.openDecryptedStream(draft.fileId) ?: return@withUnlockedScope null
                stream.use { source -> file.outputStream().use { source.copyTo(it) } }
                val meta = MediaVaultManager.getIndexedMetadata(draft.fileId) ?: return@withUnlockedScope null
                if (file.length() != meta.sizeBytes) return@withUnlockedScope null
                success = true
                VoiceRecordResult(file, draft.durationLabel, draft.durationMs, draft.waveform)
            } finally {
                if (!success) SecureWipeEngine.shredFile(file)
            }
        }
    }.getOrNull()

    @Suppress("UNUSED_PARAMETER")
    fun delete(
        context: Context,
        chatId: String,
        expectedAccountScope: String = AnonGramEncryptedDb.activeAccountScope
    ): Boolean = runCatching {
        AnonGramEncryptedDb.withUnlockedScope { scope, db ->
            if (scope.scope != expectedAccountScope) return@withUnlockedScope false
            val raw = readRaw(db, chatId) ?: return@withUnlockedScope true
            val draft = decode(raw, scope.scope, chatId)
            if (db.delete("secure_kv", "k = ?", arrayOf(key(chatId))) <= 0) return@withUnlockedScope false
            draft?.let { runCatching { removeAudio(it) } }
            true
        } ?: false
    }.getOrDefault(false)
}
