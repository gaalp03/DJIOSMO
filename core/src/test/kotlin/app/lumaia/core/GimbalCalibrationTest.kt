package app.lumaia.core

import app.lumaia.core.model.GimbalCaps
import app.lumaia.core.model.MotionConfigDto
import app.lumaia.core.model.PoseDto
import app.lumaia.core.motion.Attitude
import app.lumaia.core.motion.AxisCalibration
import app.lumaia.core.motion.AxisCalibrator
import app.lumaia.core.motion.GimbalDriver
import app.lumaia.core.motion.GimbalLink
import app.lumaia.core.motion.ImuMath
import app.lumaia.core.motion.ImuPoseTracker
import app.lumaia.core.motion.MotionController
import app.lumaia.core.motion.MotionMode
import app.lumaia.core.util.ManualClock
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/** Device→world rotation of a phone mounted in landscape, camera at heading/pitch with picture roll. */
private fun phoneMatrix(headingDeg: Float, pitchDeg: Float, rollDeg: Float, portrait: Boolean = false): FloatArray {
    val h = Math.toRadians(headingDeg.toDouble()); val p = Math.toRadians(pitchDeg.toDouble()); val r = Math.toRadians(rollDeg.toDouble())
    val f = doubleArrayOf(sin(h) * cos(p), cos(h) * cos(p), sin(p))
    val right = doubleArrayOf(cos(h), -sin(h), 0.0)
    fun cross(a: DoubleArray, b: DoubleArray) = doubleArrayOf(a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])
    val up = cross(right, f)
    val right2 = DoubleArray(3) { right[it] * cos(r) + up[it] * sin(r) }
    val up2 = DoubleArray(3) { up[it] * cos(r) - right[it] * sin(r) }
    val z = DoubleArray(3) { -f[it] }
    // landscape: device x = picture up; portrait: device y = picture up
    val x = if (portrait) right2 else up2
    val y = cross(z, x)
    return FloatArray(9) { i -> val row = i / 3; when (i % 3) { 0 -> x[row]; 1 -> y[row]; else -> z[row] }.toFloat() }
}

/** Matrix → unit quaternion (x, y, z, w). */
private fun quat(m: FloatArray): FloatArray {
    val tr = m[0] + m[4] + m[8]
    return if (tr > 0) {
        val s = sqrt(tr + 1f) * 2f
        floatArrayOf((m[7] - m[5]) / s, (m[2] - m[6]) / s, (m[3] - m[1]) / s, 0.25f * s)
    } else if (m[0] > m[4] && m[0] > m[8]) {
        val s = sqrt(1f + m[0] - m[4] - m[8]) * 2f
        floatArrayOf(0.25f * s, (m[1] + m[3]) / s, (m[2] + m[6]) / s, (m[7] - m[5]) / s)
    } else if (m[4] > m[8]) {
        val s = sqrt(1f + m[4] - m[0] - m[8]) * 2f
        floatArrayOf((m[1] + m[3]) / s, 0.25f * s, (m[5] + m[7]) / s, (m[2] - m[6]) / s)
    } else {
        val s = sqrt(1f + m[8] - m[0] - m[4]) * 2f
        floatArrayOf((m[2] + m[6]) / s, (m[5] + m[7]) / s, 0.25f * s, (m[3] - m[1]) / s)
    }
}

/**
 * Simulated gimbal for unit tests only (never shipped): each axis turns with an unknown gain and
 * direction, a transport latency and a short velocity lag; the phone's rotation sensor is simulated
 * by feeding the true orientation as a quaternion into the real [ImuPoseTracker].
 */
private class SimGimbal(
    val clock: ManualClock,
    var yawGain: Float, var pitchGain: Float, var rollGain: Float,
    val latencyMs: Long = 120, val tauMs: Float = 60f,
    var heading: Float = 37f, var pitch: Float = 0f, var roll: Float = 0f,
) : GimbalDriver {
    override val id = "sim"; override val displayName = "Sim"; override val experimental = false
    override val caps = GimbalCaps(speed = true, absolute = true, relative = true, horizonAdjust = true)
    override val link = MutableStateFlow(GimbalLink.CONNECTED)
    override val attitude = MutableStateFlow<Attitude?>(null)
    val imu = ImuPoseTracker(clock)
    var imuAlive = true
    /** Extra rotation per second forced on yaw (a hand turning the handle, drift …). */
    var yawDisturbDps = 0f
    /** Command axis that actually moves the pitch motor (axis swap test). */
    var swapYawPitch = false
    /** Sensor noise (degrees, uniform ±). */
    var noiseDeg = 0f
    private val rnd = java.util.Random(7)

    private data class Cmd(val at: Long, val y: Float, val p: Float, val r: Float, val until: Long)
    private val queue = ArrayDeque<Cmd>()
    private var active: Cmd? = null
    private var vy = 0f; private var vp = 0f; private var vr = 0f
    var absolutes = 0; var relatives = 0

    override fun sendSpeed(yawDps: Float, pitchDps: Float, rollDps: Float, windowMs: Int): Boolean {
        val now = clock.nowMs()
        queue.addLast(Cmd(now + latencyMs, yawDps, pitchDps, rollDps, now + latencyMs + windowMs))
        return true
    }
    override fun sendAbsolute(yaw: Float, pitch: Float, roll: Float, durationMs: Int): Boolean { absolutes++; return true }
    override fun sendRelative(yaw: Float, pitch: Float, roll: Float, durationMs: Int): Boolean { relatives++; return true }
    override fun stop(): Boolean = sendSpeed(0f, 0f, 0f, 100)

    fun step(ms: Long) {
        val dt = ms / 1000f
        val now = clock.nowMs()
        while (queue.isNotEmpty() && queue.first().at <= now) active = queue.removeFirst()
        val a = active?.takeIf { now <= it.until }
        var cy = (a?.y ?: 0f); var cp = (a?.p ?: 0f)
        if (swapYawPitch) { val t = cy; cy = cp; cp = t }
        val ty = cy * yawGain; val tp = cp * pitchGain; val tr = (a?.r ?: 0f) * rollGain
        val k = (ms / tauMs).coerceAtMost(1f)
        vy += (ty - vy) * k; vp += (tp - vp) * k; vr += (tr - vr) * k
        heading += (vy + yawDisturbDps) * dt; pitch += vp * dt; roll += vr * dt
        if (imuAlive) {
            fun n() = if (noiseDeg == 0f) 0f else (rnd.nextFloat() * 2f - 1f) * noiseDeg
            val q = quat(phoneMatrix(heading + n(), pitch + n(), roll + n()))
            imu.onRotationVector(q[0], q[1], q[2], q[3])
        }
    }
}

class ImuMathTest {
    @Test fun headingPitchAndHorizonFromTheRotationSensor() {
        for (portrait in listOf(false, true)) for ((h, p, r) in listOf(Triple(0f, 0f, 0f), Triple(37f, 12f, 0f), Triple(-120f, -25f, 3f), Triple(170f, 40f, -4f))) {
            val q = quat(phoneMatrix(h, p, r, portrait))
            val a = ImuMath.cameraAngles(ImuMath.quatToMatrix(q[0], q[1], q[2], q[3]))
            assertEquals("heading $h", h, a.heading, 0.05f)
            assertEquals("pitch $p", p, a.pitch, 0.05f)
            assertEquals("horizon magnitude $r", abs(r), abs(a.horizon), 0.05f)
            assertEquals(if (portrait) 0 else 90, a.quadrant)
        }
        // the horizon sign follows the picture roll consistently
        val plus = ImuMath.cameraAngles(phoneMatrix(0f, 0f, 3f)).horizon
        val minus = ImuMath.cameraAngles(phoneMatrix(0f, 0f, -3f)).horizon
        assertEquals(-plus, minus, 1e-3f)
    }

    @Test fun panRightIncreasesHeadingAndTiltUpIncreasesPitch() {
        val a = ImuMath.cameraAngles(phoneMatrix(10f, 0f, 0f))
        val b = ImuMath.cameraAngles(phoneMatrix(20f, 5f, 0f))
        assertTrue(b.heading > a.heading)
        assertTrue(b.pitch > a.pitch)
        assertEquals(-170f, ImuMath.wrap180(190f), 1e-4f)
        assertEquals(180f, ImuMath.wrap180(-180f), 1e-4f)
    }

    @Test fun trackerIsRelativeToHomeAndGoesStale() {
        val clock = ManualClock(0)
        val t = ImuPoseTracker(clock)
        assertNull(t.pose())
        val q = quat(phoneMatrix(100f, 10f, 0f))
        t.onRotationVector(q[0], q[1], q[2], q[3])
        val q1 = quat(phoneMatrix(112f, 10f, 0f))
        t.onRotationVector(q1[0], q1[1], q1[2], q1[3])
        assertFalse(t.homeSet)
        assertEquals("before a home: relative to the first sample, not stuck at 0", 12f, t.pose()!!.yaw, 0.05f)
        t.onRotationVector(q[0], q[1], q[2], q[3])
        assertTrue(t.ensureHome())
        assertEquals(0f, t.pose()!!.yaw, 0.05f)
        assertEquals("tilt stays absolute until a home is set", 10f, t.pose()!!.pitch, 0.05f)
        val q2 = quat(phoneMatrix(130f, -5f, 0f))
        t.onRotationVector(q2[0], q2[1], q2[2], q2[3])
        assertEquals(30f, t.pose()!!.yaw, 0.05f)
        assertTrue(t.setHomeHere())
        assertEquals(0f, t.pose()!!.yaw, 0.05f)
        assertEquals(0f, t.pose()!!.pitch, 0.05f)
        clock.advance(1000)
        assertNull("stale sample", t.pose())
    }
}

class GimbalCalibrationTest {
    private val clock = ManualClock(10_000)

    private fun setup(sim: SimGimbal, cfg: MotionConfigDto = MotionConfigDto()): MotionController {
        val m = MotionController(clock, cfg)
        m.driver = sim
        m.poseSource = sim.imu
        sim.step(0)
        return m
    }

    /** 10 ms physics, 50 ms control ticks. */
    private fun run(m: MotionController, sim: SimGimbal, ms: Long, each: (() -> Unit)? = null) {
        var t = 0L
        while (t < ms) {
            repeat(5) { clock.advance(10); sim.step(10) }
            t += 50
            each?.invoke()
            m.tick()
        }
    }

    private fun calibrate(m: MotionController, sim: SimGimbal): AxisCalibration? {
        m.arm()
        assertNull(m.startCalibration())
        var guard = 0
        while (m.snapshot().calibrationStatus.state == "running" && guard++ < 1000) run(m, sim, 50)
        run(m, sim, 4000) // verification move
        return m.snapshot().calibration
    }

    @Test fun calibrationMeasuresScaleDirectionAndLatency() {
        for ((gy, gp, gr) in listOf(Triple(1f, 1f, 1f), Triple(-0.6f, 1.4f, -0.8f), Triple(2.2f, -0.5f, 1.2f))) {
            val sim = SimGimbal(clock, gy, gp, gr, latencyMs = 140)
            val m = setup(sim)
            val cal = calibrate(m, sim)
            val st = m.snapshot().calibrationStatus
            assertNotNull("gains $gy/$gp/$gr: ${st.error} ${st.axis}", cal)
            // gain = command per real °/s = 1 / true gain
            assertEquals(1f / gy, cal!!.yawGain, abs(1f / gy) * 0.12f)
            assertEquals(1f / gp, cal.pitchGain, abs(1f / gp) * 0.12f)
            assertEquals(1f / gr, cal.rollGain!!, abs(1f / gr) * 0.15f)
            assertTrue("latency ${cal.latencyMs}", cal.latencyMs in 60..400)
            assertEquals("done", st.state)
            assertTrue("verified return error ${st.verifyErrorDeg}", (st.verifyErrorDeg ?: 99f) <= 0.6f)
            assertEquals(MotionMode.IDLE, m.snapshot().mode)
            assertNull(m.snapshot().fault)
        }
    }

    @Test fun robustToASlowerGimbalLongerLatencyAndSensorNoise() {
        val sim = SimGimbal(clock, -1.3f, 0.7f, 1f, latencyMs = 260, tauMs = 180f).apply { noiseDeg = 0.08f }
        val m = setup(sim)
        val cal = calibrate(m, sim)
        assertNotNull(m.snapshot().calibrationStatus.error, cal)
        assertEquals(1f / -1.3f, cal!!.yawGain, 0.77f * 0.15f)
        assertEquals(1f / 0.7f, cal.pitchGain, 1.43f * 0.15f)
        m.setHome()
        for (target in listOf(PoseDto(70f, -20f), PoseDto(0f, 0f))) {
            assertTrue(m.gotoPose(target, 2000))
            var peak = 0f
            run(m, sim, 12000) { if (target.yaw == 0f) peak = max(peak, m.snapshot().yaw) }
            val s = m.snapshot()
            assertNull(s.fault)
            assertEquals(target.yaw, s.yaw, 0.6f)
            assertEquals(target.pitch, s.pitch, 0.6f)
            if (target.yaw == 0f) assertTrue("no overshoot on the way back ($peak)", peak <= 70.5f)
        }
    }

    @Test fun rollAxisThatIgnoresCommandsIsReportedNotRequired() {
        val sim = SimGimbal(clock, 1f, 1f, 0f)
        val m = setup(sim)
        val cal = calibrate(m, sim)
        assertNotNull(cal)
        assertNull(cal!!.rollGain)
        assertEquals("no_response", m.snapshot().calibrationStatus.report.first { it.axis.name == "ROLL" }.note)
        assertFalse("horizon levelling needs a responding roll axis", m.levelHorizon())
    }

    @Test fun calibrationFailsSafelyOnBadHardware() {
        // pan does not respond at all
        run {
            val sim = SimGimbal(clock, 0f, 1f, 1f)
            val m = setup(sim)
            assertNull(calibrate(m, sim))
            assertEquals("no_response", m.snapshot().calibrationStatus.error)
            assertEquals("yaw", m.snapshot().calibrationStatus.axis)
        }
        // pan runs far more than commanded → stopped early, never far away
        run {
            val sim = SimGimbal(clock, 12f, 1f, 1f)
            val start = sim.heading
            val m = setup(sim)
            assertNull(calibrate(m, sim))
            assertEquals("unexpected_motion", m.snapshot().calibrationStatus.error)
            assertTrue("bounded excursion ${sim.heading - start}", abs(sim.heading - start) < 60f)
        }
        // the pan command turns the tilt motor
        run {
            val sim = SimGimbal(clock, 1f, 1f, 1f).apply { swapYawPitch = true }
            val m = setup(sim)
            assertNull(calibrate(m, sim))
            assertEquals("axis_mismatch", m.snapshot().calibrationStatus.error)
        }
        // somebody keeps turning the gimbal
        run {
            val sim = SimGimbal(clock, 1f, 1f, 1f).apply { yawDisturbDps = 6f }
            val m = setup(sim)
            assertNull(calibrate(m, sim))
            assertEquals("not_still", m.snapshot().calibrationStatus.error)
        }
    }

    @Test fun calibrationNeedsArmAndSensorAndJoystickAborts() {
        val sim = SimGimbal(clock, 1f, 1f, 1f)
        val m = setup(sim)
        assertEquals("gimbal_not_armed", m.startCalibration())
        m.arm()
        sim.imuAlive = false; clock.advance(1000)
        assertEquals("gimbal_no_position", m.startCalibration())
        sim.imuAlive = true; sim.step(10)
        assertNull(m.startCalibration())
        run(m, sim, 1500)
        m.setJoystick(0.5f, 0f, 1)
        run(m, sim, 50)
        assertEquals("aborted_by_user", m.snapshot().calibrationStatus.error)
    }

    @Test fun recenterReturnsToTheMeasuredMiddleWithinHalfADegree() {
        val sim = SimGimbal(clock, -0.7f, 1.3f, 1f, latencyMs = 160)
        val m = setup(sim)
        m.arm()
        assertTrue(m.setHome())
        assertEquals("gimbal_not_calibrated", m.positioningBlocker())
        m.calibration = AxisCalibration(1f / -0.7f, 1f / 1.3f, 1f, 160)
        assertNull(m.positioningBlocker())
        // somebody moved the camera far away (by hand or joystick)
        sim.heading += 63f; sim.pitch = -22f
        run(m, sim, 200)
        assertEquals("phone_imu", m.snapshot().positionSource)
        assertTrue(m.recenter())
        assertEquals(0, sim.absolutes)
        var peak = 0f
        run(m, sim, 9000) { peak = max(peak, abs(m.snapshot().yaw)) }
        val s = m.snapshot()
        assertEquals(0f, s.yaw, 0.5f)
        assertEquals(0f, s.pitch, 0.5f)
        assertEquals("reached", s.lastMove?.outcome)
        assertTrue("no overshoot past the start ($peak)", peak <= 63.5f)
        assertEquals(MotionMode.IDLE, s.mode)
    }

    @Test fun presetsAndSequencesLandOnTheMeasuredPose() {
        val sim = SimGimbal(clock, 1.6f, 0.8f, 1f, latencyMs = 100)
        val m = setup(sim)
        m.arm(); m.setHome()
        m.calibration = AxisCalibration(1f / 1.6f, 1f / 0.8f, 1f, 100)
        for (target in listOf(PoseDto(45f, 10f), PoseDto(-80f, -30f), PoseDto(5f, 0f))) {
            assertTrue(m.gotoPose(target, 1500))
            run(m, sim, 14000)
            assertEquals("yaw → ${target.yaw}", target.yaw, m.snapshot().yaw, 0.5f)
            assertEquals("pitch → ${target.pitch}", target.pitch, m.snapshot().pitch, 0.5f)
        }
        assertTrue(m.runSequence(listOf(Triple(PoseDto(30f, 0f), 1500, 300), Triple(PoseDto(-30f, 5f), 1500, 300)), loop = false))
        run(m, sim, 15000)
        assertEquals(-30f, m.snapshot().yaw, 0.5f)
        assertEquals(5f, m.snapshot().pitch, 0.5f)
    }

    @Test fun wrongCalibrationDirectionIsStoppedQuickly() {
        val sim = SimGimbal(clock, 1f, 1f, 1f)
        val m = setup(sim)
        m.arm(); m.setHome()
        m.calibration = AxisCalibration(-1f, 1f, 1f, 120)   // wrong sign on pan
        sim.heading += 30f
        run(m, sim, 200)
        assertTrue(m.recenter())
        run(m, sim, 6000)
        assertEquals("wrong_direction", m.snapshot().fault)
        val away = abs(m.snapshot().yaw)
        assertTrue("stopped before running far away ($away°)", away < 30f + 10f)
        val y = sim.heading
        run(m, sim, 2000)
        assertEquals("stays stopped", y, sim.heading, 0.3f)
    }

    @Test fun losingTheSensorStopsTheMoveWithoutLatching() {
        val sim = SimGimbal(clock, 1f, 1f, 1f)
        val m = setup(sim)
        m.arm(); m.setHome()
        m.calibration = AxisCalibration(1f, 1f, 1f, 120)
        assertTrue(m.gotoPose(PoseDto(60f, 0f), 3000))
        run(m, sim, 800)
        sim.imuAlive = false
        run(m, sim, 1500)
        assertEquals("feedback_lost", m.snapshot().lastMove?.outcome)
        assertNull(m.snapshot().fault)
        val h = sim.heading
        run(m, sim, 1000)
        assertEquals("motion ended", h, sim.heading, 0.3f)
    }

    @Test fun horizonIsLevelledWithTheMeasuredGravity() {
        val sim = SimGimbal(clock, 1f, 1f, -0.9f, roll = 2.5f)
        val m = setup(sim)
        m.arm(); m.setHome()
        m.calibration = AxisCalibration(1f, 1f, 1f / -0.9f, 120)
        run(m, sim, 100)
        assertEquals(2.5f, abs(m.snapshot().roll), 0.1f)
        assertTrue(m.levelHorizon())
        run(m, sim, 5000)
        assertEquals(0f, m.snapshot().roll, 0.3f)
        // fine adjustment by a measured step
        assertTrue(m.nudgeRoll(1f))
        run(m, sim, 4000)
        assertEquals(1f, m.snapshot().roll, 0.3f)
        assertEquals("roll speed only, no unverified relative frame", 0, sim.relatives)
    }

    @Test fun calibrationIsStoredAndValidated() {
        val c = AxisCalibration(-1.25f, 0.8f, null, 140, 123L)
        assertEquals(c, AxisCalibration.decode(c.encode()))
        assertNull(AxisCalibration.decode("v1;50;1;x;100;0"))
        assertNull(AxisCalibration.decode("garbage"))
        assertNull(AxisCalibration.decode(null))
    }

    @Test fun joystickIsScaledByTheCalibrationSoRightIsRight() {
        val sim = SimGimbal(clock, -0.5f, 1f, 1f)
        val m = setup(sim, MotionConfigDto(maxSpeedDps = 20f, expo = 0f, deadzone = 0f, accelDps2 = 1000f, decelDps2 = 1000f))
        m.arm(); m.setHome()
        m.calibration = AxisCalibration(1f / -0.5f, 1f, 1f, 120)
        var seq = 0L
        run(m, sim, 1000) { m.setJoystick(1f, 0f, ++seq) }
        val yaw = m.snapshot().yaw
        // ~20 °/s for ~0.85 s after the latency, turning right (positive) although the raw axis is reversed
        assertTrue("pan right at the requested speed: $yaw", yaw in 13f..21f)
    }

    @Test fun unverifiedAbsoluteFrameIsNotUsedByDefault() {
        val sim = SimGimbal(clock, 1f, 1f, 1f)
        val m = setup(sim)
        m.arm(); m.setHome()
        m.calibration = AxisCalibration(1f, 1f, 1f, 120)
        assertTrue(m.gotoPose(PoseDto(20f, 0f), 1000))
        run(m, sim, 4000)
        assertEquals(0, sim.absolutes)
        assertEquals(20f, m.snapshot().yaw, 0.5f)
    }

    @Test fun calibratorStepsStayBoundedAndSlow() {
        val cal = AxisCalibrator()
        var t = 0L
        var maxCmd = 0f
        val pose = Attitude(0f, 0f, 0f, 0)
        repeat(100) {
            val out = cal.step(t, pose.copy(timestampMs = t))
            if (out is AxisCalibrator.Outcome.Running) maxCmd = max(maxCmd, max(abs(out.command.yaw), max(abs(out.command.pitch), abs(out.command.roll))))
            t += 50
        }
        assertTrue("pulses are slow ($maxCmd °/s)", maxCmd <= 20f)
    }
}
