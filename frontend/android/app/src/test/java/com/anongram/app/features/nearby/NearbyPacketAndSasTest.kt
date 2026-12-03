package com.anongram.app.features.nearby

import com.anongram.app.features.nearby.domain.NearbyContactPacket
import com.anongram.app.features.qr.domain.MitmStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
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
        assertEquals(MitmStatus.VERIFIED, profile.mitmStatus)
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
}
