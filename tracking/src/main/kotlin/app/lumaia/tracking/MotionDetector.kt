package app.lumaia.tracking

import android.graphics.Bitmap
import kotlin.math.abs

/**
 * Cheap frame-difference motion detector on a 64×36 luma thumbnail. [update] returns the share of
 * changed pixels (0…1); [triggered] is true when it stayed above [threshold] for [minFrames].
 */
class MotionDetector(var threshold: Float = 0.04f, private val minFrames: Int = 2) {
    private var prev: IntArray? = null
    private var above = 0
    var triggered = false
        private set

    fun update(frame: Bitmap): Float {
        val small = Bitmap.createScaledBitmap(frame, W, H, true)
        val px = IntArray(W * H)
        small.getPixels(px, 0, W, 0, 0, W, H)
        if (small !== frame) small.recycle()
        val luma = IntArray(px.size) { i -> val c = px[i]; ((c shr 16 and 0xFF) * 77 + (c shr 8 and 0xFF) * 150 + (c and 0xFF) * 29) shr 8 }
        val p = prev
        prev = luma
        if (p == null) { triggered = false; return 0f }
        var changed = 0
        for (i in luma.indices) if (abs(luma[i] - p[i]) > 25) changed++
        val level = changed.toFloat() / luma.size
        above = if (level >= threshold) above + 1 else 0
        triggered = above == minFrames
        return level
    }

    fun reset() { prev = null; above = 0; triggered = false }

    private companion object { const val W = 64; const val H = 36 }
}
