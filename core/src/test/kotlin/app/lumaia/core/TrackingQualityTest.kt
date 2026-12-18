package app.lumaia.core

import app.lumaia.core.geometry.CoordinateMapping
import app.lumaia.core.geometry.Eptz
import app.lumaia.core.geometry.NRect
import app.lumaia.core.tracking.Appearance
import app.lumaia.core.tracking.CompositionController
import app.lumaia.core.tracking.Detection
import app.lumaia.core.tracking.RoiPlanner
import app.lumaia.core.tracking.SubjectTracker
import java.util.Random
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Behaviour of the tracking chain on simulated detector output: a person standing, gesturing,
 * walking and standing again, with pose noise and missed detections, plus crossing people and a
 * bystander. Rates match the app: detector ~15 Hz, control tick 20 Hz.
 */
class TrackingQualityTest {

    // ---------------------------------------------------------------- helpers

    private fun image(w: Int, h: Int, fill: (x: Int, y: Int) -> Int) = IntArray(w * h) { i -> fill(i % w, i / w) }
    private fun argb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

    /** Signature of a person whose shirt/trousers have the given colours, on a grey background. */
    private fun look(shirt: Int, trousers: Int): FloatArray {
        val w = 80; val h = 160
        val px = image(w, h) { _, y -> if (y < h * 0.55) shirt else trousers }
        return Appearance.signature(px, w, h, NRect(0f, 0f, 1f, 1f), false)!!
    }

    private fun person(cx: Float, top: Float, hgt: Float, wid: Float) = NRect(cx - wid / 2, top, cx + wid / 2, top + hgt)

    // ---------------------------------------------------------------- appearance

    @Test fun appearanceSeparatesDifferentClothes() {
        val red = look(argb(200, 30, 30), argb(30, 30, 40))
        val red2 = look(argb(185, 40, 35), argb(35, 35, 45))
        val blue = look(argb(30, 60, 200), argb(200, 200, 190))
        assertTrue("same clothes, slightly different light", Appearance.similarity(red, red2) > 0.8f)
        assertTrue("different clothes", Appearance.similarity(red, blue) < 0.3f)
        assertEquals(1f, Appearance.similarity(red, red), 1e-3f)
    }

    // ---------------------------------------------------------------- tracker identity

    @Test fun crossingPeopleDoNotSwap() {
        val red = look(argb(200, 30, 30), argb(30, 30, 40))
        val blue = look(argb(30, 60, 200), argb(200, 200, 190))
        val t = SubjectTracker()
        t.autoSelect = false
        val rnd = Random(3)
        var selected: Int? = null
        // red walks left→right, blue right→left, they overlap in the middle around t = 2 s
        for (k in 0..60) {
            val ms = k * 66L
            val s = ms / 1000f
            val redX = 0.2f + 0.15f * s
            val blueX = 0.8f - 0.15f * s
            val dets = listOf(
                Detection(person(redX + rnd.nextGaussian().toFloat() * 0.005f, 0.25f, 0.5f, 0.16f), 0.85f, "person", red),
                Detection(person(blueX + rnd.nextGaussian().toFloat() * 0.005f, 0.27f, 0.48f, 0.16f), 0.85f, "person", blue),
            )
            t.update(dets, ms)
            if (k == 2) { assertTrue(t.selectAt(redX, 0.5f)); selected = t.selectedId }
            if (k > 2) {
                val sel = t.selected()
                if (sel != null) {
                    assertEquals("identity kept at t=$s", selected, sel.id)
                    assertTrue("the selected box is the red person at t=$s", abs(sel.box.cx - redX) < 0.06f)
                }
            }
        }
        assertNotNull(t.selected())
        assertTrue(t.selected()!!.box.cx > 0.6f)   // red ended on the right
    }

    @Test fun bystanderIsNeverTakenForTheLostSubject() {
        val red = look(argb(200, 30, 30), argb(30, 30, 40))
        val green = look(argb(40, 170, 60), argb(180, 170, 140))
        val t = SubjectTracker()
        t.autoSelect = false
        val subject = person(0.5f, 0.25f, 0.5f, 0.16f)
        val bystander = person(0.68f, 0.26f, 0.5f, 0.16f)
        for (k in 0..5) t.update(listOf(Detection(subject, 0.9f, "person", red), Detection(bystander, 0.9f, "person", green)), k * 66L)
        assertTrue(t.selectAt(0.5f, 0.5f))
        // subject walks out behind something for 2 s; the bystander stays next to where it was
        for (k in 6..36) {
            t.update(listOf(Detection(bystander, 0.9f, "person", green)), k * 66L)
        }
        assertNull("not re-acquired onto the bystander", t.selectedId)
        assertTrue(t.searching)
        // subject comes back
        val back = person(0.47f, 0.25f, 0.5f, 0.16f)
        t.update(listOf(Detection(back, 0.9f, "person", red), Detection(bystander, 0.9f, "person", green)), 37 * 66L)
        assertNotNull(t.selected())
        assertEquals(0.47f, t.selected()!!.box.cx, 0.03f)
    }

    @Test fun weakDetectionsDoNotCreateSubjects() {
        val t = SubjectTracker()
        for (k in 0..10) t.update(listOf(Detection(person(0.3f, 0.3f, 0.4f, 0.12f), 0.35f, "person")), k * 66L)
        assertTrue("a 0.35 hit never becomes a track", t.tracks().isEmpty())
        assertNull(t.selected())
    }

    // ---------------------------------------------------------------- digital framing

    /** Ground truth: stand (gesturing) 0–4 s, walk right 4–7 s, stand 7–11 s. */
    private fun truthX(s: Float) = when { s < 4f -> 0.42f; s < 7f -> 0.42f + 0.07f * (s - 4f); else -> 0.63f }

    private class Run(val stillJitter: Float, val maxErr: Float, val finalErr: Float, val maxAccel: Float)

    /**
     * Runs a whole scene. [newChain] = tracker + composition controller of this app;
     * otherwise the previous approach (raw box, first-order smoothing every tick).
     */
    private fun scene(newChain: Boolean, seed: Long = 7): Run {
        val rnd = Random(seed)
        val zoom = 1.5f
        val cropW = 1f / zoom
        val maxOff = (1f - cropW) / 2f
        val tracker = SubjectTracker()
        val comp = CompositionController()
        var ox = 0f; var oy = 0f
        var oldSmoothX = 0.5f; var oldSmoothY = 0.5f
        var lastRaw: NRect? = null
        val centres = ArrayList<Pair<Float, Float>>() // time, crop centre x
        var maxErr = 0f
        var nextDetMs = 0L
        var prevV = 0f; var prevC = 0.5f; var maxAccel = 0f
        for (tick in 0 until 220) {        // 11 s at 20 Hz
            val ms = tick * 50L
            val s = ms / 1000f
            while (nextDetMs <= ms) {
                val ds = nextDetMs / 1000f
                // pose noise: arms, stepping, detector box noise (box centre ±1.5 %, width ±25 %)
                val cx = truthX(ds) + rnd.nextGaussian().toFloat() * 0.015f
                val wid = 0.16f * (1f + rnd.nextGaussian().toFloat() * 0.25f).coerceIn(0.6f, 1.5f)
                val top = 0.25f + rnd.nextGaussian().toFloat() * 0.008f
                val box = person(cx, top, 0.5f, wid)
                if (rnd.nextFloat() > 0.1f) {               // 10 % missed detections
                    tracker.update(listOf(Detection(box, 0.8f, "person")), nextDetMs)
                    lastRaw = box
                } else tracker.update(emptyList(), nextDetMs)
                nextDetMs += 66
            }
            if (newChain) {
                val tr = tracker.selected()
                val (x, y) = comp.cropOffset(tr?.predictAt(ms, 0.3f), tr?.vx ?: 0f, tr?.vy ?: 0f, false, zoom, ox, oy, 0.05f)
                ox = x; oy = y
            } else lastRaw?.let { b ->
                // previous implementation: exponential smoothing of the raw subject point
                val (sx, sy) = comp.subjectPoint(b, false)
                val alpha = (0.05f * (1.5f + 4f * 0.5f)).coerceIn(0f, 1f)
                oldSmoothX += (sx - oldSmoothX) * alpha
                oldSmoothY += (sy - (1f / 3f - 0.5f) * cropW - oldSmoothY) * alpha
                ox = ((oldSmoothX - 0.5f) / maxOff).coerceIn(-1f, 1f)
                oy = ((oldSmoothY - 0.5f) / maxOff).coerceIn(-1f, 1f)
            }
            val c = 0.5f + ox * maxOff
            centres += s to c
            val v = (c - prevC) / 0.05f
            if (tick > 2) maxAccel = maxOf(maxAccel, abs(v - prevV) / 0.05f)
            prevV = v; prevC = c
            // where the (true) subject appears inside the shot, 0..1
            val shown = (truthX(s) - (c - cropW / 2f)) / cropW
            if (s > 1f) maxErr = maxOf(maxErr, abs(shown - 0.5f))
        }
        // back-and-forth motion: path length minus net displacement (a deliberate move costs nothing)
        fun wobble(from: Float, to: Float): Float {
            val xs = centres.filter { it.first in from..to }.map { it.second }
            var path = 0f
            for (i in 1 until xs.size) path += abs(xs[i] - xs[i - 1])
            return path - abs(xs.last() - xs.first())
        }
        val still = (wobble(1.5f, 4f) + wobble(8.5f, 11f)) / cropW   // in shot widths
        val finalShown = (truthX(11f) - (centres.last().second - cropW / 2f)) / cropW
        return Run(still, maxErr, abs(finalShown - 0.5f), maxAccel)
    }

    @Test fun shotHoldsStillWhileSubjectGesturesAndFollowsWhenItWalks() {
        val new = scene(newChain = true)
        val old = scene(newChain = false)
        println("still-jitter new=${new.stillJitter} old=${old.stillJitter}; max framing error new=${new.maxErr} old=${old.maxErr}; " +
            "final error new=${new.finalErr} old=${old.finalErr}; max accel new=${new.maxAccel} old=${old.maxAccel}")
        // a standing, gesturing subject: the shot practically does not move (old one wobbled)
        assertTrue("still jitter ${new.stillJitter}", new.stillJitter < 0.02f)
        assertTrue("at least 3x calmer than before", new.stillJitter * 3f < old.stillJitter)
        // walking: the subject never drifts far from the composition point
        assertTrue("max framing error ${new.maxErr}", new.maxErr < 0.22f)
        // standing again: settled on the composition point (within the hold zone)
        assertTrue("final error ${new.finalErr}", new.finalErr < 0.09f)
        // smooth: bounded acceleration (no jerks); the old filter jumped with every detection
        assertTrue("max accel ${new.maxAccel}", new.maxAccel < old.maxAccel)
    }

    @Test fun shotSettlesWithoutOvershoot() {
        val comp = CompositionController()
        val zoom = 2f
        var ox = 0f
        var maxOx = 0f
        val subject = person(0.7f, 0.3f, 0.4f, 0.12f)
        repeat(100) { ox = comp.cropOffset(subject, 0f, 0f, false, zoom, ox, 0f, 0.05f).first; maxOx = maxOf(maxOx, ox) }
        val maxOff = (1f - 1f / zoom) / 2f
        val finalCx = 0.5f + ox * maxOff
        assertEquals("subject centred in the shot", 0.7f, finalCx, 0.02f)
        assertTrue("no overshoot", maxOx - ox < 0.02f)
    }

    @Test fun lostSubjectGlidesToAStop() {
        val comp = CompositionController()
        var ox = 0f
        val subject = person(0.85f, 0.3f, 0.4f, 0.12f)
        repeat(8) { ox = comp.cropOffset(subject, 0f, 0f, false, 2f, ox, 0f, 0.05f).first }
        val moving = ox
        val path = ArrayList<Float>()
        repeat(40) { ox = comp.cropOffset(null, 0f, 0f, false, 2f, ox, 0f, 0.05f).first; path += ox }
        assertTrue("keeps gliding a little", path.first() > moving)
        assertEquals("then holds", path[path.size - 2], path.last(), 1e-4f)
    }

    // ---------------------------------------------------------------- whole digital chain incl. rotation

    @Test fun digitalCropMovesTowardsSubjectForEveryRotation() {
        for (rot in listOf(0, 90, 180, 270)) {
            val comp = CompositionController()
            var ox = 0f; var oyDown = 0f
            val subject = person(0.75f, 0.45f, 0.3f, 0.1f)   // right and low in the upright frame
            repeat(80) { val r = comp.cropOffset(subject, 0f, 0f, false, 2f, ox, oyDown, 0.05f); ox = r.first; oyDown = r.second }
            // the system passes y up-positive to the ePTZ
            val win = Eptz.uprightWindow(ox, -oyDown, 2f)
            assertTrue("rot $rot: window moved right", win.cx > 0.6f)
            assertTrue("rot $rot: window moved down", win.cy > 0.5f)
            val (sxSub, sySub) = comp.subjectPoint(subject, false)
            assertTrue("rot $rot: subject inside the shot", win.contains(sxSub, sySub))
            // and the sensor crop really contains the subject in sensor pixels
            val w = 1920; val h = 1080
            val c = Eptz.sensorCrop(ox, -oyDown, 2f, rot, w, h)
            val (px, py) = CoordinateMapping.uprightToSensor(sxSub, sySub, rot)
            assertTrue("rot $rot: sensor crop contains subject", px * w in c[0].toFloat()..(c[0] + c[2]).toFloat() && py * h in c[1].toFloat()..(c[1] + c[3]).toFloat())
        }
    }

    // ---------------------------------------------------------------- region of interest

    @Test fun roiOnlyForSmallSubjectsAndMapsBack() {
        val w = 640; val h = 360
        assertNull("big subject: full frame is enough", RoiPlanner.roi(person(0.5f, 0.2f, 0.6f, 0.2f), w, h))
        val small = person(0.8f, 0.5f, 0.1f, 0.03f)
        val roi = RoiPlanner.roi(small, w, h)!!
        assertTrue(roi[0] >= 0 && roi[1] >= 0 && roi[0] + roi[2] <= w && roi[1] + roi[2] <= h)
        val region = RoiPlanner.region(roi, w, h)
        assertTrue("crop contains the subject", region.contains(small.cx, small.cy))
        assertTrue("crop is much smaller than the frame", region.height < 0.6f)
        // a box in the middle of the crop maps back around the subject
        val back = RoiPlanner.toFull(NRect(0.45f, 0.4f, 0.55f, 0.6f), roi, w, h)
        assertEquals(region.cx, back.cx, 0.01f)
        // a box cut by an inner crop edge is rejected, one at a frame edge is fine
        val edgeRoi = intArrayOf(w - 120, 100, 120)
        assertTrue(RoiPlanner.cutByCrop(NRect(0f, 0.3f, 0.2f, 0.7f), edgeRoi, w, h))
        assertTrue(!RoiPlanner.cutByCrop(NRect(0.8f, 0.3f, 1f, 0.7f), edgeRoi, w, h))
    }

    @Test fun roiFramesDoNotAgeTracksOutsideTheCrop() {
        val t = SubjectTracker()
        val far = person(0.2f, 0.4f, 0.12f, 0.04f)
        val other = person(0.8f, 0.3f, 0.5f, 0.15f)
        for (k in 0..4) t.update(listOf(Detection(far, 0.8f, "person"), Detection(other, 0.8f, "person")), k * 66L)
        val region = NRect(0f, 0.2f, 0.45f, 0.8f)
        // 1 s of ROI passes around the far subject only: the other person is not seen but kept
        for (k in 5..20) t.update(listOf(Detection(far, 0.8f, "person")), k * 66L, region)
        assertEquals(2, t.tracks().size)
    }
}
