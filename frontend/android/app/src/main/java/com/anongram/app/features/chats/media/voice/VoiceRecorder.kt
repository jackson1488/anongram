package com.anongram.app.features.chats.media.voice

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.os.Process
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.sqrt

data class VoiceRecordResult(
    val file: File,
    val durationLabel: String,
    val durationMs: Long,
    val waveform: List<Int>
)

/**
 * One microphone stream feeds the AAC encoder, waveform, and optional offline
 * speech recognizer. The callback runs on the capture thread and must enqueue
 * samples without waiting for inference. No unencrypted PCM file is created.
 */
class VoiceRecorder {
    private class Session(val file: File, val onPcm16k: ((FloatArray) -> Unit)?) {
        @Volatile var stopping = false
        @Volatile var discarded = false
        var future: Future<VoiceRecordResult?>? = null
    }

    private val lock = Any()
    private val executor = Executors.newSingleThreadExecutor()
    private var active: Session? = null

    private val _liveWaveform = MutableStateFlow<List<Int>>(emptyList())
    val liveWaveform: StateFlow<List<Int>> = _liveWaveform.asStateFlow()

    private val _audioLevel = MutableStateFlow(0f)
    val audioLevel: StateFlow<Float> = _audioLevel.asStateFlow()

    private val _isRecording = MutableStateFlow(false)
    val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()

    fun start(context: Context, onPcm16k: ((FloatArray) -> Unit)? = null): Boolean = synchronized(lock) {
        if (active != null) return false
        val session = Session(
            File(context.applicationContext.cacheDir, "voice_${UUID.randomUUID()}.m4a"),
            onPcm16k
        )
        active = session
        _isRecording.value = true
        _liveWaveform.value = emptyList()
        _audioLevel.value = 0f
        session.future = executor.submit<VoiceRecordResult?> { capture(session) }
        true
    }

    fun stop(): VoiceRecordResult? {
        val session = synchronized(lock) {
            val value = active ?: return null
            value.stopping = true
            _isRecording.value = false
            _audioLevel.value = 0f
            value
        }
        val result = try {
            session.future?.get(3, TimeUnit.SECONDS)
        } catch (_: Exception) {
            session.discarded = true
            session.file.delete()
            null
        }
        return synchronized(lock) {
            if (active === session) active = null
            if (session.discarded) {
                result?.file?.delete()
                null
            } else result
        }
    }

    fun cancel() = synchronized(lock) {
        val session = active
        if (session != null) {
            session.discarded = true
            session.stopping = true
            active = null
            // Capture owns and releases all platform resources. The file may
            // be open until it observes the stop flag; it also deletes on exit.
            session.file.delete()
        }
        _isRecording.value = false
        _liveWaveform.value = emptyList()
        _audioLevel.value = 0f
    }

    @SuppressLint("MissingPermission")
    private fun createAudioRecord(): AudioRecord {
        val min = AudioRecord.getMinBufferSize(
            RECORD_SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        check(min > 0) { "AudioRecord sample rate unsupported" }
        val bufferBytes = maxOf(min, PCM_CHUNK_SAMPLES * 2 * 4)
        for (source in listOf(MediaRecorder.AudioSource.MIC, MediaRecorder.AudioSource.DEFAULT)) {
            val audio = runCatching {
                AudioRecord(source, RECORD_SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, bufferBytes)
            }.getOrNull() ?: continue
            if (audio.state == AudioRecord.STATE_INITIALIZED) {
                val started = runCatching {
                    audio.startRecording()
                    audio.recordingState == AudioRecord.RECORDSTATE_RECORDING
                }.getOrDefault(false)
                if (started) return audio
            }
            runCatching { audio.release() }
        }
        error("Unable to start microphone")
    }

    private fun capture(session: Session): VoiceRecordResult? {
        var audio: AudioRecord? = null
        var codec: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        var successful = false
        var totalSamples = 0L
        val rawWave = ArrayList<Int>()
        val resampler = Pcm48kTo16k()
        val pcm = ShortArray(PCM_CHUNK_SAMPLES)
        var track = -1
        var outputEos = false
        var lastOutputPts = -1L
        val info = MediaCodec.BufferInfo()
        try {
            if (session.discarded || session.stopping) return null
            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) }

            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, RECORD_SAMPLE_RATE, 1).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 96_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, PCM_CHUNK_SAMPLES * 2)
            }
            val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            codec = encoder
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()
            val output = MediaMuxer(session.file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = output

            fun drain(waitUs: Long = 0) {
                var timeout = waitUs
                while (!outputEos) {
                    when (val index = encoder.dequeueOutputBuffer(info, timeout)) {
                        MediaCodec.INFO_TRY_AGAIN_LATER -> return
                        MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            check(!muxerStarted)
                            track = output.addTrack(encoder.outputFormat)
                            output.start()
                            muxerStarted = true
                        }
                        else -> if (index >= 0) {
                            val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                            val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                            try {
                                if (info.size > 0 && !config) {
                                    check(muxerStarted)
                                    val buffer = checkNotNull(encoder.getOutputBuffer(index))
                                    buffer.position(info.offset)
                                    buffer.limit(info.offset + info.size)
                                    info.presentationTimeUs = maxOf(0L, lastOutputPts + 1L, info.presentationTimeUs)
                                    lastOutputPts = info.presentationTimeUs
                                    output.writeSampleData(track, buffer, info)
                                }
                            } finally {
                                encoder.releaseOutputBuffer(index, false)
                            }
                            outputEos = eos
                        }
                    }
                    timeout = 0
                }
            }

            fun feed(samples: ShortArray, count: Int) {
                var offset = 0
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1)
                while (offset < count && !session.discarded) {
                    check(System.nanoTime() < deadline) { "AAC encoder input timed out" }
                    drain()
                    val index = encoder.dequeueInputBuffer(10_000)
                    if (index < 0) continue
                    val buffer = checkNotNull(encoder.getInputBuffer(index))
                    buffer.clear()
                    buffer.order(ByteOrder.LITTLE_ENDIAN)
                    val portion = minOf(count - offset, buffer.remaining() / 2)
                    check(portion > 0)
                    for (i in offset until offset + portion) buffer.putShort(samples[i])
                    encoder.queueInputBuffer(index, 0, portion * 2,
                        totalSamples * 1_000_000L / RECORD_SAMPLE_RATE, 0)
                    offset += portion
                    totalSamples += portion
                    drain()
                }
            }

            val microphone = createAudioRecord()
            audio = microphone
            var lastMeterMs=0L
            var meterPeak=0
            while (!session.stopping) {
                val count = microphone.read(pcm, 0, pcm.size, AudioRecord.READ_BLOCKING)
                if (count < 0) error("AudioRecord read failed: $count")
                if (count == 0) continue
                if (session.discarded) break
                feed(pcm, count)
                // Emit only samples actually admitted into the voice draft.
                if (!session.discarded) session.onPcm16k?.let { callback ->
                    val frame = resampler.convert(pcm, count)
                    if (frame.isNotEmpty()) runCatching { callback(frame) }
                }
                val peak = (0 until count).maxOf { abs(pcm[it].toInt()) }
                rawWave.add(((sqrt((peak / 32768f).coerceIn(0f, 1f)) * 14f).toInt() + 2).coerceIn(2, 16))
                // Final waveform is reduced only once after recording.
                // The live meter publishes a bounded rolling sample at 12.5 Hz.
                meterPeak=maxOf(meterPeak,peak)
                val now=android.os.SystemClock.elapsedRealtime()
                if(now-lastMeterMs>=80L) {
                    synchronized(lock) {
                        if(active===session && !session.discarded) {
                            _liveWaveform.value=rawWave.takeLast(36)
                            val level=((sqrt(meterPeak/32768f)-0.06f)*2.0f).coerceIn(0f,1f)
                            _audioLevel.value=(level*32f).toInt()/32f
                        }
                    }
                    lastMeterMs=now
                    meterPeak=0
                }
            }

            runCatching { microphone.stop() }
            if (session.discarded || totalSamples * 1000L / RECORD_SAMPLE_RATE < 250L) return null

            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
            var queuedEos = false
            while (!queuedEos && !session.discarded && System.nanoTime() < deadline) {
                drain()
                val index = encoder.dequeueInputBuffer(10_000)
                if (index >= 0) {
                    encoder.queueInputBuffer(index, 0, 0, totalSamples * 1_000_000L / RECORD_SAMPLE_RATE,
                        MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    queuedEos = true
                }
            }
            while (queuedEos && !outputEos && !session.discarded && System.nanoTime() < deadline) {
                drain(10_000)
            }
            check(queuedEos && outputEos && muxerStarted && lastOutputPts >= 0L)
            output.stop()
            muxerStarted = false
            val durationMs = totalSamples * 1000L / RECORD_SAMPLE_RATE
            if (session.discarded || session.file.length() < 256L) return null
            successful = true
            return VoiceRecordResult(session.file, voiceDurationLabel(durationMs), durationMs,
                reduceVoiceWaveform(rawWave).ifEmpty { List(36) { 3 } })
        } catch (_: Exception) {
            return null
        } finally {
            runCatching { audio?.stop() }
            runCatching { audio?.release() }
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            if (muxerStarted) runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
            if (!successful || session.discarded) session.file.delete()
            synchronized(lock) {
                if (active === session && !session.stopping) {
                    active = null
                    _isRecording.value = false
                }
            }
        }
    }

    companion object {
        private const val RECORD_SAMPLE_RATE = 48_000
        private const val PCM_CHUNK_SAMPLES = RECORD_SAMPLE_RATE / 20
    }
}

/** Box-filter decimation with partial-group carry across arbitrary read boundaries. */
internal class Pcm48kTo16k {
    private var sum = 0
    private var pending = 0

    fun convert(input: ShortArray, count: Int = input.size): FloatArray {
        require(count in 0..input.size)
        val output = FloatArray((pending + count) / 3)
        var position = 0
        for (i in 0 until count) {
            sum += input[i].toInt()
            pending++
            if (pending == 3) {
                output[position++] = sum / (3f * 32768f)
                sum = 0
                pending = 0
            }
        }
        return output
    }
}

internal fun voiceDurationLabel(durationMs: Long): String {
    val seconds = durationMs.coerceAtLeast(0L) / 1000
    return if (seconds >= 3600) {
        "%d:%02d:%02d".format(seconds / 3600, (seconds % 3600) / 60, seconds % 60)
    } else {
        "%d:%02d".format(seconds / 60, seconds % 60)
    }
}

internal fun reduceVoiceWaveform(samples: List<Int>, targetBars: Int = 36): List<Int> {
    if (samples.isEmpty() || targetBars <= 0) return emptyList()
    if (samples.size <= targetBars) return samples.map { it.coerceIn(2, 16) }
    return List(targetBars) { i ->
        val start = (i.toLong() * samples.size / targetBars).toInt()
        val end = ((i + 1L) * samples.size / targetBars).toInt().coerceAtLeast(start + 1)
        var peak = 2
        var sum = 0L
        for (j in start until end) {
            val sample = samples[j].coerceIn(2, 16)
            peak = maxOf(peak, sample)
            sum += sample
        }
        ((peak * 2 + sum / (end - start)) / 3).toInt().coerceIn(2, 16)
    }
}
