package com.anongram.app.features.devai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import com.anongram.app.features.chats.messages.domain.ChatMessage
import com.anongram.app.features.chats.messages.domain.FileKind
import com.anongram.app.features.chats.messages.domain.MessageAttachment
import com.anongram.app.features.chats.messages.domain.MessageDirection
import com.anongram.app.features.chats.messages.domain.MessageStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/**
 * Генератор тестовых медиа-сообщений для Dev Mode AI-чата:
 * по текстовым командам пользователя ("скинь 10 фото", "скинь 100 фото", "скинь видео",
 * "скинь кружок", "скинь голосовое", "скинь гео", "скинь трек", "скинь файл")
 * скачивает или синтезирует реальные файлы и формирует живые [ChatMessage] для UI/интеграционных тестов.
 */
object DevMediaTestGenerator {

    private data class GeoPreset(val address: String, val lat: Double, val lon: Double)

    private val geoPresets = listOf(
        GeoPreset("пр. Чуй 265, Бишкек", 42.8759, 74.5900),
        GeoPreset("Bahnhofstrasse 42, Zurich", 47.3724, 8.5389),
        GeoPreset("Shibuya Crossing, Tokyo", 35.6595, 139.7004),
        GeoPreset("Austurstraeti 10, Reykjavik", 64.1475, -21.9386),
        GeoPreset("ul. Akhunbaeva 18, Bishkek", 42.8453, 74.6078)
    )

    fun isMediaCommand(prompt: String): Boolean {
        val lower = prompt.lowercase()
        val triggers = listOf(
            "скинь", "пришли", "отправь", "сгенерируй", "дай ", "тест", "send", "drop", "give", "generate"
        )
        val nouns = listOf(
            "фото", "картин", "photo", "image", "pic",
            "видео", "video",
            "круж", "circle", "note",
            "голос", "voice", "аудио",
            "гео", "локац", "карт", "geo", "location",
            "трек", "музык", "music",
            "файл", "документ", "file", "pdf"
        )
        return nouns.any { n -> lower.contains(n) } &&
            (triggers.any { t -> lower.contains(t) } || extractCount(lower) > 1)
    }

    suspend fun generateForCommand(context: Context, prompt: String): List<ChatMessage> {
        val lower = prompt.lowercase()
        val now = System.currentTimeMillis()
        val mediaDir = File(context.filesDir, "dev_ai_media").apply { mkdirs() }
        val results = mutableListOf<ChatMessage>()
        val count = extractCount(lower).coerceIn(1, 100)

        when {
            lower.contains("круж") || lower.contains("circle") -> {
                val vidFile = createOrDownloadTestVideo(context, mediaDir, width = 360, height = 360)
                results += incomingMsg(
                    text = "",
                    epochMs = now,
                    attachment = MessageAttachment.VideoCircle(
                        durationLabel = "0:03",
                        colorSeed = Random.nextInt(100),
                        uri = Uri.fromFile(vidFile).toString()
                    )
                )
            }

            lower.contains("видео") || lower.contains("video") -> {
                val vidFile = createOrDownloadTestVideo(context, mediaDir, width = 640, height = 360)
                results += incomingMsg(
                    text = "Тестовое видео (Dev Media)",
                    epochMs = now,
                    attachment = MessageAttachment.Photo(
                        label = vidFile.name,
                        colorSeed = Random.nextInt(100),
                        isVideo = true,
                        uri = Uri.fromFile(vidFile).toString()
                    )
                )
            }

            lower.contains("фото") || lower.contains("картин") ||
                lower.contains("photo") || lower.contains("image") -> {
                val uris = fetchOrCreateRandomPhotos(mediaDir, count)
                if (uris.size == 1) {
                    results += incomingMsg(
                        text = "Рандомное фото (Dev Media)",
                        epochMs = now,
                        attachment = MessageAttachment.Photo(
                            label = "IMG_${Random.nextInt(1000, 9999)}.jpg",
                            colorSeed = Random.nextInt(100),
                            isVideo = false,
                            uri = uris.first()
                        )
                    )
                } else {
                    val chunks = uris.chunked(10)
                    chunks.forEachIndexed { idx, chunk ->
                        val items = chunk.map { u ->
                            MessageAttachment.AlbumMediaItem(uri = u, isVideo = false)
                        }
                        results += incomingMsg(
                            text = if (idx == 0) "Готово: ${uris.size} случайных фото (Dev Media)" else "",
                            epochMs = now + idx * 120L,
                            attachment = MessageAttachment.MediaAlbum(items = items)
                        )
                    }
                }
            }

            lower.contains("голос") || lower.contains("voice") -> {
                val wav = createTestWavFile(mediaDir, durationSecs = 5, freqHz = 440.0)
                results += incomingMsg(
                    text = "",
                    epochMs = now,
                    attachment = MessageAttachment.Voice(
                        durationLabel = "0:05",
                        waveform = List(28) { Random.nextInt(3, 15) },
                        uri = Uri.fromFile(wav).toString()
                    )
                )
            }

            lower.contains("гео") || lower.contains("локац") ||
                lower.contains("location") || lower.contains("geo") -> {
                val preset = geoPresets.random()
                results += incomingMsg(
                    text = "",
                    epochMs = now,
                    attachment = MessageAttachment.Geo(
                        address = preset.address,
                        lat = preset.lat,
                        lon = preset.lon
                    )
                )
            }

            lower.contains("трек") || lower.contains("музык") || lower.contains("music") -> {
                val wav = createTestWavFile(mediaDir, durationSecs = 8, freqHz = 330.0)
                results += incomingMsg(
                    text = "",
                    epochMs = now,
                    attachment = MessageAttachment.Music(
                        title = "Post-Quantum Pulse #${Random.nextInt(10, 99)}",
                        artist = "AnonGram Dev Audio",
                        durationLabel = "0:08",
                        colorSeed = Random.nextInt(100),
                        uri = Uri.fromFile(wav).toString(),
                        sizeLabel = "${wav.length() / 1024} KB"
                    )
                )
            }

            lower.contains("файл") || lower.contains("file") || lower.contains("pdf") -> {
                val txtFile = File(mediaDir, "dev_sample_${System.currentTimeMillis()}.txt")
                withContext(Dispatchers.IO) {
                    txtFile.writeText("AnonGram Dev Media Sample\nTimestamp: $now\nPost-Quantum E2EE Test Payload\n")
                }
                results += incomingMsg(
                    text = "",
                    epochMs = now,
                    attachment = MessageAttachment.File(
                        name = txtFile.name,
                        sizeLabel = "${txtFile.length()} B",
                        kind = FileKind.DOC,
                        uri = Uri.fromFile(txtFile).toString()
                    )
                )
            }
        }

        return results
    }

    private fun extractCount(lower: String): Int {
        val match = Regex("\\b(\\d{1,3})\\b").find(lower)?.groupValues?.getOrNull(1)?.toIntOrNull()
        return match ?: 1
    }

    private suspend fun fetchOrCreateRandomPhotos(mediaDir: File, count: Int): List<String> =
        withContext(Dispatchers.IO) {
            val sem = Semaphore(6)
            val stamp = System.currentTimeMillis()
            coroutineScope {
                (0 until count).map { idx ->
                    async {
                        sem.withPermit {
                            val outFile = File(mediaDir, "photo_${stamp}_$idx.jpg")
                            val downloaded = runCatching {
                                val seed = Random.nextInt(100000, 999999)
                                val conn = (URL("https://picsum.photos/seed/$seed/720/720").openConnection() as HttpURLConnection).apply {
                                    connectTimeout = 6_000
                                    readTimeout = 8_000
                                    instanceFollowRedirects = true
                                }
                                if (conn.responseCode in 200..299) {
                                    conn.inputStream.use { input ->
                                        FileOutputStream(outFile).use { output -> input.copyTo(output) }
                                    }
                                    outFile.length() > 1024L
                                } else {
                                    false
                                }
                            }.getOrDefault(false)

                            if (!downloaded) {
                                generateFallbackJpeg(outFile, idx)
                            }
                            Uri.fromFile(outFile).toString()
                        }
                    }
                }.awaitAll()
            }
        }

    private fun generateFallbackJpeg(outFile: File, idx: Int) {
        val bmp = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val hueA = ((idx * 47) % 360).toFloat()
        val hueB = ((hueA + 85f) % 360f)
        val c1 = Color.HSVToColor(floatArrayOf(hueA, 0.72f, 0.85f))
        val c2 = Color.HSVToColor(floatArrayOf(hueB, 0.8f, 0.35f))
        val paint = Paint().apply {
            shader = LinearGradient(0f, 0f, 512f, 512f, c1, c2, Shader.TileMode.CLAMP)
        }
        canvas.drawRect(0f, 0f, 512f, 512f, paint)
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 44f
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText("Dev Photo #${idx + 1}", 256f, 268f, textPaint)
        FileOutputStream(outFile).use { fos ->
            bmp.compress(Bitmap.CompressFormat.JPEG, 86, fos)
        }
        bmp.recycle()
    }

    private suspend fun createOrDownloadTestVideo(
        context: Context,
        mediaDir: File,
        width: Int,
        height: Int
    ): File = withContext(Dispatchers.IO) {
        val outFile = File(mediaDir, "dev_vid_${width}x${height}_${System.currentTimeMillis()}.mp4")
        val remoteOk = runCatching {
            val conn = (URL("https://www.w3schools.com/html/mov_bbb.mp4").openConnection() as HttpURLConnection).apply {
                connectTimeout = 6_000
                readTimeout = 12_000
                instanceFollowRedirects = true
            }
            if (conn.responseCode in 200..299) {
                conn.inputStream.use { input ->
                    FileOutputStream(outFile).use { output -> input.copyTo(output) }
                }
                outFile.length() > 4096L
            } else {
                false
            }
        }.getOrDefault(false)

        if (!remoteOk) {
            encodeTinyMp4Locally(outFile, width, height)
        }
        outFile
    }

    /** Локальная fallback-генерация короткого валидного `.mp4` через Android `MediaCodec + MediaMuxer`. */
    private fun encodeTinyMp4Locally(outFile: File, w: Int, h: Int) {
        runCatching {
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                setInteger(MediaFormat.KEY_BIT_RATE, 400_000)
                setInteger(MediaFormat.KEY_FRAME_RATE, 15)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
            val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            val muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var trackIndex = -1
            var muxerStarted = false
            val info = MediaCodec.BufferInfo()
            val yuvSize = w * h * 3 / 2
            val frameBuf = ByteArray(yuvSize)
            val totalFrames = 30
            var frameIndex = 0
            var outputDone = false

            while (!outputDone) {
                if (frameIndex <= totalFrames) {
                    val inIdx = codec.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val buf = codec.getInputBuffer(inIdx)
                        if (frameIndex == totalFrames) {
                            codec.queueInputBuffer(inIdx, 0, 0, frameIndex * 66_666L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        } else {
                            val lum = (40 + (frameIndex * 6) % 180).toByte()
                            frameBuf.fill(lum, 0, w * h)
                            frameBuf.fill(128.toByte(), w * h, yuvSize)
                            buf?.clear()
                            buf?.put(frameBuf, 0, minOf(buf.capacity(), yuvSize))
                            codec.queueInputBuffer(inIdx, 0, minOf(buf?.capacity() ?: 0, yuvSize), frameIndex * 66_666L, 0)
                        }
                        frameIndex++
                    }
                }
                val outIdx = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        if (!muxerStarted) {
                            trackIndex = muxer.addTrack(codec.outputFormat)
                            muxer.start()
                            muxerStarted = true
                        }
                    }
                    outIdx >= 0 -> {
                        val encoded = codec.getOutputBuffer(outIdx)
                        if (encoded != null && info.size > 0 && muxerStarted &&
                            (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0
                        ) {
                            encoded.position(info.offset)
                            encoded.limit(info.offset + info.size)
                            muxer.writeSampleData(trackIndex, encoded, info)
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }
                }
            }
            if (muxerStarted) muxer.stop()
            muxer.release()
            codec.stop()
            codec.release()
        }
    }

    private suspend fun createTestWavFile(
        mediaDir: File,
        durationSecs: Int,
        freqHz: Double
    ): File = withContext(Dispatchers.IO) {
        val sampleRate = 16_000
        val numSamples = sampleRate * durationSecs
        val pcmBytes = ByteArray(numSamples * 2)
        val bb = ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until numSamples) {
            val t = i.toDouble() / sampleRate
            val env = if (i < 800) i / 800.0 else if (i > numSamples - 1200) (numSamples - i) / 1200.0 else 1.0
            val chord = sin(2.0 * PI * freqHz * t) * 0.55 + sin(2.0 * PI * (freqHz * 1.25) * t) * 0.35
            val sample = (chord * env * 14000.0).toInt().coerceIn(-32768, 32767).toShort()
            bb.putShort(sample)
        }
        val outFile = File(mediaDir, "dev_audio_${System.currentTimeMillis()}.wav")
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
        outFile
    }

    private fun incomingMsg(
        text: String,
        epochMs: Long,
        attachment: MessageAttachment
    ): ChatMessage = ChatMessage(
        id = "dev_media_${epochMs}_${Random.nextInt(1000, 9999)}",
        direction = MessageDirection.INCOMING,
        text = text,
        epochMs = epochMs,
        status = MessageStatus.READ,
        attachment = attachment
    )
}
