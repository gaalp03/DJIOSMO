package app.lumaia.app.system

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import app.lumaia.app.BuildConfig
import app.lumaia.camera.AudioEngine
import app.lumaia.camera.CameraCatalog
import app.lumaia.camera.CameraEngine
import app.lumaia.camera.DeviceMonitor
import app.lumaia.camera.VideoRecorder
import app.lumaia.core.api.KeyValueStore
import app.lumaia.core.api.RemoteBackend
import app.lumaia.core.api.RtcBackend
import app.lumaia.core.geometry.Eptz
import app.lumaia.core.geometry.NRect
import app.lumaia.core.model.AppInfo
import app.lumaia.core.model.AudioState
import app.lumaia.core.model.BoxDto
import app.lumaia.core.model.EptzState
import app.lumaia.core.model.FeatureStatus
import app.lumaia.core.model.GimbalState
import app.lumaia.core.model.MotionConfigDto
import app.lumaia.core.model.PoseDto
import app.lumaia.core.model.RecordingState
import app.lumaia.core.model.SequenceDto
import app.lumaia.core.model.SequenceStepDto
import app.lumaia.core.model.StreamState
import app.lumaia.core.model.SystemState
import app.lumaia.core.model.Telemetry
import app.lumaia.core.model.TrackingState
import app.lumaia.core.motion.AxisCalibration
import app.lumaia.core.motion.GimbalLink
import app.lumaia.core.motion.ImuPoseTracker
import app.lumaia.core.motion.MotionController
import app.lumaia.core.motion.calibrationDto
import app.lumaia.core.motion.PanoramaParams
import app.lumaia.core.motion.PresetBook
import app.lumaia.core.protocol.ClientIdentity
import app.lumaia.core.protocol.CommandResult
import app.lumaia.core.protocol.Errors
import app.lumaia.core.protocol.JoystickInput
import app.lumaia.core.protocol.StreamProfile
import app.lumaia.core.protocol.Wire
import app.lumaia.core.tracking.CompositionController
import app.lumaia.core.util.Clock
import app.lumaia.gimbal.BleLog
import app.lumaia.gimbal.BlePermissions
import app.lumaia.gimbal.GimbalAutoPick
import app.lumaia.gimbal.BleScanner
import app.lumaia.gimbal.OsmoMobileBleDriver
import app.lumaia.gimbal.OsmoTuning
import app.lumaia.server.AuthManager
import app.lumaia.server.LumaiaServer
import app.lumaia.server.RemoteModule
import app.lumaia.server.ServerConfig
import app.lumaia.streaming.AnalysisSink
import app.lumaia.streaming.WebRtcEngine
import app.lumaia.tracking.TrackingEngine
import java.security.SecureRandom
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.tan
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlin.coroutines.resume

/**
 * Wires the independent modules together and implements [RemoteBackend] for the web server.
 *
 * Camera, recorder, streaming, gimbal, tracking and the server know nothing about each other;
 * only this class connects them. The OBS module is optional and looked up by reflection.
 */
class LumaiaSystem(private val ctx: Context) : RemoteBackend {
    val prefs = PrefsStore(ctx)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val tickExec = Executors.newSingleThreadScheduledExecutor { Thread(it, "lumaia-motion").apply { priority = Thread.MAX_PRIORITY - 1 } }

    val audio = AudioEngine(ctx)
    val recorder = VideoRecorder(ctx, audio)
    val catalog = CameraCatalog(ctx)
    val camera = CameraEngine(ctx, catalog, recorder)
    val device = DeviceMonitor(ctx)
    val network = NetworkMonitor(ctx)
    val bleLog = BleLog()
    val scanner = BleScanner(ctx, bleLog)
    val osmo = OsmoMobileBleDriver(ctx, bleLog, loadTuning())
    val motion = MotionController(Clock.System, loadMotionConfig())
    /** Phone rotation sensor = measured camera position on the gimbal (pan relative to the middle, tilt, horizon). */
    val imu = PhoneImu(ctx, ImuPoseTracker(Clock.System))
    val presets = PresetBook(prefs)
    val tracking = TrackingEngine(ctx)
    var webrtc: WebRtcEngine? = null
        private set
    private var streamError: String? = null

    val auth = AuthManager(prefs)
    val obsModule: RemoteModule? = loadOptionalModule("app.lumaia.obs.ObsModule", prefs)
    val server = LumaiaServer(ServerConfig(port = 8080, appVersion = BuildConfig.VERSION_NAME), this, auth,
        modules = listOfNotNull(obsModule))

    private val _state = MutableStateFlow(SystemState())
    override val state: StateFlow<SystemState> = _state
    private val _telemetry = MutableSharedFlow<Telemetry>(extraBufferCapacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val telemetry: Flow<Telemetry> = _telemetry
    override val rtc: RtcBackend? get() = webrtc
    override val viewerCommands: Set<String> = setOf("stream.keyframe", "gimbal.estop")

    // ---------------------------------------------------------------- mutable system settings
    @Volatile private var eptz = EptzState()
    @Volatile private var streamAudio = prefs.getBool("audio.stream", true)
    @Volatile var userMaxKbps = prefs.getInt("stream.maxKbps", 8000); private set
    @Volatile var defaultProfile = StreamProfile.fromWire(prefs.getString("stream.profile")); private set
    @Volatile var thermalAuto = prefs.getBool("thermal.auto", true)
    @Volatile private var thermalCapKbps: Int? = null
    @Volatile private var photoCount = 0
    @Volatile private var dimmed = false
    @Volatile private var trackingActuation = prefs.getString("tracking.actuation") ?: "digital"
    private val gimbalBattery = app.lumaia.core.power.BatteryEstimator(windowMs = 30 * 60_000L, minSpanMs = 5 * 60_000L)
    @Volatile private var gimbalMinutesLeft: Int? = null
    @Volatile private var physicalTrackingPaused = false
    @Volatile private var trackingPausedThermal = false
    @Volatile private var anyClientEverConnected = false
    private val startedAtMs = SystemClock.elapsedRealtime()

    // joystick (non-gimbal paths)
    @Volatile private var joyX = 0f
    @Volatile private var joyY = 0f
    @Volatile private var joyZ = 0f
    @Volatile private var joyTs = 0L
    @Volatile private var zoomRateActive = false

    // timelapse + motion detection
    @Volatile private var timelapseIntervalSec = 0
    @Volatile private var timelapseShots = 0
    @Volatile private var motionAutoRecord = false
    @Volatile private var motionAutoStarted = false
    @Volatile private var lastMotionMs = 0L

    /** Called on the main thread with user-facing events (photo saved, errors …). */
    var onEvent: ((String) -> Unit)? = null
    var onDimChanged: ((Boolean) -> Unit)? = null

    private var started = false
    private var orientationListener: android.view.OrientationEventListener? = null

    fun start() {
        if (started) return
        started = true
        motion.driver = osmo
        motion.feedbackVerified = osmo.tuning.attitudeVerified
        if (imu.available) { motion.poseSource = imu.tracker; imu.start() }
        motion.calibration = AxisCalibration.decode(prefs.getString("gimbal.calib"))
        motion.onCalibrated = { c -> savePref("gimbal.calib", c.copy(atEpochMs = System.currentTimeMillis()).encode()) }
        camera.onError = { e -> Log.w(TAG, "camera: $e"); onEvent?.invoke("camera:$e") }
        camera.onPhoto = { name -> if (name != null) photoCount++ }
        tracking.composer.composition = CompositionController.Composition.fromWire(prefs.getString("tracking.composition"))
        tracking.composer.sensitivity = prefs.getFloat("tracking.sensitivity", 0.5f)
        tracking.target = TrackingEngine.Target.fromWire(prefs.getString("tracking.target"))

        webrtc = runCatching { WebRtcEngine(ctx, audio) }.onFailure { streamError = it.message ?: "init_failed"; Log.e(TAG, "WebRTC init", it) }.getOrNull()
        webrtc?.let { w ->
            w.rotationProvider = { camera.frameRotation() }
            w.lensProvider = { app.lumaia.streaming.LensOrientation(camera.activeSensorOrientation(), camera.activeLensIsFront()) }
            w.analysisSink = object : AnalysisSink {
                override fun wantsFrame() = tracking.wantsFrame()
                override fun onAnalysisFrame(bitmap: android.graphics.Bitmap, rotation: Int, arrivalMs: Long) = tracking.analyze(bitmap, rotation, arrivalMs)
            }
            w.streamAudio = streamAudio
            applyBitrateCap()
            camera.setStreamTarget(w.surfaceTexture, w.captureWidth, w.captureHeight)
        }
        if (granted(Manifest.permission.RECORD_AUDIO)) {
            audio.start(prefs.getString("audio.source") ?: "camcorder", prefs.getString("audio.input")?.toIntOrNull())
        }
        camera.preferredLensId = prefs.getString("camera.lens")
        camera.initialize()
        scope.launch { restoreCameraSettings() }
        // Device orientation with 30° hysteresis so the image does not flip back and forth near 45°.
        orientationListener = object : android.view.OrientationEventListener(ctx) {
            override fun onOrientationChanged(o: Int) {
                if (o == ORIENTATION_UNKNOWN) return
                val q = ((o + 45) / 90 * 90) % 360
                val diff = abs(((o - q + 540) % 360) - 180)
                if (diff < 30) camera.deviceOrientation = q   // within 30° of the quadrant centre
            }
        }.also { if (it.canDetectOrientation()) it.enable() }
        device.start()
        network.start()
        network.preferredIp = prefs.getString("net.ip")
        server.start().let { port -> network.port = port; Log.i(TAG, "server on port $port") }
        _serverReady.value = true
        tickExec.scheduleAtFixedRate({ runCatching { tick() }.onFailure { Log.e(TAG, "tick", it) } }, 50, motion.tickMs, TimeUnit.MILLISECONDS)
        scope.launch { stateLoop() }
        scope.launch { telemetryLoop() }
        scope.launch { slowLoop() }
        scope.launch { server.sessions.collect { s -> if (s.clients.any { it.role.name != "OBS" }) anyClientEverConnected = true } }
        scope.launch { tracking.motionEvents.collect { t -> if (t > 0) onMotionEvent(t) } }
        prefs.getString("gimbal.address")?.let { addr ->
            if (Build.VERSION.SDK_INT < 31 || granted(Manifest.permission.BLUETOOTH_CONNECT)) osmo.connect(addr)
        }
    }

    fun shutdown() {
        orientationListener?.disable()
        motion.emergencyStop()
        runCatching { imu.stop() }
        runCatching { if (camera.isRecording()) camera.stopRecording { } }
        tickExec.shutdownNow()
        runCatching { server.stop() }
        runCatching { webrtc?.release() }
        runCatching { tracking.release() }
        runCatching { osmo.release() }
        runCatching { audio.stop() }
        runCatching { device.stop(); network.stop() }
        camera.release()
        scope.cancel()
    }

    private fun granted(p: String) = ctx.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    // ---------------------------------------------------------------- loops

    /** 20 Hz: gimbal motion engine, physical/digital tracking, ePTZ joystick, zoom watchdog. */
    private var lastTickNs = 0L
    private fun tick() {
        val now = SystemClock.elapsedRealtime()
        val ns = System.nanoTime()
        val dt = if (lastTickNs == 0L) 0.05f else ((ns - lastTickNs) / 1e9f).coerceIn(0f, 0.25f)
        lastTickNs = ns
        val joyFresh = now - joyTs <= 300

        // physical tracking demand (only real motors, only when the gimbal is ready)
        val snap = motion.snapshot()
        val gimbalReady = gimbalReady()
        if (tracking.enabled && trackingActuation == "physical" && gimbalReady && !physicalTrackingPaused && !trackingPausedThermal) {
            val (h, v) = fovs()
            val d = tracking.physicalDemand(h, v, motion.config.trackingMaxSpeedDps)
            if (d != null) motion.setTrackingDemand(d.first, d.second) else motion.clearTrackingDemand()
        } else if (snap.mode.wire == "tracking") motion.clearTrackingDemand()
        motion.tick()

        // digital pan/tilt of the stream crop: tracking first, joystick when no gimbal is in use
        var e = eptz
        if (e.enabled) {
            if (tracking.enabled && trackingActuation == "digital" && !trackingPausedThermal) {
                // eptz y is up-positive, the tracker works in image coordinates (down-positive)
                val (ox, oy) = tracking.digitalOffset(e.x, -e.y, e.zoom, dt)
                e = e.copy(x = ox, y = -oy)
            } else if (!gimbalReady && joyFresh && (joyX != 0f || joyY != 0f)) {
                val rate = 0.9f
                e = e.copy(x = (e.x + shape(joyX) * rate * dt).coerceIn(-1f, 1f), y = (e.y + shape(joyY) * rate * dt).coerceIn(-1f, 1f))
            }
            if (e != eptz) setEptz(e)
        }

        // continuous zoom from the joystick's z axis, with the same 300 ms watchdog as the motors
        val z = if (joyFresh) joyZ else 0f
        if (z != 0f) { camera.setZoomRate(z); zoomRateActive = true }
        else if (zoomRateActive) { camera.setZoomRate(0f); zoomRateActive = false }
    }

    private fun shape(v: Float): Float { val a = abs(v); return if (a < 0.08f) 0f else Math.signum(v) * ((a - 0.08f) / 0.92f).let { it * it } }

    private fun fovs(): Pair<Float, Float> {
        val full = _state.value.camera.caps?.horizontalFovDeg ?: 66f   // sensor long side
        val shortSide = Math.toDegrees(2.0 * atan(tan(Math.toRadians(full / 2.0)) * 9.0 / 16.0)).toFloat()
        val rot = camera.frameRotation()
        val portrait = rot == 90 || rot == 270
        val z = _state.value.camera.zoom.coerceAtLeast(1f) * (if (eptz.enabled) eptz.zoom else 1f)
        val h = (if (portrait) shortSide else full) / z
        val v = (if (portrait) full else shortSide) / z
        return h to v
    }

    fun gimbalReady(): Boolean {
        val s = motion.snapshot()
        return osmo.link.value == GimbalLink.CONNECTED && s.armed && !s.estop && s.fault == null
    }

    private suspend fun stateLoop() {
        while (scope.isActive) {
            runCatching { _state.value = buildState() }.onFailure { Log.e(TAG, "state", it) }
            delay(250)
        }
    }

    private suspend fun telemetryLoop() {
        while (scope.isActive) {
            runCatching {
                val lv = audio.levels.value
                val snap = motion.snapshot()
                val out = tracking.output.value
                val fresh = tracking.enabled && SystemClock.elapsedRealtime() - out.timestampMs < 600
                _telemetry.tryEmit(Telemetry(
                    ts = System.currentTimeMillis(),
                    audioPeakDb = lv.peakDb, audioRmsDb = lv.rmsDb,
                    captureFps = webrtc?.frameFps?.value ?: camera.captureFps.value,
                    zoom = camera.state.value.zoom,
                    yaw = snap.yaw, pitch = snap.pitch, gimbalMode = snap.mode.wire,
                    recordingMs = recorder.status.value.durationMs,
                    boxes = if (fresh) out.boxes.mapNotNull(::toDisplayBox) else emptyList(),
                    subject = if (fresh) out.subject?.let(::toDisplayBox) else null,
                ))
            }
            delay(80)
        }
    }

    /** 1 Hz: device status, network, thermal policy, timelapse, motion auto-record timeout. */
    private suspend fun slowLoop() {
        var lastShot = 0L
        while (scope.isActive) {
            runCatching {
                recorder.tick()
                device.recordBitrateBps = camera.state.value.recordBitrateMbps * 1_000_000L
                device.refresh()
                network.refresh()
                thermalPolicy(device.state.value.thermalStatus)
                val now = SystemClock.elapsedRealtime()
                // gimbal runtime from the drain rate of the level the gimbal itself reports
                val gb = osmo.battery.value
                gimbalMinutesLeft = if (osmo.link.value == GimbalLink.CONNECTED && gb != null) gimbalBattery.update(now, gb.level, gb.charging)
                    else { gimbalBattery.reset(); null }
                if (timelapseIntervalSec > 0 && now - lastShot >= timelapseIntervalSec * 1000L) {
                    lastShot = now; camera.capturePhoto(); timelapseShots++
                }
                if (motionAutoStarted && now - lastMotionMs > MOTION_STOP_AFTER_MS && camera.isRecording()) {
                    motionAutoStarted = false
                    camera.stopRecording { }
                }
            }
            delay(1000)
        }
    }

    private fun thermalPolicy(status: Int) {
        if (!thermalAuto) { if (thermalCapKbps != null || trackingPausedThermal) { thermalCapKbps = null; trackingPausedThermal = false; applyBitrateCap() }; return }
        val cap = when {
            status >= 4 -> 1500     // CRITICAL
            status >= 3 -> 3000     // SEVERE
            status >= 2 && thermalCapKbps != null -> thermalCapKbps // MODERATE: hold until cooled down
            else -> null
        }
        val pause = status >= 4
        // a warm phone gets fewer detector passes (~15/s → ~8/s) before anything is paused
        webrtc?.analysisIntervalMs = if (status >= 2) 125L else 66L
        if (cap != thermalCapKbps || pause != trackingPausedThermal) {
            thermalCapKbps = cap; trackingPausedThermal = pause
            if (pause) motion.clearTrackingDemand()
            applyBitrateCap()
        }
    }

    private fun applyBitrateCap() {
        val eff = thermalCapKbps?.let { minOf(it, userMaxKbps) } ?: userMaxKbps
        webrtc?.userMaxKbps = eff
    }

    private fun onMotionEvent(t: Long) {
        lastMotionMs = t
        if (motionAutoRecord && !camera.isRecording()) {
            camera.startRecording(audio.running.value) { ok -> if (ok) motionAutoStarted = true }
        }
    }

    // ---------------------------------------------------------------- state assembly

    private fun toDisplayBox(r: NRect): BoxDto? {
        val e = eptz
        val (l, t) = if (e.enabled) Eptz.fullToDisplay(r.left, r.top, e.x, e.y, e.zoom) else r.left to r.top
        val (rr, b) = if (e.enabled) Eptz.fullToDisplay(r.right, r.bottom, e.x, e.y, e.zoom) else r.right to r.bottom
        if (rr <= 0f || b <= 0f || l >= 1f || t >= 1f) return null
        return BoxDto(l, t, rr - l, b - t)
    }

    private fun buildState(): SystemState {
        val cam = camera.state.value.copy(eptz = eptz)
        val rec = recorder.status.value
        val snap = motion.snapshot()
        val net = network.state.value
        val dev = device.state.value.copy(screenDimmed = dimmed)
        val out = tracking.output.value
        val trackingAvailable = tracking.available && webrtc != null
        val warnings = net.warnings.toMutableList()
        if (dev.thermalStatus >= 4) warnings += "thermal_critical" else if (thermalCapKbps != null) warnings += "thermal"
        dev.recordMinutesLeft?.let { if (it < 10) warnings += "storage" }
        if (!anyClientEverConnected && SystemClock.elapsedRealtime() - startedAtMs > 120_000 && net.ip != null) warnings += "no_clients"
        return SystemState(
            app = AppInfo(version = BuildConfig.VERSION_NAME, deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}", androidVersion = Build.VERSION.RELEASE),
            camera = cam,
            recording = RecordingState(recording = rec.recording, startedAtEpochMs = rec.startedAtEpochMs, durationMs = rec.durationMs,
                fileName = rec.fileName, bytesWritten = rec.bytes, lastFile = rec.lastFile, lastError = rec.error, photoCount = photoCount),
            audio = AudioState(inputs = audio.inputs(), selectedInputId = audio.preferredInputId, source = audio.source,
                channels = audio.channels, sampleRate = audio.sampleRate, streamAudio = streamAudio, running = audio.running.value, error = audio.error.value),
            stream = StreamState(available = webrtc != null, defaultProfile = defaultProfile.wire, maxBitrateKbps = userMaxKbps,
                maxSessions = webrtc?.maxSessions ?: 0, sessions = webrtc?.stats?.value ?: emptyList(), error = streamError),
            gimbal = GimbalState(driverId = osmo.id, driverName = osmo.displayName, experimental = osmo.experimental,
                link = if (osmo.link.value == GimbalLink.DISCONNECTED && scanner.scanning.value) "scanning" else osmo.link.value.name.lowercase(),
                deviceName = osmo.deviceName, armed = snap.armed, mode = snap.mode.wire,
                estop = snap.estop, yaw = snap.yaw, pitch = snap.pitch, roll = snap.roll, positionSource = snap.positionSource,
                imuAvailable = imu.available, homeSet = snap.homeSet, calibration = snap.calibrationDto(),
                lastMove = snap.lastMove?.outcome, lastMoveErrorDeg = snap.lastMove?.errorDeg,
                battery = osmo.battery.value?.level, charging = osmo.battery.value?.charging, batteryMinutesLeft = gimbalMinutesLeft, fault = snap.fault, message = osmo.message.value ?: gimbalNotice,
                caps = osmo.caps, presets = presets.all(), sequences = presets.sequences(), config = motion.config),
            tracking = TrackingState(available = trackingAvailable, enabled = tracking.enabled, target = tracking.target.wire,
                actuation = trackingActuation, composition = tracking.composer.composition.wire, sensitivity = tracking.composer.sensitivity,
                locked = out.subject != null, status = if (tracking.enabled) out.status else "idle",
                subject = out.subject?.let(::toDisplayBox), detectorFps = out.detectorFps, detectMs = out.detectMs,
                error = tracking.error.value ?: if (trackingPausedThermal && tracking.enabled) "thermal_pause" else null,
                motionDetect = tracking.motionDetection, motionAutoRecord = motionAutoRecord, motionLevel = out.motionLevel,
                timelapseIntervalSec = timelapseIntervalSec, timelapseShots = timelapseShots),
            device = dev,
            network = net.copy(warnings = warnings),
            features = features(trackingAvailable),
        )
    }

    private fun features(trackingAvailable: Boolean): List<FeatureStatus> {
        val hw = "hw_test_pending"
        return listOf(
            FeatureStatus("camera.controls", "implemented", hw),
            camera.state.value.scan.let { sc ->
                if (sc.backAvailable) FeatureStatus("camera.back", "implemented", "back camera found (ids: ${sc.listedIds.joinToString(",")})")
                else FeatureStatus("camera.back", "unavailable", "Android lists no usable back camera (ids: ${sc.listedIds.joinToString(",").ifEmpty { "-" }}" +
                    (if (sc.failed.isEmpty()) "" else "; unreadable: " + sc.failed.entries.joinToString { "${it.key} ${it.value}" }) + ") – 4K needs the back camera")
            },
            FeatureStatus("record.local", "implemented", hw),
            FeatureStatus("record.hdr", "not_implemented", "HDR profiles are only reported"),
            FeatureStatus("stream.webrtc", if (webrtc != null) "implemented" else "unavailable", streamError ?: hw),
            FeatureStatus("stream.srt_rtsp", "not_implemented", "WebRTC + OBS Browser Source is used instead"),
            FeatureStatus("audio.stream", "experimental", "shared microphone capture injected into WebRTC; $hw"),
            FeatureStatus("gimbal.osmo_ble", "experimental", "unofficial protocol; speed command moved an Osmo Mobile SE in the owner's diagnostic test (2026-12-18), not yet tested from this app"),
            FeatureStatus("gimbal.attitude", if (osmo.tuning.attitudeVerified) "experimental" else "unsupported", if (osmo.tuning.attitudeVerified) "verified by owner" else "decode not verified"),
            FeatureStatus("gimbal.position", if (imu.available) "experimental" else "unavailable",
                if (imu.available) "phone rotation sensor as position feedback (tilt and horizon from gravity, pan relative to the middle); $hw" else "no game rotation vector sensor"),
            FeatureStatus("gimbal.calibration", if (imu.available) "experimental" else "unavailable", "automatic: slow speed pulses per axis measured by the phone sensor; $hw"),
            FeatureStatus("gimbal.recenter", if (imu.available) "experimental" else "unavailable", "closed-loop speed control to the middle / presets, needs calibration; $hw"),
            FeatureStatus("gimbal.absolute_frame", "unsupported", "absolute angle command not verified on the Osmo Mobile SE – not used"),
            FeatureStatus("gimbal.horizon", "experimental", if (motion.calibration?.rollGain != null) "roll speed levelled by the phone's gravity sensor; $hw" else "relative roll command (unverified); $hw"),
            FeatureStatus("gimbal.orientation_switch", "unsupported", "no documented command"),
            FeatureStatus("tracking.detection", if (trackingAvailable) "implemented" else "unavailable", hw),
            FeatureStatus("tracking.digital", if (trackingAvailable) "implemented" else "unavailable", "stream crop only"),
            FeatureStatus("tracking.physical", "experimental", "requires a verified, armed gimbal"),
            FeatureStatus("timelapse.photo", "implemented", "interval photos; $hw"),
            FeatureStatus("motion.detect", "implemented", hw),
            FeatureStatus("obs.module", if (obsModule != null) "implemented" else "unavailable", if (obsModule == null) "not in this build" else null),
        )
    }

    // ---------------------------------------------------------------- RemoteBackend

    override fun onJoystick(input: JoystickInput, client: ClientIdentity) {
        joyX = input.x; joyY = input.y; joyZ = input.z; joyTs = SystemClock.elapsedRealtime()
        if (gimbalReady()) motion.setJoystick(input.x, input.y, input.seq)
    }

    override fun onControllerLost(reason: String) {
        joyX = 0f; joyY = 0f; joyZ = 0f; joyTs = 0L
        motion.haltNow()
        motion.resetJoystickSequence()
        motion.clearTrackingDemand()
        if (tracking.enabled && trackingActuation == "physical") physicalTrackingPaused = true
        camera.setZoomRate(0f)
        Log.i(TAG, "controller lost: $reason – all motion stopped")
    }

    override suspend fun executeCommand(name: String, args: JsonObject, client: ClientIdentity): CommandResult = try {
        dispatch(name, args)
    } catch (t: Throwable) {
        Log.w(TAG, "command $name failed", t); CommandResult.fail(Errors.INTERNAL)
    }

    private val ok = CommandResult.OK
    private fun bad() = CommandResult.fail(Errors.BAD_ARGS)
    private fun unsupported() = CommandResult.fail(Errors.UNSUPPORTED)
    private fun caps() = camera.state.value.caps

    private suspend fun dispatch(name: String, a: JsonObject): CommandResult { return when (name) {
        // ---- camera
        "camera.lens" -> { val id = a.str("id") ?: return bad()
            if (camera.isRecording()) CommandResult.fail(Errors.RECORDING_ACTIVE)
            else if (camera.state.value.lenses.none { it.id == id }) bad() else { camera.selectLens(id); savePref("camera.lens", id); ok } }
        "camera.rescan" -> { camera.rescan(); ok }
        "camera.zoom" -> { a.float("ratio")?.let { camera.setZoom(it) } ?: a.float("rate")?.let { camera.setZoomRate(it.coerceIn(-1f, 1f)) } ?: return bad(); ok }
        "camera.focus.tap" -> { val (x, y) = point(a) ?: return bad(); if (caps()?.tapToFocus != true) unsupported() else { camera.tapFocus(x, y); ok } }
        "camera.focus.mode" -> { val m = a.str("mode") ?: return bad(); if (m !in setOf("auto", "locked", "manual")) bad() else if (m == "manual" && caps()?.manualFocus != true) unsupported() else { camera.setFocusMode(m); ok } }
        "camera.focus.manual" -> { val v = a.float("value") ?: return bad(); if (caps()?.manualFocus != true) unsupported() else { camera.setManualFocus(v.coerceIn(0f, 1f)); ok } }
        "camera.ev" -> { val i = a.int("index") ?: return bad(); camera.setEv(i); savePref("camera.ev", i.toString()); ok }
        "camera.ae.lock" -> { val l = a.bool("locked") ?: return bad(); if (caps()?.aeLock != true) unsupported() else { camera.setAeLock(l); ok } }
        "camera.awb.lock" -> { val l = a.bool("locked") ?: return bad(); if (caps()?.awbLock != true) unsupported() else { camera.setAwbLock(l); ok } }
        "camera.exposure.mode" -> { val m = a.str("mode") ?: return bad(); if (m == "manual" && caps()?.manualSensor != true) unsupported() else { camera.setExposureMode(m); ok } }
        "camera.exposure.manual" -> { if (caps()?.manualSensor != true) unsupported() else { camera.setManualExposure(a.int("iso"), a.long("exposureNs")); ok } }
        "camera.wb.mode" -> { val m = a.str("mode") ?: return bad(); val c = caps() ?: return CommandResult.fail(Errors.NOT_READY)
            if (m != "manual" && m !in c.awbModes || m == "manual" && !c.manualWhiteBalance) unsupported() else { camera.setWbMode(m); savePref("camera.wb", m); ok } }
        "camera.wb.kelvin" -> { val k = a.int("kelvin") ?: return bad(); if (caps()?.manualWhiteBalance != true) unsupported() else { camera.setWbKelvin(k.coerceIn(2000, 10000)); savePref("camera.kelvin", k.toString()); ok } }
        "camera.stabilization" -> { val m = a.str("mode") ?: return bad(); if (m !in (caps()?.stabilizationModes ?: emptyList())) unsupported() else { camera.setStabilization(m); savePref("camera.stab", m); ok } }
        "camera.ois" -> { val e = a.bool("enabled") ?: return bad(); if (caps()?.ois != true) unsupported() else { camera.setOis(e); ok } }
        "camera.torch" -> { val e = a.bool("enabled") ?: return bad(); if (caps()?.flash != true) unsupported() else { camera.setTorch(e); ok } }
        "camera.fps" -> { val f = a.int("fps") ?: return bad(); recGuard { camera.setFps(f).also { if (it) savePref("camera.fps", f.toString()) } } }
        "camera.record.size" -> { val w = a.int("width") ?: return bad(); val h = a.int("height") ?: return bad(); recGuard { camera.setRecordSize(w, h).also { if (it) savePref("camera.size", "${w}x$h") } } }
        "camera.record.codec" -> { val c = a.str("codec") ?: return bad(); recGuard { camera.setCodec(c).also { if (it) savePref("camera.codec", c) } } }
        "camera.record.bitrate" -> { val m = a.int("mbps") ?: return bad(); recGuard { camera.setBitrate(m.coerceIn(4, 100)).also { if (it) savePref("camera.bitrate", m.toString()) } } }
        "camera.eptz" -> {
            var e = eptz
            a.bool("enabled")?.let { e = e.copy(enabled = it) }
            a.float("zoom")?.let { e = e.copy(zoom = it.coerceIn(1f, Eptz.MAX_ZOOM)) }
            a.float("x")?.let { e = e.copy(x = it.coerceIn(-1f, 1f)) }
            a.float("y")?.let { e = e.copy(y = it.coerceIn(-1f, 1f)) }
            setEptz(e); ok
        }
        "camera.orientation" -> { when (a.str("mode")) { "auto" -> camera.orientationLock = null; "landscape", "portrait" -> camera.orientationLock = a.str("mode"); else -> return bad() }
            savePref("camera.orientation", a.str("mode")); ok }

        // ---- recording / photo
        "record.start" -> startRecording()
        "record.stop" -> stopRecording()
        "record.toggle" -> if (camera.isRecording()) stopRecording() else startRecording()
        "photo.capture" -> { camera.capturePhoto(); ok }
        "timelapse.start" -> { val s = a.int("intervalSec") ?: return bad(); timelapseIntervalSec = s.coerceIn(1, 3600); timelapseShots = 0; ok }
        "timelapse.stop" -> { timelapseIntervalSec = 0; CommandResult(true, data = buildJsonObject { put("shots", timelapseShots) }) }

        // ---- audio
        "audio.input" -> { val id = a.int("id"); audio.start(audio.source, id); savePref("audio.input", id?.toString()); ok }
        "audio.source" -> { val s = a.str("source") ?: return bad(); if (s !in setOf("camcorder", "mic", "unprocessed", "voice")) bad() else if (camera.isRecording()) CommandResult.fail(Errors.RECORDING_ACTIVE) else { audio.start(s, audio.preferredInputId); savePref("audio.source", s); ok } }
        "audio.stream" -> { val e = a.bool("enabled") ?: return bad(); streamAudio = e; webrtc?.streamAudio = e; prefs.putBool("audio.stream", e); ok }

        // ---- stream
        "stream.keyframe" -> { webrtc?.requestKeyframe(); ok }
        "stream.bitrate.max" -> { val k = a.int("kbps") ?: return bad(); userMaxKbps = k.coerceIn(1000, 25000); savePref("stream.maxKbps", userMaxKbps.toString()); applyBitrateCap(); ok }
        "stream.profile.default" -> { val w = a.str("profile"); if (StreamProfile.entries.none { it.wire == w }) return bad(); val p = StreamProfile.fromWire(w); defaultProfile = p; savePref("stream.profile", p.wire); ok }

        // ---- gimbal
        "gimbal.estop" -> { motion.emergencyStop(); motion.clearTrackingDemand(); ok }
        "gimbal.rearm" -> { motion.rearm(); ok }
        "gimbal.arm" -> armGimbal()
        "gimbal.connect" -> if (findAndConnectGimbal()) ok else CommandResult.fail(Errors.GIMBAL_UNAVAILABLE)
        "gimbal.disarm" -> { motion.disarm(); osmo.motionAllowed = false; ok }
        "gimbal.recenter" -> gimbalPosition { motion.recenter() }
        "gimbal.home" -> { val measured = motion.setHome(); CommandResult(true, data = buildJsonObject { put("measured", measured) }) }
        "gimbal.automation.stop" -> { motion.stopAutomation(); ok }
        "gimbal.calibrate" -> if (!gimbalReady()) notArmed() else motion.startCalibration()?.let { CommandResult.fail(it) } ?: ok
        "gimbal.calibration.reset" -> { motion.stopAutomation(); motion.calibration = null; savePref("gimbal.calib", null); ok }
        "gimbal.horizon.level" -> when {
            !gimbalReady() -> notArmed()
            motion.calibration?.rollGain == null -> CommandResult.fail(Errors.GIMBAL_ROLL_UNAVAILABLE)
            motion.levelHorizon() -> ok
            else -> CommandResult.fail(Errors.BUSY)
        }
        "gimbal.config" -> { motion.config = mergeConfig(motion.config, a); savePref("gimbal.config", Wire.json.encodeToString(MotionConfigDto.serializer(), motion.config)); ok }
        "gimbal.horizon" -> { val d = a.float("deltaDeg") ?: return bad(); if (!gimbalReady()) notArmed() else if (motion.nudgeRoll(d.coerceIn(-5f, 5f))) ok else CommandResult.fail(Errors.BUSY) }
        "gimbal.preset.goto" -> { val p = presets.get(a.int("slot") ?: return bad()) ?: return bad(); gimbalPosition { motion.gotoPose(p.pose, p.transitionMs) } }
        "gimbal.preset.save" -> { val slot = a.int("slot") ?: return bad(); if (slot !in 1..PresetBook.SLOTS) bad() else { presets.save(slot, motion.currentPose(), a.str("name"), a.int("transitionMs")); ok } }
        "gimbal.preset.update" -> { val slot = a.int("slot") ?: return bad(); if (presets.update(slot, a.str("name"), a.int("transitionMs")) != null) ok else bad() }
        "gimbal.preset.delete" -> { presets.delete(a.int("slot") ?: return bad()); ok }
        "gimbal.sequence.runInline" -> { val steps = parseSteps(a) ?: return bad(); gimbalPosition { motion.runSequence(steps, a.bool("loop") ?: false) } }
        "gimbal.sequence.save" -> { val steps = a.array("steps") ?: return bad()
            val list = steps.mapNotNull { runCatching { Wire.json.decodeFromJsonElement(SequenceStepDto.serializer(), it) }.getOrNull() }
            if (list.isEmpty()) bad() else { presets.saveSequence(SequenceDto(a.str("id") ?: "seq${System.currentTimeMillis() % 100000}", a.str("name") ?: "Sequence", list, a.bool("loop") ?: false)); ok } }
        "gimbal.sequence.run" -> { val seq = presets.sequence(a.str("id") ?: return bad()) ?: return bad()
            val steps = seq.steps.mapNotNull { st -> presets.get(st.slot)?.let { Triple(it.pose, st.durationMs, st.holdMs) } }
            if (steps.isEmpty()) bad() else gimbalPosition { motion.runSequence(steps, seq.loop) } }
        "gimbal.sequence.delete" -> { presets.deleteSequence(a.str("id") ?: return bad()); ok }
        "gimbal.panorama.start" -> gimbalMove { motion.startPanorama(PanoramaParams(a.float("speedDps") ?: 4f, a.float("spanDeg") ?: 90f, a.bool("pingPong") ?: true)) }

        // ---- tracking (detection is on-device; physical actuation needs a ready gimbal)
        "tracking.enable" -> { val e = a.bool("enabled") ?: return bad()
            if (e && !(tracking.available && webrtc != null)) CommandResult.fail(Errors.NOT_READY) else {
                if (e && trackingActuation == "physical" && !gimbalReady()) return notArmed()
                tracking.enabled = e; physicalTrackingPaused = false
                if (!e) motion.clearTrackingDemand()
                if (e && trackingActuation == "digital" && (!eptz.enabled || eptz.zoom < 1.3f)) setEptz(eptz.copy(enabled = true, zoom = maxOf(eptz.zoom, 1.5f)))
                ok } }
        "tracking.target" -> { tracking.target = TrackingEngine.Target.fromWire(a.str("target")); savePref("tracking.target", tracking.target.wire); ok }
        "tracking.actuation" -> { val m = a.str("actuation") ?: return bad()
            if (m !in setOf("digital", "physical")) bad()
            else if (m == "physical" && !gimbalReady()) notArmed()
            else { trackingActuation = m; physicalTrackingPaused = false; motion.clearTrackingDemand(); savePref("tracking.actuation", m)
                if (m == "digital" && tracking.enabled && (!eptz.enabled || eptz.zoom < 1.3f)) setEptz(eptz.copy(enabled = true, zoom = maxOf(eptz.zoom, 1.5f)))
                ok } }
        "tracking.composition" -> { tracking.composer.composition = CompositionController.Composition.fromWire(a.str("composition")); savePref("tracking.composition", tracking.composer.composition.wire); ok }
        "tracking.sensitivity" -> { val v = a.float("value") ?: return bad(); tracking.composer.sensitivity = v.coerceIn(0f, 1f); savePref("tracking.sensitivity", v.toString()); ok }
        "tracking.select" -> { val (x, y) = point(a) ?: return bad()
            val selected = suspendCancellableCoroutine { c -> tracking.selectAt(x, y) { c.resume(it) } }
            physicalTrackingPaused = false
            CommandResult(true, data = buildJsonObject { put("selected", selected) }) }
        "tracking.clear" -> { tracking.clearSelection(); motion.clearTrackingDemand(); ok }
        "motion.detect" -> { val e = a.bool("enabled") ?: return bad(); tracking.motionDetection = e; motionAutoRecord = e && (a.bool("autoRecord") ?: false); ok }

        // ---- device
        "device.dim" -> { val e = a.bool("enabled") ?: return bad(); setDimmed(e); ok }
        else -> CommandResult.fail(Errors.UNKNOWN_COMMAND)
    } }

    /** Converts a point the viewer tapped (displayed, possibly cropped image) to the full upright frame. */
    private fun point(a: JsonObject): Pair<Float, Float>? {
        val x = a.float("x")?.coerceIn(0f, 1f) ?: return null
        val y = a.float("y")?.coerceIn(0f, 1f) ?: return null
        val e = eptz
        return if (e.enabled) Eptz.displayToFull(x, y, e.x, e.y, e.zoom) else x to y
    }

    private fun setEptz(e: EptzState) { eptz = e; webrtc?.eptz = e }

    private inline fun recGuard(block: () -> Boolean): CommandResult =
        if (camera.isRecording()) CommandResult.fail(Errors.RECORDING_ACTIVE) else if (block()) ok else unsupported()

    private fun notArmed(): CommandResult {
        val s = motion.snapshot()
        return when {
            osmo.link.value != GimbalLink.CONNECTED -> CommandResult.fail(Errors.GIMBAL_UNAVAILABLE)
            s.estop || s.fault != null -> CommandResult.fail(Errors.GIMBAL_FAULT)
            else -> CommandResult.fail(Errors.GIMBAL_NOT_ARMED)
        }
    }

    private inline fun gimbalMove(block: () -> Boolean): CommandResult = if (!gimbalReady()) notArmed() else if (block()) ok else CommandResult.fail(Errors.BUSY)

    /** Positioning moves run closed-loop on the measured pose and need a calibration first. */
    private inline fun gimbalPosition(block: () -> Boolean): CommandResult {
        if (!gimbalReady()) return notArmed()
        motion.positioningBlocker()?.let { return CommandResult.fail(it) }
        return if (block()) ok else CommandResult.fail(Errors.BUSY)
    }

    private fun armGimbal(): CommandResult {
        if (osmo.link.value != GimbalLink.CONNECTED) return CommandResult.fail(Errors.GIMBAL_UNAVAILABLE)
        // Same rule as the diagnostic app: motion only after valid frames proved the framing (read-only phase).
        if (osmo.stats.value.crcOk == 0) return CommandResult.fail(Errors.GIMBAL_UNVERIFIED)
        osmo.motionAllowed = true
        motion.arm()
        if (motion.snapshot().armed) return ok
        osmo.motionAllowed = false
        return CommandResult.fail(Errors.GIMBAL_FAULT)
    }

    private fun parseSteps(a: JsonObject): List<Triple<PoseDto, Int, Int>>? {
        val arr = a.array("steps") ?: return null
        val steps = arr.mapNotNull { el ->
            val o = runCatching { el.jsonObject }.getOrNull() ?: return@mapNotNull null
            val p = presets.get(o.int("slot") ?: return@mapNotNull null) ?: return@mapNotNull null
            Triple(p.pose, (o.int("durationMs") ?: p.transitionMs).coerceIn(200, 120_000), (o.int("holdMs") ?: 0).coerceIn(0, 600_000))
        }
        return steps.takeIf { it.isNotEmpty() }
    }

    private fun mergeConfig(c: MotionConfigDto, a: JsonObject): MotionConfigDto {
        fun f(k: String) = (a[k] as? JsonPrimitive)?.floatOrNull?.takeIf { it.isFinite() }
        fun b(k: String) = a.bool(k)
        return c.copy(
            maxSpeedDps = f("maxSpeedDps")?.coerceIn(1f, 120f) ?: c.maxSpeedDps,
            sensitivity = f("sensitivity")?.coerceIn(0.1f, 3f) ?: c.sensitivity,
            expo = f("expo")?.coerceIn(0f, 1f) ?: c.expo,
            deadzone = f("deadzone")?.coerceIn(0f, 0.4f) ?: c.deadzone,
            invertX = b("invertX") ?: c.invertX,
            invertY = b("invertY") ?: c.invertY,
            accelDps2 = f("accelDps2")?.coerceIn(5f, 720f) ?: c.accelDps2,
            decelDps2 = f("decelDps2")?.coerceIn(5f, 1440f) ?: c.decelDps2,
            yawMin = f("yawMin")?.coerceIn(-170f, 0f) ?: c.yawMin,
            yawMax = f("yawMax")?.coerceIn(0f, 170f) ?: c.yawMax,
            pitchMin = f("pitchMin")?.coerceIn(-90f, 0f) ?: c.pitchMin,
            pitchMax = f("pitchMax")?.coerceIn(0f, 90f) ?: c.pitchMax,
            trackingMaxSpeedDps = f("trackingMaxSpeedDps")?.coerceIn(1f, 60f) ?: c.trackingMaxSpeedDps,
            speedScale = f("speedScale")?.coerceIn(0.1f, 2f) ?: c.speedScale,
        )
    }

    private suspend fun startRecording(): CommandResult {
        if (camera.isRecording()) return ok
        val left = device.state.value.recordMinutesLeft
        if (left != null && left < 1) return CommandResult.fail(Errors.STORAGE_FULL)
        val started = withTimeoutOrNull(5000) { suspendCancellableCoroutine { c -> camera.startRecording(audio.running.value) { c.resume(it) } } }
        motionAutoStarted = false
        return if (started == true) ok else CommandResult.fail(recorder.status.value.error ?: Errors.INTERNAL)
    }

    private suspend fun stopRecording(): CommandResult {
        if (!camera.isRecording()) return ok
        val name = withTimeoutOrNull(10_000) { suspendCancellableCoroutine { c -> camera.stopRecording { c.resume(it) } } }
        motionAutoStarted = false
        return CommandResult(true, data = buildJsonObject { put("file", name ?: "") })
    }

    // ---------------------------------------------------------------- local (phone UI) helpers

    private val _serverReady = kotlinx.coroutines.flow.MutableStateFlow(false)
    /** True once the local web server accepts connections (the pairing QR is only useful then). */
    val serverReady: StateFlow<Boolean> = _serverReady

    /** Which local address the pairing QR shows; null = automatic (Wi-Fi first, then the phone's hotspot). */
    fun setPreferredAddress(ip: String?) {
        network.preferredIp = ip; savePref("net.ip", ip); network.refresh()
    }

    fun setDimmed(on: Boolean) { dimmed = on; onDimChanged?.invoke(on) }
    fun isDimmed() = dimmed

    fun setGimbalTuning(t: OsmoTuning) {
        if (t.speedUnitsPerDps != osmo.tuning.speedUnitsPerDps && motion.calibration != null) {
            // the measured gains refer to the old unit: measure again
            motion.calibration = null; savePref("gimbal.calib", null)
        }
        osmo.tuning = t
        motion.feedbackVerified = t.attitudeVerified
        savePref("gimbal.tuning", "${t.speedUnitsPerDps};${t.maxProtocolSpeed};${t.attitudeVerified}")
    }

    fun connectGimbal(address: String) { stopGimbalSearch(); connectGimbalNow(address) }
    private fun connectGimbalNow(address: String) { gimbalNotice = null; savePref("gimbal.address", address); motion.disarm(); osmo.connect(address) }
    fun disconnectGimbal() { stopGimbalSearch(); gimbalNotice = null; motion.disarm(); osmo.disconnect(); savePref("gimbal.address", null) }

    private var gimbalSearch: Job? = null
    /** Why the last automatic search ended without a link: not_found | bluetooth_unavailable. */
    @Volatile private var gimbalNotice: String? = null

    /**
     * Scans and connects without a device list: the remembered gimbal, or the one advertising the Osmo
     * protocol service ([GimbalAutoPick]). Connecting only listens; motion still needs an explicit arm.
     */
    fun findAndConnectGimbal(): Boolean {
        val l = osmo.link.value
        if (l == GimbalLink.CONNECTED || l == GimbalLink.CONNECTING) return true
        stopGimbalSearch()
        gimbalNotice = null
        if (!BlePermissions.granted(ctx) || !BlePermissions.adapterEnabled(ctx) || !scanner.start()) {
            gimbalNotice = "bluetooth_unavailable"; return false
        }
        val remembered = prefs.getString("gimbal.address")
        gimbalSearch = scope.launch {
            val addr = withTimeoutOrNull(16_000) { scanner.hits.mapNotNull { GimbalAutoPick.pick(it, remembered) }.first() }
            scanner.stop()
            if (addr != null) connectGimbalNow(addr)
            else if (osmo.link.value == GimbalLink.DISCONNECTED) gimbalNotice = "not_found"
        }
        return true
    }

    private fun stopGimbalSearch() { gimbalSearch?.cancel(); gimbalSearch = null }

    fun setThermalAutoPref(on: Boolean) { thermalAuto = on; prefs.putBool("thermal.auto", on) }

    fun runLocal(name: String, args: JsonObject = JsonObject(emptyMap())) = scope.launch { dispatch(name, args) }

    private fun savePref(k: String, v: String?) = prefs.putString(k, v)

    private fun loadTuning(): OsmoTuning {
        val p = prefs.getString("gimbal.tuning")?.split(';') ?: return OsmoTuning()
        return runCatching { OsmoTuning(p[0].toFloat(), p[1].toInt(), p[2].toBoolean()) }.getOrDefault(OsmoTuning())
    }

    private fun loadMotionConfig(): MotionConfigDto = prefs.getString("gimbal.config")?.let {
        runCatching { Wire.json.decodeFromString(MotionConfigDto.serializer(), it) }.getOrNull()
    } ?: MotionConfigDto()

    /** Restores the last camera settings once the capabilities of the lens are known. */
    private suspend fun restoreCameraSettings() {
        val first = withTimeoutOrNull(10_000) { camera.state.first { it.caps != null } } ?: return
        prefs.getString("camera.lens")?.let { id -> if (id != first.lensId && first.lenses.any { it.id == id }) {
            camera.selectLens(id); withTimeoutOrNull(5000) { camera.state.first { it.lensId == id && it.caps != null } } } }
        prefs.getString("camera.size")?.split('x')?.let { (w, h) -> runCatching { camera.setRecordSize(w.toInt(), h.toInt()) } }
        prefs.getString("camera.fps")?.toIntOrNull()?.let { camera.setFps(it) }
        prefs.getString("camera.codec")?.let { camera.setCodec(it) }
        prefs.getString("camera.bitrate")?.toIntOrNull()?.let { camera.setBitrate(it) }
        prefs.getString("camera.stab")?.let { camera.setStabilization(it) }
        prefs.getString("camera.wb")?.let { camera.setWbMode(it) }
        prefs.getString("camera.kelvin")?.toIntOrNull()?.let { camera.setWbKelvin(it) }
        prefs.getString("camera.ev")?.toIntOrNull()?.let { camera.setEv(it) }
        prefs.getString("camera.orientation")?.takeIf { it == "landscape" || it == "portrait" }?.let { camera.orientationLock = it }
    }

    companion object {
        private const val TAG = "LumaiaSystem"
        private const val MOTION_STOP_AFTER_MS = 30_000L

        /** Loads an optional server module (e.g. OBS) if it is part of this build. */
        fun loadOptionalModule(className: String, store: KeyValueStore): RemoteModule? = runCatching {
            Class.forName(className).getConstructor(KeyValueStore::class.java, SecureRandom::class.java)
                .newInstance(store, SecureRandom()) as RemoteModule
        }.getOrNull()
    }
}
