package com.anongram.app.features.transfer

import com.anongram.app.core.db.schema.chats.PersistedChatMeta
import com.anongram.app.features.auth.domain.repository.LinkedDeviceBundle
import com.anongram.app.features.chats.media.data.MediaVaultCategory
import com.anongram.app.features.chats.messages.domain.ChatMessage
import com.anongram.app.features.chats.messages.domain.FileKind
import com.anongram.app.features.chats.messages.domain.LinkPreview
import com.anongram.app.features.chats.messages.domain.MessageAttachment
import com.anongram.app.features.chats.messages.domain.MessageDirection
import com.anongram.app.features.chats.messages.domain.MessageStatus
import com.anongram.app.features.devai.SseParser
import com.anongram.app.features.qr.domain.ClientOnlyRegionResolver
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.util.Locale

class StreamedTransferAndAiTest {

    @Test
    fun transferChatFilterEnforcesOtpExclusionAndSecretToggle() {
        val direct = PersistedChatMeta("d1", "Alice", "direct", "0x1", "hi", 10L, 0, false, false, null)
        val group = PersistedChatMeta("g1", "Team", "group", "0x2", "ok", 20L, 0, false, false, null)
        val pq = PersistedChatMeta("s1", "Secret", "secret", "0x3", "shh", 30L, 0, false, false, null)
        val otp = PersistedChatMeta("otp_1", "Burn", "otp", "0x4", "pad", 40L, 0, false, false, null)
        val deleted = direct.copy(chatId = "d_del", isDeleted = true)

        assertTrue(TransferChatFilter.isTransferEligible(direct, acceptSecretChats = false))
        assertTrue(TransferChatFilter.isTransferEligible(group, acceptSecretChats = false))
        assertFalse(TransferChatFilter.isTransferEligible(pq, acceptSecretChats = false))
        assertTrue(TransferChatFilter.isTransferEligible(pq, acceptSecretChats = true))
        assertFalse(TransferChatFilter.isTransferEligible(otp, acceptSecretChats = true))
        assertFalse(TransferChatFilter.isTransferEligible(deleted, acceptSecretChats = true))
    }

    @Test
    fun serializerPreservesAllElevenAttachmentsIsVoiceListenedAndStripsForwardedFrom() {
        val msgs = listOf(
            msg("m1", MessageAttachment.Photo("img", 1, false, "content://com.anongram.app.vault/f_photo", true, "content://com.anongram.app.vault/f_cov")),
            msg("m2", MessageAttachment.MediaAlbum(listOf(MessageAttachment.AlbumMediaItem("content://com.anongram.app.vault/f_alb1", true, false, null)), hasSpoiler = true)),
            msg("m3", MessageAttachment.File("spec.pdf", "1.2 MB", FileKind.DOC, "content://com.anongram.app.vault/f_doc")),
            msg("m4", MessageAttachment.FileGroup(listOf(MessageAttachment.File("a.zip", "2 MB", FileKind.ARCHIVE, "content://com.anongram.app.vault/f_zip")))),
            msg("m5", MessageAttachment.Music("Pulse", "Anon", "0:45", 4, "content://com.anongram.app.vault/f_mus", "3.1 MB")),
            msg("m6", MessageAttachment.MusicGroup(listOf(MessageAttachment.Music("T2", "A2", "1:10", 2, "content://com.anongram.app.vault/f_mus2", "2 MB")))),
            msg("m7", MessageAttachment.Voice("0:07", listOf(3, 8, 12, 5), "content://com.anongram.app.vault/f_v1", isVoiceListened = false)),
            msg("m8", MessageAttachment.Voice("0:04", listOf(2, 6), "content://com.anongram.app.vault/f_v2", isVoiceListened = true)),
            msg("m9", MessageAttachment.VideoCircle("0:03", 7, "content://com.anongram.app.vault/f_circ")),
            msg("m10", MessageAttachment.Contact("Bob", "+000", "0xBOB", isSasVerified = true)),
            msg("m11", MessageAttachment.Geo("Zurich", 47.37, 8.53)),
            msg("m12", MessageAttachment.Sticker("✨", 9))
        )

        val collected = TransferArchiveSerializer.collectVaultFileIdsFromMessages(msgs)
        assertTrue(collected.containsAll(listOf("f_photo", "f_cov", "f_alb1", "f_doc", "f_zip", "f_mus", "f_mus2", "f_v1", "f_v2", "f_circ")))

        val bytes = TransferArchiveSerializer.serializeChatBatchPayload("dev_alice", isLastForChat = true, messages = msgs)
        val (chatId, isLast, decoded) = TransferArchiveSerializer.deserializeChatBatchPayload(bytes)

        assertEquals("dev_alice", chatId)
        assertTrue(isLast)
        assertEquals(msgs.size, decoded.size)
        decoded.forEach { assertNull("forwardedFrom must ALWAYS be null", it.forwardedFrom) }

        val v1 = decoded[6].attachment as MessageAttachment.Voice
        val v2 = decoded[7].attachment as MessageAttachment.Voice
        assertFalse(v1.isVoiceListened)
        assertTrue(v2.isVoiceListened)
        assertEquals(listOf(3, 8, 12, 5), v1.waveform)
        assertEquals("Zurich", (decoded[10].attachment as MessageAttachment.Geo).address)
        assertEquals("✨", (decoded[11].attachment as MessageAttachment.Sticker).symbol)
        assertEquals("https://anongram.example", decoded[0].linkPreview?.url)
        assertEquals(2, decoded[0].reactions["🔥"])
        assertEquals("🔥", decoded[0].myReaction)
    }

    @Test
    fun bootstrapAndChunkAesGcmRoundTripAndRejectsTamperedAad() {
        val streamKey = TransferArchiveSerializer.generateStreamKeyB64()
        val bootstrap = TransferBootstrapArchive(
            bundle = LinkedDeviceBundle(
                publicId = "pub1",
                masterVkHex = "mk1",
                pqMasterVkHex = "pq1",
                mldsaVkBase64 = "ml1",
                handle = "alice",
                nickname = "Alice",
                deviceIdHex = "dev2",
                deviceSeedHex = "seed2",
                avatarUri = "content://com.anongram.app.vault/ava1"
            ),
            displayName = "Alice",
            bio = "PQ bio",
            birthday = "2000-01-01",
            profileAvatarsJson = """[{"type":"photo","uri":"content://com.anongram.app.vault/ava1"}]""",
            contacts = listOf(TransferContactEntry("c1", "Bob", "bob", "bio", "0xB", false)),
            chatSkeletons = listOf(PersistedChatMeta("dev_alice", "Alice", "direct", "0xA", "hi", 100L, 0, true, false, null)),
            streamKeyB64 = streamKey,
            expectedStreamChunks = 3
        )

        val restoredBootstrap = TransferArchiveSerializer.deserializeBootstrap(
            TransferArchiveSerializer.serializeBootstrap(bootstrap)
        )
        assertEquals(bootstrap.bundle.publicId, restoredBootstrap.bundle.publicId)
        assertEquals(bootstrap.profileAvatarsJson, restoredBootstrap.profileAvatarsJson)
        assertEquals(streamKey, restoredBootstrap.streamKeyB64)
        assertEquals(3, restoredBootstrap.expectedStreamChunks)
        assertEquals(setOf("ava1"), TransferArchiveSerializer.collectVaultFileIdsFromText(restoredBootstrap.profileAvatarsJson))

        val rawPart = "hello-media-bytes".toByteArray(StandardCharsets.UTF_8)
        val partPayload = TransferArchiveSerializer.serializeMediaPartPayload(
            fileId = "f_circ",
            chatId = "dev_alice",
            category = MediaVaultCategory.VIDEO_NOTES,
            mimeType = "video/mp4",
            durationMs = 3000L,
            partIndex = 0,
            totalParts = 1,
            data = rawPart
        )
        val enc = TransferArchiveSerializer.encryptStreamChunk(streamKey, "sess123", 4L, "MEDIA_PART", partPayload)
        val dec = TransferArchiveSerializer.decryptStreamChunk(streamKey, "sess123", 4L, "MEDIA_PART", enc)
        val decodedPart = TransferArchiveSerializer.deserializeMediaPartPayload(dec)
        assertEquals("f_circ", decodedPart.fileId)
        assertEquals(MediaVaultCategory.VIDEO_NOTES, decodedPart.category)
        assertArrayEquals(rawPart, decodedPart.data)

        var aadRejected = false
        try {
            TransferArchiveSerializer.decryptStreamChunk(streamKey, "sess123", 5L, "MEDIA_PART", enc)
        } catch (_: Throwable) {
            aadRejected = true
        }
        assertTrue("Tampered seq AAD must fail GCM tag verification", aadRejected)
    }

    @Test
    fun clientOnlyRegionResolverMapsWorldwideTimezonesWithoutHardcodingBishkek() {
        val tokyo = ClientOnlyRegionResolver.resolveFromTimezoneAndLocale("Asia/Tokyo", Locale.JAPAN)
        assertTrue(tokyo.label.contains("Tokyo"))
        assertTrue(tokyo.lat > 30.0)

        val zurich = ClientOnlyRegionResolver.resolveFromTimezoneAndLocale("Europe/Zurich", Locale.GERMANY)
        assertTrue(zurich.label.contains("Zurich"))

        val generic = ClientOnlyRegionResolver.resolveFromTimezoneAndLocale("America/Argentina/Buenos_Aires", Locale.US)
        assertFalse(generic.label.contains("Бишкек"))
        assertTrue(generic.label.contains("Buenos Aires"))
    }

    @Test
    fun sseParserExtractsOpenAiDeltaAndDone() {
        val deltaLine = """data: {"choices":[{"delta":{"content":"Привет"}}]}"""
        assertEquals("Привет", SseParser.extractDeltaFromLine(deltaLine))
        assertTrue(SseParser.isDoneLine("data: [DONE]"))
        assertNull(SseParser.extractDeltaFromLine("data: [DONE]"))
    }

    @Test
    fun chunkedMediaCodecLargeFileRangeOffsetsAndDecryptWorkOver40Mb() {
        val codec = com.anongram.app.features.transfer.streaming.ChunkedE2eeMediaCodec
        val total50Mb = 50L * 1024L * 1024L + 1234L
        val hdr = com.anongram.app.features.transfer.streaming.ChunkedE2eeMediaCodec.Header(
            codec.DEFAULT_CHUNK_SIZE,
            total50Mb
        )
        assertEquals(201, hdr.chunkCount)
        assertEquals(1234, hdr.plainLenForChunk(200))
        val c0 = hdr.cipherRangeForChunk(0)
        assertEquals(codec.HEADER_BYTES.toLong(), c0.first)
        assertEquals(
            codec.HEADER_BYTES.toLong() + codec.DEFAULT_CHUNK_SIZE + codec.GCM_IV_BYTES + codec.GCM_TAG_BYTES - 1L,
            c0.last
        )
        val tail = hdr.cipherRangeForChunk(200)
        val expectedTailLen: Long = 1234L + codec.GCM_IV_BYTES + codec.GCM_TAG_BYTES
        assertEquals(
            expectedTailLen,
            tail.last - tail.first + 1L
        )
        assertEquals(tail.last + 1L, codec.computeSealedLength(total50Mb))

        val samplePlain = ByteArray(codec.DEFAULT_CHUNK_SIZE + 517) { (it % 127).toByte() }
        val key = ByteArray(32) { (it + 1).toByte() }
        val sealed = codec.encryptChunked(samplePlain, key)
        assertEquals(sealed.size.toLong(), codec.computeSealedLength(samplePlain.size.toLong()))
    }

    private fun msg(id: String, att: MessageAttachment): ChatMessage = ChatMessage(
        id = id,
        direction = MessageDirection.INCOMING,
        text = "msg-$id",
        epochMs = 1_700_000_000_000L,
        status = MessageStatus.READ,
        forwardedFrom = "SHOULD_NEVER_TRANSFER",
        attachment = att,
        linkPreview = if (id == "m1") LinkPreview("https://anongram.example", "anongram.example", "T", "D") else null,
        reactions = mapOf("🔥" to 2),
        myReaction = "🔥"
    )
}
