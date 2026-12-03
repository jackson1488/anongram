package com.anongram.app.features.chats.media.data

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.FileNotFoundException

/**
 * Приватный ContentProvider (`content://com.anongram.app.vault/<file_id>`),
 * обеспечивающий **seekable** потоковую расшифровку видео/медиа через [StorageManager.openProxyFileDescriptor]
 * (без записи открытых файлов на диск) с fallback на pipe для RAM-кэша.
 */
class EncryptedMediaProvider : ContentProvider() {

    private val ioScope = CoroutineScope(Dispatchers.IO)
    private var proxyThread: HandlerThread? = null
    private var proxyHandler: Handler? = null

    override fun onCreate(): Boolean = true

    @Synchronized
    private fun getOrStartProxyHandler(): Handler {
        proxyHandler?.let { return it }
        val thread = HandlerThread("AnonGramVaultProxy").apply { start() }
        proxyThread = thread
        return Handler(thread.looper).also { proxyHandler = it }
    }

    override fun getType(uri: Uri): String {
        val fileId = MediaVaultManager.extractFileId(uri.toString()) ?: return "application/octet-stream"
        return MediaVaultManager.getMimeType(fileId) ?: "application/octet-stream"
    }

    override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor {
        val fileId = MediaVaultManager.extractFileId(uri.toString())
            ?: throw FileNotFoundException("Invalid vault URI: $uri")
        val seekable = MediaVaultManager.openSeekableSource(fileId)
        val storageManager = context?.getSystemService(Context.STORAGE_SERVICE) as? StorageManager
        if (seekable != null && storageManager != null) {
            val pfd = runCatching { openSeekableProxy(storageManager, seekable) }.getOrNull()
            if (pfd != null) {
                return AssetFileDescriptor(pfd, 0, seekable.size)
            }
        }
        seekable?.close()
        return AssetFileDescriptor(openPipeFallback(fileId), 0, AssetFileDescriptor.UNKNOWN_LENGTH)
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val fileId = MediaVaultManager.extractFileId(uri.toString())
            ?: throw FileNotFoundException("Invalid vault URI: $uri")
        val seekable = MediaVaultManager.openSeekableSource(fileId)
        val storageManager = context?.getSystemService(Context.STORAGE_SERVICE) as? StorageManager
        if (seekable != null && storageManager != null) {
            val pfd = runCatching { openSeekableProxy(storageManager, seekable) }.getOrNull()
            if (pfd != null) return pfd
        }
        seekable?.close()
        return openPipeFallback(fileId)
    }

    private fun openSeekableProxy(
        storageManager: StorageManager,
        source: SeekableAesCtrSource
    ): ParcelFileDescriptor {
        return storageManager.openProxyFileDescriptor(
            ParcelFileDescriptor.MODE_READ_ONLY,
            object : ProxyFileDescriptorCallback() {
                override fun onGetSize(): Long = source.size

                override fun onRead(offset: Long, size: Int, data: ByteArray): Int =
                    source.readAt(offset, size, data)

                override fun onRelease() {
                    source.close()
                }
            },
            getOrStartProxyHandler()
        )
    }

    private fun openPipeFallback(fileId: String): ParcelFileDescriptor {
        val stream = MediaVaultManager.openDecryptedStream(fileId)
            ?: throw FileNotFoundException("Encrypted media not found or DB locked: $fileId")

        val pipe = ParcelFileDescriptor.createReliablePipe()
        val readSide = pipe[0]
        val writeSide = pipe[1]

        ioScope.launch {
            runCatching {
                stream.use { input ->
                    ParcelFileDescriptor.AutoCloseOutputStream(writeSide).use { output ->
                        input.copyTo(output, bufferSize = 64 * 1024)
                    }
                }
            }.onFailure {
                runCatching { writeSide.closeWithError(it.message ?: "Decrypt error") }
            }
        }
        return readSide
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
