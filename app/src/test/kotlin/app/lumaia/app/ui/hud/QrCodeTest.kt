package app.lumaia.app.ui.hud

import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import org.junit.Assert.assertEquals
import org.junit.Test

class QrCodeTest {
    private fun decode(px: IntArray, w: Int, h: Int): String =
        QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(w, h, px))), mapOf(DecodeHintType.PURE_BARCODE to false, DecodeHintType.TRY_HARDER to true)).text

    @Test
    fun pairingUrlsDecodeBack() {
        val urls = listOf(
            "http://172.20.10.10:8080/pair#k=Zq3v9xY2b8Lr0mN5tW7cK1pD4sF6hJ0a",
            "http://192.168.43.1:8080/pair?view=1#k=AbCdEfGhIjKlMnOpQrStUvWxYz012345",
            "http://10.0.0.17/pair#k=x",
        )
        for (u in urls) for (scale in listOf(3, 8)) {
            val (px, side) = QrCode.pixels(u, scale)
            assertEquals(u, decode(px, side, side))
        }
    }

    @Test
    fun quietZoneIsWhite() {
        val (px, side) = QrCode.pixels("http://172.20.10.10:8080/pair#k=abc", 4)
        val q = QrCode.QUIET * 4
        for (y in 0 until side) for (x in 0 until side)
            if (x < q || y < q || x >= side - q || y >= side - q) assertEquals("pixel $x,$y", QrCode.WHITE, px[y * side + x])
    }
}
