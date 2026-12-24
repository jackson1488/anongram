package com.anongram.app.core.assets

/**
 * Тип внешнего модуля, загружаемого без раздувания APK.
 */
enum class ModuleCategory {
    VOICE_WHISPER,
    VOICE_VOSK,
    TRANSLATION
}

/**
 * Описание внешнего пакета (модели речи или языкового пакета перевода).
 */
data class ModuleAssetSpec(
    val id: String,
    val category: ModuleCategory,
    val languageCode: String,
    val titleRu: String,
    val titleEn: String,
    val subtitleRu: String,
    val subtitleEn: String,
    val approxSizeMb: Int,
    val fileName: String,
    val isZipArchive: Boolean,
    val downloadUrl: String,
    val fallbackUrl: String? = null,
    val sha256: String = ""
)

/**
 * Состояние загрузки / установки конкретного внешнего модуля.
 */
sealed interface AssetDownloadState {
    data object NotInstalled : AssetDownloadState
    data class Downloading(val progress: Float, val downloadedBytes: Long, val totalBytes: Long) : AssetDownloadState
    data object Extracting : AssetDownloadState
    data class Installed(val sizeBytes: Long) : AssetDownloadState
    data class Error(val message: String) : AssetDownloadState
}

/**
 * Каталог внешних ассетов AnonGram (`https://jackson1488.github.io/anongram/assets/...`).
 * Если ассет ещё не выложен на GitHub Pages, используется резервное официальное зеркало.
 */
object ModuleAssetManifest {
    const val ASSETS_BASE_URL = "https://jackson1488.github.io/anongram/assets"

    val WHISPER_TINY_Q5 = ModuleAssetSpec(
        id = "whisper_tiny_q5",
        category = ModuleCategory.VOICE_WHISPER,
        languageCode = "multi",
        titleRu = "Whisper Tiny (q5_1)",
        titleEn = "Whisper Tiny (q5_1)",
        subtitleRu = "Быстрая мультиязычная модель • ~32 МБ",
        subtitleEn = "Fast multilingual model • ~32 MB",
        approxSizeMb = 32,
        sha256 = "818710568da3ca15689e31a743197b520007872ff9576237bda97bd1b469c3d7",
        fileName = "ggml-tiny-q5_1.bin",
        isZipArchive = false,
        downloadUrl = "$ASSETS_BASE_URL/ggml-tiny-q5_1.bin",
        fallbackUrl = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-tiny-q5_1.bin"
    )

    val WHISPER_BASE_Q5 = ModuleAssetSpec(
        id = "whisper_base_q5",
        category = ModuleCategory.VOICE_WHISPER,
        languageCode = "multi",
        titleRu = "Whisper Base (q5_1)",
        titleEn = "Whisper Base (q5_1)",
        subtitleRu = "Повышенная точность и пунктуация • ~60 МБ",
        subtitleEn = "Higher accuracy & punctuation • ~60 MB",
        approxSizeMb = 60,
        sha256 = "422f1ae452ade6f30a004d7e5c6a43195e4433bc370bf23fac9cc591f01a8898",
        fileName = "ggml-base-q5_1.bin",
        isZipArchive = false,
        downloadUrl = "$ASSETS_BASE_URL/ggml-base-q5_1.bin",
        fallbackUrl = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base-q5_1.bin"
    )

    val VOSK_RU = ModuleAssetSpec(
        id = "vosk_ru",
        category = ModuleCategory.VOICE_VOSK,
        languageCode = "ru",
        titleRu = "Русский (Vosk Small)",
        titleEn = "Russian (Vosk Small)",
        subtitleRu = "Быстрая потоковая модель RU • ~45 МБ",
        subtitleEn = "Fast streaming RU model • ~45 MB",
        approxSizeMb = 45,
        sha256 = "961d5ff98a17f4aa6de69864d0aa71fa5bac682301d2b5d17a3f24c5c99a46d4",
        fileName = "vosk-model-small-ru-0.22.zip",
        isZipArchive = true,
        downloadUrl = "$ASSETS_BASE_URL/vosk-model-small-ru-0.22.zip",
        fallbackUrl = "https://alphacephei.com/vosk/models/vosk-model-small-ru-0.22.zip"
    )

    val VOSK_EN = ModuleAssetSpec(
        id = "vosk_en",
        category = ModuleCategory.VOICE_VOSK,
        languageCode = "en",
        titleRu = "English (Vosk Small)",
        titleEn = "English (Vosk Small)",
        subtitleRu = "Быстрая потоковая модель EN • ~40 МБ",
        subtitleEn = "Fast streaming EN model • ~40 MB",
        approxSizeMb = 40,
        sha256 = "30f26242c4eb449f948e42cb302dd7a686cb29a3423a8367f99ff41780942498",
        fileName = "vosk-model-small-en-us-0.15.zip",
        isZipArchive = true,
        downloadUrl = "$ASSETS_BASE_URL/vosk-model-small-en-us-0.15.zip",
        fallbackUrl = "https://alphacephei.com/vosk/models/vosk-model-small-en-us-0.15.zip"
    )

    val TRANSLATE_EN_RU = ModuleAssetSpec(
        id = "translate_en_ru",
        category = ModuleCategory.TRANSLATION,
        languageCode = "en-ru",
        titleRu = "Английский ↔ Русский",
        titleEn = "English ↔ Russian",
        subtitleRu = "Офлайн-пакет перевода • ~32 МБ",
        subtitleEn = "Offline translation pack • ~32 MB",
        approxSizeMb = 32,
        fileName = "anongram-translate-en-ru.zip",
        isZipArchive = true,
        downloadUrl = "$ASSETS_BASE_URL/anongram-translate-en-ru.zip"
    )

    val allVoiceWhisper: List<ModuleAssetSpec> = listOf(WHISPER_TINY_Q5, WHISPER_BASE_Q5)
    val allVoiceVosk: List<ModuleAssetSpec> = listOf(VOSK_RU, VOSK_EN)
    val allVoice: List<ModuleAssetSpec> = allVoiceWhisper + allVoiceVosk
    val allTranslation: List<ModuleAssetSpec> = listOf(TRANSLATE_EN_RU)
    val all: List<ModuleAssetSpec> = allVoice + allTranslation

    fun findById(id: String): ModuleAssetSpec? = all.firstOrNull { it.id == id }
}
