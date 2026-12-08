package com.anongram.app.features.chats.media.player

import android.content.Context
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import android.view.TextureView
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * OpenGL ES 2.0 `TextureView` для видео-кружков в чате:
 * - рисует кадры `MediaPlayer` с GPU `CenterCrop` прямо в текстурных координатах;
 * - обрезает круг альфа-маской в fragment shader (`alpha = 0` за пределами радиуса),
 *   поэтому квадратные углы физически невозможны ни на одном кадре анимации или смены размера.
 */
internal class CircularVideoGlTextureView(context: Context) : TextureView(context) {

    @Volatile
    private var videoW: Int = 0

    @Volatile
    private var videoH: Int = 0

    @Volatile
    private var viewW: Int = 0

    @Volatile
    private var viewH: Int = 0

    @Volatile
    private var hasRenderedFirstFrame: Boolean = false

    @Volatile
    private var isDestroyed: Boolean = false

    @Volatile
    private var hasPendingFrameToDraw: Boolean = false

    var onVideoSurfaceAvailable: ((SurfaceTexture, Surface) -> Unit)? = null
    var onVideoSurfaceDestroyed: (() -> Unit)? = null
    var onFirstFrameRendered: (() -> Unit)? = null

    private var glThread: HandlerThread? = null
    private var glHandler: Handler? = null

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var eglWindowSurface: Surface? = null

    private var program: Int = 0
    private var oesTexId: Int = 0
    private var videoSt: SurfaceTexture? = null
    private var videoSurface: Surface? = null
    private var hasNewFrame: Boolean = false
    private val stMatrix = FloatArray(16).also { android.opengl.Matrix.setIdentityM(it, 0) }
    private var vertexBuffer: FloatBuffer? = null

    private var posHandle = 0
    private var uvHandle = 0
    private var stMatrixHandle = 0
    private var texUniform = 0
    private var cropScaleUniform = 0

    init {
        isOpaque = false
        surfaceTextureListener = object : SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                isDestroyed = false
                viewW = width
                viewH = height
                startGl(st)
            }

            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
                viewW = width
                viewH = height
                glHandler?.post { drawFrame() }
            }

            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                isDestroyed = true
                onVideoSurfaceDestroyed?.invoke()
                stopGl()
                return true
            }

            override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
        }
    }

    fun updateVideoDimensions(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        if (videoW == w && videoH == h) return
        videoW = w
        videoH = h
        glHandler?.post { drawFrame() }
    }

    private fun startGl(displaySt: SurfaceTexture) {
        if (glThread != null || isDestroyed) return
        val ht = HandlerThread("AnonCircleGl").apply { start() }
        glThread = ht
        val h = Handler(ht.looper)
        glHandler = h
        h.post {
            if (isDestroyed) return@post
            if (!initEgl(displaySt)) return@post
            initGlObjects()
            val st = videoSt
            val surf = videoSurface
            if (st != null && surf != null && !isDestroyed) {
                post { onVideoSurfaceAvailable?.invoke(st, surf) }
            }
        }
    }

    private fun initEgl(displaySt: SurfaceTexture): Boolean {
        val disp = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (disp === EGL14.EGL_NO_DISPLAY) return false
        val ver = IntArray(2)
        if (!EGL14.eglInitialize(disp, ver, 0, ver, 1)) return false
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
        if (!EGL14.eglChooseConfig(disp, cfgAttrs, 0, cfgs, 0, 1, num, 0) || num[0] <= 0 || cfgs[0] == null) {
            return false
        }
        val cfg = cfgs[0]!!
        val ctxAttrs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
        val ctx = EGL14.eglCreateContext(disp, cfg, EGL14.EGL_NO_CONTEXT, ctxAttrs, 0)
        if (ctx === EGL14.EGL_NO_CONTEXT) return false
        val winSurf = Surface(displaySt)
        val eglSurf = EGL14.eglCreateWindowSurface(disp, cfg, winSurf, intArrayOf(EGL14.EGL_NONE), 0)
        if (eglSurf === EGL14.EGL_NO_SURFACE || !EGL14.eglMakeCurrent(disp, eglSurf, eglSurf, ctx)) {
            runCatching { winSurf.release() }
            if (eglSurf !== EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(disp, eglSurf)
            EGL14.eglDestroyContext(disp, ctx)
            return false
        }
        eglDisplay = disp
        eglContext = ctx
        eglWindowSurface = winSurf
        eglSurface = eglSurf
        return true
    }

    private fun initGlObjects() {
        val tex = IntArray(1)
        GLES20.glGenTextures(1, tex, 0)
        oesTexId = tex[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId)
        GLES20.glTexParameterf(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR.toFloat())
        GLES20.glTexParameterf(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR.toFloat())
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

        val quad = floatArrayOf(
            -1f, -1f, 0f, 0f,
             1f, -1f, 1f, 0f,
            -1f,  1f, 0f, 1f,
             1f,  1f, 1f, 1f
        )
        vertexBuffer = ByteBuffer.allocateDirect(quad.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply { put(quad); position(0) }

        val vs = compile(GLES20.GL_VERTEX_SHADER, VERTEX_SHADER)
        val fs = compile(GLES20.GL_FRAGMENT_SHADER, FRAGMENT_SHADER)
        program = GLES20.glCreateProgram().also {
            GLES20.glAttachShader(it, vs)
            GLES20.glAttachShader(it, fs)
            GLES20.glLinkProgram(it)
            GLES20.glDeleteShader(vs)
            GLES20.glDeleteShader(fs)
        }
        posHandle = GLES20.glGetAttribLocation(program, "aPos")
        uvHandle = GLES20.glGetAttribLocation(program, "aUv")
        stMatrixHandle = GLES20.glGetUniformLocation(program, "uSTMatrix")
        texUniform = GLES20.glGetUniformLocation(program, "sVideoTex")
        cropScaleUniform = GLES20.glGetUniformLocation(program, "uCropUvScale")

        val h = glHandler
        val st = SurfaceTexture(oesTexId)
        st.setOnFrameAvailableListener({
            h?.post {
                hasNewFrame = true
                drawFrame()
            }
        }, h)
        videoSt = st
        videoSurface = Surface(st)
    }

    private fun compile(type: Int, src: String): Int =
        GLES20.glCreateShader(type).also {
            GLES20.glShaderSource(it, src)
            GLES20.glCompileShader(it)
        }

    private fun drawFrame() {
        if (isDestroyed) return
        val st = videoSt ?: return
        val vb = vertexBuffer ?: return
        if (eglDisplay === EGL14.EGL_NO_DISPLAY || eglSurface === EGL14.EGL_NO_SURFACE) return

        var updated = false
        if (hasNewFrame) {
            hasNewFrame = false
            runCatching {
                st.updateTexImage()
                st.getTransformMatrix(stMatrix)
                hasPendingFrameToDraw = true
                updated = true
            }
        }

        // Запрашиваем реальные размеры EGLSurface, чтобы при анимации размера не искажался viewport
        val surfW = IntArray(1)
        val surfH = IntArray(1)
        EGL14.eglQuerySurface(eglDisplay, eglSurface, EGL14.EGL_WIDTH, surfW, 0)
        EGL14.eglQuerySurface(eglDisplay, eglSurface, EGL14.EGL_HEIGHT, surfH, 0)
        val w = (if (surfW[0] > 0) surfW[0] else viewW).coerceAtLeast(1)
        val h = (if (surfH[0] > 0) surfH[0] else viewH).coerceAtLeast(1)

        // Не рисуем первый кадр в растянутом 1:1 виде, пока не известны реальные пропорции видео
        if (!hasPendingFrameToDraw || videoW <= 0 || videoH <= 0) {
            GLES20.glViewport(0, 0, w, h)
            GLES20.glClearColor(0f, 0f, 0f, 0f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            if (!isDestroyed) {
                runCatching { EGL14.eglSwapBuffers(eglDisplay, eglSurface) }
            }
            return
        }

        if (!hasRenderedFirstFrame && (updated || hasPendingFrameToDraw)) {
            hasRenderedFirstFrame = true
            post { onFirstFrameRendered?.invoke() }
        }

        GLES20.glViewport(0, 0, w, h)
        GLES20.glClearColor(0f, 0f, 0f, 0f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

        GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId)
        GLES20.glUniform1i(texUniform, 0)
        GLES20.glUniformMatrix4fv(stMatrixHandle, 1, false, stMatrix, 0)

        // CenterCrop внутри круга 1:1 по реальным пропорциям видео (устраняет диагональное растяжение)
        val vw = videoW.toFloat()
        val vh = videoH.toFloat()
        val videoAspect = vw / vh
        val viewAspect = w.toFloat() / h.toFloat()
        val cropUvX: Float
        val cropUvY: Float
        if (videoAspect > viewAspect) {
            cropUvX = (viewAspect / videoAspect).coerceIn(0.1f, 1f)
            cropUvY = 1f
        } else {
            cropUvX = 1f
            cropUvY = (videoAspect / viewAspect).coerceIn(0.1f, 1f)
        }
        GLES20.glUniform2f(cropScaleUniform, cropUvX, cropUvY)

        vb.position(0)
        GLES20.glVertexAttribPointer(posHandle, 2, GLES20.GL_FLOAT, false, 16, vb)
        GLES20.glEnableVertexAttribArray(posHandle)

        vb.position(2)
        GLES20.glVertexAttribPointer(uvHandle, 2, GLES20.GL_FLOAT, false, 16, vb)
        GLES20.glEnableVertexAttribArray(uvHandle)

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        if (!isDestroyed) {
            runCatching { EGL14.eglSwapBuffers(eglDisplay, eglSurface) }
        }
    }

    private fun stopGl() {
        val h = glHandler
        val ht = glThread
        glHandler = null
        glThread = null
        hasRenderedFirstFrame = false
        hasPendingFrameToDraw = false
        if (h != null && ht != null) {
            val done = java.util.concurrent.CountDownLatch(1)
            h.post {
                runCatching { videoSt?.setOnFrameAvailableListener(null) }
                runCatching { videoSurface?.release() }
                videoSurface = null
                runCatching { videoSt?.release() }
                videoSt = null
                if (program != 0) {
                    GLES20.glDeleteProgram(program)
                    program = 0
                }
                if (oesTexId != 0) {
                    GLES20.glDeleteTextures(1, intArrayOf(oesTexId), 0)
                    oesTexId = 0
                }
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
                done.countDown()
                ht.quitSafely()
            }
            runCatching { done.await(120, java.util.concurrent.TimeUnit.MILLISECONDS) }
        }
    }

    companion object {
        private const val VERTEX_SHADER = """
            attribute vec2 aPos;
            attribute vec2 aUv;
            varying vec2 vCircleUv;
            void main() {
                gl_Position = vec4(aPos, 0.0, 1.0);
                vCircleUv = aUv;
            }
        """

        private const val FRAGMENT_SHADER = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vCircleUv;
            uniform samplerExternalOES sVideoTex;
            uniform mat4 uSTMatrix;
            uniform vec2 uCropUvScale;

            void main() {
                float d = distance(vCircleUv, vec2(0.5));
                float alpha = 1.0 - smoothstep(0.493, 0.500, d);
                if (alpha <= 0.002) discard;

                vec2 centered = (vCircleUv - vec2(0.5)) * uCropUvScale + vec2(0.5);
                vec4 stCoord = uSTMatrix * vec4(centered.x, centered.y, 0.0, 1.0);
                vec3 col = texture2D(sVideoTex, stCoord.xy).rgb;
                gl_FragColor = vec4(col * alpha, alpha);
            }
        """
    }
}
