package com.anongram.app.core.theme

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.core.db.AnonGramEncryptedDb.DbScopeEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** A complete, account-scoped palette snapshot. Readiness and colors change atomically. */
data class PerChatThemeSnapshot(
    val scope: String = "default",
    val epoch: Long = -1L,
    val ready: Boolean = false,
    val themes: Map<String, ThemeSpec> = emptyMap()
) {
    fun isReadyFor(event: DbScopeEvent): Boolean = ready && scope == event.scope && epoch == event.epoch
}

internal fun mergePerChatThemes(
    disk: Map<String, ThemeSpec>,
    current: Map<String, ThemeSpec>,
    cleared: Set<String>
): Map<String, ThemeSpec> = (disk + current).filterKeys { it !in cleared }

/** The SQLCipher database remains the authoritative storage; UI changes are optimistic. */
object PerChatThemeStore {
    private const val PREFS_NAME = "anongram_per_chat_themes"
    @Volatile private var appContext: Context? = null
    private val stateLock = Any()
    // The same serial worker handles loads, migration, writes and resets, so a
    // previous color cannot finish writing after a newer selection.
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val _state = MutableStateFlow(PerChatThemeSnapshot())
    val state = _state.asStateFlow()
    private var requestedEpoch: Long? = null
    private val clearedIds = mutableSetOf<String>()

    init {
        AnonGramEncryptedDb.addScopeResetListener { newScope, _ ->
            synchronized(stateLock) {
                requestedEpoch = null
                clearedIds.clear()
                _state.value = PerChatThemeSnapshot(
                    scope = newScope, epoch = AnonGramEncryptedDb.scopeStateFlow.value.epoch
                )
            }
        }
        ioScope.launch {
            AnonGramEncryptedDb.scopeStateFlow.collect { event ->
                if (event.unlocked) appContext?.let { ensureInitialized(it) }
            }
        }
    }

    fun ensureInitialized(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        val event = AnonGramEncryptedDb.scopeStateFlow.value
        synchronized(stateLock) {
            if (!sameEvent(event)) return
            val current = _state.value
            if (current.scope != event.scope || current.epoch != event.epoch) {
                val legacy = legacyThemes(ctx, event.scope)
                // An unlock changes the epoch but not the owning account. A
                // scope reset has already removed the old account's palette.
                val inMemory = if (current.scope == event.scope) current.themes else emptyMap()
                _state.value = PerChatThemeSnapshot(
                    scope = event.scope, epoch = event.epoch,
                    themes = mergePerChatThemes(legacy, inMemory, clearedIds)
                )
            }
            if (!event.unlocked || _state.value.isReadyFor(event) || requestedEpoch == event.epoch) return
            requestedEpoch = event.epoch
        }
        ioScope.launch { loadFromDb(ctx, event) }
    }

    fun setChatTheme(context: Context, chatId: String, spec: ThemeSpec) {
        ensureInitialized(context)
        val event = AnonGramEncryptedDb.scopeStateFlow.value
        synchronized(stateLock) {
            if (!sameEvent(event) || _state.value.scope != event.scope || _state.value.epoch != event.epoch) return
            clearedIds.remove(chatId)
            _state.value = _state.value.copy(themes = _state.value.themes + (chatId to spec))
        }
        if (event.unlocked) {
            ioScope.launch {
                val db = dbFor(event) ?: return@launch
                runCatching { writeTheme(db, chatId, spec.encode()) }
            }
        } else {
            context.applicationContext.getSharedPreferences(
                AnonGramEncryptedDb.scopedPrefsName(PREFS_NAME, event.scope), Context.MODE_PRIVATE
            ).edit().putString(chatId, spec.encode()).apply()
        }
    }

    fun clearChatTheme(context: Context, chatId: String) {
        ensureInitialized(context)
        val event = AnonGramEncryptedDb.scopeStateFlow.value
        synchronized(stateLock) {
            if (!sameEvent(event) || _state.value.scope != event.scope || _state.value.epoch != event.epoch) return
            clearedIds.add(chatId)
            _state.value = _state.value.copy(themes = _state.value.themes - chatId)
        }
        context.applicationContext.getSharedPreferences(
            AnonGramEncryptedDb.scopedPrefsName(PREFS_NAME, event.scope), Context.MODE_PRIVATE
        ).edit().remove(chatId).apply()
        if (event.unlocked) {
            ioScope.launch {
                val db = dbFor(event) ?: return@launch
                runCatching {
                    db.execSQL(
                        "UPDATE per_chat_settings SET custom_theme_json = NULL, updated_at = ? WHERE chat_id = ?",
                        arrayOf(System.currentTimeMillis(), chatId)
                    )
                }
            }
        }
    }

    private fun sameEvent(event: DbScopeEvent): Boolean =
        AnonGramEncryptedDb.scopeStateFlow.value == event && AnonGramEncryptedDb.activeAccountScope == event.scope

    private fun dbFor(event: DbScopeEvent): SupportSQLiteDatabase? =
        if (event.unlocked && sameEvent(event)) AnonGramEncryptedDb.getDbOrNull()?.takeIf { sameEvent(event) } else null

    private fun legacyThemes(context: Context, scope: String): Map<String, ThemeSpec> =
        buildMap {
            context.getSharedPreferences(
                AnonGramEncryptedDb.scopedPrefsName(PREFS_NAME, scope), Context.MODE_PRIVATE
            ).all.forEach { (chatId, raw) ->
                (raw as? String)?.let { ThemeSpec.decodeOrNull(it) }?.let { put(chatId, it) }
            }
        }

    private fun writeTheme(db: SupportSQLiteDatabase, chatId: String, encoded: String) {
        val now = System.currentTimeMillis()
        db.beginTransaction()
        try {
            // Do not replace the entire per-chat settings row (wallpaper, timers, etc.).
            db.execSQL(
                "INSERT OR IGNORE INTO per_chat_settings(chat_id,updated_at) VALUES(?,?)",
                arrayOf(chatId, now)
            )
            db.execSQL(
                "UPDATE per_chat_settings SET custom_theme_json=?,updated_at=? WHERE chat_id=?",
                arrayOf(encoded, now, chatId)
            )
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    private fun loadFromDb(context: Context, event: DbScopeEvent) {
        val db = dbFor(event)
        if (db == null) {
            synchronized(stateLock) {
                if (sameEvent(event) && _state.value.epoch == event.epoch) {
                    requestedEpoch = null
                    _state.value = _state.value.copy(ready = true)
                }
            }
            return
        }
        val disk = runCatching {
            val legacy = legacyThemes(context, event.scope)
            if (legacy.isNotEmpty()) {
                legacy.forEach { (chatId, spec) -> writeTheme(db, chatId, spec.encode()) }
                if (sameEvent(event)) context.getSharedPreferences(
                    AnonGramEncryptedDb.scopedPrefsName(PREFS_NAME, event.scope), Context.MODE_PRIVATE
                ).edit().clear().apply()
            }
            buildMap {
                db.query(
                    "SELECT chat_id, custom_theme_json FROM per_chat_settings WHERE custom_theme_json IS NOT NULL",
                    emptyArray()
                ).use { cursor ->
                    while (cursor.moveToNext()) ThemeSpec.decodeOrNull(cursor.getString(1))?.let {
                        put(cursor.getString(0), it)
                    }
                }
            }
        }.getOrElse { emptyMap() }
        synchronized(stateLock) {
            if (!sameEvent(event) || _state.value.scope != event.scope || _state.value.epoch != event.epoch) return
            // A late load must neither override a selection nor resurrect a
            // color the user just reset to the global theme.
            _state.value = _state.value.copy(
                ready = true, themes = mergePerChatThemes(disk, _state.value.themes, clearedIds)
            )
            requestedEpoch = null
        }
    }
}
