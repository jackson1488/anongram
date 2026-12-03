package com.anongram.app.features.auth

import com.anongram.app.features.auth.data.crypto.Bip39DictionaryRuEn
import com.anongram.app.features.auth.data.crypto.KeyExportManager
import com.anongram.app.features.auth.data.crypto.KeyGenerator
import com.anongram.app.features.auth.domain.model.SeedLanguage
import com.anongram.app.features.auth.domain.model.SeedPhrase
import com.anongram.app.features.auth.domain.model.UserIdentity
import com.anongram.app.features.auth.domain.repository.IAuthRepository
import com.anongram.app.features.auth.domain.repository.HandleAvailability
import com.anongram.app.features.auth.domain.repository.LinkedDeviceBundle
import com.anongram.app.features.auth.domain.repository.LiteRecoveryResult
import com.anongram.app.features.auth.domain.model.AuthState
import com.anongram.app.features.auth.registration.PasswordValidationError
import com.anongram.app.features.auth.registration.RegistrationViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets

class Bip39RuEn24Test {

    @Test
    fun englishDictionaryContainsExactly2048UniqueWords() {
        val en = Bip39DictionaryRuEn.englishWords
        assertEquals(2048, en.size)
        assertEquals(2048, en.toSet().size)
    }

    @Test
    fun generated24WordsPassStrictChecksumInEnglish() {
        val enPhrase = Bip39DictionaryRuEn.generate24Words(SeedLanguage.EN, null)
        assertEquals(24, enPhrase.words.size)
        assertEquals(SeedLanguage.EN, Bip39DictionaryRuEn.validate24Words(enPhrase.words, null))
    }

    @Test
    fun corruptedChecksumOrWordIsRejected() {
        val enPhrase = Bip39DictionaryRuEn.generate24Words(SeedLanguage.EN, null)
        val corrupted = enPhrase.words.toMutableList()
        val replacement = Bip39DictionaryRuEn.englishWords.first { it != corrupted[23] }
        corrupted[23] = replacement
        assertNull(Bip39DictionaryRuEn.validate24Words(corrupted, null))
    }

    @Test
    fun twelveWordsAreRejected() {
        val enPhrase = Bip39DictionaryRuEn.generate24Words(SeedLanguage.EN, null)
        val twelveWords = enPhrase.words.take(12)
        assertNull(Bip39DictionaryRuEn.validate24Words(twelveWords, null))
        assertThrows(IllegalArgumentException::class.java) {
            SeedPhrase(twelveWords, SeedLanguage.EN)
        }
    }

    @Test
    fun seedAndKeyExportFormatsRoundTripCleanly() {
        val phrase = Bip39DictionaryRuEn.generate24Words(SeedLanguage.EN, null)
        val publicId = "4d9f88e1a7c200112233445566778899"
        val identity = UserIdentity(
            publicId = publicId,
            nickname = "TestUser",
            masterVkHex = "a".repeat(64),
            handle = "anon_test"
        )
        val seedFile = KeyExportManager.buildSeedExportText(identity, phrase)
        val parsed = KeyExportManager.parseSeedFileText(seedFile)
        assertNotNull(parsed)
        assertEquals(phrase.words, parsed!!.words)
        assertEquals(SeedLanguage.EN, parsed.language)

        val keyFile = KeyExportManager.buildPublicKeyExportText(identity)
        assertTrue(keyFile.contains(publicId))
        assertEquals(publicId, KeyExportManager.parsePublicKeyInput(keyFile))
        assertEquals(publicId, KeyExportManager.parsePublicKeyInput("0x$publicId"))
    }

    @Test
    fun canonicalServerAuthMessageMatchesBackendFormat() {
        val msg = String(
            KeyGenerator.buildAuthSigningMessage("register", "abcd1234", "nonce99", "alice|1"),
            StandardCharsets.UTF_8
        )
        assertEquals("ANONGRAM_AUTH_V1|register|abcd1234|nonce99|alice|1", msg)
    }

    @Test
    fun passwordValidationAllowsAnyScriptWithoutSpacesAndMin6() {
        val dummyRepo = object : IAuthRepository {
            override val authState: StateFlow<AuthState> = MutableStateFlow(AuthState.Unauthenticated)
            override suspend fun checkExistingSession() = AuthState.Unauthenticated
            override suspend fun checkHandleAvailability(rawHandle: String) =
                Result.success(HandleAvailability(rawHandle, true))
            override suspend fun createIdentity(nickname: String, language: SeedLanguage, handle: String?) =
                throw UnsupportedOperationException()
            override suspend fun registerAccount(identity: UserIdentity, seedPhrase: SeedPhrase, handle: String?, recoveryPassword: String?) =
                Result.success(identity)
            override suspend fun restoreIdentity(seedPhrase: SeedPhrase) = throw UnsupportedOperationException()
            override suspend fun recoverLite(publicKeyOrId: String, password: String): Result<LiteRecoveryResult> =
                throw UnsupportedOperationException()
            override suspend fun loginWithLinkedBundle(bundle: LinkedDeviceBundle) = throw UnsupportedOperationException()
            override suspend fun saveIdentityToKeystore(identity: UserIdentity, seedPhrase: SeedPhrase, pin: String?) {}
            override suspend fun publishPassportToServer(identity: UserIdentity) = Result.success(Unit)
            override suspend fun logout() = Result.success(Unit)
            override suspend fun burnAccountForever() = Result.success(Unit)
        }
        val vm = RegistrationViewModel(dummyRepo, CoroutineScope(Dispatchers.Unconfined))

        assertEquals(PasswordValidationError.TOO_SHORT, vm.validatePassword("12345", "12345"))
        assertEquals(PasswordValidationError.CONTAINS_WHITESPACE, vm.validatePassword("пароль 1", "пароль 1"))
        assertEquals(PasswordValidationError.MISMATCH, vm.validatePassword("өүң1234", "өүң1235"))
        assertNull(vm.validatePassword("өүңПароль1!", "өүңПароль1!"))
        assertNull(vm.validatePassword("123456", "123456"))
    }
}
