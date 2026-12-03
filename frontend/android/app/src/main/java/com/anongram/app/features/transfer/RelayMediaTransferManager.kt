package com.anongram.app.features.transfer

import android.content.Context
import android.util.Base64
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateMapOf
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.core.db.schema.chats.ChatsDbDao
import com.anongram.app.core.db.schema.core.SecureKvDao
import com.anongram.app.features.auth.data.crypto.KeyGenerator
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import com.anongram.app.features.auth.data.remote.AuthRemoteApi
import com.anongram.app.features.chats.media.data.MediaVaultCategory
import com.anongram.app.features.chats.media.data.MediaVaultManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

data class EphemeralMediaDescriptor(
    val fileId: String,
    val blobId: String,
    val mediaKeyB64: String,
    val categoryFolder: String,
    val mimeType: String,
    val durationMs: Long,
    val sizeBytes: Long,
    val chatId: String = "",
    val myPublicId: String = ""
)

data class PendingMediaUiState(
    val descriptor: EphemeralMediaDescriptor,
    val isDownloading: Boolean = false
)

/**
 * Хранилище и Compose-реестр медиафайлов, ожидающих ручной или фоновой загрузки
 * с ретранслятора (с учётом настроек автозагрузки Wi-Fi / Мобильная сеть).
 */
object PendingMediaDownloadStore {
    private const val DB_KEY_PENDING = "transfer.pending_media_downloads_v1"
    private val uiStates = mutableStateMapOf<String, PendingMediaUiState>()
    private val map = ConcurrentHashMap<String, EphemeralMediaDescriptor>()
    @Volatile
    private var hydrated = false

    fun ensureHydrated() {
        if (hydrated || !AnonGramEncryptedDb.isUnlocked()) return
        hydrated = true
        val raw = SecureKvDao.get(DB_KEY_PENDING) ?: return
        runCatching {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val d = EphemeralMediaDescriptor(
                    fileId = o.optString("fileId"),
                    blobId = o.optString("blobId"),
                    mediaKeyB64 = o.optString("mediaKeyB64"),
                    categoryFolder = o.optString("category", "files"),
                    mimeType = o.optString("mimeType", "application/octet-stream"),
                    durationMs = o.optLong("durationMs", 0L),
                    sizeBytes = o.optLong("sizeBytes", 0L),
                    chatId = o.optString("chatId"),
                    myPublicId = o.optString("myPublicId")
                )
                if (d.fileId.isNotBlank() && d.blobId.isNotBlank()) {
                    map[d.fileId] = d
                    uiStates[d.fileId] = PendingMediaUiState(d, isDownloading = false)
                }
            }
        }
    }

    fun resetMemory() {
        hydrated = false
        map.clear()
        uiStates.clear()
    }

    fun enqueue(descriptor: EphemeralMediaDescriptor) {
        ensureHydrated()
        map[descriptor.fileId] = descriptor
        uiStates[descriptor.fileId] = PendingMediaUiState(descriptor, isDownloading = false)
        persist()
    }

    fun setDownloading(fileId: String, downloading: Boolean) {
        val desc = map[fileId] ?: return
        uiStates[fileId] = PendingMediaUiState(desc, isDownloading = downloading)
    }

    fun remove(fileId: String) {
        map.remove(fileId)
        uiStates.remove(fileId)
        persist()
    }

    fun get(fileId: String): EphemeralMediaDescriptor? {
        ensureHydrated()
        return map[fileId]
    }

    @Composable
    fun rememberState(fileId: String?): PendingMediaUiState? {
        if (fileId.isNullOrBlank()) return null
        ensureHydrated()
        return uiStates[fileId]
    }

    private fun persist() {
        if (!AnonGramEncryptedDb.isUnlocked()) return
        val arr = JSONArray()
        map.values.forEach { d ->
            arr.put(
                JSONObject().apply {
                    put("fileId", d.fileId)
                    put("blobId", d.blobId)
                    put("mediaKeyB64", d.mediaKeyB64)
                    put("category", d.categoryFolder)
                    put("mimeType", d.mimeType)
                    put("durationMs", d.durationMs)
                    put("sizeBytes", d.sizeBytes)
                    put("chatId", d.chatId)
                    put("myPublicId", d.myPublicId)
                }
            )
        }
        SecureKvDao.put(DB_KEY_PENDING, arr.toString())
    }
}

/**
 * Быстрый zero-knowledge E2EE-транспорт для фото, видео, голосовых и файлов:
 * отправитель шифрует байты свежим 256-битным ключом (`AES-256-GCM`) и грузит на `/api/v1/media/upload`,
 * а получатель скачивает, расшифровывает и подтверждает `/ack` для мгновенного удаления с сервера.
 */
object RelayMediaTransferManager {

    private const val GCM_TAG_BITS = 128
    private const val GCM_IV_BYTES = 12
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val secureRandom = SecureRandom()
    private val activeDownloads = ConcurrentHashMap<String, Boolean>()

    suspend fun uploadEncryptedBlob(
        context: Context,
        publicId: String,
        deviceIdHex: String,
        ed25519Seed: ByteArray,
        plainBytes: ByteArray,
        fileId: String,
        categoryFolder: String,
        mimeType: String,
        durationMs: Long,
        expectedAcks: Int
    ): EphemeralMediaDescriptor? {
        if (plainBytes.isEmpty() || ed25519Seed.size != 32) return null
        val keyBytes = ByteArray(32).also { secureRandom.nextBytes(it) }
        val iv = ByteArray(GCM_IV_BYTES).also { secureRandom.nextBytes(it) }
        val sealed = runCatching {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
            val ct = cipher.doFinal(plainBytes)
            iv + ct
        }.getOrNull() ?: return null

        val nonce = AuthRemoteApi.fetchChallenge(context, publicId, "media_upload").getOrNull() ?: return null
        val acks = expectedAcks.coerceIn(1, 32)
        val authMsg = KeyGenerator.buildAuthSigningMessage(
            action = "media_upload",
            publicId = publicId,
            nonce = nonce,
            extra = "${sealed.size}:$acks"
        )
        val sigHex = KeyGenerator.bytesToHex(KeyGenerator.signEd25519(ed25519Seed, authMsg))
        val blobId = AuthRemoteApi.uploadEncryptedMedia(
            context = context,
            publicId = publicId,
            deviceIdHex = deviceIdHex,
            nonce = nonce,
            signatureHex = sigHex,
            expectedAcks = acks,
            cipherBytes = sealed
        ).getOrNull() ?: return null

        return EphemeralMediaDescriptor(
            fileId = fileId,
            blobId = blobId,
            mediaKeyB64 = Base64.encodeToString(keyBytes, Base64.NO_WRAP),
            categoryFolder = categoryFolder,
            mimeType = mimeType,
            durationMs = durationMs,
            sizeBytes = plainBytes.size.toLong()
        )
    }

    suspend fun downloadAndStoreBlob(
        context: Context,
        descriptor: EphemeralMediaDescriptor
    ): Boolean {
        if (MediaVaultManager.getIndexedMetadata(descriptor.fileId) != null) {
            PendingMediaDownloadStore.remove(descriptor.fileId)
            return true
        }
        if (activeDownloads.putIfAbsent(descriptor.fileId, true) != null) return false
        PendingMediaDownloadStore.setDownloading(descriptor.fileId, true)
        return try {
            val sealed = AuthRemoteApi.downloadEncryptedMedia(context, descriptor.blobId).getOrNull()
                ?: return false
            if (sealed.size <= GCM_IV_BYTES + 16) return false
            val keyBytes = Base64.decode(descriptor.mediaKeyB64, Base64.NO_WRAP)
            val iv = sealed.copyOfRange(0, GCM_IV_BYTES)
            val ct = sealed.copyOfRange(GCM_IV_BYTES, sealed.size)
            val plain = runCatching {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
                cipher.doFinal(ct)
            }.getOrNull() ?: return false

            val cat = MediaVaultCategory.entries.firstOrNull { it.folderName == descriptor.categoryFolder }
                ?: MediaVaultCategory.FILES
            val storedUri = MediaVaultManager.encryptAndStore(
                context = context,
                chatId = descriptor.chatId.ifBlank { "0" },
                category = cat,
                source = ByteArrayInputStream(plain),
                mimeType = descriptor.mimeType,
                durationMs = descriptor.durationMs,
                fileId = descriptor.fileId
            )
            if (storedUri == null) return false
            PendingMediaDownloadStore.remove(descriptor.fileId)

            val myPid = descriptor.myPublicId.ifBlank {
                KeystoreVault(context).loadIdentity()?.publicId?.lowercase().orEmpty()
            }
            if (myPid.isNotBlank()) {
                AuthRemoteApi.ackEncryptedMedia(context, descriptor.blobId, myPid)
            }
            if (descriptor.chatId.isNotBlank()) {
                ChatsDbDao.notifyChatUpdated(descriptor.chatId)
            }
            true
        } finally {
            PendingMediaDownloadStore.setDownloading(descriptor.fileId, false)
            activeDownloads.remove(descriptor.fileId)
        }
    }

    fun downloadPendingByFileId(context: Context, fileId: String) {
        val desc = PendingMediaDownloadStore.get(fileId) ?: return
        val appCtx = context.applicationContext
        ioScope.launch {
            downloadAndStoreBlob(appCtx, desc)
        }
    }
}
