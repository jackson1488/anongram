package com.anongram.app.core.db

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import com.anongram.app.core.db.schema.auth.AuthContactsSchema
import com.anongram.app.core.db.schema.chats.ChatsTableSchema
import com.anongram.app.core.db.schema.chats.MessagesTableSchema
import com.anongram.app.core.db.schema.core.CoreKvSchema
import com.anongram.app.core.db.schema.media.MediaIndexSchema
import com.anongram.app.core.db.schema.profile.ProfileSchema
import com.anongram.app.features.settings.security.data.PasscodeStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

/**
 * Локальная зашифрованная база данных AnonGram (`anongram.db`) на базе SQLCipher (AES-256).
 *
 * - Из коробки шифруется 256-битным ключом из Android Keystore ([KeystoreDbKeyProvider]).
 * - При установке код-пароля база перешифровывается на ключ от код-пароля через `PRAGMA rekey`.
 * - Таблицы и миграции подключаются модульно через [DbSchemaModule] из `core/db/schema/`.
 */
object AnonGramEncryptedDb {

    private const val DB_NAME = "anongram.db"
    private const val DB_VERSION = 3

    @Volatile
    var activeAccountScope: String = "default"
        private set

    fun normalizeScope(rawId: String?): String =
        rawId?.trim()?.lowercase()?.replace(Regex("[^a-z0-9_-]"), "")?.take(16)?.ifBlank { null } ?: "default"

    fun dbNameForScope(scope: String = activeAccountScope): String {
        val clean = normalizeScope(scope)
        return if (clean == "default") DB_NAME else "anongram_${clean}.db"
    }

    data class DbScopeEvent(
        val epoch: Long,
        val scope: String,
        val unlocked: Boolean
    )

    private val scopeEpoch = AtomicLong(0L)
    private val scopeResetListeners = CopyOnWriteArrayList<(String, Boolean) -> Unit>()

    fun addScopeResetListener(listener: (newScope: String, lockedOrResetting: Boolean) -> Unit) {
        scopeResetListeners.addIfAbsent(listener)
    }

    private fun dispatchScopeReset(newScope: String, lockedOrResetting: Boolean) {
        scopeEpoch.incrementAndGet()
        _scopeStateFlow.value = DbScopeEvent(scopeEpoch.get(), newScope, !lockedOrResetting && activeHelper != null)
        scopeResetListeners.forEach { listener ->
            runCatching { listener(newScope, lockedOrResetting) }
        }
    }

    fun scopedPrefsName(baseName: String, scope: String = activeAccountScope): String {
        val clean = normalizeScope(scope)
        return if (clean == "default") baseName else "${baseName}_$clean"
    }

    @Synchronized
    fun setActiveAccountScope(context: Context, rawAccountId: String?, lockCurrent: Boolean = true) {
        val appCtx = context.applicationContext
        appContext = appCtx
        val target = normalizeScope(rawAccountId)
        if (target == activeAccountScope) return
        if (lockCurrent) {
            lock()
        }
        migrateLegacyDbToScopeIfNeeded(appCtx, target)
        activeAccountScope = target
        dispatchScopeReset(target, true)
    }

    private fun migrateLegacyDbToScopeIfNeeded(context: Context, targetScope: String) {
        if (targetScope == "default") return
        val acctPrefs = context.getSharedPreferences("anongram_multi_accounts", Context.MODE_PRIVATE)
        val owner = acctPrefs.getString("legacy_db_owner", null)
        if (!owner.isNullOrBlank()) return
        val legacyFile = context.getDatabasePath(DB_NAME)
        val targetName = dbNameForScope(targetScope)
        val targetFile = context.getDatabasePath(targetName)
        if (legacyFile.exists() && !targetFile.exists()) {
            targetFile.parentFile?.mkdirs()
            runCatching { legacyFile.renameTo(targetFile) }
            listOf("-wal", "-shm", "-journal").forEach { suffix ->
                val lAux = File(legacyFile.parentFile, DB_NAME + suffix)
                val tAux = File(targetFile.parentFile, targetName + suffix)
                if (lAux.exists() && !tAux.exists()) {
                    runCatching { lAux.renameTo(tAux) }
                }
            }
            KeystoreDbKeyProvider.copyLegacyKeyToScopeIfMissing(context, targetScope)
        }
        acctPrefs.edit().putString("legacy_db_owner", targetScope).apply()
    }

    @Volatile
    private var libraryLoaded = false

    @Volatile
    private var activeHelper: SupportSQLiteOpenHelper? = null

    @Volatile
    private var activeKeyBytes: ByteArray? = null

    @Volatile
    private var appContext: Context? = null

    fun getAppContextOrNull(): Context? = appContext

    private val _unlockedFlow = MutableStateFlow(false)
    val unlockedFlow: StateFlow<Boolean> = _unlockedFlow.asStateFlow()

    private val _scopeStateFlow = MutableStateFlow(DbScopeEvent(0L, "default", false))
    val scopeStateFlow: StateFlow<DbScopeEvent> = _scopeStateFlow.asStateFlow()

    private val schemaModules = mutableListOf<DbSchemaModule>(
        CoreKvSchema,
        ChatsTableSchema,
        MessagesTableSchema,
        MediaIndexSchema,
        ProfileSchema,
        AuthContactsSchema,
        com.anongram.app.core.db.schema.ai.AiSchema,
        com.anongram.app.core.db.schema.privacy.PrivacySchema,
        com.anongram.app.core.db.schema.verification.VerificationSchema,
        com.anongram.app.core.db.schema.p2p.P2pSchema
    )

    @Synchronized
    fun registerModule(module: DbSchemaModule) {
        if (schemaModules.none { it.moduleId == module.moduleId }) {
            schemaModules.add(module)
            // Если база уже открыта на момент ленивой регистрации, гарантируем создание таблиц модуля.
            activeHelper?.writableDatabase?.let { db ->
                module.onCreate(db)
            }
        }
    }

    private fun ensureNativeLoaded() {
        if (!libraryLoaded) {
            synchronized(this) {
                if (!libraryLoaded) {
                    System.loadLibrary("sqlcipher")
                    libraryLoaded = true
                }
            }
        }
    }

    @Synchronized
    fun ensureOpenWithoutPasscode(context: Context): SupportSQLiteDatabase? {
        activeHelper?.let { return it.writableDatabase }
        if (PasscodeStore.isPasscodeEnabled(context, activeAccountScope)) return null
        val key = KeystoreDbKeyProvider.getOrCreateKeyBytes(context, activeAccountScope)
        return try {
            openWithKey(context, key)
        } finally {
            key.fill(0)
        }
    }

    @Synchronized
    fun getDbOrNull(): SupportSQLiteDatabase? =
        runCatching { activeHelper?.writableDatabase }.getOrNull()

    private fun deleteDbFiles(context: Context) {
        val appCtx = context.applicationContext
        val currentDbName = dbNameForScope(activeAccountScope)
        val dbFile = appCtx.getDatabasePath(currentDbName)
        runCatching { dbFile.delete() }
        listOf("-wal", "-shm", "-journal").forEach { suffix ->
            runCatching { File(dbFile.parentFile, currentDbName + suffix).delete() }
        }
    }

    @Synchronized
    fun openWithKey(context: Context, keyBytes: ByteArray): SupportSQLiteDatabase {
        appContext = context.applicationContext
        ensureNativeLoaded()
        activeHelper?.let { existing ->
            val existingDb = runCatching { existing.writableDatabase }.getOrNull()
            if (existingDb != null) return existingDb
            runCatching { existing.close() }
            activeHelper = null
        }

        val keyCopy = keyBytes.copyOf()
        activeKeyBytes = keyCopy

        val currentDbName = dbNameForScope(activeAccountScope)
        val modulesSnapshot = schemaModules.toList()
        fun buildHelper(key: ByteArray): SupportSQLiteOpenHelper {
            val factory = SupportOpenHelperFactory(key)
            val config = SupportSQLiteOpenHelper.Configuration.builder(context.applicationContext)
                .name(currentDbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(DB_VERSION) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        modulesSnapshot.forEach { it.onCreate(db) }
                    }

                    override fun onUpgrade(
                        db: SupportSQLiteDatabase,
                        oldVersion: Int,
                        newVersion: Int
                    ) {
                        modulesSnapshot.forEach {
                            it.onCreate(db)
                            it.onUpgrade(db, oldVersion, newVersion)
                        }
                    }
                })
                .build()
            return factory.create(config)
        }

        var helper = buildHelper(keyCopy)
        val writable = try {
            helper.writableDatabase
        } catch (t: Throwable) {
            runCatching { helper.close() }
            // Если старый файл anongram_secure.db/anongram.db зашифрован несовместимым ключом (code 26),
            // пересоздаём чистую зашифрованную anongram.db актуальным ключом без падения приложения.
            deleteDbFiles(context)
            helper = buildHelper(keyBytes.copyOf())
            helper.writableDatabase
        }
        activeHelper = helper
        // Гарантируем, что таблицы модулей, добавленных после первого создания, также существуют.
        modulesSnapshot.forEach { it.onCreate(writable) }
        _unlockedFlow.value = true
        _scopeStateFlow.value = DbScopeEvent(scopeEpoch.incrementAndGet(), activeAccountScope, true)
        return writable
    }

    @Synchronized
    fun rekey(context: Context, newKeyBytes: ByteArray) {
        ensureNativeLoaded()
        val hex = newKeyBytes.joinToString("") { "%02x".format(it) }
        val db = activeHelper?.writableDatabase ?: openWithKey(context, newKeyBytes)
        db.execSQL("PRAGMA rekey = \"x'$hex'\"")
        activeKeyBytes?.fill(0)
        activeKeyBytes = newKeyBytes.copyOf()
        _unlockedFlow.value = true
        _scopeStateFlow.value = DbScopeEvent(scopeEpoch.incrementAndGet(), activeAccountScope, true)
    }

    @Synchronized
    fun isUnlocked(): Boolean = activeHelper != null

    @Synchronized
    fun lock() {
        _unlockedFlow.value = false
        runCatching { activeHelper?.close() }
        activeHelper = null
        activeKeyBytes?.fill(0)
        activeKeyBytes = null
        dispatchScopeReset(activeAccountScope, true)
    }
}
