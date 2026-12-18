package app.lumaia.core.geometry

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** How a video frame is placed in a view. Both keep the frame's aspect ratio; nothing is ever stretched. */
enum class ScaleMode {
    /** Whole frame visible, letter-/pillar-boxed. */
    FIT,
    /** View completely covered, the overflowing part of the frame is cropped. */
    FILL;

    val wire: String get() = name.lowercase()

    companion object {
        fun fromWire(s: String?): ScaleMode = entries.firstOrNull { it.wire == s } ?: FIT
    }
}

/** Integer pixel rectangle (left, top, width, height). */
data class PxRect(val left: Int, val top: Int, val width: Int, val height: Int) {
    val right: Int get() = left + width
    val bottom: Int get() = top + height
    val aspect: Float get() = if (height == 0) 0f else width.toFloat() / height
}

object PreviewFit {
    /** Frame size after applying a clockwise [rotationDeg] (only multiples of 90 are meaningful). */
    fun rotatedSize(width: Int, height: Int, rotationDeg: Int): Pair<Int, Int> =
        if (norm(rotationDeg) % 180 == 0) width to height else height to width

    /**
     * Places a [contentW]×[contentH] frame inside a [boxW]×[boxH] area with uniform scale, centred.
     * The result can be larger than the box in [ScaleMode.FILL] (the caller clips it).
     */
    fun place(boxW: Int, boxH: Int, contentW: Int, contentH: Int, mode: ScaleMode): PxRect {
        if (boxW <= 0 || boxH <= 0) return PxRect(0, 0, 0, 0)
        if (contentW <= 0 || contentH <= 0) return PxRect(0, 0, boxW, boxH)
        val sx = boxW.toDouble() / contentW
        val sy = boxH.toDouble() / contentH
        val s = if (mode == ScaleMode.FIT) min(sx, sy) else max(sx, sy)
        // One side matches the box exactly; the other follows the aspect ratio.
        val w: Int; val h: Int
        if ((mode == ScaleMode.FIT) == (sx <= sy)) { w = boxW; h = (contentH * s).roundToInt() }
        else { h = boxH; w = (contentW * s).roundToInt() }
        return PxRect((boxW - w) / 2, (boxH - h) / 2, w, h)
    }

    /** Same as [place] for a camera frame with a pending clockwise rotation. */
    fun placeFrame(boxW: Int, boxH: Int, frameW: Int, frameH: Int, rotationDeg: Int, mode: ScaleMode): PxRect {
        val (w, h) = rotatedSize(frameW, frameH, rotationDeg)
        return place(boxW, boxH, w, h, mode)
    }

    private fun norm(d: Int) = ((d % 360) + 360) % 360
}

/**
 * Rotation of camera frames, in one place so the stream, the recording and the on-screen preview agree.
 *
 * - The stream and the recording are oriented by the *physical device orientation*
 *   (OrientationEventListener: 0 = natural, 90 = left side up, …) so remote viewers always see an upright image.
 * - The local preview is oriented by the *display rotation* (Display.getRotation() × 90), which is what the
 *   screen content is actually drawn with. The two differ while auto-rotate is off, during the rotation
 *   animation, and the display rotation also covers 180° turns that do not change the configuration.
 */
object CameraRotation {
    /** Clockwise rotation for the stream / MP4 / JPEG. [deviceOrientationDeg] is snapped to 0/90/180/270. */
    fun stream(sensorOrientation: Int, deviceOrientationDeg: Int, front: Boolean): Int {
        var dev = snap(deviceOrientationDeg)
        if (front) dev = -dev
        return norm(sensorOrientation + dev)
    }

    /** Clockwise rotation for drawing the frame upright on a display rotated by [displayRotationDeg]. */
    fun preview(sensorOrientation: Int, displayRotationDeg: Int, front: Boolean): Int =
        if (front) norm(sensorOrientation + snap(displayRotationDeg)) else norm(sensorOrientation - snap(displayRotationDeg))

    /** Display rotation that corresponds to a physical device orientation in steady state. */
    fun displayForDevice(deviceOrientationDeg: Int): Int = norm(360 - snap(deviceOrientationDeg))

    fun snap(deg: Int): Int = norm((norm(deg) + 45) / 90 * 90)

    /**
     * Maps a tap on the on-screen preview (normalised 0..1 in the image as drawn: rotated with
     * [previewRotation] and, for the front camera, mirrored) to the upright *stream* image that
     * `camera.focus.tap` expects (rotated with [streamRotation]).
     */
    fun previewTapToStream(u: Float, v: Float, previewRotation: Int, streamRotation: Int, mirrored: Boolean): Pair<Float, Float> {
        val (sx, sy) = CoordinateMapping.uprightToSensor(if (mirrored) 1f - u else u, v, previewRotation)
        return CoordinateMapping.sensorToUpright(sx, sy, streamRotation)
    }

    /**
     * Device orientation used for the stream when the user locked it to "landscape" or "portrait"
     * (e.g. while the gimbal points steeply up or down). The lock keeps the family but still follows a
     * 180° turn, so a phone mounted the other way round never gets an upside-down stream.
     */
    fun locked(lock: String?, deviceOrientationDeg: Int): Int {
        val d = snap(deviceOrientationDeg)
        return when (lock) {
            "landscape" -> if (d == 90) 90 else 270
            "portrait" -> if (d == 180) 180 else 0
            else -> d
        }
    }
    private fun norm(d: Int) = ((d % 360) + 360) % 360
}
