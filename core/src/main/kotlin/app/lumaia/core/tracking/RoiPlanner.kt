package app.lumaia.core.tracking

import app.lumaia.core.geometry.NRect
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Region-of-interest detection for small (distant) subjects. The detector sees every image at
 * ~320 px, so in a full 16:9 frame a person below ~12 % of the frame height is lost. Running it
 * on a square crop around the predicted subject gives the subject several times more pixels
 * (measured with the bundled model: 7 % tall person 0 % → 100 % detected).
 */
object RoiPlanner {
    /** Subjects taller than this share of the frame are detected well on the full frame. */
    const val SMALL_SUBJECT = 0.35f

    /** Square crop (left, top, side) in pixels of a [w]×[h] frame, or null if not worth it. */
    fun roi(predicted: NRect, w: Int, h: Int): IntArray? {
        if (w < 32 || h < 32) return null
        if (predicted.height >= SMALL_SUBJECT) return null
        val subjectPx = max(predicted.height * h, predicted.width * w * 1.2f)
        val maxSide = min(w, h)
        val side = (subjectPx * 2.4f).roundToInt().coerceIn(min(96, maxSide), maxSide)
        // not worth it if the crop is nearly the whole frame anyway
        if (side >= maxSide && max(w, h) < maxSide * 1.3f) return null
        val left = (predicted.cx * w - side / 2f).roundToInt().coerceIn(0, w - side)
        val top = (predicted.cy * h - side / 2f).roundToInt().coerceIn(0, h - side)
        return intArrayOf(left, top, side)
    }

    /** The crop as a normalised rectangle of the full frame. */
    fun region(roi: IntArray, w: Int, h: Int) = NRect(roi[0] / w.toFloat(), roi[1] / h.toFloat(), (roi[0] + roi[2]) / w.toFloat(), (roi[1] + roi[2]) / h.toFloat())

    /** Maps a box normalised to the crop into the full frame. */
    fun toFull(b: NRect, roi: IntArray, w: Int, h: Int): NRect {
        val s = roi[2].toFloat()
        return NRect((roi[0] + b.left * s) / w, (roi[1] + b.top * s) / h, (roi[0] + b.right * s) / w, (roi[1] + b.bottom * s) / h)
    }

    /**
     * True if a box (normalised to the crop) is cut by an edge of the crop that is not also an
     * edge of the frame: such a detection is only part of a person and would pull the framing.
     */
    fun cutByCrop(b: NRect, roi: IntArray, w: Int, h: Int, margin: Float = 0.01f): Boolean {
        val s = roi[2]
        return (b.left <= margin && roi[0] > 0) || (b.top <= margin && roi[1] > 0) ||
            (b.right >= 1f - margin && roi[0] + s < w) || (b.bottom >= 1f - margin && roi[1] + s < h)
    }
}
