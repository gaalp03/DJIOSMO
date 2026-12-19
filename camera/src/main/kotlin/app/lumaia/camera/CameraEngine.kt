package app.lumaia.camera

import app.lumaia.core.geometry.CameraRotation
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.ColorSpaceTransform
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.RggbChannelVector
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.Surface
import app.lumaia.core.camera.LensPolicy
import app.lumaia.core.geometry.CoordinateMapping
import app.lumaia.core.model.CameraScanDto
import app.lumaia.core.model.CameraState
import app.lumaia.core.model.LensCapabilities
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executor
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Camera2 engine with three outputs:
 *  1. stream  – a SurfaceTexture owned by the streaming module (1080p, consumed by WebRTC)
 *  2. record  – the recorder's persistent encoder surface (only targeted while recording)
 *  3. photo   – JPEG ImageReader
 * Every control is applied only when the capability check says the lens supports it.
 */
class CameraEngine(private val context: Context, val catalog: CameraCatalog, val recorder: VideoRecorder) {
    private val thread = HandlerThread("lumaia-camera").apply { start() }
    private val handler = Handler(thread.looper)
    private val executor = Executor { handler.post(it) }
    /** Separate handler on the same thread: closeLocked() clears [handler]'s queue, not the scheduled rescans. */
    private val scanHandler = Handler(thread.looper)

    private val _state = MutableStateFlow(CameraState())
    val state: StateFlow<CameraState> = _state
    private val _captureFps = MutableStateFlow(0f)
    val captureFps: StateFlow<Float> = _captureFps

    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var jpeg: ImageReader? = null
    private var streamTexture: SurfaceTexture? = null
    private var streamSurface: Surface? = null
    private var streamSize = Size(1920, 1080)
    private var sessionHasRecorder = false
    private var recordingActive = false
    private var wantOpen = false
    private var retryCount = 0
    private var lastCcm: ColorSpaceTransform? = null
    private var afTriggerPending = false
    private var tapRegion: MeteringRectangle? = null

    // smooth zoom
    private var zoomCurrent = 1f
    private var zoomTarget = 1f
    private var zoomRate = 0f
    private var zoomTicking = false

    /** The open lens stands in for a missing back camera; a later rescan may switch back (see [LensPolicy]). */
    private var fallback = false
    private var availabilityRegistered = false
    /** The lens the user picked last time (remembered setting); used when choosing among back lenses. */
    @Volatile var preferredLensId: String? = null

    private val soonRescan = Runnable { rescanLocked() }
    private val availability = object : CameraManager.AvailabilityCallback() {
        override fun onCameraAvailable(cameraId: String) {
            // A camera became available. Only matters while a lens is missing (no back camera / nothing open).
            val s = _state.value
            if (s.lenses.none { it.id == cameraId } && (!s.scan.backAvailable || s.lensId == null)) {
                scanHandler.removeCallbacks(soonRescan); scanHandler.postDelayed(soonRescan, 400L)
            }
        }
    }

    /** Physical device orientation (0/90/180/270) from the app's orientation listener. */
    @Volatile var deviceOrientation = 270
    /** null = automatic; "landscape" / "portrait" lock the stream orientation family (see [CameraRotation.locked]). */
    @Volatile var orientationLock: String? = null
    var onError: ((String) -> Unit)? = null
    var onPhoto: ((String?) -> Unit)? = null

    private val caps: LensCapabilities? get() = _state.value.caps
    private val lensId: String? get() = _state.value.lensId

    // ------------------------------------------------------------------ public API (thread-safe)

    fun setStreamTarget(texture: SurfaceTexture?, width: Int, height: Int) = handler.post {
        streamTexture = texture; streamSize = Size(width, height)
        streamSurface?.release(); streamSurface = texture?.let { it.setDefaultBufferSize(width, height); Surface(it) }
        if (device != null) createSession()
    }

    fun initialize() = handler.post {
        if (!availabilityRegistered) {
            availabilityRegistered = runCatching { catalog.manager.registerAvailabilityCallback(availability, scanHandler) }.isSuccess
        }
        val scan = catalog.scan()
        val first = LensPolicy.initial(scan.lenses, preferredLensId)
        fallback = first != null && first.facing != "back"
        publishScan(scan)
        if (first != null) selectLensLocked(first.id) else update { it.copy(error = "no_camera") }
        if (first == null || fallback) scheduleRescans()
    }

    /** Lens picked by the user (or the remembered setting): never replaced automatically afterwards. */
    fun selectLens(id: String) = handler.post {
        if (recordingActive) return@post
        fallback = false
        update { it.copy(scan = it.scan.copy(fallback = false)) }
        selectLensLocked(id)
    }

    /** Asks Android for the camera list again (e.g. the back camera was missing). */
    fun rescan() = handler.post { rescanLocked() }

    fun close() = handler.post { wantOpen = false; closeLocked() }

    fun release() {
        close()
        handler.post {
            scanHandler.removeCallbacksAndMessages(null)
            if (availabilityRegistered) runCatching { catalog.manager.unregisterAvailabilityCallback(availability) }
            availabilityRegistered = false
            recorder.release(); thread.quitSafely()
        }
    }

    private fun publishScan(scan: CameraCatalog.Scan) = update {
        it.copy(lenses = scan.lenses, scan = CameraScanDto(
            listedIds = scan.listedIds, failed = scan.failed, backAvailable = scan.lenses.any { l -> l.facing == "back" },
            scans = it.scan.scans + 1, lastScanEpochMs = System.currentTimeMillis(), fallback = fallback,
        ))
    }

    private fun rescanLocked() {
        val scan = catalog.scan()
        publishScan(scan)
        if (recordingActive) return
        val target = LensPolicy.afterRescan(scan.lenses, lensId, fallback, preferredLensId) ?: return
        fallback = scan.lenses.first { it.id == target }.facing != "back"
        Log.i(TAG, "rescan: switching to camera $target (fallback=$fallback)")
        update { it.copy(scan = it.scan.copy(fallback = fallback)) }
        selectLensLocked(target)
    }

    /** A missing back camera sometimes appears a little later (camera service still starting, another app releasing it). */
    private fun scheduleRescans() {
        for (d in RESCAN_DELAYS_MS) scanHandler.postDelayed({
            val s = _state.value
            if (!s.scan.backAvailable || s.lensId == null) rescanLocked()
        }, d)
    }

    /** Clockwise rotation a viewer must apply to camera frames (also the JPEG/MP4 orientation). */
    fun frameRotation(): Int {
        val id = lensId ?: return 0
        return CameraRotation.stream(sensorOrientation(id), CameraRotation.locked(orientationLock, deviceOrientation), isFront(id))
    }

    /**
     * Clockwise rotation for drawing frames upright on this phone's screen, from the display rotation
     * (0/90/180/270). Independent of the orientation override and of the physical orientation sensor.
     */
    fun previewRotation(displayRotationDeg: Int): Int {
        val id = lensId ?: return 0
        return CameraRotation.preview(sensorOrientation(id), displayRotationDeg, isFront(id))
    }

    /** True when the active lens faces the user (the on-screen preview is mirrored like a mirror). */
    fun activeLensIsFront(): Boolean = lensId?.let { isFront(it) } ?: false
    fun activeSensorOrientation(): Int = lensId?.let { sensorOrientation(it) } ?: 90

    private fun sensorOrientation(id: String) = catalog.get(id, CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
    private fun isFront(id: String) = catalog.get(id, CameraCharacteristics.LENS_FACING) == CameraMetadata.LENS_FACING_FRONT

    fun setZoom(ratio: Float, smooth: Boolean = true) = handler.post {
        val c = caps ?: return@post
        zoomTarget = ratio.coerceIn(c.zoomMin, c.zoomMax)
        if (!smooth) { zoomCurrent = zoomTarget; applyZoom() } else startZoomTicker()
    }

    /** Continuous zoom speed (-1..1), e.g. from a joystick axis. */
    fun setZoomRate(rate: Float) = handler.post {
        zoomRate = rate.coerceIn(-1f, 1f)
        if (abs(zoomRate) > 0.02f) startZoomTicker()
    }

    fun tapFocus(x: Float, y: Float) = handler.post {
        val c = caps ?: return@post
        if (!c.tapToFocus) return@post
        val region = meteringRegion(x, y) ?: return@post
        tapRegion = region
        afTriggerPending = true
        update { it.copy(focusMode = "locked") }
        applyRepeating()
        triggerAf()
    }

    fun setFocusMode(mode: String) = handler.post {
        if (mode == "manual" && caps?.manualFocus != true) return@post
        if (mode == "auto") tapRegion = null
        update { it.copy(focusMode = mode) }
        applyRepeating()
        if (mode == "locked") triggerAf()
    }

    fun setManualFocus(value: Float) = handler.post {
        if (caps?.manualFocus != true) return@post
        update { it.copy(focusMode = "manual", manualFocus = value.coerceIn(0f, 1f)) }; applyRepeating()
    }

    fun setEv(index: Int) = handler.post { val c = caps ?: return@post; update { it.copy(evIndex = index.coerceIn(c.evMin, c.evMax)) }; applyRepeating() }
    fun setAeLock(locked: Boolean) = handler.post { if (caps?.aeLock == true) { update { it.copy(aeLocked = locked) }; applyRepeating() } }
    fun setAwbLock(locked: Boolean) = handler.post { if (caps?.awbLock == true) { update { it.copy(awbLocked = locked) }; applyRepeating() } }

    fun setExposureMode(mode: String) = handler.post {
        if (mode == "manual" && caps?.manualSensor != true) return@post
        update { s ->
            if (mode == "manual") s.copy(exposureMode = mode, manualIso = s.manualIso ?: s.iso ?: 200, manualExposureNs = s.manualExposureNs ?: s.exposureNs ?: 10_000_000L)
            else s.copy(exposureMode = mode)
        }
        applyRepeating()
    }

    fun setManualExposure(iso: Int?, exposureNs: Long?) = handler.post {
        val c = caps ?: return@post
        if (!c.manualSensor) return@post
        update { s ->
            val maxExp = minOf(c.exposureMaxNs ?: Long.MAX_VALUE, 1_000_000_000L / s.fps)
            s.copy(exposureMode = "manual",
                manualIso = (iso ?: s.manualIso ?: 200).coerceIn(c.isoMin ?: 50, c.isoMax ?: 3200),
                manualExposureNs = (exposureNs ?: s.manualExposureNs ?: 10_000_000L).coerceIn(c.exposureMinNs ?: 100_000L, maxExp))
        }
        applyRepeating()
    }

    fun setWbMode(mode: String) = handler.post {
        val c = caps ?: return@post
        if (mode == "manual" && !c.manualWhiteBalance) return@post
        if (mode != "manual" && mode !in c.awbModes) return@post
        update { it.copy(wbMode = mode) }; applyRepeating()
    }

    fun setWbKelvin(k: Int) = handler.post {
        if (caps?.manualWhiteBalance != true) return@post
        update { it.copy(wbMode = "manual", wbKelvin = k.coerceIn(2000, 10000)) }; applyRepeating()
    }

    fun setStabilization(mode: String) = handler.post { if (mode in (caps?.stabilizationModes ?: emptyList())) { update { it.copy(stabilization = mode) }; applyRepeating() } }
    fun setOis(on: Boolean) = handler.post { if (caps?.ois == true) { update { it.copy(ois = on) }; applyRepeating() } }
    fun setTorch(on: Boolean) = handler.post { if (caps?.flash == true) { update { it.copy(torch = on) }; applyRepeating() } }

    /** Frame rate change needs a new encoder configuration; refused while recording. */
    fun setFps(fps: Int): Boolean {
        val s = _state.value; val c = s.caps ?: return false
        if (recordingActive) return false
        val allowed = c.recordFps["${s.recordWidth}x${s.recordHeight}"] ?: c.fpsOptions
        if (fps !in allowed) return false
        handler.post { update { it.copy(fps = fps, recordBitrateMbps = defaultBitrate(it.recordWidth, fps)) }; reconfigure() }
        return true
    }

    fun setRecordSize(w: Int, h: Int): Boolean {
        val c = _state.value.caps ?: return false
        if (recordingActive || c.recordSizes.none { it.width == w && it.height == h }) return false
        handler.post {
            update { s ->
                val fpsList = c.recordFps["${w}x$h"] ?: listOf(30)
                val fps = if (s.fps in fpsList) s.fps else fpsList.filter { it <= 30 }.maxOrNull() ?: fpsList.first()
                s.copy(recordWidth = w, recordHeight = h, fps = fps, recordBitrateMbps = defaultBitrate(w, fps))
            }
            reconfigure()
        }
        return true
    }

    fun setCodec(codec: String): Boolean {
        if (recordingActive || (codec == "hevc" && caps?.hevc != true) || codec !in listOf("h264", "hevc")) return false
        handler.post { update { it.copy(codec = codec) }; reconfigure() }
        return true
    }

    fun setBitrate(mbps: Int): Boolean {
        if (recordingActive) return false
        handler.post { update { it.copy(recordBitrateMbps = mbps.coerceIn(2, 100)) }; reconfigure() }
        return true
    }

    fun startRecording(withAudio: Boolean, result: (Boolean) -> Unit) = handler.post {
        if (recordingActive) { result(true); return@post }
        if (!sessionHasRecorder || session == null) { onError?.invoke("recorder_not_ready"); result(false); return@post }
        val realtime = lensId?.let { catalog.get(it, CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE) } == CameraMetadata.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME
        val offset = if (realtime) SystemClock.elapsedRealtimeNanos() - System.nanoTime() else 0L
        if (!recorder.start(frameRotation(), offset, withAudio)) { result(false); return@post }
        recordingActive = true
        applyRepeating()
        result(true)
    }

    fun stopRecording(result: (String?) -> Unit) = handler.post {
        if (!recordingActive) { result(null); return@post }
        recordingActive = false
        applyRepeating()          // stop feeding the encoder first
        val name = recorder.stop()
        result(name)
    }

    fun isRecording() = recordingActive

    fun capturePhoto() = handler.post {
        val s = session; val d = device; val reader = jpeg
        if (s == null || d == null || reader == null) { onPhoto?.invoke(null); return@post }
        runCatching {
            val b = d.createCaptureRequest(if (recordingActive) CameraDevice.TEMPLATE_VIDEO_SNAPSHOT else CameraDevice.TEMPLATE_STILL_CAPTURE)
            applyControls(b)
            b.addTarget(reader.surface)
            b.set(CaptureRequest.JPEG_ORIENTATION, frameRotation())
            b.set(CaptureRequest.JPEG_QUALITY, 95.toByte())
            s.capture(b.build(), null, handler)
        }.onFailure { Log.w(TAG, "photo", it); onPhoto?.invoke(null) }
    }

    // ------------------------------------------------------------------ lens / session

    private fun selectLensLocked(id: String) {
        val c = runCatching { catalog.capabilities(id) }.getOrElse { update { s -> s.copy(error = "caps_failed") }; return }
        val prev = _state.value
        val size = c.recordSizes.firstOrNull { it.width == prev.recordWidth && it.height == prev.recordHeight }
            ?: c.recordSizes.firstOrNull { it.width == 1920 } ?: c.recordSizes.lastOrNull()
        val w = size?.width ?: 1920; val h = size?.height ?: 1080
        val fpsList = c.recordFps["${w}x$h"] ?: c.fpsOptions
        val fps = if (prev.fps in fpsList) prev.fps else if (30 in fpsList) 30 else fpsList.firstOrNull() ?: 30
        zoomCurrent = 1f.coerceIn(c.zoomMin, c.zoomMax); zoomTarget = zoomCurrent
        tapRegion = null
        _state.value = prev.copy(
            lensId = id, caps = c, zoom = zoomCurrent, fps = fps, recordWidth = w, recordHeight = h,
            codec = if (prev.codec == "hevc" && c.hevc) "hevc" else "h264",
            recordBitrateMbps = defaultBitrate(w, fps), focusMode = "auto", exposureMode = "auto", evIndex = 0,
            aeLocked = false, awbLocked = false, wbMode = "auto",
            stabilization = if ("on" in c.stabilizationModes) "on" else "off", ois = c.ois, torch = false, error = null,
        )
        wantOpen = true
        closeLocked()
        prepareRecorder()
        openLocked(id)
    }

    private fun defaultBitrate(w: Int, fps: Int) = when {
        w >= 3840 -> if (fps > 30) 80 else 50
        w >= 1920 -> if (fps > 30) 30 else 20
        else -> 10
    }

    private fun prepareRecorder(): Boolean {
        val s = _state.value
        return recorder.prepare(VideoRecorder.Config(s.recordWidth, s.recordHeight, s.fps, s.recordBitrateMbps * 1_000_000, s.codec == "hevc"))
    }

    private fun reconfigure() {
        if (recordingActive) return
        prepareRecorder()
        if (device != null) createSession()
    }

    @SuppressLint("MissingPermission")
    private fun openLocked(id: String) {
        runCatching {
            catalog.manager.openCamera(id, executor, object : CameraDevice.StateCallback() {
                override fun onOpened(d: CameraDevice) {
                    if (!wantOpen) { d.close(); return }
                    device = d; retryCount = 0
                    update { it.copy(active = true, error = null) }
                    createSession()
                }
                override fun onDisconnected(d: CameraDevice) { d.close(); lost("camera_disconnected") }
                override fun onError(d: CameraDevice, error: Int) { d.close(); lost("camera_error_$error") }
            })
        }.onFailure { lost("open_failed: ${it.message}") }
    }

    private fun lost(reason: String) {
        Log.w(TAG, reason)
        val wasRecording = recordingActive
        recordingActive = false
        if (wasRecording) recorder.stop()
        device = null; session = null
        update { it.copy(active = false, error = reason) }
        onError?.invoke(reason)
        if (wantOpen && retryCount < 20) {
            retryCount++
            if (retryCount == 3) scanHandler.post { rescanLocked() }  // the lens may have gone away: re-read the list
            handler.postDelayed({ if (wantOpen && device == null) lensId?.let { openLocked(it) } }, 1500L)
        }
    }

    private fun closeLocked() {
        handler.removeCallbacksAndMessages(null)
        zoomTicking = false
        runCatching { session?.close() }; session = null
        runCatching { device?.close() }; device = null
        jpeg?.close(); jpeg = null
        sessionHasRecorder = false
        update { it.copy(active = false) }
    }

    private fun createSession() {
        val d = device ?: return
        runCatching { session?.close() }; session = null
        jpeg?.close(); jpeg = null
        val st = _state.value
        val jpegSize = Size(st.recordWidth, st.recordHeight)
        val attempts = listOf(true to true, true to false, false to false)   // (recorder, jpeg)
        tryCreate(d, attempts, 0, jpegSize)
    }

    private fun tryCreate(d: CameraDevice, attempts: List<Pair<Boolean, Boolean>>, i: Int, jpegSize: Size) {
        if (i >= attempts.size) { update { it.copy(error = "session_failed") }; onError?.invoke("session_failed"); return }
        val (withRec, withJpeg) = attempts[i]
        val outputs = ArrayList<OutputConfiguration>()
        streamSurface?.let { outputs += OutputConfiguration(it) }
        if (withRec && recorder.config != null) outputs += OutputConfiguration(recorder.surface)
        val reader = if (withJpeg) ImageReader.newInstance(jpegSize.width, jpegSize.height, ImageFormat.JPEG, 2).also { r ->
            r.setOnImageAvailableListener({ rd -> savePhoto(rd) }, handler); outputs += OutputConfiguration(r.surface)
        } else null
        if (outputs.isEmpty()) return
        val cb = object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(s: CameraCaptureSession) {
                if (device !== d) { s.close(); return }
                session = s; jpeg = reader; sessionHasRecorder = withRec && recorder.config != null
                Log.i(TAG, "session ok recorder=$sessionHasRecorder jpeg=${reader != null} stream=${streamSurface != null}")
                applyRepeating()
            }
            override fun onConfigureFailed(s: CameraCaptureSession) {
                Log.w(TAG, "session config failed (recorder=$withRec jpeg=$withJpeg)")
                reader?.close(); s.close()
                tryCreate(d, attempts, i + 1, jpegSize)
            }
        }
        runCatching { d.createCaptureSession(SessionConfiguration(SessionConfiguration.SESSION_REGULAR, outputs, executor, cb)) }
            .onFailure { Log.w(TAG, "createCaptureSession", it); reader?.close(); tryCreate(d, attempts, i + 1, jpegSize) }
    }

    // ------------------------------------------------------------------ requests

    private var frameCount = 0
    private var fpsWindowStart = 0L
    private var lastResultPush = 0L

    private val captureCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(s: CameraCaptureSession, r: CaptureRequest, result: TotalCaptureResult) {
            frameCount++
            val now = SystemClock.elapsedRealtime()
            if (fpsWindowStart == 0L) fpsWindowStart = now
            if (now - fpsWindowStart >= 1000) { _captureFps.value = frameCount * 1000f / (now - fpsWindowStart); frameCount = 0; fpsWindowStart = now }
            result[CaptureResult.COLOR_CORRECTION_TRANSFORM]?.let { if (_state.value.wbMode != "manual") lastCcm = it }
            if (now - lastResultPush < 250) return
            lastResultPush = now
            val af = when (result[CaptureResult.CONTROL_AF_STATE]) {
                CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED, CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED -> "focused"
                CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED, CaptureResult.CONTROL_AF_STATE_PASSIVE_UNFOCUSED -> "unfocused"
                CaptureResult.CONTROL_AF_STATE_ACTIVE_SCAN, CaptureResult.CONTROL_AF_STATE_PASSIVE_SCAN -> "scanning"
                CaptureResult.CONTROL_AF_STATE_INACTIVE -> "inactive"
                else -> null
            }
            update { it.copy(afState = af, iso = result[CaptureResult.SENSOR_SENSITIVITY], exposureNs = result[CaptureResult.SENSOR_EXPOSURE_TIME],
                focusDistance = result[CaptureResult.LENS_FOCUS_DISTANCE]) }
        }
    }

    private fun applyRepeating() {
        val s = session ?: return; val d = device ?: return
        runCatching {
            val b = d.createCaptureRequest(CameraDevice.TEMPLATE_RECORD)
            streamSurface?.let { b.addTarget(it) }
            if (recordingActive && sessionHasRecorder) b.addTarget(recorder.surface)
            if (streamSurface == null && !(recordingActive && sessionHasRecorder)) return
            applyControls(b)
            s.setRepeatingRequest(b.build(), captureCallback, handler)
        }.onFailure { Log.w(TAG, "repeating", it) }
    }

    private fun triggerAf() {
        val s = session ?: return; val d = device ?: return
        if (!afTriggerPending && _state.value.focusMode != "locked") return
        afTriggerPending = false
        runCatching {
            val b = d.createCaptureRequest(CameraDevice.TEMPLATE_RECORD)
            streamSurface?.let { b.addTarget(it) } ?: return
            applyControls(b)
            b.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_CANCEL)
            s.capture(b.build(), null, handler)
            b.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START)
            s.capture(b.build(), null, handler)
        }
    }

    private fun applyControls(b: CaptureRequest.Builder) {
        val st = _state.value; val c = st.caps ?: return
        val id = st.lensId ?: return
        b.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
        // zoom
        if (Build.VERSION.SDK_INT >= 30 && catalog.get(id, CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE) != null) {
            b.set(CaptureRequest.CONTROL_ZOOM_RATIO, zoomCurrent)
        } else {
            cropFor(zoomCurrent)?.let { b.set(CaptureRequest.SCALER_CROP_REGION, it) }
        }
        // frame rate
        catalog.get(id, CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)?.toList()?.let { ranges ->
            CameraCatalog.bestFpsRange(ranges, st.fps)?.let { b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it) }
        }
        // focus
        when (st.focusMode) {
            "manual" -> {
                b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
                b.set(CaptureRequest.LENS_FOCUS_DISTANCE, st.manualFocus * c.minFocusDistance)
            }
            "locked" -> b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_AUTO)
            else -> b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
        }
        tapRegion?.let { r ->
            if ((catalog.get(id, CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0) > 0) b.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(r))
            if ((catalog.get(id, CameraCharacteristics.CONTROL_MAX_REGIONS_AE) ?: 0) > 0) b.set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(r))
        }
        // exposure
        if (st.exposureMode == "manual" && c.manualSensor) {
            b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
            b.set(CaptureRequest.SENSOR_SENSITIVITY, st.manualIso ?: 200)
            val frameNs = 1_000_000_000L / st.fps
            b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, minOf(st.manualExposureNs ?: 10_000_000L, frameNs))
            b.set(CaptureRequest.SENSOR_FRAME_DURATION, frameNs)
        } else {
            b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
            b.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, st.evIndex)
            if (c.aeLock) b.set(CaptureRequest.CONTROL_AE_LOCK, st.aeLocked)
        }
        // white balance
        if (st.wbMode == "manual" && c.manualWhiteBalance) {
            b.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_OFF)
            b.set(CaptureRequest.COLOR_CORRECTION_MODE, CameraMetadata.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX)
            b.set(CaptureRequest.COLOR_CORRECTION_GAINS, kelvinGains(st.wbKelvin))
            lastCcm?.let { b.set(CaptureRequest.COLOR_CORRECTION_TRANSFORM, it) }
        } else {
            b.set(CaptureRequest.CONTROL_AWB_MODE, CameraCatalog.AWB_CODES[st.wbMode] ?: CameraMetadata.CONTROL_AWB_MODE_AUTO)
            if (c.awbLock) b.set(CaptureRequest.CONTROL_AWB_LOCK, st.awbLocked)
        }
        // stabilisation
        val stab = when (st.stabilization) {
            "on" -> CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON
            "preview" -> if (Build.VERSION.SDK_INT >= 33) CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION else CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF
            else -> CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF
        }
        b.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, stab)
        if (c.ois) b.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
            if (st.ois) CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON else CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_OFF)
        if (c.flash) b.set(CaptureRequest.FLASH_MODE, if (st.torch) CameraMetadata.FLASH_MODE_TORCH else CameraMetadata.FLASH_MODE_OFF)
    }

    /** Metering rectangle for a tap at (x, y) in the upright stream image. */
    private fun meteringRegion(x: Float, y: Float): MeteringRectangle? {
        val id = lensId ?: return null
        val active = catalog.get(id, CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return null
        val (sx, sy) = CoordinateMapping.uprightToSensor(x, y, frameRotation())
        val zoomRatioApi = Build.VERSION.SDK_INT >= 30 && catalog.get(id, CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE) != null
        // With CONTROL_ZOOM_RATIO the 3A region coordinates refer to the zoomed field of view mapped onto the active array.
        val region = if (zoomRatioApi) Rect(0, 0, active.width(), active.height()) else (cropFor(zoomCurrent) ?: Rect(0, 0, active.width(), active.height()))
        val (rx, ry) = CoordinateMapping.outputToRegion(sx, sy, streamSize.width.toFloat() / streamSize.height, region.width().toFloat() / region.height())
        val r = CoordinateMapping.meteringRect(rx, ry, region.left, region.top, region.width(), region.height())
        return MeteringRectangle(Rect(r[0], r[1], r[2], r[3]), MeteringRectangle.METERING_WEIGHT_MAX - 1)
    }

    private fun cropFor(zoom: Float): Rect? {
        val id = lensId ?: return null
        val a = catalog.get(id, CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return null
        val z = zoom.coerceAtLeast(1f)
        val w = (a.width() / z).toInt(); val h = (a.height() / z).toInt()
        val l = (a.width() - w) / 2; val t = (a.height() - h) / 2
        return Rect(l, t, l + w, t + h)
    }

    // ------------------------------------------------------------------ zoom smoothing

    private fun startZoomTicker() {
        if (zoomTicking) return
        zoomTicking = true
        handler.post(zoomTick)
    }

    private val zoomTick: Runnable = object : Runnable {
        override fun run() {
            val c = caps ?: run { zoomTicking = false; return }
            if (abs(zoomRate) > 0.02f) zoomTarget = (zoomTarget * exp(zoomRate * 0.045f)).coerceIn(c.zoomMin, c.zoomMax)
            val lc = ln(zoomCurrent); val lt = ln(zoomTarget)
            val next = if (abs(lt - lc) < 0.003f) zoomTarget else exp(lc + (lt - lc) * 0.22f)
            val changed = abs(next - zoomCurrent) > 1e-4f
            zoomCurrent = next
            if (changed) applyZoom()
            if (changed || abs(zoomRate) > 0.02f) handler.postDelayed(this, 33) else zoomTicking = false
        }
    }

    private fun applyZoom() { update { it.copy(zoom = zoomCurrent) }; applyRepeating() }

    // ------------------------------------------------------------------ photo

    private fun savePhoto(reader: ImageReader) {
        val img = reader.acquireLatestImage() ?: return
        val bytes = try { val buf = img.planes[0].buffer; ByteArray(buf.remaining()).also { buf.get(it) } } finally { img.close() }
        val name = "Lumaia_" + SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date()) + ".jpg"
        val saved = runCatching {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/LumaiaRemote")
            }
            val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)!!
            context.contentResolver.openOutputStream(uri)!!.use { it.write(bytes) }
            name
        }.getOrNull()
        onPhoto?.invoke(saved)
    }

    private inline fun update(f: (CameraState) -> CameraState) { _state.value = f(_state.value) }

    companion object {
        private const val TAG = "LumaiaCamera"
        private val RESCAN_DELAYS_MS = longArrayOf(2_000, 5_000, 15_000, 30_000, 60_000)

        /** Approximate white-balance gains for a light source of [kelvin] (black-body RGB, Tanner Helland fit). EXPERIMENTAL. */
        fun kelvinGains(kelvin: Int): RggbChannelVector {
            val t = kelvin / 100.0
            val r = if (t <= 66) 255.0 else (329.698727446 * (t - 60).pow(-0.1332047592)).coerceIn(0.0, 255.0)
            val g = if (t <= 66) (99.4708025861 * ln(t) - 161.1195681661).coerceIn(1.0, 255.0)
                else (288.1221695283 * (t - 60).pow(-0.0755148492)).coerceIn(1.0, 255.0)
            val bl = if (t >= 66) 255.0 else if (t <= 19) 1.0 else (138.5177312231 * ln(t - 10) - 305.0447927307).coerceIn(1.0, 255.0)
            return RggbChannelVector((g / r).toFloat().coerceIn(0.5f, 4f), 1f, 1f, (g / bl).toFloat().coerceIn(0.5f, 4f))
        }
    }
}
