package com.anongram.app.core.db

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Поставщик 256-битного ключа шифрования SQLCipher БД через Android Keystore (AES-256-GCM).
 * Поддерживает изоляцию ключей по `scope` аккаунта для безопасного мульти-аккаунта.
 */
object KeystoreDbKeyProvider {

    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "anongram_db_master_key"
    private const val LEGACY_PREFS = "anongram_security_settings"
    private const val PREF_WRAPPED_KEY = "key_db_wrapped_key"
    private const val PREF_WRAPPED_IV = "key_db_wrapped_iv"
    private const val PREF_BIO_WRAPPED_KEY = "key_bio_db_wrapped_key"
    private const val PREF_BIO_WRAPPED_IV = "key_bio_db_wrapped_iv"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"

    private fun prefsNameForScope(scope: String): String {
        val clean = scope.trim().lowercase()
        return if (clean.isBlank() || clean == "default") LEGACY_PREFS else "anongram_db_keys_$clean"
    }

    private fun getOrCreateKeystoreKey(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = ks.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    @Synchronized
    fun getOrCreateKeyBytes(
        context: Context,
        scope: String = AnonGramEncryptedDb.activeAccountScope
    ): ByteArray {
        val appCtx = context.applicationContext
        val prefs = appCtx.getSharedPreferences(prefsNameForScope(scope), Context.MODE_PRIVATE)
        val encB64 = prefs.getString(PREF_WRAPPED_KEY, null)
        val ivB64 = prefs.getString(PREF_WRAPPED_IV, null)
        val secretKey = getOrCreateKeystoreKey()

        if (!encB64.isNullOrEmpty() && !ivB64.isNullOrEmpty()) {
            val decrypted = runCatching {
                val cipher = Cipher.getInstance(TRANSFORMATION)
                val iv = Base64.decode(ivB64, Base64.NO_WRAP)
                cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(128, iv))
                cipher.doFinal(Base64.decode(encB64, Base64.NO_WRAP))
            }.getOrNull()
            if (decrypted != null && decrypted.size == 32) {
                return decrypted
            }
        }

        val rawKey = ByteArray(32)
        SecureRandom().nextBytes(rawKey)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey)
        val wrapped = cipher.doFinal(rawKey)
        prefs.edit()
            .putString(PREF_WRAPPED_KEY, Base64.encodeToString(wrapped, Base64.NO_WRAP))
            .putString(PREF_WRAPPED_IV, Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .apply()
        return rawKey
    }

    @Synchronized
    fun copyLegacyKeyToScopeIfMissing(context: Context, targetScope: String) {
        val appCtx = context.applicationContext
        val legacy = appCtx.getSharedPreferences(LEGACY_PREFS, Context.MODE_PRIVATE)
        val target = appCtx.getSharedPreferences(prefsNameForScope(targetScope), Context.MODE_PRIVATE)
        if (!target.getString(PREF_WRAPPED_KEY, null).isNullOrBlank()) return
        val w = legacy.getString(PREF_WRAPPED_KEY, null)
        val iv = legacy.getString(PREF_WRAPPED_IV, null)
        val bw = legacy.getString(PREF_BIO_WRAPPED_KEY, null)
        val biv = legacy.getString(PREF_BIO_WRAPPED_IV, null)
        target.edit().apply {
            if (!w.isNullOrBlank() && !iv.isNullOrBlank()) {
                putString(PREF_WRAPPED_KEY, w)
                putString(PREF_WRAPPED_IV, iv)
            }
            if (!bw.isNullOrBlank() && !biv.isNullOrBlank()) {
                putString(PREF_BIO_WRAPPED_KEY, bw)
                putString(PREF_BIO_WRAPPED_IV, biv)
            }
        }.apply()
    }

    @Synchronized
    fun hasWrappedKey(
        context: Context,
        scope: String = AnonGramEncryptedDb.activeAccountScope
    ): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(prefsNameForScope(scope), Context.MODE_PRIVATE)
        return !prefs.getString(PREF_WRAPPED_KEY, null).isNullOrEmpty() &&
            !prefs.getString(PREF_WRAPPED_IV, null).isNullOrEmpty()
    }

    @Synchronized
    fun clearKey(
        context: Context,
        scope: String = AnonGramEncryptedDb.activeAccountScope
    ) {
        val prefs = context.applicationContext.getSharedPreferences(prefsNameForScope(scope), Context.MODE_PRIVATE)
        prefs.edit()
            .remove(PREF_WRAPPED_KEY)
            .remove(PREF_WRAPPED_IV)
            .apply()
    }

    @Synchronized
    fun saveBioDbKey(
        context: Context,
        rawDbKey: ByteArray,
        scope: String = AnonGramEncryptedDb.activeAccountScope
    ) {
        if (rawDbKey.isEmpty()) return
        runCatching {
            val secretKey = getOrCreateKeystoreKey()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, secretKey)
            val wrapped = cipher.doFinal(rawDbKey)
            context.applicationContext.getSharedPreferences(prefsNameForScope(scope), Context.MODE_PRIVATE)
                .edit()
                .putString(PREF_BIO_WRAPPED_KEY, Base64.encodeToString(wrapped, Base64.NO_WRAP))
                .putString(PREF_BIO_WRAPPED_IV, Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
                .apply()
        }
    }

    @Synchronized
    fun getBioDbKeyBytes(
        context: Context,
        scope: String = AnonGramEncryptedDb.activeAccountScope
    ): ByteArray? {
        val prefs = context.applicationContext.getSharedPreferences(prefsNameForScope(scope), Context.MODE_PRIVATE)
        val encB64 = prefs.getString(PREF_BIO_WRAPPED_KEY, null) ?: return null
        val ivB64 = prefs.getString(PREF_BIO_WRAPPED_IV, null) ?: return null
        return runCatching {
            val secretKey = getOrCreateKeystoreKey()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            val iv = Base64.decode(ivB64, Base64.NO_WRAP)
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(128, iv))
            cipher.doFinal(Base64.decode(encB64, Base64.NO_WRAP))
        }.getOrNull()
    }

    @Synchronized
    fun hasBioDbKey(
        context: Context,
        scope: String = AnonGramEncryptedDb.activeAccountScope
    ): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(prefsNameForScope(scope), Context.MODE_PRIVATE)
        return !prefs.getString(PREF_BIO_WRAPPED_KEY, null).isNullOrEmpty() &&
            !prefs.getString(PREF_BIO_WRAPPED_IV, null).isNullOrEmpty()
    }

    @Synchronized
    fun clearBioDbKey(
        context: Context,
        scope: String = AnonGramEncryptedDb.activeAccountScope
    ) {
        context.applicationContext.getSharedPreferences(prefsNameForScope(scope), Context.MODE_PRIVATE)
            .edit()
            .remove(PREF_BIO_WRAPPED_KEY)
            .remove(PREF_BIO_WRAPPED_IV)
            .apply()
    }
}
