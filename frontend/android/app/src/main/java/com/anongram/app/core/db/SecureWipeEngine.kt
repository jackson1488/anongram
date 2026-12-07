package com.anongram.app.core.db

import android.database.sqlite.SQLiteDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import java.io.File
import java.io.RandomAccessFile
import java.security.SecureRandom

/**
 * Anti-forensics engine for secure file shredding and SQLite/SQLCipher vacuuming.
 */
object SecureWipeEngine {

    private const val BUFFER_SIZE = 64 * 1024
    private val secureRandom = SecureRandom()

    /**
     * Overwrites [file] with cryptographically random bytes, then zero bytes (with fsync),
     * renames it to a short random temporary name, and deletes it.
     */
    fun shredFile(file: File?) {
        if (file == null || !file.exists() || !file.isFile) return
        runCatching {
            val length = file.length()
            if (length > 0L) {
                RandomAccessFile(file, "rws").use { raf ->
                    val buf = ByteArray(minOf(BUFFER_SIZE.toLong(), length).toInt())

                    // Pass 1: random bytes
                    raf.seek(0L)
                    var remaining = length
                    while (remaining > 0L) {
                        val chunk = minOf(buf.size.toLong(), remaining).toInt()
                        secureRandom.nextBytes(buf)
                        raf.write(buf, 0, chunk)
                        remaining -= chunk
                    }
                    raf.fd.sync()

                    // Pass 2: zero bytes
                    buf.fill(0)
                    raf.seek(0L)
                    remaining = length
                    while (remaining > 0L) {
                        val chunk = minOf(buf.size.toLong(), remaining).toInt()
                        raf.write(buf, 0, chunk)
                        remaining -= chunk
                    }
                    raf.fd.sync()
                }
            }

            val renamed = File(file.parentFile, randomShortName())
            if (file.renameTo(renamed)) {
                renamed.delete()
            } else {
                file.delete()
            }
        }.onFailure {
            runCatching { file.delete() }
        }
    }

    /**
     * Recursively shreds all files inside [dir] and deletes all subdirectories.
     */
    fun shredDirectory(dir: File?) {
        if (dir == null || !dir.exists()) return
        if (!dir.isDirectory) {
            shredFile(dir)
            return
        }
        runCatching {
            dir.listFiles()?.forEach { child ->
                if (child.isDirectory) {
                    shredDirectory(child)
                } else {
                    shredFile(child)
                }
            }
            val renamed = File(dir.parentFile, randomShortName())
            if (dir.renameTo(renamed)) {
                renamed.delete()
            } else {
                dir.delete()
            }
        }.onFailure {
            runCatching { dir.deleteRecursively() }
        }
    }

    /**
     * Truncates WAL and vacuums the SQLite database to reclaim freed pages.
     */
    fun secureVacuum(db: SQLiteDatabase) {
        runCatching {
            db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE);", null).use { it.moveToFirst() }
        }.onFailure {
            runCatching { db.execSQL("PRAGMA wal_checkpoint(TRUNCATE);") }
        }
        if (!db.inTransaction()) {
            runCatching { db.execSQL("VACUUM;") }
        }
    }

    /**
     * Truncates WAL and vacuums the SupportSQLiteDatabase (SQLCipher) to reclaim freed pages.
     */
    fun secureVacuum(db: SupportSQLiteDatabase) {
        runCatching {
            db.query("PRAGMA wal_checkpoint(TRUNCATE);").use { it.moveToFirst() }
        }.onFailure {
            runCatching { db.execSQL("PRAGMA wal_checkpoint(TRUNCATE);") }
        }
        if (!db.inTransaction()) {
            runCatching { db.execSQL("VACUUM;") }
        }
    }

    private fun randomShortName(): String {
        val bytes = ByteArray(6)
        secureRandom.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }
}
