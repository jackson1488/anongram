package com.anongram.app.features.auth.data.wipe

import android.content.Context
import com.anongram.app.core.crypto.NativeCryptoBridge
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.core.db.KeystoreDbKeyProvider
import com.anongram.app.core.db.schema.chats.ChatsDbDao
import com.anongram.app.core.theme.SharedPrefsThemeRepository
import com.anongram.app.features.auth.data.crypto.KeyGenerator
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import com.anongram.app.features.auth.data.remote.AuthRemoteApi
import com.anongram.app.features.auth.data.remote.HttpApiException
import com.anongram.app.features.settings.security.data.PasscodeStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.security.KeyStore
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Менеджер локальной и необратимой серверной очистки учётной записи AnonGram.
 *
 * - [lockAndClearVolatileState]: мгновенная блокировка (<10 мс) — отключает сокеты,
 *   очищает KeystoreVault / PIN / DB-ключ / ОЗУ-состояние и блокирует SQLCipher БД.
 * - [shredDiskArtifacts]: криптографическое/форензик затирание файлов на диске
 *   (проход случайными байтами -> `fsync` -> проход нулями -> `fsync` -> `truncate(0)`
 *   -> переименование в случайное имя -> `delete`).
 * - [wipeDeviceLocally]: синхронный быстрый выход + полное затирание без сервера.
 * - [burnAccountForever]: подписанный запрос уничтожения аккаунта на сервере + полный вайп.
 */
object AccountWipeManager {

    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val DB_KEY_ALIAS = "anongram_db_master_key"
    private const val DB_NAME = "anongram.db"
    private const val SHRED_BUFFER_BYTES = 8192

    private val SENSITIVE_PREF_NAMES = listOf(
        "anongram_keystore_vault",
        "anongram_profile_meta",
        "anongram_security_settings",
        "anongram_contacts_store",
        "anongram_device_geo",
        "anongram_passcode_prefs",
        "anongram_pending_reg",
        "anongram_dev_mode",
        "anongram_multi_accounts"
    )

    private val shredInProgress = AtomicBoolean(false)
    private val shredScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    var onVolatileLockHook: (() -> Unit)? = null

    /**
     * Мгновенный отзыв локальной сессии: закрывает живые транспорты, сбрасывает ключи в RAM,
     * удаляет аппаратные алиасы KeystoreVault/SQLCipher и блокирует БД за миллисекунды.
     */
    fun lockAndClearVolatileState(context: Context) {
        val appCtx = context.applicationContext
        val activeChatIds = runCatching { ChatsDbDao.loadAllChatMeta().keys.toList() }.getOrDefault(emptyList())

        runCatching { onVolatileLockHook?.invoke() }

        // Немедленная блокировка БД: unlockedFlow -> false очистит ОЗУ-репозитории чатов и черновиков.
        runCatching { AnonGramEncryptedDb.lock() }

        runCatching {
            val vault = KeystoreVault(appCtx)
            vault.clear()
            vault.destroyMasterKeystoreEntry()
        }
        runCatching { KeystoreDbKeyProvider.clearKey(appCtx) }
        runCatching {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (ks.containsAlias(KeystoreVault.KEY_ALIAS)) {
                ks.deleteEntry(KeystoreVault.KEY_ALIAS)
            }
            if (ks.containsAlias(DB_KEY_ALIAS)) {
                ks.deleteEntry(DB_KEY_ALIAS)
            }
        }
        runCatching { PasscodeStore.clearPasscode(appCtx) }

        // Зачистка нативных ключей двойного рэтчета в фоне/синхронно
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
     * Удаляет и затирает дисковые артефакты ТОЛЬКО одного аккаунта [rawScope],
     * не затрагивая остальные добавленные аккаунты и аппаратный ключ `AndroidKeyStore`.
     */
    fun shredSingleAccountArtifacts(context: Context, rawScope: String) {
        val appCtx = context.applicationContext
        val scope = AnonGramEncryptedDb.normalizeScope(rawScope)
        if (scope == "default") {
            shredDiskArtifacts(appCtx)
            return
        }
        shredScope.launch {
            val dbName = AnonGramEncryptedDb.dbNameForScope(scope)
            val dbFile = appCtx.getDatabasePath(dbName)
            shredFile(dbFile)
            listOf("-wal", "-shm", "-journal").forEach { suffix ->
                shredFile(File(dbFile.parentFile, dbName + suffix))
            }
            shredDirectoryContents(File(File(appCtx.filesDir, "media_enc"), "acct_$scope"), removeDirItself = true)
            val dataDir = appCtx.filesDir?.parentFile
            val prefsDir = dataDir?.let { File(it, "shared_prefs") }
            listOf("anongram_pin_$scope", "anongram_db_keys_$scope").forEach { prefName ->
                runCatching { appCtx.getSharedPreferences(prefName, Context.MODE_PRIVATE).edit().clear().commit() }
                if (prefsDir != null) {
                    shredFile(File(prefsDir, "$prefName.xml"))
                    shredFile(File(prefsDir, "$prefName.xml.bak"))
                }
            }
        }
    }

    /**
     * Запускает фоновое затирание дисковых артефактов после быстрого выхода ([lockAndClearVolatileState]).
     */
    fun launchBackgroundShred(context: Context) {
        val appCtx = context.applicationContext
        shredScope.launch {
            shredDiskArtifacts(appCtx)
        }
    }

    /**
     * Форензик-уничтожение всех дисковых файлов БД, медиахранилища, конфиденциальных SharedPreferences и кэша.
     */
    fun shredDiskArtifacts(context: Context) {
        if (!shredInProgress.compareAndSet(false, true)) return
        try {
            val appCtx = context.applicationContext
            runCatching { AnonGramEncryptedDb.lock() }

            // 1. База SQLCipher и журналы WAL/SHM (включая мульти-аккаунтные базы)
            val dbFile = appCtx.getDatabasePath(DB_NAME)
            shredFile(dbFile)
            listOf("-wal", "-shm", "-journal").forEach { suffix ->
                shredFile(File(dbFile.parentFile, DB_NAME + suffix))
            }
            dbFile.parentFile?.listFiles()?.forEach { f ->
                if (f.name.startsWith("anongram")) shredFile(f)
            }

            // 2. Шифрованное медиахранилище и Dev AI медиафайлы
            shredDirectoryContents(File(appCtx.filesDir, "media_enc"), removeDirItself = true)
            shredDirectoryContents(File(appCtx.filesDir, "dev_ai_media"), removeDirItself = true)

            // 3. SharedPreferences с ключами, профилем, контактами и настройками безопасности
            val dataDir = appCtx.filesDir?.parentFile
            val prefsDir = dataDir?.let { File(it, "shared_prefs") }
            SENSITIVE_PREF_NAMES.forEach { prefName ->
                runCatching {
                    appCtx.getSharedPreferences(prefName, Context.MODE_PRIVATE).edit().clear().commit()
                }
                if (prefsDir != null) {
                    shredFile(File(prefsDir, "$prefName.xml"))
                    shredFile(File(prefsDir, "$prefName.xml.bak"))
                }
            }
            prefsDir?.listFiles()?.forEach { f ->
                if (f.name.startsWith("anongram_pin_") ||
                    f.name.startsWith("anongram_db_keys_") ||
                    f.name.startsWith("anongram_vault_slots")
                ) {
                    shredFile(f)
                }
            }
            runCatching {
                val themeRepo = SharedPrefsThemeRepository(appCtx)
                themeRepo.saveThemeId("system_violet")
                themeRepo.saveCustomThemes(emptyList())
            }

            // 4. Кэш-директории
            shredDirectoryContents(appCtx.cacheDir, removeDirItself = false)
            shredDirectoryContents(appCtx.codeCacheDir, removeDirItself = false)
            appCtx.externalCacheDir?.let { shredDirectoryContents(it, removeDirItself = false) }
        } finally {
            shredInProgress.set(false)
        }
    }

    /**
     * Надёжно перезаписывает содержимое файла (2 прохода: случайные байты -> `fsync` -> нули -> `fsync`),
     * усекает размер до 0, переименовывает в случайный временный идентификатор и удаляет индексную запись.
     */
    fun shredFile(file: File?) {
        if (file == null || !file.exists() || !file.isFile) return
        val len = file.length().coerceAtLeast(0L)
        if (len > 0L) {
            val rng = SecureRandom()
            val buf = ByteArray(SHRED_BUFFER_BYTES)
            runCatching {
                RandomAccessFile(file, "rw").use { raf ->
                    val channel = raf.channel
                    // Проход 1: криптографически случайные байты
                    raf.seek(0L)
                    var rem = len
                    while (rem > 0L) {
                        val chunk = minOf(rem, buf.size.toLong()).toInt()
                        rng.nextBytes(buf)
                        raf.write(buf, 0, chunk)
                        rem -= chunk
                    }
                    channel.force(true)

                    // Проход 2: нулевое затирание + усечение
                    buf.fill(0)
                    raf.seek(0L)
                    rem = len
                    while (rem > 0L) {
                        val chunk = minOf(rem, buf.size.toLong()).toInt()
                        raf.write(buf, 0, chunk)
                        rem -= chunk
                    }
                    channel.force(true)
                    channel.truncate(0L)
                    channel.force(true)
                }
            }
        }
        val parent = file.parentFile
        val renamed = if (parent != null) {
            val randomName = ".${UUID.randomUUID().toString().replace("-", "").take(12)}.tmp"
            File(parent, randomName).takeIf { runCatching { file.renameTo(it) }.getOrDefault(false) }
        } else null
        runCatching { (renamed ?: file).delete() }
    }

    /**
     * Рекурсивно затирает файлы внутри [dir]. При [removeDirItself] также удаляет саму папку.
     */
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
            val parent = dir.parentFile
            val renamed = if (parent != null) {
                val randomName = ".${UUID.randomUUID().toString().replace("-", "").take(12)}"
                File(parent, randomName).takeIf { runCatching { dir.renameTo(it) }.getOrDefault(false) }
            } else null
            runCatching { (renamed ?: dir).delete() }
        }
    }

    fun wipeDeviceLocally(context: Context) {
        val appCtx = context.applicationContext
        val activeChatIds = runCatching { ChatsDbDao.loadAllChatMeta().keys.toList() }.getOrDefault(emptyList())
        lockAndClearVolatileState(appCtx)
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

    suspend fun burnAccountForever(context: Context): Result<Unit> = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val vault = KeystoreVault(appCtx)
        val identity = vault.loadIdentity()
            ?: return@withContext Result.failure(IllegalStateException("Нет активной сессии для удаления аккаунта"))
        val seedPhrase = vault.loadSeedPhrase()
            ?: return@withContext Result.failure(
                IllegalStateException("Удаление аккаунта навсегда доступно только на Master-устройстве с 24 словами")
            )

        val nonce = AuthRemoteApi.fetchChallenge(appCtx, identity.publicId, "burn_account")
            .getOrElse { err ->
                if (err is HttpApiException && err.statusCode == 404) {
                    lockAndClearVolatileState(appCtx)
                    launchBackgroundShred(appCtx)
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
            lockAndClearVolatileState(appCtx)
            launchBackgroundShred(appCtx)
            Result.success(Unit)
        } else {
            Result.failure(err ?: IllegalStateException("Не удалось удалить аккаунт на сервере"))
        }
    }
}
