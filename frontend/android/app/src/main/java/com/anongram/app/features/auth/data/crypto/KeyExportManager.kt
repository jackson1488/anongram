package com.anongram.app.features.auth.data.crypto

import com.anongram.app.features.auth.domain.model.SeedLanguage
import com.anongram.app.features.auth.domain.model.SeedPhrase
import com.anongram.app.features.auth.domain.model.UserIdentity
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Формирование и разбор экспортируемых файлов ключей AnonGram:
 * - `.anongram-seed.txt` (24 пронумерованных слова, метка языка, время создания, предупреждение);
 * - `.anongram-key.txt` (`Public ID`, `MasterVK Ed25519`, опциональный `@handle`).
 */
object KeyExportManager {

    private val isoFormatter = DateTimeFormatter.ISO_INSTANT.withZone(ZoneOffset.UTC)

    fun formatSeedFileContent(
        seedPhrase: SeedPhrase,
        publicId: String,
        createdAtMs: Long = System.currentTimeMillis()
    ): String {
        val timestamp = isoFormatter.format(Instant.ofEpochMilli(createdAtMs))
        val langLabel = "EN (English, BIP-39 24 words)"
        return buildString {
            appendLine("# AnonGram Secret Recovery Seed (.anongram-seed.txt)")
            appendLine("# Language: $langLabel")
            appendLine("# Created: $timestamp")
            appendLine("# Public ID: $publicId")
            appendLine("# WARNING: Never share this phrase with anyone. Anyone with these 24 words owns your account.")
            appendLine("# ВНИМАНИЕ: Никому не передавайте эту фразу. Потеря 24 слов делает восстановление чатов невозможным.")
            appendLine()
            seedPhrase.words.forEachIndexed { index, word ->
                appendLine("${index + 1}. $word")
            }
        }
    }

    fun formatPublicKeyFileContent(identity: UserIdentity): String {
        val timestamp = isoFormatter.format(Instant.now())
        return buildString {
            appendLine("# AnonGram Public Identity Key (.anongram-key.txt)")
            appendLine("# Exported: $timestamp")
            appendLine("Public ID: ${identity.publicId}")
            appendLine("MasterVK Ed25519: ${identity.masterVkHex}")
            identity.handle?.takeIf { it.isNotBlank() }?.let { h ->
                appendLine("Handle: @${h.removePrefix("@")}")
            }
            identity.pqMasterVkHex?.takeIf { it.isNotBlank() }?.let { pq ->
                appendLine("PQ MasterVK: $pq")
            }
        }
    }

    fun buildSeedExportText(identity: UserIdentity, seedPhrase: SeedPhrase): String =
        formatSeedFileContent(seedPhrase = seedPhrase, publicId = identity.publicId)

    fun buildPublicKeyExportText(identity: UserIdentity): String =
        formatPublicKeyFileContent(identity)

    fun parseSeedFileText(raw: String): SeedPhrase? {
        val (words, lang) = parseSeedFileContent(raw) ?: return null
        return SeedPhrase(words = words, language = lang ?: SeedLanguage.EN)
    }

    /**
     * Разбирает содержимое `.anongram-seed.txt` или вставленного текста с 24 словами.
     * Возвращает пару `(24 слова, определенный язык)` или `null`, если контрольная сумма/словарь не сошлись.
     */
    fun parseSeedFileContent(raw: String): Pair<List<String>, SeedLanguage?>? {
        if (raw.isBlank()) return null

        val numberedLineRegex = Regex("^\\s*\\d{1,2}\\s*[.):\\-]\\s*(\\S+)\\s*$")
        val numberedWords = mutableListOf<String>()
        val nonCommentLines = mutableListOf<String>()

        for (line in raw.lines()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
            val match = numberedLineRegex.matchEntire(trimmed)
            if (match != null) {
                numberedWords += match.groupValues[1]
            } else {
                nonCommentLines += trimmed
            }
        }

        val candidateWords = if (numberedWords.size == 24) {
            numberedWords
        } else {
            val joined = nonCommentLines.joinToString(" ")
            // Убираем возможные номера вида "1." перед словами при вставке одной строкой
            joined.split(Regex("[\\s,;]+"))
                .map { token -> token.replace(Regex("^\\d{1,2}[.):\\-]"), "").trim() }
                .filter { it.isNotBlank() }
        }

        if (candidateWords.size != 24) return null

        val detectedLang = Bip39DictionaryRuEn.validate24Words(candidateWords) ?: return null
        val normalized = candidateWords.map { Bip39DictionaryRuEn.normalizeWord(it, detectedLang) }
        return normalized to detectedLang
    }

    /**
     * Извлекает `publicId` (32 hex) или `MasterVK Ed25519` (64 hex) из сырого ввода
     * или содержимого файла `.anongram-key.txt`.
     */
    fun parsePublicKeyInput(raw: String): String? {
        if (raw.isBlank()) return null

        val publicIdLineRegex = Regex("(?im)^\\s*(?:#\\s*)?Public\\s+ID\\s*:\\s*(?:0x)?([0-9a-fA-F]{32,64})\\s*$")
        publicIdLineRegex.find(raw)?.let { m ->
            return m.groupValues[1].lowercase(Locale.ROOT)
        }

        val masterVkLineRegex = Regex("(?im)^\\s*(?:#\\s*)?MasterVK\\s+Ed25519\\s*:\\s*(?:0x)?([0-9a-fA-F]{64})\\s*$")
        masterVkLineRegex.find(raw)?.let { m ->
            return m.groupValues[1].lowercase(Locale.ROOT)
        }

        val cleaned = raw.trim().removePrefix("0x").removePrefix("0X")
        if (cleaned.matches(Regex("^[0-9a-fA-F]{32,64}$"))) {
            return cleaned.lowercase(Locale.ROOT)
        }
        return null
    }
}
