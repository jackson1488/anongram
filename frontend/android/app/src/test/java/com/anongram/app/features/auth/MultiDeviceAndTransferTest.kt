package com.anongram.app.features.auth

import com.anongram.app.core.db.schema.chats.PersistedChatMeta
import com.anongram.app.features.auth.data.crypto.Bip39DictionaryRuEn
import com.anongram.app.features.auth.data.crypto.KeyGenerator
import com.anongram.app.features.auth.data.remote.ServerConfigStore
import com.anongram.app.features.auth.data.transfer.DeviceTransferArchive
import com.anongram.app.features.auth.data.transfer.MultiDeviceEnvelopeHelper
import com.anongram.app.features.auth.data.transfer.TransferChatBundle
import com.anongram.app.features.auth.data.transfer.TransferCipher
import com.anongram.app.features.auth.data.transfer.TransferContactEntry
import com.anongram.app.features.auth.domain.model.SeedLanguage
import com.anongram.app.features.auth.domain.repository.LinkedDeviceBundle
import com.anongram.app.features.chats.messages.domain.ChatMessage
import com.anongram.app.features.chats.messages.domain.MessageDirection
import com.anongram.app.features.chats.messages.domain.MessageStatus
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets

class MultiDeviceAndTransferTest {

    @Test
    fun multiDeviceEnvelopeUses1xCekAndExcludesRevokedDevices() {
        val masterKp = TransferCipher.generateEphemeralKeyPair()
        val linkedActiveKp = TransferCipher.generateEphemeralKeyPair()
        val linkedRevokedKp = TransferCipher.generateEphemeralKeyPair()

        val targets = listOf(
            MultiDeviceEnvelopeHelper.DeviceTarget("dev_master", masterKp.publicKeyB64, revoked = false),
            MultiDeviceEnvelopeHelper.DeviceTarget("dev_linked_active", linkedActiveKp.publicKeyB64, revoked = false),
            MultiDeviceEnvelopeHelper.DeviceTarget("dev_linked_revoked", linkedRevokedKp.publicKeyB64, revoked = true)
        )

        val secretMessage = "Zero-knowledge multi-device payload".toByteArray(StandardCharsets.UTF_8)
        val envelope = MultiDeviceEnvelopeHelper.encryptForActiveDevices(secretMessage, targets)

        assertEquals(2, envelope.wrappedKeys.size)
        assertTrue(envelope.wrappedKeys.none { it.deviceIdHex == "dev_linked_revoked" })

        val decryptedMaster = MultiDeviceEnvelopeHelper.decryptForDevice(
            envelope, "dev_master", masterKp.privateKeyB64
        )
        val decryptedLinked = MultiDeviceEnvelopeHelper.decryptForDevice(
            envelope, "dev_linked_active", linkedActiveKp.privateKeyB64
        )
        val decryptedRevoked = MultiDeviceEnvelopeHelper.decryptForDevice(
            envelope, "dev_linked_revoked", linkedRevokedKp.privateKeyB64
        )

        assertArrayEquals(secretMessage, decryptedMaster)
        assertArrayEquals(secretMessage, decryptedLinked)
        assertNull(decryptedRevoked)
    }

    @Test
    fun liteRecoveryTokenIsDeterministicAndSensitive() {
        val t1 = KeyGenerator.deriveLiteRecoveryTokenHex("SecretPass123", "4D9F88E1A7C2")
        val t2 = KeyGenerator.deriveLiteRecoveryTokenHex("SecretPass123", "4d9f88e1a7c2")
        val tWrongPass = KeyGenerator.deriveLiteRecoveryTokenHex("WrongPass123", "4d9f88e1a7c2")

        assertEquals(64, t1.length)
        assertEquals(t1, t2)
        assertNotEquals(t1, tWrongPass)
    }

    @Test
    fun serverConfigRotationVerifiesSignatureAndMonotonicVersion() {
        ServerConfigStore.resetForTesting()
        try {
            val phrase = Bip39DictionaryRuEn.generate24Words(SeedLanguage.EN, null)
            val identity = KeyGenerator.deriveIdentity("Operator", phrase)
            val vkBytes = KeyGenerator.hexToBytes(identity.masterVkHex)

            val endpointV1 = "https://relay2.anongram.kairat.engineer"
            val msgV1 = "anongram/endpoint-rotate/v1|1|$endpointV1".toByteArray(StandardCharsets.UTF_8)
            val sigV1 = KeyGenerator.signWithSeedPhrase(phrase, msgV1)

            val okRes = ServerConfigStore.applySignedEndpointRotation(
                newEndpoint = endpointV1,
                version = 1L,
                signaturePayload = sigV1,
                verifyingKey = vkBytes
            )
            assertTrue(okRes.isSuccess)
            assertEquals(endpointV1, ServerConfigStore.getApiBaseUrl())
            assertEquals("wss://relay2.anongram.kairat.engineer/ws", ServerConfigStore.getWsUrl())

            // Откат версии должен быть отклонён
            val rollbackRes = ServerConfigStore.applySignedEndpointRotation(
                newEndpoint = "https://evil.example.com",
                version = 1L,
                signaturePayload = sigV1,
                verifyingKey = vkBytes
            )
            assertTrue(rollbackRes.isFailure)

            // Подделанная подпись должна быть отклонена
            val badSig = sigV1.copyOf().apply { this[0] = (this[0].toInt() xor 0xFF).toByte() }
            val forgedRes = ServerConfigStore.applySignedEndpointRotation(
                newEndpoint = "https://relay3.anongram.kairat.engineer",
                version = 2L,
                signaturePayload = badSig,
                verifyingKey = vkBytes
            )
            assertTrue(forgedRes.isFailure)
        } finally {
            ServerConfigStore.resetForTesting()
        }
    }

    @Test
    fun deviceTransferArchiveAlwaysForcesForwardedFromToNull() {
        val archive = DeviceTransferArchive(
            bundle = LinkedDeviceBundle(
                publicId = "4d9f88e1a7c2",
                masterVkHex = "a".repeat(64),
                handle = "alice",
                nickname = "Alice",
                deviceIdHex = "dev123",
                deviceSeedHex = "b".repeat(64)
            ),
            displayName = "Alice",
            bio = "Privacy first",
            birthday = "",
            contacts = listOf(
                TransferContactEntry("bob_01", "Bob", "bob", "", "c".repeat(64), false)
            ),
            chats = listOf(
                TransferChatBundle(
                    meta = PersistedChatMeta(
                        chatId = "chat_bob",
                        title = "Bob",
                        chatType = "direct",
                        fingerprint = "0x1234",
                        lastPreview = "Hello",
                        lastTs = 1000L,
                        unreadCount = 0,
                        isPinned = false,
                        isArchived = false,
                        mutedUntilMs = null
                    ),
                    messages = listOf(
                        ChatMessage(
                            id = "m1",
                            direction = MessageDirection.INCOMING,
                            text = "Forwarded secret",
                            epochMs = 1000L,
                            status = MessageStatus.READ,
                            forwardedFrom = "LeakedAuthorName"
                        )
                    )
                )
            )
        )

        val json = archive.toJsonString()
        val unpacked = DeviceTransferArchive.fromJsonString(json)
        val msg = unpacked.chats.first().messages.first()
        assertNotNull(msg)
        assertEquals("Forwarded secret", msg.text)
        assertNull(msg.forwardedFrom)
    }
}
