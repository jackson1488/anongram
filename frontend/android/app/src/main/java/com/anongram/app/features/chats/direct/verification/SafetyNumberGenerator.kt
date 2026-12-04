package com.anongram.app.features.chats.direct.verification

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import androidx.core.content.FileProvider
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * Детерминированный генератор 60-значного кода безопасности (Safety Number)
 * и генератор PNG QR-кода для системного диалога «Поделиться».
 */
object SafetyNumberGenerator {

    private const val DOMAIN = "anongram-e2ee-safety-v1|"

    /**
     * Вычисляет симметричный 60-значный код безопасности из двух публичных ключей/идентификаторов.
     * На обоих устройствах (A и B) результат гарантированно идентичен.
     */
    fun compute60Digits(myKeyHex: String, peerKeyHex: String): String {
        val a = normalizeKey(myKeyHex)
        val b = normalizeKey(peerKeyHex)
        val (first, second) = if (a <= b) a to b else b to a

        val md = MessageDigest.getInstance("SHA-512")
        var state = md.digest("$DOMAIN$first|$second".toByteArray(StandardCharsets.UTF_8))
        repeat(8) { round ->
            md.reset()
            md.update(state)
            md.update(round.toByte())
            state = md.digest()
        }

        // 12 групп по 5 цифр = 60 цифр (берём по 5 байт на группу из расширенного потока SHA-512)
        val digits = StringBuilder(60)
        var block = state
        var offset = 0
        for (group in 0 until 12) {
            if (offset + 5 > block.size) {
                md.reset()
                md.update(block)
                md.update(group.toByte())
                block = md.digest()
                offset = 0
            }
            var acc = 0L
            for (i in 0 until 5) {
                acc = (acc shl 8) or (block[offset + i].toLong() and 0xFFL)
            }
            offset += 5
            val fiveDigits = ((acc and 0x7FFF_FFFF_FFFF_FFFFL) % 100_000L)
            digits.append(fiveDigits.toString().padStart(5, '0'))
        }
        return digits.toString()
    }

    /** Разбивает 60 цифр на 3 строки по 4 группы из 5 цифр (как на референсе). */
    fun formatRows(safetyNumber60: String): List<List<String>> {
        val clean = safetyNumber60.filter { it.isDigit() }.padEnd(60, '0').take(60)
        val groups = (0 until 12).map { i -> clean.substring(i * 5, i * 5 + 5) }
        return listOf(
            groups.subList(0, 4),
            groups.subList(4, 8),
            groups.subList(8, 12)
        )
    }

    fun formatMultiline(safetyNumber60: String): String =
        formatRows(safetyNumber60).joinToString("\n") { row -> row.joinToString("  ") }

    /** Строит валидный URI для QR-кода проверки шифрования. */
    fun buildVerifyQrUri(myPublicIdHex: String, safetyNumber60: String): String {
        val pk = normalizeKey(myPublicIdHex)
        val sn = safetyNumber60.filter { it.isDigit() }.take(60)
        return "anongram://verify?pk=$pk&sn=$sn"
    }

    /**
     * Генерирует чёткий высококонтрастный PNG QR-код (`1024×1024`) с широкой белой рамкой (quiet zone),
     * чтобы гарантированно декодироваться камерой и из галереи.
     */
    fun renderVerificationQrBitmap(qrPayload: String, sizePx: Int = 1024): Bitmap? = runCatching {
        val hints = mapOf(
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.H,
            EncodeHintType.CHARACTER_SET to "UTF-8",
            EncodeHintType.MARGIN to 4
        )
        val matrix = QRCodeWriter().encode(qrPayload, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.WHITE)

        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            style = Paint.Style.FILL
        }
        val pixels = IntArray(sizePx * sizePx)
        for (y in 0 until sizePx) {
            val rowOffset = y * sizePx
            for (x in 0 until sizePx) {
                pixels[rowOffset + x] = if (matrix.get(x, y)) Color.BLACK else Color.WHITE
            }
        }
        bmp.setPixels(pixels, 0, sizePx, 0, 0, sizePx, sizePx)

        // Лёгкая скруглённая рамка не трогает quiet zone
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(28, 0, 0, 0)
            style = Paint.Style.STROKE
            strokeWidth = 3f
        }
        canvas.drawRoundRect(
            RectF(6f, 6f, sizePx - 6f, sizePx - 6f),
            36f,
            36f,
            borderPaint
        )
        bmp
    }.getOrNull()

    /**
     * Сохраняет PNG QR-код во временный кэш и открывает системный диалог Android «Поделиться».
     */
    fun shareVerificationQr(
        context: Context,
        myPublicIdHex: String,
        peerName: String,
        safetyNumber60: String,
        chooserTitle: String
    ): Boolean = runCatching {
        val qrPayload = buildVerifyQrUri(myPublicIdHex, safetyNumber60)
        val bmp = renderVerificationQrBitmap(qrPayload, 1024) ?: return false
        val dir = File(context.cacheDir, "shared_qr").apply { mkdirs() }
        val file = File(dir, "anongram_verify_qr.png")
        FileOutputStream(file).use { out ->
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        bmp.recycle()

        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )
        val shareText = "AnonGram E2EE ($peerName)\n${formatMultiline(safetyNumber60)}"
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TEXT, shareText)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(intent, chooserTitle).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
        true
    }.getOrDefault(false)

    private fun normalizeKey(raw: String): String =
        raw.trim().lowercase().removePrefix("dm_").removePrefix("p2p_")
}
