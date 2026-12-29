package com.anongram.app.features.chats.media.voice.stt.tinyasr

import com.anongram.app.features.chats.media.voice.stt.StreamingMonoResampler
import org.junit.Assert.assertArrayEquals
import org.junit.Test

class StreamingMonoResamplerTest {
    @Test fun downsampleAcrossUnevenBuffersHasNoDiscontinuity() {
        val pcm = FloatArray(100) { it / 100f }
        val reference = StreamingMonoResampler(48_000).convert(pcm)
        val stream = StreamingMonoResampler(48_000)
        val chunks = stream.convert(pcm.copyOfRange(0, 11)) +
            stream.convert(pcm.copyOfRange(11, 29)) +
            stream.convert(pcm.copyOfRange(29, pcm.size))
        assertArrayEquals(reference, chunks, 0.000001f)
    }

    @Test fun interpolationCarriesLastSampleAcrossBuffers() {
        val stream = StreamingMonoResampler(8_000)
        val result = stream.convert(floatArrayOf(0f, 1f)) + stream.convert(floatArrayOf(0f))
        assertArrayEquals(floatArrayOf(0f, 0.5f, 1f, 0.5f, 0f), result, 0.000001f)
    }
}
