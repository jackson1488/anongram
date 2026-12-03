package com.anongram.app.features.settings.security.ui.components

import android.graphics.SurfaceTexture
import android.opengl.GLES20
import android.view.TextureView
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.anongram.app.core.theme.LocalAnonGramScheme
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.microedition.khronos.egl.EGL10
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.egl.EGLContext
import javax.microedition.khronos.egl.EGLDisplay
import javax.microedition.khronos.egl.EGLSurface
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin

/**
 * Нативный OpenGL ES 2.0 компонент **AnonGram Shield Orb** (порт шейдера `frontend/mockups/orb/anongram_shield.html`):
 * - Классическая форма щита (`shieldRadius` / `shieldMetric`) с живой плазмой внутри;
 * - Двухцветные переливы под каждую тему, контрастный режим Кунг-Фу Инь и Ян для Ч/Б и Б/Ч,
 *   адаптированная под светлый фон цветокоррекция для белых тем и живой спектр для Радуги;
 * - Мгновенная пульс-волна `vReact` при каждом вводе цифры/символа код-пароля.
 */
@Composable
fun ShieldOrbView(
    size: Dp = 140.dp,
    pulseCount: Int = 0,
    errorCount: Int = 0,
    shaderScale: Float = 0.54f,
    fillScreen: Boolean = false,
    modifier: Modifier = Modifier
) {
    val scheme = LocalAnonGramScheme.current
    val palette = remember(scheme) { ShieldOrbPaletteResolver.resolve(scheme) }
    val isInspection = LocalInspectionMode.current

    var lastPulseMs by remember { mutableLongStateOf(0L) }
    var lastErrorMs by remember { mutableLongStateOf(0L) }

    LaunchedEffect(pulseCount) {
        if (pulseCount > 0) {
            lastPulseMs = System.nanoTime() / 1_000_000L
        }
    }
    LaunchedEffect(errorCount) {
        if (errorCount > 0) {
            lastErrorMs = System.nanoTime() / 1_000_000L
        }
    }

    if (isInspection) {
        ShieldOrbCanvasFallback(
            palette = palette,
            size = size,
            modifier = if (fillScreen) modifier.fillMaxSize() else modifier
        )
        return
    }

    val stateRef = remember {
        AtomicReference(
            ShieldOrbRenderState(
                palette = palette,
                lastPulseMs = lastPulseMs,
                lastErrorMs = lastErrorMs,
                shaderScale = shaderScale
            )
        )
    }
    stateRef.set(
        ShieldOrbRenderState(
            palette = palette,
            lastPulseMs = lastPulseMs,
            lastErrorMs = lastErrorMs,
            shaderScale = shaderScale
        )
    )

    Box(
        modifier = if (fillScreen) modifier.fillMaxSize() else modifier.size(size),
        contentAlignment = Alignment.Center
    ) {
        AndroidView(
            factory = { ctx ->
                TextureView(ctx).apply {
                    isOpaque = false
                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                        private var renderThread: ShieldOrbGlThread? = null

                        override fun onSurfaceTextureAvailable(
                            st: SurfaceTexture,
                            width: Int,
                            height: Int
                        ) {
                            renderThread?.stopAndJoin()
                            renderThread = ShieldOrbGlThread(st, width, height, stateRef).also {
                                it.start()
                            }
                        }

                        override fun onSurfaceTextureSizeChanged(
                            st: SurfaceTexture,
                            width: Int,
                            height: Int
                        ) {
                            renderThread?.updateSize(width, height)
                        }

                        override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                            renderThread?.stopAndJoin()
                            renderThread = null
                            return true
                        }

                        override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                    }
                }
            },
            modifier = Modifier.fillMaxSize()
        )
    }
}

private data class ShieldOrbRenderState(
    val palette: ShieldOrbPalette,
    val lastPulseMs: Long,
    val lastErrorMs: Long,
    val shaderScale: Float = 0.54f
)

@Composable
private fun ShieldOrbCanvasFallback(
    palette: ShieldOrbPalette,
    size: Dp,
    modifier: Modifier = Modifier
) {
    val transition = rememberInfiniteTransition(label = "orb_fallback")
    val pulse by transition.animateFloat(
        initialValue = 0.96f,
        targetValue = 1.04f,
        animationSpec = infiniteRepeatable(
            animation = tween(2200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "orb_scale"
    )
    Box(modifier = modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.size(size * pulse)) {
            val w = this.size.width
            val h = this.size.height
            val shieldPath = Path().apply {
                moveTo(w * 0.5f, h * 0.12f)
                cubicTo(w * 0.80f, h * 0.12f, w * 0.86f, h * 0.25f, w * 0.86f, h * 0.45f)
                cubicTo(w * 0.86f, h * 0.69f, w * 0.58f, h * 0.85f, w * 0.5f, h * 0.92f)
                cubicTo(w * 0.42f, h * 0.85f, w * 0.14f, h * 0.69f, w * 0.14f, h * 0.45f)
                cubicTo(w * 0.14f, h * 0.25f, w * 0.20f, h * 0.12f, w * 0.5f, h * 0.12f)
                close()
            }
            drawPath(
                path = shieldPath,
                brush = Brush.linearGradient(listOf(palette.pairPrimary, palette.pairSecondary))
            )
            drawPath(
                path = shieldPath,
                color = palette.pairPrimary.copy(alpha = 0.7f),
                style = Stroke(width = 2.dp.toPx())
            )
        }
    }
}

private class ShieldOrbGlThread(
    private val surfaceTexture: SurfaceTexture,
    initialWidth: Int,
    initialHeight: Int,
    private val stateRef: AtomicReference<ShieldOrbRenderState>
) : Thread("AnonGramShieldOrbGL") {

    private val running = AtomicBoolean(true)

    @Volatile
    private var viewportWidth = initialWidth.coerceAtLeast(1)

    @Volatile
    private var viewportHeight = initialHeight.coerceAtLeast(1)

    fun updateSize(width: Int, height: Int) {
        viewportWidth = width.coerceAtLeast(1)
        viewportHeight = height.coerceAtLeast(1)
    }

    fun stopAndJoin() {
        running.set(false)
        runCatching { join(500) }
    }

    override fun run() {
        val egl = EGLContext.getEGL() as EGL10
        val display: EGLDisplay = egl.eglGetDisplay(EGL10.EGL_DEFAULT_DISPLAY)
        if (display == EGL10.EGL_NO_DISPLAY) return
        val version = IntArray(2)
        if (!egl.eglInitialize(display, version)) return

        val configSpec = intArrayOf(
            EGL10.EGL_RENDERABLE_TYPE, 4, // EGL_OPENGL_ES2_BIT
            EGL10.EGL_RED_SIZE, 8,
            EGL10.EGL_GREEN_SIZE, 8,
            EGL10.EGL_BLUE_SIZE, 8,
            EGL10.EGL_ALPHA_SIZE, 8,
            EGL10.EGL_DEPTH_SIZE, 0,
            EGL10.EGL_STENCIL_SIZE, 0,
            EGL10.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        if (!egl.eglChooseConfig(display, configSpec, configs, 1, numConfigs) || numConfigs[0] <= 0) {
            egl.eglTerminate(display)
            return
        }
        val config = configs[0] ?: run {
            egl.eglTerminate(display)
            return
        }

        val ctxAttribs = intArrayOf(0x3098 /* EGL_CONTEXT_CLIENT_VERSION */, 2, EGL10.EGL_NONE)
        val context: EGLContext = egl.eglCreateContext(display, config, EGL10.EGL_NO_CONTEXT, ctxAttribs)
        val surface: EGLSurface = egl.eglCreateWindowSurface(display, config, surfaceTexture, null)
        if (context == EGL10.EGL_NO_CONTEXT || surface == EGL10.EGL_NO_SURFACE) {
            runCatching { egl.eglDestroySurface(display, surface) }
            runCatching { egl.eglDestroyContext(display, context) }
            egl.eglTerminate(display)
            return
        }

        if (!egl.eglMakeCurrent(display, surface, surface, context)) {
            egl.eglDestroySurface(display, surface)
            egl.eglDestroyContext(display, context)
            egl.eglTerminate(display)
            return
        }

        val program = createProgram(VERTEX_SHADER, FRAGMENT_SHADER)
        if (program == 0) {
            releaseEgl(egl, display, surface, context)
            return
        }

        val quadData = floatArrayOf(
            -1f, -1f, 1f, -1f, -1f, 1f,
            -1f, 1f, 1f, -1f, 1f, 1f
        )
        val vertexBuffer: FloatBuffer = ByteBuffer.allocateDirect(quadData.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply { put(quadData); position(0) }

        val posLoc = GLES20.glGetAttribLocation(program, "a_position")
        val sizeLoc = GLES20.glGetUniformLocation(program, "vScreenSize")
        val timeLoc = GLES20.glGetUniformLocation(program, "vTime")
        val scaleLoc = GLES20.glGetUniformLocation(program, "vScale")
        val bgLoc = GLES20.glGetUniformLocation(program, "vColorBackground")
        val colorLoc = GLES20.glGetUniformLocation(program, "vColor")
        val rotLoc = GLES20.glGetUniformLocation(program, "vRotation")
        val audioLoc = GLES20.glGetUniformLocation(program, "vAudio")
        val reactLoc = GLES20.glGetUniformLocation(program, "vReact")
        val lightModeLoc = GLES20.glGetUniformLocation(program, "uLightMode")
        val monoModeLoc = GLES20.glGetUniformLocation(program, "uMonoMode")
        val errorBoostLoc = GLES20.glGetUniformLocation(program, "uErrorBoost")

        val rotations = floatArrayOf(
            -0.3f, 0.3f, 0.2f,
            -0.3f, -0.3f, -0.2f,
            -0.3f, -0.3f, 0.2f
        )
        val audioArr = FloatArray(3)
        val reactArr = FloatArray(3)

        var orbTime = ((System.nanoTime() / 1_000_000L) % 3600L).toFloat()
        var prevNs = System.nanoTime()
        var lastIdleWaveNs = prevNs

        GLES20.glUseProgram(program)
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glDisable(GLES20.GL_CULL_FACE)

        while (running.get()) {
            val nowNs = System.nanoTime()
            val dtMs = ((nowNs - prevNs) / 1_000_000.0).coerceIn(1.0, 50.0)
            prevNs = nowNs
            val nowMs = nowNs / 1_000_000L
            val tSec = (nowNs / 1_000_000_000.0).toFloat()

            orbTime = ((orbTime + 0.72 * dtMs / 1000.0) % 86400.0).toFloat()

            val renderState = stateRef.get()
            val palette = renderState.palette

            // Периодическая живая волна каждые 4.2с + мгновенная волна при вводе каждой цифры
            if (nowNs - lastIdleWaveNs > 4_200_000_000L) {
                lastIdleWaveNs = nowNs
            }
            val sinceIdleSec = ((nowNs - lastIdleWaveNs) / 1_000_000_000.0).toFloat()
            val sinceTapSec = if (renderState.lastPulseMs > 0L) {
                ((nowMs - renderState.lastPulseMs) / 1000.0f).coerceAtLeast(0f)
            } else 99f
            val sinceErrSec = if (renderState.lastErrorMs > 0L) {
                ((nowMs - renderState.lastErrorMs) / 1000.0f).coerceAtLeast(0f)
            } else 99f

            val tapPulse = sinceTapSec < 0.75f
            val activeSince = if (tapPulse) sinceTapSec else sinceIdleSec
            val pulseScale = if (tapPulse) 0.92f else 0.58f
            reactArr[0] = pulseLayer(activeSince) * pulseScale
            reactArr[1] = pulseLayer(activeSince - 0.09f) * pulseScale
            reactArr[2] = pulseLayer(activeSince - 0.15f) * pulseScale

            val errorBoost = if (sinceErrSec < 0.70f) {
                sin((sinceErrSec / 0.70f) * PI).toFloat().coerceAtLeast(0f)
            } else 0f

            val tapEnergy = if (tapPulse) (1f - sinceTapSec / 0.75f) * 0.35f else 0f
            audioArr[0] = 0.45f + 0.35f * sin(tSec * 1.6f).pow(2) + tapEnergy
            audioArr[1] = 0.25f + 0.25f * sin(tSec * 2.1f + 1.4f).pow(2) + tapEnergy * 0.8f
            audioArr[2] = 0.15f + 0.22f * sin(tSec * 3.4f + 2.1f).pow(2) + tapEnergy * 0.6f

            val colors = ShieldOrbPaletteResolver.computeAnimatedColors(palette, tSec)
            val w = viewportWidth
            val h = viewportHeight

            GLES20.glViewport(0, 0, w, h)
            GLES20.glClearColor(0f, 0f, 0f, 0f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

            GLES20.glUseProgram(program)
            GLES20.glEnableVertexAttribArray(posLoc)
            GLES20.glVertexAttribPointer(posLoc, 2, GLES20.GL_FLOAT, false, 0, vertexBuffer)

            GLES20.glUniform2f(sizeLoc, w.toFloat(), h.toFloat())
            GLES20.glUniform1f(timeLoc, orbTime)
            GLES20.glUniform1f(scaleLoc, renderState.shaderScale)
            val bg = palette.backgroundColor
            GLES20.glUniform3f(bgLoc, bg.red, bg.green, bg.blue)
            GLES20.glUniform3fv(colorLoc, 6, colors, 0)
            GLES20.glUniform3fv(rotLoc, 3, rotations, 0)
            GLES20.glUniform1fv(audioLoc, 3, audioArr, 0)
            GLES20.glUniform1fv(reactLoc, 3, reactArr, 0)
            GLES20.glUniform1f(lightModeLoc, if (palette.isLight) 1f else 0f)
            GLES20.glUniform1f(monoModeLoc, if (palette.isMonochromeYinYang) 1f else 0f)
            GLES20.glUniform1f(errorBoostLoc, errorBoost)

            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, 6)
            egl.eglSwapBuffers(display, surface)

            runCatching { sleep(14) }
        }

        GLES20.glDeleteProgram(program)
        releaseEgl(egl, display, surface, context)
    }

    private fun pulseLayer(d: Float): Float =
        if (d in 0f..0.85f) sin((d / 0.85f) * PI).toFloat() * 0.7f else 0f

    private fun releaseEgl(
        egl: EGL10,
        display: EGLDisplay,
        surface: EGLSurface,
        context: EGLContext
    ) {
        runCatching {
            egl.eglMakeCurrent(display, EGL10.EGL_NO_SURFACE, EGL10.EGL_NO_SURFACE, EGL10.EGL_NO_CONTEXT)
            egl.eglDestroySurface(display, surface)
            egl.eglDestroyContext(display, context)
            egl.eglTerminate(display)
        }
    }

    private fun compileShader(type: Int, src: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, src)
        GLES20.glCompileShader(shader)
        val status = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            GLES20.glDeleteShader(shader)
            return 0
        }
        return shader
    }

    private fun createProgram(vsSrc: String, fsSrc: String): Int {
        val vs = compileShader(GLES20.GL_VERTEX_SHADER, vsSrc)
        val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fsSrc)
        if (vs == 0 || fs == 0) return 0
        val prog = GLES20.glCreateProgram()
        GLES20.glAttachShader(prog, vs)
        GLES20.glAttachShader(prog, fs)
        GLES20.glLinkProgram(prog)
        val status = IntArray(1)
        GLES20.glGetProgramiv(prog, GLES20.GL_LINK_STATUS, status, 0)
        GLES20.glDeleteShader(vs)
        GLES20.glDeleteShader(fs)
        if (status[0] == 0) {
            GLES20.glDeleteProgram(prog)
            return 0
        }
        return prog
    }

    companion object {
        private const val VERTEX_SHADER = """
            precision highp float;
            attribute vec2 a_position;
            void main() {
                gl_Position = vec4(a_position, 0.0, 1.0);
            }
        """

        private const val FRAGMENT_SHADER = """
            precision highp float;

            uniform vec2 vScreenSize;
            uniform float vTime;
            uniform float vScale;

            uniform vec3 vColorBackground;
            uniform vec3 vColor[6];
            uniform vec3 vRotation[3];

            uniform float vAudio[3];
            uniform float vReact[3];

            uniform float uLightMode;
            uniform float uMonoMode;
            uniform float uErrorBoost;

            vec4 permute(vec4 x) { return mod(((x * 34.0) + 1.0) * x, 289.0); }
            vec4 taylorInvSqrt(vec4 r) { return 1.79284291400159 - 0.85373472095314 * r; }

            float snoise3(vec3 v) {
                const vec2 C = vec2(0.1666667, 0.3333333);
                const vec4 D = vec4(0.0, 0.5, 1.0, 2.0);

                vec3 i = floor(v + dot(v, C.yyy));
                vec3 x0 = v - i + dot(i, C.xxx);

                vec3 g = step(x0.yzx, x0.xyz);
                vec3 l = 1.0 - g;
                vec3 i1 = min(g.xyz, l.zxy);
                vec3 i2 = max(g.xyz, l.zxy);

                vec3 x1 = x0 - i1 + 1.0 * C.xxx;
                vec3 x2 = x0 - i2 + 2.0 * C.xxx;
                vec3 x3 = x0 - 1.0 + 3.0 * C.xxx;

                i = mod(i, 289.0);
                vec4 p = permute(permute(permute(
                           i.z + vec4(0.0, i1.z, i2.z, 1.0))
                         + i.y + vec4(0.0, i1.y, i2.y, 1.0))
                         + i.x + vec4(0.0, i1.x, i2.x, 1.0));

                float n_ = 0.142857142857;
                vec3 ns = n_ * D.wyz - D.xzx;

                vec4 j = p - 49.0 * floor(p * ns.z * ns.z);

                vec4 x_ = floor(j * ns.z);
                vec4 y_ = floor(j - 7.0 * x_);

                vec4 x = x_ * ns.x + ns.yyyy;
                vec4 y = y_ * ns.x + ns.yyyy;
                vec4 h = 1.0 - abs(x) - abs(y);

                vec4 b0 = vec4(x.xy, y.xy);
                vec4 b1 = vec4(x.zw, y.zw);

                vec4 s0 = floor(b0) * 2.0 + 1.0;
                vec4 s1 = floor(b1) * 2.0 + 1.0;
                vec4 sh = -step(h, vec4(0.0));

                vec4 a0 = b0.xzyw + s0.xzyw * sh.xxyy;
                vec4 a1 = b1.xzyw + s1.xzyw * sh.zzww;

                vec3 p0 = vec3(a0.xy, h.x);
                vec3 p1 = vec3(a0.zw, h.y);
                vec3 p2 = vec3(a1.xy, h.z);
                vec3 p3 = vec3(a1.zw, h.w);

                vec4 norm = taylorInvSqrt(vec4(dot(p0, p0), dot(p1, p1), dot(p2, p2), dot(p3, p3)));
                p0 *= norm.x;
                p1 *= norm.y;
                p2 *= norm.z;
                p3 *= norm.w;

                vec4 m = max(0.6 - vec4(dot(x0, x0), dot(x1, x1), dot(x2, x2), dot(x3, x3)), 0.0);
                m = m * m;
                return 42.0 * dot(m * m, vec4(dot(p0, x0), dot(p1, x1), dot(p2, x2), dot(p3, x3)));
            }

            float tri(in float x) { return abs(fract(x) - 0.5); }
            vec3 tri3(in vec3 p) {
                return vec3(
                    tri(p.z + tri(p.y * 20.0)),
                    tri(p.z + tri(p.x * 1.0)),
                    tri(p.y + tri(p.x * 1.0))
                );
            }

            float triNoise3D(in vec3 p, in float spd) {
                float z = 0.4;
                float rz = 0.1;
                vec3 bp = p;
                for (int i = 0; i <= 4; i++) {
                    vec3 dg = tri3(bp * 0.01);
                    p += (dg + vTime * 0.1 * spd);
                    bp *= 4.0;
                    z *= 0.9;
                    p *= 1.6;
                    rz += (tri(p.z + tri(0.6 * p.x + 0.1 * tri(p.y)))) / z;
                }
                return smoothstep(0.0, 8.0, rz + sin(rz + sin(z) * 2.8) * 2.2);
            }

            vec2 rotate2d(vec2 p, float a) {
                float s = sin(a);
                float c = cos(a);
                return vec2(p.x * c - p.y * s, p.x * s + p.y * c);
            }

            float lightFn(float intensity, float attenuation, float dist) {
                return intensity / (1.0 + dist + dist * attenuation);
            }

            // Радиус классического плавного щита в направлении dir (из anongram_shield.html)
            float shieldRadius(vec2 dir) {
                float ax = sqrt(dir.x * dir.x + 0.0012);
                float dy = dir.y;
                float b = 0.44 * ax - 0.28 * dy;
                float tArc = -b + sqrt(b * b + 1.2656);
                float tTop = 0.84 / max(dy + 0.16 * ax, 0.04);
                float k = 0.13;
                float h = max(k - abs(tArc - tTop), 0.0) / k;
                return min(tArc, tTop) - h * h * k * 0.25;
            }

            float shieldMetric(vec2 p) {
                float r = length(p);
                if (r < 0.0001) return 0.0;
                return r / shieldRadius(p / r);
            }

            vec4 makeNoiseBlob2(vec2 uv, vec3 color1, vec3 color2, float strength, float offset, float len) {
                float n0 = snoise3(vec3(uv * 1.2 + offset, vTime * 0.5 + offset)) * 0.5 + 0.5;
                if (uMonoMode > 0.5) {
                    // Кунг-Фу Инь и Ян: чёткий шёлковый перелив чёрного и белого
                    n0 = smoothstep(0.24, 0.76, n0);
                }
                float r0 = mix(0.0, 1.0, n0);
                float d0 = abs(len - r0);
                float v0 = smoothstep(r0 + 0.1 + (sin(vTime + offset) + 1.0), r0, len);

                float v1 = lightFn(0.15 * (1.0 + 1.5 * (-sin(vTime * 2.0 + offset * 0.5) * 0.5)) + 0.3 * strength, 10.0, d0);

                // Два цвета переливаются плавно по вертикали и шуму
                float blendFactor = clamp(uv.y * 1.35 + (n0 - 0.5) * 0.85 + 0.5, 0.0, 1.0);
                vec3 col = mix(color1, color2, blendFactor);
                if (uLightMode > 0.5) {
                    // Для белых/светлых тем: сохраняем глубину и сочность без выцветания в белый
                    vec3 deepTint = mix(color1, color2, 0.5) * 0.78;
                    col = mix(col, deepTint, (1.0 - v0) * 0.24);
                    col = col + v1 * (uMonoMode > 0.5 ? 0.16 : 0.28);
                } else {
                    col = col + v1 * (uMonoMode > 0.5 ? 0.42 : 1.0);
                }
                col = clamp(col, 0.0, 1.0);
                return vec4(col, v0);
            }

            vec4 makeBlob(
                vec2 uv,
                float blob,
                vec3 color1,
                vec3 color2,
                float width,
                float baseReaction,
                float likeReaction,
                float audioStrength,
                float offset,
                vec2 noiseOffset
            ) {
                vec2 warpedUv = uv * (1.0 - likeReaction * 0.5) + noiseOffset * 0.18;
                float len = shieldMetric(uv);

                float outerRadius = blob + width * 0.5 + baseReaction * (1.0 + max(likeReaction, audioStrength * 0.6) * 50.0 * baseReaction);
                float strength = max(likeReaction, audioStrength);

                vec4 noise = makeNoiseBlob2(warpedUv, color1, color2, strength, offset, len);
                float edgeSoft = mix(0.48, 0.36, uLightMode);
                noise.a = mix(0.0, noise.a, smoothstep(outerRadius, edgeSoft, len));
                if (uLightMode > 0.5) {
                    noise.rgb += 0.22 * likeReaction * (1.0 - smoothstep(0.2, outerRadius * 0.8, len));
                } else {
                    noise.rgb += 0.55 * likeReaction * (1.0 - smoothstep(0.2, outerRadius * 0.8, len));
                }
                noise.rgb = clamp(noise.rgb, 0.0, 1.0);
                return noise;
            }

            void main() {
                vec2 uv = gl_FragCoord.xy / vScreenSize.xy;
                uv = uv * 2.0 - 1.0;
                float minDim = min(vScreenSize.x, vScreenSize.y);
                uv.y *= vScreenSize.y / minDim / vScale;
                uv.x *= vScreenSize.x / minDim / vScale;

                vec2 ruv = uv * 2.0;
                float pa = atan(ruv.y, ruv.x);
                float idx = (pa / 3.14159265) / 2.0;

                vec2 ruv1 = rotate2d(uv * 2.0, 3.14159265);
                float pa1 = atan(ruv1.y, ruv1.x);
                float idx1 = (pa1 / 3.14159265) / 2.0;
                float idx21 = (pa1 / 3.14159265 + 1.0) / 2.0 * 3.14159265;

                float spark = triNoise3D(vec3(idx, 0.0, 0.0), 0.1);
                spark = mix(spark, triNoise3D(vec3(idx1, 0.0, idx1), 0.1), smoothstep(0.9, 1.0, sin(idx21)));
                spark = spark * 0.2 + pow(spark, 10.0);
                spark = smoothstep(0.0, spark, 0.3) * spark;

                float len = shieldMetric(uv);
                float n0 = snoise3(vec3(uv * 1.2, vTime * 0.5));

                vec3 color = vColorBackground;
                float accumAlpha = 0.0;

                // Слой 0
                vec4 b0 = makeBlob(
                    uv, mix(0.95, 1.25, n0), vColor[0], vColor[3],
                    0.80, 1.0 * spark, vReact[0], vAudio[0], 0.0,
                    rotate2d(vRotation[0].xy, vTime * vRotation[0].z)
                );
                color = mix(color, b0.rgb, b0.a);
                accumAlpha = max(accumAlpha, b0.a);

                // Слой 1
                vec4 b1 = makeBlob(
                    uv, mix(0.80, 1.10, n0), vColor[1], vColor[4],
                    0.60, 0.7 * spark, vReact[1], vAudio[1], 1.57,
                    rotate2d(vRotation[1].xy, vTime * vRotation[1].z)
                );
                color = mix(color, b1.rgb, b1.a);
                accumAlpha = max(accumAlpha, b1.a);

                // Слой 2
                vec4 b2 = makeBlob(
                    uv, mix(0.65, 0.95, n0), vColor[2], vColor[5],
                    0.40, 0.4 * spark, vReact[2], vAudio[2], 3.14,
                    rotate2d(vRotation[2].xy, vTime * vRotation[2].z)
                );
                color = mix(color, b2.rgb, b2.a);
                accumAlpha = max(accumAlpha, b2.a);

                // Контурное сияние формы щита (особенно для Ч/Б Инь-Ян на AMOLED и светлых тем)
                float rimLine = exp(-pow((len - 0.96) * 14.0, 2.0));
                if (uMonoMode > 0.5 && uLightMode < 0.5) {
                    color = mix(color, vec3(1.0), rimLine * 0.48);
                    accumAlpha = max(accumAlpha, rimLine * 0.65);
                } else if (uLightMode > 0.5) {
                    vec3 rimTint = mix(vColor[0], vColor[2], 0.5);
                    color = mix(color, rimTint, rimLine * 0.35);
                    accumAlpha = max(accumAlpha, rimLine * 0.42);
                }

                // Лёгкая красная вспышка при неверном код-пароле
                if (uErrorBoost > 0.01) {
                    float errMask = clamp(accumAlpha + rimLine * 0.7, 0.0, 1.0);
                    color = mix(color, vec3(0.95, 0.22, 0.25), uErrorBoost * 0.58 * errMask);
                }

                // Плавное исчезновение краёв к фону без квадратной рамки вокруг щита
                vec2 clipMargin = smoothstep(vec2(0.0), vec2(0.08), uv * 0.5 + 0.5)
                    * (1.0 - smoothstep(vec2(0.92), vec2(1.0), uv * 0.5 + 0.5));
                vec2 ndc = (gl_FragCoord.xy / vScreenSize.xy);
                float viewportMask = smoothstep(0.0, 0.06, ndc.x)
                    * (1.0 - smoothstep(0.94, 1.0, ndc.x))
                    * smoothstep(0.0, 0.06, ndc.y)
                    * (1.0 - smoothstep(0.94, 1.0, ndc.y));
                float outerFade = (1.0 - smoothstep(0.88, 1.24, len)) * viewportMask;
                float finalAlpha = clamp(accumAlpha * 1.15, 0.0, 1.0) * outerFade;
                if (uMonoMode > 0.5 && uLightMode < 0.5) {
                    float innerMask = 1.0 - smoothstep(0.92, 1.06, len);
                    finalAlpha = max(finalAlpha, innerMask * 0.96);
                }

                color = clamp(color, 0.0, 1.0);
                // Premultiplied alpha для прозрачной TextureView в Android HWUI
                gl_FragColor = vec4(color * finalAlpha, finalAlpha);
            }
        """
    }
}
