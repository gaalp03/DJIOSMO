package app.lumaia.core.geometry

/**
 * Digital pan/tilt/zoom (ePTZ) for the LIVE STREAM ONLY – a crop of the camera frame.
 * It never moves the gimbal and never affects the local recording.
 *
 * [x], [y] are the pan/tilt offsets in -1..1 in the upright image (y > 0 = up),
 * [zoom] ≥ 1 is the crop magnification.
 */
object Eptz {
    const val MAX_ZOOM = 4f

    /** Visible window in upright normalised coordinates. */
    fun uprightWindow(x: Float, y: Float, zoom: Float): NRect {
        val f = 1f / zoom.coerceIn(1f, MAX_ZOOM)
        val cx = 0.5f + x.coerceIn(-1f, 1f) * (1f - f) / 2f
        val cy = 0.5f - y.coerceIn(-1f, 1f) * (1f - f) / 2f
        return NRect(cx - f / 2f, cy - f / 2f, cx + f / 2f, cy + f / 2f)
    }

    /**
     * Crop rectangle in sensor-oriented buffer pixels (left, top, width, height) for a buffer of
     * [w]×[h] that viewers rotate clockwise by [rotationDeg].
     */
    fun sensorCrop(x: Float, y: Float, zoom: Float, rotationDeg: Int, w: Int, h: Int): IntArray {
        val win = uprightWindow(x, y, zoom)
        val (sx, sy) = CoordinateMapping.uprightToSensor(win.cx, win.cy, rotationDeg)
        val f = 1f / zoom.coerceIn(1f, MAX_ZOOM)
        val cw = ((w * f).toInt() and 1.inv()).coerceIn(2, w)
        val ch = ((h * f).toInt() and 1.inv()).coerceIn(2, h)
        val left = ((sx * w - cw / 2f).toInt()).coerceIn(0, w - cw)
        val top = ((sy * h - ch / 2f).toInt()).coerceIn(0, h - ch)
        return intArrayOf(left and 1.inv(), top and 1.inv(), cw, ch)
    }

    /** Maps a point in the cropped (displayed) image back to the full upright frame. */
    fun displayToFull(px: Float, py: Float, x: Float, y: Float, zoom: Float): Pair<Float, Float> {
        val win = uprightWindow(x, y, zoom)
        return (win.left + px * win.width) to (win.top + py * win.height)
    }

    /** Maps a point of the full upright frame into the displayed (cropped) image; may fall outside 0..1. */
    fun fullToDisplay(fx: Float, fy: Float, x: Float, y: Float, zoom: Float): Pair<Float, Float> {
        val win = uprightWindow(x, y, zoom)
        return ((fx - win.left) / win.width) to ((fy - win.top) / win.height)
    }
}
