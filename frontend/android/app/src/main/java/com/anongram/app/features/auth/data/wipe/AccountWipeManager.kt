package com.anongram.app.features.auth.data.wipe

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import com.anongram.app.core.crypto.NativeCryptoBridge
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.core.db.KeystoreDbKeyProvider
import com.anongram.app.core.db.schema.chats.ChatsDbDao
import com.anongram.app.core.theme.SharedPrefsThemeRepository
import com.anongram.app.features.auth.data.MultiAccountStore
import com.anongram.app.features.auth.data.crypto.KeyGenerator
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import com.anongram.app.features.auth.data.remote.AuthRemoteApi
import com.anongram.app.features.auth.data.remote.HttpApiException
import com.anongram.app.features.auth.domain.model.DeviceRole
import com.anongram.app.features.auth.domain.model.SeedPhrase
import com.anongram.app.features.auth.registration.data.PendingRegistrationSyncManager
import com.anongram.app.features.settings.security.data.PasscodeStore
import com.anongram.app.features.transfer.PendingOutboxStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.security.KeyStore
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Менеджер локальной и необратимой серверной очистки учётной записи AnonGram.
 *
 * - Поддерживает строгую изоляцию: выход/удаление одного аккаунта стирает только его БД,
 *   медиа и preferences, не затрагивая остальные добавленные аккаунты.
 * - Для не-Мастер устройств предоставляет защиту удаления 24-часовым таймером (или проверку облачного пароля)
 *   при предъявлении 24-словной seed-фразы.
 */
object AccountWipeManager {

    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val DB_KEY_ALIAS = "anongram_db_master_key"
    private const val DB_NAME = "anongram.db"
    private const val SHRED_BUFFER_BYTES = 8192
    private const val MAX_FAST_SHRED_BYTES = 64L * 1024L
    private const val NON_MASTER_BURN_PREFS = "anongram_nonmaster_burn_timers"
    const val NON_MASTER_BURN_COOLDOWN_MS = 24L * 60L * 60L * 1000L

    private val LEGACY_UNSCOPED_PREF_NAMES = listOf(
        "anongram_keystore_vault",
        "anongram_profile_meta",
        "anongram_security_settings",
        "anongram_contacts_store",
        "anongram_profile_avatar",
        "anongram_profile_appearance",
        "anongram_privacy_policy",
        "anongram_blocked_users",
        "anongram_per_chat_themes",
        "anongram_device_geo",
        "anongram_passcode_prefs",
        "anongram_pending_reg",
        "anongram_pending_reg_sync",
        "anongram_dev_mode",
        "anongram_multi_accounts"
    )

    private val SCOPED_PREF_PREFIXES = listOf(
        "anongram_pin",
        "anongram_db_keys",
        "anongram_profile_meta",
        "anongram_contacts_store",
        "anongram_profile_avatar",
        "anongram_profile_appearance",
        "anongram_privacy_policy",
        "anongram_blocked_users",
        "anongram_per_chat_themes",
        "anongram_archive_settings",
        "anongram_deleted_accounts",
        "anongram_auto_download_prefs",
        "anongram_media_autodownload"
    )

    private val shredInProgress = AtomicBoolean(false)
    private val shredScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    var onVolatileLockHook: (() -> Unit)? = null

    private const val CLOCK_JUMP_TOLERANCE_MS = 120_000L
    private const val REBOOT_CLOCK_JUMP_TOLERANCE_MS = 300_000L

    data class NonMasterBurnCooldownStatus(
        val unlockAtMs: Long,
        val remainingMs: Long,
        val isReady: Boolean,
        val tamperDetected: Boolean,
        val requiresServerTimeCheck: Boolean = false
    )

    private data class NonMasterBurnRecord(
        val startWallMs: Long,
        val startElapsedMs: Long,
        val startBootCount: Int,
        val accumulatedElapsedMs: Long,
        val lastObservedWallMs: Long,
        val lastObservedElapsedMs: Long,
        val serverStartUnixMs: Long?,
        val serverUnlockUnixMs: Long?,
        val tamperDetected: Boolean = false
    )

    private fun getBootCount(context: Context): Int = runCatching {
        Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
    }.getOrDefault(-1)

    private fun loadBurnRecord(appCtx: Context, pid: String): NonMasterBurnRecord? {
        val prefs = appCtx.getSharedPreferences(NON_MASTER_BURN_PREFS, Context.MODE_PRIVATE)
        val enc = prefs.getString("burn_record_$pid", null)
        if (enc != null) {
            val raw = KeystoreVault(appCtx).decryptAuxString(enc) ?: return null
            return runCatching {
                val obj = JSONObject(raw)
                val serverStart = obj.optLong("serverStartUnixMs", -1L).takeIf { it > 0L }
                val serverUnlock = obj.optLong("serverUnlockUnixMs", -1L).takeIf { it > 0L }
                NonMasterBurnRecord(
                    startWallMs = obj.getLong("startWallMs"),
                    startElapsedMs = obj.getLong("startElapsedMs"),
                    startBootCount = obj.getInt("startBootCount"),
                    accumulatedElapsedMs = obj.optLong("accumulatedElapsedMs", 0L).coerceAtLeast(0L),
                    lastObservedWallMs = obj.optLong("lastObservedWallMs", obj.getLong("startWallMs")),
                    lastObservedElapsedMs = obj.optLong("lastObservedElapsedMs", obj.getLong("startElapsedMs")),
                    serverStartUnixMs = serverStart,
                    serverUnlockUnixMs = serverUnlock,
                    tamperDetected = obj.optBoolean("tamperDetected", false)
                )
            }.getOrNull()
        }
        // Миграция устаревшей записи burn_at_<pid>: при наличии старой записи пересоздаём защищённый таймер с текущим elapsed
        val legacyEnc = prefs.getString("burn_at_$pid", null) ?: return null
        val legacyUnlock = KeystoreVault(appCtx).decryptAuxString(legacyEnc)?.toLongOrNull() ?: return null
        val nowWall = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        val remaining = (legacyUnlock - nowWall).coerceIn(0L, NON_MASTER_BURN_COOLDOWN_MS)
        val elapsedAlready = (NON_MASTER_BURN_COOLDOWN_MS - remaining).coerceAtLeast(0L)
        val migrated = NonMasterBurnRecord(
            startWallMs = nowWall,
            startElapsedMs = nowElapsed,
            startBootCount = getBootCount(appCtx),
            accumulatedElapsedMs = elapsedAlready,
            lastObservedWallMs = nowWall,
            lastObservedElapsedMs = nowElapsed,
            serverStartUnixMs = null,
            serverUnlockUnixMs = null,
            tamperDetected = false
        )
        saveBurnRecord(appCtx, pid, migrated)
        prefs.edit().remove("burn_at_$pid").commit()
        return migrated
    }

    private fun saveBurnRecord(appCtx: Context, pid: String, record: NonMasterBurnRecord) {
        val obj = JSONObject().apply {
            put("startWallMs", record.startWallMs)
            put("startElapsedMs", record.startElapsedMs)
            put("startBootCount", record.startBootCount)
            put("accumulatedElapsedMs", record.accumulatedElapsedMs)
            put("lastObservedWallMs", record.lastObservedWallMs)
            put("lastObservedElapsedMs", record.lastObservedElapsedMs)
            if (record.serverStartUnixMs != null) put("serverStartUnixMs", record.serverStartUnixMs)
            if (record.serverUnlockUnixMs != null) put("serverUnlockUnixMs", record.serverUnlockUnixMs)
            put("tamperDetected", record.tamperDetected)
        }
        val enc = KeystoreVault(appCtx).encryptAuxString(obj.toString())
        appCtx.getSharedPreferences(NON_MASTER_BURN_PREFS, Context.MODE_PRIVATE)
            .edit().putString("burn_record_$pid", enc).commit()
    }

    fun ensureNonMasterLoginCooldownStarted(context: Context, publicId: String) {
        val appCtx = context.applicationContext
        val pid = publicId.trim().lowercase()
        if (pid.isBlank() || pid == "default") return
        if (loadBurnRecord(appCtx, pid) != null) return
        val nowWall = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        val record = NonMasterBurnRecord(
            startWallMs = nowWall,
            startElapsedMs = nowElapsed,
            startBootCount = getBootCount(appCtx),
            accumulatedElapsedMs = 0L,
            lastObservedWallMs = nowWall,
            lastObservedElapsedMs = nowElapsed,
            serverStartUnixMs = null,
            serverUnlockUnixMs = null,
            tamperDetected = false
        )
        saveBurnRecord(appCtx, pid, record)
    }

    suspend fun start24hBurnCooldown(context: Context, publicId: String): NonMasterBurnCooldownStatus =
        withContext(Dispatchers.IO) {
            val appCtx = context.applicationContext
            val pid = publicId.trim().lowercase()
            val nowWall = System.currentTimeMillis()
            val nowElapsed = SystemClock.elapsedRealtime()
            val bootCount = getBootCount(appCtx)
            val serverNowMs = AuthRemoteApi.fetchServerTimeMs(appCtx, pid)
            val record = NonMasterBurnRecord(
                startWallMs = nowWall,
                startElapsedMs = nowElapsed,
                startBootCount = bootCount,
                accumulatedElapsedMs = 0L,
                lastObservedWallMs = nowWall,
                lastObservedElapsedMs = nowElapsed,
                serverStartUnixMs = serverNowMs,
                serverUnlockUnixMs = serverNowMs?.plus(NON_MASTER_BURN_COOLDOWN_MS),
                tamperDetected = false
            )
            saveBurnRecord(appCtx, pid, record)
            NonMasterBurnCooldownStatus(
                unlockAtMs = nowWall + NON_MASTER_BURN_COOLDOWN_MS,
                remainingMs = NON_MASTER_BURN_COOLDOWN_MS,
                isReady = false,
                tamperDetected = false,
                requiresServerTimeCheck = false
            )
        }

    fun get24hBurnCooldownStatus(
        context: Context,
        publicId: String,
        serverNowMs: Long? = null
    ): NonMasterBurnCooldownStatus? {
        val appCtx = context.applicationContext
        val pid = publicId.trim().lowercase()
        val record = loadBurnRecord(appCtx, pid) ?: return null
        val nowWall = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        val currentBootCount = getBootCount(appCtx)
        val sameBoot = currentBootCount != -1 && currentBootCount == record.startBootCount

        // Вычисляем доверенное монотонное время с учётом возможной перезагрузки
        val currentBootElapsed = if (sameBoot) {
            (nowElapsed - record.startElapsedMs).coerceAtLeast(0L)
        } else {
            nowElapsed.coerceAtLeast(0L)
        }
        val prevBootElapsed = if (sameBoot) {
            record.accumulatedElapsedMs
        } else {
            record.accumulatedElapsedMs + (record.lastObservedElapsedMs - record.startElapsedMs).coerceAtLeast(0L)
        }
        val totalMonotonicElapsed = prevBootElapsed + currentBootElapsed

        // Детекция подмены системной даты/времени (прыжок вперёд или откат назад)
        var tamper = record.tamperDetected
        if (sameBoot) {
            val monotonicSinceLast = (nowElapsed - record.lastObservedElapsedMs).coerceAtLeast(0L)
            val wallSinceLast = nowWall - record.lastObservedWallMs
            if (wallSinceLast > monotonicSinceLast + CLOCK_JUMP_TOLERANCE_MS ||
                wallSinceLast < -CLOCK_JUMP_TOLERANCE_MS
            ) {
                tamper = true
            }
        } else {
            val wallSinceLast = nowWall - record.lastObservedWallMs
            if (wallSinceLast > nowElapsed + REBOOT_CLOCK_JUMP_TOLERANCE_MS ||
                wallSinceLast < -CLOCK_JUMP_TOLERANCE_MS
            ) {
                tamper = true
            }
        }

        if (serverNowMs != null) {
            val serverStart = record.serverStartUnixMs ?: (serverNowMs - totalMonotonicElapsed)
            val serverUnlock = record.serverUnlockUnixMs ?: (serverStart + NON_MASTER_BURN_COOLDOWN_MS)
            val remainingMs = (serverUnlock - serverNowMs).coerceAtLeast(0L)
            val isReady = remainingMs <= 0L
            if (!isReady && (nowWall - record.startWallMs) >= NON_MASTER_BURN_COOLDOWN_MS) {
                tamper = true
            }
            val updated = record.copy(
                startBootCount = currentBootCount,
                startElapsedMs = if (sameBoot) record.startElapsedMs else 0L,
                accumulatedElapsedMs = prevBootElapsed,
                lastObservedWallMs = nowWall,
                lastObservedElapsedMs = nowElapsed,
                serverStartUnixMs = serverStart,
                serverUnlockUnixMs = serverUnlock,
                tamperDetected = tamper
            )
            if (updated != record) {
                saveBurnRecord(appCtx, pid, updated)
            }
            return NonMasterBurnCooldownStatus(
                unlockAtMs = nowWall + remainingMs,
                remainingMs = remainingMs,
                isReady = isReady,
                tamperDetected = tamper,
                requiresServerTimeCheck = false
            )
        }

        // Оффлайн-режим: полагаемся строго на монотонное время и счётчик загрузок
        val remainingMs = (NON_MASTER_BURN_COOLDOWN_MS - totalMonotonicElapsed).coerceAtLeast(0L)
        val isReady = remainingMs <= 0L
        val requiresServerCheck = !sameBoot && !isReady
        val shouldPersist = !sameBoot ||
            tamper != record.tamperDetected ||
            kotlin.math.abs(nowElapsed - record.lastObservedElapsedMs) >= 15_000L
        if (shouldPersist) {
            val updated = record.copy(
                startBootCount = currentBootCount,
                startElapsedMs = if (sameBoot) record.startElapsedMs else 0L,
                accumulatedElapsedMs = prevBootElapsed,
                lastObservedWallMs = nowWall,
                lastObservedElapsedMs = nowElapsed,
                tamperDetected = tamper
            )
            saveBurnRecord(appCtx, pid, updated)
        }
        return NonMasterBurnCooldownStatus(
            unlockAtMs = nowWall + remainingMs,
            remainingMs = remainingMs,
            isReady = isReady,
            tamperDetected = tamper,
            requiresServerTimeCheck = requiresServerCheck
        )
    }

    suspend fun refresh24hBurnCooldownStatus(
        context: Context,
        publicId: String
    ): NonMasterBurnCooldownStatus? = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val pid = publicId.trim().lowercase()
        if (loadBurnRecord(appCtx, pid) == null) return@withContext null
        val serverNowMs = AuthRemoteApi.fetchServerTimeMs(appCtx, pid)
        get24hBurnCooldownStatus(appCtx, pid, serverNowMs)
    }

    fun get24hBurnUnlockAtMs(context: Context, publicId: String): Long? =
        get24hBurnCooldownStatus(context, publicId)?.unlockAtMs

    fun clear24hBurnCooldown(context: Context, publicId: String) {
        val appCtx = context.applicationContext
        val pid = publicId.trim().lowercase()
        appCtx.getSharedPreferences(NON_MASTER_BURN_PREFS, Context.MODE_PRIVATE)
            .edit()
            .remove("burn_record_$pid")
            .remove("burn_at_$pid")
            .commit()
    }

    /**
     * Проверяет облачный пароль пользователя на сервере для немедленного сжигания с не-Мастер устройства.
     */
    suspend fun verifyCloudPasswordForBurn(context: Context, rawPassword: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            if (rawPassword.length < 6 || rawPassword.any { it.isWhitespace() }) {
                return@withContext Result.failure(IllegalArgumentException("Неверный облачный пароль"))
            }
            val appCtx = context.applicationContext
            val vault = KeystoreVault(appCtx)
            val identity = vault.loadIdentity()
                ?: return@withContext Result.failure(IllegalStateException("Нет активной сессии"))
            val deviceSeedHex = vault.loadDeviceSeedHex().orEmpty()
            val devicePkHex = runCatching {
                val seedBytes = KeyGenerator.hexToBytes(deviceSeedHex)
                KeyGenerator.deriveEd25519PublicKey(seedBytes).joinToString("") { "%02x".format(it) }
            }.getOrElse { identity.masterVkHex }
            val devIdHex = vault.loadDeviceIdHex().ifBlank { identity.deviceIdHex }
            val tokenHex = KeyGenerator.deriveLiteRecoveryTokenHex(rawPassword, identity.publicId)
            AuthRemoteApi.recoverLite(
                context = appCtx,
                publicId = identity.publicId,
                handle = identity.handle?.removePrefix("@"),
                liteAuthTokenHex = tokenHex,
                newDeviceIdHex = devIdHex,
                newDevicePkHex = devicePkHex,
                newDeviceName = "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}"
            ).map { Unit }
        }

    /**
     * Мгновенный отзыв локальной сессии: закрывает живые транспорты, сбрасывает ключи в RAM,
     * удаляет аппаратные алиасы KeystoreVault/SQLCipher и блокирует БД за миллисекунды.
     */
    fun lockAndClearVolatileState(context: Context, destroyMasterKey: Boolean = true) {
        val appCtx = context.applicationContext
        val activeChatIds = runCatching { ChatsDbDao.loadAllChatMeta().keys.toList() }.getOrDefault(emptyList())

        runCatching { onVolatileLockHook?.invoke() }
        runCatching { AnonGramEncryptedDb.lock() }

        runCatching {
            val vault = KeystoreVault(appCtx)
            vault.clear()
            if (destroyMasterKey) vault.destroyMasterKeystoreEntry()
        }
        runCatching { KeystoreDbKeyProvider.clearKey(appCtx) }
        if (destroyMasterKey) {
            runCatching {
                val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
                if (ks.containsAlias(KeystoreVault.KEY_ALIAS)) {
                    ks.deleteEntry(KeystoreVault.KEY_ALIAS)
                }
                if (ks.containsAlias(DB_KEY_ALIAS)) {
                    ks.deleteEntry(DB_KEY_ALIAS)
                }
            }
        }
        runCatching { PasscodeStore.clearPasscode(appCtx) }

        shredScope.launch {
            runCatching {
                NativeCryptoBridge.wipeSessionKeys("default")
                activeChatIds.forEach { chatId ->
                    NativeCryptoBridge.wipeSessionKeys(chatId)
                }
            }
        }
    }

    /**
     * Синхронно отвязывает и удаляет все БД/медиа/preferences ТОЛЬКО одного аккаунта [rawScope],
     * не затрагивая остальные добавленные аккаунты. Быстро и без гонки с новой регистрацией.
     */
    fun shredSingleAccountArtifacts(
        context: Context,
        rawScope: String,
        rawPublicId: String? = null
    ) {
        val appCtx = context.applicationContext
        val scope = AnonGramEncryptedDb.normalizeScope(rawScope)
        PendingOutboxStore.clearForAccount(appCtx, scope)
        if (!rawPublicId.isNullOrBlank()) {
            PendingRegistrationSyncManager.clearPending(appCtx, rawPublicId)
            clear24hBurnCooldown(appCtx, rawPublicId)
        }
        runCatching { KeystoreDbKeyProvider.clearKey(appCtx, scope) }

        val filesToShredLater = mutableListOf<File>()
        val dbName = AnonGramEncryptedDb.dbNameForScope(scope)
        val dbFile = appCtx.getDatabasePath(dbName)
        stageFileForBackgroundShred(dbFile)?.let(filesToShredLater::add)
        listOf("-wal", "-shm", "-journal").forEach { suffix ->
            stageFileForBackgroundShred(File(dbFile.parentFile, dbName + suffix))?.let(filesToShredLater::add)
        }

        val mediaBase = File(appCtx.filesDir, "media_enc")
        if (scope == "default") {
            mediaBase.listFiles()?.forEach { child ->
                if (!child.name.startsWith("acct_")) {
                    stageDirForBackgroundShred(child)?.let(filesToShredLater::add)
                }
            }
        } else {
            stageDirForBackgroundShred(File(mediaBase, "acct_$scope"))?.let(filesToShredLater::add)
        }

        val dataDir = appCtx.filesDir?.parentFile
        val prefsDir = dataDir?.let { File(it, "shared_prefs") }
        val prefNames = buildList {
            if (scope == "default") {
                SCOPED_PREF_PREFIXES.forEach { add(it) }
            } else {
                SCOPED_PREF_PREFIXES.forEach { add("${it}_$scope") }
            }
        }
        prefNames.forEach { prefName ->
            runCatching { appCtx.getSharedPreferences(prefName, Context.MODE_PRIVATE).edit().clear().commit() }
            if (prefsDir != null) {
                stageFileForBackgroundShred(File(prefsDir, "$prefName.xml"))?.let(filesToShredLater::add)
                stageFileForBackgroundShred(File(prefsDir, "$prefName.xml.bak"))?.let(filesToShredLater::add)
            }
        }

        if (filesToShredLater.isNotEmpty()) {
            shredScope.launch {
                filesToShredLater.forEach { f ->
                    if (f.isDirectory) shredDirectoryContents(f, removeDirItself = true)
                    else shredFile(f)
                }
            }
        }
    }

    private fun stageFileForBackgroundShred(file: File?): File? {
        if (file == null || !file.exists()) return null
        val parent = file.parentFile ?: return file
        val staged = File(parent, ".shred_${UUID.randomUUID().toString().replace("-", "").take(10)}")
        return if (runCatching { file.renameTo(staged) }.getOrDefault(false)) staged else file
    }

    private fun stageDirForBackgroundShred(dir: File?): File? {
        if (dir == null || !dir.exists()) return null
        val parent = dir.parentFile ?: return dir
        val staged = File(parent, ".shred_dir_${UUID.randomUUID().toString().replace("-", "").take(10)}")
        return if (runCatching { dir.renameTo(staged) }.getOrDefault(false)) staged else dir
    }

    /**
     * Запускает фоновое затирание дисковых артефактов после полного выхода из последнего аккаунта.
     */
    fun launchBackgroundShred(context: Context) {
        val appCtx = context.applicationContext
        val staged = stageAllForFullWipeSynchronously(appCtx)
        shredScope.launch {
            if (!shredInProgress.compareAndSet(false, true)) return@launch
            try {
                staged.forEach { f ->
                    if (f.isDirectory) shredDirectoryContents(f, removeDirItself = true)
                    else shredFile(f)
                }
                shredDirectoryContents(appCtx.cacheDir, removeDirItself = false)
                shredDirectoryContents(appCtx.codeCacheDir, removeDirItself = false)
                appCtx.externalCacheDir?.let { shredDirectoryContents(it, removeDirItself = false) }
            } finally {
                shredInProgress.set(false)
            }
        }
    }

    private fun stageAllForFullWipeSynchronously(appCtx: Context): List<File> {
        val staged = mutableListOf<File>()
        val dbFile = appCtx.getDatabasePath(DB_NAME)
        dbFile.parentFile?.listFiles()?.forEach { f ->
            if (f.name.startsWith("anongram")) {
                stageFileForBackgroundShred(f)?.let(staged::add)
            }
        }
        stageDirForBackgroundShred(File(appCtx.filesDir, "media_enc"))?.let(staged::add)
        stageDirForBackgroundShred(File(appCtx.filesDir, "dev_ai_media"))?.let(staged::add)

        PendingOutboxStore.clearAll(appCtx)
        PendingRegistrationSyncManager.clearPending(appCtx, null)
        appCtx.getSharedPreferences(NON_MASTER_BURN_PREFS, Context.MODE_PRIVATE).edit().clear().commit()

        val dataDir = appCtx.filesDir?.parentFile
        val prefsDir = dataDir?.let { File(it, "shared_prefs") }
        LEGACY_UNSCOPED_PREF_NAMES.forEach { prefName ->
            runCatching { appCtx.getSharedPreferences(prefName, Context.MODE_PRIVATE).edit().clear().commit() }
            if (prefsDir != null) {
                stageFileForBackgroundShred(File(prefsDir, "$prefName.xml"))?.let(staged::add)
                stageFileForBackgroundShred(File(prefsDir, "$prefName.xml.bak"))?.let(staged::add)
            }
        }
        prefsDir?.listFiles()?.forEach { f ->
            val n = f.name
            if (SCOPED_PREF_PREFIXES.any { n.startsWith(it) } ||
                n.startsWith("anongram_vault_slots") ||
                n.startsWith("anongram_pending_")
            ) {
                runCatching {
                    appCtx.getSharedPreferences(n.removeSuffix(".xml").removeSuffix(".bak"), Context.MODE_PRIVATE)
                        .edit().clear().commit()
                }
                stageFileForBackgroundShred(f)?.let(staged::add)
            }
        }
        runCatching {
            val themeRepo = SharedPrefsThemeRepository(appCtx)
            themeRepo.saveThemeId("system_violet")
            themeRepo.saveCustomThemes(emptyList())
        }
        return staged
    }

    /**
     * Полное затирание при отсутствии оставшихся аккаунтов.
     */
    fun shredDiskArtifacts(context: Context) {
        if (!shredInProgress.compareAndSet(false, true)) return
        try {
            val appCtx = context.applicationContext
            runCatching { AnonGramEncryptedDb.lock() }
            val staged = stageAllForFullWipeSynchronously(appCtx)
            staged.forEach { f ->
                if (f.isDirectory) shredDirectoryContents(f, removeDirItself = true)
                else shredFile(f)
            }
            shredDirectoryContents(appCtx.cacheDir, removeDirItself = false)
            shredDirectoryContents(appCtx.codeCacheDir, removeDirItself = false)
            appCtx.externalCacheDir?.let { shredDirectoryContents(it, removeDirItself = false) }
        } finally {
            shredInProgress.set(false)
        }
    }

    /**
     * Быстрое и криптографически достаточное затирание файла (заголовок + случайное переименование + удаление).
     */
    fun shredFile(file: File?) {
        if (file == null || !file.exists() || !file.isFile) return
        val len = file.length().coerceAtLeast(0L)
        if (len > 0L) {
            val shredBytes = minOf(len, MAX_FAST_SHRED_BYTES)
            val rng = SecureRandom()
            val buf = ByteArray(SHRED_BUFFER_BYTES)
            runCatching {
                RandomAccessFile(file, "rw").use { raf ->
                    raf.seek(0L)
                    var rem = shredBytes
                    while (rem > 0L) {
                        val chunk = minOf(rem, buf.size.toLong()).toInt()
                        rng.nextBytes(buf)
                        raf.write(buf, 0, chunk)
                        rem -= chunk
                    }
                    buf.fill(0)
                    raf.seek(0L)
                    rem = shredBytes
                    while (rem > 0L) {
                        val chunk = minOf(rem, buf.size.toLong()).toInt()
                        raf.write(buf, 0, chunk)
                        rem -= chunk
                    }
                    raf.channel.truncate(0L)
                }
            }
        }
        runCatching { file.delete() }
    }

    fun shredDirectoryContents(dir: File?, removeDirItself: Boolean = false) {
        if (dir == null || !dir.exists()) return
        dir.listFiles()?.forEach { child ->
            if (child.isDirectory) {
                shredDirectoryContents(child, removeDirItself = true)
            } else {
                shredFile(child)
            }
        }
        if (removeDirItself) {
            runCatching { dir.delete() }
        }
    }

    fun wipeDeviceLocally(context: Context) {
        val appCtx = context.applicationContext
        val activeChatIds = runCatching { ChatsDbDao.loadAllChatMeta().keys.toList() }.getOrDefault(emptyList())
        lockAndClearVolatileState(appCtx, destroyMasterKey = true)
        runCatching {
            runBlocking {
                NativeCryptoBridge.wipeSessionKeys("default")
                activeChatIds.forEach { chatId ->
                    NativeCryptoBridge.wipeSessionKeys(chatId)
                }
            }
        }
        shredDiskArtifacts(appCtx)
    }

    /**
     * Необратимо удаляет текущий аккаунт на сервере (с Мастер-устройства ИЛИ с не-Мастер устройства
     * после подтверждения 24-словной seed-фразой), затем удаляет ТОЛЬКО локальные БД и файлы
     * этого аккаунта и переключает на следующий аккаунт (или на экран входа, если аккаунтов больше нет).
     */
    suspend fun burnAccountForever(
        context: Context,
        overrideSeedPhrase: SeedPhrase? = null
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val vault = KeystoreVault(appCtx)
        val identity = vault.loadIdentity()
            ?: return@withContext Result.failure(IllegalStateException("Нет активной сессии для удаления аккаунта"))
        val seedPhrase = overrideSeedPhrase ?: vault.loadSeedPhrase()
            ?: return@withContext Result.failure(
                IllegalStateException("Для удаления с этого устройства требуется 24-словная seed-фраза")
            )

        if (overrideSeedPhrase != null) {
            val derived = runCatching {
                KeyGenerator.deriveIdentity("", overrideSeedPhrase, deviceRole = DeviceRole.MASTER)
            }.getOrNull()
            if (derived == null || !derived.publicId.equals(identity.publicId, ignoreCase = true)) {
                return@withContext Result.failure(
                    IllegalStateException("Введённая seed-фраза не соответствует текущему аккаунту")
                )
            }
        }

        val nonceRes = AuthRemoteApi.fetchChallenge(appCtx, identity.publicId, "burn_account")
        val nonce = nonceRes.getOrElse { err ->
            if (err is HttpApiException && err.statusCode == 404) {
                finalizeBurnLocally(appCtx, identity.publicId)
                return@withContext Result.success(Unit)
            }
            return@withContext Result.failure(err)
        }

        val payload = KeyGenerator.buildAuthSigningMessage(
            action = "burn_account",
            publicId = identity.publicId,
            nonce = nonce,
            extra = "BURN_FOREVER"
        )
        val hybridSig = KeyGenerator.signHybridWithSeedPhrase(seedPhrase, payload)

        val remoteResult = AuthRemoteApi.burnAccount(
            context = appCtx,
            publicId = identity.publicId,
            nonce = nonce,
            ed25519Hex = hybridSig.ed25519Hex,
            mldsaBase64 = hybridSig.mldsaBase64
        )

        val err = remoteResult.exceptionOrNull()
        val alreadyGone = err is HttpApiException && err.statusCode == 404
        if (remoteResult.isSuccess || alreadyGone) {
            finalizeBurnLocally(appCtx, identity.publicId)
            Result.success(Unit)
        } else {
            Result.failure(err ?: IllegalStateException("Не удалось удалить аккаунт на сервере"))
        }
    }

    private fun finalizeBurnLocally(appCtx: Context, publicId: String) {
        val currentScope = AnonGramEncryptedDb.normalizeScope(publicId)
        com.anongram.app.features.transfer.MultiDeviceChatSyncManager.stop()
        AnonGramEncryptedDb.lock()
        PendingRegistrationSyncManager.clearPending(appCtx, publicId)
        PendingOutboxStore.clearForAccount(appCtx, currentScope)
        clear24hBurnCooldown(appCtx, publicId)

        var switched = false
        var candidateId = MultiAccountStore.removeAccountAndGetNext(appCtx, currentScope, publicId)
        while (candidateId != null) {
            if (MultiAccountStore.switchAccount(appCtx, candidateId, saveCurrentSnapshot = false)) {
                switched = true
                break
            }
            candidateId = MultiAccountStore.removeAccountAndGetNext(appCtx, candidateId)
        }
        if (switched) {
            shredSingleAccountArtifacts(appCtx, currentScope, publicId)
        } else {
            MultiAccountStore.clearAll(appCtx)
            lockAndClearVolatileState(appCtx, destroyMasterKey = true)
            launchBackgroundShred(appCtx)
            MultiAccountStore.notifySessionChanged()
        }
    }
}
