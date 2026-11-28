package com.anongram.app.features.chats.media.data

import com.anongram.app.features.chats.messages.data.InMemoryChatMessagesRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class CacheAndRepositoryCleanupTest {

    @Test
    fun tempCacheSweeperDeletesExpiredShareAndTempFilesButKeepsFreshOnes() {
        val tempRoot = Files.createTempDirectory("anongram_cache_test").toFile()
        try {
            val now = 1_700_000_000_000L
            val shareDir = File(tempRoot, "shared_cache").apply { mkdirs() }

            val staleShare = File(shareDir, "old_export.mp4").apply {
                writeBytes(byteArrayOf(1, 2, 3))
                setLastModified(now - TempCacheSweeper.DEFAULT_SHARE_TTL_MS - 1_000L)
            }
            val freshShare = File(shareDir, "active_share.mp4").apply {
                writeBytes(byteArrayOf(4, 5, 6))
                setLastModified(now - 60_000L) // 1 min old (user may still have Share Sheet open)
            }

            val staleEdited = File(tempRoot, "edited_1234.jpg").apply {
                writeBytes(byteArrayOf(7, 8))
                setLastModified(now - TempCacheSweeper.DEFAULT_TEMP_TTL_MS - 5_000L)
            }
            val staleSendVid = File(tempRoot, "send_vid_abcd.mp4").apply {
                writeBytes(byteArrayOf(9, 10))
                setLastModified(now - TempCacheSweeper.DEFAULT_TEMP_TTL_MS - 5_000L)
            }
            val freshEdited = File(tempRoot, "edited_fresh.mp4").apply {
                writeBytes(byteArrayOf(11, 12))
                setLastModified(now - 30_000L)
            }
            val unrelatedCache = File(tempRoot, "link_preview_cache.json").apply {
                writeText("{}")
                setLastModified(now - TempCacheSweeper.DEFAULT_TEMP_TTL_MS - 99_000L)
            }

            val removedCount = TempCacheSweeper.sweepStaleCaches(tempRoot, nowMs = now)

            assertEquals(3, removedCount)
            assertFalse(staleShare.exists())
            assertFalse(staleEdited.exists())
            assertFalse(staleSendVid.exists())

            assertTrue(freshShare.exists())
            assertTrue(freshEdited.exists())
            assertTrue(unrelatedCache.exists())
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun repositoryAutoReplyAndLoadOlderIdsDoNotCollideAcrossRestarts() = runBlocking {
        val repoBeforeRestart = InMemoryChatMessagesRepository()
        val repoAfterRestart = InMemoryChatMessagesRepository()

        val firstReply = repoBeforeRestart.generateAutoReply("2")!!
        Thread.sleep(2)
        val secondReply = repoAfterRestart.generateAutoReply("2")!!

        assertNotEquals(firstReply.id, secondReply.id)
        assertTrue(firstReply.id.startsWith("reply_2_"))
        assertTrue(secondReply.id.startsWith("reply_2_"))

        val olderBatchA = repoBeforeRestart.loadOlder("2", System.currentTimeMillis())
        Thread.sleep(2)
        val olderBatchB = repoAfterRestart.loadOlder("2", System.currentTimeMillis())

        val allIds = (olderBatchA + olderBatchB).map { it.id }
        assertEquals(allIds.size, allIds.toSet().size)
    }

    @Test
    fun vaultUriExtractionParsesValidIdsAndIgnoresNonVaultUris() {
        val id = "69a62f12-37ed-42dd-9940-363160cdee5d"
        assertEquals(id, MediaVaultManager.extractFileId("${MediaVaultManager.VAULT_URI_PREFIX}$id"))
        assertEquals(id, MediaVaultManager.extractFileId("${MediaVaultManager.VAULT_URI_PREFIX}$id?ts=123"))
        assertNull(MediaVaultManager.extractFileId("file:///data/user/0/com.anongram.app/cache/send_vid_1.mp4"))
        assertNull(MediaVaultManager.extractFileId(""))
    }

    @Test
    fun searchableTextCoversVideoCaptionAndMediaMetadata() {
        val msg = com.anongram.app.features.chats.messages.domain.ChatMessage(
            id = "vid_1",
            direction = com.anongram.app.features.chats.messages.domain.MessageDirection.OUTGOING,
            text = "Обзор заката на Иссык-Куле",
            epochMs = 1_700_000_000_000L,
            attachment = com.anongram.app.features.chats.messages.domain.MessageAttachment.Photo(
                label = "sunset_clip.mp4",
                colorSeed = 1,
                isVideo = true,
                uri = "content://com.anongram.app.vault/abc-123"
            )
        )
        val indexed = com.anongram.app.core.db.schema.chats.ChatsDbDao.buildSearchableText(msg)
        assertTrue(indexed.contains("Обзор заката на Иссык-Куле"))
        assertTrue(indexed.contains("sunset_clip.mp4"))
    }

    @Test
    fun seekableAesCtrSourceReadsArbitraryUnalignedRangesIdenticallyToStream() {
        val plain = ByteArray(256 * 1024 + 13).also { java.security.SecureRandom().nextBytes(it) }
        val key = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
        val iv = ByteArray(16).also { java.security.SecureRandom().nextBytes(it) }

        val tempFile = Files.createTempFile("anongram_seek_ctr", ".enc").toFile()
        try {
            val encCipher = javax.crypto.Cipher.getInstance("AES/CTR/NoPadding").apply {
                init(
                    javax.crypto.Cipher.ENCRYPT_MODE,
                    javax.crypto.spec.SecretKeySpec(key, "AES"),
                    javax.crypto.spec.IvParameterSpec(iv)
                )
            }
            javax.crypto.CipherOutputStream(tempFile.outputStream(), encCipher).use { cos ->
                cos.write(plain)
            }

            SeekableAesCtrSource(tempFile, key, iv).use { source ->
                assertEquals(plain.size.toLong(), source.size)
                val probes = listOf(
                    plain.size - 100 to 100, // seek in tail (like MP4 moov atom)
                    65537 to 4099,           // unaligned multi-block read
                    17 to 31,                // offset inside 2nd block
                    1 to 15,                 // offset inside 1st block
                    0 to 512,                // head
                    plain.size - 5 to 64     // clamp past EOF
                )
                for ((offset, len) in probes) {
                    val buf = ByteArray(len)
                    val read = source.readAt(offset.toLong(), len, buf)
                    val expectedLen = minOf(len, plain.size - offset)
                    assertEquals(expectedLen, read)
                    org.junit.Assert.assertArrayEquals(
                        plain.copyOfRange(offset, offset + expectedLen),
                        buf.copyOfRange(0, read)
                    )
                }
            }
        } finally {
            tempFile.delete()
        }
    }
}
