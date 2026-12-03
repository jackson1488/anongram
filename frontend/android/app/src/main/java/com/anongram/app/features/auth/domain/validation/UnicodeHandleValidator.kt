package com.anongram.app.features.auth.domain.validation

import java.text.Normalizer
import java.util.Locale

/**
 * Причина отклонения никнейма (handle) пользователя.
 */
enum class HandleValidationError {
    EMPTY,
    TOO_SHORT,
    TOO_LONG,
    CONTAINS_WHITESPACE,
    CONTAINS_AT_SIGN,
    CONTAINS_FORBIDDEN_CHAR,
    INVALID_CHARACTER
}

/**
 * Результат проверки никнейма через [UnicodeHandleValidator].
 */
sealed interface HandleValidationResult {
    data class Valid(
        val raw: String,
        val normalized: String
    ) : HandleValidationResult

    data class Invalid(
        val reason: HandleValidationError
    ) : HandleValidationResult
}

/**
 * Универсальный валидатор Unicode-никнеймов AnonGram.
 *
 * Правила:
 * - Принимает любые Unicode-буквы (кыргызский `өүң`, китайский `匿名者`, кириллица, арабский, латиница),
 *   цифры и `_` длиной от 2 до 32 Unicode code points;
 * - Допускает один ведущий символ `@` (отбрасывается при нормализации);
 * - Жёстко запрещает любые пробельные символы (`Char.isWhitespace()`), `\n`, `\r`, повторные `@`,
 *   управляющие символы, невидимые zero-width и bidi-символы (`\u200B..\u200F`, `\u202A..\u202E`, `\uFEFF`);
 * - Нормализует валидный никнейм в `Normalizer.Form.NFC` + `lowercase(Locale.ROOT)`.
 */
object UnicodeHandleValidator {

    const val MIN_CODE_POINTS = 2
    const val MAX_CODE_POINTS = 32

    private val FORBIDDEN_CODE_POINTS = setOf(
        0x00AD, // Soft hyphen
        0x061C, // Arabic letter mark
        0xFEFF  // BOM / zero-width no-break space
    )

    fun validate(input: String): HandleValidationResult {
        if (input.isEmpty()) {
            return HandleValidationResult.Invalid(HandleValidationError.EMPTY)
        }

        // Отклоняем любые пробельные и невидимые символы в исходной строке до снятия '@'
        for (ch in input) {
            if (ch.isWhitespace() || ch == '\n' || ch == '\r') {
                return HandleValidationResult.Invalid(HandleValidationError.CONTAINS_WHITESPACE)
            }
            if (isForbiddenChar(ch.code)) {
                return HandleValidationResult.Invalid(HandleValidationError.CONTAINS_FORBIDDEN_CHAR)
            }
        }

        val stripped = if (input.startsWith("@")) input.substring(1) else input
        if (stripped.isEmpty()) {
            return HandleValidationResult.Invalid(HandleValidationError.EMPTY)
        }
        if (stripped.contains('@')) {
            return HandleValidationResult.Invalid(HandleValidationError.CONTAINS_AT_SIGN)
        }

        val nfc = Normalizer.normalize(stripped, Normalizer.Form.NFC)
        val cpCount = nfc.codePointCount(0, nfc.length)
        if (cpCount < MIN_CODE_POINTS) {
            return HandleValidationResult.Invalid(HandleValidationError.TOO_SHORT)
        }
        if (cpCount > MAX_CODE_POINTS) {
            return HandleValidationResult.Invalid(HandleValidationError.TOO_LONG)
        }

        var offset = 0
        var index = 0
        while (offset < nfc.length) {
            val cp = nfc.codePointAt(offset)
            val charCount = Character.charCount(cp)

            if (Character.isWhitespace(cp) || Character.isSpaceChar(cp)) {
                return HandleValidationResult.Invalid(HandleValidationError.CONTAINS_WHITESPACE)
            }
            if (isForbiddenChar(cp)) {
                return HandleValidationResult.Invalid(HandleValidationError.CONTAINS_FORBIDDEN_CHAR)
            }
            if (!isAllowedCodePoint(cp, isFirst = index == 0)) {
                return HandleValidationResult.Invalid(HandleValidationError.INVALID_CHARACTER)
            }

            offset += charCount
            index++
        }

        return HandleValidationResult.Valid(
            raw = stripped,
            normalized = nfc.lowercase(Locale.ROOT)
        )
    }

    fun normalizeOrNull(input: String): String? =
        (validate(input) as? HandleValidationResult.Valid)?.normalized

    fun isValid(input: String): Boolean =
        validate(input) is HandleValidationResult.Valid

    private fun isForbiddenChar(cp: Int): Boolean {
        if (cp in 0x200B..0x200F) return true
        if (cp in 0x202A..0x202E) return true
        if (cp in 0x2060..0x206F) return true
        if (cp in FORBIDDEN_CODE_POINTS) return true
        if (Character.isISOControl(cp)) return true
        val type = Character.getType(cp)
        return type == Character.CONTROL.toInt() ||
            type == Character.FORMAT.toInt() ||
            type == Character.PRIVATE_USE.toInt() ||
            type == Character.SURROGATE.toInt() ||
            type == Character.UNASSIGNED.toInt()
    }

    private fun isAllowedCodePoint(cp: Int, isFirst: Boolean): Boolean {
        if (Character.isLetterOrDigit(cp) || cp == '_'.code) return true
        if (!isFirst) {
            val type = Character.getType(cp)
            if (type == Character.NON_SPACING_MARK.toInt() ||
                type == Character.COMBINING_SPACING_MARK.toInt()
            ) {
                return true
            }
        }
        return false
    }
}
