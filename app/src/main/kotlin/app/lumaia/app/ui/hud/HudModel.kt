package app.lumaia.app.ui.hud

import app.lumaia.core.geometry.ScaleMode
import app.lumaia.core.model.SystemState
import kotlin.math.roundToInt

enum class HudPanel { PAIR, GIMBAL, FOCUS, EXPOSURE, SETTINGS }

/** Everything the camera screen shows, already reduced to display values. Pure data: easy to test and preview. */
data class HudState(
    val cameraActive: Boolean = true,
    val cameraError: String? = null,
    val resolution: String = "1080p",
    val fps: Int = 30,
    val iso: Int? = null,
    val isoManual: Boolean = false,
    val shutter: String? = null,
    val shutterManual: Boolean = false,
    val wb: String = "AWB",
    val focus: String = "AF",
    val batteryPct: Int? = null,
    val charging: Boolean = false,
    val tempC: Float? = null,
    val thermal: Int = 0,
    val ip: String? = null,
    val port: Int = 8080,
    val netWeak: Boolean = false,
    val recording: Boolean = false,
    val recordMs: Long = 0,
    val minutesLeft: Int? = null,
    val audioPeaksDb: List<Float> = emptyList(),
    val audioRunning: Boolean = false,
    val clients: Int = 0,
    val controller: String? = null,
    val codec: String = "H.264",
    val bitrateMbps: Int = 20,
    val zoom: Float = 1f,
    val zoomMin: Float = 1f,
    val zoomMax: Float = 1f,
    val lensCount: Int = 1,
    val gimbalLink: String = "unavailable",
    val gimbalArmed: Boolean = false,
    val gimbalEstop: Boolean = false,
    val grid: Boolean = false,
    val scaleMode: ScaleMode = ScaleMode.FIT,
    /** Size of the frame as drawn on screen (after rotation); 0 until the first frame arrives. */
    val frameW: Int = 0,
    val frameH: Int = 0,
    val warnings: List<String> = emptyList(),
    val gimbalFault: String? = null,
    val streamError: String? = null,
    val panel: HudPanel? = null,
) {
    val gimbalConnected: Boolean get() = gimbalLink == "connected"
    val canZoom: Boolean get() = zoomMax > zoomMin + 0.01f
    val canSwitchLens: Boolean get() = lensCount > 1 && !recording
    val format: String get() = "$codec · $resolution$fps · $bitrateMbps Mb/s"
}

/** Display formatting, shared by the HUD and its tests. */
object Fmt {
    fun resolution(w: Int, h: Int): String = when {
        w >= 3840 || h >= 2160 -> "4K"
        h >= 1080 || w >= 1920 -> "1080p"
        h >= 720 || w >= 1280 -> "720p"
        else -> "${minOf(w, h)}p"
    }

    /** 1/50, 1/1000, 0.5s … from an exposure time in nanoseconds. */
    fun shutter(ns: Long?): String? {
        if (ns == null || ns <= 0) return null
        val s = ns / 1e9
        return if (s >= 0.3) (if (s >= 1) "%.0fs".format(s) else "%.1fs".format(s)) else "1/${(1 / s).roundToInt()}"
    }

    fun wb(mode: String, kelvin: Int): String = when (mode) {
        "auto" -> "AWB"
        "manual" -> "${kelvin}K"
        "daylight" -> "WB DAY"
        "cloudy-daylight", "cloudy" -> "WB CLD"
        "incandescent" -> "WB TUNG"
        "fluorescent" -> "WB FLUO"
        "warm-fluorescent" -> "WB WFL"
        "twilight" -> "WB TWI"
        "shade" -> "WB SHD"
        else -> "WB"
    }

    fun codec(c: String): String = if (c.lowercase() in setOf("hevc", "h265", "h.265")) "H.265" else "H.264"

    /** HH:MM:SS recording timecode. */
    fun timecode(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return "%02d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60)
    }

    fun zoom(z: Float): String = if (z < 10f) "%.1f×".format(z) else "%.0f×".format(z)

    fun focus(mode: String): String = when (mode) { "manual" -> "MF"; "locked" -> "AF-L"; else -> "AF" }

    /** Linear 0..1 meter position from a peak level in dBFS (−60 dB … 0 dB). */
    fun meter(db: Float): Float = if (db.isNaN()) 0f else ((db + 60f) / 60f).coerceIn(0f, 1f)

    fun hudState(
        st: SystemState, clients: Int, controller: String?, peaksDb: List<Float>,
        frameW: Int, frameH: Int, grid: Boolean, scaleMode: ScaleMode, panel: HudPanel?,
    ): HudState {
        val c = st.camera
        val manualExposure = c.exposureMode == "manual"
        return HudState(
            cameraActive = c.active, cameraError = c.error,
            resolution = resolution(c.recordWidth, c.recordHeight), fps = c.fps,
            iso = if (manualExposure) c.manualIso ?: c.iso else c.iso, isoManual = manualExposure,
            shutter = shutter(if (manualExposure) c.manualExposureNs ?: c.exposureNs else c.exposureNs), shutterManual = manualExposure,
            wb = wb(c.wbMode, c.wbKelvin), focus = focus(c.focusMode),
            batteryPct = st.device.batteryPct, charging = st.device.charging, tempC = st.device.batteryTempC, thermal = st.device.thermalStatus,
            ip = st.network.ip, port = st.network.port, netWeak = st.network.warnings.any { it == "band_24ghz" || it == "weak_signal" },
            recording = st.recording.recording, recordMs = st.recording.durationMs, minutesLeft = st.device.recordMinutesLeft,
            audioPeaksDb = peaksDb, audioRunning = st.audio.running,
            clients = clients, controller = controller,
            codec = codec(c.codec), bitrateMbps = c.recordBitrateMbps,
            zoom = c.zoom, zoomMin = c.caps?.zoomMin ?: 1f, zoomMax = c.caps?.zoomMax ?: 1f,
            lensCount = c.lenses.size,
            gimbalLink = st.gimbal.link, gimbalArmed = st.gimbal.armed, gimbalEstop = st.gimbal.estop,
            grid = grid, scaleMode = scaleMode, frameW = frameW, frameH = frameH,
            warnings = (if (!c.scan.backAvailable) listOf("no_back_camera") else emptyList()) + st.network.warnings, gimbalFault = st.gimbal.fault, streamError = st.stream.error,
            panel = panel,
        )
    }

    /** Next zoom step (×1.25) within the lens range; [direction] is +1 or −1. */
    fun zoomStep(current: Float, min: Float, max: Float, direction: Int): Float {
        val next = if (direction > 0) current * 1.25f else current / 1.25f
        val snapped = if (kotlin.math.abs(next - 1f) < 0.06f) 1f else next
        return snapped.coerceIn(min, max)
    }
}
