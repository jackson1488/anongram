package com.anongram.app.features.chats.media.voice.stt.tinyasr

import java.io.File

/**
 * JNI to the independently downloaded, SHA-256-verified TinyASR V10 module.
 * Never falls back to System.loadLibrary: the native engine is not in the APK.
 *
 * Calls serialize access to the non-thread-safe upstream sessions and files.
 * Call on a worker dispatcher, keep handles private, and free each exactly once.
 * PCM is 16 kHz mono float; returned strings are UTF-8 JSON, except language codes.
 */
object TinyAsrNative {
    const val API_VERSION = 10

    private var loadedPath: String? = null

    @Synchronized
    fun ensureLoaded(libPath: String) {
        val path = File(libPath).canonicalPath
        val previous = loadedPath
        if (previous == null) {
            System.load(path)
            loadedPath = path
        } else {
            check(previous == path) { "TinyASR engine path changed; restart the process" }
        }
        check(nativeVersion() == API_VERSION) { "Unsupported TinyASR native API" }
    }

    @Synchronized private external fun nativeVersion(): Int
    @Synchronized external fun loadModel(modelPath: String, vadPath: String, paraPath: String?): Long
    @Synchronized external fun freeModel(handle: Long)
    @Synchronized external fun startSession(model: Long, language: String): Long
    @Synchronized external fun push(session: Long, pcm: FloatArray): String?
    @Synchronized external fun finish(session: Long): String?
    @Synchronized external fun freeSession(session: Long)
    @Synchronized external fun startFile(model: Long, language: String): Long
    @Synchronized external fun pushFile(file: Long, pcm: FloatArray)
    @Synchronized external fun finishFile(file: Long)
    @Synchronized external fun nextFile(file: Long): String?
    @Synchronized external fun freeFile(file: Long)
    @Synchronized external fun loadLid(path: String, vadPath: String): Long
    @Synchronized external fun identifyLid(handle: Long, pcm: FloatArray, candidates: String): String?
    @Synchronized external fun freeLid(handle: Long)
}
