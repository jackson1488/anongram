package com.anongram.app.features.chats.mediaeditor.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLUtils
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import android.view.TextureView
import com.anongram.app.features.chats.mediaeditor.model.BlurMode
import com.anongram.app.features.chats.mediaeditor.model.CurveChannel
import com.anongram.app.features.chats.mediaeditor.model.PhotoEditState
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/**
 * Единый OpenGL ES 2.0 GPU-шейдерный конвейер для видеоредактора:
 * - используется как в [VideoEditTranscoder] (физическое запекание каждого кадра в .mp4),
 *   так и в [LiveGpuVideoTextureView] (живой 60 FPS предпросмотр без цветных фейковых оверлеев);
 * - выполняет на GPU: кроп, поворот на 90°, выравнивание, зеркало, 12 ползунков цветокоррекции,
 *   LUT 256×1 тоновых кривых (ALL/R/G/B), радиальный/линейный блюр «Капля» и слой рисунков/текста.
 */
internal class VideoShaderPipeline(
    lutBitmap: Bitmap,
    overlayBitmap: Bitmap? = null
) {
    val videoTexId: Int
    private val lutTexId: Int
    private val overlayTexId: Int
    private var hasOverlay: Boolean = overlayBitmap != null

    private val program: Int
    private val vertexBuffer: FloatBuffer

    private val posHandle: Int
    private val texHandle: Int
    private val stMatrixHandle: Int

    private val videoTexUniform: Int
    private val lutTexUniform: Int
    private val overlayTexUniform: Int
    private val hasOverlayUniform: Int
    private val cropRectUniform: Int
    private val rot90Uniform: Int
    private val mirrorUniform: Int
    private val straightenCosSinZoomUniform: Int
    private val expContrastSatWarmthUniform: Int
    private val fadeHiShadVigUniform: Int
    private val sharpenGrainUniform: Int
    private val blurParamsUniform: Int
    private val blurModeAngleUniform: Int
    private val texelSizeUniform: Int
    private val hasCurvesUniform: Int

    init {
        val textures = IntArray(3)
        GLES20.glGenTextures(3, textures, 0)
        videoTexId = textures[0]
        lutTexId = textures[1]
        overlayTexId = textures[2]

        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, videoTexId)
        GLES20.glTexParameterf(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR.toFloat())
        GLES20.glTexParameterf(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR.toFloat())
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, lutTexId)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, lutBitmap, 0)

        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, overlayTexId)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        if (overlayBitmap != null) {
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, overlayBitmap, 0)
        } else {
            val empty = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, empty, 0)
            empty.recycle()
        }

        val quad = floatArrayOf(
            -1f, -1f, 0f, 0f, 1f,
             1f, -1f, 0f, 1f, 1f,
            -1f,  1f, 0f, 0f, 0f,
             1f,  1f, 0f, 1f, 0f
        )
        vertexBuffer = ByteBuffer.allocateDirect(quad.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply { put(quad); position(0) }

        val vs = compileShader(GLES20.GL_VERTEX_SHADER, VERTEX_SHADER)
        val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, FRAGMENT_SHADER)
        program = GLES20.glCreateProgram().also {
            GLES20.glAttachShader(it, vs)
            GLES20.glAttachShader(it, fs)
            GLES20.glLinkProgram(it)
            GLES20.glDeleteShader(vs)
            GLES20.glDeleteShader(fs)
        }

        posHandle = GLES20.glGetAttribLocation(program, "aPosition")
        texHandle = GLES20.glGetAttribLocation(program, "aDisplayUv")
        stMatrixHandle = GLES20.glGetUniformLocation(program, "uSTMatrix")

        videoTexUniform = GLES20.glGetUniformLocation(program, "sVideoTex")
        lutTexUniform = GLES20.glGetUniformLocation(program, "sCurveLut")
        overlayTexUniform = GLES20.glGetUniformLocation(program, "sOverlayTex")
        hasOverlayUniform = GLES20.glGetUniformLocation(program, "uHasOverlay")
        cropRectUniform = GLES20.glGetUniformLocation(program, "uCropRect")
        rot90Uniform = GLES20.glGetUniformLocation(program, "uRot90")
        mirrorUniform = GLES20.glGetUniformLocation(program, "uMirror")
        straightenCosSinZoomUniform = GLES20.glGetUniformLocation(program, "uStraighten")
        expContrastSatWarmthUniform = GLES20.glGetUniformLocation(program, "uAdj1")
        fadeHiShadVigUniform = GLES20.glGetUniformLocation(program, "uAdj2")
        sharpenGrainUniform = GLES20.glGetUniformLocation(program, "uAdj3")
        blurParamsUniform = GLES20.glGetUniformLocation(program, "uBlurParams")
        blurModeAngleUniform = GLES20.glGetUniformLocation(program, "uBlurModeAngle")
        texelSizeUniform = GLES20.glGetUniformLocation(program, "uTexelSize")
        hasCurvesUniform = GLES20.glGetUniformLocation(program, "uHasCurves")
    }

    fun updateCurveLut(state: PhotoEditState) {
        val lutBmp = buildCurveLutBitmap(state)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, lutTexId)
        GLUtils.texSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, lutBmp)
        lutBmp.recycle()
    }

    fun draw(
        stMatrix: FloatArray,
        editState: PhotoEditState,
        totalRot90: Int,
        outW: Int,
        outH: Int,
        applyCropAndTransform: Boolean = true,
        finishSync: Boolean = true
    ) {
        if (outW <= 0 || outH <= 0) return
        GLES20.glViewport(0, 0, outW, outH)
        GLES20.glUseProgram(program)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, videoTexId)
        GLES20.glUniform1i(videoTexUniform, 0)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, lutTexId)
        GLES20.glUniform1i(lutTexUniform, 1)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE2)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, overlayTexId)
        GLES20.glUniform1i(overlayTexUniform, 2)
        GLES20.glUniform1f(hasOverlayUniform, if (hasOverlay) 1f else 0f)

        val crop = editState.crop
        if (applyCropAndTransform) {
            GLES20.glUniform4f(
                cropRectUniform,
                crop.cropRect.left,
                crop.cropRect.top,
                crop.cropRect.width,
                crop.cropRect.height
            )
        } else {
            GLES20.glUniform4f(cropRectUniform, 0f, 0f, 1f, 1f)
        }
        GLES20.glUniform1f(rot90Uniform, totalRot90.toFloat())
        GLES20.glUniform1f(mirrorUniform, if (crop.mirrorHorizontal) 1f else 0f)

        val strRad = Math.toRadians(crop.straightenDegrees.toDouble())
        val absRad = abs(strRad)
        val aspect = (outW.toFloat() / outH.toFloat()).coerceIn(0.25f, 4f)
        val zoom = if (abs(crop.straightenDegrees) > 0.05f) {
            (cos(absRad) + sin(absRad) * maxOf(aspect, 1f / aspect)).toFloat().coerceIn(1f, 2f)
        } else 1f
        GLES20.glUniform3f(
            straightenCosSinZoomUniform,
            cos(strRad).toFloat(),
            sin(strRad).toFloat(),
            zoom
        )

        val adj = editState.adjustments
        val expFactor = 2f.pow(adj.exposure * 1.4f)
        val enhanceContrast = 1f + adj.contrast * 0.65f + adj.enhance * 0.25f
        val satFactor = (1f + adj.saturation + adj.enhance * 0.2f).coerceIn(0f, 2.2f)
        val warmthShift = adj.warmth * (28f / 255f)
        GLES20.glUniform4f(expContrastSatWarmthUniform, expFactor, enhanceContrast, satFactor, warmthShift)

        GLES20.glUniform4f(
            fadeHiShadVigUniform,
            adj.fade,
            adj.highlights * 0.45f,
            adj.shadows * 0.45f,
            adj.vignette
        )
        GLES20.glUniform2f(sharpenGrainUniform, adj.sharpen, adj.grain)

        val blur = editState.blur
        val blurModeF = when (blur.mode) {
            BlurMode.OFF -> 0f
            BlurMode.RADIAL -> 1f
            BlurMode.LINEAR -> 2f
        }
        val blurRad = Math.toRadians(blur.angleDegrees.toDouble())
        GLES20.glUniform4f(blurParamsUniform, blur.centerX, blur.centerY, blur.radius, blur.intensity)
        GLES20.glUniform3f(blurModeAngleUniform, blurModeF, cos(blurRad).toFloat(), sin(blurRad).toFloat())
        GLES20.glUniform2f(
            texelSizeUniform,
            1f / outW.toFloat().coerceAtLeast(1f),
            1f / outH.toFloat().coerceAtLeast(1f)
        )
        GLES20.glUniform1f(hasCurvesUniform, if (editState.curves.isModified) 1f else 0f)
        GLES20.glUniformMatrix4fv(stMatrixHandle, 1, false, stMatrix, 0)

        vertexBuffer.position(0)
        GLES20.glVertexAttribPointer(posHandle, 3, GLES20.GL_FLOAT, false, 20, vertexBuffer)
        GLES20.glEnableVertexAttribArray(posHandle)

        vertexBuffer.position(3)
        GLES20.glVertexAttribPointer(texHandle, 2, GLES20.GL_FLOAT, false, 20, vertexBuffer)
        GLES20.glEnableVertexAttribArray(texHandle)

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        if (finishSync) GLES20.glFinish()
    }

    fun release() {
        GLES20.glDeleteProgram(program)
        GLES20.glDeleteTextures(3, intArrayOf(videoTexId, lutTexId, overlayTexId), 0)
    }

    private fun compileShader(type: Int, src: String): Int =
        GLES20.glCreateShader(type).also {
            GLES20.glShaderSource(it, src)
            GLES20.glCompileShader(it)
        }

    companion object {
        fun buildCurveLutBitmap(state: PhotoEditState): Bitmap {
            val curves = state.curves
            val allLut = PhotoFilterEngine.buildCurveLut(curves.pointsFor(CurveChannel.ALL))
            val rLut = PhotoFilterEngine.buildCurveLut(curves.pointsFor(CurveChannel.RED))
            val gLut = PhotoFilterEngine.buildCurveLut(curves.pointsFor(CurveChannel.GREEN))
            val bLut = PhotoFilterEngine.buildCurveLut(curves.pointsFor(CurveChannel.BLUE))
            val pixels = IntArray(256)
            for (i in 0..255) {
                val r = allLut[rLut[i]]
                val g = allLut[gLut[i]]
                val b = allLut[bLut[i]]
                pixels[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
            return Bitmap.createBitmap(256, 1, Bitmap.Config.ARGB_8888).apply {
                setPixels(pixels, 0, 256, 0, 0, 256, 1)
            }
        }

        private const val VERTEX_SHADER = """
            attribute vec4 aPosition;
            attribute vec2 aDisplayUv;
            varying vec2 vDisplayUv;
            void main() {
                gl_Position = aPosition;
                vDisplayUv = aDisplayUv;
            }
        """

        private const val FRAGMENT_SHADER = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vDisplayUv;
            uniform samplerExternalOES sVideoTex;
            uniform sampler2D sCurveLut;
            uniform sampler2D sOverlayTex;
            uniform float uHasOverlay;
            uniform mat4 uSTMatrix;
            uniform vec4 uCropRect;
            uniform float uRot90;
            uniform float uMirror;
            uniform vec3 uStraighten;
            uniform vec4 uAdj1;
            uniform vec4 uAdj2;
            uniform vec2 uAdj3;
            uniform vec4 uBlurParams;
            uniform vec3 uBlurModeAngle;
            uniform vec2 uTexelSize;
            uniform float uHasCurves;

            vec2 mapDisplayToRawStUv(vec2 dispUv) {
                vec2 fullUv = vec2(
                    uCropRect.x + dispUv.x * uCropRect.z,
                    uCropRect.y + dispUv.y * uCropRect.w
                );
                if (uMirror > 0.5) {
                    fullUv.x = 1.0 - fullUv.x;
                }
                vec2 centered = fullUv - vec2(0.5);
                centered /= max(uStraighten.z, 0.001);
                vec2 rotUv = vec2(
                    centered.x * uStraighten.x + centered.y * uStraighten.y,
                    -centered.x * uStraighten.y + centered.y * uStraighten.x
                ) + vec2(0.5);
                rotUv = clamp(rotUv, 0.0, 1.0);

                vec2 rawUv = rotUv;
                if (uRot90 > 85.0 && uRot90 < 95.0) {
                    rawUv = vec2(rotUv.y, 1.0 - rotUv.x);
                } else if (uRot90 > 175.0 && uRot90 < 185.0) {
                    rawUv = vec2(1.0 - rotUv.x, 1.0 - rotUv.y);
                } else if (uRot90 > 265.0 && uRot90 < 275.0) {
                    rawUv = vec2(1.0 - rotUv.y, rotUv.x);
                }
                vec4 stCoord = uSTMatrix * vec4(rawUv.x, 1.0 - rawUv.y, 0.0, 1.0);
                return stCoord.xy;
            }

            void main() {
                vec2 sampleUv = mapDisplayToRawStUv(vDisplayUv);
                vec3 col = texture2D(sVideoTex, sampleUv).rgb;

                if (uBlurModeAngle.x > 0.5 && uBlurParams.w > 0.02) {
                    vec2 diff = vDisplayUv - uBlurParams.xy;
                    float dist = 0.0;
                    if (uBlurModeAngle.x < 1.5) {
                        dist = length(diff);
                    } else {
                        dist = abs(-diff.x * uBlurModeAngle.z + diff.y * uBlurModeAngle.y);
                    }
                    float focusR = max(uBlurParams.z, 0.04);
                    float feather = max(focusR * 0.45, 0.05);
                    float blurT = clamp((dist - focusR) / feather, 0.0, 1.0) * uBlurParams.w;
                    if (blurT > 0.01) {
                        float stepScale = 2.0 + uBlurParams.w * 4.5;
                        vec2 d = uTexelSize * stepScale;
                        vec3 acc = col;
                        acc += texture2D(sVideoTex, mapDisplayToRawStUv(clamp(vDisplayUv + vec2(d.x, 0.0), 0.0, 1.0))).rgb;
                        acc += texture2D(sVideoTex, mapDisplayToRawStUv(clamp(vDisplayUv - vec2(d.x, 0.0), 0.0, 1.0))).rgb;
                        acc += texture2D(sVideoTex, mapDisplayToRawStUv(clamp(vDisplayUv + vec2(0.0, d.y), 0.0, 1.0))).rgb;
                        acc += texture2D(sVideoTex, mapDisplayToRawStUv(clamp(vDisplayUv - vec2(0.0, d.y), 0.0, 1.0))).rgb;
                        acc += texture2D(sVideoTex, mapDisplayToRawStUv(clamp(vDisplayUv + vec2(d.x, d.y), 0.0, 1.0))).rgb;
                        acc += texture2D(sVideoTex, mapDisplayToRawStUv(clamp(vDisplayUv + vec2(-d.x, d.y), 0.0, 1.0))).rgb;
                        acc += texture2D(sVideoTex, mapDisplayToRawStUv(clamp(vDisplayUv + vec2(d.x, -d.y), 0.0, 1.0))).rgb;
                        acc += texture2D(sVideoTex, mapDisplayToRawStUv(clamp(vDisplayUv - vec2(d.x, d.y), 0.0, 1.0))).rgb;
                        vec3 blurred = acc / 9.0;
                        col = mix(col, blurred, blurT);
                    }
                }

                if (uAdj3.x > 0.02) {
                    vec2 sd = uTexelSize * 1.2;
                    vec3 n = texture2D(sVideoTex, mapDisplayToRawStUv(clamp(vDisplayUv + vec2(0.0, -sd.y), 0.0, 1.0))).rgb;
                    vec3 s = texture2D(sVideoTex, mapDisplayToRawStUv(clamp(vDisplayUv + vec2(0.0, sd.y), 0.0, 1.0))).rgb;
                    vec3 e = texture2D(sVideoTex, mapDisplayToRawStUv(clamp(vDisplayUv + vec2(sd.x, 0.0), 0.0, 1.0))).rgb;
                    vec3 w = texture2D(sVideoTex, mapDisplayToRawStUv(clamp(vDisplayUv + vec2(-sd.x, 0.0), 0.0, 1.0))).rgb;
                    vec3 avg = (n + s + e + w) * 0.25;
                    col = col + (col - avg) * (uAdj3.x * 1.1);
                }

                col *= uAdj1.x;

                float lum = dot(col, vec3(0.299, 0.587, 0.114));
                if (abs(uAdj2.z) > 0.005) {
                    float sw = pow(clamp(1.0 - lum, 0.0, 1.0), 2.0);
                    col += uAdj2.z * sw * 0.47;
                }
                if (abs(uAdj2.y) > 0.005) {
                    float hw = pow(clamp(lum, 0.0, 1.0), 2.0);
                    col += uAdj2.y * hw * 0.47;
                }

                col = (col - 0.5) * uAdj1.y + 0.5;
                col.r += uAdj1.w;
                col.b -= uAdj1.w;

                if (uAdj2.x > 0.01) {
                    col = col * (1.0 - uAdj2.x * 0.12) + uAdj2.x * (36.0 / 255.0);
                }

                float gray = dot(col, vec3(0.299, 0.587, 0.114));
                col = mix(vec3(gray), col, uAdj1.z);
                col = clamp(col, 0.0, 1.0);

                if (uHasCurves > 0.5) {
                    col.r = texture2D(sCurveLut, vec2(col.r, 0.5)).r;
                    col.g = texture2D(sCurveLut, vec2(col.g, 0.5)).g;
                    col.b = texture2D(sCurveLut, vec2(col.b, 0.5)).b;
                }

                if (uAdj2.w > 0.01) {
                    vec2 vd = (vDisplayUv - vec2(0.5)) * 1.4142;
                    float distSq = dot(vd, vd);
                    float vig = clamp(1.0 - uAdj2.w * 0.85 * distSq, 0.15, 1.0);
                    col *= vig;
                }

                if (uAdj3.y > 0.01) {
                    float noise = fract(sin(dot(vDisplayUv, vec2(12.9898, 78.233))) * 43758.5453) - 0.5;
                    col = clamp(col + noise * uAdj3.y * 0.16, 0.0, 1.0);
                }

                if (uHasOverlay > 0.5) {
                    vec4 ov = texture2D(sOverlayTex, vDisplayUv);
                    col = mix(col, ov.rgb, ov.a);
                }

                gl_FragColor = vec4(clamp(col, 0.0, 1.0), 1.0);
            }
        """
    }
}

/**
 * Полноэкранный OpenGL предпросмотр видео в редакторе без цветных фейковых оверлеев:
 * применяет все правки [PhotoEditState] на GPU в реальном времени (включая состояние паузы).
 */
internal class LiveGpuVideoTextureView(context: Context) : TextureView(context) {

    @Volatile
    private var editState: PhotoEditState = PhotoEditState()

    @Volatile
    private var showCroppedViewport: Boolean = true

    @Volatile
    private var surfaceW: Int = 0

    @Volatile
    private var surfaceH: Int = 0

    private var glThread: HandlerThread? = null
    private var glHandler: Handler? = null

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var eglWindowSurface: Surface? = null
    private var pipeline: VideoShaderPipeline? = null
    private var videoSt: SurfaceTexture? = null
    private var videoSurface: Surface? = null
    private var hasNewFrame = false
    private val stMatrix = FloatArray(16).also { android.opengl.Matrix.setIdentityM(it, 0) }
    private var lastCurvesRef: Any? = null

    private var activePlayer: MediaPlayer? = null
    private var currentUri: android.net.Uri? = null
    private var onPreparedCb: ((MediaPlayer) -> Unit)? = null
    private var pendingMuted: Boolean = false
    private var pendingPlaying: Boolean = false
    private var pendingTrimStartMs: Long = 0L

    init {
        isOpaque = true
        surfaceTextureListener = object : SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                surfaceW = width
                surfaceH = height
                startGlRenderer(st)
            }

            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
                surfaceW = width
                surfaceH = height
                glHandler?.post { drawCurrentFrame() }
            }

            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                stopGlRenderer()
                return true
            }

            override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
        }
    }

    fun updateState(
        state: PhotoEditState,
        croppedViewport: Boolean,
        isMuted: Boolean,
        isPlaying: Boolean
    ) {
        val prevCurves = editState.curves
        editState = state
        showCroppedViewport = croppedViewport
        pendingMuted = isMuted
        pendingPlaying = isPlaying
        runCatching {
            val vol = if (isMuted) 0f else 1f
            activePlayer?.setVolume(vol, vol)
            if (isPlaying) {
                if (activePlayer?.isPlaying == false) activePlayer?.start()
            } else {
                if (activePlayer?.isPlaying == true) activePlayer?.pause()
            }
        }
        glHandler?.post {
            if (prevCurves != state.curves || lastCurvesRef !== state.curves) {
                lastCurvesRef = state.curves
                pipeline?.updateCurveLut(state)
            }
            drawCurrentFrame()
        }
    }

    fun attachVideo(
        uri: android.net.Uri,
        initialTrimStartMs: Long,
        muted: Boolean,
        playing: Boolean,
        onPrepared: (MediaPlayer) -> Unit
    ) {
        onPreparedCb = onPrepared
        pendingMuted = muted
        pendingPlaying = playing
        pendingTrimStartMs = initialTrimStartMs
        if (currentUri == uri && activePlayer != null) return
        currentUri = uri
        preparePlayerIfSurfaceReady()
    }

    fun seekToMs(ms: Long) {
        runCatching {
            activePlayer?.seekTo(ms.coerceAtLeast(0L).toInt())
        }
    }

    fun currentPositionMs(): Long = runCatching { activePlayer?.currentPosition?.toLong() ?: 0L }.getOrDefault(0L)

    fun releaseAll() {
        runCatching {
            activePlayer?.stop()
            activePlayer?.release()
        }
        activePlayer = null
        stopGlRenderer()
    }

    private fun preparePlayerIfSurfaceReady() {
        val vSurf = videoSurface ?: return
        val uri = currentUri ?: return
        runCatching {
            activePlayer?.stop()
            activePlayer?.release()
        }
        val mp = MediaPlayer()
        activePlayer = mp
        runCatching {
            mp.setDataSource(context, uri)
            mp.setSurface(vSurf)
            mp.isLooping = true
            mp.setOnPreparedListener { prepared ->
                val vol = if (pendingMuted) 0f else 1f
                prepared.setVolume(vol, vol)
                val targetSeekMs = pendingTrimStartMs.coerceAtLeast(0L)
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                    runCatching { prepared.seekTo(targetSeekMs, MediaPlayer.SEEK_CLOSEST) }
                } else {
                    runCatching { prepared.seekTo(targetSeekMs.toInt()) }
                }
                if (pendingPlaying) {
                    prepared.start()
                } else {
                    runCatching { prepared.pause() }
                }
                post { onPreparedCb?.invoke(prepared) }
                glHandler?.post { drawCurrentFrame() }
            }
            mp.setOnSeekCompleteListener {
                glHandler?.post { drawCurrentFrame() }
            }
            mp.prepareAsync()
        }.onFailure {
            runCatching { mp.release() }
            if (activePlayer === mp) activePlayer = null
        }
    }

    private fun startGlRenderer(displaySt: SurfaceTexture) {
        if (glThread != null) return
        val ht = HandlerThread("AnonEditorGpuPreview").apply { start() }
        glThread = ht
        val h = Handler(ht.looper)
        glHandler = h
        h.post {
            initEgl(displaySt)
            val lut = VideoShaderPipeline.buildCurveLutBitmap(editState)
            val pipe = VideoShaderPipeline(lutBitmap = lut, overlayBitmap = null)
            lut.recycle()
            pipeline = pipe
            lastCurvesRef = editState.curves

            val st = SurfaceTexture(pipe.videoTexId)
            st.setOnFrameAvailableListener({
                h.post {
                    hasNewFrame = true
                    drawCurrentFrame()
                }
            }, h)
            videoSt = st
            videoSurface = Surface(st)
            post { preparePlayerIfSurfaceReady() }
        }
    }

    private fun initEgl(displaySt: SurfaceTexture) {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val ver = IntArray(2)
        EGL14.eglInitialize(eglDisplay, ver, 0, ver, 1)
        val cfgAttrs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_NONE
        )
        val cfgs = arrayOfNulls<EGLConfig>(1)
        val num = IntArray(1)
        EGL14.eglChooseConfig(eglDisplay, cfgAttrs, 0, cfgs, 0, 1, num, 0)
        val ctxAttrs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
        eglContext = EGL14.eglCreateContext(eglDisplay, cfgs[0], EGL14.EGL_NO_CONTEXT, ctxAttrs, 0)
        val winSurf = Surface(displaySt)
        eglWindowSurface = winSurf
        eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, cfgs[0], winSurf, intArrayOf(EGL14.EGL_NONE), 0)
        EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)
    }

    private fun drawCurrentFrame() {
        val pipe = pipeline ?: return
        val st = videoSt ?: return
        if (eglDisplay === EGL14.EGL_NO_DISPLAY || eglSurface === EGL14.EGL_NO_SURFACE) return
        if (hasNewFrame) {
            hasNewFrame = false
            runCatching {
                st.updateTexImage()
                st.getTransformMatrix(stMatrix)
            }
        }
        val w = surfaceW.coerceAtLeast(1)
        val h = surfaceH.coerceAtLeast(1)
        val rot = if (showCroppedViewport) editState.crop.baseRotation90 else 0
        pipe.draw(
            stMatrix = stMatrix,
            editState = editState,
            totalRot90 = rot,
            outW = w,
            outH = h,
            applyCropAndTransform = showCroppedViewport,
            finishSync = false
        )
        EGL14.eglSwapBuffers(eglDisplay, eglSurface)
    }

    private fun stopGlRenderer() {
        val h = glHandler
        val ht = glThread
        glHandler = null
        glThread = null
        if (h != null && ht != null) {
            h.post {
                runCatching { videoSurface?.release() }
                videoSurface = null
                runCatching { videoSt?.release() }
                videoSt = null
                runCatching { pipeline?.release() }
                pipeline = null
                if (eglDisplay !== EGL14.EGL_NO_DISPLAY) {
                    EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                    if (eglSurface !== EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, eglSurface)
                    if (eglContext !== EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(eglDisplay, eglContext)
                    EGL14.eglReleaseThread()
                    EGL14.eglTerminate(eglDisplay)
                }
                eglDisplay = EGL14.EGL_NO_DISPLAY
                eglContext = EGL14.EGL_NO_CONTEXT
                eglSurface = EGL14.EGL_NO_SURFACE
                runCatching { eglWindowSurface?.release() }
                eglWindowSurface = null
                ht.quitSafely()
            }
        }
    }
}
