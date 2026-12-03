package com.anongram.app.features.settings.security.ui.components

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import com.anongram.app.core.theme.AnonGramScheme
import com.anongram.app.core.theme.ThemePaletteEngine
import com.anongram.app.core.theme.ThemeTintMode

/**
 * Палитра шейдерного щит-орба (`anongram_shield.html`) для конкретной темы приложения:
 * - `pairPrimary` / `pairSecondary`: основные два переливающихся цвета темы;
 * - `layerColors`: 6 цветов для 3 слоёв шейдера (`vColor[0..5]`);
 * - `isLight`: адаптация контраста и бликов под белые/светлые темы;
 * - `isMonochromeYinYang`: контрастный чёрно-белый кунг-фу режим «Инь и Ян»;
 * - `isRainbow`: непрерывный полноспектральный перелив всех цветов радуги.
 */
@Immutable
data class ShieldOrbPalette(
    val pairPrimary: Color,
    val pairSecondary: Color,
    val layerColors: List<Color>,
    val backgroundColor: Color,
    val isLight: Boolean,
    val isMonochromeYinYang: Boolean,
    val isRainbow: Boolean
)

object ShieldOrbPaletteResolver {

    val rainbowSpectrum: List<Color> = listOf(
        Color(0xFFFF1744), // Красный
        Color(0xFFFF6D00), // Оранжевый
        Color(0xFFFFEA00), // Жёлтый
        Color(0xFF00E676), // Зелёный
        Color(0xFF00E5FF), // Голубой
        Color(0xFF2979FF), // Синий
        Color(0xFFAA00FF)  // Фиолетовый
    )

    private val rainbowLightSpectrum: List<Color> = listOf(
        Color(0xFFE11D48),
        Color(0xFFEA580C),
        Color(0xFFCA8A04),
        Color(0xFF059669),
        Color(0xFF0284C7),
        Color(0xFF2563EB),
        Color(0xFF7C3AED)
    )

    private fun twoTone(
        primary: Color,
        secondary: Color,
        mid: Color = blend(primary, secondary, 0.45f),
        bg: Color,
        isLight: Boolean,
        isMono: Boolean = false,
        isRainbow: Boolean = false
    ): ShieldOrbPalette = ShieldOrbPalette(
        pairPrimary = primary,
        pairSecondary = secondary,
        layerColors = listOf(
            primary,
            mid,
            secondary,
            secondary,
            primary,
            blend(secondary, primary, 0.28f)
        ),
        backgroundColor = bg,
        isLight = isLight,
        isMonochromeYinYang = isMono,
        isRainbow = isRainbow
    )

    fun resolve(scheme: AnonGramScheme): ShieldOrbPalette {
        val isLight = !scheme.isDark
        val bg = scheme.background

        // 1. Все 4 варианта Радуги -> основной радужный орб ввода пароля
        if (scheme.isRainbow) {
            val spec = if (isLight) rainbowLightSpectrum else rainbowSpectrum
            return ShieldOrbPalette(
                pairPrimary = spec[4],
                pairSecondary = spec[6],
                layerColors = listOf(spec[0], spec[2], spec[4], spec[1], spec[3], spec[6]),
                backgroundColor = bg,
                isLight = isLight,
                isMonochromeYinYang = false,
                isRainbow = true
            )
        }

        // 2. Монохромные Ч/Б (Кунг-Фу Инь и Ян) и Б/Ч (Светлый Инь и Ян)
        if (scheme.id == "monochrome_noir" ||
            (scheme.spec.tintMode == ThemeTintMode.MONOCHROME && scheme.isDark) ||
            (scheme.isDark && scheme.spec.saturation < 0.08f && scheme.id.startsWith("custom:"))
        ) {
            return ShieldOrbPalette(
                pairPrimary = Color(0xFFFFFFFF),
                pairSecondary = Color(0xFF050507),
                layerColors = listOf(
                    Color(0xFFFFFFFF), // Внешний белый вихрь (Ян)
                    Color(0xFFE5E7EB), // Серебристая дымка
                    Color(0xFFFFFFFF), // Белое сияющее ядро
                    Color(0xFF030305), // Глубокая чёрная тушь (Инь)
                    Color(0xFF111318), // Обсидиановая тень
                    Color(0xFF020203)  // Чистый чёрный контраст
                ),
                backgroundColor = Color(0xFF030406),
                isLight = false,
                isMonochromeYinYang = true,
                isRainbow = false
            )
        }

        if (scheme.id == "monochrome_paper" ||
            (scheme.spec.tintMode == ThemeTintMode.MONOCHROME && !scheme.isDark) ||
            (!scheme.isDark && scheme.spec.saturation < 0.08f && scheme.id.startsWith("custom:"))
        ) {
            return ShieldOrbPalette(
                pairPrimary = Color(0xFF0B0E14),
                pairSecondary = Color(0xFFFFFFFF),
                layerColors = listOf(
                    Color(0xFF090C12), // Чёрная каллиграфическая тушь
                    Color(0xFFCBD5E1), // Жемчужное серебро
                    Color(0xFF18181B), // Графитовый контраст
                    Color(0xFFFFFFFF), // Чистый белый
                    Color(0xFF1E293B), // Глубокий угольный
                    Color(0xFFF8FAFC)  // Бумажный белый
                ),
                backgroundColor = bg,
                isLight = true,
                isMonochromeYinYang = true,
                isRainbow = false
            )
        }

        // 3. Кураторские 2-цветные переливы под каждый пресет темы
        return when (scheme.id) {
            // Системный неоново-фиолетовый AnonGram (Чёрный / Белый по теме Android)
            "anon_violet_dark" -> twoTone(Color(0xFFA855F7), Color(0xFF6D28D9), mid = Color(0xFFD946EF), bg = bg, isLight = false)
            "anon_violet_light" -> twoTone(Color(0xFF7C3AED), Color(0xFFA855F7), mid = Color(0xFF9333EA), bg = bg, isLight = true)

            // Тёмные пресеты
            "cyber_stealth" -> twoTone(Color(0xFF00E5FF), Color(0xFF2563EB), bg = bg, isLight = false)
            "violet_ghost" -> twoTone(Color(0xFF8B5CF6), Color(0xFFEC4899), bg = bg, isLight = false)
            "neon_rose" -> twoTone(Color(0xFFF43F5E), Color(0xFFA855F7), bg = bg, isLight = false)
            "emerald_night" -> twoTone(Color(0xFF10B981), Color(0xFF06B6D4), bg = bg, isLight = false)
            "solar_amber" -> twoTone(Color(0xFFF59E0B), Color(0xFFEA580C), bg = bg, isLight = false)
            "ruby_crimson" -> twoTone(Color(0xFFEF4444), Color(0xFFBE123C), bg = bg, isLight = false)
            "electric_indigo" -> twoTone(Color(0xFF6366F1), Color(0xFF38BDF8), bg = bg, isLight = false)
            "mint_aurora" -> twoTone(Color(0xFF2DD4BF), Color(0xFF10B981), bg = bg, isLight = false)
            "sunset_coral" -> twoTone(Color(0xFFFB7185), Color(0xFFF59E0B), bg = bg, isLight = false)
            "deep_amethyst" -> twoTone(Color(0xFF9333EA), Color(0xFF4F46E5), bg = bg, isLight = false)
            "sakura_os_dark" -> twoTone(Color(0xFFF472B6), Color(0xFFC084FC), bg = bg, isLight = false)
            "cobalt_os_dark" -> twoTone(Color(0xFF3B82F6), Color(0xFF06B6D4), bg = bg, isLight = false)
            "telegram_night" -> twoTone(Color(0xFF38BDF8), Color(0xFF1D4ED8), bg = bg, isLight = false)
            "emerald_os_dark" -> twoTone(Color(0xFF34D399), Color(0xFF0D9488), bg = bg, isLight = false)
            "gold_carbon" -> twoTone(Color(0xFFFACC15), Color(0xFFD97706), bg = bg, isLight = false)
            "crimson_blood" -> twoTone(Color(0xFFE11D48), Color(0xFF9D174D), bg = bg, isLight = false)
            "aurora_os_dark" -> twoTone(Color(0xFF10B981), Color(0xFF8B5CF6), bg = bg, isLight = false)

            // Светлые пресеты (адаптированная контрастная пара под светлый фон)
            "telegram_day" -> twoTone(Color(0xFF0284C7), Color(0xFF2563EB), bg = bg, isLight = true)
            "sakura_os_light" -> twoTone(Color(0xFFDB2777), Color(0xFF9333EA), bg = bg, isLight = true)
            "lavender_day" -> twoTone(Color(0xFF7C3AED), Color(0xFF4F46E5), bg = bg, isLight = true)
            "mint_day" -> twoTone(Color(0xFF059669), Color(0xFF0891B2), bg = bg, isLight = true)
            "peach_daylight" -> twoTone(Color(0xFFEA580C), Color(0xFFE11D48), bg = bg, isLight = true)
            "arctic_frost" -> twoTone(Color(0xFF0EA5E9), Color(0xFF2563EB), bg = bg, isLight = true)
            "aurora_os_light" -> twoTone(Color(0xFF059669), Color(0xFF6366F1), bg = bg, isLight = true)

            // 4. Кастомная/сохранённая тема из цветового круга
            else -> {
                val baseHue = ((scheme.spec.hue % 360f) + 360f).mod(360f)
                val secondHue = (baseHue + 46f).mod(360f)
                val sat = scheme.spec.saturation.coerceIn(0.65f, 1f)
                val lig = if (isLight) 0.44f else 0.52f
                val p1 = ThemePaletteEngine.hslToColor(baseHue, sat, lig)
                val p2 = ThemePaletteEngine.hslToColor(secondHue, sat, lig)
                twoTone(p1, p2, bg = bg, isLight = isLight)
            }
        }
    }

    /**
     * Сдвигает 6 цветов радуги во времени для плавного непрерывного перелива.
     */
    fun computeAnimatedColors(palette: ShieldOrbPalette, timeSec: Float): FloatArray {
        val out = FloatArray(18)
        if (palette.isRainbow) {
            val spec = if (palette.isLight) rainbowLightSpectrum else rainbowSpectrum
            val n = spec.size
            val phase = (timeSec * 0.42f) % n
            for (slot in 0 until 6) {
                val pos = (phase + slot * (n.toFloat() / 6f)) % n
                val i0 = pos.toInt() % n
                val i1 = (i0 + 1) % n
                val f = pos - pos.toInt()
                val c0 = spec[i0]
                val c1 = spec[i1]
                out[slot * 3] = c0.red + (c1.red - c0.red) * f
                out[slot * 3 + 1] = c0.green + (c1.green - c0.green) * f
                out[slot * 3 + 2] = c0.blue + (c1.blue - c0.blue) * f
            }
        } else {
            val list = palette.layerColors
            for (slot in 0 until 6) {
                val c = list[slot]
                out[slot * 3] = c.red
                out[slot * 3 + 1] = c.green
                out[slot * 3 + 2] = c.blue
            }
        }
        return out
    }

    private fun blend(a: Color, b: Color, t: Float): Color {
        val k = t.coerceIn(0f, 1f)
        return Color(
            red = a.red + (b.red - a.red) * k,
            green = a.green + (b.green - a.green) * k,
            blue = a.blue + (b.blue - a.blue) * k,
            alpha = 1f
        )
    }
}
