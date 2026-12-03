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
}
