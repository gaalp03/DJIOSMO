package app.lumaia.streaming

import android.graphics.Bitmap
import org.webrtc.VideoFrame

/**
 * I420 → ARGB converter for the analysis frames (≈640×360). Rows are bulk-copied out of the
 * direct buffers first; per-pixel buffer access is several times slower on ART.
 */
object I420Bitmap {
    fun convert(i420: VideoFrame.I420Buffer): Bitmap {
        val w = i420.width; val h = i420.height
        val cw = (w + 1) / 2
        val px = IntArray(w * h)
        val yRow = ByteArray(w); val uRow = ByteArray(cw); val vRow = ByteArray(cw)
        val y = i420.dataY.duplicate(); val u = i420.dataU.duplicate(); val v = i420.dataV.duplicate()
        val sy = i420.strideY; val su = i420.strideU; val sv = i420.strideV
        for (row in 0 until h) {
            y.position(row * sy); y.get(yRow, 0, w)
            if (row % 2 == 0) {
                u.position((row / 2) * su); u.get(uRow, 0, cw)
                v.position((row / 2) * sv); v.get(vRow, 0, cw)
            }
            val base = row * w
            for (col in 0 until w) {
                val yy = (yRow[col].toInt() and 0xFF) - 16
                val uu = (uRow[col shr 1].toInt() and 0xFF) - 128
                val vv = (vRow[col shr 1].toInt() and 0xFF) - 128
                val c = 1192 * (if (yy < 0) 0 else yy)
                var r = (c + 1634 * vv) shr 10; if (r < 0) r = 0 else if (r > 255) r = 255
                var g = (c - 833 * vv - 400 * uu) shr 10; if (g < 0) g = 0 else if (g > 255) g = 255
                var b = (c + 2066 * uu) shr 10; if (b < 0) b = 0 else if (b > 255) b = 255
                px[base + col] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
    }
}
