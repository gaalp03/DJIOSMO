package app.lumaia.core.motion

import app.lumaia.core.model.GimbalCalibrationDto
import kotlin.math.abs
import kotlin.math.roundToInt

/** State DTO for the controllers: progress plus the stored calibration in human terms. */
fun MotionSnapshot.calibrationDto(): GimbalCalibrationDto {
    val st = calibrationStatus
    val c = calibration
    fun scale(g: Float?) = g?.let { (100f / abs(it)).roundToInt() / 100f }
    fun dir(g: Float?) = g?.let { if (it < 0f) -1 else 1 }
    return GimbalCalibrationDto(
        state = st.state,
        stage = st.stage,
        progress = st.progress,
        error = st.error,
        errorAxis = st.axis,
        calibrated = c != null,
        atEpochMs = c?.atEpochMs?.takeIf { it > 0 },
        yawScale = scale(c?.yawGain), yawDir = dir(c?.yawGain),
        pitchScale = scale(c?.pitchGain), pitchDir = dir(c?.pitchGain),
        rollScale = scale(c?.rollGain), rollDir = dir(c?.rollGain),
        latencyMs = c?.latencyMs,
        verifyErrorDeg = st.verifyErrorDeg?.let { (it * 10f).roundToInt() / 10f },
    )
}
