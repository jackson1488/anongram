package com.anongram.app.features.wallpapers.shaders

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import kotlin.math.PI
import kotlin.math.abs

/**
 * Каталог всех процедурных и GPU-шейдерных обоев (чистые обои без отпечатков и наложений текста).
 */
enum class ShaderWallpaperStyle(
    val id: String,
    val isGpuShader: Boolean
) {
    FAZA_DYNAMIC("faza_dynamic", isGpuShader = false),
    ECO_KINETIC_SILK("eco_kinetic_silk", isGpuShader = true),
    ECO_PLASMA_ECLIPSE("eco_plasma_eclipse", isGpuShader = true),
    CRYPTO_TOPOGRAPHY("crypto_topography", isGpuShader = true),
    FERROFLUID_SILK("ferrofluid_silk", isGpuShader = true),
    SPATIAL_GLASS("spatial_glass", isGpuShader = true),
    LIQUID_CAUSTICS("liquid_caustics", isGpuShader = true),
    AURORA_SILK("aurora_silk", isGpuShader = true),
    CONSTELLATIONS("constellations", isGpuShader = false),
    CRYPTO_PATTERN("crypto_pattern", isGpuShader = false);

    companion object {
        fun fromId(id: String?): ShaderWallpaperStyle =
            entries.firstOrNull { it.id == id } ?: FAZA_DYNAMIC
    }
}

enum class ShaderMotionMode(val id: String) {
    /** 0 FPS / 0% GPU в покое, плавно оживает при наборе и отправке сообщения. */
    ECO_SLEEP("eco"),
    /** Постоянное плавное движение. */
    LIVE("live"),
    /** Полностью статичный кадр (0% GPU). */
    STATIC("static");

    companion object {
        fun fromId(id: String?): ShaderMotionMode =
            entries.firstOrNull { it.id == id } ?: ECO_SLEEP
    }
}

enum class ShaderPaletteMode(val id: String) {
    /** Детерминированная симметричная палитра из пары публичных ключей (`Алиса ↔ Боб`). */
    KEY_PAIR("key_pair"),
    /** Палитра из текущей темы оформления приложения. */
    APP_THEME("app_theme");

    companion object {
        fun fromId(id: String?): ShaderPaletteMode =
            entries.firstOrNull { it.id == id } ?: KEY_PAIR
    }
}

/**
 * Полная конфигурация шейдерных обоев (хранится компактной строкой в `wallpapers.source_value`).
 */
data class ShaderWallpaperConfig(
    val styleId: String = ShaderWallpaperStyle.FAZA_DYNAMIC.id,
    val motionMode: ShaderMotionMode = ShaderMotionMode.ECO_SLEEP,
    val paletteMode: ShaderPaletteMode = ShaderPaletteMode.KEY_PAIR,
    val reactToTyping: Boolean = true,
    val speed: Float = 1.0f,
    val intensity: Float = 1.0f
) {
    val style: ShaderWallpaperStyle
        get() = ShaderWallpaperStyle.fromId(styleId)

    fun encode(): String {
        val sp = (speed.coerceIn(0.4f, 1.8f) * 100f).toInt()
        val inten = (intensity.coerceIn(0.4f, 1.4f) * 100f).toInt()
        val react = if (reactToTyping) 1 else 0
        return "v1|s=${style.id}|m=${motionMode.id}|p=${paletteMode.id}|r=$react|sp=$sp|in=$inten"
    }

    companion object {
        val Default = ShaderWallpaperConfig()

        fun decode(raw: String?): ShaderWallpaperConfig {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isEmpty()) return Default
            if (!trimmed.contains("|")) {
                return Default.copy(styleId = ShaderWallpaperStyle.fromId(trimmed).id)
            }
            val map = linkedMapOf<String, String>()
            trimmed.split("|").forEach { part ->
                val eq = part.indexOf('=')
                if (eq > 0 && eq < part.lastIndex) {
                    map[part.substring(0, eq)] = part.substring(eq + 1)
                }
            }
            val style = ShaderWallpaperStyle.fromId(map["s"])
            val motion = ShaderMotionMode.fromId(map["m"])
            val palette = ShaderPaletteMode.fromId(map["p"])
            val react = (map["r"]?.toIntOrNull() ?: 1) != 0
            val speed = ((map["sp"]?.toIntOrNull() ?: 100) / 100f).coerceIn(0.4f, 1.8f)
            val intensity = ((map["in"]?.toIntOrNull() ?: 100) / 100f).coerceIn(0.4f, 1.4f)
            return ShaderWallpaperConfig(
                styleId = style.id,
                motionMode = motion,
                paletteMode = palette,
                reactToTyping = react,
                speed = speed,
                intensity = intensity
            )
        }
    }
}

/**
 * Детерминированная геометрия и палитра, вычисленная из `SHA-256(sort(pubKeyA, pubKeyB))`.
 * Все значения строго симметричны: `derive(A, B) == derive(B, A)`.
 */
data class WallpaperDna(
    val c1Rgb: Triple<Float, Float, Float>,
    val c2Rgb: Triple<Float, Float, Float>,
    val c3Rgb: Triple<Float, Float, Float>,
    val hue1: Float,
    val hue2: Float,
    val hue3: Float,
    val angle: Float,
    val scale: Float,
    val phase: Float,
    val harmonic: Float,
    val fold0: Float,
    val fold1: Float,
    val twist0: Float,
    val twist1: Float,
    val phase0: Float,
    val phase1: Float,
    val height0: Float,
    val height1: Float,
    val nodeCoords: List<Pair<Float, Float>>,
    val lissajousA: Int,
    val lissajousB: Int,
    val patternVariant: Int,
    val dustSeeds: List<Triple<Float, Float, Float>>
)

object KeyWallpaperDna {

    fun normalizeKey(raw: String?): String =
        raw?.trim()
            ?.lowercase()
            ?.removePrefix("dm_")
            ?.removePrefix("p2p_")
            ?.removePrefix("0x")
            ?.trim()
            .orEmpty()

    /**
     * Вычисляет симметричный 32-байтовый seed для пары ключей:
     * `Alice ↔ Bob` и `Bob ↔ Alice` всегда дают один и тот же результат.
     */
    fun deriveSeedBytes(keyA: String?, keyB: String?): ByteArray {
        val a = normalizeKey(keyA).ifEmpty { "self" }
        val b = normalizeKey(keyB).ifEmpty { a }
        val (first, second) = if (a <= b) a to b else b to a
        val input = "anongram/shader-wallpaper/v1|$first|$second"
        return MessageDigest.getInstance("SHA-256")
            .digest(input.toByteArray(StandardCharsets.UTF_8))
    }

    fun derive(myKey: String?, peerKey: String?): WallpaperDna {
        val h = deriveSeedBytes(myKey, peerKey)
        fun u8(idx: Int): Int = h[idx % h.size].toInt() and 0xFF
        fun norm(idx: Int): Float = u8(idx) / 255f

        val baseHue = ((u8(0) shl 8) or u8(1)) % 360
        val spread1 = 42f + norm(2) * 88f
        val spread2 = 135f + norm(3) * 110f
        val h1 = baseHue.toFloat()
        val h2 = (baseHue + spread1) % 360f
        val h3 = (baseHue + spread2) % 360f

        val s1 = 0.72f + norm(4) * 0.22f
        val s2 = 0.68f + norm(5) * 0.25f
        val s3 = 0.76f + norm(6) * 0.20f

        val l1 = 0.56f + norm(7) * 0.14f
        val l2 = 0.50f + norm(8) * 0.14f
        val l3 = 0.60f + norm(9) * 0.12f

        val c1 = hslToRgb(h1, s1, l1)
        val c2 = hslToRgb(h2, s2, l2)
        val c3 = hslToRgb(h3, s3, l3)

        val angle = norm(10) * (2f * PI.toFloat())
        val scale = 1.15f + norm(11) * 1.15f
        val phase = norm(12) * (2f * PI.toFloat())
        val harmonic = 2f + (u8(13) % 5).toFloat()

        val fold0 = 0.85f + norm(14) * 0.65f
        val fold1 = 0.80f + norm(15) * 0.70f
        val twist0 = 0.95f + norm(16) * 1.05f
        val twist1 = 0.90f + norm(17) * 1.10f
        val phase0 = norm(18) * (2f * PI.toFloat())
        val phase1 = norm(19) * (2f * PI.toFloat())
        val height0 = 0.11f + norm(20) * 0.065f
        val height1 = 0.10f + norm(21) * 0.065f

        val nodes = List(16) { i ->
            val bx = u8((i * 2 + 2) % 32)
            val by = u8((i * 2 + 17) % 32)
            val x = 0.10f + (bx / 255f) * 0.80f
            val y = 0.12f + (by / 255f) * 0.76f
            x to y
        }

        val lissA = 2 + (u8(22) % 4)
        val lissB = 3 + (u8(23) % 4)
        val patternVariant = u8(24) % 4

        val dust = List(28) { i ->
            val dx = ((u8(i % 32) * 37 + i * 73) % 255) / 255f
            val dy = ((u8((i + 11) % 32) * 53 + i * 41) % 255) / 255f
            val dep = 0.25f + (((u8((i + 23) % 32) + i * 19) % 255) / 255f) * 0.75f
            Triple(dx, dy, dep)
        }

        return WallpaperDna(
            c1Rgb = c1,
            c2Rgb = c2,
            c3Rgb = c3,
            hue1 = h1,
            hue2 = h2,
            hue3 = h3,
            angle = angle,
            scale = scale,
            phase = phase,
            harmonic = harmonic,
            fold0 = fold0,
            fold1 = fold1,
            twist0 = twist0,
            twist1 = twist1,
            phase0 = phase0,
            phase1 = phase1,
            height0 = height0,
            height1 = height1,
            nodeCoords = nodes,
            lissajousA = lissA,
            lissajousB = lissB,
            patternVariant = patternVariant,
            dustSeeds = dust
        )
    }

    fun hslToRgb(hDeg: Float, s: Float, l: Float): Triple<Float, Float, Float> {
        val h = ((hDeg % 360f) + 360f) % 360f
        val c = (1f - abs(2f * l - 1f)) * s
        val x = c * (1f - abs((h / 60f) % 2f - 1f))
        val m = l - c / 2f
        val (r1, g1, b1) = when {
            h < 60f -> Triple(c, x, 0f)
            h < 120f -> Triple(x, c, 0f)
            h < 180f -> Triple(0f, c, x)
            h < 240f -> Triple(0f, x, c)
            h < 300f -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        return Triple(
            (r1 + m).coerceIn(0f, 1f),
            (g1 + m).coerceIn(0f, 1f),
            (b1 + m).coerceIn(0f, 1f)
        )
    }
}

/**
 * Шина импульсов для Eco-режима шейдерных обоев:
 * будит обои мягкой волной при наборе текста или отправке/получении сообщения.
 */
data class WallpaperPulseEvent(
    val chatId: String,
    val strength: Float,
    val timestampMs: Long = System.currentTimeMillis()
)

object WallpaperPulseBus {
    private val _events = MutableSharedFlow<WallpaperPulseEvent>(extraBufferCapacity = 32)
    val events: SharedFlow<WallpaperPulseEvent> = _events.asSharedFlow()

    fun emitTyping(chatId: String) {
        _events.tryEmit(WallpaperPulseEvent(chatId = chatId, strength = 0.55f))
    }

    fun emitMessage(chatId: String) {
        _events.tryEmit(WallpaperPulseEvent(chatId = chatId, strength = 1.0f))
    }
}
