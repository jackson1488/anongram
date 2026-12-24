package com.anongram.app.features.transfer

import com.anongram.app.features.auth.domain.repository.LinkedDeviceBundle
import com.anongram.app.features.chats.messages.domain.ChatMessage
import com.anongram.app.features.chats.messages.domain.FileKind
import com.anongram.app.features.chats.messages.domain.MessageAttachment
import com.anongram.app.features.chats.messages.domain.MessageDirection
import com.anongram.app.features.chats.messages.domain.MessageStatus
import com.anongram.app.features.chats.user_profile.data.BlockedUsersStore
import com.anongram.app.features.chats.media.MediaUploadTracker
import com.anongram.app.features.chats.media.UploadPhase
import com.anongram.app.features.drafts.ChatDraftsRepository
import com.anongram.app.features.settings.data_storage.data.AutoDownloadSettings
import com.anongram.app.features.settings.devices.remote.domain.DeviceRemotePolicy
import com.anongram.app.features.transfer.streaming.ChunkedE2eeMediaCodec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.nio.file.Files

class MultiDeviceSyncExtensionsTest {

    @Test
    fun groupHistoryKeepsActorAvatarAndLocalizedEventButNotForwardSource() {
        val msg = ChatMessage("svc_1", MessageDirection.INCOMING, epochMs = 1000L,
            senderId = "owner", senderName = "Alex", senderAvatarUri = "img|aabb",
            isSystemEvent = true, serviceAction = "TITLE_CHANGED", serviceTargetName = "News",
            forwardedFrom = "private")
        val batch = TransferArchiveSerializer.serializeChatBatchPayload("group",true,listOf(msg))
        val restored = TransferArchiveSerializer.deserializeChatBatchPayload(batch).third.single()
        assertEquals(msg.copy(forwardedFrom = null),restored)
        val en = com.anongram.app.features.chats.group.i18n.GroupStringsEn
        val ru = com.anongram.app.features.chats.group.i18n.GroupStringsRu
        for (strings in listOf(en,ru)) {
            assertEquals(strings.serviceTitleChanged("Alex","News"),
                com.anongram.app.features.chats.group.i18n.groupServiceLabel(restored,null,strings))
            assertEquals(strings.serviceAvatarUpdated("Alex"),
                com.anongram.app.features.chats.group.i18n.groupServiceLabel(restored.copy(serviceAction="AVATAR_UPDATED"),null,strings))
        }
        assertNull(TransferArchiveSerializer.portableAvatar("content://local/file"))
    }

    @Test
    fun peerRoutingIdsNeverSubstituteForVerifiedHybridPrekey() {
        val ids = listOf("01".repeat(32), "02".repeat(32))
        for (prekey in listOf(null, ByteArray(32), ByteArray(1599), ByteArray(1601))) {
            assertNull(MultiDeviceWsCipher.sealForHybridTargets(
                byteArrayOf(1), byteArrayOf(2), ids.map { it to (prekey ?: ByteArray(0)) }
            ))
        }
    }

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
            blockedPeerIds = listOf("ee".repeat(32), "ff".repeat(32)),
            pinnedMessagesByChat = mapOf("dm_chat_1" to listOf("m1", "m2"))
        )

        val json = TransferArchiveSerializer.serializeBootstrap(archive)
        val decoded = TransferArchiveSerializer.deserializeBootstrap(json)

        assertTrue(decoded.keepChatsArchived)
        assertTrue(decoded.autoArchiveUnknown)
        assertEquals(listOf("ee".repeat(32), "ff".repeat(32)), decoded.blockedPeerIds)
        assertEquals(mapOf("dm_chat_1" to listOf("m1", "m2")), decoded.pinnedMessagesByChat)
    }

    @Test
    fun transferArchiveSerializer_preservesHdFlagOnSingleAndAlbumMedia() {
        val singleHd = ChatMessage(
            id = "m_hd_photo",
            direction = MessageDirection.OUTGOING,
            text = "",
            epochMs = 1000L,
            status = MessageStatus.SENT,
            attachment = MessageAttachment.Photo(
                label = "",
                colorSeed = 1,
                isVideo = true,
                uri = "vault://f1",
                isHd = true
            )
        )
        val albumMixed = ChatMessage(
            id = "m_hd_album",
            direction = MessageDirection.INCOMING,
            text = "",
            epochMs = 2000L,
            status = MessageStatus.READ,
            attachment = MessageAttachment.MediaAlbum(
                items = listOf(
                    MessageAttachment.AlbumMediaItem(uri = "vault://a1", isVideo = false, isHd = true),
                    MessageAttachment.AlbumMediaItem(uri = "vault://a2", isVideo = true, isHd = false)
                )
            )
        )

        val dSingle = TransferArchiveSerializer.deserializeMessage(TransferArchiveSerializer.serializeMessage(singleHd))!!
        val dAlbum = TransferArchiveSerializer.deserializeMessage(TransferArchiveSerializer.serializeMessage(albumMixed))!!

        val attSingle = dSingle.attachment as MessageAttachment.Photo
        assertTrue(attSingle.isVideo)
        assertTrue(attSingle.isHd)

        val attAlbum = dAlbum.attachment as MessageAttachment.MediaAlbum
        assertTrue(attAlbum.items[0].isHd)
        assertFalse(attAlbum.items[1].isHd)
    }

    @Test
    fun chunkedE2eeMediaCodec_streamsToFileAndSupportsRandomSeekBatchDecryption() {
        val chunkSize = 4096
        val plain = ByteArray(chunkSize * 4 + 517) { i -> ((i * 31) and 0xFF).toByte() }
        val key = ByteArray(32) { i -> (i + 1).toByte() }
        val tmp = Files.createTempFile("ag_chunk_test_", ".enc").toFile()
        try {
            val encLen = ChunkedE2eeMediaCodec.encryptStreamChunkedToFile(
                source = ByteArrayInputStream(plain),
                plainTotalLen = plain.size.toLong(),
                destFile = tmp,
                key32 = key,
                chunkSize = chunkSize
            )
            val allCipher = tmp.readBytes()
            assertEquals(encLen.toInt(), allCipher.size)

            val hdr = ChunkedE2eeMediaCodec.parseHeader(
                allCipher.copyOfRange(0, ChunkedE2eeMediaCodec.HEADER_BYTES)
            )!!
            assertEquals(chunkSize, hdr.chunkSize)
            assertEquals(plain.size.toLong(), hdr.plainTotalLen)
            assertEquals(5, hdr.chunkCount)

            // Random seek jump to chunks [3..4] (end of file) in a single contiguous Range slice
            val r3Start = hdr.cipherRangeForChunk(3).first.toInt()
            val r4End = hdr.cipherRangeForChunk(4).last.toInt()
            val batch = allCipher.copyOfRange(r3Start, r4End + 1)

            val len3 = hdr.plainLenForChunk(3) + ChunkedE2eeMediaCodec.GCM_IV_BYTES + ChunkedE2eeMediaCodec.GCM_TAG_BYTES
            val dec3 = ChunkedE2eeMediaCodec.decryptSingleChunk(batch.copyOfRange(0, len3), key, 3)!!
            val dec4 = ChunkedE2eeMediaCodec.decryptSingleChunk(batch.copyOfRange(len3, batch.size), key, 4)!!

            assertArrayEquals(plain.copyOfRange(chunkSize * 3, chunkSize * 4), dec3)
            assertArrayEquals(plain.copyOfRange(chunkSize * 4, plain.size), dec4)
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun chunkedE2eeMediaCodec_largeStreamDecryptAnyAndRejectsWrongKeyOrSwappedChunkAad() {
        val plain = ByteArray(ChunkedE2eeMediaCodec.DEFAULT_CHUNK_SIZE * 3 + 12_345) { i ->
            ((i * 73 + 19) and 0xFF).toByte()
        }
        val key = ByteArray(32) { i -> (0xA0 + i).toByte() }
        val wrongKey = ByteArray(32) { i -> (0x50 + i).toByte() }
        val tmp = Files.createTempFile("ag_chunk_big_", ".enc").toFile()
        try {
            val encLen = ChunkedE2eeMediaCodec.encryptStreamChunkedToFile(
                source = ByteArrayInputStream(plain),
                plainTotalLen = plain.size.toLong(),
                destFile = tmp,
                key32 = key
            )
            val sealed = tmp.readBytes()
            assertEquals(encLen.toInt(), sealed.size)

            // Full round-trip decryption
            val fullDecrypted = ChunkedE2eeMediaCodec.decryptAny(sealed, key)
            assertArrayEquals(plain, fullDecrypted)

            // Wrong key MUST fail authentication
            assertNull(ChunkedE2eeMediaCodec.decryptAny(sealed, wrongKey))

            // Chunk-index AAD binding: chunk 0 slice MUST NOT decrypt with chunkIndex = 1
            val hdr = ChunkedE2eeMediaCodec.parseHeader(
                sealed.copyOfRange(0, ChunkedE2eeMediaCodec.HEADER_BYTES)
            )!!
            val c0 = hdr.cipherRangeForChunk(0)
            val chunk0Slice = sealed.copyOfRange(c0.first.toInt(), c0.last.toInt() + 1)
            assertNull(ChunkedE2eeMediaCodec.decryptSingleChunk(chunk0Slice, key, 1))
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun transferArchiveSerializer_preservesVideoFileKindAndIsHdFlag() {
        val hdVideoFile = ChatMessage(
            id = "m_file_hd_vid",
            direction = MessageDirection.OUTGOING,
            text = "clip",
            epochMs = 4000L,
            status = MessageStatus.SENT,
            attachment = MessageAttachment.File(
                name = "clip.mp4",
                sizeLabel = "18.4 MB",
                kind = FileKind.VIDEO,
                uri = "vault://vid_file_1",
                isHd = true
            )
        )
        val decoded = TransferArchiveSerializer.deserializeMessage(
            TransferArchiveSerializer.serializeMessage(hdVideoFile)
        )!!
        val fileAtt = decoded.attachment as MessageAttachment.File
        assertEquals(FileKind.VIDEO, fileAtt.kind)
        assertTrue(fileAtt.isHd)
        assertEquals("clip.mp4", fileAtt.name)
    }

    @Test
    fun mediaUploadTracker_tracksPhasesAndCancelsJobsAndMessage() {
        val msgId = "msg_test_cancel_1"
        val uri = "content://media/video/1"
        val itemJob = kotlinx.coroutines.Job()
        val uploadJob = kotlinx.coroutines.Job()
        var itemCancelInvoked = false
        var msgCancelInvoked = false

        try {
            MediaUploadTracker.registerMessageCancelHandler(msgId) { msgCancelInvoked = true }
            MediaUploadTracker.register(
                messageId = msgId,
                uri = uri,
                totalBytes = 10_000L,
                job = itemJob,
                onCancel = { itemCancelInvoked = true }
            )
            MediaUploadTracker.attachUploadJob(msgId, uploadJob)
            assertTrue(MediaUploadTracker.hasActiveTasks())

            MediaUploadTracker.update(
                messageId = msgId,
                uri = uri,
                progress = 0.5f,
                processedBytes = 5_000L,
                totalBytes = 10_000L,
                phase = UploadPhase.COMPRESSING
            )
            val snapCompressing = MediaUploadTracker.summaryFlow.value
            assertTrue(snapCompressing.activeCount >= 1)
            assertFalse(snapCompressing.isUploadingPhase)

            MediaUploadTracker.updateUploadProgress(
                messageId = msgId,
                uri = uri,
                progress = 0.75f,
                processedBytes = 7_500L,
                totalBytes = 10_000L
            )
            val snapUploading = MediaUploadTracker.summaryFlow.value
            assertTrue(snapUploading.isUploadingPhase)
            assertEquals(86, snapUploading.progressPercent)

            MediaUploadTracker.cancelItem(msgId, uri)
            assertTrue(itemJob.isCancelled)
            assertTrue(uploadJob.isCancelled)
            assertTrue(itemCancelInvoked)
            assertTrue(msgCancelInvoked)
            assertTrue(MediaUploadTracker.isMessageCancelled(msgId))
            assertEquals(0, MediaUploadTracker.summaryFlow.value.activeCount)
        } finally {
            MediaUploadTracker.completeMessageUploads(msgId)
        }
    }

    @Test
    fun relayMediaTransferManager_cancelDownloadMarksFileCancelled() {
        val fileId = "test_dl_cancel_${System.nanoTime()}"
        assertFalse(RelayMediaTransferManager.isDownloadCancelled(fileId))
        RelayMediaTransferManager.cancelDownload(fileId)
        assertTrue(RelayMediaTransferManager.isDownloadCancelled(fileId))
    }

    @Test
    fun autoDownloadSettings_defaultsAllowLargeWifiVideosAndStreaming() {
        val defaults = AutoDownloadSettings()
        assertTrue(defaults.wifiEnabled)
        assertTrue(defaults.wifiPhotos)
        assertTrue(defaults.wifiVideos)
        assertTrue(defaults.wifiVoiceAndCircles)
        assertTrue(defaults.cellularVoiceAndCircles)
        assertTrue(defaults.streamingEnabled)
        assertTrue(defaults.wifiMaxSizeMb >= 512)
        val largeVideoBytes = 180L * 1024L * 1024L
        assertTrue(largeVideoBytes <= defaults.wifiMaxSizeMb.toLong() * 1024L * 1024L)
    }

    @Test
    fun mediaUploadTracker_transitionToVaultAttachmentPreservesActiveTracking() {
        val msgId = "msg_vault_trans_${System.nanoTime()}"
        val origUri = "content://media/external/video/99"
        val vaultedUri = "vault://f_trans_99"
        try {
            MediaUploadTracker.markMessageUploadingInitial(
                messageId = msgId,
                attachment = MessageAttachment.Photo(
                    label = "",
                    colorSeed = 1,
                    isVideo = true,
                    uri = origUri,
                    isHd = true
                ),
                defaultTotalBytes = 12_000L
            )
            MediaUploadTracker.transitionToVaultAttachment(
                messageId = msgId,
                vaultedAttachment = MessageAttachment.Photo(
                    label = "",
                    colorSeed = 1,
                    isVideo = true,
                    uri = vaultedUri,
                    isHd = true
                )
            )
            assertEquals(1, MediaUploadTracker.summaryFlow.value.activeCount)
            assertTrue(MediaUploadTracker.summaryFlow.value.isUploadingPhase)
            assertEquals(12_000L, MediaUploadTracker.summaryFlow.value.totalBytes)
            assertFalse(MediaUploadTracker.isMessageCancelled(msgId))
        } finally {
            MediaUploadTracker.completeMessageUploads(msgId)
        }
    }

    @Test
    fun mediaUploadTracker_transitionAndWaitingForNetworkKeepItemVisibleAndPauseService() {
        val msgId = "msg_wait_net_${System.nanoTime()}"
        val origUri = "content://media/external/video/200"
        val encUri = "file:///cache/compressed_200.mp4"
        try {
            MediaUploadTracker.markMessageUploadingInitial(
                messageId = msgId,
                attachment = MessageAttachment.Photo(
                    label = "",
                    colorSeed = 1,
                    isVideo = true,
                    uri = origUri,
                    isHd = true
                ),
                defaultTotalBytes = 250_000_000L,
                phase = UploadPhase.COMPRESSING
            )
            assertTrue(MediaUploadTracker.hasActiveTasks())

            MediaUploadTracker.transitionItemUri(
                messageId = msgId,
                fromUri = origUri,
                toUri = encUri,
                totalBytes = 180_000_000L,
                phase = UploadPhase.ENCRYPTING
            )
            assertTrue(MediaUploadTracker.hasActiveTasks())
            assertEquals(UploadPhase.ENCRYPTING, MediaUploadTracker.summaryFlow.value.primaryPhase)

            MediaUploadTracker.updateUploadProgress(msgId, encUri, 0.5f, 90_000_000L, 180_000_000L)
            MediaUploadTracker.markMessageWaitingForNetwork(msgId)
            assertFalse("Waiting-only tasks should pause foreground service", MediaUploadTracker.hasActiveTasks())
            assertFalse(MediaUploadTracker.isMessageCancelled(msgId))
        } finally {
            MediaUploadTracker.completeMessageUploads(msgId)
        }
    }

    @Test
    fun pendingMediaUploadStore_roundTripsStagedUploadRecords() {
        val sample = listOf(
            PendingMediaUploadStore.StagedUploadRecord(
                fileId = "file_big_video_1",
                messageId = "out_991",
                stagePath = "/data/user/0/com.anongram.app/files/media_enc/_upload_stage/file_big_video_1.agst",
                mediaKeyB64 = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
                plainTotalLen = 240_000_000L,
                sealedLen = 240_120_000L,
                uploadId = "up_sess_77",
                uploadToken = "tok_secret_77",
                uploadedBytes = 128_000_000L,
                expectedAcks = 2,
                categoryFolder = "video",
                mimeType = "video/mp4",
                durationMs = 45_000L,
                thumbB64 = "/9j/4AAQ"
            )
        )
        val encoded = PendingMediaUploadStore.encodeJson(sample)
        val decoded = PendingMediaUploadStore.parseJson(encoded)
        assertEquals(1, decoded.size)
        assertEquals("file_big_video_1", decoded[0].fileId)
        assertEquals("up_sess_77", decoded[0].uploadId)
        assertEquals(128_000_000L, decoded[0].uploadedBytes)
        assertEquals(240_120_000L, decoded[0].sealedLen)
    }
}
