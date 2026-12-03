package com.anongram.app.features.auth.data.crypto

/**
 * Обратно-совместимый фасад к [Bip39DictionaryRuEn] для поиска и валидации слов BIP-39.
 */
object Bip39WordList {

    val words: List<String>
        get() = Bip39DictionaryRuEn.englishWords

    fun isValidWord(word: String): Boolean =
        Bip39DictionaryRuEn.isValidWord(word)

    fun findSuggestions(prefix: String, limit: Int = 5): List<String> =
        Bip39DictionaryRuEn.findSuggestions(prefix = prefix, limit = limit)
}
