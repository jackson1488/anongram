package com.anongram.app.features.nearby.ui

import android.graphics.SurfaceTexture
import android.opengl.GLES20
import android.view.TextureView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.viewinterop.AndroidView
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.features.settings.security.ui.components.ShieldOrbPalette
import com.anongram.app.features.settings.security.ui.components.ShieldOrbPaletteResolver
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

enum class NearbyWaveDirection(val shaderValue: Float) {
    OUTGOING(0f),
    INCOMING(1f),
    DUPLEX(2f)
}

/**
 * Полноэкранный OpenGL ES 2.0 шейдерный радар Bluetooth/Nearby в стиле Orb (плазма без границ и рамок):
 * - Реализует многослойную 5-октавную `fbm` плазму, мягкие волны без жёстких линий, искры,
 *   световую нить до выбранного собеседника и комету при передаче ключа;
 * - Полностью адаптирован под активную тему `LocalAnonGramScheme.current` (через [ShieldOrbPaletteResolver]),
 *   корректно работает на тёмных, светлых, монохромных и радужных палитрах.
 */
@Composable
fun NearbyRadarShaderView(
    centerFractionY: Float = 0.48f,
    selectedPeerGlOffset: Offset? = null,
    waveDirection: NearbyWaveDirection = NearbyWaveDirection.OUTGOING,
    isScanning: Boolean = true,
    burstTriggerCount: Int = 0,
    modifier: Modifier = Modifier
) {
    val scheme = LocalAnonGramScheme.current
    val palette = remember(scheme) { ShieldOrbPaletteResolver.resolve(scheme) }
    val isInspection = LocalInspectionMode.current

    var lastBurstMs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(burstTriggerCount) {
        if (burstTriggerCount > 0) {
            lastBurstMs = System.nanoTime() / 1_000_000L
        }
    }

    if (isInspection) {
        Canvas(modifier = modifier.fillMaxSize()) {
            drawRect(color = palette.backgroundColor)
            val center = Offset(size.width * 0.5f, size.height * centerFractionY)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        palette.pairPrimary.copy(alpha = 0.35f),
                        palette.pairSecondary.copy(alpha = 0.14f),
                        Color.Transparent
                    ),
                    center = center,
                    radius = size.minDimension * 0.65f
                ),
                radius = size.minDimension * 0.65f,
                center = center
            )
        }
        return
    }

    val stateRef = remember {
        AtomicReference(
            NearbyRadarRenderState(
                palette = palette,
                bgColor = scheme.background,
                centerFractionY = centerFractionY,
                selectedPeerGlOffset = selectedPeerGlOffset,
                waveDirection = waveDirection.shaderValue,
                isScanning = isScanning,
                lastBurstMs = lastBurstMs
            )
        )
    }
    stateRef.set(
        NearbyRadarRenderState(
            palette = palette,
            bgColor = scheme.background,
            centerFractionY = centerFractionY,
            selectedPeerGlOffset = selectedPeerGlOffset,
            waveDirection = waveDirection.shaderValue,
            isScanning = isScanning,
            lastBurstMs = lastBurstMs
        )
    )

    AndroidView(
        factory = { ctx ->
            TextureView(ctx).apply {
                isOpaque = true
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    private var thread: NearbyRadarGlThread? = null

                    override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                        thread?.stopAndJoin()
                        thread = NearbyRadarGlThread(st, width, height, stateRef).also { it.start() }
                    }

                    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
                        thread?.updateSize(width, height)
                    }

                    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                        thread?.stopAndJoin()
                        thread = null
                        return true
                    }

                    override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                }
            }
        },
        modifier = modifier.fillMaxSize()
    )
}

private data class NearbyRadarRenderState(
    val palette: ShieldOrbPalette,
    val bgColor: Color,
    val centerFractionY: Float,
    val selectedPeerGlOffset: Offset?,
    val waveDirection: Float,
    val isScanning: Boolean,
    val lastBurstMs: Long
)

private class NearbyRadarGlThread(
    private val surfaceTexture: SurfaceTexture,
    initialWidth: Int,
    initialHeight: Int,
    private val stateRef: AtomicReference<NearbyRadarRenderState>
) : Thread("AnonGramNearbyRadarGL") {

    private val running = AtomicBoolean(true)

    @Volatile
    private var viewportWidth = initialWidth.coerceAtLeast(2)

    @Volatile
    private var viewportHeight = initialHeight.coerceAtLeast(2)

    fun updateSize(width: Int, height: Int) {
        viewportWidth = width.coerceAtLeast(2)
        viewportHeight = height.coerceAtLeast(2)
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
            EGL10.EGL_RENDERABLE_TYPE, 4,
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

        val ctxAttribs = intArrayOf(0x3098, 2, EGL10.EGL_NONE)
        val context: EGLContext = egl.eglCreateContext(display, config, EGL10.EGL_NO_CONTEXT, ctxAttribs)
        val surface: EGLSurface = egl.eglCreateWindowSurface(display, config, surfaceTexture, null)
        if (context == EGL10.EGL_NO_CONTEXT || surface == EGL10.EGL_NO_SURFACE ||
            !egl.eglMakeCurrent(display, surface, surface, context)
        ) {
            runCatching { egl.eglDestroySurface(display, surface) }
            runCatching { egl.eglDestroyContext(display, context) }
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

        val posLoc = GLES20.glGetAttribLocation(program, "p")
        val resLoc = GLES20.glGetUniformLocation(program, "u_res")
        val centerLoc = GLES20.glGetUniformLocation(program, "u_center")
        val selLoc = GLES20.glGetUniformLocation(program, "u_selPos")
        val hasSelLoc = GLES20.glGetUniformLocation(program, "u_hasSel")
        val timeLoc = GLES20.glGetUniformLocation(program, "u_time")
        val dirLoc = GLES20.glGetUniformLocation(program, "u_dir")
        val scanLoc = GLES20.glGetUniformLocation(program, "u_scan")
        val cometLoc = GLES20.glGetUniformLocation(program, "u_comet")
        val bgLoc = GLES20.glGetUniformLocation(program, "u_bg")
        val c1Loc = GLES20.glGetUniformLocation(program, "u_c1")
        val c2Loc = GLES20.glGetUniformLocation(program, "u_c2")
        val c3Loc = GLES20.glGetUniformLocation(program, "u_c3")
        val lightLoc = GLES20.glGetUniformLocation(program, "u_lightMode")

        var prevNs = System.nanoTime()
        var timeAcc = 0f

        GLES20.glUseProgram(program)
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glDisable(GLES20.GL_CULL_FACE)

        while (running.get()) {
            val nowNs = System.nanoTime()
            val dtSec = ((nowNs - prevNs) / 1_000_000_000.0).toFloat().coerceIn(0.004f, 0.05f)
            prevNs = nowNs
            val nowMs = nowNs / 1_000_000L

            val st = stateRef.get()
            timeAcc = (timeAcc + dtSec * if (st.isScanning) 1.0f else 0.18f) % 86400f

            val cometProgress = if (st.lastBurstMs > 0L) {
                val elapsed = (nowMs - st.lastBurstMs) / 720f
                if (elapsed in 0f..1.05f) elapsed else -1f
            } else -1f

            val animatedColors = ShieldOrbPaletteResolver.computeAnimatedColors(st.palette, nowNs / 1_000_000_000f)
            val w = viewportWidth
            val h = viewportHeight
            val aspect = w.toFloat() / h.toFloat()

            GLES20.glViewport(0, 0, w, h)
            GLES20.glClearColor(st.bgColor.red, st.bgColor.green, st.bgColor.blue, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

            GLES20.glUseProgram(program)
            GLES20.glEnableVertexAttribArray(posLoc)
            GLES20.glVertexAttribPointer(posLoc, 2, GLES20.GL_FLOAT, false, 0, vertexBuffer)

            GLES20.glUniform2f(resLoc, w.toFloat(), h.toFloat())
            GLES20.glUniform2f(centerLoc, 0.5f, 1.0f - st.centerFractionY)
            val sel = st.selectedPeerGlOffset
            if (sel != null) {
                val selX = (sel.x - 0.5f) * 2.0f * aspect
                val selY = ((1.0f - sel.y) - (1.0f - st.centerFractionY)) * 2.0f
                GLES20.glUniform2f(selLoc, selX, selY)
                GLES20.glUniform1f(hasSelLoc, 1.0f)
            } else {
                GLES20.glUniform2f(selLoc, 0.0f, 0.0f)
                GLES20.glUniform1f(hasSelLoc, 0.0f)
            }
            GLES20.glUniform1f(timeLoc, timeAcc)
            GLES20.glUniform1f(dirLoc, st.waveDirection)
            GLES20.glUniform1f(scanLoc, if (st.isScanning) 1.0f else 0.16f)
            GLES20.glUniform1f(cometLoc, cometProgress)
            GLES20.glUniform3f(bgLoc, st.bgColor.red, st.bgColor.green, st.bgColor.blue)
            GLES20.glUniform3f(c1Loc, animatedColors[0], animatedColors[1], animatedColors[2])
            GLES20.glUniform3f(c2Loc, animatedColors[3], animatedColors[4], animatedColors[5])
            GLES20.glUniform3f(c3Loc, animatedColors[6], animatedColors[7], animatedColors[8])
            GLES20.glUniform1f(lightLoc, if (st.palette.isLight) 1.0f else 0.0f)

            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, 6)
            egl.eglSwapBuffers(display, surface)

            runCatching { sleep(16) }
        }

        GLES20.glDeleteProgram(program)
        releaseEgl(egl, display, surface, context)
    }

    private fun releaseEgl(egl: EGL10, display: EGLDisplay, surface: EGLSurface, context: EGLContext) {
        runCatching { egl.eglMakeCurrent(display, EGL10.EGL_NO_SURFACE, EGL10.EGL_NO_SURFACE, EGL10.EGL_NO_CONTEXT) }
        runCatching { egl.eglDestroySurface(display, surface) }
        runCatching { egl.eglDestroyContext(display, context) }
        runCatching { egl.eglTerminate(display) }
    }

    private fun createProgram(vertexSrc: String, fragmentSrc: String): Int {
        val vs = compileShader(GLES20.GL_VERTEX_SHADER, vertexSrc)
        val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fragmentSrc)
        if (vs == 0 || fs == 0) return 0
        val prog = GLES20.glCreateProgram()
        GLES20.glAttachShader(prog, vs)
        GLES20.glAttachShader(prog, fs)
        GLES20.glLinkProgram(prog)
        val linkStatus = IntArray(1)
        GLES20.glGetProgramiv(prog, GLES20.GL_LINK_STATUS, linkStatus, 0)
        GLES20.glDeleteShader(vs)
        GLES20.glDeleteShader(fs)
        if (linkStatus[0] == 0) {
            GLES20.glDeleteProgram(prog)
            return 0
        }
        return prog
    }

    private fun compileShader(type: Int, src: String): Int {
        val sh = GLES20.glCreateShader(type)
        GLES20.glShaderSource(sh, src)
        GLES20.glCompileShader(sh)
        val status = IntArray(1)
        GLES20.glGetShaderiv(sh, GLES20.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            GLES20.glDeleteShader(sh)
            return 0
        }
        return sh
    }

    companion object {
        private const val VERTEX_SHADER =
            "attribute vec2 p; void main(){ gl_Position=vec4(p,0.0,1.0); }"

        private const val FRAGMENT_SHADER = """
            precision highp float;
            uniform vec2 u_res;
            uniform vec2 u_center;
            uniform vec2 u_selPos;
            uniform float u_hasSel;
            uniform float u_time, u_dir, u_scan, u_comet, u_lightMode;
            uniform vec3 u_bg, u_c1, u_c2, u_c3;

            mat2 rot(float a){ float s=sin(a), c=cos(a); return mat2(c,-s,s,c); }

            float hash(vec2 p){
              p = fract(p * vec2(127.1, 311.7));
              p += dot(p, p + 23.17);
              return fract(p.x * p.y);
            }

            float noise(vec2 p){
              vec2 i=floor(p), f=fract(p), u=f*f*(3.0-2.0*f);
              return mix(
                mix(hash(i), hash(i+vec2(1.0,0.0)), u.x),
                mix(hash(i+vec2(0.0,1.0)), hash(i+vec2(1.0,1.0)), u.x),
                u.y
              );
            }

            float fbm(vec2 p){
              float v=0.0, a=0.55;
              for(int i=0; i<5; i++){
                v += a * noise(p);
                p = rot(0.78) * p * 2.03 + 8.31;
                a *= 0.48;
              }
              return v;
            }

            vec3 blendPlasma(vec3 base, vec3 glowColor, float weight) {
              if (u_lightMode > 0.5) {
                return mix(base, glowColor, clamp(weight * 0.72, 0.0, 0.85));
              }
              return base + glowColor * weight;
            }

            void main(){
              vec2 uv = gl_FragCoord.xy / u_res;
              vec2 p = (uv - u_center) * 2.0;
              p.x *= u_res.x / u_res.y;

              float t = u_time;
              float r = length(p);
              float ang = atan(p.y, p.x + 0.0001);

              vec2 flow = p + 0.06 * vec2(
                fbm(p * 2.5 + vec2(t * 0.24, 1.7)) - 0.5,
                fbm(p * 2.3 + vec2(-1.4, t * 0.20)) - 0.5
              );
              float n1 = fbm(flow * 2.8 + vec2(t * 0.28, -t * 0.21));
              float n2 = fbm(rot(0.6) * flow * 4.4 + vec2(-t * 0.24, t * 0.30));
              float rw = r + (n1 - 0.5) * 0.16 + (n2 - 0.5) * 0.07;

              vec3 col = u_bg;

              // Мягкое ядро и ореол за аватаром пользователя
              float pulse = 1.0 + 0.08 * sin(t * 2.6);
              float core = exp(-r * (4.6 / pulse)) * (0.65 + 0.35 * n1);
              float halo = exp(-r * 1.9) * (0.30 + 0.25 * n2);
              col = blendPlasma(col, u_c1, core * 0.58);
              col = blendPlasma(col, u_c2, halo * 0.42);

              // 3 переливающиеся безрамочные плазменные волны (без pow(negative) -> без NaN-квадратов на Adreno)
              float vig = smoothstep(1.55, 0.15, r);
              for (int i = 0; i < 3; i++) {
                float fi = float(i);
                float ph = fract(t * 0.30 + fi / 3.0);
                float wPos = ph;
                if (u_dir > 0.5 && u_dir < 1.5) wPos = 1.0 - ph;
                else if (u_dir >= 1.5 && mod(fi, 2.0) > 0.5) wPos = 1.0 - ph;

                float waveR = 0.08 + wPos * 1.15;
                float env = sin(wPos * 3.14159) * (0.28 + 0.72 * u_scan) * vig;
                float dw = rw - waveR;
                float dw2 = dw * dw;

                float band = exp(-14.0 * dw2) * env * (0.50 + 0.50 * n2);
                float crest = exp(-48.0 * dw2) * env * smoothstep(0.22, 0.88, n1);

                vec3 wCol = mix(u_c1, u_c3, 0.5 + 0.5 * sin(fi * 2.1 + t * 0.5 + n1 * 2.0));
                col = blendPlasma(col, mix(u_c2, wCol, 0.65), band * 0.50);
                col = blendPlasma(col, wCol, crest * 0.56);
              }

              // Искры плазмы в потоке волн (умножение вместо pow для стабильности на мобильных GPU)
              float dirSign = u_dir > 0.5 && u_dir < 1.5 ? -1.0 : 1.0;
              float sparks = fbm(vec2(ang * 3.2 + t * 0.35, r * 4.2 - t * 0.55 * dirSign));
              float spVal = smoothstep(0.64, 1.0, sparks);
              sparks = (spVal * spVal * spVal) * smoothstep(1.25, 0.12, r) * (0.3 + 0.7 * u_scan) * vig;
              col = blendPlasma(col, u_c3, sparks * 0.50);

              // Плазменный канал к выбранному собеседнику и комета
              if (u_hasSel > 0.5) {
                float selLen2 = max(dot(u_selPos, u_selPos), 0.0001);
                float hSeg = clamp(dot(p, u_selPos) / selLen2, 0.0, 1.0);
                float beamDist = length(p - u_selPos * hSeg + (n1 - 0.5) * 0.035);
                float beam = exp(-32.0 * beamDist) * (0.28 + 0.16 * sin(hSeg * 10.0 - t * 4.0));
                col = blendPlasma(col, mix(u_c1, u_c3, hSeg), beam * 0.88);

                float peerAura = exp(-12.0 * length(p - u_selPos)) * (0.45 + 0.25 * sin(t * 3.0));
                col = blendPlasma(col, u_c3, peerAura * 0.42);

                if (u_comet >= 0.0) {
                  float cDist = length(p - u_selPos * u_comet);
                  col = blendPlasma(col, mix(vec3(1.0), u_c1, 0.35), exp(-26.0 * cDist) * 1.1);
                }
              }

              col += (hash(gl_FragCoord.xy + fract(t) * 100.0) - 0.5) * 0.008;
              gl_FragColor = vec4(clamp(col, 0.0, 1.0), 1.0);
            }
        """
    }
}
