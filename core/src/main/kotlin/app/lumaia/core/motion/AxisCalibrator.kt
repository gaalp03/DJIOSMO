package app.lumaia.core.motion

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sign

enum class Axis { YAW, PITCH, ROLL }

/**
 * Measured relation between the speed command and the real motion of each axis.
 *
 * A gain is the commanded °/s (as the driver understands it) that makes the camera really turn
 * 1 °/s in the positive direction (pan right, tilt up, horizon +). Negative = the axis runs the
 * other way. Measured with the phone's own rotation sensor, so it does not rely on any unverified
 * protocol detail besides the speed command itself.
 *
 * @param rollGain null when the roll axis did not respond to speed commands
 * @param latencyMs time from the command until the camera visibly starts to move
 */
data class AxisCalibration(
    val yawGain: Float,
    val pitchGain: Float,
    val rollGain: Float?,
    val latencyMs: Int,
    val atEpochMs: Long = 0L,
) {
    fun gain(axis: Axis): Float? = when (axis) { Axis.YAW -> yawGain; Axis.PITCH -> pitchGain; Axis.ROLL -> rollGain }

    fun encode(): String = "v1;$yawGain;$pitchGain;${rollGain ?: "x"};$latencyMs;$atEpochMs"

    companion object {
        fun decode(s: String?): AxisCalibration? {
            val p = s?.split(';') ?: return null
            if (p.size < 6 || p[0] != "v1") return null
            return runCatching {
                AxisCalibration(p[1].toFloat(), p[2].toFloat(), p[3].takeIf { it != "x" }?.toFloat(), p[4].toInt(), p[5].toLong())
            }.getOrNull()?.takeIf { it.valid() }
        }
    }

    fun valid(): Boolean = listOfNotNull(yawGain, pitchGain, rollGain).all { it.isFinite() && abs(it) in 0.1f..10f } &&
        latencyMs in 0..2000
}

/**
 * Automatic calibration: short, slow speed pulses per axis (there and back), measured with the
 * phone's rotation sensor. Returns the command for each control tick; the motion controller sends
 * it with the usual short validity window, so the gimbal stops by itself if anything goes silent.
 *
 * Safety: it waits until the camera is still, stops immediately when the camera moves much more
 * than the pulse can explain, refuses an axis that moves the wrong axis, and never exceeds a few
 * tens of degrees from the starting position.
 */
class AxisCalibrator(
    private val plan: List<Pulse> = DEFAULT_PLAN,
    private val stillToleranceDeg: Float = 0.5f,
) {
    data class Pulse(val axis: Axis, val dps: Float, val durationMs: Long, val required: Boolean)

    data class Command(val yaw: Float, val pitch: Float, val roll: Float) {
        val zero get() = yaw == 0f && pitch == 0f && roll == 0f
        companion object { val ZERO = Command(0f, 0f, 0f) }
    }

    /** Per-axis measurement, for the report. */
    data class AxisResult(val axis: Axis, val realDpsPerCmd: Float?, val there: Float, val back: Float, val latencyMs: Int?, val note: String?)

    sealed interface Outcome {
        data class Running(val command: Command) : Outcome
        data class Done(val calibration: AxisCalibration, val axes: List<AxisResult>) : Outcome
        data class Failed(val reason: String, val axis: Axis?) : Outcome
    }

    private enum class Phase { STILL, PULSE_1, COAST_1, PULSE_2, COAST_2 }

    private var index = 0
    private var phase = Phase.STILL
    private var phaseStart = -1L
    private var startedMs = -1L
    private var stillSince = -1L
    private var stillRef: Attitude? = null
    private var start: Attitude? = null
    private var direction = 1f
    private var there = 0f
    private var mid: Attitude? = null
    private var crossMax = 0f
    private var latency1: Long? = null
    private var latency2: Long? = null
    private val results = ArrayList<AxisResult>()
    private var finished: Outcome? = null

    /** Pose where the first pulse started (the calibration returns here afterwards). */
    var origin: Attitude? = null
        private set

    val stage: String get() = plan.getOrNull(index)?.axis?.name?.lowercase() ?: "done"
    val progress: Float get() = ((index + phase.ordinal / 5f) / plan.size).coerceIn(0f, 1f)

    fun step(nowMs: Long, pose: Attitude?): Outcome {
        finished?.let { return it }
        if (startedMs < 0) startedMs = nowMs
        if (pose == null) return fail("no_imu", currentAxis())
        if (nowMs - startedMs > TOTAL_TIMEOUT_MS) return fail("timeout", currentAxis())
        val p = plan.getOrNull(index) ?: return finish()
        if (phaseStart < 0) phaseStart = nowMs
        val inPhase = nowMs - phaseStart
        val expected = p.dps * p.durationMs / 1000f

        when (phase) {
            Phase.STILL -> {
                val ref = stillRef
                if (ref == null || maxDiff(ref, pose) > stillToleranceDeg) { stillRef = pose; stillSince = nowMs }
                if (nowMs - stillSince >= STILL_MS) {
                    if (p.axis == Axis.PITCH && abs(pose.pitch) > MAX_START_TILT) return fail("tilt_out_of_range", p.axis)
                    start = pose
                    if (origin == null) origin = pose
                    direction = if (value(pose, p.axis) > 0f) -1f else 1f   // first pulse towards the middle
                    crossMax = 0f; latency1 = null; latency2 = null
                    next(Phase.PULSE_1, nowMs)
                    return Outcome.Running(command(p, direction))
                }
                if (inPhase > STILL_TIMEOUT_MS) return fail("not_still", p.axis)
                return Outcome.Running(Command.ZERO)
            }
            Phase.PULSE_1, Phase.PULSE_2 -> {
                val s0 = start!!
                val ref = if (phase == Phase.PULSE_1) s0 else mid!!
                val d = delta(ref, pose, p.axis)
                // faster than 3× the commanded speed (or far away) → stop at once
                if (abs(d) > 3f * p.dps * inPhase / 1000f + 4f || abs(delta(s0, pose, p.axis)) > 3f * expected + 5f)
                    return fail("unexpected_motion", p.axis)
                crossMax = max(crossMax, cross(s0, pose, p.axis))
                if (abs(d) >= max(0.5f, 0.1f * expected)) {
                    if (phase == Phase.PULSE_1 && latency1 == null) latency1 = inPhase
                    if (phase == Phase.PULSE_2 && latency2 == null) latency2 = inPhase
                }
                if (inPhase >= p.durationMs) {
                    next(if (phase == Phase.PULSE_1) Phase.COAST_1 else Phase.COAST_2, nowMs)
                    return Outcome.Running(Command.ZERO)
                }
                return Outcome.Running(command(p, if (phase == Phase.PULSE_1) direction else -direction))
            }
            Phase.COAST_1, Phase.COAST_2 -> {
                val s0 = start!!
                if (abs(delta(s0, pose, p.axis)) > 3f * expected + 5f) return fail("unexpected_motion", p.axis)
                crossMax = max(crossMax, cross(s0, pose, p.axis))
                val ref = if (phase == Phase.COAST_1) s0 else mid!!
                val d = delta(ref, pose, p.axis)
                if (abs(d) >= max(0.5f, 0.1f * expected)) {
                    if (phase == Phase.COAST_1 && latency1 == null) latency1 = p.durationMs + inPhase
                    if (phase == Phase.COAST_2 && latency2 == null) latency2 = p.durationMs + inPhase
                }
                if (inPhase < COAST_MS) return Outcome.Running(Command.ZERO)
                if (phase == Phase.COAST_1) {
                    there = d; mid = pose
                    next(Phase.PULSE_2, nowMs)
                    return Outcome.Running(command(p, -direction))
                }
                return evaluate(p, d, expected, nowMs)
            }
        }
    }

    private fun evaluate(p: Pulse, back: Float, expected: Float, nowMs: Long): Outcome {
        val cmd1 = direction * p.dps * p.durationMs / 1000f
        val g1 = there / cmd1
        val g2 = back / -cmd1
        val noResponse = max(1f, 0.15f * expected)
        var note: String? = null
        var k: Float? = null
        when {
            // another axis moved more than this one should allow: commands go to the wrong motor
            crossMax > max(3f, 0.5f * minOf(abs(there), abs(back))) -> return fail("axis_mismatch", p.axis)
            abs(there) < noResponse && abs(back) < noResponse -> note = "no_response"
            sign(g1) != sign(g2) || abs(g1) < 1e-3f || abs(g2) < 1e-3f -> note = "inconsistent"
            max(abs(g1), abs(g2)) / minOf(abs(g1), abs(g2)) > 2.5f -> note = "inconsistent"
            else -> {
                val kk = (g1 + g2) / 2f
                if (abs(kk) !in 0.1f..10f) note = "implausible_scale" else k = kk
            }
        }
        val lat = listOfNotNull(latency1, latency2).takeIf { k != null && it.isNotEmpty() }?.let { l ->
            // the threshold is crossed a little after the real start; remove that part
            val thr = max(0.5f, 0.1f * expected)
            val rampMs = (thr / (abs(k!!) * p.dps) * 1000f).toLong()
            (l.sorted()[l.size / 2] - rampMs).coerceIn(20, 1500).toInt()
        }
        results += AxisResult(p.axis, k, there, back, lat, note)
        if (k == null && p.required) return fail(note ?: "no_response", p.axis)
        index++
        phase = Phase.STILL; phaseStart = nowMs; stillRef = null; mid = null
        return if (index >= plan.size) finish() else Outcome.Running(Command.ZERO)
    }

    private fun finish(): Outcome {
        fun gain(a: Axis) = results.firstOrNull { it.axis == a }?.realDpsPerCmd?.let { 1f / it }
        val yaw = gain(Axis.YAW); val pitch = gain(Axis.PITCH)
        if (yaw == null || pitch == null) return fail("no_response", if (yaw == null) Axis.YAW else Axis.PITCH)
        val lat = results.mapNotNull { it.latencyMs }.let { if (it.isEmpty()) 150 else it.sorted()[it.size / 2] }
        val out = Outcome.Done(AxisCalibration(yaw, pitch, gain(Axis.ROLL), lat), results.toList())
        finished = out
        return out
    }

    private fun fail(reason: String, axis: Axis?): Outcome = Outcome.Failed(reason, axis).also { finished = it }

    private fun next(ph: Phase, now: Long) { phase = ph; phaseStart = now }

    private fun currentAxis() = plan.getOrNull(index)?.axis

    private fun command(p: Pulse, dir: Float): Command {
        val v = p.dps * dir
        return when (p.axis) { Axis.YAW -> Command(v, 0f, 0f); Axis.PITCH -> Command(0f, v, 0f); Axis.ROLL -> Command(0f, 0f, v) }
    }

    private fun value(a: Attitude, axis: Axis) = when (axis) { Axis.YAW -> a.yaw; Axis.PITCH -> a.pitch; Axis.ROLL -> a.roll }

    private fun delta(from: Attitude, to: Attitude, axis: Axis): Float = when (axis) {
        Axis.YAW -> ImuMath.wrap180(to.yaw - from.yaw)
        Axis.PITCH -> to.pitch - from.pitch
        Axis.ROLL -> ImuMath.wrap180(to.roll - from.roll)
    }

    /** Largest movement on the axes that should stay put. */
    private fun cross(from: Attitude, to: Attitude, axis: Axis): Float =
        Axis.entries.filter { it != axis }.maxOf { abs(delta(from, to, it)) }

    private fun maxDiff(a: Attitude, b: Attitude) = Axis.entries.maxOf { abs(delta(a, b, it)) }

    companion object {
        val DEFAULT_PLAN = listOf(
            Pulse(Axis.YAW, 20f, 800, required = true),
            Pulse(Axis.PITCH, 15f, 600, required = true),
            Pulse(Axis.ROLL, 8f, 500, required = false),
        )
        const val STILL_MS = 500L
        const val STILL_TIMEOUT_MS = 5000L
        const val COAST_MS = 700L
        const val TOTAL_TIMEOUT_MS = 40_000L
        const val MAX_START_TILT = 35f
    }
}
