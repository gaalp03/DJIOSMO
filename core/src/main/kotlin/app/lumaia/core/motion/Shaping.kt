package app.lumaia.core.motion

import kotlin.math.abs
import kotlin.math.sign
import kotlin.math.sqrt

/**
 * Converts a raw stick position into a normalised demand with radial dead zone, expo curve,
 * sensitivity and inversion. Output components are in -1 … 1.
 */
object JoystickShaper {
    fun shape(x: Float, y: Float, deadzone: Float, expo: Float, sensitivity: Float, invertX: Boolean, invertY: Boolean): Pair<Float, Float> {
        var ix = x.coerceIn(-1f, 1f)
        var iy = y.coerceIn(-1f, 1f)
        if (invertX) ix = -ix
        if (invertY) iy = -iy
        val mag = sqrt(ix * ix + iy * iy)
        if (mag <= deadzone || mag == 0f) return 0f to 0f
        val m = minOf(mag, 1f)
        // re-scale so the output starts at 0 right outside the dead zone
        val scaled = ((m - deadzone) / (1f - deadzone)).coerceIn(0f, 1f)
        val curved = expoCurve(scaled, expo)
        val k = curved / m
        val outX = (ix * k * sensitivity).coerceIn(-1f, 1f)
        val outY = (iy * k * sensitivity).coerceIn(-1f, 1f)
        return outX to outY
    }

    /** expo = 0 → linear, expo = 1 → cubic (fine control near centre). */
    fun expoCurve(v: Float, expo: Float): Float {
        val e = expo.coerceIn(0f, 1f)
        return (1f - e) * v + e * v * v * v
    }
}

/** Slew-rate limiter with separate acceleration and deceleration limits (deg/s²). */
class VelocitySmoother(var accel: Float, var decel: Float) {
    var value: Float = 0f
        private set

    fun reset() { value = 0f }

    fun step(target: Float, dtSec: Float): Float {
        val diff = target - value
        if (diff == 0f) return value
        // decelerating = moving towards zero or reversing direction
        val decelerating = (value != 0f && sign(diff) != sign(value)) || abs(target) < abs(value)
        val limit = (if (decelerating) decel else accel) * dtSec
        value = if (abs(diff) <= limit) target else value + sign(diff) * limit
        if (abs(value) < 1e-3f) value = 0f
        return value
    }
}

/** Easing functions for preset transitions. */
enum class Easing {
    LINEAR, SMOOTH;

    fun apply(t: Float): Float {
        val x = t.coerceIn(0f, 1f)
        return when (this) {
            LINEAR -> x
            // smootherstep: zero velocity and acceleration at both ends
            SMOOTH -> x * x * x * (x * (x * 6f - 15f) + 10f)
        }
    }
}
