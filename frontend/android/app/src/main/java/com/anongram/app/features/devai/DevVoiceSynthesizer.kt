package com.anongram.app.features.devai

import android.content.Context
import android.media.MediaMetadataRetriever
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random

data class SynthesizedVoiceResult(
    val file: File,
    val durationLabel: String,
    val waveform: List<Int>
)

/**
 * Синтезатор голоса для Dev-ботов (Алиса / Боб):
 * 1. Использует системный `Android TextToSpeech.synthesizeToFile(...)` с разным тембром/скоростью и подбором голоса.
 * 2. Вычисляет реальную амплитудную форму волны (waveform) и точную длительность из WAV/аудио.
 * 3. Если TTS-движок недоступен (например, на урезанном эмуляторе), генерирует плавную формантную речь-заглушку (не писк!).
 */
object DevVoiceSynthesizer {

    suspend fun synthesizeVoice(
        context: Context,
        spokenText: String,
        speakerTag: String = "alice"
    ): SynthesizedVoiceResult = withContext(Dispatchers.IO) {
        val cleanText = spokenText.trim().take(240).ifBlank {
            if (speakerTag == "bob") "Привет! Это Боб из тестового чата AnonGram."
            else "Привет! Это Алиса, проверяем голосовые и перенос."
        }
        val mediaDir = File(context.cacheDir, "dev_ai_media").apply { mkdirs() }
        val outFile = File(mediaDir, "voice_${speakerTag}_${System.currentTimeMillis()}.wav")

        val ttsOk = trySystemTts(context.applicationContext, cleanText, speakerTag, outFile)
        if (!ttsOk || !outFile.exists() || outFile.length() < 1024L) {
            generateFormantSpeechFallback(outFile, durationSecs = 3, isFemale = speakerTag != "bob")
        }

        val durationMs = probeDurationMs(outFile).coerceAtLeast(1500L)
        val totalSecs = (durationMs / 1000L).toInt().coerceAtLeast(1)
        val durationLabel = String.format(Locale.US, "%d:%02d", totalSecs / 60, totalSecs % 60)
        val waveform = extractWaveformBars(outFile, barCount = 28)
        SynthesizedVoiceResult(
            file = outFile,
            durationLabel = durationLabel,
            waveform = waveform
        )
    }

    private suspend fun trySystemTts(
        appContext: Context,
        text: String,
        speakerTag: String,
        outFile: File
    ): Boolean {
        return withTimeoutOrNull(7_500L) {
            val initDeferred = CompletableDeferred<Int>()
            var tts: TextToSpeech? = null
            try {
                tts = TextToSpeech(appContext) { status ->
                    if (!initDeferred.isCompleted) initDeferred.complete(status)
                }
                val status = initDeferred.await()
                if (status != TextToSpeech.SUCCESS) return@withTimeoutOrNull false

                val hasCyrillic = text.any { it in '\u0400'..'\u04FF' }
                val targetLocale = if (hasCyrillic) Locale("ru", "RU") else Locale.US
                val langSupport = tts.isLanguageAvailable(targetLocale)
                if (langSupport >= TextToSpeech.LANG_AVAILABLE) {
                    tts.language = targetLocale
                }

                // Подбор тембра и голоса для Алисы и Боба
                val isBob = speakerTag == "bob"
                val voices = runCatching { tts.voices?.toList().orEmpty() }.getOrDefault(emptyList())
                val matchingVoice = voices
                    .filter { v ->
                        !v.isNetworkConnectionRequired &&
                            v.locale.language.equals(targetLocale.language, ignoreCase = true)
                    }
                    .firstOrNull { v ->
                        val n = v.name.lowercase()
                        if (isBob) n.contains("male") || n.contains("ru-ru-x-ruf") || n.contains("dmitr") || n.contains("b")
                        else n.contains("female") || n.contains("ru-ru-x-rue") || n.contains("milena") || n.contains("a")
                    }
                if (matchingVoice != null) {
                    runCatching { tts.voice = matchingVoice }
                }

                tts.setPitch(if (isBob) 0.82f else 1.16f)
                tts.setSpeechRate(if (isBob) 0.96f else 1.05f)

                val synthDeferred = CompletableDeferred<Boolean>()
                val utteranceId = "dev_tts_${System.currentTimeMillis()}"
                tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) {}
                    override fun onDone(id: String?) {
                        if (id == utteranceId && !synthDeferred.isCompleted) {
                            synthDeferred.complete(true)
                        }
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(id: String?) {
                        if (id == utteranceId && !synthDeferred.isCompleted) {
                            synthDeferred.complete(false)
                        }
                    }

                    override fun onError(id: String?, errorCode: Int) {
                        if (id == utteranceId && !synthDeferred.isCompleted) {
                            synthDeferred.complete(false)
                        }
                    }
                })
                val queued = tts.synthesizeToFile(text, Bundle(), outFile, utteranceId)
                if (queued != TextToSpeech.SUCCESS) return@withTimeoutOrNull false
                synthDeferred.await() && outFile.exists() && outFile.length() > 1024L
            } catch (_: Throwable) {
                false
            } finally {
                runCatching {
                    tts?.stop()
                    tts?.shutdown()
                }
            }
        } ?: false
    }

    private fun probeDurationMs(file: File): Long {
        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(file.absolutePath)
            mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 3_000L
        } catch (_: Throwable) {
            if (file.length() > 44L) ((file.length() - 44L) * 1000L) / 32_000L else 3_000L
        } finally {
            runCatching { mmr.release() }
        }
    }

    private fun extractWaveformBars(wavFile: File, barCount: Int): List<Int> {
        val bytes = runCatching { wavFile.readBytes() }.getOrNull()
        if (bytes == null || bytes.size <= 44) {
            return List(barCount) { Random.nextInt(4, 15) }
        }
        val dataStart = 44
        val totalSamples = (bytes.size - dataStart) / 2
        if (totalSamples < barCount) {
            return List(barCount) { Random.nextInt(4, 15) }
        }
        val step = (totalSamples / barCount).coerceAtLeast(1)
        val bb = ByteBuffer.wrap(bytes, dataStart, totalSamples * 2).order(ByteOrder.LITTLE_ENDIAN)
        return List(barCount) { bIdx ->
            var peak = 0
            val start = bIdx * step
            val end = ((bIdx + 1) * step).coerceAtMost(totalSamples)
            for (s in start until end step maxOf(1, step / 16)) {
                val sample = abs(bb.getShort(dataStart + s * 2).toInt())
                if (sample > peak) peak = sample
            }
            ((peak / 32767f) * 14f).toInt().coerceIn(2, 16)
        }
    }

    /** Мягкий формантный синтез слогов, если системный TTS отключён. */
    private fun generateFormantSpeechFallback(outFile: File, durationSecs: Int, isFemale: Boolean) {
        val sampleRate = 16_000
        val numSamples = sampleRate * durationSecs
        val pcmBytes = ByteArray(numSamples * 2)
        val bb = ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN)
        val f0 = if (isFemale) 215.0 else 124.0
        for (i in 0 until numSamples) {
            val t = i.toDouble() / sampleRate
            // Имитация речевых слогов через 3.8 Гц модуляцию огибающей
            val syllableEnv = (0.35 + 0.65 * abs(sin(PI * 3.8 * t)))
            val phraseEnv = when {
                i < 600 -> i / 600.0
                i > numSamples - 900 -> (numSamples - i) / 900.0
                else -> 1.0
            }
            val vibrato = 1.0 + 0.025 * sin(2.0 * PI * 4.5 * t)
            val voiceWave =
                sin(2.0 * PI * f0 * vibrato * t) * 0.50 +
                    sin(2.0 * PI * f0 * 2.0 * t) * 0.25 +
                    sin(2.0 * PI * f0 * 3.0 * t) * 0.12
            val sample = (voiceWave * syllableEnv * phraseEnv * 11_000.0)
                .toInt().coerceIn(-32768, 32767).toShort()
            bb.putShort(sample)
        }
        val totalDataLen = pcmBytes.size + 36
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray())
            putInt(totalDataLen)
            put("WAVE".toByteArray())
            put("fmt ".toByteArray())
            putInt(16)
            putShort(1.toShort())
            putShort(1.toShort())
            putInt(sampleRate)
            putInt(sampleRate * 2)
            putShort(2.toShort())
            putShort(16.toShort())
            put("data".toByteArray())
            putInt(pcmBytes.size)
        }.array()
        FileOutputStream(outFile).use { fos ->
            fos.write(header)
            fos.write(pcmBytes)
        }
    }
}
