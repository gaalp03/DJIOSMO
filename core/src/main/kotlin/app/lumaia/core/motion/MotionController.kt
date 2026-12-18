package app.lumaia.core.motion

import app.lumaia.core.model.MotionConfigDto
import app.lumaia.core.model.PoseDto
import app.lumaia.core.util.Clock
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

enum class MotionMode(val wire: String) {
    IDLE("idle"), MANUAL("manual"), TRACKING("tracking"), MOVE("move"), SEQUENCE("sequence"),
    PANORAMA("panorama"), ESTOP("estop"), FAULT("fault"), DISCONNECTED("idle")
}

data class MotionSnapshot(
    val mode: MotionMode,
    val armed: Boolean,
    val estop: Boolean,
    val fault: String?,
    val yaw: Float,
    val pitch: Float,
    val roll: Float,
    /** feedback | estimated | none */
    val positionSource: String,
)

data class PanoramaParams(val speedDps: Float = 4f, val spanDeg: Float = 90f, val pingPong: Boolean = true)

/**
 * Driver-agnostic motion engine, ticked at a fixed rate (default 20 Hz).
 *
 * Safety rules implemented here:
 *  * motion requires an explicit `arm()`; emergency stop latches until `rearm()`
 *  * joystick samples older than [inputTimeoutMs] cause an immediate hard stop (watchdog)
 *  * losing the controller calls [haltNow] (hard stop, no deceleration ramp)
 *  * every speed command carries a short validity window so the device stops by itself if
 *    this process dies or the radio link drops
 *  * soft angle limits around the home position
 *  * stall detection when verified attitude feedback is available; repeated link drops latch a fault
 */
class MotionController(
    private val clock: Clock,
    config: MotionConfigDto = MotionConfigDto(),
    val tickMs: Long = 50,
    val inputTimeoutMs: Long = 300,
    val commandWindowMs: Int = 300,
) {
    private val lock = Any()

    var driver: GimbalDriver? = null
        set(value) = synchronized(lock) {
            if (field !== value) { field?.stop(); field = value; resetMotion(); lastLink = value?.link?.value }
        }

    var config: MotionConfigDto = config
        set(value) = synchronized(lock) {
            field = value
            yawSmoother.accel = value.accelDps2; yawSmoother.decel = value.decelDps2
            pitchSmoother.accel = value.accelDps2; pitchSmoother.decel = value.decelDps2
        }

    /** Use device attitude feedback only after the owner verified it in diagnostics. */
    @Volatile var feedbackVerified: Boolean = false

    private val yawSmoother = VelocitySmoother(config.accelDps2, config.decelDps2)
    private val pitchSmoother = VelocitySmoother(config.accelDps2, config.decelDps2)

    private var armed = false
    private var estop = false
    private var fault: String? = null
    private var mode = MotionMode.IDLE

    private var joyX = 0f
    private var joyY = 0f
    private var joyTs = Long.MIN_VALUE / 2
    private var joySeq = -1L
    private var watchdogTripped = false

    private var trackYaw = 0f
    private var trackPitch = 0f
    private var trackTs = Long.MIN_VALUE / 2

    private var estYaw = 0f
    private var estPitch = 0f
    private var estRoll = 0f
    private var positionKnown = false

    private var lastTickMs = -1L
    private var wasMoving = false

    private var move: MovePlan? = null
    private var sequence: SequenceRun? = null
    private var panorama: PanoramaRun? = null

    private var lastLink: GimbalLink? = null
    private val disconnects = ArrayDeque<Long>()

    private var stallSince = -1L
    private var stallRef: Attitude? = null

    private class MovePlan(
        val from: PoseDto, val to: PoseDto, val startMs: Long, val durationMs: Long,
        val easing: Easing, val deviceAbsolute: Boolean,
    )

    private class SequenceRun(val steps: List<Pair<PoseDto, Pair<Int, Int>>>, val loop: Boolean) {
        var index = 0
        var holdUntil = -1L
    }

    private class PanoramaRun(val minYaw: Float, val maxYaw: Float, val speed: Float, val pingPong: Boolean) {
        var direction = 1f
    }

    // ---------------------------------------------------------------- inputs

    fun arm() = synchronized(lock) { if (fault == null && !estop) armed = true }
    fun disarm() = synchronized(lock) { haltLocked(); armed = false }

    fun emergencyStop() = synchronized(lock) {
        estop = true
        haltLocked()
    }

    /** Clears an emergency stop or fault. Motion stays disarmed until [arm] is called. */
    fun rearm() = synchronized(lock) {
        estop = false
        fault = null
        disconnects.clear()
        armed = false
        resetMotion()
    }

    fun setJoystick(x: Float, y: Float, seq: Long) = synchronized(lock) {
        if (seq in 0..joySeq && joySeq - seq < 1_000_000) return@synchronized // stale / duplicate (WS + DC paths)
        joySeq = seq
        joyX = x; joyY = y
        joyTs = clock.nowMs()
        if (x != 0f || y != 0f) watchdogTripped = false
    }

    /** Resets sequence tracking for a new controller session. */
    fun resetJoystickSequence() = synchronized(lock) { joySeq = -1L; joyX = 0f; joyY = 0f }

    fun setTrackingDemand(yawDps: Float, pitchDps: Float) = synchronized(lock) {
        trackYaw = yawDps; trackPitch = pitchDps; trackTs = clock.nowMs()
    }

    fun clearTrackingDemand() = synchronized(lock) { trackYaw = 0f; trackPitch = 0f; trackTs = Long.MIN_VALUE / 2 }

    /** Hard stop without latching (controller lost, app backgrounded …). */
    fun haltNow() = synchronized(lock) { haltLocked() }

    fun gotoPose(target: PoseDto, durationMs: Int, easing: Easing = Easing.SMOOTH): Boolean = synchronized(lock) {
        if (!canMoveLocked()) return@synchronized false
        sequence = null; panorama = null
        startMoveLocked(clampPose(target), durationMs.toLong().coerceIn(200, 120_000), easing)
        true
    }

    fun recenter(durationMs: Int = 1500): Boolean = gotoPose(PoseDto(0f, 0f, 0f), durationMs)

    fun runSequence(steps: List<Triple<PoseDto, Int, Int>>, loop: Boolean): Boolean = synchronized(lock) {
        if (!canMoveLocked() || steps.isEmpty()) return@synchronized false
        panorama = null
        val run = SequenceRun(steps.map { (p, d, h) -> clampPose(p) to (d to h) }, loop)
        sequence = run
        val first = run.steps[0]
        startMoveLocked(first.first, first.second.first.toLong().coerceIn(200, 120_000), Easing.SMOOTH)
        true
    }

    fun startPanorama(p: PanoramaParams): Boolean = synchronized(lock) {
        if (!canMoveLocked()) return@synchronized false
        move = null; sequence = null
        val c = config
        val half = p.spanDeg.coerceIn(5f, 340f) / 2f
        val minY = max(c.yawMin, estYaw - half)
        val maxY = min(c.yawMax, estYaw + half)
        panorama = PanoramaRun(minY, maxY, p.speedDps.coerceIn(0.5f, c.maxSpeedDps), p.pingPong)
        true
    }

    /**
     * Small horizon (roll) correction sent as a relative move. Only while armed, linked and idle
     * (no joystick, move, sequence or panorama running), limited to ±30°.
     */
    fun nudgeRoll(deltaDeg: Float): Boolean = synchronized(lock) {
        val d = driver ?: return false
        if (!armed || estop || fault != null || !d.caps.horizonAdjust || d.link.value != GimbalLink.CONNECTED) return false
        if (move != null || sequence != null || panorama != null || wasMoving) return false
        val target = (estRoll + deltaDeg).coerceIn(-30f, 30f)
        val delta = target - estRoll
        if (delta == 0f) return false
        val ok = d.sendRelative(0f, 0f, delta, 500)
        if (ok && !usingFeedbackLocked()) estRoll = target
        ok
    }

    fun stopAutomation() = synchronized(lock) { move = null; sequence = null; panorama = null }

    /** Sets the estimated position, e.g. after the operator manually centred the gimbal. */
    fun setHome() = synchronized(lock) { estYaw = 0f; estPitch = 0f; estRoll = 0f; positionKnown = true }

    fun currentPose(): PoseDto = synchronized(lock) { PoseDto(estYaw, estPitch, estRoll) }

    fun snapshot(): MotionSnapshot = synchronized(lock) {
        MotionSnapshot(mode, armed, estop, fault, estYaw, estPitch, estRoll,
            when { usingFeedbackLocked() -> "feedback"; positionKnown -> "estimated"; else -> "none" })
    }

    // ---------------------------------------------------------------- tick

    fun tick() = synchronized(lock) {
        val now = clock.nowMs()
        val dt = if (lastTickMs < 0) tickMs / 1000f else ((now - lastTickMs) / 1000f).coerceIn(0f, 0.25f)
        lastTickMs = now
        val d = driver
        val link = d?.link?.value
        trackLinkLocked(link, now)
        updateFromFeedbackLocked(now)

        if (d == null || link != GimbalLink.CONNECTED) {
            resetMotion(); mode = if (fault != null) MotionMode.FAULT else MotionMode.DISCONNECTED
            return@synchronized
        }
        if (estop) { mode = MotionMode.ESTOP; stopIfMovingLocked(d); return@synchronized }
        if (fault != null) { mode = MotionMode.FAULT; stopIfMovingLocked(d); return@synchronized }
        if (!armed) { mode = MotionMode.IDLE; stopIfMovingLocked(d); return@synchronized }

        val c = config
        val joyFresh = now - joyTs <= inputTimeoutMs
        val joyNonZero = joyX != 0f || joyY != 0f
        if (joyNonZero && !joyFresh && !watchdogTripped) {
            // Watchdog: the controller stopped sending while the stick was deflected.
            watchdogTripped = true
            joyX = 0f; joyY = 0f
            haltLocked()
            return@synchronized
        }
        val joystickActive = joyFresh && joyNonZero
        if (joystickActive && (move != null || sequence != null || panorama != null)) {
            val deviceMove = move?.deviceAbsolute == true
            move = null; sequence = null; panorama = null
            if (deviceMove) d.stop()
        }

        var targetYaw = 0f
        var targetPitch = 0f
        var bypassSmoothing = false

        val mv = move
        when {
            joystickActive -> {
                val (sx, sy) = JoystickShaper.shape(joyX, joyY, c.deadzone, c.expo, c.sensitivity, c.invertX, c.invertY)
                targetYaw = sx * c.maxSpeedDps
                targetPitch = sy * c.maxSpeedDps
                mode = MotionMode.MANUAL
            }
            mv != null -> {
                mode = if (sequence != null) MotionMode.SEQUENCE else MotionMode.MOVE
                val t = ((now - mv.startMs).toFloat() / mv.durationMs).coerceIn(0f, 1f)
                if (mv.deviceAbsolute) {
                    if (!usingFeedbackLocked()) {
                        val e = mv.easing.apply(t)
                        estYaw = lerp(mv.from.yaw, mv.to.yaw, e)
                        estPitch = lerp(mv.from.pitch, mv.to.pitch, e)
                        estRoll = lerp(mv.from.roll, mv.to.roll, e)
                    }
                    yawSmoother.reset(); pitchSmoother.reset(); wasMoving = false
                    if (t >= 1f) finishMoveLocked(now)
                    return@synchronized
                } else {
                    // Velocity-tracked trajectory for drivers without absolute positioning.
                    val e0 = mv.easing.apply(t)
                    val t1 = ((now + tickMs - mv.startMs).toFloat() / mv.durationMs).coerceIn(0f, 1f)
                    val e1 = mv.easing.apply(t1)
                    val stepSec = tickMs / 1000f
                    val pYaw = lerp(mv.from.yaw, mv.to.yaw, e0)
                    val pPitch = lerp(mv.from.pitch, mv.to.pitch, e0)
                    targetYaw = (lerp(mv.from.yaw, mv.to.yaw, e1) - pYaw) / stepSec + 1.5f * (pYaw - estYaw)
                    targetPitch = (lerp(mv.from.pitch, mv.to.pitch, e1) - pPitch) / stepSec + 1.5f * (pPitch - estPitch)
                    targetYaw = targetYaw.coerceIn(-c.maxSpeedDps * 2, c.maxSpeedDps * 2)
                    targetPitch = targetPitch.coerceIn(-c.maxSpeedDps * 2, c.maxSpeedDps * 2)
                    bypassSmoothing = true
                    if (t >= 1f) { finishMoveLocked(now); targetYaw = 0f; targetPitch = 0f }
                }
            }
            sequence != null -> {
                mode = MotionMode.SEQUENCE
                advanceSequenceLocked(now)
            }
            panorama != null -> {
                val p = panorama!!
                mode = MotionMode.PANORAMA
                if (p.direction > 0 && estYaw >= p.maxYaw) { if (p.pingPong) p.direction = -1f else panorama = null }
                else if (p.direction < 0 && estYaw <= p.minYaw) { if (p.pingPong) p.direction = 1f else panorama = null }
                targetYaw = if (panorama != null) p.direction * p.speed else 0f
            }
            now - trackTs <= 500 -> {
                mode = MotionMode.TRACKING
                targetYaw = trackYaw.coerceIn(-c.trackingMaxSpeedDps, c.trackingMaxSpeedDps)
                targetPitch = trackPitch.coerceIn(-c.trackingMaxSpeedDps, c.trackingMaxSpeedDps)
            }
            else -> mode = MotionMode.IDLE
        }

        targetYaw = limitVelocity(estYaw, targetYaw, c.yawMin, c.yawMax)
        targetPitch = limitVelocity(estPitch, targetPitch, c.pitchMin, c.pitchMax)

        val vYaw: Float
        val vPitch: Float
        if (bypassSmoothing) {
            vYaw = targetYaw; vPitch = targetPitch
            yawSmoother.reset(); pitchSmoother.reset()
        } else {
            vYaw = yawSmoother.step(targetYaw, dt)
            vPitch = pitchSmoother.step(targetPitch, dt)
        }

        if (vYaw != 0f || vPitch != 0f) {
            d.sendSpeed(vYaw * c.speedScale, vPitch * c.speedScale, 0f, commandWindowMs)
            wasMoving = true
            if (!usingFeedbackLocked()) {
                estYaw += vYaw * dt
                estPitch += vPitch * dt
            }
            checkStallLocked(now, vYaw, vPitch, d)
        } else {
            stallSince = -1L
            stopIfMovingLocked(d)
        }
    }

    // ---------------------------------------------------------------- internals

    private fun canMoveLocked(): Boolean {
        val d = driver ?: return false
        return armed && !estop && fault == null && d.link.value == GimbalLink.CONNECTED
    }

    private fun startMoveLocked(target: PoseDto, durationMs: Long, easing: Easing) {
        val d = driver ?: return
        val from = PoseDto(estYaw, estPitch, estRoll)
        val useAbsolute = d.caps.absolute
        if (useAbsolute) {
            // The device interpolates; split long moves into ≤25 s segments is unnecessary because
            // the duration is capped by the protocol – clamp instead.
            val dur = durationMs.coerceAtMost(25_500)
            d.sendAbsolute(target.yaw, target.pitch, target.roll, dur.toInt())
            move = MovePlan(from, target, clock.nowMs(), dur, easing, true)
        } else {
            move = MovePlan(from, target, clock.nowMs(), durationMs, easing, false)
        }
        positionKnown = true
    }

    private fun finishMoveLocked(now: Long) {
        val mv = move ?: return
        if (!usingFeedbackLocked()) { estYaw = mv.to.yaw; estPitch = mv.to.pitch; estRoll = mv.to.roll }
        move = null
        val seq = sequence
        if (seq != null) {
            val hold = seq.steps[seq.index].second.second
            seq.holdUntil = now + hold
        }
    }

    private fun advanceSequenceLocked(now: Long) {
        val seq = sequence ?: return
        if (move != null || now < seq.holdUntil) return
        seq.index++
        if (seq.index >= seq.steps.size) {
            if (seq.loop) seq.index = 0 else { sequence = null; return }
        }
        val step = seq.steps[seq.index]
        startMoveLocked(step.first, step.second.first.toLong().coerceIn(200, 120_000), Easing.SMOOTH)
    }

    private fun limitVelocity(pos: Float, v: Float, min: Float, max: Float): Float {
        if (v == 0f) return 0f
        val margin = 10f
        return if (v > 0) {
            val room = max - pos
            if (room <= 0f) 0f else if (room < margin) v * (room / margin) else v
        } else {
            val room = pos - min
            if (room <= 0f) 0f else if (room < margin) v * (room / margin) else v
        }
    }

    private fun clampPose(p: PoseDto): PoseDto {
        val c = config
        return PoseDto(p.yaw.coerceIn(c.yawMin, c.yawMax), p.pitch.coerceIn(c.pitchMin, c.pitchMax), p.roll.coerceIn(-30f, 30f))
    }

    private fun usingFeedbackLocked(): Boolean {
        val a = driver?.attitude?.value ?: return false
        return feedbackVerified && clock.nowMs() - a.timestampMs < 1000
    }

    private fun updateFromFeedbackLocked(now: Long) {
        if (!feedbackVerified) return
        val a = driver?.attitude?.value ?: return
        if (now - a.timestampMs < 1000) {
            estYaw = a.yaw; estPitch = a.pitch; estRoll = a.roll; positionKnown = true
        } else if (wasMoving) {
            setFaultLocked("feedback_lost")
        }
    }

    private fun checkStallLocked(now: Long, vYaw: Float, vPitch: Float, d: GimbalDriver) {
        if (!usingFeedbackLocked()) return
        val a = d.attitude.value ?: return
        if (abs(vYaw) < 3f && abs(vPitch) < 3f) { stallSince = -1L; return }
        val ref = stallRef
        if (stallSince < 0 || ref == null) { stallSince = now; stallRef = a; return }
        val moved = abs(a.yaw - ref.yaw) + abs(a.pitch - ref.pitch)
        if (moved >= 1f) { stallSince = now; stallRef = a; return }
        if (now - stallSince >= 1500) setFaultLocked("stall")
    }

    private fun trackLinkLocked(link: GimbalLink?, now: Long) {
        val prev = lastLink
        lastLink = link
        if (prev == GimbalLink.CONNECTED && link != GimbalLink.CONNECTED) {
            disconnects.addLast(now)
            while (disconnects.isNotEmpty() && now - disconnects.first() > 60_000) disconnects.removeFirst()
            armed = false // always re-arm after a link loss
            resetMotion()
            if (disconnects.size >= 3) fault = "link_unstable"
        }
        if (link == GimbalLink.FAULT && fault == null) fault = "device_fault"
    }

    private fun setFaultLocked(reason: String) {
        fault = reason
        haltLocked()
    }

    private fun haltLocked() {
        val wasAuto = move?.deviceAbsolute == true
        move = null; sequence = null; panorama = null
        joyX = 0f; joyY = 0f
        yawSmoother.reset(); pitchSmoother.reset()
        val d = driver
        if (d != null && (wasMoving || wasAuto)) d.stop()
        wasMoving = false
    }

    private fun stopIfMovingLocked(d: GimbalDriver) {
        yawSmoother.reset(); pitchSmoother.reset()
        if (wasMoving) { d.stop(); wasMoving = false }
    }

    private fun resetMotion() {
        move = null; sequence = null; panorama = null
        yawSmoother.reset(); pitchSmoother.reset()
        wasMoving = false
        stallSince = -1L
    }

    private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
}
