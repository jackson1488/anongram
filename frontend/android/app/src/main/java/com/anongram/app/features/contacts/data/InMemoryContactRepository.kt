package com.anongram.app.features.contacts.data

import android.content.Context
import com.anongram.app.features.contacts.common.Contact
import com.anongram.app.features.settings.dev.data.DevModeStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * Локальное хранилище контактов пользователя (без предзаполненных фейковых персонажей).
 * На старте список пуст; контакты добавляются вручную, через поиск на сервере или по QR-коду.
 */
class InMemoryContactRepository : ContactRepository {

    companion object {
        private const val PREFS = "anongram_contacts_store"
        private const val KEY_JSON = "contacts_json"
        private val sharedLock = Any()
        private val sharedContacts = mutableListOf<Contact>()
        private val _contactsFlow = MutableStateFlow<List<Contact>>(emptyList())
        val contactsFlow: StateFlow<List<Contact>> = _contactsFlow.asStateFlow()
        @Volatile
        private var loadedFromPrefs = false

        private fun ensureLoaded() {
            if (loadedFromPrefs) return
            val ctx = DevModeStore.getAppContextOrNull() ?: return
            synchronized(sharedLock) {
                if (loadedFromPrefs) return
                val raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getString(KEY_JSON, null)
                if (!raw.isNullOrBlank()) {
                    runCatching {
                        val arr = JSONArray(raw)
                        sharedContacts.clear()
                        for (i in 0 until arr.length()) {
                            val obj = arr.getJSONObject(i)
                            fun cleanStr(key: String): String =
                                if (obj.isNull(key)) "" else obj.optString(key, "").trim().takeUnless { it.equals("null", true) }.orEmpty()
                            sharedContacts += Contact(
                                id = cleanStr("id"),
                                name = cleanStr("name"),
                                fingerprint = cleanStr("fingerprint"),
                                isOnline = obj.optBoolean("isOnline", false),
                                isSasVerified = obj.optBoolean("isSasVerified", false),
                                handle = cleanStr("handle").takeIf { it.isNotBlank() },
                                bio = cleanStr("bio").takeIf { it.isNotBlank() },
                                publicIdHex = cleanStr("publicIdHex"),
                                note = cleanStr("note"),
                                avatarUri = cleanStr("avatarUri").takeIf { it.isNotBlank() },
                                avatarResId = obj.optInt("avatarResId", 0).takeIf { it != 0 }
                            )
                        }
                    }
                }
                _contactsFlow.value = sharedContacts.toList()
                loadedFromPrefs = true
            }
        }

        fun upsertSavedContact(contact: Contact) {
            ensureLoaded()
            synchronized(sharedLock) {
                val idx = sharedContacts.indexOfFirst {
                    (contact.publicIdHex.isNotBlank() && it.publicIdHex.equals(contact.publicIdHex, ignoreCase = true)) ||
                        it.fingerprint.equals(contact.fingerprint, ignoreCase = true) ||
                        it.id == contact.id
                }
                if (idx >= 0) {
                    sharedContacts[idx] = contact
                } else {
                    sharedContacts.add(0, contact)
                }
                persistLocked()
                _contactsFlow.value = sharedContacts.toList()
            }
        }

        fun updateAvatarByPublicId(publicId: String, avatarSpec: String?) {
            val cleanPid = publicId.trim().removePrefix("0x").lowercase()
            if (cleanPid.isBlank()) return
            ensureLoaded()
            val cleanSpec = avatarSpec?.trim()?.takeIf { it.isNotBlank() && !it.equals("null", true) }
            synchronized(sharedLock) {
                var changed = false
                for (i in sharedContacts.indices) {
                    val c = sharedContacts[i]
                    if (c.publicIdHex.equals(cleanPid, ignoreCase = true) ||
                        c.fingerprint.removePrefix("0x").equals(cleanPid, ignoreCase = true) ||
                        c.id.equals("dm_$cleanPid", ignoreCase = true)
                    ) {
                        if (c.avatarUri != cleanSpec) {
                            sharedContacts[i] = c.copy(avatarUri = cleanSpec)
                            changed = true
                        }
                    }
                }
                if (changed) {
                    persistLocked()
                    _contactsFlow.value = sharedContacts.toList()
                }
            }
        }

        fun findByKeyOrId(key: String): Contact? {
            ensureLoaded()
            val clean = key.trim()
            if (clean.isBlank()) return null
            return synchronized(sharedLock) {
                sharedContacts.firstOrNull {
                    it.id.equals(clean, ignoreCase = true) ||
                        (it.publicIdHex.isNotBlank() && it.publicIdHex.equals(clean, ignoreCase = true)) ||
                        it.fingerprint.equals(clean, ignoreCase = true)
                }
            }
        }

        fun getAllForExport(): List<Contact> {
            ensureLoaded()
            return synchronized(sharedLock) { sharedContacts.toList() }
        }

        fun importTransferredContacts(context: Context, contacts: List<Contact>) {
            if (contacts.isEmpty()) return
            DevModeStore.ensureInitialized(context)
            ensureLoaded()
            synchronized(sharedLock) {
                for (contact in contacts) {
                    val idx = sharedContacts.indexOfFirst {
                        (contact.publicIdHex.isNotBlank() && it.publicIdHex.equals(contact.publicIdHex, ignoreCase = true)) ||
                            (contact.fingerprint.isNotBlank() && it.fingerprint.equals(contact.fingerprint, ignoreCase = true)) ||
                            it.id == contact.id
                    }
                    if (idx >= 0) {
                        sharedContacts[idx] = contact
                    } else {
                        sharedContacts.add(contact)
                    }
                }
                persistLocked()
                _contactsFlow.value = sharedContacts.toList()
            }
        }

        private fun persistLocked() {
            val ctx = DevModeStore.getAppContextOrNull() ?: return
            val arr = JSONArray()
            sharedContacts.forEach { c ->
                arr.put(
                    JSONObject()
                        .put("id", c.id)
                        .put("name", c.name)
                        .put("fingerprint", c.fingerprint)
                        .put("isOnline", c.isOnline)
                        .put("isSasVerified", c.isSasVerified)
                        .put("handle", c.handle.orEmpty())
                        .put("bio", c.bio.orEmpty())
                        .put("publicIdHex", c.publicIdHex)
                        .put("note", c.note)
                        .put("avatarUri", c.avatarUri.orEmpty())
                        .put("avatarResId", c.avatarResId ?: 0)
                )
            }
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_JSON, arr.toString()).apply()
        }
    }

    override suspend fun loadContacts(): List<Contact> {
        ensureLoaded()
        return synchronized(sharedLock) { sharedContacts.toList() }
    }
}
