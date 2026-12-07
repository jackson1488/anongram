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
        private const val DB_KEY_CONTACTS = "contacts.saved_json"
        private val sharedLock = Any()
        private val sharedContacts = mutableListOf<Contact>()
        private val _contactsFlow = MutableStateFlow<List<Contact>>(emptyList())
        val contactsFlow: StateFlow<List<Contact>> = _contactsFlow.asStateFlow()
        @Volatile
        private var loadedFromPrefs = false
        @Volatile
        private var loadedAccountScope: String = ""

        init {
            com.anongram.app.core.db.AnonGramEncryptedDb.addScopeResetListener { _, _ ->
                synchronized(sharedLock) {
                    loadedFromPrefs = false
                    loadedAccountScope = ""
                    sharedContacts.clear()
                    _contactsFlow.value = emptyList()
                }
            }
        }

        private fun ensureLoaded() {
            val dbUnlocked = com.anongram.app.core.db.AnonGramEncryptedDb.isUnlocked()
            val curScope = com.anongram.app.core.db.AnonGramEncryptedDb.activeAccountScope
            if (loadedFromPrefs && loadedAccountScope == curScope && (!dbUnlocked || loadedAccountScope.isNotBlank())) return
            val ctx = DevModeStore.getAppContextOrNull()
                ?: com.anongram.app.core.db.AnonGramEncryptedDb.getAppContextOrNull()
                ?: return
            synchronized(sharedLock) {
                if (loadedFromPrefs && loadedAccountScope == curScope && (!dbUnlocked || loadedAccountScope.isNotBlank())) return
                val dbRaw = if (dbUnlocked) com.anongram.app.core.db.schema.core.SecureKvDao.get(DB_KEY_CONTACTS) else null
                val scopedPrefsName = com.anongram.app.core.db.AnonGramEncryptedDb.scopedPrefsName(PREFS, curScope)
                val raw = dbRaw?.takeIf { it.isNotBlank() }
                    ?: ctx.getSharedPreferences(scopedPrefsName, Context.MODE_PRIVATE).getString(KEY_JSON, null)
                sharedContacts.clear()
                if (!raw.isNullOrBlank()) {
                    runCatching {
                        val arr = JSONArray(raw)
                        for (i in 0 until arr.length()) {
                            val obj = arr.getJSONObject(i)
                            fun cleanStr(key: String): String =
                                if (obj.isNull(key)) "" else obj.optString(key, "").trim().takeUnless { it.equals("null", true) }.orEmpty()
                            val rawPid = cleanStr("publicIdHex").removePrefix("dm_").removePrefix("0x").trim().lowercase()
                            val rawFp = cleanStr("fingerprint").removePrefix("dm_").removePrefix("0x").trim().lowercase()
                            val resolvedPid = rawPid.ifBlank { rawFp.takeIf { it.length in 32..64 } ?: "" }
                            sharedContacts += Contact(
                                id = cleanStr("id"),
                                name = cleanStr("name"),
                                fingerprint = cleanStr("fingerprint"),
                                isOnline = obj.optBoolean("isOnline", false),
                                isSasVerified = obj.optBoolean("isSasVerified", false),
                                handle = cleanStr("handle").takeIf { it.isNotBlank() },
                                bio = cleanStr("bio").takeIf { it.isNotBlank() },
                                publicIdHex = resolvedPid,
                                note = cleanStr("note"),
                                avatarUri = cleanStr("avatarUri").takeIf { it.isNotBlank() },
                                avatarResId = obj.optInt("avatarResId", 0).takeIf { it != 0 }
                            )
                        }
                    }
                }
                _contactsFlow.value = sharedContacts.toList()
                loadedFromPrefs = true
                if (dbUnlocked) {
                    loadedAccountScope = curScope
                    if (dbRaw.isNullOrBlank() && sharedContacts.isNotEmpty()) {
                        persistLocked()
                    }
                }
            }
        }

        fun upsertSavedContact(contact: Contact, fromSync: Boolean = false) {
            ensureLoaded()
            var syncedContact: Contact? = null
            synchronized(sharedLock) {
                val cleanPid = contact.publicIdHex
                    .ifBlank { contact.fingerprint }
                    .removePrefix("dm_")
                    .removePrefix("0x")
                    .trim()
                    .lowercase()
                val normalizedContact = contact.copy(
                    id = if (cleanPid.length in 32..64) "dm_$cleanPid" else contact.id,
                    publicIdHex = cleanPid
                )
                val idx = sharedContacts.indexOfFirst {
                    (cleanPid.isNotBlank() && (
                        it.publicIdHex.removePrefix("dm_").equals(cleanPid, ignoreCase = true) ||
                            it.fingerprint.removePrefix("dm_").removePrefix("0x").equals(cleanPid, ignoreCase = true)
                        )) || it.id == normalizedContact.id
                }
                val presenceAvatar = if (cleanPid.isNotBlank()) {
                    com.anongram.app.features.chats.direct.PeerPresenceStore
                        .getPeerState(cleanPid, contact.fingerprint)
                        .avatarSpec
                        .takeIf { it.isNotBlank() && !it.equals("null", true) }
                } else null
                val merged = if (idx >= 0) {
                    val prev = sharedContacts[idx]
                    normalizedContact.copy(
                        avatarUri = normalizedContact.avatarUri?.takeIf { it.isNotBlank() }
                            ?: prev.avatarUri?.takeIf { it.isNotBlank() }
                            ?: presenceAvatar,
                        publicIdHex = normalizedContact.publicIdHex.ifBlank { prev.publicIdHex },
                        handle = normalizedContact.handle?.takeIf { it.isNotBlank() } ?: prev.handle
                    )
                } else {
                    normalizedContact.copy(
                        avatarUri = normalizedContact.avatarUri?.takeIf { it.isNotBlank() } ?: presenceAvatar
                    )
                }
                if (idx >= 0) {
                    sharedContacts[idx] = merged
                } else {
                    sharedContacts.add(0, merged)
                }
                syncedContact = merged
                persistLocked()
                _contactsFlow.value = sharedContacts.toList()

                // Синхронизируем заданное имя контакта и аватар в зашифрованной таблице чатов (`ChatsDbDao`)!
                if (com.anongram.app.core.db.AnonGramEncryptedDb.isUnlocked() && merged.name.isNotBlank()) {
                    val allChats = com.anongram.app.core.db.schema.chats.ChatsDbDao.loadAllChatMeta()
                    val matchedChat = allChats.values.firstOrNull { m ->
                        m.chatId == merged.id ||
                            (cleanPid.isNotBlank() && (
                                m.chatId.equals("dm_$cleanPid", ignoreCase = true) ||
                                    m.fingerprint.removePrefix("0x").equals(cleanPid, ignoreCase = true)
                                ))
                    }
                    if (matchedChat != null) {
                        val updatedMeta = matchedChat.copy(
                            title = merged.name,
                            avatarUri = merged.avatarUri ?: matchedChat.avatarUri
                        )
                        com.anongram.app.core.db.schema.chats.ChatsDbDao.upsertChatMeta(updatedMeta)
                        com.anongram.app.core.db.schema.chats.ChatsDbDao.notifyChatUpdated(matchedChat.chatId)
                    }
                }
            }
            if (!fromSync) {
                val ctx = DevModeStore.getAppContextOrNull()
                    ?: com.anongram.app.core.db.AnonGramEncryptedDb.getAppContextOrNull()
                val toPublish = syncedContact
                if (ctx != null && toPublish != null) {
                    com.anongram.app.features.transfer.MultiDeviceChatSyncManager
                        .publishContactUpsert(ctx, toPublish)
                }
            }
        }

        fun updateHandleByPublicId(publicId: String, newHandle: String) {
            ensureLoaded()
            val cleanPid = publicId.trim().removePrefix("0x").lowercase()
            if (cleanPid.isBlank()) return
            val normalized = newHandle.trim().takeIf { it.isNotBlank() && !it.equals("null", true) && !it.equals("@null", true) }
            synchronized(sharedLock) {
                var changed = false
                for (i in sharedContacts.indices) {
                    val c = sharedContacts[i]
                    if (c.publicIdHex.trim().removePrefix("0x").equals(cleanPid, ignoreCase = true) ||
                        c.fingerprint.trim().removePrefix("0x").equals(cleanPid, ignoreCase = true) ||
                        c.id.trim().removePrefix("dm_").equals(cleanPid, ignoreCase = true)
                    ) {
                        if (c.handle != normalized) {
                            sharedContacts[i] = c.copy(handle = normalized)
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

        fun updateNoteByPublicId(publicId: String, rawNote: String, fallbackId: String = "") {
            val cleanPid = publicId.trim().removePrefix("dm_").removePrefix("p2p_").removePrefix("0x").lowercase()
            val cleanFb = fallbackId.trim().removePrefix("dm_").removePrefix("p2p_").removePrefix("0x").lowercase()
            if (cleanPid.isBlank() && cleanFb.isBlank()) return
            ensureLoaded()
            val cleanNote = ContactNotesStore.clampNote(rawNote.trim())
            synchronized(sharedLock) {
                var changed = false
                for (i in sharedContacts.indices) {
                    val c = sharedContacts[i]
                    val cp = c.publicIdHex.trim().removePrefix("dm_").removePrefix("0x").lowercase()
                    val cf = c.fingerprint.trim().removePrefix("dm_").removePrefix("0x").lowercase()
                    val cid = c.id.trim().removePrefix("dm_").removePrefix("0x").lowercase()
                    val matches = (cleanPid.isNotBlank() && (cp == cleanPid || cf == cleanPid || cid == cleanPid)) ||
                        (cleanFb.isNotBlank() && (cp == cleanFb || cf == cleanFb || cid == cleanFb))
                    if (matches && c.note != cleanNote) {
                        sharedContacts[i] = c.copy(note = cleanNote)
                        changed = true
                    }
                }
                if (changed) {
                    persistLocked()
                    _contactsFlow.value = sharedContacts.toList()
                }
            }
        }

        /** Физически очищает аватар, биографию и @username удалённого аккаунта (оставляя только публичный ключ/ID). */
        fun wipeDeletedPeerByPublicId(publicId: String, masterVkHex: String = "") {
            val cleanPid = publicId.trim().removePrefix("dm_").removePrefix("p2p_").removePrefix("0x").lowercase()
            val cleanVk = masterVkHex.trim().removePrefix("dm_").removePrefix("p2p_").removePrefix("0x").lowercase()
            if (cleanPid.isBlank() && cleanVk.isBlank()) return
            ensureLoaded()
            synchronized(sharedLock) {
                var changed = false
                for (i in sharedContacts.indices) {
                    val c = sharedContacts[i]
                    val cp = c.publicIdHex.trim().removePrefix("dm_").removePrefix("0x").lowercase()
                    val cf = c.fingerprint.trim().removePrefix("dm_").removePrefix("0x").lowercase()
                    val cid = c.id.trim().removePrefix("dm_").removePrefix("0x").lowercase()
                    val matches = (cleanPid.isNotBlank() && (cp == cleanPid || cf == cleanPid || cid == cleanPid)) ||
                        (cleanVk.isNotBlank() && (cp == cleanVk || cf == cleanVk || cid == cleanVk))
                    if (matches && (c.avatarUri != null || c.avatarResId != null || c.bio != null || c.handle != null || c.isOnline)) {
                        sharedContacts[i] = c.copy(
                            avatarUri = null,
                            avatarResId = null,
                            bio = null,
                            handle = null,
                            isOnline = false
                        )
                        changed = true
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

        fun deleteContacts(ids: Set<String>, context: Context? = null, fromSync: Boolean = false) {
            if (ids.isEmpty()) return
            if (!fromSync && !com.anongram.app.features.settings.devices.remote.data.LocalDevicePermissionsStore.current().canDeleteContacts) {
                return
            }
            context?.let { DevModeStore.ensureInitialized(it) }
            ensureLoaded()
            val normIds = ids.map { it.trim().lowercase() }.toSet()
            val removedKeys = LinkedHashSet<String>()
            synchronized(sharedLock) {
                val iter = sharedContacts.iterator()
                var removed = false
                while (iter.hasNext()) {
                    val c = iter.next()
                    val match = c.id.trim().lowercase() in normIds ||
                        (c.publicIdHex.isNotBlank() && c.publicIdHex.trim().lowercase() in normIds) ||
                        (c.fingerprint.isNotBlank() && c.fingerprint.trim().lowercase() in normIds)
                    if (match) {
                        if (c.id.isNotBlank()) removedKeys += c.id
                        if (c.publicIdHex.isNotBlank()) removedKeys += c.publicIdHex
                        if (c.fingerprint.isNotBlank()) removedKeys += c.fingerprint
                        iter.remove()
                        removed = true
                    }
                }
                if (removed) {
                    persistLocked()
                    _contactsFlow.value = sharedContacts.toList()
                }
            }
            if (!fromSync && removedKeys.isNotEmpty()) {
                val ctx = context?.applicationContext
                    ?: DevModeStore.getAppContextOrNull()
                    ?: com.anongram.app.core.db.AnonGramEncryptedDb.getAppContextOrNull()
                if (ctx != null) {
                    com.anongram.app.features.transfer.MultiDeviceChatSyncManager
                        .publishContactDelete(ctx, removedKeys)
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
            val encoded = arr.toString()
            if (com.anongram.app.core.db.AnonGramEncryptedDb.isUnlocked()) {
                com.anongram.app.core.db.schema.core.SecureKvDao.put(DB_KEY_CONTACTS, encoded)
            }
            val scopedPrefsName = com.anongram.app.core.db.AnonGramEncryptedDb.scopedPrefsName(PREFS)
            ctx.getSharedPreferences(scopedPrefsName, Context.MODE_PRIVATE)
                .edit().putString(KEY_JSON, encoded).apply()
        }
    }

    override suspend fun loadContacts(): List<Contact> {
        ensureLoaded()
        return synchronized(sharedLock) { sharedContacts.toList() }
    }
}
