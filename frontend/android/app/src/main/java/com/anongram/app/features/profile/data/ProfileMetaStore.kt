package com.anongram.app.features.profile.data

import android.content.Context
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.core.db.schema.profile.LocalUserProfile
import com.anongram.app.core.db.schema.profile.UserProfileDao
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Единое шифрованное хранилище метаданных профиля пользователя (`anongram.db` -> `user_profile`),
 * с автоматической миграцией старого `anongram_profile_meta` SharedPreferences без потерь.
 */
object ProfileMetaStore {

    private const val PREFS_NAME = "anongram_profile_meta"
    private val ioScope = CoroutineScope(Dispatchers.IO)

    private val _profileFlow = MutableStateFlow<LocalUserProfile?>(null)
    val profileFlow: StateFlow<LocalUserProfile?> = _profileFlow.asStateFlow()

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var dbMigrated = false

    @Volatile
    private var loadedScope: String = ""

    init {
        AnonGramEncryptedDb.addScopeResetListener { _, _ ->
            dbMigrated = false
            loadedScope = ""
            _profileFlow.value = null
        }
        ioScope.launch {
            AnonGramEncryptedDb.scopeStateFlow.collect { ev ->
                if (ev.unlocked) {
                    appContext?.let { syncAndMigrate(it) }
                }
            }
        }
    }

    fun ensureLoaded(context: Context) {
        appContext = context.applicationContext
        val curScope = AnonGramEncryptedDb.activeAccountScope
        if (loadedScope.isNotEmpty() && loadedScope != curScope) {
            dbMigrated = false
            _profileFlow.value = null
        }
        if (_profileFlow.value == null) {
            val prefsName = AnonGramEncryptedDb.scopedPrefsName(PREFS_NAME, curScope)
            val prefs = context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
            val dn = prefs.getString("display_name", null)
            val handle = prefs.getString("handle", null)
            val bio = prefs.getString("bio", null)
            val birthday = prefs.getString("birthday", null)
            if (dn != null || handle != null || bio != null || birthday != null) {
                _profileFlow.value = LocalUserProfile(
                    userId = "self",
                    displayName = dn.orEmpty(),
                    username = handle.orEmpty(),
                    bio = bio.orEmpty(),
                    birthday = birthday.orEmpty(),
                    avatarRef = null,
                    updatedAt = System.currentTimeMillis()
                )
                loadedScope = curScope
            }
        }
        if (AnonGramEncryptedDb.isUnlocked() && (!dbMigrated || loadedScope != curScope)) {
            ioScope.launch { syncAndMigrate(context.applicationContext) }
        }
    }

    fun saveFields(
        context: Context,
        displayName: String? = null,
        username: String? = null,
        bio: String? = null,
        birthday: String? = null
    ) {
        ensureLoaded(context)
        val curScope = AnonGramEncryptedDb.activeAccountScope
        val prev = _profileFlow.value?.takeIf { loadedScope == curScope } ?: LocalUserProfile(
            userId = "self",
            displayName = "",
            username = "",
            bio = "",
            birthday = "",
            avatarRef = null,
            updatedAt = System.currentTimeMillis()
        )
        val next = prev.copy(
            displayName = displayName ?: prev.displayName,
            username = username ?: prev.username,
            bio = bio ?: prev.bio,
            birthday = birthday ?: prev.birthday,
            updatedAt = System.currentTimeMillis()
        )
        loadedScope = curScope
        _profileFlow.value = next
        if (AnonGramEncryptedDb.isUnlocked()) {
            ioScope.launch { UserProfileDao.upsert(next) }
        }
        val prefsName = AnonGramEncryptedDb.scopedPrefsName(PREFS_NAME, curScope)
        context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit().apply {
            displayName?.let { putString("display_name", it) }
            username?.let { putString("handle", it) }
            bio?.let { putString("bio", it) }
            birthday?.let { putString("birthday", it) }
        }.apply()
    }

    private fun syncAndMigrate(context: Context) {
        val curScope = AnonGramEncryptedDb.activeAccountScope
        if (dbMigrated && loadedScope == curScope) return
        val prefsName = AnonGramEncryptedDb.scopedPrefsName(PREFS_NAME, curScope)
        val prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        val fromDb = UserProfileDao.get("self")
        if (AnonGramEncryptedDb.activeAccountScope != curScope) return
        val legacyName = prefs.getString("display_name", null)
        val legacyHandle = prefs.getString("handle", null)
        val legacyBio = prefs.getString("bio", null)
        val legacyBday = prefs.getString("birthday", null)

        val hasScopedFallback = legacyName != null || legacyHandle != null || legacyBio != null || legacyBday != null
        if (fromDb == null && hasScopedFallback) {
            val migrated = LocalUserProfile(
                userId = "self",
                displayName = legacyName.orEmpty(),
                username = legacyHandle.orEmpty(),
                bio = legacyBio.orEmpty(),
                birthday = legacyBday.orEmpty(),
                avatarRef = null,
                updatedAt = System.currentTimeMillis()
            )
            UserProfileDao.upsert(migrated)
            _profileFlow.value = migrated
        } else if (fromDb != null) {
            _profileFlow.value = fromDb
            prefs.edit().apply {
                putString("display_name", fromDb.displayName)
                putString("handle", fromDb.username)
                putString("bio", fromDb.bio)
                putString("birthday", fromDb.birthday)
            }.apply()
        } else {
            _profileFlow.value = LocalUserProfile(
                userId = "self",
                displayName = "",
                username = "",
                bio = "",
                birthday = "",
                avatarRef = null,
                updatedAt = System.currentTimeMillis()
            )
        }
        loadedScope = curScope
        dbMigrated = true
    }
}
