package app.lumaia.core

import app.lumaia.core.model.GimbalCaps
import app.lumaia.core.model.MotionConfigDto
import app.lumaia.core.model.PoseDto
import app.lumaia.core.motion.Attitude
import app.lumaia.core.motion.GimbalDriver
import app.lumaia.core.motion.GimbalLink
import app.lumaia.core.motion.JoystickShaper
import app.lumaia.core.motion.MotionController
import app.lumaia.core.motion.MotionMode
import app.lumaia.core.motion.PanoramaParams
import app.lumaia.core.motion.VelocitySmoother
import app.lumaia.core.util.ManualClock
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** Test double that records commands. Used only in unit tests – never shipped as a feature. */
class RecordingDriver(caps: GimbalCaps = GimbalCaps(speed = true)) : GimbalDriver {
    override val id = "test"
    override val displayName = "Test"
    override val experimental = false
    override val caps = caps
    override val link = MutableStateFlow(GimbalLink.CONNECTED)
    override val attitude = MutableStateFlow<Attitude?>(null)
    val speeds = ArrayList<Pair<Float, Float>>()
    val absolutes = ArrayList<Triple<Float, Float, Int>>()
    var stops = 0
    override fun sendSpeed(yawDps: Float, pitchDps: Float, rollDps: Float, windowMs: Int): Boolean { speeds += yawDps to pitchDps; return true }
    override fun sendAbsolute(yaw: Float, pitch: Float, roll: Float, durationMs: Int): Boolean { absolutes += Triple(yaw, pitch, durationMs); return true }
    val relatives = ArrayList<Triple<Float, Float, Float>>()
    override fun sendRelative(yaw: Float, pitch: Float, roll: Float, durationMs: Int): Boolean { relatives += Triple(yaw, pitch, roll); return true }
    override fun stop(): Boolean { stops++; return true }
}

class MotionControllerTest {
    private val clock = ManualClock(1_000)
    private fun controller(caps: GimbalCaps = GimbalCaps(speed = true), cfg: MotionConfigDto = MotionConfigDto()): Pair<MotionController, RecordingDriver> {
        val d = RecordingDriver(caps)
        val m = MotionController(clock, cfg)
        m.driver = d
        return m to d
    }
    private fun MotionController.run(ms: Long) { var t = 0L; while (t < ms) { clock.advance(50); t += 50; tick() } }

    @Test fun horizonNudgeOnlyWhenArmedIdleAndWithinLimits() {
        val (m, d) = controller(GimbalCaps(speed = true, relative = true, horizonAdjust = true))
        assertFalse("disarmed", m.nudgeRoll(1f))
        m.arm()
        assertTrue(m.nudgeRoll(1f))
        assertEquals(1f, d.relatives.last().third, 1e-4f)
        repeat(40) { m.nudgeRoll(5f) }
        assertTrue("roll limited to +30°", d.relatives.sumOf { it.third.toDouble() } <= 30.0001)
        m.setJoystick(1f, 0f, 1); m.run(100)
        assertFalse("busy while moving", m.nudgeRoll(-1f))
        m.emergencyStop()
        assertFalse("blocked by e-stop", m.nudgeRoll(-1f))
    }

    @Test fun horizonNudgeRefusedWithoutCapability() {
        val (m, _) = controller(GimbalCaps(speed = true))
        m.arm()
        assertFalse(m.nudgeRoll(1f))
    }

    @Test fun noMotionUntilArmed() {
        val (m, d) = controller()
        m.setJoystick(1f, 0f, 1)
        m.run(200)
        assertTrue(d.speeds.isEmpty())
        m.arm(); m.setJoystick(1f, 0f, 2)
        m.run(100)
        assertTrue(d.speeds.isNotEmpty())
    }

    @Test fun accelerationIsRateLimited() {
        val (m, d) = controller(cfg = MotionConfigDto(maxSpeedDps = 30f, accelDps2 = 60f, expo = 0f, deadzone = 0f))
        m.arm()
        var seq = 0L
        repeat(4) { m.setJoystick(1f, 0f, ++seq); clock.advance(50); m.tick() }
        // 60 deg/s² * 0.05 s = 3 deg/s per tick
        val yaws = d.speeds.map { it.first }
        assertEquals(3f, yaws[0], 0.01f)
        assertTrue(yaws.zipWithNext().all { (a, b) -> b - a <= 3.01f })
    }

    @Test fun watchdogStopsWhenControllerGoesSilent() {
        val (m, d) = controller()
        m.arm()
        var seq = 0L
        repeat(10) { m.setJoystick(1f, 0f, ++seq); clock.advance(50); m.tick() }
        val before = d.stops
        m.run(500) // no input for 500 ms > 300 ms timeout
        assertTrue(d.stops > before)
        val n = d.speeds.size
        m.run(500)
        assertEquals("no more speed commands after watchdog", n, d.speeds.size)
    }

    @Test fun releaseDeceleratesToZeroAndSendsStop() {
        val (m, d) = controller()
        m.arm()
        var seq = 0L
        repeat(20) { m.setJoystick(1f, 0f, ++seq); clock.advance(50); m.tick() }
        repeat(20) { m.setJoystick(0f, 0f, ++seq); clock.advance(50); m.tick() }
        // decel 140 deg/s² -> at most 7 deg/s change per 50 ms tick, then an explicit stop
        assertTrue(abs(d.speeds.last().first) <= 7.01f)
        assertTrue(d.stops >= 1)
        assertEquals(MotionMode.IDLE, m.snapshot().mode)
    }

    @Test fun emergencyStopLatchesUntilRearm() {
        val (m, d) = controller()
        m.arm()
        var seq = 0L
        repeat(5) { m.setJoystick(1f, 0f, ++seq); clock.advance(50); m.tick() }
        m.emergencyStop()
        assertTrue(d.stops >= 1)
        val n = d.speeds.size
        repeat(5) { m.setJoystick(1f, 0f, ++seq); clock.advance(50); m.tick() }
        assertEquals(n, d.speeds.size)
        assertEquals(MotionMode.ESTOP, m.snapshot().mode)
        m.rearm(); m.arm()
        repeat(3) { m.setJoystick(1f, 0f, ++seq); clock.advance(50); m.tick() }
        assertTrue(d.speeds.size > n)
    }

    @Test fun staleSequenceNumbersAreIgnored() {
        val (m, d) = controller()
        m.arm()
        m.setJoystick(1f, 0f, 10)
        m.setJoystick(0f, 0f, 9) // older duplicate arriving late via second path
        clock.advance(50); m.tick()
        assertTrue(d.speeds.isNotEmpty())
    }

    @Test fun softLimitsStopMotion() {
        val (m, d) = controller(cfg = MotionConfigDto(yawMax = 20f, maxSpeedDps = 30f, accelDps2 = 1000f, expo = 0f, deadzone = 0f))
        m.arm(); m.setHome()
        var seq = 0L
        repeat(100) { m.setJoystick(1f, 0f, ++seq); clock.advance(50); m.tick() }
        assertTrue(m.snapshot().yaw <= 20.01f)
        assertTrue(d.speeds.isNotEmpty())
    }

    @Test fun presetUsesDeviceAbsoluteMoveOnlyWhenVerified() {
        val (m, d) = controller(caps = GimbalCaps(speed = true, absolute = true))
        m.arm()
        m.gotoPose(PoseDto(10f, 0f), 1000)
        assertTrue("unverified absolute frame is not sent", d.absolutes.isEmpty())
        m.stopAutomation()
        m.useDeviceAbsolute = true
        assertTrue(m.gotoPose(PoseDto(30f, 10f), 2000))
        assertEquals(1, d.absolutes.size)
        assertEquals(30f, d.absolutes[0].first, 0.01f)
        m.run(1000)
        val mid = m.snapshot().yaw
        assertTrue(mid > 5f && mid < 28f)
        m.run(1200)
        assertEquals(30f, m.snapshot().yaw, 0.01f)
        assertEquals(MotionMode.IDLE, m.snapshot().mode)
    }

    @Test fun presetWithoutAbsoluteFollowsTrajectoryWithSpeedCommands() {
        val (m, d) = controller()
        m.arm(); m.setHome()
        m.gotoPose(PoseDto(20f, 0f), 2000)
        m.run(2300)
        assertTrue(d.speeds.isNotEmpty())
        assertEquals(20f, m.snapshot().yaw, 1.5f)
    }

    @Test fun joystickOverridesAutomation() {
        val (m, d) = controller()
        m.arm()
        m.startPanorama(PanoramaParams(5f, 60f))
        m.run(200)
        assertEquals(MotionMode.PANORAMA, m.snapshot().mode)
        m.setJoystick(-1f, 0f, 1); clock.advance(50); m.tick()
        assertEquals(MotionMode.MANUAL, m.snapshot().mode)
        assertTrue(d.speeds.last().first < d.speeds[d.speeds.size - 2].first)
    }

    @Test fun repeatedLinkLossLatchesFault() {
        val (m, d) = controller()
        repeat(3) {
            m.arm(); clock.advance(50); m.tick()
            d.link.value = GimbalLink.DISCONNECTED; clock.advance(50); m.tick()
            d.link.value = GimbalLink.CONNECTED; clock.advance(50); m.tick()
        }
        assertEquals("link_unstable", m.snapshot().fault)
        m.arm()
        assertFalse(m.snapshot().armed)
    }

    @Test fun stallDetectedWithVerifiedFeedback() {
        val (m, d) = controller()
        m.feedbackVerified = true
        m.arm()
        var seq = 0L
        repeat(60) {
            d.attitude.value = Attitude(0f, 0f, 0f, clock.nowMs()) // never moves
            m.setJoystick(1f, 0f, ++seq); clock.advance(50); m.tick()
        }
        assertEquals("stall", m.snapshot().fault)
    }

    @Test fun shaperDeadzoneAndInversion() {
        assertEquals(0f to 0f, JoystickShaper.shape(0.05f, 0.02f, 0.1f, 0.3f, 1f, false, false))
        val (x, y) = JoystickShaper.shape(1f, 0f, 0.1f, 0f, 1f, true, false)
        assertEquals(-1f, x, 0.001f); assertEquals(0f, y, 0.001f)
        val (x2, _) = JoystickShaper.shape(0.5f, 0f, 0f, 1f, 1f, false, false)
        assertEquals(0.125f, x2, 0.001f)
    }

    @Test fun smootherDeceleratesFasterThanAccelerates() {
        val s = VelocitySmoother(10f, 100f)
        s.step(100f, 1f)
        assertEquals(10f, s.value, 0.001f)
        s.step(0f, 0.05f)
        assertEquals(5f, s.value, 0.001f)
    }
}
