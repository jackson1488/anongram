package com.anongram.app.features.qr

import com.anongram.app.features.devai.DevMediaTestGenerator
import com.anongram.app.features.qr.domain.QrScanPayload
import com.anongram.app.features.qr.domain.UniversalQrRouter
import com.anongram.app.features.settings.devices.i18n.AUTO_TERMINATE_OPTIONS
import com.anongram.app.features.settings.devices.i18n.closestTtlOption
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UniversalQrAndDevicesUnitTest {

    @Test
    fun universalQrParsesDeviceLinkUri() {
        val raw = "anongram://link?sid=abcdef1234567890abcdef1234567890&fp=0011223344556677"
        val parsed = UniversalQrRouter.parse(raw)
        assertTrue(parsed is QrScanPayload.DeviceLink)
        val link = (parsed as QrScanPayload.DeviceLink).parsed
        assertEquals("abcdef1234567890abcdef1234567890", link.sessionId)
        assertEquals("0011223344556677", link.fingerprintHex)
    }

    @Test
    fun universalQrParsesContactUriAndHandle() {
        val rawUri = "anongram://user?id=aabbccddeeff00112233445566778899&handle=kairat&name=Kairat&bio=Crypto%20Dev"
        val parsed = UniversalQrRouter.parse(rawUri)
        assertTrue(parsed is QrScanPayload.ContactUser)
        val user = parsed as QrScanPayload.ContactUser
        assertEquals("aabbccddeeff00112233445566778899", user.publicIdHex)
        assertEquals("kairat", user.handle)
        assertEquals("Kairat", user.displayName)
        assertEquals("Crypto Dev", user.bio)

        val parsedHandle = UniversalQrRouter.parse("@anongram_test")
        assertTrue(parsedHandle is QrScanPayload.ContactUser)
        assertEquals("@anongram_test", (parsedHandle as QrScanPayload.ContactUser).handle)

        val pkOnly = UniversalQrRouter.buildUserQrPayload("A1B2C3D4E5F600112233445566778899", handle = null, slot10s = 123L)
        assertTrue(pkOnly.startsWith("anongram://user?pk=a1b2c3d4e5f600112233445566778899"))
        assertFalse(pkOnly.contains("handle="))
        val parsedPkOnly = UniversalQrRouter.parse(pkOnly) as QrScanPayload.ContactUser
        assertEquals("a1b2c3d4e5f600112233445566778899", parsedPkOnly.publicIdHex)
        assertEquals(null, parsedPkOnly.handle)
    }

    @Test
    fun autoTerminateWheelContainsAll15RequiredIntervals() {
        assertEquals(15, AUTO_TERMINATE_OPTIONS.size)
        assertEquals("1 день", AUTO_TERMINATE_OPTIONS.first().labelRu)
        assertEquals("1 год ровно", AUTO_TERMINATE_OPTIONS.last().labelRu)
        assertEquals("6 месяцев", closestTtlOption(15_552_000L).labelRu)
        assertEquals("1 год ровно", closestTtlOption(365L * 86400L).labelRu)
        assertEquals("6 months", closestTtlOption(180L * 86400L).labelEn)
        assertEquals("1 year exact", closestTtlOption(31_536_000L).labelEn)
        // Ближайшее округление между 6 мес (180д) и 8 мес (240д) и 1 год (365д)
        assertEquals(180L * 86400L, closestTtlOption(185L * 86400L).seconds)
        assertEquals(365L * 86400L, closestTtlOption(350L * 86400L).seconds)
    }

    @Test
    fun userQrPayloadPreservesAndParsesAvatarSpec() {
        val uri = UniversalQrRouter.buildUserQrPayload(
            publicKeyHex = "aabbccddeeff00112233445566778899",
            handle = "kairat",
            slot10s = 42L,
            avatarSpec = "emoji|🦊|4284664058|4281036761"
        )
        val parsed = UniversalQrRouter.parse(uri) as QrScanPayload.ContactUser
        assertEquals("aabbccddeeff00112233445566778899", parsed.publicIdHex)
        assertEquals("kairat", parsed.handle)
        assertEquals("emoji|🦊|4284664058|4281036761", parsed.avatarSpec)
    }

    @Test
    fun devMediaCommandDetectorRecognizesMediaRequests() {
        assertTrue(DevMediaTestGenerator.isMediaCommand("скинь 10 фото"))
        assertTrue(DevMediaTestGenerator.isMediaCommand("скинь 100 фото рандомных"))
        assertTrue(DevMediaTestGenerator.isMediaCommand("пришли видео"))
        assertTrue(DevMediaTestGenerator.isMediaCommand("отправь кружок"))
        assertTrue(DevMediaTestGenerator.isMediaCommand("скинь голосовое"))
        assertTrue(DevMediaTestGenerator.isMediaCommand("скинь гео"))
        assertFalse(DevMediaTestGenerator.isMediaCommand("Привет, как дела?"))
    }

    @Test
    fun parseContactAvatarSpecSupportsImgAndEmoji() {
        val emoji = com.anongram.app.features.profile.avatar.ProfileAvatarStore
            .parseContactAvatarSpec("emoji|🦊|4284664058|4281036761")
        assertTrue(emoji is com.anongram.app.features.profile.avatar.ProfileAvatar.Emoji)

        val img = com.anongram.app.features.profile.avatar.ProfileAvatarStore
            .parseContactAvatarSpec("img|dGVzdF9hdmF0YXI=")
        assertTrue(img is com.anongram.app.features.profile.avatar.ProfileAvatar.Photo)
        assertEquals(
            "img|dGVzdF9hdmF0YXI=",
            (img as com.anongram.app.features.profile.avatar.ProfileAvatar.Photo).uriString
        )
    }

    @Test
    fun chunkedE2eeCodecEncryptsAndRandomAccessDecryptsChunks() {
        val key = ByteArray(32) { (it * 7 + 3).toByte() }
        val plain = ByteArray(700_000) { (it % 251).toByte() }
        val sealed = com.anongram.app.features.transfer.streaming.ChunkedE2eeMediaCodec
            .encryptChunked(plain, key, chunkSize = 256 * 1024)
        val hdr = com.anongram.app.features.transfer.streaming.ChunkedE2eeMediaCodec
            .parseHeader(sealed)!!
        assertEquals(3, hdr.chunkCount)
        assertEquals(700_000L, hdr.plainTotalLen)

        // Random-access decrypt last chunk (simulating seeking to end of long video)
        val lastRange = hdr.cipherRangeForChunk(2)
        val lastCipher = sealed.copyOfRange(lastRange.first.toInt(), (lastRange.last + 1L).toInt())
        val lastPlain = com.anongram.app.features.transfer.streaming.ChunkedE2eeMediaCodec
            .decryptSingleChunk(lastCipher, key, 2)!!
        assertEquals(700_000 - 2 * 256 * 1024, lastPlain.size)
        assertTrue(lastPlain.contentEquals(plain.copyOfRange(2 * 256 * 1024, 700_000)))

        // Full decrypt roundtrip
        val full = com.anongram.app.features.transfer.streaming.ChunkedE2eeMediaCodec
            .decryptAny(sealed, key)!!
        assertTrue(full.contentEquals(plain))
    }

    @Test
    fun nearbyBtQrPayloadParsesBtFieldsAndVerifiesOfflineSignature() {
        val seedBytes = ByteArray(32) { (it + 11).toByte() }
        val seedHex = seedBytes.joinToString("") { "%02x".format(it) }
        val vkHex = com.anongram.app.features.auth.data.crypto.KeyGenerator
            .deriveEd25519PublicKey(seedBytes)
            .joinToString("") { "%02x".format(it) }

        val uri = UniversalQrRouter.buildNearbyBtQrPayload(
            publicKeyHex = "aabbccddeeff00112233445566778899",
            beaconCode = "A9F3B2",
            btMacHint = "AA:BB:CC:DD:EE:FF",
            wifiIp4 = "192.168.1.42",
            wifiPort = 48123,
            handle = "alice_offline",
            slot10s = 100L,
            displayName = "Alice",
            masterVkHex = vkHex,
            offlineSignSeedHex = seedHex,
            respectLocalPrivacy = false
        )

        val parsed = UniversalQrRouter.parse(uri)
        assertTrue(parsed is QrScanPayload.NearbyBtOffer)
        val offer = parsed as QrScanPayload.NearbyBtOffer
        assertEquals("A9F3B2", offer.beaconCode)
        assertEquals("AA:BB:CC:DD:EE:FF", offer.btMac)
        assertEquals("192.168.1.42", offer.wifiIp4)
        assertEquals(48123, offer.wifiPort)
        assertEquals("aabbccddeeff00112233445566778899", offer.contactUser.publicIdHex)
        assertEquals("alice_offline", offer.contactUser.handle)
        assertTrue(UniversalQrRouter.verifyOfflineQrPayloadSignature(offer.contactUser))
    }

    @Test
    fun devModeDefaultsKeepInternetOnAndPasscodeUnchanged() {
        val st = com.anongram.app.features.settings.dev.data.DevModeState()
        assertTrue(st.enabled)
        assertTrue(st.networkEnabled)
        assertFalse(st.passcodeRemovedInDev)
    }
}
