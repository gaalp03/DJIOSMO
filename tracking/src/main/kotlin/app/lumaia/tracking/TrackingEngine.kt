package app.lumaia.tracking

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.SystemClock
import android.util.Log
import app.lumaia.core.geometry.NRect
import app.lumaia.core.tracking.CompositionController
import app.lumaia.core.tracking.Detection
import app.lumaia.core.tracking.SubjectTracker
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
    val subjectIsFace: Boolean = false,
    val detectorFps: Float = 0f,
    val motionLevel: Float = 0f,
    val timestampMs: Long = 0,
)

/**
 * On-device person/face detection (MediaPipe Tasks, CPU, no network) + subject tracking.
 * Frames arrive already downscaled (≈320×180) from the stream pipeline; work runs on one
 * background thread and frames are dropped while it is busy, so the camera is never blocked.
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

    /** Analysis tap. [bitmap] is in sensor orientation; [rotation] is the clockwise upright rotation. */
    fun analyze(bitmap: Bitmap, rotation: Int, timestampNs: Long) {
        if (!enabled && !motionDetection) { bitmap.recycle(); return }
        if (!busy.compareAndSet(false, true)) { bitmap.recycle(); return }
        exec.execute {
            try { process(bitmap, rotation) } catch (t: Throwable) {
                Log.w(TAG, "tracking failed", t); _error.value = t.message ?: t.javaClass.simpleName
            } finally { busy.set(false) }
        }
    }

    private fun process(src: Bitmap, rotation: Int) {
        val upright = if (rotation % 360 != 0) {
            val m = Matrix().apply { postRotate(rotation.toFloat()) }
            Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, false).also { src.recycle() }
        } else src
        val now = SystemClock.elapsedRealtime()
        var motionLevel = 0f
        if (motionDetection) {
            motionLevel = motion.update(upright)
            if (motion.triggered) _motionEvents.value = now
        }
        if (!enabled) {
            _output.value = _output.value.copy(motionLevel = motionLevel, timestampMs = now)
            upright.recycle(); return
        }
        val w = upright.width.toFloat()
        val h = upright.height.toFloat()
        val image = BitmapImageBuilder(upright).build()
        val dets: List<Detection> = when (target) {
            Target.PERSON -> objectDetector().detect(image).detections().mapNotNull { d ->
                val c = d.categories().firstOrNull() ?: return@mapNotNull null
                val b = d.boundingBox()
                Detection(norm(b.left, b.top, b.right, b.bottom, w, h), c.score(), "person")
            }
            Target.FACE -> faceDetector().detect(image).detections().map { d ->
                val b = d.boundingBox()
                Detection(norm(b.left, b.top, b.right, b.bottom, w, h), d.categories().firstOrNull()?.score() ?: 0.5f, "face")
            }
        }
        upright.recycle()
        val subject = tracker.update(dets, now)
        fpsCount++
        if (fpsStart == 0L) fpsStart = now
        if (now - fpsStart >= 1000) { fps = fpsCount * 1000f / (now - fpsStart); fpsCount = 0; fpsStart = now }
        _error.value = null
        _output.value = TrackingOutput(
            boxes = tracker.tracks().filter { it.lastSeenMs == now }.map { it.box },
            subject = subject?.box, subjectIsFace = target == Target.FACE,
            detectorFps = fps, motionLevel = motionLevel, timestampMs = now,
        )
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
        return if (enabled && o.subject != null && SystemClock.elapsedRealtime() - o.timestampMs <= maxAgeMs) o else null
    }

    /** Velocity demand (°/s) for real gimbal motors, or null when there is no fresh subject. */
    fun physicalDemand(hFovDeg: Float, vFovDeg: Float, maxSpeedDps: Float): Pair<Float, Float>? {
        val o = fresh() ?: return null
        return composer.velocityDemand(o.subject!!, o.subjectIsFace, hFovDeg, vFovDeg, maxSpeedDps)
    }

    /** Digital crop centre offset (-1…1) for the stream ePTZ, or null when there is no fresh subject. */
    fun digitalOffset(zoom: Float, dtSec: Float): Pair<Float, Float>? {
        val o = fresh(800) ?: return null
        return composer.cropOffset(o.subject!!, o.subjectIsFace, zoom, dtSec)
    }

    private fun objectDetector(): ObjectDetector = objectDetector ?: ObjectDetector.createFromOptions(context,
        ObjectDetector.ObjectDetectorOptions.builder()
            .setBaseOptions(BaseOptions.builder().setModelAssetPath(PERSON_MODEL).build())
            .setRunningMode(RunningMode.IMAGE)
            .setMaxResults(6)
            .setScoreThreshold(0.35f)
            .setCategoryAllowlist(listOf("person"))
            .build()).also { objectDetector = it }

    private fun faceDetector(): FaceDetector = faceDetector ?: FaceDetector.createFromOptions(context,
        FaceDetector.FaceDetectorOptions.builder()
            .setBaseOptions(BaseOptions.builder().setModelAssetPath(FACE_MODEL).build())
            .setRunningMode(RunningMode.IMAGE)
            .setMinDetectionConfidence(0.5f)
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
