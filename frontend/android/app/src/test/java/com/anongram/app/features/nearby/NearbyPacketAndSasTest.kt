package com.anongram.app.features.nearby

import com.anongram.app.features.auth.data.crypto.KeyGenerator
import com.anongram.app.features.nearby.domain.NearbyContactPacket
import com.anongram.app.features.qr.domain.MitmStatus
import com.anongram.app.features.qr.domain.QrScanPayload
import com.anongram.app.features.qr.domain.UniversalQrRouter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NearbyPacketAndSasTest {

    @Test
    fun packetRoundTripStripsPlaceholderHandleAndPreservesPk() {
        val pkt = NearbyContactPacket(
            sessionNonce = "0011223344556677",
            pkHex = "AABBCCDDEEFF00112233445566778899",
            displayName = "Alice",
            handle = "@ANONGRAM"
        )
        val parsed = NearbyContactPacket.parseJsonOrNull(pkt.toJsonLine())!!
        assertEquals("aabbccddeeff00112233445566778899", parsed.pkHex)
        assertEquals("0011223344556677", parsed.sessionNonce)
        assertNull(parsed.handle)

        val profile = parsed.toVerifiedProfile()
        assertEquals("aabbccddeeff00112233445566778899", profile.publicIdHex)
        assertEquals(MitmStatus.UNVERIFIED_OFFLINE, profile.mitmStatus)
    }

    @Test
    fun sasCodeIsSymmetricAndChangesOnTamper() {
        val sasAB = NearbyContactPacket.computeSasCode(
            localNonce = "aaaa1111",
            localPkHex = "1111222233334444",
            remoteNonce = "bbbb2222",
            remotePkHex = "9999888877776666"
        )
        val sasBA = NearbyContactPacket.computeSasCode(
            localNonce = "bbbb2222",
            localPkHex = "9999888877776666",
            remoteNonce = "aaaa1111",
            remotePkHex = "1111222233334444"
        )
        assertEquals(4, sasAB.length)
        assertEquals(sasAB, sasBA)

        val tampered = NearbyContactPacket.computeSasCode(
            localNonce = "aaaa1111",
            localPkHex = "1111222233334444",
            remoteNonce = "bbbb2222",
            remotePkHex = "9999888877776665"
        )
        assertNotEquals(sasAB, tampered)
    }

    @Test
    fun chunkedAvatarPacketRoundTripAndAnonFallbackWork() {
        val fakeAvatar = "img|" + "B".repeat(2400)
        val pkt = NearbyContactPacket(
            sessionNonce = "1122334455667788",
            pkHex = "00112233445566778899aabbccddeeff",
            masterVkHex = "ffeeddccbbaa99887766554433221100",
            displayName = "",
            handle = null,
            bio = "Offline bio",
            avatarSpec = fakeAvatar
        )
        val json = pkt.toJsonLine()
        val chunks = NearbyContactPacket.splitChunks(json, maxChunkChars = 350)
        assertTrue(chunks.size > 4)
        val reassembled = chunks.joinToString("") { frame ->
            frame.split("|", limit = 4)[3]
        }
        val parsed = NearbyContactPacket.parseJsonOrNull(reassembled)!!
        assertEquals(fakeAvatar, parsed.avatarSpec)
        assertEquals("ffeeddccbbaa99887766554433221100", parsed.masterVkHex)

        val anonProfileRu = parsed.toVerifiedProfile(isRu = true)
        assertEquals("Анон", anonProfileRu.displayName)
        val anonProfileEn = parsed.toVerifiedProfile(isRu = false)
        assertEquals("Anon", anonProfileEn.displayName)

        assertTrue(NearbyContactPacket.isPreferredInitiator("00AA11", "FFBB22"))
        assertFalse(NearbyContactPacket.isPreferredInitiator("FFBB22", "00AA11"))
    }

    @Test
    fun offlineQrPayloadSignatureVerifiesLocallyAndRejectsTampering() {
        val seed = ByteArray(32) { (it + 7).toByte() }
        val pub = KeyGenerator.deriveEd25519PublicKey(seed)
        val seedHex = seed.joinToString("") { "%02x".format(it) }
        val vkHex = pub.joinToString("") { "%02x".format(it) }
        val pkHex = "a1b2c3d4e5f60718293a4b5c6d7e8f90"

        val qrUri = UniversalQrRouter.buildUserQrPayload(
            publicKeyHex = pkHex,
            handle = "@offline_user",
            slot10s = 123456L,
            avatarSpec = "emoji|🦊|111|222",
            displayName = "Alex",
            masterVkHex = vkHex,
            bio = "Hello offline",
            offlineSignSeedHex = seedHex,
            respectLocalPrivacy = false
        )

        val parsed = UniversalQrRouter.parse(qrUri) as QrScanPayload.ContactUser
        assertEquals(vkHex, parsed.masterVkHex)
        assertEquals("Alex", parsed.displayName)
        assertEquals("Hello offline", parsed.bio)
        assertTrue(UniversalQrRouter.verifyOfflineQrPayloadSignature(parsed))

        val tampered = parsed.copy(displayName = "Mallory")
        assertFalse(UniversalQrRouter.verifyOfflineQrPayloadSignature(tampered))
    }

    @Test
    fun signedNearbyPacketVerifiesRealKeyAndDetectsForgedPublicKey() {
        val seed = ByteArray(32) { (it * 3 + 5).toByte() }
        val pub = KeyGenerator.deriveEd25519PublicKey(seed)
        val seedHex = seed.joinToString("") { "%02x".format(it) }
        val vkHex = pub.joinToString("") { "%02x".format(it) }
        val pkHex = "1234567890abcdef1234567890abcdef"
        val nonce = "cafebabe11223344"

        val sig = NearbyContactPacket.computePacketSignature(
            seedHex = seedHex,
            sessionNonce = nonce,
            pkHex = pkHex,
            masterVkHex = vkHex,
            handle = "@kairat",
            displayName = "Kairat"
        )
        assertTrue(sig.length == 128)

        val pkt = NearbyContactPacket(
            sessionNonce = nonce,
            pkHex = pkHex,
            masterVkHex = vkHex,
            displayName = "Kairat",
            handle = "@kairat",
            bio = "Full biography text longer than ninety-nine characters " + "x".repeat(120),
            birthday = "14.07.1999",
            sigHex = sig
        )
        val parsed = NearbyContactPacket.parseJsonOrNull(pkt.toJsonLine())!!
        assertTrue(parsed.verifyOfflineSignature())
        val verifiedProfile = parsed.toVerifiedProfile()
        assertEquals(MitmStatus.VERIFIED_OFFLINE, verifiedProfile.mitmStatus)
        assertEquals(pkt.bio, verifiedProfile.bio)
        assertEquals("14.07.1999", verifiedProfile.birthday)

        // Spoofed publicId / impersonation must yield MISMATCH
        val forged = parsed.copy(pkHex = "ffffffffffffffffffffffffffffffff")
        assertFalse(forged.verifyOfflineSignature())
        assertEquals(MitmStatus.MISMATCH, forged.toVerifiedProfile().mitmStatus)
    }

    @Test
    fun userQrPreservesFullBioAndBirthdayOffline() {
        val uri = UniversalQrRouter.buildUserQrPayload(
            publicKeyHex = "aabbccddeeff00112233445566778899",
            handle = "kairat",
            slot10s = 42L,
            displayName = "Kairat",
            bio = "Full offline bio " + "A".repeat(140),
            birthday = "25.12.2000",
            respectLocalPrivacy = false
        )
        val parsed = UniversalQrRouter.parse(uri) as QrScanPayload.ContactUser
        assertEquals("25.12.2000", parsed.birthday)
        assertTrue((parsed.bio?.length ?: 0) > 120)
    }

    @Test
    fun splitChunksRespectsMtu23AndUtf8CyrillicAndReassemblesLosslessly() {
        val pkt = NearbyContactPacket(
            sessionNonce = "abcdef123456",
            pkHex = "11223344556677889900aabbccddeeff",
            masterVkHex = "ffeeddccbbaa99887766554433221100",
            displayName = "Кайф Привет",
            bio = "Привет мир 👋🔥 длинное описание для проверки 20-байтного ATT MTU",
            birthday = "01.01.2001"
        )
        val json = pkt.toJsonLine()
        // For default BLE ATT MTU = 23, max ATT payload = 20 bytes -> dataBudget = 6 bytes
        val frames = NearbyContactPacket.splitChunks(json, maxChunkChars = 6)
        assertTrue(frames.size > 10)
        for (frame in frames) {
            assertTrue("Frame exceeded 20 bytes ATT limit: ${frame.toByteArray(Charsets.UTF_8).size}", frame.toByteArray(Charsets.UTF_8).size <= 20)
        }
        val reassembled = frames.joinToString("") { frame ->
            val parts = frame.split("|", limit = 4)
            assertEquals("AGF", parts[0])
            parts[3]
        }
        assertEquals(json, reassembled)
        val parsed = NearbyContactPacket.parseJsonOrNull(reassembled)!!
        assertEquals("Кайф Привет", parsed.displayName)
        assertEquals(pkt.bio, parsed.bio)
    }

    @Test
    fun splitChunksHandlesLargeAvatarPayloadBeyond256FramesAtMtu23() {
        val largeAvatar = "b64:" + "A".repeat(2600)
        val pkt = NearbyContactPacket(
            sessionNonce = "123456abcdef",
            pkHex = "11223344556677889900aabbccddeeff",
            masterVkHex = "ffeeddccbbaa99887766554433221100",
            displayName = "Большой Аватар",
            avatarSpec = largeAvatar
        )
        val json = pkt.toJsonLine()
        val frames = NearbyContactPacket.splitChunks(json, maxChunkChars = 6)
        assertTrue("Expected > 256 frames for large avatar at MTU 23, got ${frames.size}", frames.size > 256)
        assertTrue("Expected <= 4096 frames", frames.size <= 4096)
        for (frame in frames) {
            assertTrue("Frame exceeded 20 bytes ATT limit: ${frame.toByteArray(Charsets.UTF_8).size}", frame.toByteArray(Charsets.UTF_8).size <= 20)
        }
        val reassembled = frames.joinToString("") { it.split("|", limit = 4)[3] }
        assertEquals(json, reassembled)
    }
}
