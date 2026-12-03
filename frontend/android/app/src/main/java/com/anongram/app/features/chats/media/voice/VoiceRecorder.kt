package com.anongram.app.features.chats.media.voice

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import kotlin.math.max

/**
 * Результат завершённой аудиозаписи голосового сообщения.
 */
data class VoiceRecordResult(
    val file: File,
    val durationLabel: String,
    val durationMs: Long,
    val waveform: List<Int>
)

/**
 * Менеджер реальной записи голосовых сообщений через MediaRecorder.
 * Поддерживает мгновенный старт на фоновом потоке (без фриза UI),
 * захват микрофона, вычисление живой волны (maxAmplitude),
 * потокобезопасную финализацию без гонок при коротких/быстрых нажатиях.
 */
class VoiceRecorder {

    private var recorder: MediaRecorder? = null
    private var currentFile: File? = null
    private var startTimeMs: Long = 0L
    private var amplitudeJob: Job? = null
    private val scope = CoroutineScope(Dispatchers.Default + Job())
    private val executor = Executors.newSingleThreadExecutor()
    private val lock = Any()

    @Volatile
    private var discardPending: Boolean = false
    @Volatile
    private var stopPending: Boolean = false
    private var startFuture: Future<*>? = null

    private val _liveWaveform = MutableStateFlow<List<Int>>(emptyList())
    val liveWaveform: StateFlow<List<Int>> = _liveWaveform.asStateFlow()

    private val _isRecording = MutableStateFlow(false)
    val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()

    fun start(context: Context): Boolean {
        if (_isRecording.value) return false

        val appContext = context.applicationContext
        val file = File(appContext.cacheDir, "voice_${System.currentTimeMillis()}.m4a")
        discardPending = false
        stopPending = false
        currentFile = file
        startTimeMs = System.currentTimeMillis()
        _isRecording.value = true
        _liveWaveform.value = emptyList()

        startFuture = executor.submit {
            synchronized(lock) {
                if (discardPending) {
                    file.delete()
                    return@synchronized
                }
                val mr = try {
                    createConfiguredRecorder(appContext, MediaRecorder.AudioSource.MIC, file)
                } catch (_: Exception) {
                    try {
                        createConfiguredRecorder(appContext, MediaRecorder.AudioSource.DEFAULT, file)
                    } catch (_: Exception) {
                        null
                    }
                }
                if (mr == null) {
                    file.delete()
                    recorder = null
                    return@synchronized
                }
                if (discardPending) {
                    runCatching { mr.stop() }
                    runCatching { mr.release() }
                    file.delete()
                } else {
                    recorder = mr
                }
            }
        }

        // Сбор реальной амплитуды микрофона (50 мс) для точной звуковой волны любой длительности
        amplitudeJob = scope.launch {
            val rawSamples = mutableListOf<Int>()
            while (isActive && _isRecording.value && !stopPending) {
                delay(50)
                val rawAmp = try {
                    recorder?.maxAmplitude ?: 0
                } catch (_: Exception) {
                    0
                }
                val linear = (rawAmp / 32767f).coerceIn(0f, 1f)
                val curved = kotlin.math.sqrt(linear.toDouble()).toFloat()
                val normalized = (curved * 14f).toInt().coerceIn(0, 14) + 2
                rawSamples.add(normalized)
                _liveWaveform.value = downsampleWaveform(rawSamples, 36)
            }
        }

        return true
    }

    private fun createConfiguredRecorder(
        appContext: Context,
        audioSource: Int,
        outFile: File
    ): MediaRecorder {
        val mr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(appContext)
        } else {
            @Suppress("DEPRECATION")
            MediaRecorder()
        }
        return try {
            mr.apply {
                setAudioSource(audioSource)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioChannels(1)
                setAudioEncodingBitRate(96_000)
                setAudioSamplingRate(44_100)
                setOutputFile(outFile.absolutePath)
                prepare()
                start()
            }
        } catch (t: Throwable) {
            runCatching { mr.reset() }
            runCatching { mr.release() }
            throw t
        }
    }

    private fun downsampleWaveform(samples: List<Int>, targetBars: Int = 36): List<Int> {
        if (samples.isEmpty()) return emptyList()
        if (samples.size <= targetBars) return samples.toList()
        val result = ArrayList<Int>(targetBars)
        val step = samples.size.toFloat() / targetBars.toFloat()
        for (i in 0 until targetBars) {
            val start = (i * step).toInt().coerceIn(0, samples.lastIndex)
            val end = (((i + 1) * step).toInt()).coerceIn(start + 1, samples.size)
            var peak = 2
            var sum = 0
            for (j in start until end) {
                val v = samples[j]
                if (v > peak) peak = v
                sum += v
            }
            val avg = sum / (end - start).coerceAtLeast(1)
            result.add(((peak * 2 + avg) / 3).coerceIn(2, 16))
        }
        return result
    }

    fun stop(): VoiceRecordResult? {
        if (!_isRecording.value) return null
        stopPending = true
        _isRecording.value = false
        amplitudeJob?.cancel()
        amplitudeJob = null

        // Ждём завершения prepare()+start() БЕЗ выставления discardPending,
        // чтобы не удалять только что записанный файл при отпускании кнопки.
        runCatching { startFuture?.get(1_500, TimeUnit.MILLISECONDS) }
        startFuture = null

        val file: File?
        val elapsedMs = max(0L, System.currentTimeMillis() - startTimeMs)
        synchronized(lock) {
            file = currentFile
            currentFile = null
            try {
                recorder?.stop()
            } catch (_: Exception) {
            } finally {
                runCatching { recorder?.reset() }
                runCatching { recorder?.release() }
                recorder = null
            }
        }

        if (file == null || !file.exists() || file.length() < 256L || elapsedMs < 250) {
            file?.delete()
            return null
        }

        val totalSec = elapsedMs / 1000
        val durationLabel = if (totalSec >= 3600) {
            "%d:%02d:%02d".format(totalSec / 3600, (totalSec % 3600) / 60, totalSec % 60)
        } else {
            "%d:%02d".format(totalSec / 60, totalSec % 60)
        }
        val currentWave = _liveWaveform.value
        val finalWaveform = if (currentWave.isNotEmpty()) {
            if (currentWave.size <= 36) currentWave else downsampleWaveform(currentWave, 36)
        } else {
            List(36) { 3 }
        }

        return VoiceRecordResult(
            file = file,
            durationLabel = durationLabel,
            durationMs = elapsedMs,
            waveform = finalWaveform
        )
    }

    fun cancel() {
        _isRecording.value = false
        discardPending = true
        stopPending = true
        amplitudeJob?.cancel()
        amplitudeJob = null

        val pending = startFuture
        startFuture = null
        executor.execute {
            runCatching { pending?.get(1_000, TimeUnit.MILLISECONDS) }
            synchronized(lock) {
                try {
                    recorder?.stop()
                } catch (_: Exception) {
                } finally {
                    runCatching { recorder?.reset() }
                    runCatching { recorder?.release() }
                    recorder = null
                }
                currentFile?.delete()
                currentFile = null
            }
        }
        _liveWaveform.value = emptyList()
    }
}
