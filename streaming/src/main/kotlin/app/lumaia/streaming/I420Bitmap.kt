package app.lumaia.streaming

import android.graphics.Bitmap
import org.webrtc.VideoFrame

/** Small I420 → ARGB converter for the analysis frames (≈320×180, a few ms). */
object I420Bitmap {
    fun convert(i420: VideoFrame.I420Buffer): Bitmap {
        val w = i420.width; val h = i420.height
        val px = IntArray(w * h)
        val y = i420.dataY; val u = i420.dataU; val v = i420.dataV
        val sy = i420.strideY; val su = i420.strideU; val sv = i420.strideV
        for (row in 0 until h) {
            val yRow = row * sy; val uvRow = (row / 2)
            for (col in 0 until w) {
                val yy = (y.get(yRow + col).toInt() and 0xFF) - 16
                val uu = (u.get(uvRow * su + col / 2).toInt() and 0xFF) - 128
                val vv = (v.get(uvRow * sv + col / 2).toInt() and 0xFF) - 128
                val c = 1192 * maxOf(yy, 0)
                val r = ((c + 1634 * vv) shr 10).coerceIn(0, 255)
                val g = ((c - 833 * vv - 400 * uu) shr 10).coerceIn(0, 255)
                val b = ((c + 2066 * uu) shr 10).coerceIn(0, 255)
                px[row * w + col] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
    }
}
