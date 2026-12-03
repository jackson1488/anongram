package com.anongram.app.features.auth

import com.anongram.app.features.auth.domain.validation.HandleValidationError
import com.anongram.app.features.auth.domain.validation.HandleValidationResult
import com.anongram.app.features.auth.domain.validation.UnicodeHandleValidator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UnicodeHandleValidatorTest {

    @Test
    fun acceptsUnicodeAlphabetsAndNormalizesNfcLowercase() {
        val kyrgyz = UnicodeHandleValidator.validate("@АкЖол_өүң")
        assertTrue(kyrgyz is HandleValidationResult.Valid)
        assertEquals("акжол_өүң", (kyrgyz as HandleValidationResult.Valid).normalized)

        val chinese = UnicodeHandleValidator.validate("匿名者")
        assertTrue(chinese is HandleValidationResult.Valid)
        assertEquals("匿名者", (chinese as HandleValidationResult.Valid).normalized)

        val russian = UnicodeHandleValidator.validate("Анон_77")
        assertTrue(russian is HandleValidationResult.Valid)
        assertEquals("анон_77", (russian as HandleValidationResult.Valid).normalized)

        val arabic = UnicodeHandleValidator.validate("أحمد_٩")
        assertTrue(arabic is HandleValidationResult.Valid)

        val latin = UnicodeHandleValidator.validate("Ghost_Walker")
        assertTrue(latin is HandleValidationResult.Valid)
        assertEquals("ghost_walker", (latin as HandleValidationResult.Valid).normalized)

        // NFD -> NFC normalization: 'e' + combining acute accent (U+0301) -> 'é'
        val nfd = UnicodeHandleValidator.validate("e\u0301clair")
        assertTrue(nfd is HandleValidationResult.Valid)
        assertEquals("\u00e9clair", (nfd as HandleValidationResult.Valid).normalized)
    }

    @Test
    fun rejectsWhitespaceNewlinesZeroWidthBidiAndInvalidLengths() {
        val spaceRes = UnicodeHandleValidator.validate("anon user")
        assertEquals(HandleValidationError.CONTAINS_WHITESPACE, (spaceRes as HandleValidationResult.Invalid).reason)

        val leadingSpace = UnicodeHandleValidator.validate(" anon")
        assertEquals(HandleValidationError.CONTAINS_WHITESPACE, (leadingSpace as HandleValidationResult.Invalid).reason)

        val newlineRes = UnicodeHandleValidator.validate("anon\nuser")
        assertEquals(HandleValidationError.CONTAINS_WHITESPACE, (newlineRes as HandleValidationResult.Invalid).reason)

        val secondAt = UnicodeHandleValidator.validate("@anon@user")
        assertEquals(HandleValidationError.CONTAINS_AT_SIGN, (secondAt as HandleValidationResult.Invalid).reason)

        val zeroWidth = UnicodeHandleValidator.validate("anon\u200Buser")
        assertEquals(HandleValidationError.CONTAINS_FORBIDDEN_CHAR, (zeroWidth as HandleValidationResult.Invalid).reason)

        val bidi = UnicodeHandleValidator.validate("anon\u202Euser")
        assertEquals(HandleValidationError.CONTAINS_FORBIDDEN_CHAR, (bidi as HandleValidationResult.Invalid).reason)

        val bom = UnicodeHandleValidator.validate("\uFEFFanon")
        assertEquals(HandleValidationError.CONTAINS_FORBIDDEN_CHAR, (bom as HandleValidationResult.Invalid).reason)

        assertFalse(UnicodeHandleValidator.isValid("a"))
        assertFalse(UnicodeHandleValidator.isValid("@"))
        assertFalse(UnicodeHandleValidator.isValid("a".repeat(33)))
        assertTrue(UnicodeHandleValidator.isValid("a".repeat(32)))
    }
}
