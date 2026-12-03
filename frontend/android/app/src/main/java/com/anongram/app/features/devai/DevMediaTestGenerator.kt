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
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * Генератор тестовых и спонтанных медиа-сообщений для Dev Mode AI-чатов:
 * - Поддерживает команды ("скинь 10 фото", "скинь 100 фото", "скинь видео", "скинь кружок", "скинь голосовое", "скинь гео", "скинь трек", "скинь файл")
 * - Генерирует цветные анимированные MP4 (через InputSurface Canvas — никогда не бывают чёрными!)
 * - Генерирует настоящую речь для голосовых через [DevVoiceSynthesizer]
 * - Выбирает мировые координаты вместо захардкоженного Бишкека
 */
object DevMediaTestGenerator {

    private data class GeoPreset(val address: String, val lat: Double, val lon: Double)

    private val geoPresets = listOf(
        GeoPreset("Bahnhofstrasse 42, Zurich, Switzerland", 47.3724, 8.5389),
        GeoPreset("Shibuya Crossing, Tokyo, Japan", 35.6595, 139.7004),
        GeoPreset("Austurstraeti 10, Reykjavik, Iceland", 64.1475, -21.9386),
        GeoPreset("Alexanderplatz 5, Berlin, Germany", 52.5219, 13.4132),
        GeoPreset("Gangnam Station, Seoul, South Korea", 37.4979, 127.0276),
        GeoPreset("Robson St 800, Vancouver, Canada", 49.2827, -123.1207),
        GeoPreset("Karl Johans gate 22, Oslo, Norway", 59.9139, 10.7522),
        GeoPreset("Marina Bay, Singapore", 1.2834, 103.8607)
    )

    fun isMediaCommand(prompt: String): Boolean {
        val lower = prompt.lowercase()
        val triggers = listOf(
            "скинь", "пришли", "отправь", "сгенерируй", "дай", "тест", "покажи",
            "send", "drop", "give", "generate", "show"
        )
        val nouns = listOf(
            "фото", "картин", "альбом", "photo", "image", "pic", "album",
            "видео", "ролик", "video",
            "круж", "circle", "note",
            "голос", "войс", "voice", "аудио",
            "гео", "локац", "карт", "точк", "geo", "location",
            "трек", "музык", "песн", "music",
            "файл", "документ", "file", "pdf",
            "всё", "все", "память", "кэш", "all"
        )
        return nouns.any { n -> lower.contains(n) } &&
            (triggers.any { t -> lower.contains(t) } || extractCount(lower) > 1)
    }

    suspend fun generateVoiceWithText(
        context: Context,
        spokenText: String,
        speakerTag: String = "alice"
    ): ChatMessage {
        val now = System.currentTimeMillis()
        val synth = DevVoiceSynthesizer.synthesizeVoice(context, spokenText, speakerTag)
        return incomingMsg(
            text = "",
            epochMs = now,
            attachment = MessageAttachment.Voice(
                durationLabel = synth.durationLabel,
                waveform = synth.waveform,
                uri = Uri.fromFile(synth.file).toString(),
                isVoiceListened = false
            )
        )
    }

    suspend fun generateRandomMediaAttachment(
        context: Context,
        speakerTag: String,
        captionHint: String = ""
    ): ChatMessage {
        val mediaDir = File(context.cacheDir, "dev_ai_media").apply { mkdirs() }
        val now = System.currentTimeMillis()
        return when (Random.nextInt(8)) {
            0 -> {
                val uri = fetchOrCreateRandomPhotos(mediaDir, 1).first()
                incomingMsg(
                    text = captionHint.takeIf { it.isNotBlank() } ?: "",
                    epochMs = now,
                    attachment = MessageAttachment.Photo(
                        label = "DEV_${Random.nextInt(1000, 9999)}.jpg",
                        colorSeed = Random.nextInt(100),
                        isVideo = false,
                        uri = uri
                    )
                )
            }
            1 -> {
                val uris = fetchOrCreateRandomPhotos(mediaDir, 3)
                incomingMsg(
                    text = captionHint.takeIf { it.isNotBlank() } ?: "",
                    epochMs = now,
                    attachment = MessageAttachment.MediaAlbum(
                        items = uris.map { MessageAttachment.AlbumMediaItem(uri = it, isVideo = false) }
                    )
                )
            }
            2 -> {
                val vidFile = createColorfulTestVideo(mediaDir, width = 360, height = 360, isCircle = true)
                incomingMsg(
                    text = "",
                    epochMs = now,
                    attachment = MessageAttachment.VideoCircle(
                        durationLabel = "0:03",
                        colorSeed = Random.nextInt(100),
                        uri = Uri.fromFile(vidFile).toString()
                    )
                )
            }
            3 -> {
                val vidFile = createColorfulTestVideo(mediaDir, width = 640, height = 360, isCircle = false)
                incomingMsg(
                    text = captionHint.takeIf { it.isNotBlank() } ?: "",
                    epochMs = now,
                    attachment = MessageAttachment.Photo(
                        label = vidFile.name,
                        colorSeed = Random.nextInt(100),
                        isVideo = true,
                        uri = Uri.fromFile(vidFile).toString()
                    )
                )
            }
            4 -> {
                val line = captionHint.takeIf { it.isNotBlank() } ?: if (speakerTag == "bob") {
                    "Кстати, я прогнал тесты переноса и шифрования — всё прошло чисто."
                } else {
                    "Лови голосовую заметку, заодно проверишь синюю точку непрослушанного."
                }
                generateVoiceWithText(context, line, speakerTag)
            }
            5 -> {
                val preset = geoPresets.random()
                incomingMsg(
                    text = captionHint.takeIf { it.isNotBlank() } ?: "",
                    epochMs = now,
                    attachment = MessageAttachment.Geo(
                        address = preset.address,
                        lat = preset.lat,
                        lon = preset.lon
                    )
                )
            }
            6 -> {
                val wav = createMusicWavFile(mediaDir, durationSecs = 8, freqHz = 330.0)
                incomingMsg(
                    text = "",
                    epochMs = now,
                    attachment = MessageAttachment.Music(
                        title = "AnonGram Ambient #${Random.nextInt(10, 99)}",
                        artist = if (speakerTag == "bob") "Bob Synth" else "Alice Lo-Fi",
                        durationLabel = "0:08",
                        colorSeed = Random.nextInt(100),
                        uri = Uri.fromFile(wav).toString(),
                        sizeLabel = "${(wav.length() / 1024).coerceAtLeast(1)} KB"
                    )
                )
            }
            else -> {
                val txtFile = File(mediaDir, "report_${speakerTag}_${now}.txt")
                withContext(Dispatchers.IO) {
                    val sb = StringBuilder("AnonGram E2EE Document\nSender: $speakerTag\nTS: $now\n$captionHint\n\n")
                    repeat(2048) { idx ->
                        sb.append("PQ-Block-$idx: ML-KEM-768 + X25519 + AES-256-GCM verified.\n")
                    }
                    txtFile.writeText(sb.toString())
                }
                incomingMsg(
                    text = "",
                    epochMs = now,
                    attachment = MessageAttachment.File(
                        name = txtFile.name,
                        sizeLabel = "${(txtFile.length() / 1024).coerceAtLeast(1)} KB",
                        kind = FileKind.DOC,
                        uri = Uri.fromFile(txtFile).toString()
                    )
                )
            }
        }
    }

    suspend fun generateForCommand(
        context: Context,
        prompt: String,
        speakerTag: String = "alice"
    ): List<ChatMessage> {
        val lower = prompt.lowercase()
        val now = System.currentTimeMillis()
        val mediaDir = File(context.cacheDir, "dev_ai_media").apply { mkdirs() }
        val results = mutableListOf<ChatMessage>()
        val count = extractCount(lower).coerceIn(1, 100)

        when {
            lower.contains("всё") || lower.contains("все") || lower.contains("память") ||
                lower.contains("кэш") || lower.contains("all") -> {
                val photoUri = fetchOrCreateRandomPhotos(mediaDir, 1).first()
                results += incomingMsg(
                    text = "Фото для теста памяти",
                    epochMs = now,
                    attachment = MessageAttachment.Photo(
                        label = "IMG_${Random.nextInt(1000, 9999)}.jpg",
                        colorSeed = Random.nextInt(100),
                        isVideo = false,
                        uri = photoUri
                    )
                )
                val vidFile = createColorfulTestVideo(mediaDir, width = 640, height = 360, isCircle = false)
                results += incomingMsg(
                    text = "Видео для теста памяти",
                    epochMs = now + 80L,
                    attachment = MessageAttachment.Photo(
                        label = vidFile.name,
                        colorSeed = Random.nextInt(100),
                        isVideo = true,
                        uri = Uri.fromFile(vidFile).toString()
                    )
                )
                val docFile = File(mediaDir, "anongram_spec_${now}.pdf")
                withContext(Dispatchers.IO) {
                    val sb = StringBuilder("%PDF-1.4\n% AnonGram Dev Test File\n")
                    repeat(3500) { i -> sb.append("Line $i: Encrypted local vault storage test payload.\n") }
                    docFile.writeText(sb.toString())
                }
                results += incomingMsg(
                    text = "",
                    epochMs = now + 160L,
                    attachment = MessageAttachment.File(
                        name = docFile.name,
                        sizeLabel = "${(docFile.length() / 1024).coerceAtLeast(1)} KB",
                        kind = FileKind.PDF,
                        uri = Uri.fromFile(docFile).toString()
                    )
                )
                val wav = createMusicWavFile(mediaDir, durationSecs = 8, freqHz = 330.0)
                results += incomingMsg(
                    text = "",
                    epochMs = now + 240L,
                    attachment = MessageAttachment.Music(
                        title = "Post-Quantum Pulse #${Random.nextInt(10, 99)}",
                        artist = if (speakerTag == "bob") "Bob Dev Audio" else "Alice Dev Audio",
                        durationLabel = "0:08",
                        colorSeed = Random.nextInt(100),
                        uri = Uri.fromFile(wav).toString(),
                        sizeLabel = "${(wav.length() / 1024).coerceAtLeast(1)} KB"
                    )
                )
                results += generateVoiceWithText(
                    context = context,
                    spokenText = "Готовый набор: фото, видео, документ, музыка и голосовое для проверки раздела памяти!",
                    speakerTag = speakerTag
                )
            }

            lower.contains("круж") || lower.contains("circle") -> {
                val vidFile = createColorfulTestVideo(mediaDir, width = 360, height = 360, isCircle = true)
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

            lower.contains("видео") || lower.contains("ролик") || lower.contains("video") -> {
                val vidFile = createColorfulTestVideo(mediaDir, width = 640, height = 360, isCircle = false)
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

            lower.contains("альбом") || lower.contains("album") ||
                lower.contains("фото") || lower.contains("картин") ||
                lower.contains("photo") || lower.contains("image") -> {
                val targetCount = if ((lower.contains("альбом") || lower.contains("album")) && count == 1) 4 else count
                val uris = fetchOrCreateRandomPhotos(mediaDir, targetCount)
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

            lower.contains("голос") || lower.contains("войс") || lower.contains("voice") -> {
                val sampleLine = if (speakerTag == "bob") {
                    "Салют! Это Боб. Проверяю чистый голос, тембр и индикатор прослушивания в AnonGram."
                } else {
                    "Привет! Это Алиса. Голосовое сообщение синтезировано локально и зашифровано в хранилище."
                }
                results += generateVoiceWithText(context, sampleLine, speakerTag)
            }

            lower.contains("гео") || lower.contains("локац") || lower.contains("точк") ||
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
                val wav = createMusicWavFile(mediaDir, durationSecs = 8, freqHz = 330.0)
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

            lower.contains("файл") || lower.contains("документ") || lower.contains("file") || lower.contains("pdf") -> {
                val ext = if (lower.contains("pdf")) "pdf" else "txt"
                val txtFile = File(mediaDir, "dev_sample_${System.currentTimeMillis()}.$ext")
                withContext(Dispatchers.IO) {
                    val sb = StringBuilder("AnonGram Dev Media Sample\nTimestamp: $now\nPost-Quantum E2EE Test Payload\n\n")
                    repeat(2500) { idx ->
                        sb.append("Chunk $idx: X25519 + ML-KEM-768 + AES-256-GCM storage test.\n")
                    }
                    txtFile.writeText(sb.toString())
                }
                results += incomingMsg(
                    text = "",
                    epochMs = now,
                    attachment = MessageAttachment.File(
                        name = txtFile.name,
                        sizeLabel = "${(txtFile.length() / 1024).coerceAtLeast(1)} KB",
                        kind = if (ext == "pdf") FileKind.PDF else FileKind.DOC,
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
                            val downloaded = if (count <= 20) {
                                runCatching {
                                    val seed = Random.nextInt(100000, 999999)
                                    val conn = (URL("https://picsum.photos/seed/$seed/720/720").openConnection() as HttpURLConnection).apply {
                                        connectTimeout = 5_000
                                        readTimeout = 7_000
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
                            } else false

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
        val hueA = ((idx * 47 + Random.nextInt(360)) % 360).toFloat()
        val hueB = ((hueA + 95f) % 360f)
        val c1 = Color.HSVToColor(floatArrayOf(hueA, 0.78f, 0.90f))
        val c2 = Color.HSVToColor(floatArrayOf(hueB, 0.84f, 0.32f))
        val paint = Paint().apply {
            shader = LinearGradient(0f, 0f, 512f, 512f, c1, c2, Shader.TileMode.CLAMP)
        }
        canvas.drawRect(0f, 0f, 512f, 512f, paint)
        val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(72, 255, 255, 255)
            style = Paint.Style.STROKE
            strokeWidth = 6f
        }
        canvas.drawCircle(256f, 256f, 150f, ringPaint)
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 42f
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText("AnonGram #${idx + 1}", 256f, 270f, textPaint)
        FileOutputStream(outFile).use { fos ->
            bmp.compress(Bitmap.CompressFormat.JPEG, 88, fos)
        }
        bmp.recycle()
    }

    /**
     * Генерирует цветной анимированный MP4 с градиентом и движущейся графикой
     * через Surface `MediaCodec` + `MediaMuxer` (никогда не даёт чёрный экран!).
     */
    private suspend fun createColorfulTestVideo(
        mediaDir: File,
        width: Int,
        height: Int,
        isCircle: Boolean
    ): File = withContext(Dispatchers.IO) {
        val outFile = File(mediaDir, "dev_vid_${width}x${height}_${System.currentTimeMillis()}.mp4")
        val ok = runCatching {
            encodeSurfaceMp4(outFile, width, height, isCircle)
        }.getOrDefault(false)
        if (!ok || !outFile.exists() || outFile.length() < 1024L) {
            encodeFallbackYuvMp4(outFile, width, height)
        }
        outFile
    }

    private fun encodeSurfaceMp4(outFile: File, w: Int, h: Int, isCircle: Boolean): Boolean {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, 900_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, 20)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val inputSurface = codec.createInputSurface()
        codec.start()

        val muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var trackIndex = -1
        var muxerStarted = false
        val info = MediaCodec.BufferInfo()
        val totalFrames = 60 // ~3.0 секунды @ 20 fps

        val baseHue = Random.nextInt(360).toFloat()
        val gradPaint = Paint()
        val orbitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(210, 255, 255, 255)
            style = Paint.Style.STROKE
            strokeWidth = 6f
        }
        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = if (isCircle) 28f else 32f
            textAlign = Paint.Align.CENTER
        }

        fun drainEncoder(endOfStream: Boolean) {
            if (endOfStream) codec.signalEndOfInputStream()
            while (true) {
                val outIdx = codec.dequeueOutputBuffer(info, 8_000)
                if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (!endOfStream) break
                } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    if (!muxerStarted) {
                        trackIndex = muxer.addTrack(codec.outputFormat)
                        muxer.start()
                        muxerStarted = true
                    }
                } else if (outIdx >= 0) {
                    val encoded = codec.getOutputBuffer(outIdx)
                    if (encoded != null && info.size > 0 && muxerStarted &&
                        (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0
                    ) {
                        encoded.position(info.offset)
                        encoded.limit(info.offset + info.size)
                        muxer.writeSampleData(trackIndex, encoded, info)
                    }
                    codec.releaseOutputBuffer(outIdx, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                }
            }
        }

        try {
            for (f in 0 until totalFrames) {
                val canvas = inputSurface.lockCanvas(null)
                try {
                    val hue1 = (baseHue + f * 3f) % 360f
                    val hue2 = (hue1 + 115f) % 360f
                    val c1 = Color.HSVToColor(floatArrayOf(hue1, 0.78f, 0.92f))
                    val c2 = Color.HSVToColor(floatArrayOf(hue2, 0.85f, 0.35f))
                    gradPaint.shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), c1, c2, Shader.TileMode.CLAMP)
                    canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), gradPaint)

                    val cx = w / 2f
                    val cy = h / 2f
                    val radius = minOf(w, h) * 0.28f
                    canvas.drawCircle(cx, cy, radius, orbitPaint)
                    val angle = f * (2.0 * PI / 30.0)
                    val px = cx + (cos(angle) * radius).toFloat()
                    val py = cy + (sin(angle) * radius).toFloat()
                    canvas.drawCircle(px, py, 11f, dotPaint)

                    val tag = if (isCircle) "CIRCLE" else "DEV VIDEO"
                    canvas.drawText(tag, cx, cy - 8f, labelPaint)
                    canvas.drawText(String.format("%02d / %02d", f + 1, totalFrames), cx, cy + 32f, labelPaint)
                } finally {
                    inputSurface.unlockCanvasAndPost(canvas)
                }
                drainEncoder(endOfStream = false)
            }
            drainEncoder(endOfStream = true)
            return outFile.exists() && outFile.length() > 1024L
        } finally {
            runCatching { if (muxerStarted) muxer.stop() }
            runCatching { muxer.release() }
            runCatching { codec.stop() }
            runCatching { codec.release() }
            runCatching { inputSurface.release() }
        }
    }

    private fun encodeFallbackYuvMp4(outFile: File, w: Int, h: Int) {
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
                            frameBuf.fill((80 + frameIndex * 4).toByte(), 0, w * h)
                            frameBuf.fill(165.toByte(), w * h, w * h * 5 / 4)
                            frameBuf.fill(95.toByte(), w * h * 5 / 4, yuvSize)
                            buf?.clear()
                            buf?.put(frameBuf, 0, minOf(buf.capacity(), yuvSize))
                            codec.queueInputBuffer(inIdx, 0, minOf(buf?.capacity() ?: 0, yuvSize), frameIndex * 66_666L, 0)
                        }
                        frameIndex++
                    }
                }
                val outIdx = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> if (!muxerStarted) {
                        trackIndex = muxer.addTrack(codec.outputFormat)
                        muxer.start()
                        muxerStarted = true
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
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outputDone = true
                    }
                }
            }
            if (muxerStarted) muxer.stop()
            muxer.release()
            codec.stop()
            codec.release()
        }
    }

    private suspend fun createMusicWavFile(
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
        val outFile = File(mediaDir, "dev_music_${System.currentTimeMillis()}.wav")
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
