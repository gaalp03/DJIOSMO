package app.lumaia.app.ui.hud

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlin.math.floor

/** QR generation without scaling artefacts: one matrix cell per module, drawn on whole pixels. */
object QrCode {
    /** Quiet zone required by the QR specification, in modules. */
    const val QUIET = 4

    /** Module matrix (true = dark) without quiet zone. */
    fun matrix(text: String): BitMatrix = QRCodeWriter().encode(
        text, BarcodeFormat.QR_CODE, 0, 0,
        mapOf(EncodeHintType.MARGIN to 0, EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.CHARACTER_SET to "UTF-8"),
    )

    /** ARGB pixels with [scale] px per module and the quiet zone; returns (pixels, side length). */
    fun pixels(text: String, scale: Int): Pair<IntArray, Int> {
        val m = matrix(text)
        val n = m.width + 2 * QUIET
        val side = n * scale
        val px = IntArray(side * side) { WHITE }
        for (y in 0 until m.height) for (x in 0 until m.width) if (m.get(x, y)) {
            val ox = (x + QUIET) * scale; val oy = (y + QUIET) * scale
            for (dy in 0 until scale) { val row = (oy + dy) * side; for (dx in 0 until scale) px[row + ox + dx] = BLACK }
        }
        return px to side
    }

    const val BLACK = 0xFF000000.toInt()
    const val WHITE = 0xFFFFFFFF.toInt()
}

/**
 * Crisp QR on white: the module size is rounded down to whole device pixels so every module has the
 * same size (no blurry or uneven edges), and the white quiet zone is always at least 4 modules.
 */
@Composable
fun QrImage(text: String, size: Dp, desc: String, modifier: Modifier = Modifier) {
    val m = remember(text) { QrCode.matrix(text) }
    Canvas(modifier.size(size).semantics { contentDescription = desc }) {
        drawRect(Color.White)
        val n = m.width
        val module = floor(this.size.minDimension / (n + 2 * QrCode.QUIET)).coerceAtLeast(1f)
        val origin = floor((this.size.minDimension - n * module) / 2)
        for (y in 0 until n) {
            var x = 0
            while (x < n) {
                if (!m.get(x, y)) { x++; continue }
                val start = x
                while (x < n && m.get(x, y)) x++
                drawRect(Color.Black, topLeft = Offset(origin + start * module, origin + y * module), size = Size((x - start) * module, module))
            }
        }
    }
}
