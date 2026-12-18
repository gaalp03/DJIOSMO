package app.lumaia.core.motion

import app.lumaia.core.model.MotionConfigDto
import app.lumaia.core.model.PoseDto
import app.lumaia.core.util.Clock
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

enum class MotionMode(val wire: String) {
    IDLE("idle"), MANUAL("manual"), TRACKING("tracking"), MOVE("move"), SEQUENCE("sequence"),
    PANORAMA("panorama"), CALIBRATE("calibrate"), ESTOP("estop"), FAULT("fault"), DISCONNECTED("idle")
}

/** Progress and result of the automatic axis calibration. */
data class CalibrationStatus(
    /** none | running | done | failed */
    val state: String = "none",
    /** yaw | pitch | roll | verify while running */
    val stage: String? = null,
    val progress: Float = 0f,
    val error: String? = null,
    val axis: String? = null,
    val report: List<AxisCalibrator.AxisResult> = emptyList(),
    /** Remaining error of the closed-loop return move right after the calibration (degrees). */
    val verifyErrorDeg: Float? = null,
)

/** How the last automatic move ended. */
data class MoveResult(
    /** reached | settle_timeout | feedback_lost | stopped */
    val outcome: String,
    val errorDeg: Float?,
    val closedLoop: Boolean,
)

data class MotionSnapshot(
    val mode: MotionMode,
    val armed: Boolean,
    val estop: Boolean,
    val fault: String?,
    val yaw: Float,
    val pitch: Float,
    val roll: Float,
    /** phone_imu | feedback | estimated | none */
    val positionSource: String,
    val calibration: AxisCalibration? = null,
    val calibrationStatus: CalibrationStatus = CalibrationStatus(),
    val lastMove: MoveResult? = null,
    val homeSet: Boolean = false,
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
 *  * stall detection when measured feedback is available; repeated link drops latch a fault
 *
 * Positioning (return to the middle, presets, sequences) is closed-loop: the trajectory is driven
 * with the speed command only and corrected with a measured pose ([poseSource], the phone's own
 * rotation sensor), then settled until the remaining error is below half a degree. The measured
 * speed gain and direction of every axis come from [AxisCalibration]. A move that drives the
 * camera away from its target is stopped and latched as a fault ("wrong_direction").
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

    /** Measured camera pose (phone rotation sensor); preferred over every other position source. */
    @Volatile var poseSource: PoseSource? = null

    /** Measured axis gains/directions; null = not calibrated (speed commands are sent unscaled). */
    var calibration: AxisCalibration? = null
        set(value) = synchronized(lock) { field = value?.takeIf { it.valid() } }

    /** Called (on the motion thread) when an automatic calibration succeeded. */
    @Volatile var onCalibrated: ((AxisCalibration) -> Unit)? = null

    /**
     * The device's own absolute angle command is used only when this is set, i.e. after it was
     * verified on the actual gimbal. Default: closed-loop speed control.
     */
    @Volatile var useDeviceAbsolute: Boolean = false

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

    /** phone_imu | feedback while a fresh measurement exists, else null. */
    private var fbSource: String? = null
    private var fbPrev: Attitude? = null
    private var rateYaw = 0f
    private var ratePitch = 0f
    private var rateRoll = 0f
    private val wrongSince = LongArray(2) { -1L }

    private var calibrator: AxisCalibrator? = null
    private var calibStatus = CalibrationStatus()
    private var lastMove: MoveResult? = null
    private var rollGoal: RollGoal? = null

    private class MovePlan(
        val from: PoseDto, val to: PoseDto, val startMs: Long, val durationMs: Long,
        val easing: Easing, val deviceAbsolute: Boolean,
        val closedLoop: Boolean = false, val verify: Boolean = false,
    ) {
        var settledTicks = 0
        val startDistYaw = abs(to.yaw - from.yaw)
        val startDistPitch = abs(to.pitch - from.pitch)
    }

    private class RollGoal(val target: Float, val deadlineMs: Long) { var settledTicks = 0 }

    private class SequenceRun(val steps: List<Pair<PoseDto, Pair<Int, Int>>>, val loop: Boolean) {
        var index = 0
        var holdUntil = -1L
    }

    private class PanoramaRun(val minYaw: Float, val maxYaw: Float, val speed: Float, val pingPong: Boolean) {
        var direction = 1f
    }

    // ---------------------------------------------------------------- inputs

    fun arm() = synchronized(lock) {
        if (fault == null && !estop) { armed = true; poseSource?.ensureHome() }
    }
    fun disarm() = synchronized(lock) { haltLocked(); armed = false }

    fun emergencyStop() = synchronized(lock) {
        estop = true
        haltLocked()
    }

    /** Clears an emergency stop or fault. Motion stays disarmed until [arm] is called. */
    fun rearm() = synchronized(lock) {
        estop = false
        fault = null
        wrongSince.fill(-1L)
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
        if (move != null || sequence != null || panorama != null || calibrator != null) return false
        if (closedRollLocked()) {
            // measured: drive the roll axis with speed commands until the horizon moved by delta
            val base = rollGoal?.target ?: estRoll
            rollGoal = RollGoal((base + deltaDeg).coerceIn(-10f, 10f), clock.nowMs() + 4000)
            return true
        }
        if (wasMoving) return false
        val target = (estRoll + deltaDeg).coerceIn(-30f, 30f)
        val delta = target - estRoll
        if (delta == 0f) return false
        val ok = d.sendRelative(0f, 0f, delta, 500)
        if (ok && !usingFeedbackLocked()) estRoll = target
        ok
    }

    /**
     * Levels the picture's horizon using the measured gravity direction (roll speed commands).
     * Needs a measured pose and a roll axis that responded during calibration.
     */
    fun levelHorizon(): Boolean = synchronized(lock) {
        if (!canMoveLocked() || move != null || sequence != null || panorama != null || calibrator != null) return false
        if (!closedRollLocked()) return false
        rollGoal = RollGoal(0f, clock.nowMs() + 5000)
        true
    }

    fun stopAutomation() = synchronized(lock) {
        if (calibrator != null) { calibrator = null; calibStatus = calibStatus.copy(state = "failed", error = "aborted") }
        if (move != null) lastMove = MoveResult("stopped", null, move!!.closedLoop)
        move = null; sequence = null; panorama = null; rollGoal = null
    }

    /**
     * Makes the current direction the middle. With a measured pose this anchors the phone sensor
     * (pan and tilt); otherwise it only resets the estimate. Returns true when it was measured.
     */
    fun setHome(): Boolean = synchronized(lock) {
        val ps = poseSource
        if (ps != null && ps.setHomeHere()) {
            positionKnown = true; fbPrev = null
            updateFromFeedbackLocked(clock.nowMs())
            return true
        }
        estYaw = 0f; estPitch = 0f; estRoll = 0f; positionKnown = true
        false
    }

    fun currentPose(): PoseDto = synchronized(lock) { PoseDto(estYaw, estPitch, estRoll) }

    /** Null when positioning (middle, presets, sequences) can run, else the reason it cannot. */
    fun positioningBlocker(): String? = synchronized(lock) {
        val d = driver
        when {
            d != null && d.caps.absolute && useDeviceAbsolute -> null
            freshFeedbackLocked(clock.nowMs()) == null -> "gimbal_no_position"
            calibration == null -> "gimbal_not_calibrated"
            else -> null
        }
    }

    /**
     * Starts the automatic calibration (armed, connected, idle, measured pose required).
     * Returns null on success or an error code.
     */
    fun startCalibration(): String? = synchronized(lock) {
        if (!canMoveLocked()) return "gimbal_not_armed"
        val ps = poseSource ?: return "gimbal_no_position"
        if (ps.pose() == null) return "gimbal_no_position"
        ps.ensureHome()
        haltLocked()
        calibrator = AxisCalibrator()
        calibStatus = CalibrationStatus(state = "running", stage = "yaw")
        null
    }

    fun snapshot(): MotionSnapshot = synchronized(lock) {
        val src = fbSource ?: if (positionKnown) "estimated" else "none"
        MotionSnapshot(mode, armed, estop, fault, estYaw, estPitch, estRoll, src,
            calibration, calibStatus, lastMove, poseSource?.homeSet ?: positionKnown)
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
        if (joystickActive && (move != null || sequence != null || panorama != null || calibrator != null || rollGoal != null)) {
            val deviceMove = move?.deviceAbsolute == true
            if (move != null) lastMove = MoveResult("stopped", null, move!!.closedLoop)
            if (calibrator != null) { calibrator = null; calibStatus = calibStatus.copy(state = "failed", error = "aborted_by_user") }
            move = null; sequence = null; panorama = null; rollGoal = null
            if (deviceMove) d.stop()
        }

        calibrator?.let { cal -> runCalibrationLocked(cal, now, d); return@synchronized }

        var targetYaw = 0f
        var targetPitch = 0f
        var targetRoll = 0f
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
                } else if (mv.closedLoop) {
                    val v = closedLoopVelocityLocked(mv, now)
                    if (v == null) { stopIfMovingLocked(d); return@synchronized }
                    targetYaw = v.first; targetPitch = v.second
                    bypassSmoothing = true
                } else {
                    // Velocity-tracked trajectory on the estimate (no measured pose).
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
            rollGoal != null -> {
                mode = MotionMode.MOVE
                targetRoll = rollVelocityLocked(rollGoal!!, now)
                bypassSmoothing = true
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

        if (vYaw != 0f || vPitch != 0f || targetRoll != 0f) {
            val cal = calibration
            val gy = cal?.yawGain ?: 1f
            val gp = cal?.pitchGain ?: 1f
            val gr = cal?.rollGain ?: 1f
            d.sendSpeed(vYaw * gy * c.speedScale, vPitch * gp * c.speedScale, targetRoll * gr, commandWindowMs)
            wasMoving = true
            if (!usingFeedbackLocked()) {
                estYaw += vYaw * dt
                estPitch += vPitch * dt
            }
            checkStallLocked(now, vYaw, vPitch, d)
            if (fault == null && mv != null && mv.closedLoop && move === mv) checkWrongDirectionLocked(mv, now, vYaw, vPitch)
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

    private fun startMoveLocked(target: PoseDto, durationMs: Long, easing: Easing, verify: Boolean = false) {
        val d = driver ?: return
        val from = PoseDto(estYaw, estPitch, estRoll)
        val useAbsolute = d.caps.absolute && useDeviceAbsolute
        rollGoal = null
        wrongSince.fill(-1L)
        if (!useAbsolute && calibration != null && freshFeedbackLocked(clock.nowMs()) != null) {
            // closed loop: keep the peak speed of the smooth profile (1.875 × average) under 80 % of the limit
            val dist = max(abs(target.yaw - from.yaw), abs(target.pitch - from.pitch))
            val minMs = (1.875f * dist / (0.8f * config.maxSpeedDps) * 1000f).toLong()
            val to = PoseDto(target.yaw, target.pitch, estRoll)
            move = MovePlan(from, to, clock.nowMs(), max(durationMs, minMs).coerceAtMost(120_000), easing, false, closedLoop = true, verify = verify)
            positionKnown = true
            return
        }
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

    private fun finishMoveLocked(now: Long, outcome: String = "reached") {
        val mv = move ?: return
        if (!usingFeedbackLocked()) { estYaw = mv.to.yaw; estPitch = mv.to.pitch; estRoll = mv.to.roll }
        val err = if (mv.closedLoop) max(abs(mv.to.yaw - estYaw), abs(mv.to.pitch - estPitch)) else null
        lastMove = MoveResult(outcome, err, mv.closedLoop)
        if (mv.verify) calibStatus = calibStatus.copy(stage = null, progress = 1f, verifyErrorDeg = err)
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

    private fun usingFeedbackLocked(): Boolean = freshFeedbackLocked(clock.nowMs()) != null

    /** Fresh measured pose: phone sensor first, then the device's own (owner-verified) attitude. */
    private fun freshFeedbackLocked(now: Long): Pair<Attitude, String>? {
        poseSource?.pose()?.let { return it to "phone_imu" }
        if (!feedbackVerified) return null
        val a = driver?.attitude?.value ?: return null
        return if (now - a.timestampMs < 1000) a to "feedback" else null
    }

    private fun updateFromFeedbackLocked(now: Long) {
        val fb = freshFeedbackLocked(now)
        if (fb != null) {
            val a = fb.first
            val prev = fbPrev
            if (prev != null && a.timestampMs > prev.timestampMs) {
                val sec = (a.timestampMs - prev.timestampMs) / 1000f
                rateYaw += 0.5f * (ImuMath.wrap180(a.yaw - prev.yaw) / sec - rateYaw)
                ratePitch += 0.5f * ((a.pitch - prev.pitch) / sec - ratePitch)
                rateRoll += 0.5f * (ImuMath.wrap180(a.roll - prev.roll) / sec - rateRoll)
            }
            if (prev == null || a.timestampMs != prev.timestampMs) fbPrev = a
            estYaw = a.yaw; estPitch = a.pitch; estRoll = a.roll; positionKnown = true
            fbSource = fb.second
            return
        }
        val had = fbSource
        fbSource = null; fbPrev = null; rateYaw = 0f; ratePitch = 0f; rateRoll = 0f
        if (had != null && (move?.closedLoop == true || rollGoal != null || calibrator != null)) {
            // measured positioning cannot continue blind: stop it (no latch, the operator can retry)
            if (calibrator != null) { calibrator = null; calibStatus = calibStatus.copy(state = "failed", error = "no_imu") }
            if (move != null) lastMove = MoveResult("feedback_lost", null, true)
            move = null; sequence = null; rollGoal = null
            val dv = driver
            if (dv != null && wasMoving) { dv.stop(); wasMoving = false }
            yawSmoother.reset(); pitchSmoother.reset()
        } else if (had == "feedback" && wasMoving) {
            setFaultLocked("feedback_lost")
        } else if (poseSource == null && feedbackVerified && driver?.attitude?.value != null && wasMoving) {
            setFaultLocked("feedback_lost")
        }
    }

    /** Roll speed control is used only with a measured horizon and a roll axis that responded. */
    private fun closedRollLocked(): Boolean = calibration?.rollGain != null && poseSource?.pose() != null

    private fun latencySec(): Float = ((calibration?.latencyMs ?: 150).coerceIn(30, 600)) / 1000f

    /** Trajectory + correction, then settling on the target. Null when the move was aborted. */
    private fun closedLoopVelocityLocked(mv: MovePlan, now: Long): Pair<Float, Float>? {
        val c = config
        val lat = latencySec()
        val stepSec = tickMs / 1000f
        val end = mv.startMs + mv.durationMs
        if (runawayLocked(mv)) return null
        if (now < end) {
            fun at(ms: Long): Float = mv.easing.apply(((ms - mv.startMs).toFloat() / mv.durationMs).coerceIn(0f, 1f))
            val e0 = at(now); val e1 = at(now + tickMs)
            // compare the measurement with where the camera should have been one latency ago
            val eLag = at(now - (lat * 1000).toLong())
            val ffYaw = (lerp(mv.from.yaw, mv.to.yaw, e1) - lerp(mv.from.yaw, mv.to.yaw, e0)) / stepSec
            val ffPitch = (lerp(mv.from.pitch, mv.to.pitch, e1) - lerp(mv.from.pitch, mv.to.pitch, e0)) / stepSec
            val vy = ffYaw + TRAJ_GAIN * (lerp(mv.from.yaw, mv.to.yaw, eLag) - estYaw)
            val vp = ffPitch + TRAJ_GAIN * (lerp(mv.from.pitch, mv.to.pitch, eLag) - estPitch)
            return vy.coerceIn(-c.maxSpeedDps, c.maxSpeedDps) to vp.coerceIn(-c.maxSpeedDps, c.maxSpeedDps)
        }
        // settle: proportional approach with a small minimum speed, stable for the measured latency
        val k = min(2.5f, 0.5f / lat)
        val ey = mv.to.yaw - estYaw
        val ep = mv.to.pitch - estPitch
        val inside = abs(ey) <= SETTLE_TOL && abs(ep) <= SETTLE_TOL
        mv.settledTicks = if (inside) mv.settledTicks + 1 else 0
        if (mv.settledTicks >= 3) { finishMoveLocked(now); return 0f to 0f }
        if (now - end > SETTLE_TIMEOUT_MS) { finishMoveLocked(now, "settle_timeout"); return 0f to 0f }
        fun settle(e: Float): Float {
            if (abs(e) <= SETTLE_TOL * 0.6f) return 0f
            val v = (k * e).coerceIn(-SETTLE_MAX_DPS, SETTLE_MAX_DPS)
            return if (abs(v) < SETTLE_MIN_DPS) Math.copySign(SETTLE_MIN_DPS, e) else v
        }
        return settle(ey) to settle(ep)
    }

    private fun rollVelocityLocked(g: RollGoal, now: Long): Float {
        val e = g.target - estRoll
        if (abs(e) <= 0.25f) g.settledTicks++ else g.settledTicks = 0
        if (g.settledTicks >= 3 || now > g.deadlineMs) {
            lastMove = MoveResult(if (g.settledTicks >= 3) "reached" else "settle_timeout", abs(e), true)
            rollGoal = null
            return 0f
        }
        if (abs(e) <= 0.15f) return 0f
        val v = (min(2.5f, 0.5f / latencySec()) * e).coerceIn(-5f, 5f)
        return if (abs(v) < 0.6f) Math.copySign(0.6f, e) else v
    }

    /** The error grew far beyond the original distance: the axis runs the wrong way. */
    private fun runawayLocked(mv: MovePlan): Boolean {
        val bad = abs(mv.to.yaw - estYaw) > mv.startDistYaw + RUNAWAY_DEG || abs(mv.to.pitch - estPitch) > mv.startDistPitch + RUNAWAY_DEG
        if (bad) setFaultLocked("wrong_direction")
        return bad
    }

    /**
     * Commanded one way, measured clearly the other way → stop (wrong sign, or a hand on the gimbal).
     * Immediate once the camera is also further from the target than at the start, otherwise after
     * a while (the reversal right after a direction change is normal because of the latency).
     */
    private fun checkWrongDirectionLocked(mv: MovePlan, now: Long, vYaw: Float, vPitch: Float) {
        val limit = 700L + (latencySec() * 1000).toLong()
        fun check(i: Int, cmd: Float, rate: Float, err: Float, startDist: Float) {
            if (abs(cmd) > 4f && abs(rate) > 2f && cmd * rate < 0f) {
                if (err > startDist + 3f) { setFaultLocked("wrong_direction"); return }
                if (wrongSince[i] < 0) wrongSince[i] = now
                else if (now - wrongSince[i] > limit) setFaultLocked("wrong_direction")
            } else wrongSince[i] = -1L
        }
        check(0, vYaw, rateYaw, abs(mv.to.yaw - estYaw), mv.startDistYaw)
        if (fault == null) check(1, vPitch, ratePitch, abs(mv.to.pitch - estPitch), mv.startDistPitch)
    }

    private fun runCalibrationLocked(cal: AxisCalibrator, now: Long, d: GimbalDriver) {
        mode = MotionMode.CALIBRATE
        val pose = if (fbSource == "phone_imu") poseSource?.pose() else null
        when (val out = cal.step(now, pose)) {
            is AxisCalibrator.Outcome.Running -> {
                calibStatus = calibStatus.copy(stage = cal.stage, progress = cal.progress * 0.9f)
                val k = out.command
                if (k.zero) stopIfMovingLocked(d)
                else {
                    // raw, unscaled command: this is exactly what the calibration measures
                    d.sendSpeed(k.yaw, k.pitch, k.roll, commandWindowMs)
                    wasMoving = true
                }
            }
            is AxisCalibrator.Outcome.Done -> {
                calibrator = null
                stopIfMovingLocked(d)
                calibration = out.calibration
                onCalibrated?.invoke(out.calibration)
                calibStatus = CalibrationStatus(state = "done", stage = "verify", progress = 0.95f, report = out.axes)
                // first real check: closed-loop return to where the calibration started
                val o = cal.origin
                startMoveLocked(PoseDto(o?.yaw ?: estYaw, o?.pitch ?: estPitch, estRoll), 800, Easing.SMOOTH, verify = true)
            }
            is AxisCalibrator.Outcome.Failed -> {
                calibrator = null
                stopIfMovingLocked(d)
                calibStatus = calibStatus.copy(state = "failed", error = out.reason, axis = out.axis?.name?.lowercase(), progress = 0f)
            }
        }
    }

    private fun checkStallLocked(now: Long, vYaw: Float, vPitch: Float, d: GimbalDriver) {
        if (fbSource == "phone_imu" && calibration == null) return  // real speed unknown before calibration
        val a = freshFeedbackLocked(now)?.first ?: return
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
        if (move != null) lastMove = MoveResult("stopped", null, move!!.closedLoop)
        if (calibrator != null) { calibrator = null; calibStatus = calibStatus.copy(state = "failed", error = "stopped") }
        move = null; sequence = null; panorama = null; rollGoal = null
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
        if (calibrator != null) { calibrator = null; calibStatus = calibStatus.copy(state = "failed", error = "stopped") }
        move = null; sequence = null; panorama = null; rollGoal = null
        yawSmoother.reset(); pitchSmoother.reset()
        wasMoving = false
        stallSince = -1L
    }

    private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t

    companion object {
        const val TRAJ_GAIN = 1.5f
        const val SETTLE_TOL = 0.5f
        const val SETTLE_MIN_DPS = 0.8f
        const val SETTLE_MAX_DPS = 12f
        const val SETTLE_TIMEOUT_MS = 3000L
        const val RUNAWAY_DEG = 12f
    }
}
