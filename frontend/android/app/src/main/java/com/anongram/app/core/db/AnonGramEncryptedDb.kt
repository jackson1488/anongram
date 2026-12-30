package com.anongram.app.core.db

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import com.anongram.app.core.db.schema.auth.AuthContactsSchema
import com.anongram.app.core.db.schema.chats.ChatsTableSchema
import com.anongram.app.core.db.schema.chats.GroupsSchema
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
    private const val DB_VERSION = 4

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

    private val dbOpenLock = Any()

    fun setActiveAccountScope(context: Context, rawAccountId: String?, lockCurrent: Boolean = true) {
        val appCtx = context.applicationContext
        appContext = appCtx
        val target = normalizeScope(rawAccountId)
        if (target == activeAccountScope) return
        synchronized(dbOpenLock) {
            if (target == activeAccountScope) return
            if (lockCurrent) {
                lock()
            } else {
                AnonGramGroupsDb.lock()
            }
            activeAccountScope = target
            dispatchScopeReset(target, true)
        }
    }

    @Volatile
    private var libraryLoaded = false

    @Volatile
    private var activeHelper: SupportSQLiteOpenHelper? = null

    @Volatile
    private var activeDb: SupportSQLiteDatabase? = null

    @Volatile
    private var activeHelperScope: String? = null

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
        GroupsSchema,
        MessagesTableSchema,
        MediaIndexSchema,
        ProfileSchema,
        AuthContactsSchema,
        com.anongram.app.core.db.schema.ai.AiSchema,
        com.anongram.app.core.db.schema.privacy.PrivacySchema,
        com.anongram.app.core.db.schema.verification.VerificationSchema,
        com.anongram.app.core.db.schema.p2p.P2pSchema
    )

    fun registerModule(module: DbSchemaModule) {
        var added = false
        synchronized(schemaModules) {
            if (schemaModules.none { it.moduleId == module.moduleId }) {
                schemaModules.add(module)
                added = true
            }
        }
        if (added) {
            // Если база уже открыта на момент ленивой регистрации, гарантируем создание таблиц модуля.
            getDbOrNull()?.let { db ->
                runCatching { module.onCreate(db) }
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

    fun resetDbForFreshLogin(context: Context, rawAccountId: String?) {
        synchronized(dbOpenLock) {
            val appCtx = context.applicationContext
            appContext = appCtx
            val target = normalizeScope(rawAccountId)
            lock()
            AnonGramGroupsDb.resetDbForFreshLogin(appCtx, target)
            activeAccountScope = target
            val currentDbName = dbNameForScope(target)
            val dbFile = appCtx.getDatabasePath(currentDbName)
            runCatching { dbFile.delete() }
            listOf("-wal", "-shm", "-journal").forEach { suffix ->
                runCatching { File(dbFile.parentFile, currentDbName + suffix).delete() }
            }
            runCatching { PasscodeStore.clearPasscode(appCtx, target) }
            dispatchScopeReset(target, true)
        }
    }

    fun ensureOpenWithoutPasscode(context: Context): SupportSQLiteDatabase? {
        if (activeHelperScope == activeAccountScope) {
            activeDb?.takeIf { runCatching { it.isOpen }.getOrDefault(false) }?.let { return it }
        }
        synchronized(dbOpenLock) {
            if (activeHelperScope == activeAccountScope) {
                activeHelper?.let { existing ->
                    val db = runCatching { existing.writableDatabase }.getOrNull()
                    if (db != null) return db
                }
            }
            if (PasscodeStore.isPasscodeEnabled(context, activeAccountScope)) return null
            val key = KeystoreDbKeyProvider.getOrCreateKeyBytes(context, activeAccountScope)
            return try {
                openWithKey(context, key)
            } finally {
                key.fill(0)
            }
        }
    }

    /** Run a local encrypted-storage operation against one unlocked account.
     * Account switching/locking cannot interleave with the vault and metadata writes. */
    internal fun <T> withUnlockedScope(operation: (DbScopeEvent, SupportSQLiteDatabase) -> T): T? =
        synchronized(dbOpenLock) {
            val scope = scopeStateFlow.value
            val db = getDbOrNull()
            if (!scope.unlocked || db == null || scope.scope != activeAccountScope) null
            else operation(scope, db)
        }

    fun getDbOrNull(): SupportSQLiteDatabase? =
        activeDb?.takeIf { runCatching { it.isOpen }.getOrDefault(false) }

    private fun enableSecureDelete(db: SupportSQLiteDatabase) {
        runCatching {
            db.query("PRAGMA secure_delete = ON;").use { it.moveToFirst() }
        }.onFailure {
            runCatching { db.execSQL("PRAGMA secure_delete = ON;") }
        }
    }

    fun runCheckpointTruncate() {
        val db = getDbOrNull() ?: return
        runCatching {
            db.query("PRAGMA wal_checkpoint(TRUNCATE);").use { it.moveToFirst() }
        }.onFailure {
            runCatching { db.execSQL("PRAGMA wal_checkpoint(TRUNCATE);") }
        }
    }

    fun runSecureVacuum() {
        val db = getDbOrNull() ?: return
        SecureWipeEngine.secureVacuum(db)
    }

    fun openWithKey(context: Context, keyBytes: ByteArray): SupportSQLiteDatabase {
        return synchronized(dbOpenLock) {
            appContext = context.applicationContext
            ensureNativeLoaded()
            activeHelper?.let { existing ->
                if (activeHelperScope == activeAccountScope) {
                    val existingDb = runCatching { existing.writableDatabase }.getOrNull()
                    if (existingDb != null) return@synchronized existingDb
                }
                activeDb = null
                runCatching { existing.close() }
                activeHelper = null
                activeHelperScope = null
            }

            val keyCopy = keyBytes.copyOf()
            activeKeyBytes?.fill(0)
            activeKeyBytes = keyCopy

            val currentDbName = dbNameForScope(activeAccountScope)
            val modulesSnapshot = synchronized(schemaModules) { schemaModules.toList() }
            fun buildHelper(key: ByteArray): SupportSQLiteOpenHelper {
                val factory = SupportOpenHelperFactory(key.copyOf())
                val config = SupportSQLiteOpenHelper.Configuration.builder(context.applicationContext)
                    .name(currentDbName)
                    .callback(object : SupportSQLiteOpenHelper.Callback(DB_VERSION) {
                        override fun onConfigure(db: SupportSQLiteDatabase) {
                            super.onConfigure(db)
                            enableSecureDelete(db)
                        }

                        override fun onOpen(db: SupportSQLiteDatabase) {
                            super.onOpen(db)
                            enableSecureDelete(db)
                        }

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

            val helper = buildHelper(keyCopy)
            val writable = try {
                helper.writableDatabase
            } catch (t: Throwable) {
                runCatching { helper.close() }
                keyCopy.fill(0)
                activeKeyBytes = null
                throw t
            }
            activeHelper = helper
            activeDb = writable
            activeHelperScope = activeAccountScope
            // Гарантируем, что таблицы модулей, добавленных после первого создания, также существуют.
            modulesSnapshot.forEach { it.onCreate(writable) }
            runCatching {
                AnonGramGroupsDb.openWithKey(context, keyCopy, activeAccountScope)
            }
            _unlockedFlow.value = true
            _scopeStateFlow.value = DbScopeEvent(scopeEpoch.incrementAndGet(), activeAccountScope, true)
            writable
        }
    }

    internal fun unlockAccount(context: Context, scope: String, key: ByteArray) = synchronized(dbOpenLock) {
        check(activeAccountScope == scope)
        openWithKey(context, key)
        check(activeKeyBytes?.contentEquals(key) == true)
        KeystoreDbKeyProvider.saveBioDbKey(context, key, scope)
    }

    fun rekey(context: Context, newKeyBytes: ByteArray): Boolean {
        return synchronized(dbOpenLock) {
            ensureNativeLoaded()
            val db = activeHelper?.writableDatabase ?: return@synchronized false
            runCatching {
                db.query("PRAGMA wal_checkpoint(TRUNCATE);").use { it.moveToFirst() }
            }
            val cipherDb = db as? net.zetetic.database.sqlcipher.SQLiteDatabase ?: return@synchronized false
            val ok = runCatching {
                cipherDb.changePassword(newKeyBytes)
                true
            }.getOrDefault(false)
            if (!ok) return@synchronized false
            runCatching { AnonGramGroupsDb.rekey(context, newKeyBytes) }
            activeDb = null
            runCatching { activeHelper?.close() }
            activeHelper = null
            activeHelperScope = null
            runCatching {
                openWithKey(context, newKeyBytes)
                true
            }.getOrDefault(false)
        }
    }

    internal fun initializeNotificationScope(context: Context, account: String) {
        synchronized(dbOpenLock) {
            if (activeAccountScope == "default") setActiveAccountScope(context, account)
        }
    }

    internal fun <T> withNotificationSession(expected: DbScopeEvent, block: () -> T): T? =
        withUnlockedScope { scope, _ -> if (scope == expected) block() else null }

    fun isUnlocked(): Boolean = activeDb != null

    fun lock() {
        synchronized(dbOpenLock) {
            _unlockedFlow.value = false
            AnonGramGroupsDb.lock()
            activeDb = null
            runCatching { activeHelper?.close() }
            activeHelper = null
            activeHelperScope = null
            activeKeyBytes?.fill(0)
            activeKeyBytes = null
            dispatchScopeReset(activeAccountScope, true)
        }
    }
}
