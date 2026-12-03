package com.anongram.app.features.transfer

import com.anongram.app.features.auth.data.crypto.KeyGenerator
import com.anongram.app.features.auth.data.wipe.AccountWipeManager
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files

class WsSyncAndWipeTest {

    @Test
    fun ed25519ToX25519MatchesRfc7748AndPublicKeyMap() {
        // RFC 7748 Section 5.2 Test Vector #1
        val rfcScalar = KeyGenerator.hexToBytes(
            "a546e36bf0527c9d3b16154b82465edd62144c0ac1fc5a18506a2244ba449ac4"
        )
        val rfcU = KeyGenerator.hexToBytes(
            "e6db6867583030db3594c1a424b15f7c726624ec26b3353b10a903a6d0ab1c4c"
        )
        val expectedShared = KeyGenerator.hexToBytes(
            "c3da55379de9c6908e94ea4df28d084f32eccf03491c71f754b4075577a28552"
        )
        assertArrayEquals(expectedShared, Ed25519ToX25519.x25519ScalarMult(rfcScalar, rfcU))

        // Бирациональное отображение Ed25519 -> X25519 совпадает с Montgomery умножением базовой точки
        val seed = ByteArray(32) { (it + 11).toByte() }
        val edPub = KeyGenerator.deriveEd25519PublicKey(seed)
        val mappedXPub = Ed25519ToX25519.ed25519PublicKeyToX25519(edPub)
        assertNotNull(mappedXPub)
        val xSk = Ed25519ToX25519.ed25519SeedToX25519PrivateKey(seed)
        val derivedXPub = Ed25519ToX25519.x25519PublicKeyFromPrivate(xSk)
        assertArrayEquals(derivedXPub, mappedXPub)
    }

    @Test
    fun multiDeviceWsCipherRoundTripAndAadAndDeviceIsolation() {
        val dev1Seed = ByteArray(32) { (it * 3 + 1).toByte() }
        val dev1Pub = KeyGenerator.deriveEd25519PublicKey(dev1Seed)
        val dev2Seed = ByteArray(32) { (it * 5 + 7).toByte() }
        val dev2Pub = KeyGenerator.deriveEd25519PublicKey(dev2Seed)
        val revokedSeed = ByteArray(32) { (it * 7 + 9).toByte() }

        val aad = "anongram/md-sync/v1|pub1234".toByteArray(StandardCharsets.UTF_8)
        val secretPayload = "Избранное: фото и сообщение".toByteArray(StandardCharsets.UTF_8)

        val sealed = MultiDeviceWsCipher.sealForDevices(
            plaintext = secretPayload,
            aad = aad,
            targets = listOf(
                "dev_001" to dev1Pub,
                "dev_002" to dev2Pub
            )
        )
        assertNotNull(sealed)
        assertEquals(2, sealed!!.wraps.size)

        val wrap1 = sealed.wraps.first { it.targetDeviceId == "dev_001" }
        val wrap2 = sealed.wraps.first { it.targetDeviceId == "dev_002" }

        assertArrayEquals(
            secretPayload,
            MultiDeviceWsCipher.openForDevice("dev_001", dev1Seed, wrap1.wrappedCekB64, sealed.ciphertextB64, aad)
        )
        assertArrayEquals(
            secretPayload,
            MultiDeviceWsCipher.openForDevice("dev_002", dev2Seed, wrap2.wrappedCekB64, sealed.ciphertextB64, aad)
        )

        // Защита от подмены deviceId, ключа и AAD
        assertNull(
            MultiDeviceWsCipher.openForDevice("dev_002", dev2Seed, wrap1.wrappedCekB64, sealed.ciphertextB64, aad)
        )
        assertNull(
            MultiDeviceWsCipher.openForDevice("dev_001", revokedSeed, wrap1.wrappedCekB64, sealed.ciphertextB64, aad)
        )
        assertNull(
            MultiDeviceWsCipher.openForDevice(
                "dev_001",
                dev1Seed,
                wrap1.wrappedCekB64,
                sealed.ciphertextB64,
                "tampered-aad".toByteArray(StandardCharsets.UTF_8)
            )
        )
    }

    @Test
    fun forensicShredRemovesFilesAndDirectoriesWithoutTraces() {
        val tempRoot = Files.createTempDirectory("anongram_shred_test").toFile()
        try {
            val dbFile = File(tempRoot, "anongram.db")
            dbFile.writeBytes("SQLCipher_Header_Sensitive_Data_123456".toByteArray(StandardCharsets.UTF_8))
            val mediaDir = File(tempRoot, "media_enc/photo/0").apply { mkdirs() }
            val mediaFile = File(mediaDir, "vault_item_99.enc")
            mediaFile.writeBytes(ByteArray(24 * 1024) { (it % 251).toByte() })

            AccountWipeManager.shredFile(dbFile)
            assertFalse("DB file must not exist after shredFile", dbFile.exists())

            AccountWipeManager.shredDirectoryContents(File(tempRoot, "media_enc"), removeDirItself = true)
            assertFalse("media_enc must not exist after recursive shred", File(tempRoot, "media_enc").exists())
            assertTrue("No temporary files may remain in tempRoot", tempRoot.listFiles().isNullOrEmpty())
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun wsFrameCodecRfc6455AcceptAndMaskingRoundTrip() {
        // RFC 6455 Section 1.3 handshake accept test vector
        assertEquals(
            "s3pPLMBiTxaQ9kYGzzhZRbK+xOo=",
            WsFrameCodec.computeAcceptKey("dGhlIHNhbXBsZSBub25jZQ==")
        )

        val shortMsg = "{\"type\":\"auth_init\"}".toByteArray(StandardCharsets.UTF_8)
        val mediumMsg = ByteArray(4096) { (it and 0x7F).toByte() }

        val out = ByteArrayOutputStream()
        WsFrameCodec.writeFrame(out, WsFrameCodec.OP_TEXT, shortMsg, masked = true)
        WsFrameCodec.writeFrame(out, WsFrameCodec.OP_TEXT, mediumMsg, masked = false)

        val input = ByteArrayInputStream(out.toByteArray())
        val f1 = WsFrameCodec.readFrame(input)
        val f2 = WsFrameCodec.readFrame(input)

        assertNotNull(f1)
        assertEquals(WsFrameCodec.OP_TEXT, f1!!.opcode)
        assertArrayEquals(shortMsg, f1.payload)

        assertNotNull(f2)
        assertEquals(WsFrameCodec.OP_TEXT, f2!!.opcode)
        assertArrayEquals(mediumMsg, f2.payload)
    }

    @Test
    fun devModeDefaultsAvoidDeprecatedBrokenModelsAndNullHandlesParseCleanly() {
        val defaults = com.anongram.app.features.settings.dev.data.DevModeState()
        assertFalse(defaults.aliceModel in com.anongram.app.features.settings.dev.data.DevModeState.DEPRECATED_MODELS)
        assertFalse(defaults.bobModel in com.anongram.app.features.settings.dev.data.DevModeState.DEPRECATED_MODELS)
        assertFalse(defaults.groupModel in com.anongram.app.features.settings.dev.data.DevModeState.DEPRECATED_MODELS)
        assertEquals("DeepSeek-V4-Flash", defaults.aliceModel)
        assertEquals("qwen3.8-flash", defaults.bobModel)

        val uri = com.anongram.app.features.qr.domain.UniversalQrRouter.buildUserQrPayload(
            publicKeyHex = "a1b2c3d4e5f607081122334455667788",
            handle = null,
            slot10s = 100L
        )
        assertFalse("QR payload must never contain null string", uri.contains("null"))
        val parsed = com.anongram.app.features.qr.domain.UniversalQrRouter.parse(uri)
        assertTrue(parsed is com.anongram.app.features.qr.domain.QrScanPayload.ContactUser)
        val userPayload = parsed as com.anongram.app.features.qr.domain.QrScanPayload.ContactUser
        assertEquals("a1b2c3d4e5f607081122334455667788", userPayload.publicIdHex)
        assertNull(userPayload.handle)
    }
}
