package com.anongram.app.features.contacts

import com.anongram.app.features.contacts.common.Contact
import com.anongram.app.features.contacts.data.ContactNotesStore
import com.anongram.app.features.contacts.data.InMemoryContactRepository
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Юнит-тесты заметок о контакте и жёсткого ограничения длины в 99 символов.
 */
class ContactNotesTest {

    @Test
    fun contactNoteIsStrictlyLimitedTo99CharactersAndSyncedWithContact() {
        assertEquals(99, ContactNotesStore.MAX_NOTE_LENGTH)

        val pid = "deadbeef00112233445566778899aabb"
        InMemoryContactRepository.upsertSavedContact(
            Contact(
                id = "dm_$pid",
                name = "Test Peer",
                fingerprint = pid,
                publicIdHex = pid,
                note = ""
            )
        )

        val longNote = "A".repeat(140)
        val saved = ContactNotesStore.saveNote(
            context = null,
            primaryId = "dm_$pid",
            fallbackId = pid,
            rawNote = longNote
        )

        assertEquals(99, saved.length)
        assertEquals("A".repeat(99), saved)
        assertEquals(
            "A".repeat(99),
            ContactNotesStore.resolveNote(primaryId = pid)
        )
        val updatedContact = InMemoryContactRepository.contactsFlow.value.first { it.publicIdHex == pid }
        assertEquals(99, updatedContact.note.length)

        // Очистка заметки полностью удаляет её из хранилища и у контакта
        val cleared = ContactNotesStore.saveNote(
            context = null,
            primaryId = pid,
            rawNote = "   "
        )
        assertEquals("", cleared)
        assertEquals("", ContactNotesStore.resolveNote(primaryId = pid))
        val afterClear = InMemoryContactRepository.contactsFlow.value.first { it.publicIdHex == pid }
        assertEquals("", afterClear.note)
    }
}
