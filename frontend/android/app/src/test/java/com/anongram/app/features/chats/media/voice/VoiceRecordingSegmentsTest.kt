package com.anongram.app.features.chats.media.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertArrayEquals
import org.junit.Test
import java.io.File

class VoiceRecordingSegmentsTest {
    @Test
    fun decimatorPreservesBoundaryAndSampleCount() {
        val converter = Pcm48kTo16k()
        assertArrayEquals(floatArrayOf(), converter.convert(shortArrayOf(3000, 6000)), 0f)
        assertArrayEquals(floatArrayOf(6000f / 32768f, -1f),
            converter.convert(shortArrayOf(9000, -32768, -32768, -32768)), 0.00001f)
        assertEquals(800, converter.convert(ShortArray(2400)).size)
    }

    @Test
    fun combinedWaveformUsesTimeRatherThanSegmentCount() {
        val segments = listOf(
            VoiceRecordResult(File("first"), "0:01", 1000, List(36) { 16 }),
            VoiceRecordResult(File("second"), "0:09", 9000, List(36) { 2 })
        )
        assertEquals(listOf(16) + List(9) { 2 }, mergeSegmentWaveforms(segments, 10))
    }

    @Test
    fun waveformReductionIsBoundedAndRetainsPeaks() {
        assertEquals(List(36) { 16 }, reduceVoiceWaveform(List(100) { 40 }))
        assertEquals(List(36) { 2 }, reduceVoiceWaveform(List(100) { 0 }))
        assertEquals(emptyList<Int>(), reduceVoiceWaveform(emptyList()))
    }

    @Test
    fun labelsHandleLongRecordings() {
        assertEquals("0:00", voiceDurationLabel(500))
        assertEquals("3:21", voiceDurationLabel(201_999))
        assertEquals("1:01:01", voiceDurationLabel(3_661_000))
    }
}
