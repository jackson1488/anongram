package com.anongram.app.features.chats.mediaeditor.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.view.Surface
import com.anongram.app.features.chats.mediaeditor.api.EditableMediaItem
import com.anongram.app.features.chats.mediaeditor.model.PhotoEditState
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.roundToInt

/**
 * Аппаратный GPU-транскодер видеоредактора (`MediaCodec` + `EGL14` + [VideoShaderPipeline]).
 * Физически запекает в итоговый `.mp4` файл все визуальные правки (кроп, поворот,
 * выравнивание, зеркало, 12 ползунков, тоновые кривые, радиальное/линейное размытие «Капля»,
 * кисть и текст), обрезку по времени и удаление звука — без возможности восстановить оригинал.
 */
internal object VideoEditTranscoder {

    data class TranscodeResult(
        val success: Boolean,
        val width: Int = 0,
        val height: Int = 0
    )

    fun transcode(
        context: Context,
        item: EditableMediaItem,
        outFile: File,
        overlayBitmap: Bitmap?,
        onProgress: ((Float) -> Unit)? = null
    ): TranscodeResult {
        val targetMax = item.videoQuality.maxHeight.coerceAtLeast(480)
        // Попытка 1: целевое разрешение и аппаратный кодек
        val r1 = runCatching {
            transcodeInternal(
                context = context,
                item = item,
                outFile = outFile,
                overlayBitmap = overlayBitmap,
                maxHeightLimit = targetMax,
                explicitEncoderName = null,
                onProgress = onProgress
            )
        }.getOrDefault(TranscodeResult(false))
        if (r1.success) return r1

        // Попытка 2: безопасный 720p-профиль (если устройство не приняло 1080p/высокий битрейт)
        if (targetMax > 720) {
            val r2 = runCatching {
                transcodeInternal(
                    context = context,
                    item = item,
                    outFile = outFile,
                    overlayBitmap = overlayBitmap,
                    maxHeightLimit = 720,
                    explicitEncoderName = null,
                    onProgress = onProgress
                )
            }.getOrDefault(TranscodeResult(false))
            if (r2.success) return r2
        }

        // Попытка 3: программный AVC-энкодер (c2.android.avc.encoder / OMX.google.h264.encoder) —
        // гарантированное физическое запекание без тихого отката к оригиналу
        val swEncoderName = findSoftwareAvcEncoderName()
        if (swEncoderName != null) {
            val r3 = runCatching {
                transcodeInternal(
                    context = context,
                    item = item,
                    outFile = outFile,
                    overlayBitmap = overlayBitmap,
                    maxHeightLimit = minOf(targetMax, 720),
                    explicitEncoderName = swEncoderName,
                    onProgress = onProgress
                )
            }.getOrDefault(TranscodeResult(false))
            if (r3.success) return r3
        }

        return TranscodeResult(false)
    }

    private fun findSoftwareAvcEncoderName(): String? = runCatching {
        val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
        list.codecInfos.firstOrNull { info ->
            info.isEncoder &&
                info.supportedTypes.any { it.equals(MediaFormat.MIMETYPE_VIDEO_AVC, ignoreCase = true) } &&
                (info.name.startsWith("c2.android.", ignoreCase = true) ||
                    info.name.startsWith("OMX.google.", ignoreCase = true))
        }?.name
    }.getOrNull()

    private fun transcodeInternal(
        context: Context,
        item: EditableMediaItem,
        outFile: File,
        overlayBitmap: Bitmap?,
        maxHeightLimit: Int,
        explicitEncoderName: String?,
        onProgress: ((Float) -> Unit)?
    ): TranscodeResult {
        val extractor = MediaExtractor()
        var videoTrackIndex = -1
        var audioTrackIndex = -1
        var videoFormat: MediaFormat? = null
        var audioFormat: MediaFormat? = null

        var decoder: MediaCodec? = null
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var eglState: EditorEglInputSurface? = null
        var gpuSurface: EditorShaderOesTarget? = null

        return try {
            var rawW = 0
            var rawH = 0
            var origRotation = 0
            var totalDurationMs = item.durationMs
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, item.uri)
                rawW = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                rawH = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                origRotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                val durMeta = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                if (durMeta > 0L) totalDurationMs = durMeta
            } catch (_: Exception) {
            } finally {
                runCatching { retriever.release() }
            }

            extractor.setDataSource(context, item.uri, null)
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (videoTrackIndex < 0 && mime.startsWith("video/")) {
                    videoTrackIndex = i
                    videoFormat = fmt
                    if (rawW <= 0 && fmt.containsKey(MediaFormat.KEY_WIDTH)) {
                        rawW = fmt.getInteger(MediaFormat.KEY_WIDTH)
                    }
                    if (rawH <= 0 && fmt.containsKey(MediaFormat.KEY_HEIGHT)) {
                        rawH = fmt.getInteger(MediaFormat.KEY_HEIGHT)
                    }
                } else if (audioTrackIndex < 0 && mime.startsWith("audio/") && !item.isMuted) {
                    audioTrackIndex = i
                    audioFormat = fmt
                }
            }
            if (videoTrackIndex < 0 || videoFormat == null || rawW <= 0 || rawH <= 0) {
                return TranscodeResult(false)
            }

            val editState = item.editState
            val crop = editState.crop
            val extraRot90 = if (crop.baseRotation90 != 0) crop.baseRotation90 else item.rotationDegrees
            val totalRot90 = ((origRotation + extraRot90) % 360 + 360) % 360
            val isSwapped = totalRot90 == 90 || totalRot90 == 270
            val uprightW = if (isSwapped) rawH else rawW
            val uprightH = if (isSwapped) rawW else rawH

            val croppedW = (uprightW * crop.cropRect.width).roundToInt().coerceAtLeast(32)
            val croppedH = (uprightH * crop.cropRect.height).roundToInt().coerceAtLeast(32)

            val longestOut = maxOf(croppedW, croppedH)
            val scale = if (longestOut > maxHeightLimit) maxHeightLimit.toFloat() / longestOut.toFloat() else 1f
            val outW = ((croppedW * scale).roundToInt() and 1.inv()).coerceAtLeast(32)
            val outH = ((croppedH * scale).roundToInt() and 1.inv()).coerceAtLeast(32)

            val targetBitrate = when {
                maxHeightLimit >= 1080 -> 4_500_000
                maxHeightLimit >= 720 -> 2_400_000
                else -> 1_300_000
            }

            val encFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, outW, outH).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, targetBitrate)
                setInteger(MediaFormat.KEY_FRAME_RATE, 30)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M && explicitEncoderName == null) {
                    runCatching {
                        setInteger(MediaFormat.KEY_PRIORITY, 0)
                        setInteger(MediaFormat.KEY_OPERATING_RATE, 1000)
                    }
                }
            }

            encoder = if (explicitEncoderName != null) {
                MediaCodec.createByCodecName(explicitEncoderName)
            } else {
                MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            }
            encoder.configure(encFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val inputSurface = encoder.createInputSurface()
            encoder.start()

            eglState = EditorEglInputSurface(inputSurface)
            eglState.makeCurrent()

            val lutBitmap = VideoShaderPipeline.buildCurveLutBitmap(editState)
            gpuSurface = EditorShaderOesTarget(
                editState = editState,
                totalRot90 = totalRot90,
                outW = outW,
                outH = outH,
                lutBitmap = lutBitmap,
                overlayBitmap = overlayBitmap
            )
            lutBitmap.recycle()

            val videoMime = videoFormat.getString(MediaFormat.KEY_MIME) ?: return TranscodeResult(false)
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
                runCatching {
                    videoFormat.setInteger(MediaFormat.KEY_PRIORITY, 0)
                    videoFormat.setInteger(MediaFormat.KEY_OPERATING_RATE, 1000)
                }
            }
            decoder = MediaCodec.createDecoderByType(videoMime)
            decoder.configure(videoFormat, gpuSurface.surface, null, 0)
            decoder.start()

            muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer.setOrientationHint(0)

            val trimStartUs = item.trimStartMs.coerceAtLeast(0L) * 1000L
            val trimEndUs = if (item.trimEndMs > item.trimStartMs + 100L) {
                item.trimEndMs * 1000L
            } else if (totalDurationMs > 0L) {
                totalDurationMs * 1000L
            } else {
                Long.MAX_VALUE
            }
            val safeTrimSpanUs = if (trimEndUs < Long.MAX_VALUE) (trimEndUs - trimStartUs).coerceAtLeast(1L) else (totalDurationMs * 1000L).coerceAtLeast(1L)

            extractor.selectTrack(videoTrackIndex)
            if (trimStartUs > 0L) {
                extractor.seekTo(trimStartUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            }

            var muxVideoTrack = -1
            var muxAudioTrack = -1
            var muxerStarted = false

            var inputDone = false
            var decoderDone = false
            var encoderDone = false
            val decInfo = MediaCodec.BufferInfo()
            val encInfo = MediaCodec.BufferInfo()
            val timeoutUs = 2_000L

            while (!encoderDone) {
                if (Thread.currentThread().isInterrupted) {
                    throw InterruptedException("Transcode interrupted")
                }
                var fed = 0
                while (!inputDone && fed < 4) {
                    val inIdx = decoder.dequeueInputBuffer(if (fed == 0) timeoutUs else 0L)
                    if (inIdx < 0) break
                    fed++
                    val buf = decoder.getInputBuffer(inIdx)
                    val sampleSize = if (buf != null) extractor.readSampleData(buf, 0) else -1
                    val sampleTimeUs = extractor.sampleTime
                    if (sampleSize < 0 || sampleTimeUs > trimEndUs + 250_000L) {
                        decoder.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        decoder.queueInputBuffer(inIdx, 0, sampleSize, sampleTimeUs, 0)
                        extractor.advance()
                    }
                }

                if (!decoderDone) {
                    val outIdx = decoder.dequeueOutputBuffer(decInfo, timeoutUs)
                    if (outIdx >= 0) {
                        val ptsUs = decInfo.presentationTimeUs
                        val isEos = (decInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        val inTrimRange = ptsUs >= trimStartUs && ptsUs <= trimEndUs
                        val doRender = decInfo.size > 0 && inTrimRange
                        decoder.releaseOutputBuffer(outIdx, doRender)
                        if (doRender) {
                            gpuSurface.awaitAndDrawImage()
                            val shiftedPtsNs = (ptsUs - trimStartUs).coerceAtLeast(0L) * 1000L
                            eglState.setPresentationTime(shiftedPtsNs)
                            eglState.swapBuffers()
                            onProgress?.invoke(((ptsUs - trimStartUs).toFloat() / safeTrimSpanUs).coerceIn(0f, 0.94f))
                        }
                        if (isEos || ptsUs > trimEndUs) {
                            decoderDone = true
                            encoder.signalEndOfInputStream()
                        }
                    }
                }

                var drainedOnce = false
                while (true) {
                    val encIdx = encoder.dequeueOutputBuffer(encInfo, if (!drainedOnce) timeoutUs else 0L)
                    drainedOnce = true
                    if (encIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                        break
                    } else if (encIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        if (muxerStarted) break
                        muxVideoTrack = muxer.addTrack(encoder.outputFormat)
                        if (audioTrackIndex >= 0 && audioFormat != null) {
                            muxAudioTrack = runCatching { muxer.addTrack(audioFormat) }.getOrDefault(-1)
                        }
                        muxer.start()
                        muxerStarted = true
                    } else if (encIdx >= 0) {
                        val encodedBuf = encoder.getOutputBuffer(encIdx)
                        if ((encInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 &&
                            encInfo.size > 0 && muxerStarted && encodedBuf != null
                        ) {
                            encodedBuf.position(encInfo.offset)
                            encodedBuf.limit(encInfo.offset + encInfo.size)
                            muxer.writeSampleData(muxVideoTrack, encodedBuf, encInfo)
                        }
                        encoder.releaseOutputBuffer(encIdx, false)
                        if ((encInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            encoderDone = true
                            break
                        }
                    }
                }
            }

            if (muxerStarted && muxAudioTrack >= 0 && audioTrackIndex >= 0) {
                extractor.unselectTrack(videoTrackIndex)
                extractor.selectTrack(audioTrackIndex)
                if (trimStartUs > 0L) {
                    extractor.seekTo(trimStartUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                } else {
                    extractor.seekTo(0L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                }
                val audioBuf = ByteBuffer.allocate(512 * 1024)
                val audioInfo = MediaCodec.BufferInfo()
                while (true) {
                    audioInfo.offset = 0
                    audioInfo.size = extractor.readSampleData(audioBuf, 0)
                    if (audioInfo.size < 0) break
                    val sampleTimeUs = extractor.sampleTime
                    if (sampleTimeUs > trimEndUs) break
                    if (sampleTimeUs >= trimStartUs) {
                        audioInfo.presentationTimeUs = (sampleTimeUs - trimStartUs).coerceAtLeast(0L)
                        audioInfo.flags = extractor.sampleFlags
                        muxer.writeSampleData(muxAudioTrack, audioBuf, audioInfo)
                    }
                    extractor.advance()
                }
            }

            onProgress?.invoke(1f)
            val ok = muxerStarted && outFile.exists() && outFile.length() > 0L
            TranscodeResult(success = ok, width = outW, height = outH)
        } catch (_: Throwable) {
            runCatching { if (outFile.exists()) outFile.delete() }
            TranscodeResult(false)
        } finally {
            runCatching { decoder?.stop(); decoder?.release() }
            runCatching { encoder?.stop(); encoder?.release() }
            runCatching { muxer?.stop(); muxer?.release() }
            runCatching { gpuSurface?.release() }
            runCatching { eglState?.release() }
            runCatching { extractor.release() }
        }
    }
}

private class EditorEglInputSurface(private val surface: Surface) {
    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE

    init {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        EGL14.eglInitialize(eglDisplay, version, 0, version, 1)
        val attribList = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            0x3142, 1, // EGL_RECORDABLE_ANDROID
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        EGL14.eglChooseConfig(eglDisplay, attribList, 0, configs, 0, configs.size, numConfigs, 0)
        val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
        eglContext = EGL14.eglCreateContext(eglDisplay, configs[0], EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
        val surfaceAttribs = intArrayOf(EGL14.EGL_NONE)
        eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, configs[0], surface, surfaceAttribs, 0)
    }

    fun makeCurrent() {
        EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)
    }

    fun swapBuffers(): Boolean = EGL14.eglSwapBuffers(eglDisplay, eglSurface)

    fun setPresentationTime(nsecs: Long) {
        EGLExt.eglPresentationTimeANDROID(eglDisplay, eglSurface, nsecs)
    }

    fun release() {
        if (eglDisplay !== EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(eglDisplay, eglSurface)
            EGL14.eglDestroyContext(eglDisplay, eglContext)
            EGL14.eglReleaseThread()
            EGL14.eglTerminate(eglDisplay)
        }
        surface.release()
        eglDisplay = EGL14.EGL_NO_DISPLAY
        eglContext = EGL14.EGL_NO_CONTEXT
        eglSurface = EGL14.EGL_NO_SURFACE
    }
}

private class EditorShaderOesTarget(
    private val editState: PhotoEditState,
    private val totalRot90: Int,
    private val outW: Int,
    private val outH: Int,
    lutBitmap: Bitmap,
    overlayBitmap: Bitmap?
) : SurfaceTexture.OnFrameAvailableListener {

    private val pipeline = VideoShaderPipeline(lutBitmap = lutBitmap, overlayBitmap = overlayBitmap)
    private val surfaceTexture = SurfaceTexture(pipeline.videoTexId)
    val surface: Surface = Surface(surfaceTexture)
    private val frameSyncObject = Object()
    private var frameAvailable = false
    private val stMatrix = FloatArray(16)

    init {
        surfaceTexture.setOnFrameAvailableListener(this)
    }

    override fun onFrameAvailable(st: SurfaceTexture?) {
        synchronized(frameSyncObject) {
            frameAvailable = true
            frameSyncObject.notifyAll()
        }
    }

    fun awaitAndDrawImage() {
        synchronized(frameSyncObject) {
            while (!frameAvailable) {
                frameSyncObject.wait(2500L)
                if (!frameAvailable) break
            }
            frameAvailable = false
        }
        surfaceTexture.updateTexImage()
        surfaceTexture.getTransformMatrix(stMatrix)
        pipeline.draw(
            stMatrix = stMatrix,
            editState = editState,
            totalRot90 = totalRot90,
            outW = outW,
            outH = outH,
            applyCropAndTransform = true,
            finishSync = true
        )
    }

    fun release() {
        surface.release()
        surfaceTexture.release()
        pipeline.release()
    }
}
