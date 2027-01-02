package com.anongram.app.features.chats.state

import com.anongram.app.core.db.AnonGramEncryptedDb.DbScopeEvent
import com.anongram.app.features.chats.direct.DirectChatSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatListLocalLoadingTest {
    private val unlocked = DbScopeEvent(epoch = 4, scope = "account", unlocked = true)
    private val peer = DirectChatSession(
        id = "peer", title = "Peer", fingerprint = "peer",
        lastMessagePreview = "", lastMessageEpochMs = 0L
    )

    @Test
    fun earlyRowsDoNotEndLoadingBeforeTheCurrentDatabaseIsHydrated() {
        val loading = ChatListUiState().withLocalSessions(unlocked, null, listOf(peer))

        assertTrue(loading.isLoading)
        assertTrue(loading.sessions.isEmpty())
        assertNull(loading.loadedScope)
    }

    @Test
    fun anEmptyHydratedDatabaseAndLiveUpdatesAreReady() {
        val empty = ChatListUiState().withLocalSessions(unlocked, unlocked, emptyList())
        val updated = empty.withLocalSessions(unlocked, unlocked, listOf(peer))

        assertFalse(empty.isLoading)
        assertFalse(updated.isLoading)
        assertEquals(listOf(peer), updated.sessions)
        assertEquals(unlocked, updated.loadedScope)
    }

    @Test
    fun lockingOrChangingAccountsRejectsThePreviousSnapshot() {
        val ready = ChatListUiState().withLocalSessions(unlocked, unlocked, listOf(peer))
        val resetScopes = listOf(
            unlocked.copy(epoch = 5, unlocked = false),
            unlocked.copy(epoch = 6),
            unlocked.copy(epoch = 7, scope = "other")
        )

        for (scope in resetScopes) {
            val loading = ready.withLocalSessions(scope, unlocked, listOf(peer))
            assertTrue(loading.isLoading)
            assertTrue(loading.sessions.isEmpty())
        }
    }
}
