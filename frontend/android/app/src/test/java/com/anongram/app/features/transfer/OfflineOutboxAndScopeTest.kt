package com.anongram.app.features.transfer

import com.anongram.app.core.db.AnonGramEncryptedDb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class OfflineOutboxAndScopeTest {

    @Test
    fun outboxQueueRoundTripsIsolatedPerAccountScope() {
        val itemA = PendingOutboxStore.PendingOutboxItem(
            accountScope = "aaaa1111bbbb2222",
            senderPublicId = "aaaa1111bbbb2222cccc3333dddd4444",
            chatId = "dm_99998888777766665555444433332222",
            messageId = "out_1001",
            peerPublicId = "99998888777766665555444433332222",
            baseBodyJson = "{\"kind\":\"chat_msg_upsert\",\"msg\":{\"text\":\"Привет оффлайн\"}}",
            createdAtMs = 1700000000000L,
            lastAttemptAtMs = 1700000005000L,
            attemptCount = 2,
            lastError = "recipient_unavailable"
        )
        val itemB = itemA.copy(
            accountScope = "eeee5555ffff6666",
            senderPublicId = "eeee5555ffff66660000111122223333",
            messageId = "out_2002"
        )

        val encoded = PendingOutboxStore.encodeQueueJson(listOf(itemA, itemB))
        val decoded = PendingOutboxStore.parseQueueJson(encoded)
        assertEquals(2, decoded.size)
        assertEquals(itemA, decoded[0])
        assertEquals(itemB, decoded[1])
    }

    @Test
    fun dbAndPrefsScopesIsolateDifferentAccounts() {
        val scopeA = AnonGramEncryptedDb.normalizeScope("AAAA1111BBBB2222CCCC3333DDDD4444")
        val scopeB = AnonGramEncryptedDb.normalizeScope("EEEE5555FFFF66660000111122223333")
        assertNotEquals(scopeA, scopeB)
        assertEquals("anongram_aaaa1111bbbb2222.db", AnonGramEncryptedDb.dbNameForScope(scopeA))
        assertEquals("anongram_eeee5555ffff6666.db", AnonGramEncryptedDb.dbNameForScope(scopeB))
        assertEquals("anongram_profile_meta_aaaa1111bbbb2222", AnonGramEncryptedDb.scopedPrefsName("anongram_profile_meta", scopeA))
        assertEquals("anongram_profile_meta", AnonGramEncryptedDb.scopedPrefsName("anongram_profile_meta", "default"))
    }
}
