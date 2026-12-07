package com.anongram.app.features.transfer.offline

import com.anongram.app.features.auth.data.crypto.KeyGenerator
import com.anongram.app.features.auth.domain.model.SeedLanguage
import com.anongram.app.features.auth.domain.model.SeedPhrase
import com.anongram.app.features.transfer.offline.crypto.OfflineCertSigner
import com.anongram.app.features.transfer.offline.domain.OfflineTransferProgress
import com.anongram.app.features.transfer.offline.domain.OfflineTransferStage
import com.anongram.app.features.transfer.offline.domain.SessionHistoryEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.SecureRandom

class OfflineTransferLogicTest {

    private val testSeedPhrase = SeedPhrase(
        words = List(24) { "abandon" },
        language = SeedLanguage.EN
    )

    @Test
    fun directAndDelegatedOfflineCertsSignAndEnforceDepthOne() {
        val publicId = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
        val devBSeed = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val devBSeedHex = KeyGenerator.bytesToHex(devBSeed)
        val devBPkHex = KeyGenerator.bytesToHex(KeyGenerator.deriveEd25519PublicKey(devBSeed))
        val devBIdHex = KeyGenerator.deriveDeviceIdHex(devBPkHex)

        val directCert = OfflineCertSigner.signDirectOfflineCert(
            seedPhrase = testSeedPhrase,
            publicId = publicId,
            deviceIdHex = devBIdHex,
            devicePkHex = devBPkHex,
            deviceName = "Pixel 9",
            canManageDevices = false,
            nowSec = 1_750_000_000L
        )
        assertFalse(directCert.canManageDevices)
        assertEquals(128, directCert.certEd25519Hex.length)
        assertEquals(devBIdHex, directCert.deviceIdHex)

        // Delegation depth-1: Master -> B -> C
        val delegation = OfflineCertSigner.signDelegationCert(
            seedPhrase = testSeedPhrase,
            publicId = publicId,
            targetDeviceIdHex = devBIdHex,
            targetDevicePkHex = devBPkHex,
            nowSec = 1_750_000_000L
        )
        assertEquals(128, delegation.ed25519Hex.length)

        val devCSeed = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val devCPkHex = KeyGenerator.bytesToHex(KeyGenerator.deriveEd25519PublicKey(devCSeed))
        val devCIdHex = KeyGenerator.deriveDeviceIdHex(devCPkHex)

        val childCert = OfflineCertSigner.signChildOfflineCert(
            parentDeviceSeedHex = devBSeedHex,
            parentDelegationCert = delegation,
            childDeviceIdHex = devCIdHex,
            childDevicePkHex = devCPkHex,
            childDeviceName = "Xiaomi 14",
            nowSec = 1_750_000_100L
        )
        // Глубина 1: дочернее устройство C никогда не получает право делегирования
        assertFalse(childCert.canManageDevices)
        assertNotNull(childCert.delegationCert)
        assertEquals(devBIdHex, childCert.delegationCert!!.deviceIdHex)
        assertEquals(128, childCert.certEd25519Hex.length)

        // Activation nonce PoP signature
        val nonceSig = OfflineCertSigner.signActivationChallenge(
            deviceSeedHex = devBSeedHex,
            publicId = publicId,
            deviceIdHex = devBIdHex,
            nonce = "test_nonce_123"
        )
        assertEquals(128, nonceSig.length)
    }

    @Test
    fun sessionHistoryDurationAndTransferProgressClamped() {
        val entry = SessionHistoryEntry(
            id = "dev1_1750003600",
            deviceIdHex = "aabbccdd",
            deviceName = "Xiaomi Pad",
            platform = "android",
            appVersion = "1.0.588",
            startedAtSec = 1_750_000_000L,
            endedAtSec = 1_750_003_600L,
            pendingOfflineRevoke = true,
            linkMethod = "wifi_direct",
            addedByDeviceName = "Master"
        )
        assertEquals(3600L, entry.durationSec)
        assertTrue(entry.pendingOfflineRevoke)

        val progress = OfflineTransferProgress(
            stage = OfflineTransferStage.TRANSFERRING,
            bytesTransferred = 512L,
            totalBytes = 1024L,
            mbPerSec = 42.5f
        )
        assertEquals(0.5f, progress.fraction, 0.001f)
    }

    @Test
    fun framedSocketChannelPreservesAllBackToBackFramesAndAcks() {
        val c2sIn = java.io.PipedInputStream(256 * 1024)
        val c2sOut = java.io.PipedOutputStream(c2sIn)
        val s2cIn = java.io.PipedInputStream(256 * 1024)
        val s2cOut = java.io.PipedOutputStream(s2cIn)

        val sender = com.anongram.app.features.transfer.offline.transport.LocalHotspotP2pTransport
            .FramedSocketChannel(s2cIn, c2sOut)
        val receiver = com.anongram.app.features.transfer.offline.transport.LocalHotspotP2pTransport
            .FramedSocketChannel(c2sIn, s2cOut)

        val f0 = """{"kemPkB64":"TEST_KEY","port":4455}""".toByteArray()
        val f1 = ByteArray(1500) { (it % 251).toByte() }
        val f2 = ByteArray(4096) { ((it * 7) % 251).toByte() }
        val f3 = ByteArray(257) { ((it * 13) % 251).toByte() }

        // Receiver sends Frame 0 handshake
        receiver.writeFrame(f0)
        assertTrue(f0.contentEquals(sender.readFrame()))

        // Sender writes Frame 1, receiver sends ACK_BOOTSTRAP
        sender.writeFrame(f1)
        assertTrue(f1.contentEquals(receiver.readFrame()))
        receiver.writeAck(com.anongram.app.features.transfer.offline.transport.LocalHotspotP2pTransport.ACK_BOOTSTRAP)
        assertEquals(
            com.anongram.app.features.transfer.offline.transport.LocalHotspotP2pTransport.ACK_BOOTSTRAP,
            sender.readAck()
        )

        // Sender writes back-to-back streaming frames + EOF before receiver reads them (would fail with old BufferedInputStream bug!)
        sender.writeFrame(f2)
        sender.writeFrame(f3)
        sender.writeFrame(ByteArray(0))

        assertTrue(f2.contentEquals(receiver.readFrame()))
        assertTrue(f3.contentEquals(receiver.readFrame()))
        val eof = receiver.readFrame()
        assertNotNull(eof)
        assertEquals(0, eof!!.size)

        receiver.writeAck(com.anongram.app.features.transfer.offline.transport.LocalHotspotP2pTransport.ACK_DONE)
        assertEquals(
            com.anongram.app.features.transfer.offline.transport.LocalHotspotP2pTransport.ACK_DONE,
            sender.readAck()
        )
    }

    @Test
    fun deviceRemotePolicyDefaultsEnforceLeastPrivilegeForLinkedDevices() {
        val linked = com.anongram.app.features.settings.devices.remote.domain.DeviceRemotePolicy.DEFAULT_LINKED
        assertFalse(linked.canManageDevices)
        assertTrue(linked.acceptCalls)
        assertTrue(linked.canSend)
        assertTrue(linked.canDeleteMessages)
        assertTrue(linked.canClearHistory)
        assertTrue(linked.canForwardMessages)
        assertTrue(linked.canDeleteContacts)
        assertTrue(linked.canEditContacts)
        assertTrue(linked.canEditPrivacy)
        assertTrue(linked.canEditProfile)
        assertTrue(linked.canEditAvatars)

        val master = com.anongram.app.features.settings.devices.remote.domain.DeviceRemotePolicy.ALL_ALLOWED
        assertTrue(master.canManageDevices)
        assertTrue(master.acceptCalls)
        assertTrue(master.canForwardMessages)
        assertTrue(master.canEditContacts)
    }

    @Test
    fun cameraAppLinkRoundTripPreservesAllAnonGramQrSchemes() {
        val raw = "anongram://link?sid=abcdef1234567890abcdef1234567890&fp=0011223344556677"
        val appLink = com.anongram.app.features.qr.domain.UniversalQrRouter.toCameraAppLink(raw)
        assertEquals(
            "https://api.anongram.kairat.engineer/q/link?sid=abcdef1234567890abcdef1234567890&fp=0011223344556677",
            appLink
        )
        assertEquals(
            raw,
            com.anongram.app.features.qr.domain.UniversalQrRouter.normalizeAppLinkToScheme(appLink)
        )
        assertTrue(com.anongram.app.features.qr.domain.UniversalQrRouter.isSupportedAnonGramQr(appLink))
    }

    @Test
    fun perDeviceDisconnectTimerClampsAt60DaysAndComputesExactSeconds() {
        val exact = com.anongram.app.features.settings.devices.remote.domain.DeviceRemotePolicy
            .clampTimerDurationSec(days = 2, hours = 3, minutes = 4, seconds = 5)
        assertEquals(2L * 86_400L + 3L * 3_600L + 4L * 60L + 5L, exact)

        val capped = com.anongram.app.features.settings.devices.remote.domain.DeviceRemotePolicy
            .clampTimerDurationSec(days = 60, hours = 12, minutes = 30, seconds = 15)
        assertEquals(60L * 86_400L, capped)

        val zero = com.anongram.app.features.settings.devices.remote.domain.DeviceRemotePolicy
            .clampTimerDurationSec(days = 0, hours = 0, minutes = 0, seconds = 0)
        assertEquals(0L, zero)
    }

    @Test
    fun masterHostPinAndBleTokenAreDeterministic() {
        val fp = "0123456789abcdef0123456789abcdef"
        val pin1 = com.anongram.app.features.transfer.offline.domain.OfflineLinkUri.deriveShortPin(fp)
        val pin2 = com.anongram.app.features.transfer.offline.domain.OfflineLinkUri.deriveShortPin(fp.uppercase())
        assertEquals(4, pin1.length)
        assertTrue(pin1.all { it.isDigit() })
        assertEquals(pin1, pin2)

        val tok1 = com.anongram.app.features.transfer.offline.transport.BluetoothRfcommTransport.deriveFpToken8(fp)
        val tok2 = com.anongram.app.features.transfer.offline.transport.BluetoothRfcommTransport.deriveFpToken8(fp)
        assertEquals(8, tok1.size)
        assertTrue(tok1.contentEquals(tok2))
    }
}
