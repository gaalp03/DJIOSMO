package app.lumaia.diagnostics

import android.app.Application
import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.provider.MediaStore
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.lumaia.core.motion.GimbalLink
import app.lumaia.gimbal.BleLog
import app.lumaia.gimbal.BleScanner
import app.lumaia.gimbal.OsmoMobileBleDriver
import app.lumaia.gimbal.OsmoTuning
import app.lumaia.gimbal.ProtocolVerdict
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class DiagViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("diag", Context.MODE_PRIVATE)
    val log = BleLog()
    val scanner = BleScanner(app, log)
    val driver = OsmoMobileBleDriver(app, log, OsmoTuning(
        speedUnitsPerDps = prefs.getFloat("speedUnits", 10f),
        attitudeVerified = prefs.getBoolean("attitudeVerified", false),
    ))

    private val _armed = MutableStateFlow(false)
    val armed: StateFlow<Boolean> = _armed

    val speedDps = MutableStateFlow(10)
    val speedUnits = MutableStateFlow(prefs.getFloat("speedUnits", 10f).toInt())
    val lastFrame = MutableStateFlow("")
    val observations = MutableStateFlow<List<String>>(emptyList())
    private var hold: Job? = null

    init {
        log.i("Lumaia Gimbal Diag ${BuildInfo.text()}")
        viewModelScope.launch { driver.link.collect { if (it != GimbalLink.CONNECTED) disarm("link $it") } }
    }

    fun connect(address: String) { scanner.stop(); disarm("connect"); driver.connect(address) }
    fun disconnect() { disarm("disconnect"); driver.disconnect() }

    /** The motor test unlocks only after the read-only phase proved the framing: valid DUML frames received. */
    fun readOnlyPassed(): Boolean = driver.link.value == GimbalLink.CONNECTED &&
        driver.report.value?.verdict == ProtocolVerdict.CANDIDATE && driver.stats.value.crcOk > 0

    fun arm() {
        if (!readOnlyPassed()) { log.w("arm refused: read-only check not passed"); return }
        driver.motionAllowed = true
        _armed.value = true
        log.w("MOTOR TEST ARMED by user")
    }
    fun disarm(reason: String) {
        hold?.cancel(); hold = null
        if (_armed.value) { driver.stop(); log.i("disarmed ($reason)") }
        driver.motionAllowed = false
        _armed.value = false
    }

    /** Sends speed commands while the button is held; hard limit of 3 s continuous motion. */
    fun startHold(yawSign: Int, pitchSign: Int) {
        if (!_armed.value) return
        hold?.cancel()
        hold = viewModelScope.launch {
            val y = yawSign * speedDps.value.toFloat(); val p = pitchSign * speedDps.value.toFloat()
            lastFrame.value = driver.describeSpeedFrame(y, p)
            log.i("hold yaw=$y°/s pitch=$p°/s frame=${lastFrame.value}")
            val t0 = System.currentTimeMillis()
            while (isActive && System.currentTimeMillis() - t0 < 3000) {
                if (!driver.sendSpeed(y, p, 0f, 300)) { log.w("send failed – link not ready"); break }
                delay(100)
            }
            driver.stop()
        }
    }

    fun endHold() { hold?.cancel(); hold = null; if (_armed.value) driver.stop() }

    fun step(yawDeg: Float, pitchDeg: Float) {
        if (!_armed.value) return
        log.i("relative step yaw=$yawDeg pitch=$pitchDeg")
        driver.sendRelative(yawDeg, pitchDeg, 0f, 1000)
    }

    fun emergencyStop() {
        hold?.cancel(); hold = null
        driver.stop(); driver.stop()   // written only if movement was actually sent (WriteGate)
        log.w("EMERGENCY STOP")
        disarm("estop")
    }

    fun setSpeedUnits(v: Int) {
        speedUnits.value = v
        prefs.edit().putFloat("speedUnits", v.toFloat()).apply()
        driver.tuning = driver.tuning.copy(speedUnitsPerDps = v.toFloat())
    }

    fun setAttitudeVerified(ok: Boolean) {
        prefs.edit().putBoolean("attitudeVerified", ok).apply()
        driver.tuning = driver.tuning.copy(attitudeVerified = ok)
        log.w("user marked candidate attitude decoding as ${if (ok) "VERIFIED" else "NOT matching"}")
    }

    fun observe(text: String) {
        val line = "${SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())} speed=${speedDps.value}°/s units=${speedUnits.value} frame=${lastFrame.value} → $text"
        observations.value = observations.value + line
        log.i("OBSERVATION: $line")
    }

    fun reportText(): String = buildString {
        appendLine("Lumaia Remote – gimbal diagnostic report")
        appendLine(BuildInfo.text())
        appendLine("Time: ${Date()}")
        appendLine()
        appendLine(driver.report.value?.toText() ?: "No GATT report (not connected)")
        val s = driver.stats.value
        appendLine("Notify: chunks=${s.chunks} bytes=${s.bytes} frames=${s.frames} crcOk=${s.crcOk} crcBad=${s.crcBad}")
        appendLine("Commands seen: ${s.commands}")
        val w = driver.writes.value
        appendLine("Command frames written to gimbal: ${w.written} (held back by listen-only gate: ${w.blocked})")
        appendLine("Read-only check passed: ${readOnlyPassed()}")
        driver.battery.value?.let { appendLine("Battery (decoded): ${it.level}% charging=${it.charging}") }
        driver.candidateAttitude.value?.let { appendLine("Candidate attitude (UNVERIFIED): yaw=${it.yaw} pitch=${it.pitch} roll=${it.roll}") }
        appendLine("Attitude verified by user: ${driver.tuning.attitudeVerified}")
        appendLine("Speed units per °/s: ${driver.tuning.speedUnitsPerDps}")
        appendLine()
        appendLine("Observations:")
        observations.value.forEach { appendLine("  $it") }
        appendLine()
        appendLine("Last frames:")
        s.lastFrames.forEach { appendLine("  $it") }
        appendLine()
        appendLine("Log:")
        append(log.export())
    }

    fun writeShareFile(): File {
        val dir = File(getApplication<Application>().cacheDir, "reports").apply { mkdirs() }
        return File(dir, fileName()).apply { writeText(reportText()) }
    }

    fun saveToDownloads(): String? = runCatching {
        val ctx = getApplication<Application>()
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName())
            put(MediaStore.Downloads.MIME_TYPE, "text/plain")
            put(MediaStore.Downloads.RELATIVE_PATH, "Download/LumaiaRemote")
        }
        val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
        ctx.contentResolver.openOutputStream(uri)?.use { it.write(reportText().toByteArray()) }
        "Download/LumaiaRemote/${values.getAsString(MediaStore.Downloads.DISPLAY_NAME)}"
    }.getOrNull()

    private fun fileName() = "lumaia-gimbal-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".txt"

    override fun onCleared() { emergencyStop(); scanner.stop(); driver.release() }
}

object BuildInfo {
    fun text() = "device=${Build.MANUFACTURER} ${Build.MODEL} android=${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) app=${BuildConfig.VERSION_NAME}"
}
