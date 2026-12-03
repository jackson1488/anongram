package com.anongram.app.features.auth

import com.anongram.app.features.auth.data.transfer.DeviceLinkCoordinator
import com.anongram.app.features.auth.ui.components.QrMatrixGenerator
import com.google.zxing.BinaryBitmap
import com.google.zxing.LuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QrLoginMatrixAndPayloadTest {

    @Test
    fun parsesAndRejectsQrLinkUrisProperly() {
        val uri = DeviceLinkCoordinator.buildQrLinkUri("sess_abc12345", "A1B2C3D4E5F60718")
        assertEquals("anongram://link?sid=sess_abc12345&fp=a1b2c3d4e5f60718", uri)

        val parsed = DeviceLinkCoordinator.parseQrLinkUri(uri)
        assertNotNull(parsed)
        assertEquals("sess_abc12345", parsed!!.sessionId)
        assertEquals("a1b2c3d4e5f60718", parsed.fingerprintHex)

        assertNull(DeviceLinkCoordinator.parseQrLinkUri("https://example.com?sid=123&fp=abcdef12"))
        assertNull(DeviceLinkCoordinator.parseQrLinkUri("anongram://link?sid=12"))
        assertNull(DeviceLinkCoordinator.parseQrLinkUri("anongram://link?sid=sess_abc123&fp=invalid"))
    }

    @Test
    fun zxingMatrixHasCleanFinderPatternsAndDecodesWithoutCenterOverlap() {
        val payload = DeviceLinkCoordinator.buildQrLinkUri("8f3ab71c90de41aa", "9c4e120f8a77b301")
        val matrix = QrMatrixGenerator.encode(payload, margin = 2)
        assertTrue(matrix.size >= 25)

        // Рендерим матрицу в 4x увеличенное grayscale-изображение и декодируем через ZXing QRCodeReader
        val scale = 4
        val imgSize = matrix.size * scale
        val pixels = ByteArray(imgSize * imgSize)
        for (y in 0 until imgSize) {
            val my = y / scale
            for (x in 0 until imgSize) {
                val mx = x / scale
                pixels[y * imgSize + x] = if (matrix.get(mx, my)) 0x00.toByte() else 0xFF.toByte()
            }
        }

        val source = object : LuminanceSource(imgSize, imgSize) {
            override fun getRow(y: Int, row: ByteArray?): ByteArray {
                val out = if (row != null && row.size >= width) row else ByteArray(width)
                System.arraycopy(pixels, y * width, out, 0, width)
                return out
            }

            override fun getMatrix(): ByteArray = pixels
        }

        val decoded = QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source)))
        assertEquals(payload, decoded.text)
    }
}
