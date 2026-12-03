package com.anongram.app.core.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/**
 * Полная цветовая схема AnonGram.
 *
 * Изолированный единый источник всех цветов интерфейса:
 * - фоны экранов и поверхности (`background`, `surface`, `card`, `islandBg`);
 * - ввод, редактор и эмодзи (`inputBg`, `editorBg`, `emojiPanelBg`, `bannerBg`);
 * - пузыри сообщений (`outgoingBubbleStart/End`, `incomingBubbleBg`, `replyStrip*`, `selectedGlow`);
 * - акценты и автоконтраст (`accent`, `accentDim`, `onAccent`, `textPrimary`).
 */
@Immutable
data class AnonGramScheme(
    val id: String,
    val displayName: String,
    val accent: Color,
    val accentDim: Color,
    val isDark: Boolean = true,
    val isRainbow: Boolean = false,
    val isRainbowLive: Boolean = false,
    val spec: ThemeSpec = ThemeSpec(),
    val background: Color = Color(0xFF05070A),
    val surface: Color = Color(0xFF0A0F18),
    val card: Color = Color(0xFF10141E),
    val cardBorder: Color = Color(0x1AFFFFFF),
    val islandBg: Color = Color(0xFF10131B),
    val islandBorder: Color = Color(0x24FFFFFF),
    val bannerBg: Color = Color(0xF01C1F26),
    val overlayScrim: Color = Color(0xCC040508),
    val inputBg: Color = Color(0xFF10131B),
    val inputBorder: Color = Color(0x24FFFFFF),
    val editorBg: Color = Color(0xFF05070A),
    val editorSurface: Color = Color(0xFF141419),
    val emojiPanelBg: Color = Color(0xFF0A0F18),
    val accentSoft: Color = accent.copy(alpha = 0.16f),
    val onAccent: Color = Color(0xFF0A0C10),
    val textPrimary: Color = Color(0xFFFFFFFF),
    val textSecondary: Color = Color(0xFF94A3B8),
    val textMuted: Color = Color(0xFF64748B),
    val divider: Color = Color(0x18FFFFFF),
    val outgoingBubbleStart: Color = Color(0xFF281C3D),
    val outgoingBubbleEnd: Color = Color(0xFF201633),
    val outgoingBubbleBorder: Color = accent.copy(alpha = 0.40f),
    val outgoingText: Color = Color(0xFFFFFFFF),
    val incomingBubbleBg: Color = Color(0xFF10141E),
    val incomingBubbleBorder: Color = Color(0x18FFFFFF),
    val incomingText: Color = Color(0xFFFFFFFF),
    val replyStripIncoming: Color = Color(0xFF0B121E),
    val replyStripOutgoing: Color = Color(0xFF081A2C),
    val selectedBubbleBg: Color = Color(0xFF3F2B66),
    val selectedGlow: Color = Color(0xFF8B5CF6)
)

/**
 * Каталог кураторских тем (Тёмные, Монохром Ч/Б и Б/Ч, Светлые, Полная ОС палитра).
 * Для сотен пользовательских комбинаций также поддерживает `custom:<ThemeSpec.encode()>`.
 */
object AnonGramThemes {

    const val SYSTEM_VIOLET_THEME_ID = "system_violet"

    private fun preset(
        id: String,
        name: String,
        polarity: ThemePolarity,
        tintMode: ThemeTintMode,
        bubbleStyle: BubbleColorStyle,
        hue: Float,
        sat: Float = 0.86f
    ): AnonGramScheme = ThemePaletteEngine.buildScheme(
        id = id,
        displayName = name,
        spec = ThemeSpec(
            polarity = polarity,
            tintMode = tintMode,
            bubbleStyle = bubbleStyle,
            hue = hue,
            saturation = sat
        )
    )

    // --- Фирменные системные темы AnonGram (адаптируются к светлой/тёмной теме ОС: чистый чёрный/белый + неоново-фиолетовый) ---
    val AnonVioletDark = preset(
        "anon_violet_dark",
        "Anon Violet (Dark)",
        ThemePolarity.DARK,
        ThemeTintMode.AMOLED_ACCENT,
        BubbleColorStyle.GRADIENT,
        hue = 272f,
        sat = 0.94f
    ).copy(
        background = Color(0xFF000000),
        surface = Color(0xFF09090D),
        card = Color(0xFF111118),
        cardBorder = Color(0x3DA855F7),
        islandBg = Color(0xFF12121A),
        islandBorder = Color(0x47C084FC),
        bannerBg = Color(0xF5111118),
        overlayScrim = Color(0xD9000000),
        inputBg = Color(0xFF101016),
        inputBorder = Color(0x40A855F7),
        editorBg = Color(0xFF000000),
        editorSurface = Color(0xFF12121A),
        emojiPanelBg = Color(0xFF0B0B10),
        accent = Color(0xFFA855F7),
        accentDim = Color(0xFF7C3AED),
        accentSoft = Color(0xFFA855F7).copy(alpha = 0.20f),
        onAccent = Color(0xFFFFFFFF),
        textPrimary = Color(0xFFFFFFFF),
        textSecondary = Color(0xFFB4B4C4),
        textMuted = Color(0xFF717184),
        divider = Color(0x22FFFFFF),
        outgoingBubbleStart = Color(0xFF9333EA),
        outgoingBubbleEnd = Color(0xFF7C3AED),
        outgoingBubbleBorder = Color(0x66C084FC),
        outgoingText = Color(0xFFFFFFFF),
        incomingBubbleBg = Color(0xFF121218),
        incomingBubbleBorder = Color(0x28A855F7),
        incomingText = Color(0xFFFFFFFF),
        selectedBubbleBg = Color(0xFF3B1A6E),
        selectedGlow = Color(0xFFD946EF)
    )

    val AnonVioletLight = preset(
        "anon_violet_light",
        "Anon Violet (Light)",
        ThemePolarity.LIGHT,
        ThemeTintMode.AMOLED_ACCENT,
        BubbleColorStyle.GRADIENT,
        hue = 272f,
        sat = 0.92f
    ).copy(
        background = Color(0xFFFFFFFF),
        surface = Color(0xFFF9F9FB),
        card = Color(0xFFF3F3F7),
        cardBorder = Color(0x2E7C3AED),
        islandBg = Color(0xFFFFFFFF),
        islandBorder = Color(0x389333EA),
        bannerBg = Color(0xF5F7F7FB),
        overlayScrim = Color(0xB308080D),
        inputBg = Color(0xFFF4F4F8),
        inputBorder = Color(0x307C3AED),
        editorBg = Color(0xFFFFFFFF),
        editorSurface = Color(0xFFF3F3F7),
        emojiPanelBg = Color(0xFFF7F7FA),
        accent = Color(0xFF7C3AED),
        accentDim = Color(0xFFA855F7),
        accentSoft = Color(0xFF8B5CF6).copy(alpha = 0.14f),
        onAccent = Color(0xFFFFFFFF),
        textPrimary = Color(0xFF0A0A0F),
        textSecondary = Color(0xFF525263),
        textMuted = Color(0xFF808094),
        divider = Color(0x18000000),
        outgoingBubbleStart = Color(0xFF7C3AED),
        outgoingBubbleEnd = Color(0xFF9333EA),
        outgoingBubbleBorder = Color(0x47A855F7),
        outgoingText = Color(0xFFFFFFFF),
        incomingBubbleBg = Color(0xFFF2F2F7),
        incomingBubbleBorder = Color(0x227C3AED),
        incomingText = Color(0xFF0A0A0F),
        selectedBubbleBg = Color(0xFFE7DAFF),
        selectedGlow = Color(0xFF9333EA)
    )

    fun resolveSystemViolet(isSystemDark: Boolean): AnonGramScheme =
        if (isSystemDark) AnonVioletDark else AnonVioletLight

    // --- Базовые строгие Ч/Б и Б/Ч ---
    val MonochromeNoir = preset(
        "monochrome_noir", "Ч/Б Noir", ThemePolarity.DARK, ThemeTintMode.MONOCHROME, BubbleColorStyle.OUTLINE, 0f, 0f
    )
    val MonochromePaper = preset(
        "monochrome_paper", "Б/Ч Paper", ThemePolarity.LIGHT, ThemeTintMode.MONOCHROME, BubbleColorStyle.GRADIENT, 0f, 0f
    )

    // --- Классические 10 тем (совместимость ID) ---
    val CyberStealth = preset(
        "cyber_stealth", "Cyber Stealth", ThemePolarity.DARK, ThemeTintMode.AMOLED_ACCENT, BubbleColorStyle.TINTED, 186f, 0.96f
    )
    val VioletGhost = preset(
        "violet_ghost", "Violet Ghost", ThemePolarity.DARK, ThemeTintMode.SOFT_OS, BubbleColorStyle.TINTED, 260f, 0.88f
    )
    val NeonRose = preset(
        "neon_rose", "Neon Rose", ThemePolarity.DARK, ThemeTintMode.SOFT_OS, BubbleColorStyle.GRADIENT, 338f, 0.84f
    )
    val EmeraldNight = preset(
        "emerald_night", "Emerald Night", ThemePolarity.DARK, ThemeTintMode.AMOLED_ACCENT, BubbleColorStyle.TINTED, 158f, 0.82f
    )
    val SolarAmber = preset(
        "solar_amber", "Solar Amber", ThemePolarity.DARK, ThemeTintMode.AMOLED_ACCENT, BubbleColorStyle.TINTED, 38f, 0.92f
    )
    val RubyCrimson = preset(
        "ruby_crimson", "Ruby Crimson", ThemePolarity.DARK, ThemeTintMode.SOFT_OS, BubbleColorStyle.TINTED, 0f, 0.84f
    )
    val ElectricIndigo = preset(
        "electric_indigo", "Electric Indigo", ThemePolarity.DARK, ThemeTintMode.SOFT_OS, BubbleColorStyle.GRADIENT, 238f, 0.86f
    )
    val MintAurora = preset(
        "mint_aurora", "Mint Aurora", ThemePolarity.DARK, ThemeTintMode.AMOLED_ACCENT, BubbleColorStyle.TINTED, 173f, 0.80f
    )
    val SunsetCoral = preset(
        "sunset_coral", "Sunset Coral", ThemePolarity.DARK, ThemeTintMode.SOFT_OS, BubbleColorStyle.GRADIENT, 8f, 0.90f
    )
    val DeepAmethyst = preset(
        "deep_amethyst", "Deep Amethyst", ThemePolarity.DARK, ThemeTintMode.FULL_OS, BubbleColorStyle.TINTED, 272f, 0.82f
    )

    // --- Полная ОС палитра (весь экран в одном тоне) ---
    val SakuraOsDark = preset(
        "sakura_os_dark", "Розовая ОС (Тёмная)", ThemePolarity.DARK, ThemeTintMode.FULL_OS, BubbleColorStyle.GRADIENT, 336f, 0.80f
    )
    val CobaltOsDark = preset(
        "cobalt_os_dark", "Кобальт ОС", ThemePolarity.DARK, ThemeTintMode.FULL_OS, BubbleColorStyle.GRADIENT, 214f, 0.88f
    )
    val TelegramNight = preset(
        "telegram_night", "Telegram Ночь", ThemePolarity.DARK, ThemeTintMode.FULL_OS, BubbleColorStyle.TINTED, 210f, 0.72f
    )
    val EmeraldOsDark = preset(
        "emerald_os_dark", "Изумруд ОС", ThemePolarity.DARK, ThemeTintMode.FULL_OS, BubbleColorStyle.GRADIENT, 154f, 0.78f
    )
    val GoldCarbon = preset(
        "gold_carbon", "Золото на Чёрном", ThemePolarity.DARK, ThemeTintMode.AMOLED_ACCENT, BubbleColorStyle.OUTLINE, 45f, 0.94f
    )
    val CrimsonBlood = preset(
        "crimson_blood", "Вишня ОС", ThemePolarity.DARK, ThemeTintMode.FULL_OS, BubbleColorStyle.TINTED, 352f, 0.76f
    )

    // --- Светлые темы ---
    val TelegramDay = preset(
        "telegram_day", "Telegram День", ThemePolarity.LIGHT, ThemeTintMode.SOFT_OS, BubbleColorStyle.GRADIENT, 206f, 0.88f
    )
    val SakuraOsLight = preset(
        "sakura_os_light", "Розовая ОС (Светлая)", ThemePolarity.LIGHT, ThemeTintMode.FULL_OS, BubbleColorStyle.TINTED, 338f, 0.74f
    )
    val LavenderDay = preset(
        "lavender_day", "Лаванда День", ThemePolarity.LIGHT, ThemeTintMode.FULL_OS, BubbleColorStyle.GRADIENT, 265f, 0.78f
    )
    val MintDay = preset(
        "mint_day", "Мята День", ThemePolarity.LIGHT, ThemeTintMode.SOFT_OS, BubbleColorStyle.TINTED, 166f, 0.76f
    )
    val PeachDaylight = preset(
        "peach_daylight", "Персик День", ThemePolarity.LIGHT, ThemeTintMode.FULL_OS, BubbleColorStyle.GRADIENT, 18f, 0.84f
    )
    val ArcticFrost = preset(
        "arctic_frost", "Арктика Свет", ThemePolarity.LIGHT, ThemeTintMode.AMOLED_ACCENT, BubbleColorStyle.OUTLINE, 196f, 0.86f
    )

    val AuroraOsDark = preset(
        "aurora_os_dark", "Аврора ОС (Тёмная)", ThemePolarity.DARK, ThemeTintMode.FULL_OS, BubbleColorStyle.GRADIENT, 168f, 0.86f
    )
    val AuroraOsLight = preset(
        "aurora_os_light", "Аврора ОС (Светлая)", ThemePolarity.LIGHT, ThemeTintMode.FULL_OS, BubbleColorStyle.GRADIENT, 170f, 0.82f
    )

    val rainbowColors: List<Color> = listOf(
        Color(0xFFE11D48), // Красный
        Color(0xFFEA580C), // Оранжевый
        Color(0xFFD97706), // Жёлтый
        Color(0xFF059669), // Зелёный
        Color(0xFF0284C7), // Голубой
        Color(0xFF2563EB), // Синий
        Color(0xFF7C3AED)  // Фиолетовый
    )

    private fun rainbowPreset(
        id: String,
        name: String,
        polarity: ThemePolarity,
        live: Boolean
    ): AnonGramScheme {
        val isDark = polarity == ThemePolarity.DARK
        return ThemePaletteEngine.buildScheme(
            id = id,
            displayName = name,
            spec = ThemeSpec(
                polarity = polarity,
                tintMode = ThemeTintMode.FULL_OS,
                bubbleStyle = BubbleColorStyle.GRADIENT,
                hue = 196f,
                saturation = if (isDark) 0.88f else 0.82f
            )
        ).copy(
            isRainbow = true,
            isRainbowLive = live,
            background = if (isDark) Color(0xFF0A0B14) else Color(0xFFF3F6FF),
            surface = if (isDark) Color(0x7810121E) else Color(0x88FFFFFF),
            card = if (isDark) Color(0x8A131524) else Color(0x99FFFFFF),
            islandBg = if (isDark) Color(0x9E16192A) else Color(0xADFFFFFF),
            inputBg = if (isDark) Color(0x99121522) else Color(0xA6FFFFFF),
            cardBorder = if (isDark) Color(0x4D38BDF8) else Color(0x3D6366F1),
            islandBorder = if (isDark) Color(0x55EC4899) else Color(0x440284C7),
            accent = rainbowColors[4],
            accentDim = rainbowColors[6],
            accentSoft = rainbowColors[4].copy(alpha = if (isDark) 0.22f else 0.16f),
            outgoingBubbleStart = rainbowColors.first(),
            outgoingBubbleEnd = rainbowColors.last(),
            outgoingBubbleBorder = if (isDark) Color(0x66FFFFFF) else Color(0x3D000000),
            outgoingText = Color(0xFFFFFFFF),
            selectedGlow = rainbowColors[0]
        )
    }

    val RainbowStaticDark = rainbowPreset(
        id = "rainbow_static_dark",
        name = "Радуга ОС (Тёмная)",
        polarity = ThemePolarity.DARK,
        live = false
    )

    val RainbowLiveDark = rainbowPreset(
        id = "rainbow_live_dark",
        name = "Радуга ОС · Живая (Тёмная)",
        polarity = ThemePolarity.DARK,
        live = true
    )

    val RainbowStaticLight = rainbowPreset(
        id = "rainbow_static_light",
        name = "Радуга ОС (Светлая)",
        polarity = ThemePolarity.LIGHT,
        live = false
    )

    val RainbowLiveLight = rainbowPreset(
        id = "rainbow_live_light",
        name = "Радуга ОС · Живая (Светлая)",
        polarity = ThemePolarity.LIGHT,
        live = true
    )

    val all: List<AnonGramScheme> = listOf(
        AnonVioletDark,
        AnonVioletLight,
        CyberStealth,
        RainbowLiveDark,
        RainbowStaticDark,
        RainbowLiveLight,
        RainbowStaticLight,
        AuroraOsDark,
        AuroraOsLight,
        MonochromeNoir,
        MonochromePaper,
        SakuraOsDark,
        SakuraOsLight,
        TelegramNight,
        TelegramDay,
        VioletGhost,
        NeonRose,
        CobaltOsDark,
        EmeraldOsDark,
        MintDay,
        LavenderDay,
        GoldCarbon,
        CrimsonBlood,
        PeachDaylight,
        ArcticFrost,
        EmeraldNight,
        SolarAmber,
        RubyCrimson,
        ElectricIndigo,
        MintAurora,
        SunsetCoral,
        DeepAmethyst
    )

    fun byId(id: String): AnonGramScheme = byId(id, isSystemDark = true)

    fun byId(id: String, isSystemDark: Boolean): AnonGramScheme {
        if (id == SYSTEM_VIOLET_THEME_ID) {
            return resolveSystemViolet(isSystemDark)
        }
        if (id.startsWith("custom:")) {
            val code = id.removePrefix("custom:")
            ThemeSpec.decodeOrNull(code)?.let { spec ->
                return ThemePaletteEngine.buildScheme(id = id, displayName = "Custom", spec = spec)
            }
        }
        return all.firstOrNull { it.id == id } ?: resolveSystemViolet(isSystemDark)
    }
}
