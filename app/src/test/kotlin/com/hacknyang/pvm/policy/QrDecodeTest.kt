package com.hacknyang.pvm.policy

import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class QrDecodeTest {
    /** A frame like a camera's brightness plane, with padding at the end of each row. */
    private fun frame(text: String, size: Int = 480, stride: Int = 512): ByteArray {
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size)
        return ByteArray(stride * size) { i ->
            val x = i % stride
            val y = i / stride
            if (x < size && matrix.get(x, y)) 0 else 0xF0.toByte()
        }
    }

    @Test
    fun readsATwoStepQrCodeAndTheKeyParses() {
        val uri = "otpauth://totp/GitHub:me?secret=JBSWY3DPEHPK3PXP&issuer=GitHub"
        val text = QrDecode().decode(frame(uri), 512, 480, 480)
        assertEquals(uri, text)
        assertEquals("GitHub", Totp.parse(text!!, issuer = "", account = "").toUri().let { java.net.URI(it).query.substringAfter("issuer=").substringBefore('&') })
    }

    @Test
    fun emptyFrameGivesNothing() {
        assertNull(QrDecode().decode(ByteArray(512 * 480) { 0x80.toByte() }, 512, 480, 480))
    }
}