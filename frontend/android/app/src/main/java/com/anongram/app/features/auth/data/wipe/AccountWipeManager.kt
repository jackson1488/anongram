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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.KeyStore

/**
 * Менеджер локальной и необратимой серверной очистки учётной записи AnonGram.
 *
 * - [wipeDeviceLocally]: мгновенный локальный выход / паник-вайп без обращения к `/api/v1/account/burn`;
 * - [burnAccountForever]: подписанный запрос уничтожения аккаунта на сервере + полный локальный вайп.
 */
object AccountWipeManager {

    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val DB_KEY_ALIAS = "anongram_db_master_key"
    private const val DB_NAME = "anongram.db"

    fun wipeDeviceLocally(context: Context) {
        val appCtx = context.applicationContext

        // 1. Зачистка сессионных ключей в нативном ядре (по активным чатам и default)
        val activeChatIds = runCatching { ChatsDbDao.loadAllChatMeta().keys.toList() }.getOrDefault(emptyList())
        runCatching {
            runBlocking {
                NativeCryptoBridge.wipeSessionKeys("default")
                activeChatIds.forEach { chatId ->
                    NativeCryptoBridge.wipeSessionKeys(chatId)
                }
            }
        }

        // 2. Блокировка и физическое удаление зашифрованной SQLCipher БД anongram.db*
        runCatching { AnonGramEncryptedDb.lock() }
        val dbFile = appCtx.getDatabasePath(DB_NAME)
        runCatching { dbFile.delete() }
        listOf("-wal", "-shm", "-journal").forEach { suffix ->
            runCatching { File(dbFile.parentFile, DB_NAME + suffix).delete() }
        }

        // 3. Очистка KeystoreVault и удаление аппаратных ключей AndroidKeyStore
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

        // 4. Сброс код-пароля, профиля, настроек безопасности и темы
        runCatching { PasscodeStore.clearPasscode(appCtx) }
        runCatching { appCtx.deleteSharedPreferences("anongram_profile_meta") }
        runCatching { appCtx.deleteSharedPreferences("anongram_security_settings") }
        runCatching {
            val themeRepo = SharedPrefsThemeRepository(appCtx)
            themeRepo.saveThemeId("system_violet")
            themeRepo.saveCustomThemes(emptyList())
        }

        // 5. Удаление зашифрованного медиахранилища и всех кэшей
        runCatching { File(appCtx.filesDir, "media_enc").deleteRecursively() }
        runCatching { wipeDirContents(appCtx.cacheDir) }
        runCatching { wipeDirContents(appCtx.codeCacheDir) }
        runCatching { appCtx.externalCacheDir?.let { wipeDirContents(it) } }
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
                    wipeDeviceLocally(appCtx)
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
            wipeDeviceLocally(appCtx)
            Result.success(Unit)
        } else {
            Result.failure(err ?: IllegalStateException("Не удалось удалить аккаунт на сервере"))
        }
    }

    private fun wipeDirContents(dir: File?) {
        if (dir == null || !dir.exists()) return
        dir.listFiles()?.forEach { child ->
            child.deleteRecursively()
        }
    }
}
