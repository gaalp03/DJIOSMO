package app.lumaia.core.tracking

import app.lumaia.core.geometry.NRect
import kotlin.math.abs
import kotlin.math.hypot

data class Detection(val box: NRect, val score: Float, val label: String)

data class Track(
    val id: Int,
    val box: NRect,
    val score: Float,
    val label: String,
    val lastSeenMs: Long,
    val hits: Int,
    val vx: Float,
    val vy: Float,
)

/**
 * Lightweight multi-object tracker (greedy IoU association + constant-velocity prediction) with
 * tap-to-select and re-acquisition of the selected subject after short occlusions.
 * Input boxes are normalised to the upright frame.
 */
class SubjectTracker(
    private val maxMissMs: Long = 700,
    private val reacquireMs: Long = 3000,
    private val iouThreshold: Float = 0.2f,
) {
    private var nextId = 1
    private val tracks = ArrayList<Track>()
    var selectedId: Int? = null
        private set
    private var lostSelected: Track? = null
    private var lostSinceMs = 0L
    var autoSelect: Boolean = true

    fun tracks(): List<Track> = tracks.toList()

    fun selected(): Track? = tracks.firstOrNull { it.id == selectedId }

    fun clearSelection() { selectedId = null; lostSelected = null }

    /** Select the subject under a tap (normalised upright coordinates). Returns true if found. */
    fun selectAt(x: Float, y: Float): Boolean {
        val hit = tracks.filter { it.box.contains(x, y) }.minByOrNull { it.box.area }
            ?: tracks.minByOrNull { hypot(it.box.cx - x, it.box.cy - y) }?.takeIf { hypot(it.box.cx - x, it.box.cy - y) < 0.15f }
        selectedId = hit?.id
        lostSelected = null
        return hit != null
    }

    fun update(detections: List<Detection>, nowMs: Long): Track? {
        // predict
        val predicted = tracks.map { t ->
            val dt = ((nowMs - t.lastSeenMs) / 1000f).coerceIn(0f, 1f)
            t to NRect(t.box.left + t.vx * dt, t.box.top + t.vy * dt, t.box.right + t.vx * dt, t.box.bottom + t.vy * dt)
        }
        val unmatched = detections.toMutableList()
        val updated = ArrayList<Track>()
        // greedy association by IoU, highest first
        val pairs = ArrayList<Triple<Int, Int, Float>>()
        predicted.forEachIndexed { ti, (_, pbox) -> detections.forEachIndexed { di, d -> val iou = pbox.iou(d.box); if (iou >= iouThreshold) pairs += Triple(ti, di, iou) } }
        pairs.sortByDescending { it.third }
        val usedT = HashSet<Int>(); val usedD = HashSet<Int>()
        for ((ti, di, _) in pairs) {
            if (ti in usedT || di in usedD) continue
            usedT += ti; usedD += di
            val old = predicted[ti].first
            val d = detections[di]
            val dt = ((nowMs - old.lastSeenMs) / 1000f).coerceAtLeast(0.001f)
            val vx = 0.6f * old.vx + 0.4f * ((d.box.cx - old.box.cx) / dt)
            val vy = 0.6f * old.vy + 0.4f * ((d.box.cy - old.box.cy) / dt)
            updated += Track(old.id, d.box, d.score, d.label, nowMs, old.hits + 1, vx.coerceIn(-2f, 2f), vy.coerceIn(-2f, 2f))
            unmatched.remove(d)
        }
        // keep recently missed tracks
        predicted.forEachIndexed { ti, (t, _) -> if (ti !in usedT && nowMs - t.lastSeenMs <= maxMissMs) updated += t }
        // new tracks
        for (d in unmatched) updated += Track(nextId++, d.box, d.score, d.label, nowMs, 1, 0f, 0f)

        val previousSelected = tracks.firstOrNull { it.id == selectedId }
        tracks.clear(); tracks.addAll(updated)

        val sel = selectedId
        if (sel != null && tracks.none { it.id == sel }) {
            lostSelected = previousSelected ?: lostSelected
            lostSinceMs = nowMs
            selectedId = null
        }
        // re-acquire a lost subject: similar size near the last known position
        val lost = lostSelected
        if (selectedId == null && lost != null) {
            if (nowMs - lostSinceMs > reacquireMs) lostSelected = null
            else {
                val candidate = tracks.filter { it.label == lost.label }
                    .filter { abs(it.box.area - lost.box.area) / maxOf(lost.box.area, 1e-4f) < 0.8f }
                    .minByOrNull { hypot(it.box.cx - lost.box.cx, it.box.cy - lost.box.cy) }
                if (candidate != null && hypot(candidate.box.cx - lost.box.cx, candidate.box.cy - lost.box.cy) < 0.35f) {
                    selectedId = candidate.id; lostSelected = null
                }
            }
        }
        if (selectedId == null && lostSelected == null && autoSelect) {
            // prefer the largest, most central confirmed subject
            selectedId = tracks.filter { it.hits >= 2 }.maxByOrNull { it.box.area * (1.5f - hypot(it.box.cx - 0.5f, it.box.cy - 0.5f)) }?.id
        }
        return selected()
    }
}

/**
 * Converts the subject position into a pan/tilt velocity demand (physical tracking) or a smoothed
 * crop centre (digital tracking) that places the subject at the chosen composition point.
 */
class CompositionController {
    enum class Composition(val wire: String, val x: Float) {
        CENTER("center", 0.5f), THIRDS_LEFT("thirds_left", 1f / 3f), THIRDS_RIGHT("thirds_right", 2f / 3f);
        companion object { fun fromWire(s: String?) = entries.firstOrNull { it.wire == s } ?: CENTER }
    }

    var composition = Composition.CENTER
    /** 0 (calm) … 1 (aggressive) */
    var sensitivity = 0.5f

    private var smoothX = 0.5f
    private var smoothY = 0.5f

    /** Target point for the subject's reference (head area for persons, centre for faces). */
    fun subjectPoint(box: NRect, isFace: Boolean): Pair<Float, Float> =
        if (isFace) box.cx to box.cy else box.cx to (box.top + box.height * 0.25f)

    fun targetPoint(isFace: Boolean): Pair<Float, Float> = composition.x to (if (isFace) 0.4f else 1f / 3f)

    /** Velocity demand in deg/s for a gimbal. hFov/vFov in degrees. Positive yaw = right, positive pitch = up. */
    fun velocityDemand(box: NRect, isFace: Boolean, hFovDeg: Float, vFovDeg: Float, maxSpeed: Float): Pair<Float, Float> {
        val (sx, sy) = subjectPoint(box, isFace)
        val (tx, ty) = targetPoint(isFace)
        val errX = sx - tx
        val errY = sy - ty
        val dead = 0.06f - 0.04f * sensitivity
        val ex = if (abs(errX) < dead) 0f else errX - dead * kotlin.math.sign(errX)
        val ey = if (abs(errY) < dead) 0f else errY - dead * kotlin.math.sign(errY)
        val gain = 0.8f + 2.2f * sensitivity // 1/s
        val yaw = (ex * hFovDeg * gain).coerceIn(-maxSpeed, maxSpeed)
        val pitch = (-ey * vFovDeg * gain).coerceIn(-maxSpeed, maxSpeed)
        return yaw to pitch
    }

    /**
     * Digital tracking: returns a crop centre offset (-1…1 in each axis, relative to the max
     * possible pan for the given zoom) that smoothly follows the subject.
     */
    fun cropOffset(box: NRect, isFace: Boolean, zoom: Float, dtSec: Float): Pair<Float, Float> {
        val (sx, sy) = subjectPoint(box, isFace)
        val (tx, ty) = targetPoint(isFace)
        // desired crop centre so that the subject lands on the composition point
        val cropW = 1f / zoom
        val desiredX = sx - (tx - 0.5f) * cropW
        val desiredY = sy - (ty - 0.5f) * cropW
        val alpha = (dtSec * (1.5f + 4f * sensitivity)).coerceIn(0f, 1f)
        smoothX += (desiredX - smoothX) * alpha
        smoothY += (desiredY - smoothY) * alpha
        val maxOff = (1f - cropW) / 2f
        if (maxOff <= 0f) return 0f to 0f
        val ox = ((smoothX - 0.5f) / maxOff).coerceIn(-1f, 1f)
        val oy = ((smoothY - 0.5f) / maxOff).coerceIn(-1f, 1f)
        return ox to oy
    }

    fun reset() { smoothX = 0.5f; smoothY = 0.5f }
}
