package app.lumaia.core.tracking

import app.lumaia.core.geometry.NRect
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** One detector hit, normalised to the full upright frame. [signature] see [Appearance]. */
class Detection(val box: NRect, val score: Float, val label: String, val signature: FloatArray? = null)

/** Snapshot of a tracked subject. [box] is filtered; [vx]/[vy] are centre velocities in frames/s. */
data class Track(
    val id: Int,
    val box: NRect,
    val score: Float,
    val label: String,
    val lastSeenMs: Long,
    val hits: Int,
    val vx: Float,
    val vy: Float,
    val signature: FloatArray? = null,
) {
    /** The box moved forward to [nowMs] with the track's velocity; the look-ahead is bounded. */
    fun predictAt(nowMs: Long, maxAheadSec: Float = 0.35f): NRect {
        val dt = ((nowMs - lastSeenMs) / 1000f).coerceIn(0f, maxAheadSec)
        return NRect(box.left + vx * dt, box.top + vy * dt, box.right + vx * dt, box.bottom + vy * dt)
    }

    override fun equals(other: Any?) = other is Track && other.id == id && other.box == box && other.lastSeenMs == lastSeenMs && other.hits == hits
    override fun hashCode() = id * 31 + lastSeenMs.hashCode()
}

/**
 * Multi-subject tracker built for a camera operator's needs rather than benchmarks:
 *  - each track is smoothed with an alpha-beta filter (position + velocity, size), so pose changes
 *    and detector noise do not shake the framing;
 *  - association uses overlap *or* distance relative to the subject's size, plus colour signature,
 *    so a fast subject at ~10–15 detections/s is not dropped and two people crossing do not swap;
 *  - the selected subject coasts on its velocity through short misses, and after a longer loss it
 *    is re-acquired only by a track that looks like it (colour) and is near where it should be,
 *    never by someone who was visible next to it all along;
 *  - new tracks need a confident detection, weak detections can only continue existing tracks.
 */
class SubjectTracker(
    private val maxMissMs: Long = 700,
    private val maxMissSelectedMs: Long = 1200,
    private val reacquireMs: Long = 4000,
    private val newTrackScore: Float = 0.5f,
) {
    private class T(
        val id: Int, var label: String,
        var cx: Float, var cy: Float, var w: Float, var h: Float,
        var vx: Float = 0f, var vy: Float = 0f,
        var score: Float, var lastSeenMs: Long, var hits: Int = 1,
        var signature: FloatArray? = null,
    ) {
        fun box() = NRect(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f)
        fun predicted(nowMs: Long): NRect {
            val dt = ((nowMs - lastSeenMs) / 1000f).coerceIn(0f, 0.4f)
            return NRect(cx + vx * dt - w / 2f, cy + vy * dt - h / 2f, cx + vx * dt + w / 2f, cy + vy * dt + h / 2f)
        }
        fun snapshot() = Track(id, box(), score, label, lastSeenMs, hits, vx, vy, signature)
    }

    private var nextId = 1
    private val tracks = ArrayList<T>()
    var selectedId: Int? = null
        private set
    private var lost: Track? = null
    private var lostSinceMs = 0L
    private var othersAtLoss: Set<Int> = emptySet()
    var autoSelect: Boolean = true
    /** Time of the latest update, used for predictions in [tracks]/[selected]. */
    private var lastUpdateMs = 0L

    fun tracks(): List<Track> = tracks.map { it.snapshot() }
    fun selected(): Track? = tracks.firstOrNull { it.id == selectedId }?.snapshot()
    /** True while the selected subject was lost and the tracker is looking for it again. */
    val searching: Boolean get() = selectedId == null && lost != null

    fun clearSelection() { selectedId = null; lost = null; othersAtLoss = emptySet() }

    /** Select the subject under a tap (normalised upright coordinates). Returns true if found. */
    fun selectAt(x: Float, y: Float): Boolean {
        val boxes = tracks.map { it to it.predicted(lastUpdateMs) }
        val hit = boxes.filter { it.second.contains(x, y) }.minByOrNull { it.second.area }?.first
            ?: boxes.minByOrNull { hypot(it.second.cx - x, it.second.cy - y) }
                ?.takeIf { hypot(it.second.cx - x, it.second.cy - y) < 0.15f }?.first
        selectedId = hit?.id
        lost = null; othersAtLoss = emptySet()
        return hit != null
    }

    /**
     * Feeds one detector pass taken at [nowMs]. [observed] is the part of the frame the detector
     * actually looked at (a region of interest); tracks outside it are not counted as missed.
     */
    fun update(detections: List<Detection>, nowMs: Long, observed: NRect? = null): Track? {
        lastUpdateMs = nowMs
        val previousIds = tracks.map { it.id }.toSet()
        val previousSelected = tracks.firstOrNull { it.id == selectedId }?.snapshot()

        // ---- association: cheapest gated pairs first
        data class Pair3(val ti: Int, val di: Int, val cost: Float)
        val pairs = ArrayList<Pair3>()
        tracks.forEachIndexed { ti, t ->
            val pb = t.predicted(nowMs)
            val size = max(max(pb.width, pb.height), 0.04f)
            detections.forEachIndexed { di, d ->
                if (d.label != t.label) return@forEachIndexed
                val iou = pb.iou(d.box)
                val dist = hypot(d.box.cx - pb.cx, d.box.cy - pb.cy) / size
                val ratio = d.box.area / max(pb.area, 1e-5f)
                if (ratio < 0.4f || ratio > 2.5f) return@forEachIndexed
                if (iou < 0.1f && dist > 1.0f) return@forEachIndexed
                val sim = if (t.signature != null && d.signature != null) Appearance.similarity(t.signature!!, d.signature) else null
                // the locked subject never jumps to someone who clearly looks different
                if (t.id == selectedId && sim != null && t.hits >= 5 && sim < 0.35f) return@forEachIndexed
                val cost = (1f - iou) + 0.5f * min(dist, 2f) + (if (sim != null) 0.8f * (1f - sim) else 0.3f)
                pairs += Pair3(ti, di, cost)
            }
        }
        pairs.sortBy { it.cost }
        val usedT = HashSet<Int>(); val usedD = HashSet<Int>()
        for (p in pairs) {
            if (p.ti in usedT || p.di in usedD) continue
            usedT += p.ti; usedD += p.di
            correct(tracks[p.ti], detections[p.di], detections, nowMs)
        }

        // ---- misses: coast, then drop
        val keep = ArrayList<T>()
        tracks.forEachIndexed { ti, t ->
            if (ti in usedT) { keep += t; return@forEachIndexed }
            val pb = t.predicted(nowMs)
            val unseen = observed != null && !observed.contains(pb.cx, pb.cy)
            val limit = if (t.id == selectedId) maxMissSelectedMs else maxMissMs
            if (unseen && nowMs - t.lastSeenMs <= limit * 3) keep += t
            else if (nowMs - t.lastSeenMs <= limit) keep += t
        }
        tracks.clear(); tracks.addAll(keep)

        // ---- births: only confident detections that do not duplicate a live track
        detections.forEachIndexed { di, d ->
            if (di in usedD || d.score < newTrackScore) return@forEachIndexed
            if (tracks.any { it.label == d.label && it.predicted(nowMs).iou(d.box) > 0.5f }) return@forEachIndexed
            tracks += T(nextId++, d.label, d.box.cx, d.box.cy, d.box.width, d.box.height, score = d.score, lastSeenMs = nowMs, signature = d.signature)
        }

        // ---- selection
        val sel = selectedId
        if (sel != null && tracks.none { it.id == sel }) {
            lost = previousSelected ?: lost
            lostSinceMs = nowMs
            othersAtLoss = previousIds - sel
            selectedId = null
        }
        val l = lost
        if (selectedId == null && l != null) {
            val lostFor = (nowMs - lostSinceMs) / 1000f
            if (nowMs - lostSinceMs > reacquireMs) { lost = null; othersAtLoss = emptySet() }
            else reacquire(l, lostFor, nowMs)?.let { selectedId = it.id; lost = null; othersAtLoss = emptySet() }
        }
        if (selectedId == null && lost == null && autoSelect) {
            // prefer the largest, most central confirmed subject
            selectedId = tracks.filter { it.hits >= 3 && it.lastSeenMs == nowMs }
                .maxByOrNull { it.w * it.h * (1.5f - hypot(it.cx - 0.5f, it.cy - 0.5f)) }?.id
        }
        return selected()
    }

    private fun correct(t: T, d: Detection, all: List<Detection>, nowMs: Long) {
        val dt = ((nowMs - t.lastSeenMs) / 1000f).coerceIn(0.03f, 1f)
        val px = t.cx + t.vx * min(dt, 0.4f)
        val py = t.cy + t.vy * min(dt, 0.4f)
        val rx = d.box.cx - px
        val ry = d.box.cy - py
        val alpha = if (t.hits < 3) 0.85f else 0.6f
        val beta = if (t.hits < 3) 0.5f else 0.25f
        t.cx = px + alpha * rx
        t.cy = py + alpha * ry
        t.vx = (t.vx + beta * rx / dt).coerceIn(-3f, 3f)
        t.vy = (t.vy + beta * ry / dt).coerceIn(-3f, 3f)
        if (dt > 0.6f) { t.vx *= 0.5f; t.vy *= 0.5f }
        val sa = if (t.hits < 3) 0.8f else 0.4f
        t.w += (d.box.width - t.w) * sa
        t.h += (d.box.height - t.h) * sa
        t.score = d.score
        t.lastSeenMs = nowMs
        t.hits++
        // learn the look only from clean, unoccluded views
        val sig = d.signature
        if (sig != null && d.score >= 0.5f && all.none { it !== d && it.box.iou(d.box) > 0.2f }) {
            t.signature = Appearance.blend(t.signature, sig, if (t.hits < 6) 0.35f else 0.1f)
        }
    }

    private fun reacquire(l: Track, lostForSec: Float, nowMs: Long): T? {
        val expected = l.predictAt(nowMs, 0.5f)
        val radius = min(0.25f + 0.2f * lostForSec, 0.6f)
        var best: T? = null
        var bestCost = Float.MAX_VALUE
        for (t in tracks) {
            if (t.label != l.label || t.id in othersAtLoss) continue
            val b = t.predicted(nowMs)
            val ratio = b.area / max(l.box.area, 1e-5f)
            if (ratio < 0.35f || ratio > 2.8f) continue
            val dist = hypot(b.cx - expected.cx, b.cy - expected.cy)
            val sim = if (l.signature != null && t.signature != null) Appearance.similarity(l.signature, t.signature!!) else null
            val reach = if (sim != null && sim >= 0.8f) radius * 2f else radius
            if (dist > reach) continue
            if (sim != null && sim < 0.55f) continue
            val cost = dist / reach + (if (sim != null) 1.5f * (1f - sim) else 0.5f)
            if (cost < bestCost) { bestCost = cost; best = t }
        }
        return best
    }
}
