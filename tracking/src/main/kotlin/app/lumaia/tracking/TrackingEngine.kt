package app.lumaia.tracking

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.SystemClock
import android.util.Log
import app.lumaia.core.geometry.NRect
import app.lumaia.core.tracking.Appearance
import app.lumaia.core.tracking.CompositionController
import app.lumaia.core.tracking.Detection
import app.lumaia.core.tracking.RoiPlanner
import app.lumaia.core.tracking.SubjectTracker
import app.lumaia.core.tracking.Track
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facedetector.FaceDetector
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetector
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Result of one detector pass, boxes normalised to the full, upright (un-cropped) frame. */
data class TrackingOutput(
    val boxes: List<NRect> = emptyList(),
    val subject: NRect? = null,
    /** The locked subject with its filtered velocity, for prediction to "now". */
    val subjectTrack: Track? = null,
    val subjectIsFace: Boolean = false,
    /** idle | searching (no subject yet) | locked | lost (looking for the locked subject again) */
    val status: String = "idle",
    val detectorFps: Float = 0f,
    /** Mean detector time per pass (ms) and whether the last pass was a region-of-interest pass. */
    val detectMs: Float = 0f,
    val roi: Boolean = false,
    val motionLevel: Float = 0f,
    val timestampMs: Long = 0,
)

/**
 * On-device person/face detection (MediaPipe Tasks, CPU, no network) + subject tracking.
 * Frames arrive downscaled (≈640×360) from the stream pipeline; work runs on one background
 * thread and frames are dropped while it is busy, so the camera is never blocked.
 *
 * Detection alternates between the full frame (finds everyone) and, while a small/distant
 * subject is locked, a square crop around where it is predicted to be ([RoiPlanner]), which
 * gives the 320 px detector several times more pixels of that subject.
 *
 * This class only *measures* where the subject is. Turning that into motion is the caller's
 * job: [physicalDemand] for real gimbal motors (only when the gimbal link is verified and armed),
 * [digitalOffset] for the clearly separate digital crop (ePTZ) of the stream.
 */
class TrackingEngine(private val context: Context) {
    enum class Target(val wire: String) { PERSON("person"), FACE("face");
        companion object { fun fromWire(s: String?) = entries.firstOrNull { it.wire == s } ?: PERSON } }

    private val exec = Executors.newSingleThreadExecutor { Thread(it, "lumaia-tracking").apply { priority = Thread.NORM_PRIORITY - 1 } }
    private val busy = AtomicBoolean(false)
    private var objectDetector: ObjectDetector? = null
    private var faceDetector: FaceDetector? = null
    private val tracker = SubjectTracker()
    val composer = CompositionController()
    private val motion = MotionDetector()

    @Volatile var enabled = false
        set(v) { field = v; if (!v) exec.execute { tracker.clearSelection(); composer.reset(); _output.value = TrackingOutput() } }
    @Volatile var target = Target.PERSON
        set(v) { if (field != v) { field = v; exec.execute { tracker.clearSelection() } } }
    @Volatile var motionDetection = false

    private val _output = MutableStateFlow(TrackingOutput())
    val output: StateFlow<TrackingOutput> = _output
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error
    private val _motionEvents = MutableStateFlow(0L)
    /** Timestamp (elapsed ms) of the latest motion event. */
    val motionEvents: StateFlow<Long> = _motionEvents

    val available: Boolean get() = runCatching { context.assets.openFd(PERSON_MODEL).close(); true }.getOrDefault(false)

    private var fpsCount = 0
    private var fpsStart = 0L
    private var fps = 0f
    private var detectMsAvg = 0f
    private var pass = 0L
    private var pixels = IntArray(0)

    /** Cheap check for the frame source: skip the copy entirely when nothing would use it. */
    fun wantsFrame(): Boolean = (enabled || motionDetection) && !busy.get()

    /** Analysis tap. [bitmap] is in sensor orientation; [rotation] is the clockwise upright rotation. */
    fun analyze(bitmap: Bitmap, rotation: Int, arrivalMs: Long) {
        if (!enabled && !motionDetection) { bitmap.recycle(); return }
        if (!busy.compareAndSet(false, true)) { bitmap.recycle(); return }
        exec.execute {
            try { process(bitmap, rotation, arrivalMs) } catch (t: Throwable) {
                Log.w(TAG, "tracking failed", t); _error.value = t.message ?: t.javaClass.simpleName
            } finally { busy.set(false) }
        }
    }

    private fun process(src: Bitmap, rotation: Int, frameMs: Long) {
        val upright = if (rotation % 360 != 0) {
            val m = Matrix().apply { postRotate(rotation.toFloat()) }
            Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, false).also { src.recycle() }
        } else src
        var motionLevel = 0f
        if (motionDetection) {
            motionLevel = motion.update(upright)
            if (motion.triggered) _motionEvents.value = frameMs
        }
        if (!enabled) {
            _output.value = _output.value.copy(motionLevel = motionLevel, timestampMs = frameMs)
            upright.recycle(); return
        }
        val w = upright.width
        val h = upright.height
        if (pixels.size != w * h) pixels = IntArray(w * h)
        upright.getPixels(pixels, 0, w, 0, 0, w, h)
        val isFace = target == Target.FACE
        val label = if (isFace) "face" else "person"

        // full frame every third pass (and always while nothing small is locked), otherwise the
        // region around the locked subject
        val sel = tracker.selected()
        val roi = if (sel != null && pass % 3L != 0L) RoiPlanner.roi(sel.predictAt(frameMs), w, h) else null
        pass++
        val t0 = SystemClock.elapsedRealtime()
        val raw: List<Pair<NRect, Float>> = if (roi != null) {
            val crop = Bitmap.createBitmap(upright, roi[0], roi[1], roi[2], roi[2])
            try {
                detect(crop, isFace).filterNot { RoiPlanner.cutByCrop(it.first, roi, w, h) }
                    .map { RoiPlanner.toFull(it.first, roi, w, h) to it.second }
            } finally { crop.recycle() }
        } else detect(upright, isFace)
        val detectMs = (SystemClock.elapsedRealtime() - t0).toFloat()
        upright.recycle()
        detectMsAvg = if (detectMsAvg == 0f) detectMs else detectMsAvg * 0.9f + detectMs * 0.1f
        val withLook = raw.map { (b, score) -> Detection(b, score, label, Appearance.signature(pixels, w, h, b, isFace)) }

        val subject = tracker.update(withLook, frameMs, roi?.let { RoiPlanner.region(it, w, h) })
        val now = SystemClock.elapsedRealtime()
        fpsCount++
        if (fpsStart == 0L) fpsStart = now
        if (now - fpsStart >= 1000) { fps = fpsCount * 1000f / (now - fpsStart); fpsCount = 0; fpsStart = now }
        _error.value = null
        _output.value = TrackingOutput(
            // recently seen (not only this pass): region-of-interest passes do not look at everyone
            boxes = tracker.tracks().filter { frameMs - it.lastSeenMs <= 250 }.map { it.predictAt(frameMs) },
            subject = subject?.box, subjectTrack = subject, subjectIsFace = isFace,
            status = when { subject != null -> "locked"; tracker.searching -> "lost"; else -> "searching" },
            detectorFps = fps, detectMs = detectMsAvg, roi = roi != null,
            motionLevel = motionLevel, timestampMs = frameMs,
        )
    }

    /** Runs the detector on [img]; boxes normalised to [img], with their scores. */
    private fun detect(img: Bitmap, isFace: Boolean): List<Pair<NRect, Float>> {
        val iw = img.width.toFloat(); val ih = img.height.toFloat()
        val image = BitmapImageBuilder(img).build()
        return if (isFace) faceDetector().detect(image).detections().map { d ->
            val b = d.boundingBox()
            norm(b.left, b.top, b.right, b.bottom, iw, ih) to (d.categories().firstOrNull()?.score() ?: 0.5f)
        } else objectDetector().detect(image).detections().mapNotNull { d ->
            val c = d.categories().firstOrNull() ?: return@mapNotNull null
            val b = d.boundingBox()
            norm(b.left, b.top, b.right, b.bottom, iw, ih) to c.score()
        }
    }

    private fun norm(l: Float, t: Float, r: Float, b: Float, w: Float, h: Float) =
        NRect((l / w).coerceIn(0f, 1f), (t / h).coerceIn(0f, 1f), (r / w).coerceIn(0f, 1f), (b / h).coerceIn(0f, 1f))

    /** Tap-to-select in full upright frame coordinates. */
    fun selectAt(x: Float, y: Float, result: (Boolean) -> Unit) = exec.execute { result(tracker.selectAt(x, y)) }
    fun clearSelection() = exec.execute { tracker.clearSelection(); composer.reset() }
    var autoSelect: Boolean
        get() = tracker.autoSelect
        set(v) { exec.execute { tracker.autoSelect = v } }

    private fun fresh(maxAgeMs: Long = 500): TrackingOutput? {
        val o = _output.value
        return if (enabled && o.subjectTrack != null && SystemClock.elapsedRealtime() - o.timestampMs <= maxAgeMs) o else null
    }

    /** Velocity demand (°/s) for real gimbal motors, or null when there is no fresh subject. */
    fun physicalDemand(hFovDeg: Float, vFovDeg: Float, maxSpeedDps: Float): Pair<Float, Float>? {
        val o = fresh() ?: return null
        // the measurement is one detector pass old: look ahead by that latency
        val box = o.subjectTrack!!.predictAt(SystemClock.elapsedRealtime(), 0.25f)
        return composer.velocityDemand(box, o.subjectIsFace, hFovDeg, vFovDeg, maxSpeedDps)
    }

    /**
     * Digital crop offsets (-1…1, y positive = down) for the stream ePTZ. Always returns a value
     * while tracking is on: without a fresh subject the crop glides to a stop and holds.
     */
    fun digitalOffset(curX: Float, curYDown: Float, zoom: Float, dtSec: Float): Pair<Float, Float> {
        val o = fresh(900)
        val t = o?.subjectTrack
        val box = t?.predictAt(SystemClock.elapsedRealtime(), 0.3f)
        return composer.cropOffset(box, t?.vx ?: 0f, t?.vy ?: 0f, o?.subjectIsFace ?: false, zoom, curX, curYDown, dtSec)
    }

    private fun objectDetector(): ObjectDetector = objectDetector ?: ObjectDetector.createFromOptions(context,
        ObjectDetector.ObjectDetectorOptions.builder()
            .setBaseOptions(BaseOptions.builder().setModelAssetPath(PERSON_MODEL).build())
            .setRunningMode(RunningMode.IMAGE)
            .setMaxResults(8)
            // weak hits may only continue an existing track; new tracks need ≥ 0.5 (SubjectTracker)
            .setScoreThreshold(0.3f)
            .setCategoryAllowlist(listOf("person"))
            .build()).also { objectDetector = it }

    private fun faceDetector(): FaceDetector = faceDetector ?: FaceDetector.createFromOptions(context,
        FaceDetector.FaceDetectorOptions.builder()
            .setBaseOptions(BaseOptions.builder().setModelAssetPath(FACE_MODEL).build())
            .setRunningMode(RunningMode.IMAGE)
            .setMinDetectionConfidence(0.4f)
            .build()).also { faceDetector = it }

    fun release() {
        enabled = false
        exec.execute { runCatching { objectDetector?.close(); faceDetector?.close() }; objectDetector = null; faceDetector = null }
        exec.shutdown()
    }

    companion object {
        private const val TAG = "LumaiaTracking"
        const val PERSON_MODEL = "efficientdet_lite0.tflite"
        const val FACE_MODEL = "blaze_face_short_range.tflite"
    }
}
