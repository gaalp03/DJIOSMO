package app.lumaia.core.tracking

import app.lumaia.core.geometry.NRect
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Turns the tracked subject into camera motion the way an operator would:
 *  - a *hold zone* around the composition point: small movements of the subject (gestures,
 *    stepping, detector noise) do not move the shot at all; once the subject leaves it, the shot
 *    follows until the subject is back on the composition point, then settles (hysteresis);
 *  - digital (stream crop) motion is a critically damped spring with acceleration and speed
 *    limits, so pans start and stop smoothly and never jerk or oscillate;
 *  - moving subjects get a little lead room in their direction of travel.
 * [sensitivity] 0 = calm/broadcast, 1 = snappy/sports.
 */
class CompositionController {
    enum class Composition(val wire: String, val x: Float) {
        CENTER("center", 0.5f), THIRDS_LEFT("thirds_left", 1f / 3f), THIRDS_RIGHT("thirds_right", 2f / 3f);
        companion object { fun fromWire(s: String?) = entries.firstOrNull { it.wire == s } ?: CENTER }
    }

    var composition = Composition.CENTER
    /** 0 (calm) … 1 (aggressive) */
    var sensitivity = 0.5f

    // digital crop state (velocity of the crop centre in frames/s) and hold-zone state
    private var cvx = 0f
    private var cvy = 0f
    private var followX = false
    private var followY = false
    // physical hold-zone state
    private var panX = false
    private var panY = false

    private fun lerp(a: Float, b: Float) = a + (b - a) * sensitivity.coerceIn(0f, 1f)

    /** Reference point of the subject: head area for persons, centre for faces. */
    fun subjectPoint(box: NRect, isFace: Boolean): Pair<Float, Float> =
        if (isFace) box.cx to box.cy else box.cx to (box.top + box.height * 0.25f)

    /** Where that point should sit in the shot. */
    fun targetPoint(isFace: Boolean): Pair<Float, Float> = composition.x to (if (isFace) 0.4f else 1f / 3f)

    /** Hold zone half-width (fraction of the shot) before the camera starts to follow. */
    fun holdZone(): Float = lerp(0.12f, 0.04f)

    /**
     * Velocity demand in deg/s for real gimbal motors. hFov/vFov in degrees of the current shot.
     * Positive yaw = right, positive pitch = up. Acceleration limits are applied downstream by
     * the motion controller.
     */
    fun velocityDemand(box: NRect, isFace: Boolean, hFovDeg: Float, vFovDeg: Float, maxSpeed: Float): Pair<Float, Float> {
        val (sx, sy) = subjectPoint(box, isFace)
        val (tx, ty) = targetPoint(isFace)
        val ex = sx - tx
        val ey = sy - ty
        val outer = lerp(0.10f, 0.04f)
        val inner = lerp(0.03f, 0.015f)
        panX = if (abs(ex) > outer) true else if (abs(ex) < inner) false else panX
        panY = if (abs(ey) > outer * 1.3f) true else if (abs(ey) < inner) false else panY
        val gain = lerp(0.9f, 2.4f) // 1/s: fraction of the error removed per second
        val yaw = if (panX) (ex * hFovDeg * gain).coerceIn(-maxSpeed, maxSpeed) else 0f
        val pitch = if (panY) (-ey * vFovDeg * gain).coerceIn(-maxSpeed, maxSpeed) else 0f
        return yaw to pitch
    }

    /**
     * Digital tracking: moves the stream crop. [curX]/[curY] are the crop's current offsets
     * (-1…1, y positive = down) and are the controller's position state, so manual changes are
     * picked up. [subject] is the subject box predicted to now, or null to hold the shot (the
     * crop then glides to a stop instead of freezing abruptly). [svx]/[svy] subject velocity in
     * frames/s. Returns the new offsets (y positive = down).
     */
    fun cropOffset(subject: NRect?, svx: Float, svy: Float, isFace: Boolean, zoom: Float, curX: Float, curY: Float, dtSec: Float): Pair<Float, Float> {
        val cropW = 1f / zoom.coerceAtLeast(1f)
        val maxOff = (1f - cropW) / 2f
        if (maxOff <= 1e-4f) { cvx = 0f; cvy = 0f; return 0f to 0f }
        var cx = 0.5f + curX.coerceIn(-1f, 1f) * maxOff
        var cy = 0.5f + curY.coerceIn(-1f, 1f) * maxOff
        var gx = Float.NaN
        var gy = Float.NaN
        if (subject != null) {
            val (sx, sy) = subjectPoint(subject, isFace)
            val (tx, ty) = targetPoint(isFace)
            // lead room only for real travel, not for the velocity noise of a standing subject
            val lead = lerp(0.25f, 0.45f)
            val lx = (deadband(svx, 0.06f) * lead).coerceIn(-0.12f * cropW, 0.12f * cropW)
            val ly = (deadband(svy, 0.08f) * lead * 0.5f).coerceIn(-0.05f * cropW, 0.05f * cropW)
            val dx = sx + lx - (tx - 0.5f) * cropW
            val dy = sy + ly - (ty - 0.5f) * cropW
            val ex = (dx - cx) / cropW
            val ey = (dy - cy) / cropW
            val outer = holdZone()
            val inner = 0.015f
            followX = if (abs(ex) > outer) true else if (abs(ex) < inner && abs(cvx) < 0.02f * cropW) false else followX
            followY = if (abs(ey) > outer * 1.3f) true else if (abs(ey) < inner && abs(cvy) < 0.02f * cropW) false else followY
            if (followX) gx = dx
            if (followY) gy = dy
        } else { followX = false; followY = false }

        val w = lerp(2.2f, 5.0f)                 // spring stiffness, rad/s
        val aMax = lerp(0.9f, 3.0f) * cropW      // frames/s²
        val vMax = lerp(0.5f, 1.3f) * cropW      // frames/s
        var left = dtSec.coerceIn(0f, 0.25f)
        while (left > 1e-4f) {
            val h = minOf(left, 0.02f)
            left -= h
            val ax = (if (gx.isNaN()) -2f * w * cvx else w * w * (gx - cx) - 2f * w * cvx).coerceIn(-aMax, aMax)
            val ay = (if (gy.isNaN()) -2f * w * cvy else w * w * (gy - cy) - 2f * w * cvy).coerceIn(-aMax, aMax)
            cvx = (cvx + ax * h).coerceIn(-vMax, vMax)
            cvy = (cvy + ay * h).coerceIn(-vMax, vMax)
            // never brake harder than aMax allows: limit speed so the goal can be reached without overshoot
            if (!gx.isNaN()) { val stop = sqrt(2f * aMax * abs(gx - cx)); if (abs(cvx) > stop && (gx - cx) * cvx > 0) cvx = Math.copySign(stop, cvx) }
            if (!gy.isNaN()) { val stop = sqrt(2f * aMax * abs(gy - cy)); if (abs(cvy) > stop && (gy - cy) * cvy > 0) cvy = Math.copySign(stop, cvy) }
            cx += cvx * h
            cy += cvy * h
            if (cx < 0.5f - maxOff) { cx = 0.5f - maxOff; if (cvx < 0f) cvx = 0f }
            if (cx > 0.5f + maxOff) { cx = 0.5f + maxOff; if (cvx > 0f) cvx = 0f }
            if (cy < 0.5f - maxOff) { cy = 0.5f - maxOff; if (cvy < 0f) cvy = 0f }
            if (cy > 0.5f + maxOff) { cy = 0.5f + maxOff; if (cvy > 0f) cvy = 0f }
        }
        return ((cx - 0.5f) / maxOff).coerceIn(-1f, 1f) to ((cy - 0.5f) / maxOff).coerceIn(-1f, 1f)
    }

    private fun deadband(v: Float, d: Float) = if (abs(v) <= d) 0f else v - Math.copySign(d, v)

    fun reset() { cvx = 0f; cvy = 0f; followX = false; followY = false; panX = false; panY = false }
}
