package com.anongram.app.features.push.messages

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.graphics.Bitmap
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.LruCache
import com.anongram.app.core.db.AnonGramEncryptedDb
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import java.util.UUID

/** SystemUI receives an expiring-in-memory thumbnail, with no route to the original file. */
class NotificationThumbnailProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun getType(uri: Uri): String = MIME

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException()
        val token = uri.pathSegments.singleOrNull() ?: throw FileNotFoundException()
        val item = entries.get(token) ?: throw FileNotFoundException()
        if (item.scope != AnonGramEncryptedDb.scopeStateFlow.value || !item.scope.unlocked) throw FileNotFoundException()
        return openPipeHelper(uri, MIME, null, item) { out, _, _, _, thumbnail ->
            ParcelFileDescriptor.AutoCloseOutputStream(out).use { stream ->
                if (thumbnail != null && thumbnail.scope == AnonGramEncryptedDb.scopeStateFlow.value) {
                    stream.write(thumbnail.bytes)
                }
            }
        }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    companion object {
        internal const val MIME = "image/jpeg"
        private data class Thumbnail(val scope: AnonGramEncryptedDb.DbScopeEvent, val bytes: ByteArray)
        private val entries = object : LruCache<String, Thumbnail>(4 * 1024 * 1024) {
            override fun sizeOf(key: String, value: Thumbnail): Int = value.bytes.size
        }

        internal fun add(context: Context, bitmap: Bitmap): Uri? {
            val scope = AnonGramEncryptedDb.scopeStateFlow.value
            if (!scope.unlocked) return null
            val bytes = ByteArrayOutputStream().use { out ->
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 78, out)) return null
                out.toByteArray()
            }
            val token = UUID.randomUUID().toString()
            entries.put(token, Thumbnail(scope, bytes))
            return Uri.Builder().scheme("content").authority("${context.packageName}.notification-media")
                .appendPath(token).build()
        }

        internal fun clear() = entries.evictAll()
    }
}
