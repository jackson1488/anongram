package com.anongram.app.features.contacts.data

import android.content.Context
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.core.db.schema.core.SecureKvDao
import com.anongram.app.features.settings.dev.data.DevModeStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

/**
 * Локальное Zero-Knowledge хранилище приватных заметок о контактах и собеседниках.
 * - Ограничение длины: строго до 99 символов ([MAX_NOTE_LENGTH]).
 * - Заметки хранятся только локально (SQLCipher `SecureKvDao` + fallback `SharedPreferences`) и никогда не уходят на сервер.
 */
object ContactNotesStore {
    const val MAX_NOTE_LENGTH = 99
    private const val PREFS = "anongram_contact_notes"
    private const val KEY_JSON = "notes_json"
    private const val DB_KEY_NOTES = "contacts.notes_json"

    private val lock = Any()
    private val _notes = MutableStateFlow<Map<String, String>>(emptyMap())
    val notes: StateFlow<Map<String, String>> = _notes.asStateFlow()

    @Volatile
    private var loaded = false

    @Volatile
    private var loadedScope = ""

    fun normalizePeerKey(raw: String): String =
        raw.trim().lowercase().removePrefix("dm_").removePrefix("p2p_").removePrefix("0x")

    fun clampNote(raw: String): String = raw.take(MAX_NOTE_LENGTH)

    fun ensureLoaded(context: Context? = null) {
        val ctx = context?.applicationContext ?: DevModeStore.getAppContextOrNull()
        val dbUnlocked = AnonGramEncryptedDb.isUnlocked()
        val scope = if (dbUnlocked) (com.anongram.app.features.auth.data.MultiAccountStore.activeAccountId.value ?: "default") else ""
        if (loaded && (!dbUnlocked || loadedScope == scope)) return
        if (ctx == null && !dbUnlocked) return
        synchronized(lock) {
            if (loaded && (!dbUnlocked || loadedScope == scope)) return
            val dbRaw = if (dbUnlocked) SecureKvDao.get(DB_KEY_NOTES) else null
            val raw = dbRaw?.takeIf { it.isNotBlank() }
                ?: ctx?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.getString(KEY_JSON, null)
            val parsed = linkedMapOf<String, String>()
            if (!raw.isNullOrBlank()) {
                runCatching {
                    val obj = JSONObject(raw)
                    val keys = obj.keys()
                    while (keys.hasNext()) {
                        val k = normalizePeerKey(keys.next())
                        val v = clampNote(obj.optString(k, "").trim())
                        if (k.isNotBlank() && v.isNotBlank()) {
                            parsed[k] = v
                        }
                    }
                }
            }
            _notes.value = parsed
            loaded = true
            if (dbUnlocked) loadedScope = scope
        }
    }

    fun resolveNote(
        primaryId: String,
        fallbackId: String = "",
        savedContactNote: String? = null,
        snapshot: Map<String, String> = _notes.value
    ): String {
        val k1 = normalizePeerKey(primaryId)
        val k2 = normalizePeerKey(fallbackId)
        val fromStore = (if (k1.isNotBlank()) snapshot[k1] else null)
            ?: (if (k2.isNotBlank()) snapshot[k2] else null)
        if (!fromStore.isNullOrBlank()) return clampNote(fromStore)
        return clampNote(savedContactNote.orEmpty().trim())
    }

    fun saveNote(
        context: Context? = null,
        primaryId: String,
        fallbackId: String = "",
        rawNote: String
    ): String {
        ensureLoaded(context)
        val clean = clampNote(rawNote.trim())
        val k1 = normalizePeerKey(primaryId)
        val k2 = normalizePeerKey(fallbackId)
        synchronized(lock) {
            val next = LinkedHashMap(_notes.value)
            if (clean.isBlank()) {
                if (k1.isNotBlank()) next.remove(k1)
                if (k2.isNotBlank()) next.remove(k2)
            } else {
                if (k1.isNotBlank()) next[k1] = clean
                if (k2.isNotBlank()) next[k2] = clean
            }
            _notes.value = next
            persistLocked(context, next)
        }
        val pidForContact = k1.ifBlank { k2 }
        if (pidForContact.isNotBlank()) {
            InMemoryContactRepository.updateNoteByPublicId(pidForContact, clean, k2)
        }
        return clean
    }

    private fun persistLocked(context: Context?, map: Map<String, String>) {
        val ctx = context?.applicationContext ?: DevModeStore.getAppContextOrNull()
        val dbUnlocked = AnonGramEncryptedDb.isUnlocked()
        if (ctx == null && !dbUnlocked) return
        val obj = JSONObject()
        map.forEach { (k, v) -> obj.put(k, v) }
        val encoded = obj.toString()
        if (dbUnlocked) {
            SecureKvDao.put(DB_KEY_NOTES, encoded)
        }
        ctx?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            ?.edit()
            ?.putString(KEY_JSON, encoded)
            ?.apply()
    }
}
