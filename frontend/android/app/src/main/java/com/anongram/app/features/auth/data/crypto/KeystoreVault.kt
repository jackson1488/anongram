package com.anongram.app.features.auth.data.crypto

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.anongram.app.features.auth.domain.model.DeviceRole
import com.anongram.app.features.auth.domain.model.SeedLanguage
import com.anongram.app.features.auth.domain.model.SeedPhrase
import com.anongram.app.features.auth.domain.model.UserIdentity
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator as JceKeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Аппаратно-защищённое хранилище учётных данных пользователя в Android Keystore.
 *
 * Шифрует 24-словную мнемонику и секрет устройства исключительно алгоритмом AES-256-GCM
 * через аппаратный модуль StrongBox (с откатом на TEE при отсутствии StrongBox).
 * Небезопасный raw-Base64 откат полностью удалён.
 */
class KeystoreVault(private val context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val keyStore: KeyStore by lazy {
        KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
    }

    init {
        runCatching { ensureMasterKeyExists() }
    }

    fun hasSession(): Boolean {
        return !prefs.getString(KEY_PUBLIC_ID, null).isNullOrBlank()
    }

    /**
     * Сохраняет идентичность и зашифрованную 24-словную мнемонику (для MASTER-устройства).
     */
    fun saveIdentity(
        identity: UserIdentity,
        seedPhrase: SeedPhrase,
        pin: String? = null,
        deviceSeedHex: String? = null
    ) {
        val encryptedSeed = encryptString(seedPhrase.text)
        val encryptedDeviceSeed = deviceSeedHex?.takeIf { it.isNotBlank() }?.let { encryptString(it) }

        prefs.edit().apply {
            if (prefs.getString(KEY_PUBLIC_ID, null) != identity.publicId) {
                remove(KEY_HYBRID_KEM_PK).remove(KEY_ENCRYPTED_HYBRID_KEM_SK).remove(KEM_CREATED)
                remove(PREVIOUS_PK).remove(PREVIOUS_SK).remove(PREVIOUS_UNTIL)
            }
            putString(KEY_PUBLIC_ID, identity.publicId)
            putString(KEY_NICKNAME, identity.nickname)
            putString(KEY_AVATAR_URI, identity.avatarUri)
            putString(KEY_MASTER_VK, identity.masterVkHex)
            putString(KEY_PQ_MASTER_VK, identity.pqMasterVkHex)
            putString(KEY_MLDSA_VK_B64, identity.mldsaVkBase64)
            putBoolean(KEY_BIOMETRICS, identity.isBiometricsEnabled)
            putBoolean(KEY_PIN_SET, !pin.isNullOrBlank() || identity.isPinSet)
            putString(KEY_HANDLE, identity.handle)
            putString(KEY_DEVICE_ROLE, identity.deviceRole.name)
            putString(KEY_DEVICE_ID_HEX, identity.deviceIdHex)
            putString(KEY_SEED_LANGUAGE, seedPhrase.language.code)
            putString(KEY_ENCRYPTED_SEED, encryptedSeed)
            if (encryptedDeviceSeed != null) {
                putString(KEY_ENCRYPTED_DEVICE_SEED, encryptedDeviceSeed)
            } else {
                remove(KEY_ENCRYPTED_DEVICE_SEED)
            }
            apply()
        }
    }

    /**
     * Сохраняет идентичность привязанного устройства (LINKED), полученную через QR-перенос
     * (без хранения 24-словной мастер-фразы).
     */
    fun saveLinkedIdentity(
        identity: UserIdentity,
        deviceSeedHex: String,
        seedLanguage: SeedLanguage = SeedLanguage.EN
    ) {
        val encryptedDeviceSeed = encryptString(deviceSeedHex)
        prefs.edit().apply {
            if (prefs.getString(KEY_PUBLIC_ID, null) != identity.publicId) {
                remove(KEY_HYBRID_KEM_PK).remove(KEY_ENCRYPTED_HYBRID_KEM_SK).remove(KEM_CREATED)
                remove(PREVIOUS_PK).remove(PREVIOUS_SK).remove(PREVIOUS_UNTIL)
            }
            putString(KEY_PUBLIC_ID, identity.publicId)
            putString(KEY_NICKNAME, identity.nickname)
            putString(KEY_AVATAR_URI, identity.avatarUri)
            putString(KEY_MASTER_VK, identity.masterVkHex)
            putString(KEY_PQ_MASTER_VK, identity.pqMasterVkHex)
            putString(KEY_MLDSA_VK_B64, identity.mldsaVkBase64)
            putBoolean(KEY_BIOMETRICS, identity.isBiometricsEnabled)
            putBoolean(KEY_PIN_SET, identity.isPinSet)
            putString(KEY_HANDLE, identity.handle)
            putString(KEY_DEVICE_ROLE, DeviceRole.LINKED.name)
            putString(KEY_DEVICE_ID_HEX, identity.deviceIdHex)
            putString(KEY_SEED_LANGUAGE, seedLanguage.code)
            remove(KEY_ENCRYPTED_SEED)
            putString(KEY_ENCRYPTED_DEVICE_SEED, encryptedDeviceSeed)
            apply()
        }
        com.anongram.app.features.auth.data.wipe.AccountWipeManager
            .ensureNonMasterLoginCooldownStarted(context, identity.publicId)
    }

    fun updateHandle(handle: String?) {
        prefs.edit().putString(KEY_HANDLE, handle).apply()
    }

    fun updateNickname(nickname: String) {
        if (nickname.isNotBlank()) {
            prefs.edit().putString(KEY_NICKNAME, nickname.trim()).apply()
        }
    }

    fun loadIdentity(): UserIdentity? {
        val publicId = prefs.getString(KEY_PUBLIC_ID, null) ?: return null
        val nickname = prefs.getString(KEY_NICKNAME, "Anonymous") ?: "Anonymous"
        val avatarUri = prefs.getString(KEY_AVATAR_URI, null)
        val masterVkHex = prefs.getString(KEY_MASTER_VK, "") ?: ""
        val pqMasterVkHex = prefs.getString(KEY_PQ_MASTER_VK, null)
        val mldsaVkBase64 = prefs.getString(KEY_MLDSA_VK_B64, null)
        val isBiometrics = prefs.getBoolean(KEY_BIOMETRICS, false)
        val isPinSet = prefs.getBoolean(KEY_PIN_SET, false)
        val handle = prefs.getString(KEY_HANDLE, null)?.takeIf { it.isNotBlank() }
        val roleRaw = prefs.getString(KEY_DEVICE_ROLE, DeviceRole.MASTER.name)
        val role = runCatching { DeviceRole.valueOf(roleRaw ?: DeviceRole.MASTER.name) }
            .getOrDefault(DeviceRole.MASTER)
        val deviceIdHex = prefs.getString(KEY_DEVICE_ID_HEX, "") ?: ""

        return UserIdentity(
            publicId = publicId,
            nickname = nickname,
            avatarUri = avatarUri,
            masterVkHex = masterVkHex,
            pqMasterVkHex = pqMasterVkHex,
            isBiometricsEnabled = isBiometrics,
            isPinSet = isPinSet,
            handle = handle,
            deviceRole = role,
            deviceIdHex = deviceIdHex,
            mldsaVkBase64 = mldsaVkBase64
        )
    }

    fun loadSeedPhrase(): SeedPhrase? {
        val encrypted = prefs.getString(KEY_ENCRYPTED_SEED, null) ?: return null
        val plainText = decryptString(encrypted) ?: return null
        val words = plainText.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        if (words.size != SeedPhrase.WORD_COUNT) return null
        val lang = SeedLanguage.fromCode(loadSeedLanguageCode())
        return SeedPhrase(words = words, language = lang)
    }

    fun loadDeviceSeedHex(): String? {
        val encrypted = prefs.getString(KEY_ENCRYPTED_DEVICE_SEED, null) ?: return null
        return decryptString(encrypted)?.takeIf { it.isNotBlank() }
    }

    /**
     * Возвращает hex 32-байтового Ed25519 seed, соответствующего `masterVkHex`,
     * чтобы подпись QR / Nearby-пакета гарантированно проверялась по настоящему публичному ключу.
     */
    fun resolveMasterSigningSeedHex(): String? {
        val vk = prefs.getString(KEY_MASTER_VK, "")?.trim()?.lowercase().orEmpty()
        if (vk.length != 64) return loadDeviceSeedHex()
        loadDeviceSeedHex()?.trim()?.takeIf { it.length == 64 }?.let { devHex ->
            val pub = runCatching {
                KeyGenerator.deriveEd25519PublicKey(KeyGenerator.hexToBytes(devHex))
                    .joinToString("") { "%02x".format(it) }
            }.getOrNull()
            if (pub.equals(vk, ignoreCase = true)) return devHex
        }
        val phrase = loadSeedPhrase() ?: return loadDeviceSeedHex()
        val seedBytes = runCatching {
            KeyGenerator.deriveMasterEd25519SigningSeed(phrase, expectedMasterVkHex = vk)
        }.getOrNull() ?: return null
        return try {
            val pubHex = KeyGenerator.deriveEd25519PublicKey(seedBytes).joinToString("") { "%02x".format(it) }
            if (pubHex.equals(vk, ignoreCase = true)) {
                seedBytes.joinToString("") { "%02x".format(it) }
            } else null
        } finally {
            seedBytes.fill(0)
        }
    }

    fun isMasterDevice(): Boolean {
        val roleRaw = prefs.getString(KEY_DEVICE_ROLE, DeviceRole.MASTER.name)
        return roleRaw != DeviceRole.LINKED.name
    }

    fun loadDeviceIdHex(): String {
        val stored = prefs.getString(KEY_DEVICE_ID_HEX, "") ?: ""
        if (stored.isNotBlank()) return stored
        val masterVk = prefs.getString(KEY_MASTER_VK, "") ?: ""
        return if (masterVk.isNotBlank()) KeyGenerator.deriveDeviceIdHex(masterVk) else ""
    }

    fun loadSeedLanguageCode(): String {
        return prefs.getString(KEY_SEED_LANGUAGE, SeedLanguage.EN.code) ?: SeedLanguage.EN.code
    }

    fun loadHandle(): String? {
        return prefs.getString(KEY_HANDLE, null)?.takeIf { it.isNotBlank() }
    }

    fun savePendingOfflineCertJson(rawJson: String) {
        if (rawJson.isBlank()) {
            prefs.edit().remove(KEY_PENDING_OFFLINE_CERT).commit()
        } else {
            prefs.edit().putString(KEY_PENDING_OFFLINE_CERT, encryptString(rawJson)).commit()
        }
    }

    fun loadPendingOfflineCertJson(): String? {
        val enc = prefs.getString(KEY_PENDING_OFFLINE_CERT, null) ?: return null
        return decryptString(enc)?.takeIf { it.isNotBlank() }
    }

    fun clearPendingOfflineCertJson() {
        prefs.edit().remove(KEY_PENDING_OFFLINE_CERT).commit()
    }

    fun saveDelegationCertJson(rawJson: String) {
        if (rawJson.isBlank()) {
            prefs.edit().remove(KEY_DELEGATION_CERT).commit()
        } else {
            prefs.edit().putString(KEY_DELEGATION_CERT, encryptString(rawJson)).commit()
        }
    }

    fun loadDelegationCertJson(): String? {
        val enc = prefs.getString(KEY_DELEGATION_CERT, null) ?: return null
        return decryptString(enc)?.takeIf { it.isNotBlank() }
    }

    fun loadDelegationCert(): com.anongram.app.features.transfer.offline.domain.DelegationCert? {
        val raw = loadDelegationCertJson() ?: return null
        return runCatching {
            com.anongram.app.features.transfer.offline.domain.DelegationCert.fromJson(org.json.JSONObject(raw))
        }.getOrNull()
    }

    fun clearDelegationCert() {
        prefs.edit().remove(KEY_DELEGATION_CERT).apply()
    }

    /**
     * Удаляет мастер-ключ шифрования `anongram_master_key_v1` из Android Keystore.
     */
    fun destroyMasterKeystoreEntry() {
        runCatching {
            if (keyStore.containsAlias(KEY_ALIAS)) {
                keyStore.deleteEntry(KEY_ALIAS)
            }
        }
    }

    fun clear() {
        prefs.edit().clear().apply()
    }

    fun exportSnapshot(): org.json.JSONObject? {
        if (!hasSession()) return null
        return org.json.JSONObject().apply {
            put(KEY_PUBLIC_ID, prefs.getString(KEY_PUBLIC_ID, ""))
            put(KEY_NICKNAME, prefs.getString(KEY_NICKNAME, "Anon"))
            put(KEY_AVATAR_URI, prefs.getString(KEY_AVATAR_URI, ""))
            put(KEY_MASTER_VK, prefs.getString(KEY_MASTER_VK, ""))
            put(KEY_PQ_MASTER_VK, prefs.getString(KEY_PQ_MASTER_VK, ""))
            put(KEY_MLDSA_VK_B64, prefs.getString(KEY_MLDSA_VK_B64, ""))
            put(KEY_BIOMETRICS, prefs.getBoolean(KEY_BIOMETRICS, false))
            put(KEY_PIN_SET, prefs.getBoolean(KEY_PIN_SET, false))
            put(KEY_HANDLE, prefs.getString(KEY_HANDLE, ""))
            put(KEY_DEVICE_ROLE, prefs.getString(KEY_DEVICE_ROLE, DeviceRole.MASTER.name))
            put(KEY_DEVICE_ID_HEX, prefs.getString(KEY_DEVICE_ID_HEX, ""))
            put(KEY_SEED_LANGUAGE, prefs.getString(KEY_SEED_LANGUAGE, SeedLanguage.EN.code))
            prefs.getString(KEY_ENCRYPTED_SEED, null)?.let { put(KEY_ENCRYPTED_SEED, it) }
            prefs.getString(KEY_ENCRYPTED_DEVICE_SEED, null)?.let { put(KEY_ENCRYPTED_DEVICE_SEED, it) }
            prefs.getString(KEY_PENDING_OFFLINE_CERT, null)?.let { put(KEY_PENDING_OFFLINE_CERT, it) }
            prefs.getString(KEY_DELEGATION_CERT, null)?.let { put(KEY_DELEGATION_CERT, it) }
            put(KEM_CREATED, prefs.getLong(KEM_CREATED, 0L))
            put(PREVIOUS_UNTIL, prefs.getLong(PREVIOUS_UNTIL, 0L))
            prefs.getString(PREVIOUS_PK, null)?.let { put(PREVIOUS_PK, it) }
            prefs.getString(PREVIOUS_SK, null)?.let { put(PREVIOUS_SK, it) }
            prefs.getString(KEY_HYBRID_KEM_PK, null)?.let { put(KEY_HYBRID_KEM_PK, it) }
            prefs.getString(KEY_ENCRYPTED_HYBRID_KEM_SK, null)?.let { put(KEY_ENCRYPTED_HYBRID_KEM_SK, it) }
        }
    }

    fun restoreSnapshot(snap: org.json.JSONObject): Boolean {
        val pid = snap.optString(KEY_PUBLIC_ID, "").trim()
        if (pid.isBlank() || pid.equals("null", true)) return false
        prefs.edit().apply {
            clear()
            putString(KEY_PUBLIC_ID, pid)
            putString(KEY_NICKNAME, snap.optString(KEY_NICKNAME, "Anon"))
            snap.optString(KEY_AVATAR_URI, "").takeIf { it.isNotBlank() && !it.equals("null", true) }
                ?.let { putString(KEY_AVATAR_URI, it) }
            putString(KEY_MASTER_VK, snap.optString(KEY_MASTER_VK, ""))
            snap.optString(KEY_PQ_MASTER_VK, "").takeIf { it.isNotBlank() && !it.equals("null", true) }
                ?.let { putString(KEY_PQ_MASTER_VK, it) }
            snap.optString(KEY_MLDSA_VK_B64, "").takeIf { it.isNotBlank() && !it.equals("null", true) }
                ?.let { putString(KEY_MLDSA_VK_B64, it) }
            putBoolean(KEY_BIOMETRICS, snap.optBoolean(KEY_BIOMETRICS, false))
            putBoolean(KEY_PIN_SET, snap.optBoolean(KEY_PIN_SET, false))
            snap.optString(KEY_HANDLE, "").takeIf { it.isNotBlank() && !it.equals("null", true) }
                ?.let { putString(KEY_HANDLE, it) }
            putString(KEY_DEVICE_ROLE, snap.optString(KEY_DEVICE_ROLE, DeviceRole.MASTER.name))
            putString(KEY_DEVICE_ID_HEX, snap.optString(KEY_DEVICE_ID_HEX, ""))
            putString(KEY_SEED_LANGUAGE, snap.optString(KEY_SEED_LANGUAGE, SeedLanguage.EN.code))
            snap.optString(KEY_ENCRYPTED_SEED, "").takeIf { it.isNotBlank() && !it.equals("null", true) }
                ?.let { putString(KEY_ENCRYPTED_SEED, it) }
            snap.optString(KEY_ENCRYPTED_DEVICE_SEED, "").takeIf { it.isNotBlank() && !it.equals("null", true) }
                ?.let { putString(KEY_ENCRYPTED_DEVICE_SEED, it) }
            snap.optString(KEY_PENDING_OFFLINE_CERT, "").takeIf { it.isNotBlank() && !it.equals("null", true) }
                ?.let { putString(KEY_PENDING_OFFLINE_CERT, it) }
            snap.optString(KEY_DELEGATION_CERT, "").takeIf { it.isNotBlank() && !it.equals("null", true) }
                ?.let { putString(KEY_DELEGATION_CERT, it) }
            putLong(KEM_CREATED, snap.optLong(KEM_CREATED))
            putLong(PREVIOUS_UNTIL, snap.optLong(PREVIOUS_UNTIL))
            if (snap.optLong(PREVIOUS_UNTIL) > System.currentTimeMillis() / 1000) {
                putString(PREVIOUS_PK, snap.optString(PREVIOUS_PK))
                putString(PREVIOUS_SK, snap.optString(PREVIOUS_SK))
            }
            snap.optString(KEY_HYBRID_KEM_PK, "").takeIf { it.isNotBlank() && !it.equals("null", true) }
                ?.let { putString(KEY_HYBRID_KEM_PK, it) }
            snap.optString(KEY_ENCRYPTED_HYBRID_KEM_SK, "").takeIf { it.isNotBlank() && !it.equals("null", true) }
                ?.let { putString(KEY_ENCRYPTED_HYBRID_KEM_SK, it) }
            commit()
        }
        return true
    }

    /**
     * Общий гибридный ключ аккаунта (`X25519 + ML-KEM-1024`) для приёма групповых и P2P конвертов v2
     * на всех связанных устройствах (без N*50 перегрузок при большом числе устройств).
     */
    fun getOrCreateHybridKemKeypair(): Pair<ByteArray, ByteArray>? = synchronized(kemLock) {
        readPair(KEY_HYBRID_KEM_PK, KEY_ENCRYPTED_HYBRID_KEM_SK)
            ?: if (!prefs.contains(KEY_ENCRYPTED_HYBRID_KEM_SK)) generatePair(nowSeconds()) else null
    }

    internal fun notificationPreviewKey(account: String, create: Boolean): Pair<ByteArray, ByteArray>? = synchronized(kemLock) {
        if (loadIdentity()?.publicId != account) return null
        val store = previewPrefs(account)
        val stored = store.getString("key", null)
        val combined = if (stored != null) decryptBytes(stored)
            else if (create) com.anongram.app.core.crypto.NativeCryptoBridge.generateStoredKem() else null
        if (combined == null) return null
        try {
            if (combined.size != 4800) return null
            if (stored == null && !store.edit().putString("key", encryptBytes(combined)).commit()) return null
            combined.copyOfRange(0, 1600) to combined.copyOfRange(1600, combined.size)
        } finally {
            combined.fill(0)
        }
    }

    internal fun clearNotificationPreviewKey(account: String) {
        synchronized(kemLock) { previewPrefs(account).edit().remove("key").commit() }
    }

    internal fun sealNotificationProfile(text: String): String = encryptString(text)

    internal fun openNotificationProfile(text: String): String? = decryptString(text)

    private fun previewPrefs(account: String) = context.getSharedPreferences(
        com.anongram.app.core.db.AnonGramEncryptedDb.scopedPrefsName("anongram_preview_key", account),
        Context.MODE_PRIVATE
    )

    private fun nowSeconds() = System.currentTimeMillis() / 1000L

    private fun readPair(publicKey: String, encryptedKey: String): Pair<ByteArray, ByteArray>? = runCatching {
        val pk = Base64.decode(prefs.getString(publicKey, null) ?: return null, Base64.NO_WRAP)
        if (pk.size != 1600) return null
        val encrypted = prefs.getString(encryptedKey, null) ?: return null
        val plain = decryptBytes(encrypted) ?: return null
        val sk = try { Base64.decode(plain, Base64.NO_WRAP) } finally { plain.fill(0) }
        pk to sk
    }.getOrNull()

    fun previousKemKeypair(): Pair<ByteArray, ByteArray>? = synchronized(kemLock) {
        if (nowSeconds() < prefs.getLong(PREVIOUS_UNTIL, 0L)) readPair(PREVIOUS_PK, PREVIOUS_SK)
        else {
            if (prefs.contains(PREVIOUS_SK)) prefs.edit().remove(PREVIOUS_PK).remove(PREVIOUS_SK).remove(PREVIOUS_UNTIL).commit()
            null
        }
    }

    fun publicationKey(): Pair<ByteArray, Long>? = synchronized(kemLock) {
        val now = nowSeconds()
        val created = prefs.getLong(KEM_CREATED, 0L)
        if (prefs.contains(PREVIOUS_SK) && now >= prefs.getLong(PREVIOUS_UNTIL, 0L)) {
            prefs.edit().remove(PREVIOUS_PK).remove(PREVIOUS_SK).remove(PREVIOUS_UNTIL).commit()
        }
        if (created > 0 && now in created until created + ROTATE_SECONDS) {
            val pk = prefs.getString(KEY_HYBRID_KEM_PK, null) ?: return null
            return Base64.decode(pk, Base64.NO_WRAP) to (created + ROTATE_SECONDS)
        }
        val fresh = generatePair(now) ?: return null
        fresh.second.fill(0)
        fresh.first to (now + ROTATE_SECONDS)
    }

    private fun generatePair(now: Long): Pair<ByteArray, ByteArray>? {
        val combined = com.anongram.app.core.crypto.NativeCryptoBridge.generateStoredKem() ?: return null
        if (combined.size != 1600 + 32 + 3168) { combined.fill(0); return null }
        val pk = combined.copyOfRange(0, 1600)
        val sk = combined.copyOfRange(1600, combined.size)
        combined.fill(0)
        val pkB64 = Base64.encodeToString(pk, Base64.NO_WRAP)
        ensureMasterKeyExists()
        val encoded = Base64.encode(sk, Base64.NO_WRAP)
        val encryptedSecret = try { encryptBytes(encoded) } finally { encoded.fill(0) }
        val editor = prefs.edit()
        if (prefs.contains(KEY_ENCRYPTED_HYBRID_KEM_SK)) {
            editor.putString(PREVIOUS_PK, prefs.getString(KEY_HYBRID_KEM_PK, null))
                .putString(PREVIOUS_SK, prefs.getString(KEY_ENCRYPTED_HYBRID_KEM_SK, null))
                .putLong(PREVIOUS_UNTIL, now + 2 * 86400L)
        }
        val stored = editor.putString(KEY_HYBRID_KEM_PK, pkB64)
            .putString(KEY_ENCRYPTED_HYBRID_KEM_SK, encryptedSecret)
            .putLong(KEM_CREATED, now)
            .commit()
        if (!stored) { sk.fill(0); return null }
        return pk to sk
    }

    // ---------------------------------------------------------------------------------------------
    // Аппаратное шифрование AES-256-GCM через Android Keystore (StrongBox -> TEE)
    // ---------------------------------------------------------------------------------------------

    private fun ensureMasterKeyExists() {
        if (keyStore.containsAlias(KEY_ALIAS)) return

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val strongBoxCreated = runCatching {
                generateAesGcmKey(strongBox = true)
            }.isSuccess
            if (strongBoxCreated) return
        }
        generateAesGcmKey(strongBox = false)
    }

    private fun generateAesGcmKey(strongBox: Boolean) {
        val keyGenerator = JceKeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            KEYSTORE_PROVIDER
        )
        val builder = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
        if (strongBox && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            builder.setIsStrongBoxBacked(true)
        }
        keyGenerator.init(builder.build())
        keyGenerator.generateKey()
    }

    private fun getSecretKey(): SecretKey {
        ensureMasterKeyExists()
        return keyStore.getKey(KEY_ALIAS, null) as SecretKey
    }

    fun encryptAuxString(plainText: String): String = encryptString(plainText)

    fun decryptAuxString(encodedText: String): String? = decryptString(encodedText)

    data class SnapshotCredentials(
        val identity: UserIdentity,
        val seedPhrase: SeedPhrase?,
        val deviceSeedHex: String?
    )

    fun parseSnapshotCredentials(snap: org.json.JSONObject): SnapshotCredentials? {
        val pid = snap.optString(KEY_PUBLIC_ID, "").trim()
        if (pid.isBlank() || pid.equals("null", true)) return null
        val roleRaw = snap.optString(KEY_DEVICE_ROLE, DeviceRole.MASTER.name)
        val role = runCatching { DeviceRole.valueOf(roleRaw) }.getOrDefault(DeviceRole.MASTER)
        val identity = UserIdentity(
            publicId = pid,
            nickname = snap.optString(KEY_NICKNAME, "Anon"),
            avatarUri = snap.optString(KEY_AVATAR_URI, "").takeIf { it.isNotBlank() && !it.equals("null", true) },
            masterVkHex = snap.optString(KEY_MASTER_VK, ""),
            pqMasterVkHex = snap.optString(KEY_PQ_MASTER_VK, "").takeIf { it.isNotBlank() && !it.equals("null", true) },
            isBiometricsEnabled = snap.optBoolean(KEY_BIOMETRICS, false),
            isPinSet = snap.optBoolean(KEY_PIN_SET, false),
            handle = snap.optString(KEY_HANDLE, "").takeIf { it.isNotBlank() && !it.equals("null", true) },
            deviceRole = role,
            deviceIdHex = snap.optString(KEY_DEVICE_ID_HEX, ""),
            mldsaVkBase64 = snap.optString(KEY_MLDSA_VK_B64, "").takeIf { it.isNotBlank() && !it.equals("null", true) }
        )
        val encSeed = snap.optString(KEY_ENCRYPTED_SEED, "").takeIf { it.isNotBlank() }
        val lang = SeedLanguage.fromCode(snap.optString(KEY_SEED_LANGUAGE, SeedLanguage.EN.code))
        val phrase = encSeed?.let { decryptString(it) }?.let { raw ->
            val words = raw.trim().split(Regex("\\s+")).filter { w -> w.isNotBlank() }
            if (words.size == SeedPhrase.WORD_COUNT) SeedPhrase(words = words, language = lang) else null
        }
        val devSeed = snap.optString(KEY_ENCRYPTED_DEVICE_SEED, "").takeIf { it.isNotBlank() }?.let { decryptString(it) }
        return SnapshotCredentials(identity = identity, seedPhrase = phrase, deviceSeedHex = devSeed)
    }

    private fun encryptString(plainText: String): String {
        val bytes = plainText.toByteArray(StandardCharsets.UTF_8)
        return try { encryptBytes(bytes) } finally { bytes.fill(0) }
    }

    private fun encryptBytes(bytes: ByteArray): String {
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getSecretKey())
        val iv = cipher.iv
        val cipherText = cipher.doFinal(bytes)

        val combined = ByteArray(iv.size + cipherText.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(cipherText, 0, combined, iv.size, cipherText.size)
        return Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    private fun decryptString(encodedText: String): String? {
        val bytes = decryptBytes(encodedText) ?: return null
        return try { String(bytes, StandardCharsets.UTF_8) } finally { bytes.fill(0) }
    }

    private fun decryptBytes(encodedText: String): ByteArray? {
        return runCatching {
            val combined = Base64.decode(encodedText, Base64.NO_WRAP)
            if (combined.size <= GCM_IV_LENGTH) return@runCatching null

            val iv = combined.copyOfRange(0, GCM_IV_LENGTH)
            val cipherText = combined.copyOfRange(GCM_IV_LENGTH, combined.size)
            val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getSecretKey(), GCMParameterSpec(128, iv))
            cipher.doFinal(cipherText)
        }.getOrNull()
    }

    companion object {
        const val KEY_ALIAS = "anongram_master_key_v1"
        private const val PREFS_NAME = "anongram_keystore_vault"
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_IV_LENGTH = 12

        private const val KEY_PUBLIC_ID = "vault_public_id"
        private const val KEY_NICKNAME = "vault_nickname"
        private const val KEY_AVATAR_URI = "vault_avatar_uri"
        private const val KEY_MASTER_VK = "vault_master_vk"
        private const val KEY_PQ_MASTER_VK = "vault_pq_master_vk"
        private const val KEY_MLDSA_VK_B64 = "vault_mldsa_vk_b64"
        private const val KEY_BIOMETRICS = "vault_biometrics"
        private const val KEY_PIN_SET = "vault_pin_set"
        private const val KEY_HANDLE = "vault_handle"
        private const val KEY_DEVICE_ROLE = "vault_device_role"
        private const val KEY_DEVICE_ID_HEX = "vault_device_id_hex"
        private const val KEY_SEED_LANGUAGE = "vault_seed_language"
        private const val KEY_ENCRYPTED_SEED = "vault_encrypted_seed"
        private const val KEY_ENCRYPTED_DEVICE_SEED = "vault_encrypted_device_seed"
        private const val KEY_PENDING_OFFLINE_CERT = "vault_pending_offline_cert"
        private const val KEY_DELEGATION_CERT = "vault_delegation_cert"
        private val kemLock = Any()
        private const val ROTATE_SECONDS = 6 * 86400L
        private const val KEM_CREATED = "kem_created"
        private const val PREVIOUS_PK = "kem_prev_pk"
        private const val PREVIOUS_SK = "kem_prev_enc_sk"
        private const val PREVIOUS_UNTIL = "kem_prev_until"
        private const val KEY_HYBRID_KEM_PK = "vault_hybrid_kem_pk_b64"
        private const val KEY_ENCRYPTED_HYBRID_KEM_SK = "vault_encrypted_hybrid_kem_sk"
    }
}
