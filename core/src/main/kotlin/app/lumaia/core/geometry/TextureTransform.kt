package app.lumaia.core.geometry

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 2-D linear part of a texture transform (android.graphics.Matrix values MSCALE_X, MSKEW_X, MSKEW_Y,
 * MSCALE_Y). Used to check whether a camera texture transform still contains a quarter turn.
 */
object TextureTransform {
    /** True when the transform maps the x axis mostly onto y (it contains a 90° or 270° turn). */
    fun swapsAxes(scaleX: Float, skewX: Float, skewY: Float, scaleY: Float): Boolean =
        abs(scaleX) + abs(scaleY) < abs(skewX) + abs(skewY)

    /** Row-major 2×2 [a b; c d]: a = scaleX, b = skewX, c = skewY, d = scaleY. */
    data class Lin(val a: Float, val b: Float, val c: Float, val d: Float) {
        operator fun times(o: Lin) = Lin(a * o.a + b * o.c, a * o.b + b * o.d, c * o.a + d * o.c, c * o.b + d * o.d)
        val swaps: Boolean get() = swapsAxes(a, b, c, d)
    }

    fun rotation(deg: Int): Lin {
        val r = Math.toRadians(deg.toDouble())
        fun q(v: Double) = (v * 1e6).roundToInt() / 1e6f
        return Lin(q(cos(r)), q(-sin(r)), q(sin(r)), q(cos(r)))
    }

    val MIRROR_X = Lin(-1f, 0f, 0f, 1f)
    val FLIP_Y = Lin(1f, 0f, 0f, -1f)

    /** The undo WebRTC's Camera2Session applies (pre-multiplied onto the texture's own matrix). */
    fun undo(sensor: Int, front: Boolean): Lin = (if (front) MIRROR_X else Lin(1f, 0f, 0f, 1f)) * rotation(-sensor)
}
