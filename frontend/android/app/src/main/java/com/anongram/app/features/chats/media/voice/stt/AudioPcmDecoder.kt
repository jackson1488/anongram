package com.anongram.app.features.chats.media.voice.stt

import android.content.Context
import android.media.MediaCodec
import android.media.AudioFormat
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.media.MediaDataSource
import com.anongram.app.features.chats.media.data.MediaVaultManager
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteOrder
import kotlin.math.roundToInt
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

/**
 * Декодер аудиофайлов ГС (`.m4a`, `.aac`, `.ogg`, `.wav`, `content://`) в 16 кГц mono 16-bit PCM
 * через встроенные Android `MediaExtractor` + `MediaCodec` (без тяжёлого FFmpeg в APK).
 */
object AudioPcmDecoder {
    private const val TARGET_SAMPLE_RATE = 16_000

    fun decodeTo16kMonoPcm(context: Context, uriString: String): ShortArray {
        val extractor = MediaExtractor()
        var vaultSource: MediaDataSource? = null
        try {
            val uri = Uri.parse(uriString)
            if (MediaVaultManager.extractFileId(uriString) != null || uri.scheme == "vault") {
                val vaultUri = if (uri.scheme == "vault") uri.host else uriString
                val source = MediaVaultManager.openMediaDataSource(vaultUri)
                vaultSource = source
                if (source != null) extractor.setDataSource(source)
                else {
                    val contentUri = if (uri.scheme == "vault")
                        Uri.parse(MediaVaultManager.buildVaultUri(requireNotNull(uri.host))) else uri
                    extractor.setDataSource(context, contentUri, null)
                }
            } else if (uri.scheme == "content" || uri.scheme == "file") {
                extractor.setDataSource(context, uri, null)
            } else {
                val file = File(uriString)
                extractor.setDataSource(file.absolutePath)
            }

            var audioTrackIndex = -1
            var inputFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    inputFormat = fmt
                    break
                }
            }
            if (audioTrackIndex < 0 || inputFormat == null) {
                throw IllegalStateException("No audio track found")
            }

            extractor.selectTrack(audioTrackIndex)
            val mime = inputFormat.getString(MediaFormat.KEY_MIME)!!
            var sampleRate = inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channelCount = inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)

            val codec = MediaCodec.createDecoderByType(mime)
            val pcmOut = ByteArrayOutputStream()
            try {
                codec.configure(inputFormat, null, null, 0)
                codec.start()

                val bufferInfo = MediaCodec.BufferInfo()
                var sawInputEos = false
                var sawOutputEos = false

                while (!sawOutputEos) {
                    if (!sawInputEos) {
                        val inIdx = codec.dequeueInputBuffer(10_000)
                        if (inIdx >= 0) {
                            val inBuf = codec.getInputBuffer(inIdx)!!
                            val sampleSize = extractor.readSampleData(inBuf, 0)
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                sawInputEos = true
                            } else {
                                codec.queueInputBuffer(inIdx, 0, sampleSize, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }

                    val outIdx = codec.dequeueOutputBuffer(bufferInfo, 10_000)
                    when {
                        outIdx >= 0 -> {
                            val outBuf = codec.getOutputBuffer(outIdx)
                            if (outBuf != null && bufferInfo.size > 0) {
                                outBuf.position(bufferInfo.offset)
                                outBuf.limit(bufferInfo.offset + bufferInfo.size)
                                val chunk = ByteArray(bufferInfo.size)
                                outBuf.get(chunk)
                                pcmOut.write(chunk)
                            }
                            codec.releaseOutputBuffer(outIdx, false)
                            if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                sawOutputEos = true
                            }
                        }
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val newFmt = codec.outputFormat
                            if (newFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                                sampleRate = newFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            }
                            if (newFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                                channelCount = newFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            }
                        }
                    }
                }
            } finally {
                runCatching { codec.stop() }
                runCatching { codec.release() }
            }

            val rawBytes = pcmOut.toByteArray()
            val shortCount = rawBytes.size / 2
            val rawShorts = ShortArray(shortCount)
            java.nio.ByteBuffer.wrap(rawBytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(rawShorts)

            val mono = downmixToMono(rawShorts, channelCount.coerceAtLeast(1))
            return resampleLinear(mono, sampleRate, TARGET_SAMPLE_RATE)
        } finally {
            runCatching { extractor.release() }
            runCatching { vaultSource?.close() }
        }
    }

    /**
     * Bounded decoder for TinyASR's recorded-file pass. No temporary cleartext files
     * or whole-file PCM arrays; MediaCodec buffers are released before calling the sink.
     */
    suspend fun streamTo16kMonoPcm(context: Context, uriString: String, sink: suspend (FloatArray) -> Unit) {
        val extractor = MediaExtractor()
        var vaultSource: MediaDataSource? = null
        var codec: MediaCodec? = null
        try {
            val uri = Uri.parse(uriString)
            if (MediaVaultManager.extractFileId(uriString) != null || uri.scheme == "vault") {
                val vaultUri = if (uri.scheme == "vault") uri.host else uriString
                val source = MediaVaultManager.openMediaDataSource(vaultUri)
                vaultSource = source
                if (source != null) extractor.setDataSource(source)
                else {
                    val contentUri = if (uri.scheme == "vault")
                        Uri.parse(MediaVaultManager.buildVaultUri(requireNotNull(uri.host))) else uri
                    extractor.setDataSource(context, contentUri, null)
                }
            } else if (uri.scheme == "content" || uri.scheme == "file") {
                extractor.setDataSource(context, uri, null)
            } else {
                extractor.setDataSource(File(uriString).absolutePath)
            }
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw IllegalStateException("No audio track found")
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val decoder = MediaCodec.createDecoderByType(requireNotNull(format.getString(MediaFormat.KEY_MIME)))
            codec = decoder
            decoder.configure(format, null, null, 0)
            decoder.start()
            var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var encoding = AudioFormat.ENCODING_PCM_16BIT
            var resampler = StreamingMonoResampler(rate)
            val info = MediaCodec.BufferInfo()
            var inputEos = false
            var outputEos = false
            while (!outputEos) {
                coroutineContext.ensureActive()
                if (!inputEos) {
                    val input = decoder.dequeueInputBuffer(10_000)
                    if (input >= 0) {
                        val buffer = requireNotNull(decoder.getInputBuffer(input))
                        val size = extractor.readSampleData(buffer, 0)
                        if (size < 0) {
                            decoder.queueInputBuffer(input, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputEos = true
                        } else {
                            decoder.queueInputBuffer(input, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val output = decoder.dequeueOutputBuffer(info, 10_000)
                if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val changed = decoder.outputFormat
                    val newRate = changed.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    if (newRate != rate) {
                        rate = newRate
                        resampler = StreamingMonoResampler(rate)
                    }
                    channels = changed.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    if (changed.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                        encoding = changed.getInteger(MediaFormat.KEY_PCM_ENCODING)
                    }
                } else if (output >= 0) {
                    val mono = try {
                        val bytes = decoder.getOutputBuffer(output)
                        if (bytes != null && info.size > 0) {
                            bytes.position(info.offset)
                            bytes.limit(info.offset + info.size)
                            bytes.order(ByteOrder.LITTLE_ENDIAN)
                            val channelCount = channels.coerceAtLeast(1)
                            val sampleBytes = when (encoding) {
                                AudioFormat.ENCODING_PCM_16BIT -> 2
                                AudioFormat.ENCODING_PCM_FLOAT -> 4
                                else -> throw IllegalStateException("Unsupported decoded PCM format")
                            }
                            val frames = info.size / (sampleBytes * channelCount)
                            FloatArray(frames) {
                                var sum = 0f
                                repeat(channelCount) {
                                    sum += if (sampleBytes == 2) bytes.short / 32768f else bytes.float
                                }
                                if (sum.isFinite()) (sum / channelCount).coerceIn(-1f, 1f) else 0f
                            }
                        } else FloatArray(0)
                    } finally {
                        decoder.releaseOutputBuffer(output, false)
                    }
                    val pcm = resampler.convert(mono)
                    var offset = 0
                    while (offset < pcm.size) {
                        coroutineContext.ensureActive()
                        val end = minOf(pcm.size, offset + TARGET_SAMPLE_RATE)
                        sink(pcm.copyOfRange(offset, end))
                        offset = end
                    }
                    outputEos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                }
            }
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
            runCatching { vaultSource?.close() }
        }
    }

    private fun downmixToMono(samples: ShortArray, channels: Int): ShortArray {
        if (channels <= 1) return samples
        val frames = samples.size / channels
        val out = ShortArray(frames)
        for (i in 0 until frames) {
            var sum = 0
            val base = i * channels
            for (c in 0 until channels) {
                sum += samples[base + c].toInt()
            }
            out[i] = (sum / channels).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return out
    }

    private fun resampleLinear(input: ShortArray, srcRate: Int, dstRate: Int): ShortArray {
        if (srcRate <= 0 || srcRate == dstRate || input.isEmpty()) return input
        val ratio = srcRate.toDouble() / dstRate.toDouble()
        val outLen = ((input.size / ratio).roundToInt()).coerceAtLeast(1)
        val out = ShortArray(outLen)
        for (i in 0 until outLen) {
            val srcPos = i * ratio
            val idx0 = srcPos.toInt().coerceIn(0, input.lastIndex)
            val idx1 = (idx0 + 1).coerceAtMost(input.lastIndex)
            val frac = srcPos - idx0
            val sample = input[idx0] * (1.0 - frac) + input[idx1] * frac
            out[i] = sample.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return out
    }
}

/** Continuous linear resampling across decoder-buffer boundaries; constant state. */
internal class StreamingMonoResampler(sourceRate: Int, targetRate: Int = 16_000) {
    private val ratio = sourceRate.toDouble() / targetRate
    private var inputIndex = 0L
    private var nextPosition = 0.0
    private var previous = 0f

    init { require(sourceRate > 0 && targetRate > 0) }

    fun convert(mono: FloatArray): FloatArray {
        if (mono.isEmpty()) return FloatArray(0)
        val output = FloatArray((mono.size / ratio).toInt() + 3)
        var count = 0
        for (current in mono) {
            val index = inputIndex.toDouble()
            while (nextPosition <= index) {
                val fraction = if (inputIndex == 0L) 1f else (nextPosition - (index - 1.0)).toFloat().coerceIn(0f, 1f)
                output[count++] = previous * (1f - fraction) + current * fraction
                nextPosition += ratio
            }
            previous = current
            inputIndex++
        }
        return output.copyOf(count)
    }
}
