package app.lumaia.core.geometry

/** Normalised rectangle (0…1). */
data class NRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width get() = right - left
    val height get() = bottom - top
    val cx get() = (left + right) / 2f
    val cy get() = (top + bottom) / 2f
    val area get() = maxOf(0f, width) * maxOf(0f, height)
    fun contains(x: Float, y: Float) = x in left..right && y in top..bottom

    fun iou(o: NRect): Float {
        val ix = maxOf(0f, minOf(right, o.right) - maxOf(left, o.left))
        val iy = maxOf(0f, minOf(bottom, o.bottom) - maxOf(top, o.top))
        val inter = ix * iy
        val union = area + o.area - inter
        return if (union <= 0f) 0f else inter / union
    }
}

object CoordinateMapping {
    /**
     * Maps a point in the upright image a viewer sees to the sensor-oriented image the camera
     * produces. [rotationDeg] is the clockwise rotation the viewer applies to sensor frames
     * (WebRTC frame rotation): 0, 90, 180 or 270.
     */
    fun uprightToSensor(u: Float, v: Float, rotationDeg: Int): Pair<Float, Float> = when (((rotationDeg % 360) + 360) % 360) {
        90 -> v to (1f - u)
        180 -> (1f - u) to (1f - v)
        270 -> (1f - v) to u
        else -> u to v
    }

    /** Inverse of [uprightToSensor]. */
    fun sensorToUpright(sx: Float, sy: Float, rotationDeg: Int): Pair<Float, Float> = when (((rotationDeg % 360) + 360) % 360) {
        90 -> (1f - sy) to sx
        180 -> (1f - sx) to (1f - sy)
        270 -> sy to (1f - sx)
        else -> sx to sy
    }

    fun rectSensorToUpright(r: NRect, rotationDeg: Int): NRect {
        val (x1, y1) = sensorToUpright(r.left, r.top, rotationDeg)
        val (x2, y2) = sensorToUpright(r.right, r.bottom, rotationDeg)
        return NRect(minOf(x1, x2), minOf(y1, y2), maxOf(x1, x2), maxOf(y1, y2))
    }

    /**
     * The camera centre-crops its crop region to each output's aspect ratio. Given a normalised
     * point in an output of aspect [outputAspect] (w/h), returns the normalised point inside the
     * crop region of aspect [regionAspect].
     */
    fun outputToRegion(x: Float, y: Float, outputAspect: Float, regionAspect: Float): Pair<Float, Float> {
        return if (outputAspect > regionAspect) {
            // output is wider: full width, cropped height
            val visible = regionAspect / outputAspect
            x to (0.5f + (y - 0.5f) * visible)
        } else {
            val visible = outputAspect / regionAspect
            (0.5f + (x - 0.5f) * visible) to y
        }
    }

    /** Metering rectangle (in pixel coordinates of [regionW]×[regionH] starting at [regionLeft]/[regionTop]). */
    fun meteringRect(nx: Float, ny: Float, regionLeft: Int, regionTop: Int, regionW: Int, regionH: Int, sizeFraction: Float = 0.1f): IntArray {
        val half = (minOf(regionW, regionH) * sizeFraction / 2f).toInt().coerceAtLeast(16)
        val cx = regionLeft + (nx.coerceIn(0f, 1f) * regionW).toInt()
        val cy = regionTop + (ny.coerceIn(0f, 1f) * regionH).toInt()
        val l = (cx - half).coerceIn(regionLeft, regionLeft + regionW - 1)
        val t = (cy - half).coerceIn(regionTop, regionTop + regionH - 1)
        val r = (cx + half).coerceIn(l + 1, regionLeft + regionW)
        val b = (cy + half).coerceIn(t + 1, regionTop + regionH)
        return intArrayOf(l, t, r, b)
    }
}
