package com.anongram.app.features.chats.user_profile.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.anongram.app.core.db.AnonGramEncryptedDb
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Хранилище заблокированных пользователей (`anongram.db` -> таблица `contacts`, `is_blocked = 1`),
 * с нормализацией ID (единый 64-hex `publicId`), LWW-разрешением конфликтов,
 * автоматической миграцией из SharedPreferences / старых `dm_*`-записей и E2EE-синком между устройствами.
 */
object BlockedUsersStore {
    private const val PREFS_NAME = "anongram_blocked_users"
    private const val KEY_IDS = "blocked_peer_ids"

    private val ioScope = CoroutineScope(Dispatchers.IO)
    private val _blockedIds = MutableStateFlow<Set<String>>(emptySet())
    val blockedIds: StateFlow<Set<String>> = _blockedIds.asStateFlow()
    private val lastUpdatedMsByPeer = ConcurrentHashMap<String, Long>()

    @Volatile
    private var initialized = false
    @Volatile
    private var appContext: Context? = null

    init {
        AnonGramEncryptedDb.addScopeResetListener { _, _ ->
            initialized = false
            _blockedIds.value = emptySet()
            lastUpdatedMsByPeer.clear()
        }
        ioScope.launch {
            AnonGramEncryptedDb.scopeStateFlow.collect { ev ->
                if (ev.unlocked) {
                    appContext?.let { syncAndMigrateWithDb(it) }
                }
            }
        }
    }

    /**
     * Приводит любой формат ID (`dm_<hex>`, `p2p_<hex>`, `0x<hex>`, `<HEX>`) к каноническому виду.
     */
    fun normalizePeerId(raw: String?): String {
        val cleaned = raw
            ?.trim()
            ?.lowercase()
            ?.removePrefix("dm_")
            ?.removePrefix("p2p_")
            ?.removePrefix("0x")
            ?.trim()
            .orEmpty()
        return cleaned
    }

    fun isBlockedIn(snapshot: Set<String>, rawPeerId: String?, fallbackFingerprint: String = ""): Boolean {
        val n1 = normalizePeerId(rawPeerId)
        if (n1.isNotEmpty() && n1 in snapshot) return true
        val n2 = normalizePeerId(fallbackFingerprint)
        if (n2.isNotEmpty() && n2 in snapshot) return true
        return false
    }

    fun ensureInitialized(context: Context) {
        appContext = context.applicationContext
        if (initialized) return
        initialized = true
        val prefsName = AnonGramEncryptedDb.scopedPrefsName(PREFS_NAME)
        val prefs = context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        val fromPrefs = prefs.getStringSet(KEY_IDS, emptySet())
            ?.mapNotNull { normalizePeerId(it).takeIf(String::isNotEmpty) }
            ?.toSet()
            ?: emptySet()
        if (fromPrefs.isNotEmpty()) {
            _blockedIds.value = fromPrefs
        }
        if (AnonGramEncryptedDb.isUnlocked()) {
            ioScope.launch { syncAndMigrateWithDb(context.applicationContext) }
        }
    }

    fun isBlocked(peerId: String?, fallbackFingerprint: String = ""): Boolean =
        isBlockedIn(_blockedIds.value, peerId, fallbackFingerprint)

    fun block(context: Context, peerId: String, fromSync: Boolean = false, updatedAtMs: Long = System.currentTimeMillis()) {
        val clean = normalizePeerId(peerId)
        if (clean.isEmpty() || clean == "0") return
        ensureInitialized(context)
        val prevTs = lastUpdatedMsByPeer[clean] ?: 0L
        if (fromSync && updatedAtMs > 0L && updatedAtMs < prevTs) return
        val effectiveTs = if (updatedAtMs > 0L) updatedAtMs else System.currentTimeMillis()
        lastUpdatedMsByPeer[clean] = effectiveTs
        val next = _blockedIds.value + clean
        _blockedIds.value = next
        if (AnonGramEncryptedDb.isUnlocked()) {
            ioScope.launch { setBlockedInDb(clean, true, effectiveTs) }
        } else {
            savePrefs(context, next)
        }
        if (!fromSync) {
            com.anongram.app.features.transfer.MultiDeviceChatSyncManager.publishPeerAclForPeer(context, clean)
            com.anongram.app.features.transfer.MultiDeviceChatSyncManager.publishBlacklistSync(
                context = context,
                peerId = clean,
                blocked = true,
                updatedAtMs = effectiveTs
            )
        }
    }

    fun unblock(context: Context, peerId: String, fromSync: Boolean = false, updatedAtMs: Long = System.currentTimeMillis()) {
        val clean = normalizePeerId(peerId)
        if (clean.isEmpty() || clean == "0") return
        ensureInitialized(context)
        val prevTs = lastUpdatedMsByPeer[clean] ?: 0L
        if (fromSync && updatedAtMs > 0L && updatedAtMs < prevTs) return
        val effectiveTs = if (updatedAtMs > 0L) updatedAtMs else System.currentTimeMillis()
        lastUpdatedMsByPeer[clean] = effectiveTs
        val next = _blockedIds.value - clean
        _blockedIds.value = next
        if (AnonGramEncryptedDb.isUnlocked()) {
            ioScope.launch { setBlockedInDb(clean, false, effectiveTs) }
        } else {
            savePrefs(context, next)
        }
        if (!fromSync) {
            com.anongram.app.features.transfer.MultiDeviceChatSyncManager.publishPeerAclForPeer(context, clean)
            com.anongram.app.features.transfer.MultiDeviceChatSyncManager.publishBlacklistSync(
                context = context,
                peerId = clean,
                blocked = false,
                updatedAtMs = effectiveTs
            )
        }
    }

    fun applyFromSync(context: Context, peerId: String, blocked: Boolean, updatedAtMs: Long) {
        if (blocked) {
            block(context, peerId, fromSync = true, updatedAtMs = updatedAtMs)
        } else {
            unblock(context, peerId, fromSync = true, updatedAtMs = updatedAtMs)
        }
    }

    /**
     * Применяет полный снимок заблокированных пользователей (из Bootstrap или history catch-up),
     * объединяя с локальной БД без отправки повторного синка.
     */
    fun applySnapshotFromSync(context: Context, peerIds: Collection<String>, updatedAtMs: Long = System.currentTimeMillis()) {
        ensureInitialized(context)
        val normalized = peerIds.mapNotNull { normalizePeerId(it).takeIf { id -> id.isNotEmpty() && id != "0" } }.toSet()
        if (normalized.isEmpty()) return
        val merged = _blockedIds.value + normalized
        _blockedIds.value = merged
        normalized.forEach { pid ->
            val prev = lastUpdatedMsByPeer[pid] ?: 0L
            if (updatedAtMs > prev) lastUpdatedMsByPeer[pid] = updatedAtMs
        }
        if (AnonGramEncryptedDb.isUnlocked()) {
            ioScope.launch {
                normalized.forEach { setBlockedInDb(it, true, updatedAtMs) }
            }
        } else {
            savePrefs(context, merged)
        }
    }

    fun toggle(context: Context, peerId: String): Boolean {
        ensureInitialized(context)
        val clean = normalizePeerId(peerId)
        val willBlock = clean !in _blockedIds.value
        if (willBlock) block(context, clean) else unblock(context, clean)
        return willBlock
    }

    private fun setBlockedInDb(cleanPeerId: String, blocked: Boolean, now: Long = System.currentTimeMillis()) {
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return
        runCatching {
            val dmVariant = "dm_$cleanPeerId"
            val updated = db.compileStatement(
                "UPDATE contacts SET is_blocked = ?, updated_at = ? WHERE lower(user_id) = ? OR lower(user_id) = ?"
            ).apply {
                bindLong(1, if (blocked) 1L else 0L)
                bindLong(2, now)
                bindString(3, cleanPeerId)
                bindString(4, dmVariant)
            }.executeUpdateDelete()
            if (updated == 0 && blocked) {
                val cv = ContentValues().apply {
                    put("user_id", cleanPeerId)
                    put("is_blocked", 1)
                    put("updated_at", now)
                }
                db.insert("contacts", SQLiteDatabase.CONFLICT_REPLACE, cv)
            }
        }
    }

    private fun syncAndMigrateWithDb(context: Context) {
        val db = AnonGramEncryptedDb.getDbOrNull() ?: return
        val prefsName = AnonGramEncryptedDb.scopedPrefsName(PREFS_NAME)
        val prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        val legacy = prefs.getStringSet(KEY_IDS, emptySet())
            ?.mapNotNull { normalizePeerId(it).takeIf(String::isNotEmpty) }
            ?.toSet()
            ?: emptySet()
        if (legacy.isNotEmpty()) {
            legacy.forEach { setBlockedInDb(it, true) }
        }
        runCatching { context.deleteSharedPreferences(prefsName) }
        val fromDb = runCatching {
            val set = linkedSetOf<String>()
            val legacyDmRows = mutableListOf<Pair<String, Long>>()
            db.query("SELECT user_id, updated_at FROM contacts WHERE is_blocked = 1", emptyArray()).use { c ->
                while (c.moveToNext()) {
                    val raw = c.getString(0).orEmpty()
                    val ts = if (c.isNull(1)) 0L else c.getLong(1)
                    val clean = normalizePeerId(raw)
                    if (clean.isNotEmpty() && clean != "0") {
                        set.add(clean)
                        val prevTs = lastUpdatedMsByPeer[clean] ?: 0L
                        if (ts > prevTs) lastUpdatedMsByPeer[clean] = ts
                        if (raw != clean && raw.startsWith("dm_", ignoreCase = true)) {
                            legacyDmRows += raw to ts
                        }
                    }
                }
            }
            // Нормализуем устаревшие строки с префиксом `dm_` в БД
            legacyDmRows.forEach { (oldId, ts) ->
                val clean = normalizePeerId(oldId)
                setBlockedInDb(clean, true, if (ts > 0L) ts else System.currentTimeMillis())
                runCatching {
                    db.compileStatement("UPDATE contacts SET is_blocked = 0 WHERE user_id = ?").apply {
                        bindString(1, oldId)
                    }.executeUpdateDelete()
                }
            }
            set
        }.getOrNull() ?: return
        _blockedIds.value = fromDb
    }

    private fun savePrefs(context: Context, ids: Set<String>) {
        val prefsName = AnonGramEncryptedDb.scopedPrefsName(PREFS_NAME)
        context.applicationContext
            .getSharedPreferences(prefsName, Context.MODE_PRIVATE)
            .edit()
            .putStringSet(KEY_IDS, ids)
            .apply()
    }
}
