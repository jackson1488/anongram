package com.anongram.app.features.chats.media.voice

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer
import java.util.UUID
import kotlin.math.roundToInt

/**
 * Joins paused AAC/M4A recordings without transcoding or touching the original
 * files. The caller can discard the originals after the merged draft is safely
 * adopted. Call off the UI thread.
 */
object VoiceRecordingSegments {
    fun merge(context: Context, segments: List<VoiceRecordResult>): VoiceRecordResult? {
        if (segments.isEmpty() || segments.any { !it.file.isFile || it.file.length() < 256L }) return null
        if (segments.size == 1) return segments.first()

        val file = File(context.applicationContext.cacheDir, "voice_joined_${UUID.randomUUID()}.m4a")
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        var success = false
        var outputFormat: MediaFormat? = null
        var audioTrack = -1
        var offsetUs = 0L
        val info = MediaCodec.BufferInfo()
        var buffer = ByteBuffer.allocateDirect(64 * 1024)
        try {
            val output = MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = output
            for (segment in segments) {
                val extractor = MediaExtractor()
                try {
                    extractor.setDataSource(segment.file.absolutePath)
                    val inputTrack = (0 until extractor.trackCount).firstOrNull { track ->
                        extractor.getTrackFormat(track).getString(MediaFormat.KEY_MIME) ==
                            MediaFormat.MIMETYPE_AUDIO_AAC
                    } ?: return null
                    val format = extractor.getTrackFormat(inputTrack)
                    val previous = outputFormat
                    if (previous == null) {
                        audioTrack = output.addTrack(format)
                        output.start()
                        muxerStarted = true
                        outputFormat = format
                    } else if (!compatibleAac(previous, format)) {
                        // Refuse to create a corrupt file from incompatible AAC payloads.
                        return null
                    }
                    val rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    if (rate <= 0) return null
                    extractor.selectTrack(inputTrack)
                    var firstPtsUs = -1L
                    var lastPtsUs = -1L
                    while (extractor.sampleTrackIndex >= 0) {
                        val sampleSize = extractor.sampleSize
                        if (sampleSize <= 0L || sampleSize > MAX_SAMPLE_SIZE) return null
                        if (sampleSize > buffer.capacity()) buffer = ByteBuffer.allocateDirect(sampleSize.toInt())
                        buffer.clear()
                        val count = extractor.readSampleData(buffer, 0)
                        if (count <= 0) return null
                        val pts = extractor.sampleTime
                        if (firstPtsUs < 0L) firstPtsUs = pts
                        val relativePts = maxOf(0L, pts - firstPtsUs, lastPtsUs + 1L)
                        buffer.position(0)
                        buffer.limit(count)
                        val flags = if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) {
                            MediaCodec.BUFFER_FLAG_KEY_FRAME
                        } else 0
                        info.set(0, count, offsetUs + relativePts, flags)
                        output.writeSampleData(audioTrack, buffer, info)
                        lastPtsUs = relativePts
                        extractor.advance()
                    }
                    if (lastPtsUs < 0L) return null
                    // AAC-LC access units contain 1024 PCM samples. Use encoded
                    // timestamps rather than wall-clock duration to prevent
                    // overlap or accumulating gaps between independent files.
                    offsetUs += lastPtsUs + (1_024L * 1_000_000L + rate - 1L) / rate
                } finally {
                    runCatching { extractor.release() }
                }
            }
            output.stop()
            muxerStarted = false
            if (file.length() < 256L) return null
            val duration = segments.sumOf { it.durationMs.coerceAtLeast(0L) }
            success = true
            return VoiceRecordResult(file, voiceDurationLabel(duration), duration,
                mergeSegmentWaveforms(segments))
        } catch (_: Exception) {
            return null
        } finally {
            if (muxerStarted) runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
            if (!success) file.delete()
        }
    }

    private fun compatibleAac(a: MediaFormat, b: MediaFormat): Boolean {
        for (key in listOf(MediaFormat.KEY_SAMPLE_RATE, MediaFormat.KEY_CHANNEL_COUNT)) {
            if (a.getInteger(key) != b.getInteger(key)) return false
        }
        val aCsd = a.getByteBuffer("csd-0")?.duplicate()
        val bCsd = b.getByteBuffer("csd-0")?.duplicate()
        return aCsd != null && bCsd != null && aCsd == bCsd
    }

    private const val MAX_SAMPLE_SIZE = 4L * 1024 * 1024
}

/** Merge the small representative waveforms by time, not by equal segment count. */
internal fun mergeSegmentWaveforms(
    segments: List<VoiceRecordResult>,
    targetBars: Int = 36
): List<Int> {
    if (segments.isEmpty() || targetBars <= 0) return emptyList()
    val durations = segments.map { it.durationMs.coerceAtLeast(1L).toDouble() }
    val total = durations.sum()
    val peak = IntArray(targetBars) { 2 }
    val weighted = DoubleArray(targetBars)
    val covered = DoubleArray(targetBars)
    var cursor = 0.0
    val barDuration = total / targetBars
    for ((index, segment) in segments.withIndex()) {
        val samples = segment.waveform.ifEmpty { listOf(3) }
        val sampleDuration = durations[index] / samples.size
        for ((i, value) in samples.withIndex()) {
            val start = cursor + i * sampleDuration
            val end = start + sampleDuration
            val first = (start / barDuration).toInt().coerceIn(0, targetBars - 1)
            val last = (end / barDuration).toInt().coerceIn(first, targetBars - 1)
            val sample = value.coerceIn(2, 16)
            for (bar in first..last) {
                val overlap = minOf(end, (bar + 1) * barDuration) - maxOf(start, bar * barDuration)
                if (overlap <= 0.000001) continue
                peak[bar] = maxOf(peak[bar], sample)
                weighted[bar] += sample * overlap
                covered[bar] += overlap
            }
        }
        cursor += durations[index]
    }
    return List(targetBars) { i ->
        if (covered[i] <= 0.0) 3 else ((peak[i] * 2 + weighted[i] / covered[i]) / 3)
            .roundToInt().coerceIn(2, 16)
    }
}
