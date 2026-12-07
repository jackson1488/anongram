package com.anongram.app.features.wallpapers.shaders

import android.graphics.RuntimeShader
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import com.anongram.app.features.chats.direct.PeerPresenceStore
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin

/**
 * Единый рендерер всех процедурных и GPU-шейдерных обоев:
 * - Вычисляет симметричный [WallpaperDna] из `SHA-256(sort(myPublicId, peerPublicId))` (Алиса ↔ Боб).
 * - Не рисует никаких отпечатков, хэшей или текстовых плашек — только чистые обои.
 * - В режиме `ECO_SLEEP` держит **0 FPS** в покое и плавно оживает по [WallpaperPulseBus] или [manualPulseCounter].
 */
@Composable
fun ShaderWallpaperCanvas(
    chatId: String,
    config: ShaderWallpaperConfig,
    modifier: Modifier = Modifier,
    manualPulseCounter: Int = 0,
    isMiniature: Boolean = false
) {
    val context = LocalContext.current
    val scheme = LocalAnonGramScheme.current

    val myPublicId = remember(context) {
        runCatching { KeystoreVault(context).loadIdentity()?.publicId.orEmpty() }.getOrDefault("")
    }

    val dna = remember(myPublicId, chatId) {
        val peerKey = when {
            chatId.isBlank() || chatId == "0" || chatId == "__common__" -> myPublicId
            else -> chatId
        }
        KeyWallpaperDna.derive(myPublicId, peerKey)
    }

    val colors = remember(dna, config.paletteMode, scheme.accent, scheme.accentDim, scheme.isDark) {
        if (config.paletteMode == ShaderPaletteMode.APP_THEME) {
            val c1 = Triple(scheme.accent.red, scheme.accent.green, scheme.accent.blue)
            val c2 = Triple(scheme.accentDim.red, scheme.accentDim.green, scheme.accentDim.blue)
            val c3 = Triple(
                (scheme.accent.red * 0.65f + 0.35f).coerceIn(0f, 1f),
                (scheme.accent.green * 0.65f + 0.35f).coerceIn(0f, 1f),
                (scheme.accent.blue * 0.65f + 0.35f).coerceIn(0f, 1f)
            )
            Triple(c1, c2, c3)
        } else {
            Triple(dna.c1Rgb, dna.c2Rgb, dna.c3Rgb)
        }
    }

    var shaderTime by remember(config.styleId) { mutableFloatStateOf(1.6f) }
    var energy by remember { mutableFloatStateOf(0f) }
    var waveAge by remember { mutableFloatStateOf(3.0f) }
    var patternStep by remember { mutableIntStateOf(0) }
    var wakeTrigger by remember { mutableIntStateOf(0) }

    // Реакция на тап по превью в настройках
    LaunchedEffect(manualPulseCounter) {
        if (manualPulseCounter > 0) {
            energy = 1.0f
            waveAge = 0f
            patternStep += 1
            wakeTrigger += 1
        }
    }

    // Реакция на печать и отправку сообщений в этом чате
    LaunchedEffect(chatId, config.reactToTyping, config.motionMode, isMiniature) {
        if (isMiniature || !config.reactToTyping || config.motionMode == ShaderMotionMode.STATIC) {
            return@LaunchedEffect
        }
        WallpaperPulseBus.events.collect { ev ->
            val matches = ev.chatId == chatId || PeerPresenceStore.matchesPeer(ev.chatId, chatId)
            if (matches) {
                energy = maxOf(energy, ev.strength)
                if (ev.strength >= 0.85f || waveAge > 0.35f) {
                    waveAge = 0f
                }
                if (ev.strength >= 0.85f) {
                    patternStep += 1
                }
                wakeTrigger += 1
            }
        }
    }

    // Главный цикл анимации:
    // - STATIC / miniature -> 0 FPS (ни одного withFrameNanos!)
    // - ECO_SLEEP -> просыпается только когда energy > 0.005 и сам засыпает в 0 FPS!
    // - LIVE -> плавное непрерывное движение.
    LaunchedEffect(config.motionMode, config.speed, wakeTrigger, isMiniature) {
        if (isMiniature || config.motionMode == ShaderMotionMode.STATIC) {
            energy = 0f
            waveAge = 3.0f
            return@LaunchedEffect
        }
        if (config.motionMode == ShaderMotionMode.ECO_SLEEP && energy <= 0.005f) {
            return@LaunchedEffect
        }
        var lastNs = 0L
        while (true) {
            withFrameNanos { nowNs ->
                if (lastNs != 0L) {
                    val dt = ((nowNs - lastNs) / 1_000_000_000f).coerceIn(0f, 0.05f)
                    if (config.motionMode == ShaderMotionMode.LIVE) {
                        shaderTime += dt * config.speed * (0.75f + energy * 1.15f)
                    } else {
                        shaderTime += dt * config.speed * (0.35f + energy * 1.45f)
                    }
                    if (energy > 0f) {
                        energy = (energy - dt * 0.62f).coerceAtLeast(0f)
                    }
                    if (waveAge < 3.0f) {
                        waveAge += dt * 1.35f
                    }
                }
                lastNs = nowNs
            }
            if (config.motionMode == ShaderMotionMode.ECO_SLEEP && energy <= 0.005f && waveAge >= 2.2f) {
                energy = 0f
                break
            }
        }
    }

    val style = config.style
    val canUseAgsl = style.isGpuShader && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    val runtimeShader = remember(canUseAgsl) {
        if (canUseAgsl && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching { RuntimeShader(AgslWallpaperShaders.UNIFIED_AGSL_SOURCE) }.getOrNull()
        } else {
            null
        }
    }

    val isDark = scheme.isDark
    val bgBaseColor = if (isDark) Color(0xFF06080E) else scheme.background

    Canvas(modifier = modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        if (w <= 1f || h <= 1f) return@Canvas

        if (style.isGpuShader && runtimeShader != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val (c1, c2, c3) = colors
            runtimeShader.setFloatUniform("u_res", w, h)
            runtimeShader.setFloatUniform("u_time", shaderTime)
            runtimeShader.setFloatUniform("u_mode", AgslWallpaperShaders.modeIndexFor(style))
            runtimeShader.setFloatUniform("u_energy", energy)
            runtimeShader.setFloatUniform("u_waveAge", waveAge)
            runtimeShader.setFloatUniform("u_intensity", config.intensity)
            runtimeShader.setFloatUniform("u_isDark", if (isDark) 1f else 0f)
            runtimeShader.setFloatUniform("u_c1", c1.first, c1.second, c1.third)
            runtimeShader.setFloatUniform("u_c2", c2.first, c2.second, c2.third)
            runtimeShader.setFloatUniform("u_c3", c3.first, c3.second, c3.third)
            runtimeShader.setFloatUniform("u_params", dna.angle, dna.scale, dna.phase, dna.harmonic)
            drawRect(brush = ShaderBrush(runtimeShader), size = size)
            return@Canvas
        }

        // Нативные Compose Canvas рендереры (Faza Dynamic, Constellations, Crypto Pattern + фоллбэк API 28-32)
        when (style) {
            ShaderWallpaperStyle.FAZA_DYNAMIC -> drawFazaDynamic(
                dna = dna,
                colors = colors,
                t = shaderTime,
                energy = energy,
                intensity = config.intensity,
                isDark = isDark,
                bgBase = bgBaseColor,
                strandsPerBand = if (isMiniature) 18 else 36
            )

            ShaderWallpaperStyle.CONSTELLATIONS -> drawConstellations(
                dna = dna,
                colors = colors,
                t = shaderTime,
                energy = energy,
                intensity = config.intensity,
                isDark = isDark,
                bgBase = bgBaseColor
            )

            ShaderWallpaperStyle.CRYPTO_PATTERN -> drawCryptoPattern(
                dna = dna,
                colors = colors,
                t = shaderTime,
                step = patternStep,
                energy = energy,
                intensity = config.intensity,
                isDark = isDark,
                bgBase = bgBaseColor,
                isMiniature = isMiniature
            )

            else -> drawShaderFallbackCanvas(
                style = style,
                dna = dna,
                colors = colors,
                t = shaderTime,
                energy = energy,
                intensity = config.intensity,
                isDark = isDark,
                bgBase = bgBaseColor
            )
        }
    }
}

private fun rgbColor(rgb: Triple<Float, Float, Float>, alpha: Float = 1f): Color =
    Color(
        red = rgb.first.coerceIn(0f, 1f),
        green = rgb.second.coerceIn(0f, 1f),
        blue = rgb.third.coerceIn(0f, 1f),
        alpha = alpha.coerceIn(0f, 1f)
    )

/**
 * Faza Dynamic: две переплетённые 3D-ленты из шёлковых нитей + мягкие свечения + пылинки.
 */
private fun DrawScope.drawFazaDynamic(
    dna: WallpaperDna,
    colors: Triple<Triple<Float, Float, Float>, Triple<Float, Float, Float>, Triple<Float, Float, Float>>,
    t: Float,
    energy: Float,
    intensity: Float,
    isDark: Boolean,
    bgBase: Color,
    strandsPerBand: Int
) {
    val w = size.width
    val h = size.height
    drawRect(color = if (isDark) Color(0xFF0A0810) else bgBase)

    val c1 = rgbColor(colors.first)
    val c2 = rgbColor(colors.second)
    val c3 = rgbColor(colors.third)

    // Мягкие фоновые ореолы
    val glowAlpha = ((if (isDark) 0.22f else 0.16f) + energy * 0.12f) * intensity
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(c1.copy(alpha = glowAlpha.coerceAtMost(0.65f)), Color.Transparent),
            center = Offset(w * 0.24f, h * 0.50f),
            radius = w * 0.80f
        ),
        radius = w * 0.80f,
        center = Offset(w * 0.24f, h * 0.50f)
    )
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(c3.copy(alpha = glowAlpha.coerceAtMost(0.65f)), Color.Transparent),
            center = Offset(w * 0.78f, h * 0.46f),
            radius = w * 0.78f
        ),
        radius = w * 0.78f,
        center = Offset(w * 0.78f, h * 0.46f)
    )

    // Тонкая звёздная пыль
    val dustBaseColor = if (isDark) Color(0xFFF4E0D2) else c2
    for ((dx, dy, dep) in dna.dustSeeds) {
        val yFrac = ((dy + t * 0.008f * (0.3f + dep)) % 1f + 1f) % 1f
        val alpha = ((0.06f + 0.26f * dep * dep) * intensity).coerceIn(0f, 0.55f)
        drawCircle(
            color = dustBaseColor.copy(alpha = alpha),
            radius = (0.7f + dep * 1.4f) * density / 2f,
            center = Offset(dx * w, yFrac * h)
        )
    }

    // Две переплетённые 3D-ленты
    val samples = 44
    val path = Path()
    for (band in 1 downTo 0) {
        val dir = if (band == 1) -1f else 1f
        val fold = if (band == 0) dna.fold0 else dna.fold1
        val twist = if (band == 0) dna.twist0 else dna.twist1
        val phase = if (band == 0) dna.phase0 else dna.phase1
        val bandHeight = if (band == 0) dna.height0 else dna.height1

        val colA = if (band == 0) c1 else c2
        val colB = if (band == 0) c3 else c1
        val shimmerStop = (0.5f + 0.35f * sin(t * 0.65f * dir)).coerceIn(0.15f, 0.85f)
        val brush = Brush.horizontalGradient(
            0f to colA,
            shimmerStop to colB,
            1f to colA
        )

        val xs = FloatArray(samples + 1)
        val centers = FloatArray(samples + 1)
        val rolls = FloatArray(samples + 1)
        val bends = FloatArray(samples + 1)
        val shears = FloatArray(samples + 1)
        val ripples = FloatArray(samples + 1)

        for (j in 0..samples) {
            val x = -0.14f + 1.28f * j / samples.toFloat()
            val drift = t * (0.46f + band * 0.14f) * dir
            val a = 2f * PI.toFloat() * x * fold + phase + drift
            xs[j] = x
            centers[j] = (if (band == 1) 0.53f else 0.47f) +
                0.17f * cos(a + band * 3.1f) +
                0.042f * sin(1.8f * a + t * 0.75f)
            rolls[j] = a * twist + t * 0.68f * dir + 0.45f * sin(band * 2f)
            bends[j] = bandHeight * (1.05f + 0.22f * sin(a + t * 0.55f) + energy * 0.36f)
            shears[j] = 0.042f * cos(a + band)
            ripples[j] = (0.011f + energy * 0.024f) * sin(a * 2.2f - t * 2.2f * dir)
        }

        for (i in 0 until strandsPerBand) {
            val u = i / (strandsPerBand - 1).coerceAtLeast(1).toFloat()
            val v = 2f * u - 1f
            val edge = abs(v)
            val travel = 0.5f + 0.5f * cos(u * 12f - t * 1.85f * dir + band)
            val alpha = ((0.14f + 0.24f * travel * travel + 0.26f * edge.pow(3) + energy * 0.22f) *
                (if (band == 1) 0.82f else 1.0f) * intensity * (if (isDark) 1f else 0.72f))
                .coerceIn(0.04f, 0.92f)
            val strokePx = if (i % 8 == 0) 2.2f else 1.15f

            path.reset()
            for (j in 0..samples) {
                val px = (xs[j] + v * shears[j]) * w
                val py = (centers[j] + bends[j] * (
                    v * sin(rolls[j]) +
                        0.78f * (1f - v * v) * cos(rolls[j]) +
                        0.20f * sin(3.9f * u + rolls[j])
                    ) + v * v * ripples[j]) * h
                if (j == 0) path.moveTo(px, py) else path.lineTo(px, py)
            }
            drawPath(
                path = path,
                brush = brush,
                alpha = alpha,
                style = Stroke(width = strokePx, cap = StrokeCap.Round)
            )
        }
    }
}

/**
 * Крипто-Созвездия и орбита Лиссажу (AMOLED + световой импульс по нитям).
 */
private fun DrawScope.drawConstellations(
    dna: WallpaperDna,
    colors: Triple<Triple<Float, Float, Float>, Triple<Float, Float, Float>, Triple<Float, Float, Float>>,
    t: Float,
    energy: Float,
    intensity: Float,
    isDark: Boolean,
    bgBase: Color
) {
    val w = size.width
    val h = size.height
    drawRect(color = if (isDark) Color(0xFF04060B) else bgBase)

    val c1 = rgbColor(colors.first)
    val c2 = rgbColor(colors.second)
    val c3 = rgbColor(colors.third)

    // Фоновое туманное ядро
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(c2.copy(alpha = (0.18f * intensity).coerceAtMost(0.45f)), Color.Transparent),
            center = Offset(w * 0.5f, h * 0.48f),
            radius = w * 0.75f
        ),
        radius = w * 0.75f,
        center = Offset(w * 0.5f, h * 0.48f)
    )

    // Орбита Лиссажу
    val orbitPath = Path()
    val steps = 120
    val rx = w * 0.36f
    val ry = h * 0.28f
    val cx = w * 0.5f
    val cy = h * 0.48f
    for (i in 0..steps) {
        val a = (i / steps.toFloat()) * 2f * PI.toFloat()
        val ox = cx + rx * sin(dna.lissajousA * a + dna.phase + t * 0.18f)
        val oy = cy + ry * sin(dna.lissajousB * a + t * 0.14f)
        if (i == 0) orbitPath.moveTo(ox, oy) else orbitPath.lineTo(ox, oy)
    }
    drawPath(
        path = orbitPath,
        brush = Brush.linearGradient(listOf(c1, c3, c2)),
        alpha = ((0.18f + energy * 0.26f) * intensity).coerceIn(0.05f, 0.70f),
        style = Stroke(width = 1.6f)
    )

    // 16 узлов созвездия
    val pts = dna.nodeCoords.mapIndexed { idx, (nx, ny) ->
        val driftX = sin(t * 0.35f + idx * 0.9f) * w * 0.015f
        val driftY = cos(t * 0.28f + idx * 1.1f) * h * 0.012f
        Offset(nx * w + driftX, ny * h + driftY)
    }

    val maxLinkDist = minOf(w, h) * 0.36f
    for (i in pts.indices) {
        for (j in i + 1 until pts.size) {
            val d = hypot(pts[i].x - pts[j].x, pts[i].y - pts[j].y)
            if (d < maxLinkDist) {
                val strength = (1f - d / maxLinkDist)
                val alpha = (strength * (0.28f + energy * 0.45f) * intensity).coerceIn(0.03f, 0.85f)
                drawLine(
                    color = if ((i + j) % 2 == 0) c1.copy(alpha = alpha) else c3.copy(alpha = alpha),
                    start = pts[i],
                    end = pts[j],
                    strokeWidth = 1.2f + energy * 1.2f
                )
            }
        }
    }

    // Сияние самих звёздных узлов
    for (i in pts.indices) {
        val nodeCol = when (i % 3) {
            0 -> c1
            1 -> c2
            else -> c3
        }
        val glowR = (10f + (i % 4) * 3f + energy * 8f)
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(nodeCol.copy(alpha = (0.55f * intensity).coerceAtMost(0.85f)), Color.Transparent),
                center = pts[i],
                radius = glowR
            ),
            radius = glowR,
            center = pts[i]
        )
        drawCircle(
            color = if (isDark) Color.White.copy(alpha = 0.88f) else nodeCol,
            radius = 2.4f + (i % 3) * 0.8f,
            center = pts[i]
        )
    }
}

/**
 * Крипто-Паттерн + 4-цветный меш-градиент (Telegram-стиль, проворачивается на каждое сообщение).
 */
private fun DrawScope.drawCryptoPattern(
    dna: WallpaperDna,
    colors: Triple<Triple<Float, Float, Float>, Triple<Float, Float, Float>, Triple<Float, Float, Float>>,
    t: Float,
    step: Int,
    energy: Float,
    intensity: Float,
    isDark: Boolean,
    bgBase: Color,
    isMiniature: Boolean
) {
    val w = size.width
    val h = size.height
    val c1 = rgbColor(colors.first)
    val c2 = rgbColor(colors.second)
    val c3 = rgbColor(colors.third)

    val angle = dna.angle + step * 0.65f + t * 0.08f
    val dx = cos(angle) * w * 0.5f
    val dy = sin(angle) * h * 0.5f

    drawRect(color = if (isDark) Color(0xFF0A0D16) else bgBase)
    drawRect(
        brush = Brush.linearGradient(
            colors = if (isDark) {
                listOf(
                    c1.copy(alpha = (0.34f * intensity).coerceAtMost(0.60f)),
                    c2.copy(alpha = (0.28f * intensity).coerceAtMost(0.52f)),
                    c3.copy(alpha = (0.30f * intensity).coerceAtMost(0.55f))
                )
            } else {
                listOf(
                    c1.copy(alpha = (0.24f * intensity).coerceAtMost(0.45f)),
                    c2.copy(alpha = (0.18f * intensity).coerceAtMost(0.36f)),
                    c3.copy(alpha = (0.22f * intensity).coerceAtMost(0.42f))
                )
            },
            start = Offset(w * 0.5f - dx, h * 0.5f - dy),
            end = Offset(w * 0.5f + dx, h * 0.5f + dy)
        )
    )

    // Геометрический крипто-узор (щиты, ромбы, шестиугольники) без текста
    val cell = if (isMiniature) 42f else 96f
    val motifAlpha = ((if (isDark) 0.11f else 0.10f) + energy * 0.08f) * intensity
    val motifColor = (if (isDark) Color.White else c2).copy(alpha = motifAlpha.coerceIn(0.04f, 0.28f))
    val stroke = Stroke(width = if (isMiniature) 1.1f else 1.7f, cap = StrokeCap.Round)

    val cols = (w / cell).toInt() + 2
    val rows = (h / cell).toInt() + 2
    for (r in 0..rows) {
        for (c in 0..cols) {
            val cx = c * cell + (if (r % 2 == 1) cell * 0.5f else 0f)
            val cy = r * cell
            val kind = (r + c + dna.patternVariant) % 3
            val rotDeg = ((r * 19 + c * 31) % 360).toFloat() + step * 18f
            val rad = cell * 0.22f
            rotate(degrees = rotDeg, pivot = Offset(cx, cy)) {
                when (kind) {
                    0 -> {
                        // Щит
                        val p = Path().apply {
                            moveTo(cx, cy - rad)
                            lineTo(cx + rad * 0.8f, cy - rad * 0.45f)
                            lineTo(cx + rad * 0.65f, cy + rad * 0.45f)
                            lineTo(cx, cy + rad)
                            lineTo(cx - rad * 0.65f, cy + rad * 0.45f)
                            lineTo(cx - rad * 0.8f, cy - rad * 0.45f)
                            close()
                        }
                        drawPath(p, color = motifColor, style = stroke)
                    }
                    1 -> {
                        // Ромб-кристалл
                        val p = Path().apply {
                            moveTo(cx, cy - rad)
                            lineTo(cx + rad * 0.72f, cy)
                            lineTo(cx, cy + rad)
                            lineTo(cx - rad * 0.72f, cy)
                            close()
                        }
                        drawPath(p, color = motifColor, style = stroke)
                    }
                    else -> {
                        // Ключ-кольцо
                        drawCircle(color = motifColor, radius = rad * 0.55f, center = Offset(cx, cy), style = stroke)
                        drawCircle(color = motifColor, radius = rad * 0.18f, center = Offset(cx, cy))
                    }
                }
            }
        }
    }
}

/**
 * Мягкий Canvas-фоллбэк для Android 9–12 (API 28–32), где недоступен AGSL RuntimeShader.
 */
private fun DrawScope.drawShaderFallbackCanvas(
    style: ShaderWallpaperStyle,
    dna: WallpaperDna,
    colors: Triple<Triple<Float, Float, Float>, Triple<Float, Float, Float>, Triple<Float, Float, Float>>,
    t: Float,
    energy: Float,
    intensity: Float,
    isDark: Boolean,
    bgBase: Color
) {
    val w = size.width
    val h = size.height
    drawRect(color = if (isDark) Color(0xFF06080E) else bgBase)

    val c1 = rgbColor(colors.first)
    val c2 = rgbColor(colors.second)
    val c3 = rgbColor(colors.third)

    val shift = sin(t * 0.35f + dna.phase) * 0.14f
    val a1 = ((if (isDark) 0.42f else 0.28f) + energy * 0.22f) * intensity
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(c1.copy(alpha = a1.coerceAtMost(0.75f)), Color.Transparent),
            center = Offset(w * (0.30f + shift), h * (0.34f - shift * 0.6f)),
            radius = w * 0.85f
        ),
        radius = w * 0.85f,
        center = Offset(w * (0.30f + shift), h * (0.34f - shift * 0.6f))
    )
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(c2.copy(alpha = (a1 * 0.85f).coerceAtMost(0.68f)), Color.Transparent),
            center = Offset(w * (0.74f - shift), h * (0.64f + shift * 0.5f)),
            radius = w * 0.82f
        ),
        radius = w * 0.82f,
        center = Offset(w * (0.74f - shift), h * (0.64f + shift * 0.5f))
    )
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(c3.copy(alpha = (a1 * 0.72f).coerceAtMost(0.60f)), Color.Transparent),
            center = Offset(w * 0.52f, h * (0.50f + shift)),
            radius = w * 0.65f
        ),
        radius = w * 0.65f,
        center = Offset(w * 0.52f, h * (0.50f + shift))
    )
    if (style == ShaderWallpaperStyle.ECO_PLASMA_ECLIPSE) {
        val r = minOf(w, h) * 0.28f
        drawCircle(
            color = c1.copy(alpha = (0.48f + energy * 0.35f).coerceAtMost(0.85f)),
            radius = r,
            center = Offset(w * 0.5f, h * 0.48f),
            style = Stroke(width = 6f + energy * 8f)
        )
    }
}
