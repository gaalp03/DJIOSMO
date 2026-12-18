package app.lumaia.core.motion

import app.lumaia.core.util.Clock
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Source of the camera's real orientation, independent of the gimbal protocol.
 * Angles are relative to the home direction: yaw = pan (+ right), pitch = tilt (+ up),
 * roll = horizon tilt of the picture.
 */
interface PoseSource {
    /** Latest pose, or null when no fresh measurement exists. */
    fun pose(): Attitude?
    /** Makes the current direction the home (yaw 0, pitch 0). Returns false without a measurement. */
    fun setHomeHere(): Boolean
    /** Sets the yaw home to the current direction if none was set yet; pitch home stays level. */
    fun ensureHome(): Boolean
    val homeSet: Boolean
}

/** Pure math for the phone's rotation sensor (Android device axes: x right, y up, z out of the screen). */
object ImuMath {
    /** Rotation matrix (row-major, device → world) from a unit quaternion, same formula as Android. */
    fun quatToMatrix(x: Float, y: Float, z: Float, w: Float): FloatArray {
        val n = sqrt(x * x + y * y + z * z + w * w).takeIf { it > 1e-6f } ?: 1f
        val q1 = x / n; val q2 = y / n; val q3 = z / n; val q0 = w / n
        val sq1 = 2 * q1 * q1; val sq2 = 2 * q2 * q2; val sq3 = 2 * q3 * q3
        val q12 = 2 * q1 * q2; val q30 = 2 * q3 * q0; val q13 = 2 * q1 * q3
        val q20 = 2 * q2 * q0; val q23 = 2 * q2 * q3; val q10 = 2 * q1 * q0
        return floatArrayOf(
            1 - sq2 - sq3, q12 - q30, q13 + q20,
            q12 + q30, 1 - sq1 - sq3, q23 - q10,
            q13 - q20, q23 + q10, 1 - sq1 - sq2,
        )
    }

    /** w of a rotation-vector sample that only carries x, y, z. */
    fun quatW(x: Float, y: Float, z: Float): Float {
        val t = 1f - x * x - y * y - z * z
        return if (t > 0f) sqrt(t) else 0f
    }

    /**
     * @property heading direction of the back camera around the vertical axis, degrees, + = clockwise seen from above (pan right)
     * @property pitch elevation of the back camera, degrees, + = up, 0 = level (from gravity)
     * @property horizon tilt of the picture against gravity for the nearest upright image orientation, degrees
     * @property quadrant nearest upright image orientation of the device (0, 90, 180, 270)
     */
    data class CameraAngles(val heading: Float, val pitch: Float, val horizon: Float, val quadrant: Int)

    fun cameraAngles(r: FloatArray): CameraAngles {
        // back camera looks along -z of the device
        val fx = -r[2]; val fy = -r[5]; val fz = -r[8]
        val heading = Math.toDegrees(atan2(fx.toDouble(), fy.toDouble())).toFloat()
        val pitch = Math.toDegrees(asin(fz.coerceIn(-1f, 1f).toDouble())).toFloat()
        // world "up" in device coordinates = third row of R
        val ux = r[6]; val uy = r[7]
        val deviceRoll = Math.toDegrees(atan2(ux.toDouble(), uy.toDouble())).toFloat()
        val quadrant = (((deviceRoll / 90f).roundToInt() * 90) % 360 + 360) % 360
        val horizon = wrap180(deviceRoll - quadrant)
        return CameraAngles(heading, pitch, horizon, quadrant)
    }

    fun wrap180(deg: Float): Float {
        var d = deg % 360f
        if (d > 180f) d -= 360f
        if (d <= -180f) d += 360f
        return d
    }
}

/**
 * Turns rotation-vector samples (Android TYPE_GAME_ROTATION_VECTOR: gyroscope + accelerometer, no
 * magnetometer, so the gimbal's motor magnets do not disturb it) into a camera pose relative to home.
 *
 * Tilt and horizon are absolute (gravity). Pan is relative to the home heading and can drift slowly
 * (gyroscope bias, typically a few degrees over many minutes); "set home" re-anchors it.
 */
class ImuPoseTracker(private val clock: Clock, private val staleMs: Long = 400) : PoseSource {
    private val lock = Any()
    private var last: ImuMath.CameraAngles? = null
    private var lastMs = Long.MIN_VALUE / 2
    private var homeHeading: Float? = null
    /** Until a home is set (at arming at the latest), pan is shown relative to the first sample. */
    private var provisionalHeading: Float? = null
    private var homePitch = 0f

    /** Feeds one sample of a unit quaternion (x, y, z, w). */
    fun onRotationVector(x: Float, y: Float, z: Float, w: Float) {
        val a = ImuMath.cameraAngles(ImuMath.quatToMatrix(x, y, z, w))
        if (!a.heading.isFinite() || !a.pitch.isFinite()) return
        synchronized(lock) {
            last = a; lastMs = clock.nowMs()
            if (provisionalHeading == null) provisionalHeading = a.heading
        }
    }

    /** Raw angles of the last sample (for diagnostics), or null. */
    fun raw(): ImuMath.CameraAngles? = synchronized(lock) { last }

    fun clear() = synchronized(lock) { last = null; lastMs = Long.MIN_VALUE / 2 }

    override val homeSet: Boolean get() = synchronized(lock) { homeHeading != null }

    override fun pose(): Attitude? = synchronized(lock) {
        val a = last ?: return null
        val now = clock.nowMs()
        if (now - lastMs > staleMs) return null
        val hh = homeHeading ?: provisionalHeading ?: a.heading
        Attitude(ImuMath.wrap180(a.heading - hh), a.pitch - homePitch, a.horizon, lastMs)
    }

    override fun setHomeHere(): Boolean = synchronized(lock) {
        val a = last ?: return false
        if (clock.nowMs() - lastMs > staleMs) return false
        homeHeading = a.heading
        // a nearly level camera means "level": small tilts are kept as the home tilt only above 2°
        homePitch = if (abs(a.pitch) < 2f) 0f else a.pitch
        true
    }

    override fun ensureHome(): Boolean = synchronized(lock) {
        if (homeHeading != null) return true
        val a = last ?: return false
        if (clock.nowMs() - lastMs > staleMs) return false
        homeHeading = a.heading
        homePitch = 0f
        true
    }
}
