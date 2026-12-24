package com.anongram.app.features.settings.security.data

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.anongram.app.core.crypto.NativeCryptoBridge
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import com.anongram.app.core.db.AnonGramEncryptedDb
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

enum class PasscodeType {
    PIN,
    PASSWORD
}

/**
 * Безопасное хранилище код-пароля с поддержкой изолированных ПИН-кодов на каждый аккаунт (`scope`).
 * Ввод код-пароля аккаунта `B` на экране блокировки позволяет сразу переключиться в `B` и расшифровать его БД.
 */
object PasscodeStore {

    private const val GLOBAL_PREFS = "anongram_security_settings"
    private const val KEY_PASSCODE_ENABLED = "key_passcode_enabled"
    private const val KEY_PASSCODE_HASH = "key_passcode_hash"
    private const val KEY_PASSCODE_SALT = "key_passcode_salt"
    private const val KEY_PASSCODE_TYPE = "key_passcode_type"
    private const val KEY_PASSCODE_LENGTH = "key_passcode_length"
    private const val KEY_PASSCODE_ITERATIONS = "key_passcode_iterations"
    private const val REKEY_PENDING = "argon2_rekey_pending"
    private const val KEY_DB_V2 = "db_argon2id_v2"
    private const val KEY_VERIFY_V2 = "verify_argon2id_v2"
    private const val KEY_DB_SALT = "key_db_salt"

    private const val KEY_BRUTEFORCE_ENABLED = "key_bruteforce_enabled"
    private const val KEY_BRUTEFORCE_MAX_ATTEMPTS = "key_bruteforce_max_attempts"
    private const val KEY_BRUTEFORCE_BASE_SEC = "key_bruteforce_base_sec"
    private const val KEY_FAILED_ATTEMPTS = "key_failed_attempts"
    private const val KEY_LOCKOUT_UNTIL_MS = "key_lockout_until_ms"
    private const val KEY_QR_PIN_CHECK_ENABLED = "key_qr_pin_check_enabled"

    private const val VERIFY_ITERATIONS = 15_000
    private const val DB_KEY_ITERATIONS = 100_000
    private const val KEY_LENGTH_BITS = 256

    private fun pinPrefsName(scope: String): String {
        val clean = AnonGramEncryptedDb.normalizeScope(scope)
        return if (clean == "default") GLOBAL_PREFS else "anongram_pin_$clean"
    }

    private fun pinPrefs(context: Context, scope: String = AnonGramEncryptedDb.activeAccountScope): SharedPreferences {
        val appCtx = context.applicationContext
        val clean = AnonGramEncryptedDb.normalizeScope(scope)
        val p = appCtx.getSharedPreferences(pinPrefsName(clean), Context.MODE_PRIVATE)
        // Мягкая однократная миграция legacy-пина на первый аккаунт-владелец
        if (clean != "default" && !p.contains(KEY_PASSCODE_ENABLED)) {
            val owner = appCtx.getSharedPreferences("anongram_multi_accounts", Context.MODE_PRIVATE)
                .getString("legacy_db_owner", null)
            if (owner == null || owner.equals(clean, ignoreCase = true)) {
                val legacy = appCtx.getSharedPreferences(GLOBAL_PREFS, Context.MODE_PRIVATE)
                if (legacy.getBoolean(KEY_PASSCODE_ENABLED, false)) {
                    p.edit().apply {
                        putBoolean(KEY_PASSCODE_ENABLED, true)
                        putBoolean(KEY_DB_V2, legacy.getBoolean(KEY_DB_V2, false))
                        putBoolean(REKEY_PENDING, legacy.getBoolean(REKEY_PENDING, false))
                        putBoolean(KEY_VERIFY_V2, legacy.getBoolean(KEY_VERIFY_V2, false))
                        legacy.getString(KEY_PASSCODE_HASH, null)?.let { putString(KEY_PASSCODE_HASH, it) }
                        legacy.getString(KEY_PASSCODE_SALT, null)?.let { putString(KEY_PASSCODE_SALT, it) }
                        legacy.getString(KEY_PASSCODE_TYPE, null)?.let { putString(KEY_PASSCODE_TYPE, it) }
                        putInt(KEY_PASSCODE_LENGTH, legacy.getInt(KEY_PASSCODE_LENGTH, 0))
                        putInt(KEY_PASSCODE_ITERATIONS, legacy.getInt(KEY_PASSCODE_ITERATIONS, VERIFY_ITERATIONS))
                        legacy.getString(KEY_DB_SALT, null)?.let { putString(KEY_DB_SALT, it) }
                    }.apply()
                }
            }
        }
        return p
    }

    fun isQrPinCheckEnabled(context: Context): Boolean {
        return context.applicationContext
            .getSharedPreferences(GLOBAL_PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_QR_PIN_CHECK_ENABLED, true)
    }

    fun setQrPinCheckEnabled(context: Context, enabled: Boolean) {
        context.applicationContext
            .getSharedPreferences(GLOBAL_PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_QR_PIN_CHECK_ENABLED, enabled)
            .apply()
    }

    fun isPasscodeEnabled(
        context: Context,
        scope: String = AnonGramEncryptedDb.activeAccountScope
    ): Boolean {
        val prefs = pinPrefs(context, scope)
        return prefs.getBoolean(KEY_PASSCODE_ENABLED, false) &&
            !prefs.getString(KEY_PASSCODE_HASH, null).isNullOrBlank() &&
            !prefs.getString(KEY_PASSCODE_SALT, null).isNullOrBlank()
    }

    fun getPasscodeType(
        context: Context,
        scope: String = AnonGramEncryptedDb.activeAccountScope
    ): PasscodeType {
        val raw = pinPrefs(context, scope).getString(KEY_PASSCODE_TYPE, PasscodeType.PIN.name)
        return runCatching { PasscodeType.valueOf(raw ?: PasscodeType.PIN.name) }
            .getOrDefault(PasscodeType.PIN)
    }

    fun getPasscodeLength(
        context: Context,
        scope: String = AnonGramEncryptedDb.activeAccountScope
    ): Int {
        return pinPrefs(context, scope).getInt(KEY_PASSCODE_LENGTH, 0)
    }

    fun isBruteForceEnabled(context: Context): Boolean {
        return context.applicationContext
            .getSharedPreferences(GLOBAL_PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_BRUTEFORCE_ENABLED, false)
    }

    fun setBruteForceEnabled(context: Context, enabled: Boolean) {
        context.applicationContext
            .getSharedPreferences(GLOBAL_PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_BRUTEFORCE_ENABLED, enabled)
            .apply()
        if (!enabled) {
            resetFailedAttempts(context)
        }
    }

    fun getBruteForceMaxAttempts(context: Context): Int {
        return context.applicationContext
            .getSharedPreferences(GLOBAL_PREFS, Context.MODE_PRIVATE)
            .getInt(KEY_BRUTEFORCE_MAX_ATTEMPTS, 5)
            .coerceIn(1, 10)
    }

    fun setBruteForceMaxAttempts(context: Context, attempts: Int) {
        context.applicationContext
            .getSharedPreferences(GLOBAL_PREFS, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_BRUTEFORCE_MAX_ATTEMPTS, attempts.coerceIn(1, 10))
            .apply()
    }

    fun getBruteForceBaseSec(context: Context): Int {
        return context.applicationContext
            .getSharedPreferences(GLOBAL_PREFS, Context.MODE_PRIVATE)
            .getInt(KEY_BRUTEFORCE_BASE_SEC, 30)
            .coerceIn(5, 86_400)
    }

    fun setBruteForceBaseSec(context: Context, sec: Int) {
        context.applicationContext
            .getSharedPreferences(GLOBAL_PREFS, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_BRUTEFORCE_BASE_SEC, sec.coerceIn(5, 86_400))
            .apply()
    }

    fun getLockoutRemainingSeconds(context: Context): Long {
        val prefs = context.applicationContext.getSharedPreferences(GLOBAL_PREFS, Context.MODE_PRIVATE)
        val until = prefs.getLong(KEY_LOCKOUT_UNTIL_MS, 0L)
        val diff = until - System.currentTimeMillis()
        return if (diff > 0L) (diff + 999L) / 1000L else 0L
    }

    fun recordFailedAttempt(context: Context): Long {
        val prefs = context.applicationContext.getSharedPreferences(GLOBAL_PREFS, Context.MODE_PRIVATE)
        val attempts = prefs.getInt(KEY_FAILED_ATTEMPTS, 0) + 1
        val maxAttempts = getBruteForceMaxAttempts(context)
        val editor = prefs.edit().putInt(KEY_FAILED_ATTEMPTS, attempts)
        var lockSeconds = 0L
        if (attempts >= maxAttempts && ((attempts - maxAttempts) % maxAttempts == 0 || maxAttempts == 1)) {
            val stage = ((attempts - maxAttempts) / maxAttempts).coerceIn(0, 6)
            val baseSec = getBruteForceBaseSec(context).toLong()
            lockSeconds = (baseSec shl stage).coerceAtMost(86_400L)
            val until = System.currentTimeMillis() + lockSeconds * 1000L
            editor.putLong(KEY_LOCKOUT_UNTIL_MS, until)
        }
        editor.apply()
        return lockSeconds
    }

    fun resetFailedAttempts(context: Context) {
        context.applicationContext
            .getSharedPreferences(GLOBAL_PREFS, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_FAILED_ATTEMPTS)
            .remove(KEY_LOCKOUT_UNTIL_MS)
            .apply()
    }

    fun setPasscode(
        context: Context,
        rawPasscode: String,
        type: PasscodeType = PasscodeType.PIN,
        scope: String = AnonGramEncryptedDb.activeAccountScope
    ) {
        val salt = ByteArray(32)
        SecureRandom().nextBytes(salt)
        val hash = deriveV2(rawPasscode, salt, false)
        pinPrefs(context, scope)
            .edit()
            .putBoolean(KEY_PASSCODE_ENABLED, true)
            .putString(KEY_PASSCODE_TYPE, type.name)
            .putInt(KEY_PASSCODE_LENGTH, rawPasscode.length)
            .putBoolean(KEY_VERIFY_V2, true)
            .putBoolean(KEY_DB_V2, true)
            .remove(REKEY_PENDING)
            .remove(KEY_PASSCODE_ITERATIONS)
            .putString(KEY_PASSCODE_SALT, Base64.encodeToString(salt, Base64.NO_WRAP))
            .putString(KEY_PASSCODE_HASH, Base64.encodeToString(hash, Base64.NO_WRAP))
            .commit()
        resetFailedAttempts(context)
        hash.fill(0)
        salt.fill(0)
    }

    fun verifyPasscode(
        context: Context,
        rawPasscode: String,
        scope: String = AnonGramEncryptedDb.activeAccountScope
    ): Boolean {
        val prefs = pinPrefs(context, scope)
        val saltB64 = prefs.getString(KEY_PASSCODE_SALT, null) ?: return false
        val expectedHashB64 = prefs.getString(KEY_PASSCODE_HASH, null) ?: return false
        val salt = Base64.decode(saltB64, Base64.NO_WRAP)
        val expected = Base64.decode(expectedHashB64, Base64.NO_WRAP)
        val storedIterations = prefs.getInt(KEY_PASSCODE_ITERATIONS, VERIFY_ITERATIONS)
            .let { if (it > 0) it else VERIFY_ITERATIONS }

        val chars = rawPasscode.toCharArray()
        return try {
            val legacy = !prefs.getBoolean(KEY_VERIFY_V2, false)
            val actual = if (legacy) deriveHash(chars, salt, storedIterations)
                else runCatching { deriveV2(rawPasscode, salt, false) }.getOrNull() ?: return false
            val matched = MessageDigest.isEqual(expected, actual)
            actual.fill(0)
            // Upgrading the verifier must never change how an existing SQLCipher file opens.
            if (matched && legacy) {
                runCatching {
                    val upgraded = deriveV2(rawPasscode, salt, false)
                    try {
                        prefs.edit().putString(KEY_PASSCODE_HASH, Base64.encodeToString(upgraded, Base64.NO_WRAP))
                            .putBoolean(KEY_VERIFY_V2, true).remove(KEY_PASSCODE_ITERATIONS).commit()
                    } finally { upgraded.fill(0) }
                }
            }
            if (matched && prefs.getInt(KEY_PASSCODE_LENGTH, 0) == 0) {
                prefs.edit().putInt(KEY_PASSCODE_LENGTH, rawPasscode.length).apply()
            }
            matched
        } finally {
            chars.fill('\u0000')
            expected.fill(0)
            salt.fill(0)
        }
    }

    /**
     * Ищет другой аккаунт (не активный), чей ПИН совпадает с [rawPasscode] — для прямого входа в аккаунт с экрана блокировки.
     */
    fun findMatchingOtherAccount(
        context: Context,
        rawPasscode: String,
        candidateIds: List<String>
    ): String? {
        val current = AnonGramEncryptedDb.activeAccountScope
        for (rawId in candidateIds) {
            val scope = AnonGramEncryptedDb.normalizeScope(rawId)
            if (scope == current || scope == "default") continue
            if (isPasscodeEnabled(context, scope) && verifyPasscode(context, rawPasscode, scope)) {
                return scope
            }
        }
        return null
    }

    /** Only this migration path may derive the previous database key. */
    fun unlockAccount(context: Context, pin: String, scope: String = AnonGramEncryptedDb.activeAccountScope) {
        val prefs = pinPrefs(context,scope)
        val current = deriveDbKeyBytes(context,pin,scope)
        try {
            val migrating = !prefs.getBoolean(KEY_DB_V2,false)
            val previous = if (migrating) {
                check(verifyPasscode(context,pin,scope))
                val salt = Base64.decode(requireNotNull(prefs.getString(KEY_DB_SALT,null)),Base64.NO_WRAP)
                try { deriveHash(pin.toCharArray(),salt,DB_KEY_ITERATIONS) } finally { salt.fill(0) }
            } else null
            try {
                AnonGramEncryptedDb.unlockAccount(context,scope,current,previous,
                    pending = prefs.getBoolean(REKEY_PENDING,false),
                    startMigration = { check(prefs.edit().putBoolean(REKEY_PENDING,true).commit()) },
                    finishMigration = {
                        check(prefs.edit().putBoolean(KEY_DB_V2,true).remove(REKEY_PENDING).commit())
                    })
            } finally { previous?.fill(0) }
        } finally { current.fill(0) }
    }

    fun deriveDbKeyBytes(
        context: Context,
        rawPasscode: String,
        scope: String = AnonGramEncryptedDb.activeAccountScope
    ): ByteArray {
        val prefs = pinPrefs(context, scope)
        val existingSaltB64 = prefs.getString(KEY_DB_SALT, null)
        val dbSalt = if (existingSaltB64.isNullOrBlank()) {
            ByteArray(32).also {
                SecureRandom().nextBytes(it)
                prefs.edit().putString(KEY_DB_SALT, Base64.encodeToString(it, Base64.NO_WRAP)).apply()
            }
        } else {
            Base64.decode(existingSaltB64, Base64.NO_WRAP)
        }
        return try {
            deriveV2(rawPasscode, dbSalt, true)
        } finally { dbSalt.fill(0) }
    }

    fun clearPasscode(
        context: Context,
        scope: String = AnonGramEncryptedDb.activeAccountScope
    ) {
        pinPrefs(context, scope)
            .edit()
            .putBoolean(KEY_PASSCODE_ENABLED, false)
            .remove(KEY_PASSCODE_HASH)
            .remove(KEY_PASSCODE_SALT)
            .remove(KEY_PASSCODE_TYPE)
            .remove(KEY_PASSCODE_LENGTH)
            .remove(KEY_PASSCODE_ITERATIONS)
            .apply()
        if (scope == AnonGramEncryptedDb.activeAccountScope) {
            context.applicationContext.getSharedPreferences(GLOBAL_PREFS, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_PASSCODE_ENABLED, false)
                .remove(KEY_PASSCODE_HASH)
                .remove(KEY_PASSCODE_SALT)
                .apply()
        }
        resetFailedAttempts(context)
    }

    // The non-exportable HMAC key binds both outputs to this Android installation.
    @Synchronized
    private fun deriveV2(raw: String, salt: ByteArray, database: Boolean): ByteArray {
        val alias = "anongram_passcode_hmac_v2"
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val deviceKey = store.getKey(alias, null) as? SecretKey ?: KeyGenerator
            .getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, "AndroidKeyStore").run {
                init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
                    .setDigests(KeyProperties.DIGEST_SHA256).build())
                generateKey()
            }
        val password = raw.toByteArray()
        val stretched = try { NativeCryptoBridge.argon2id(password, salt, database) }
            finally { password.fill(0) }
        return try {
            Mac.getInstance("HmacSHA256").run { init(deviceKey); doFinal(stretched) }
        } finally { stretched.fill(0) }
    }

    private fun deriveHash(password: CharArray, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(password, salt, iterations, KEY_LENGTH_BITS)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            password.fill('\u0000')
            spec.clearPassword()
        }
    }
}
