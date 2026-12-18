package app.lumaia.app.system

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import app.lumaia.core.motion.ImuMath
import app.lumaia.core.motion.ImuPoseTracker

/**
 * The phone's own orientation as the camera's position feedback on the gimbal.
 *
 * Uses TYPE_GAME_ROTATION_VECTOR (gyroscope + accelerometer, no magnetometer, so the gimbal's motor
 * magnets do not disturb it). It runs for the whole session: its pan reference is arbitrary and may
 * change on re-registration, so stopping it would invalidate the middle direction.
 */
class PhoneImu(ctx: Context, val tracker: ImuPoseTracker) : SensorEventListener {
    private val sm = ctx.getSystemService(SensorManager::class.java)
    private val sensor: Sensor? = sm?.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
    private var thread: HandlerThread? = null

    val available: Boolean get() = sensor != null

    fun start() {
        val s = sensor ?: return
        if (thread != null) return
        val t = HandlerThread("lumaia-imu").also { it.start() }
        thread = t
        sm?.registerListener(this, s, SAMPLE_US, Handler(t.looper))
    }

    fun stop() {
        sm?.unregisterListener(this)
        thread?.quitSafely()
        thread = null
        tracker.clear()
    }

    override fun onSensorChanged(e: SensorEvent) {
        val v = e.values
        if (v.size < 3) return
        val w = if (v.size >= 4) v[3] else ImuMath.quatW(v[0], v[1], v[2])
        tracker.onRotationVector(v[0], v[1], v[2], w)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private companion object {
        /** 50 Hz, enough for the 20 Hz control loop. */
        const val SAMPLE_US = 20_000
    }
}
