package com.anongram.app.features.chats.direct

import com.anongram.app.core.db.schema.p2p.P2pDbDao
import com.anongram.app.features.chats.direct.p2p.DirectP2pTransport
import com.anongram.app.features.chats.direct.verification.SafetyNumberGenerator
import com.anongram.app.features.qr.domain.QrScanPayload
import com.anongram.app.features.qr.domain.UniversalQrRouter
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectVerificationAndPrivacyTest {

    @Test
    fun safetyNumberIsSymmetricAnd60Digits() {
        val a = "abcdef0123456789abcdef0123456789"
        val b = "99887766554433221100ffeeddccbbaa"

        val snAB = SafetyNumberGenerator.compute60Digits(a, b)
        val snBA = SafetyNumberGenerator.compute60Digits(b, a)

        assertEquals(60, snAB.length)
        assertTrue(snAB.all { it.isDigit() })
        assertEquals(snAB, snBA)

        val rows = SafetyNumberGenerator.formatRows(snAB)
        assertEquals(3, rows.size)
        assertTrue(rows.all { it.size == 4 && it.all { g -> g.length == 5 } })
    }

    @Test
    fun universalQrRouterParsesVerifyAndDirectP2p() {
        val sn = SafetyNumberGenerator.compute60Digits("aa11", "bb22")
        val verifyUri = SafetyNumberGenerator.buildVerifyQrUri("aa11", sn)
        val parsedVerify = UniversalQrRouter.parse(verifyUri)
        assertTrue(parsedVerify is QrScanPayload.EncryptionVerify)
        parsedVerify as QrScanPayload.EncryptionVerify
        assertEquals("aa11", parsedVerify.publicIdHex)
        assertEquals(sn, parsedVerify.safetyNumber60)

        val p2pUri = "anongram://direct-p2p?pk=deadbeef&ip=192.168.1.42&port=44123&tok=abc123"
        val parsedP2p = UniversalQrRouter.parse(p2pUri)
        assertTrue(parsedP2p is QrScanPayload.DirectP2pOffer)
        parsedP2p as QrScanPayload.DirectP2pOffer
        assertEquals("deadbeef", parsedP2p.publicIdHex)
        assertEquals("192.168.1.42", parsedP2p.host)
        assertEquals(44123, parsedP2p.port)
        assertEquals("abc123", parsedP2p.token)
    }

    @Test
    fun directP2pSharedKeyIsSymmetricAndChatIdIsolated() {
        val k1 = DirectP2pTransport.deriveSharedKey("dm_1122aabb", "3344ccdd")
        val k2 = DirectP2pTransport.deriveSharedKey("3344ccdd", "p2p_1122aabb")
        assertEquals(32, k1.size)
        assertArrayEquals(k1, k2)
        assertEquals("p2p_1122aabb", P2pDbDao.p2pChatIdForPeer("dm_1122AABB"))
    }
}
