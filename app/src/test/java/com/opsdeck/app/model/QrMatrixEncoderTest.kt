package com.opsdeck.app.model

import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class QrMatrixEncoderTest {

    @Test
    fun `encoded vless link decodes back to the same text`() {
        val link = "vless://00000000-0000-4000-8000-000000000304@198.51.100.16:443" +
            "?type=tcp&security=reality&sni=www.example.com&fp=firefox&sid=0a1b2c3d&pbk=DDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDD#golf-reality"

        val grid = QrMatrixEncoder.encode(link)
        assertNotNull(grid)

        assertEquals(link, decode(grid!!))
    }

    @Test
    fun `empty payload yields no code`() {
        assertNull(QrMatrixEncoder.encode(""))
    }

    private fun decode(grid: Array<BooleanArray>): String {
        val scale = 4
        val quiet = 4
        val size = (grid.size + quiet * 2) * scale
        val pixels = IntArray(size * size) { 0xFFFFFFFF.toInt() }
        for (r in grid.indices) {
            for (c in grid[r].indices) {
                if (!grid[r][c]) continue
                for (dy in 0 until scale) {
                    for (dx in 0 until scale) {
                        val y = (r + quiet) * scale + dy
                        val x = (c + quiet) * scale + dx
                        pixels[y * size + x] = 0xFF000000.toInt()
                    }
                }
            }
        }
        val bitmap = BinaryBitmap(HybridBinarizer(RGBLuminanceSource(size, size, pixels)))
        return QRCodeReader().decode(bitmap).text
    }
}
