package com.anongram.app.features.contacts.state

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.anongram.app.features.auth.data.remote.AuthRemoteApi
import com.anongram.app.features.contacts.common.Contact
import com.anongram.app.features.contacts.data.ContactRepository
import com.anongram.app.features.contacts.data.InMemoryContactRepository
import com.anongram.app.features.qr.domain.MitmStatus
import com.anongram.app.features.qr.domain.UniversalQrRouter
import com.anongram.app.features.qr.domain.VerifiedContactProfile
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** State-холдер раздела контактов + живой серверный поиск по директории AnonGram. */
class ContactsViewModel(private val repository: ContactRepository) : ViewModel() {

    constructor() : this(InMemoryContactRepository())

    private val _contacts = MutableStateFlow<List<Contact>>(emptyList())
    val contacts: StateFlow<List<Contact>> = _contacts.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _isSearchingServer = MutableStateFlow(false)
    val isSearchingServer: StateFlow<Boolean> = _isSearchingServer.asStateFlow()

    private val _serverResults = MutableStateFlow<List<VerifiedContactProfile>>(emptyList())
    val serverResults: StateFlow<List<VerifiedContactProfile>> = _serverResults.asStateFlow()

    private var searchJob: Job? = null

    init {
        viewModelScope.launch {
            _contacts.value = repository.loadContacts()
        }
        viewModelScope.launch {
            InMemoryContactRepository.contactsFlow.collect { latest ->
                _contacts.value = latest
            }
        }
    }

    fun addContact(name: String) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        val newContact = Contact(
            id = "c_${System.currentTimeMillis()}",
            name = clean,
            fingerprint = "0x" + clean.hashCode().toUInt().toString(16).uppercase().padStart(8, '0'),
            isOnline = false,
            isSasVerified = false
        )
        InMemoryContactRepository.upsertSavedContact(newContact)
        _contacts.value = listOf(newContact) + _contacts.value.filterNot { it.id == newContact.id }
    }

    fun saveContact(contact: Contact) {
        InMemoryContactRepository.upsertSavedContact(contact)
    }

    fun updateSearchQuery(context: Context, query: String) {
        _searchQuery.value = query
        searchJob?.cancel()
        val trimmed = query.trim()
        if (trimmed.length < 2) {
            _isSearchingServer.value = false
            _serverResults.value = emptyList()
            return
        }
        searchJob = viewModelScope.launch {
            _isSearchingServer.value = true
            delay(280)
            val hits = AuthRemoteApi.searchDirectory(context, trimmed.removePrefix("@")).getOrNull()
            val mapped = buildList {
                if (hits != null) {
                    for (i in 0 until hits.length()) {
                        val o = hits.optJSONObject(i) ?: continue
                        val pid = if (o.isNull("publicId")) "" else o.optString("publicId", "").trim().takeUnless { it.equals("null", true) }.orEmpty()
                        if (pid.isBlank()) continue
                        val rawHandle = if (o.isNull("handle")) "" else o.optString("handle", "").trim().takeUnless { it.equals("null", true) }.orEmpty()
                        val handle = if (rawHandle.isNotBlank()) {
                            if (rawHandle.startsWith("@")) rawHandle else "@$rawHandle"
                        } else null
                        val masterKey = if (o.isNull("masterEd25519Hex")) "" else o.optString("masterEd25519Hex", "").trim().takeUnless { it.equals("null", true) }.orEmpty()
                        val fp = UniversalQrRouter.formatShortFingerprint(masterKey.ifBlank { pid })
                        val avatarSpec = if (o.isNull("avatarSpec")) null else o.optString("avatarSpec", "").trim()
                            .takeIf { it.isNotBlank() && !it.equals("null", true) }
                        val displayName = rawHandle.removePrefix("@")
                            .takeIf { it.isNotBlank() }
                            ?.replaceFirstChar { it.uppercase() }
                            ?: "Anon ${pid.take(6).uppercase()}"
                        add(
                            VerifiedContactProfile(
                                publicIdHex = pid,
                                displayName = displayName,
                                handle = handle,
                                bio = null,
                                fingerprintHex = fp,
                                mitmStatus = MitmStatus.VERIFIED,
                                avatarUri = avatarSpec
                            )
                        )
                    }
                }
            }
            _serverResults.value = mapped
            _isSearchingServer.value = false
        }
    }

    fun clearSearch() {
        searchJob?.cancel()
        _searchQuery.value = ""
        _serverResults.value = emptyList()
        _isSearchingServer.value = false
    }
}
