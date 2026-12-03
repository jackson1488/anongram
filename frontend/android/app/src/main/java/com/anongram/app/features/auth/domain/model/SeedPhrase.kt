package com.anongram.app.features.auth.domain.model

/**
 * Язык мнемонической фразы стандарта BIP-39 (единый классический English 24 words).
 */
enum class SeedLanguage(val code: String) {
    EN("en");

    companion object {
        fun fromCode(@Suppress("UNUSED_PARAMETER") code: String?): SeedLanguage = EN
    }
}

/**
 * Криптографическая мнемоническая фраза по стандарту BIP-39 (строго 24 слова / 256 бит энтропии).
 *
 * Является единственным источником мастер-ключа для децентрализованной учётной записи AnonGram.
 *
 * @property words Список ровно из 24 слов мнемоники.
 * @property language Язык словаря мнемоники ([SeedLanguage.EN]).
 */
data class SeedPhrase(
    val words: List<String>,
    val language: SeedLanguage = SeedLanguage.EN
) {
    init {
        require(words.size == WORD_COUNT) {
            "Мнемоника BIP-39 должна содержать ровно $WORD_COUNT слова, получено: ${words.size}"
        }
    }

    /**
     * Текстовое представление фразы, разделённое пробелами.
     */
    val text: String get() = words.joinToString(" ")

    /**
     * Получить слово по 1-индексированному номеру (1..24).
     */
    fun wordAt(index: Int): String {
        require(index in 1..WORD_COUNT) { "Индекс слова должен быть от 1 до $WORD_COUNT" }
        return words[index - 1]
    }

    companion object {
        const val WORD_COUNT = 24
    }
}
