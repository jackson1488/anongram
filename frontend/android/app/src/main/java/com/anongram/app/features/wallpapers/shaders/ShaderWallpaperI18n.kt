package com.anongram.app.features.wallpapers.shaders

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.anongram.app.core.i18n.AppLanguage
import com.anongram.app.core.i18n.LanguageSettingsStore

data class ShaderWallpaperStrings(
    val sectionTitle: String,
    val sectionSubtitle: String,
    val screenTitle: String,
    val back: String,
    val stylesHeader: String,
    val settingsHeader: String,
    val motionModeLabel: String,
    val motionEco: String,
    val motionLive: String,
    val motionStatic: String,
    val motionEcoHint: String,
    val paletteModeLabel: String,
    val paletteKeyPair: String,
    val paletteAppTheme: String,
    val paletteKeyPairHint: String,
    val reactToTypingTitle: String,
    val reactToTypingDesc: String,
    val speedLabel: String,
    val intensityLabel: String,
    val dimLabel: String,
    val blurTitle: String,
    val motionParallaxTitle: String,
    val applyAllChatsBtn: String,
    val applyThisChatBtn: String,
    val appliedToast: String,
    val previewTapHint: String,
    val styleName: (ShaderWallpaperStyle) -> String,
    val styleDesc: (ShaderWallpaperStyle) -> String
)

private val ShaderWallpaperStringsRu = ShaderWallpaperStrings(
    sectionTitle = "Шейдерные обои",
    sectionSubtitle = "Живые процедурные фоны из ключей чата",
    screenTitle = "Шейдерные обои",
    back = "Назад",
    stylesHeader = "Стиль шейдера",
    settingsHeader = "Настройки шейдерных обоев",
    motionModeLabel = "Режим анимации",
    motionEco = "Eco-сон",
    motionLive = "Живые",
    motionStatic = "Статика",
    motionEcoHint = "В покое 0 FPS (0% GPU) — мягко оживают при наборе и отправке сообщений.",
    paletteModeLabel = "Палитра",
    paletteKeyPair = "Ключи чата",
    paletteAppTheme = "Тема",
    paletteKeyPairHint = "В каждом чате автоматически строится единый чистый фон для обоих собеседников.",
    reactToTypingTitle = "Отклик на печать и отправку",
    reactToTypingDesc = "Лёгкая световая волна при вводе текста и новых сообщениях",
    speedLabel = "Скорость движения",
    intensityLabel = "Насыщенность",
    dimLabel = "Затемнение",
    blurTitle = "Размытие",
    motionParallaxTitle = "Параллакс от наклона",
    applyAllChatsBtn = "Применить ко всем чатам",
    applyThisChatBtn = "Применить к этому чату",
    appliedToast = "Шейдерные обои применены",
    previewTapHint = "Нажмите на превью для проверки импульса",
    styleName = { style ->
        when (style) {
            ShaderWallpaperStyle.FAZA_DYNAMIC -> "Шёлковые волны"
            ShaderWallpaperStyle.ECO_KINETIC_SILK -> "Кинетический шёлк"
            ShaderWallpaperStyle.ECO_PLASMA_ECLIPSE -> "Плазменное затмение"
            ShaderWallpaperStyle.CRYPTO_TOPOGRAPHY -> "Топография"
            ShaderWallpaperStyle.FERROFLUID_SILK -> "Феррожидкость 3D"
            ShaderWallpaperStyle.SPATIAL_GLASS -> "Призма стекла"
            ShaderWallpaperStyle.LIQUID_CAUSTICS -> "Жидкие каустики"
            ShaderWallpaperStyle.AURORA_SILK -> "Северное сияние"
            ShaderWallpaperStyle.CONSTELLATIONS -> "Созвездия"
            ShaderWallpaperStyle.CRYPTO_PATTERN -> "Геометрия и градиент"
        }
    },
    styleDesc = { style ->
        when (style) {
            ShaderWallpaperStyle.FAZA_DYNAMIC -> "Две 3D-ленты из шёлковых нитей"
            ShaderWallpaperStyle.ECO_KINETIC_SILK -> "AMOLED-шёлк с волной от ввода"
            ShaderWallpaperStyle.ECO_PLASMA_ECLIPSE -> "Корона затмения на чёрном"
            ShaderWallpaperStyle.CRYPTO_TOPOGRAPHY -> "Светящиеся 3D-изолинии"
            ShaderWallpaperStyle.FERROFLUID_SILK -> "Металлические блики Френеля"
            ShaderWallpaperStyle.SPATIAL_GLASS -> "Стеклянные ленты с RGB-бликами"
            ShaderWallpaperStyle.LIQUID_CAUSTICS -> "Блики света в тёмном стекле"
            ShaderWallpaperStyle.AURORA_SILK -> "Плавные переливы сияния"
            ShaderWallpaperStyle.CONSTELLATIONS -> "Орбиты Лиссажу и звёздные узлы"
            ShaderWallpaperStyle.CRYPTO_PATTERN -> "Меш-градиент с шагом на сообщение"
        }
    }
)

private val ShaderWallpaperStringsEn = ShaderWallpaperStrings(
    sectionTitle = "Shader Wallpapers",
    sectionSubtitle = "Procedural key-derived live backgrounds",
    screenTitle = "Shader Wallpapers",
    back = "Back",
    stylesHeader = "Shader style",
    settingsHeader = "Shader wallpaper settings",
    motionModeLabel = "Animation mode",
    motionEco = "Eco Sleep",
    motionLive = "Live",
    motionStatic = "Static",
    motionEcoHint = "0 FPS at rest (0% GPU) — smoothly wakes up on typing and sending messages.",
    paletteModeLabel = "Palette",
    paletteKeyPair = "Chat Keys",
    paletteAppTheme = "App Theme",
    paletteKeyPairHint = "Each chat generates the same clean unique background for both participants.",
    reactToTypingTitle = "Typing & send reaction",
    reactToTypingDesc = "Subtle light wave when typing or sending messages",
    speedLabel = "Motion speed",
    intensityLabel = "Intensity",
    dimLabel = "Dimming",
    blurTitle = "Blur",
    motionParallaxTitle = "Tilt parallax",
    applyAllChatsBtn = "Apply to all chats",
    applyThisChatBtn = "Apply to this chat",
    appliedToast = "Shader wallpaper applied",
    previewTapHint = "Tap preview to test wave impulse",
    styleName = { style ->
        when (style) {
            ShaderWallpaperStyle.FAZA_DYNAMIC -> "Silk Waves"
            ShaderWallpaperStyle.ECO_KINETIC_SILK -> "Kinetic Silk"
            ShaderWallpaperStyle.ECO_PLASMA_ECLIPSE -> "Plasma Eclipse"
            ShaderWallpaperStyle.CRYPTO_TOPOGRAPHY -> "Topography"
            ShaderWallpaperStyle.FERROFLUID_SILK -> "Ferrofluid 3D"
            ShaderWallpaperStyle.SPATIAL_GLASS -> "Spatial Glass"
            ShaderWallpaperStyle.LIQUID_CAUSTICS -> "Liquid Caustics"
            ShaderWallpaperStyle.AURORA_SILK -> "Aurora Silk"
            ShaderWallpaperStyle.CONSTELLATIONS -> "Constellations"
            ShaderWallpaperStyle.CRYPTO_PATTERN -> "Mesh & Pattern"
        }
    },
    styleDesc = { style ->
        when (style) {
            ShaderWallpaperStyle.FAZA_DYNAMIC -> "Two braided 3D silk ribbons"
            ShaderWallpaperStyle.ECO_KINETIC_SILK -> "AMOLED silk with keystroke wave"
            ShaderWallpaperStyle.ECO_PLASMA_ECLIPSE -> "Harmonic corona on deep black"
            ShaderWallpaperStyle.CRYPTO_TOPOGRAPHY -> "Glowing 3D contour lines"
            ShaderWallpaperStyle.FERROFLUID_SILK -> "3D liquid metallic Fresnel"
            ShaderWallpaperStyle.SPATIAL_GLASS -> "Glass ribbons with RGB prism"
            ShaderWallpaperStyle.LIQUID_CAUSTICS -> "Light caustics in dark glass"
            ShaderWallpaperStyle.AURORA_SILK -> "Flowing northern light waves"
            ShaderWallpaperStyle.CONSTELLATIONS -> "Lissajous orbit & star nodes"
            ShaderWallpaperStyle.CRYPTO_PATTERN -> "Mesh gradient stepping on send"
        }
    }
)

object ShaderWallpaperI18n {
    val current: ShaderWallpaperStrings
        @Composable
        get() {
            val lang by LanguageSettingsStore.language.collectAsState()
            return if (lang == AppLanguage.EN) ShaderWallpaperStringsEn else ShaderWallpaperStringsRu
        }

    fun get(): ShaderWallpaperStrings =
        if (LanguageSettingsStore.language.value == AppLanguage.EN) ShaderWallpaperStringsEn else ShaderWallpaperStringsRu
}
