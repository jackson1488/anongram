package com.anongram.app.features.transfer

import com.anongram.app.features.auth.domain.repository.LinkedDeviceBundle
import com.anongram.app.features.chats.user_profile.data.BlockedUsersStore
import com.anongram.app.features.drafts.ChatDraftsRepository
import com.anongram.app.features.settings.devices.remote.domain.DeviceRemotePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MultiDeviceSyncExtensionsTest {

    @Test
    fun blockedUsersStore_normalizesAllPeerIdFormatsConsistently() {
        val canonical = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
        assertEquals(canonical, BlockedUsersStore.normalizePeerId("dm_$canonical"))
        assertEquals(canonical, BlockedUsersStore.normalizePeerId("DM_${canonical.uppercase()}"))
        assertEquals(canonical, BlockedUsersStore.normalizePeerId("0x$canonical"))
        assertEquals(canonical, BlockedUsersStore.normalizePeerId("p2p_$canonical"))
        assertEquals(canonical, BlockedUsersStore.normalizePeerId("  $canonical  "))

        val snapshot = setOf(canonical)
        assertTrue(BlockedUsersStore.isBlockedIn(snapshot, "dm_$canonical"))
        assertTrue(BlockedUsersStore.isBlockedIn(snapshot, "other", fallbackFingerprint = "0x$canonical"))
        assertFalse(BlockedUsersStore.isBlockedIn(snapshot, "dm_ffffffffffffffffffffffffffffffff"))
    }

    @Test
    fun deviceRemotePolicy_canSyncDrafts_isDisabledByDefaultForLinkedDevices() {
        assertFalse("Linked devices MUST have canSyncDrafts OFF by default", DeviceRemotePolicy.DEFAULT_LINKED.canSyncDrafts)
        assertTrue("Master ALL_ALLOWED supports draft sync", DeviceRemotePolicy.ALL_ALLOWED.canSyncDrafts)
        assertFalse("Parsed empty policy MUST default canSyncDrafts to OFF", DeviceRemotePolicy.fromJsonString("{}").canSyncDrafts)

        val enabled = DeviceRemotePolicy.DEFAULT_LINKED.copy(canSyncDrafts = true)
        assertTrue(enabled.canSyncDrafts)

        val repo = ChatDraftsRepository.instance
        val chatId = "dm_aaaa1111bbbb2222cccc3333dddd4444"
        repo.clearDraft(chatId, fromSync = true)

        val appliedWhileDisallowed = repo.applyRemoteDraft(
            chatId = chatId,
            text = "secret unsent text",
            replyToMessageId = null,
            replyToSubIndex = null,
            replySnippet = null,
            updatedAtMs = 1_000_000L,
            allowedByDevicePolicy = false
        )
        assertFalse(appliedWhileDisallowed)
        assertNull(repo.getDraft(chatId))
    }

    @Test
    fun chatDraftsRepository_appliesRemoteDraftsWithLwwAndClearsEmpty() {
        val repo = ChatDraftsRepository.instance
        val chatId = "dm_eeee5555ffff66667777888899990000"
        repo.clearDraft(chatId, fromSync = true)

        assertTrue(
            repo.applyRemoteDraft(
                chatId = chatId,
                text = "hello from desktop",
                replyToMessageId = "msg_42",
                replyToSubIndex = 1,
                replySnippet = "prev msg",
                updatedAtMs = 2_000L,
                allowedByDevicePolicy = true
            )
        )
        assertEquals("hello from desktop", repo.getDraft(chatId)?.text)
        assertEquals("msg_42", repo.getDraft(chatId)?.replyToMessageId)

        // Stale update (older timestamp) MUST be rejected by LWW
        assertFalse(
            repo.applyRemoteDraft(
                chatId = chatId,
                text = "stale older draft",
                replyToMessageId = null,
                replyToSubIndex = null,
                replySnippet = null,
                updatedAtMs = 1_500L,
                allowedByDevicePolicy = true
            )
        )
        assertEquals("hello from desktop", repo.getDraft(chatId)?.text)

        // Newer empty draft clears it cleanly
        assertTrue(
            repo.applyRemoteDraft(
                chatId = chatId,
                text = "",
                replyToMessageId = null,
                replyToSubIndex = null,
                replySnippet = null,
                updatedAtMs = 3_000L,
                allowedByDevicePolicy = true
            )
        )
        assertNull(repo.getDraft(chatId))
    }

    @Test
    fun transferBootstrapArchive_roundTripsArchiveSettingsAndBlockedPeerIds() {
        val archive = TransferBootstrapArchive(
            version = 2,
            bundle = LinkedDeviceBundle(
                publicId = "aa".repeat(32),
                masterVkHex = "bb".repeat(32),
                pqMasterVkHex = null,
                mldsaVkBase64 = null,
                handle = "alice",
                nickname = "Alice",
                deviceIdHex = "cc".repeat(16),
                deviceSeedHex = "dd".repeat(32),
                avatarUri = null
            ),
            displayName = "Alice",
            bio = "Privacy first",
            birthday = "",
            keepChatsArchived = true,
            autoArchiveUnknown = true,
            blockedPeerIds = listOf("ee".repeat(32), "ff".repeat(32))
        )

        val json = TransferArchiveSerializer.serializeBootstrap(archive)
        val decoded = TransferArchiveSerializer.deserializeBootstrap(json)

        assertTrue(decoded.keepChatsArchived)
        assertTrue(decoded.autoArchiveUnknown)
        assertEquals(listOf("ee".repeat(32), "ff".repeat(32)), decoded.blockedPeerIds)
    }
}
