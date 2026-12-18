package app.lumaia.core

import app.lumaia.core.geometry.CameraRotation
import app.lumaia.core.geometry.PreviewFit
import app.lumaia.core.geometry.PxRect
import app.lumaia.core.geometry.ScaleMode
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PreviewFitTest {
    private fun assertAspect(expected: Float, r: PxRect) =
        assertTrue(abs(r.aspect - expected) / expected < 0.003f, "aspect ${r.aspect} != $expected ($r)")

    @Test fun fit16by9IntoS21FeLandscapeIsPillarboxedNotStretched() {
        // 2400×1080 screen (20:9), 1920×1080 frame (16:9)
        val r = PreviewFit.place(2400, 1080, 1920, 1080, ScaleMode.FIT)
        assertEquals(PxRect(240, 0, 1920, 1080), r)
        assertAspect(16f / 9f, r)
    }

    @Test fun fillCoversTheBoxAndKeepsAspect() {
        val r = PreviewFit.place(2400, 1080, 1920, 1080, ScaleMode.FILL)
        assertEquals(2400, r.width); assertEquals(1350, r.height); assertEquals(-135, r.top)
        assertAspect(16f / 9f, r)
        assertTrue(r.left <= 0 && r.top <= 0 && r.right >= 2400 && r.bottom >= 1080)
    }

    @Test fun portraitScreenWithRotatedFrame() {
        // phone held upright: the 1920×1080 sensor frame is rotated 90° → 1080×1920
        val fit = PreviewFit.placeFrame(1080, 2400, 1920, 1080, 90, ScaleMode.FIT)
        assertEquals(PxRect(0, 240, 1080, 1920), fit)
        val fill = PreviewFit.placeFrame(1080, 2400, 1920, 1080, 270, ScaleMode.FILL)
        assertAspect(9f / 16f, fill); assertEquals(2400, fill.height)
    }

    @Test fun everyRotationAndModeKeepsTheFrameAspect() {
        val boxes = listOf(2400 to 1080, 1080 to 2400, 2340 to 1080, 1920 to 1080, 1000 to 1000, 853 to 384)
        for ((bw, bh) in boxes) for (rot in listOf(0, 90, 180, 270)) for (mode in ScaleMode.entries) {
            val r = PreviewFit.placeFrame(bw, bh, 1920, 1080, rot, mode)
            assertAspect(if (rot % 180 == 0) 16f / 9f else 9f / 16f, r)
            if (mode == ScaleMode.FIT) assertTrue(r.left >= 0 && r.top >= 0 && r.right <= bw && r.bottom <= bh, "FIT inside box: $r in ${bw}x$bh")
            else assertTrue(r.left <= 0 && r.top <= 0 && r.right >= bw && r.bottom >= bh, "FILL covers box: $r in ${bw}x$bh")
        }
    }

    @Test fun rotationOnlySwapsAtQuarterTurns() {
        assertEquals(1920 to 1080, PreviewFit.rotatedSize(1920, 1080, 180))
        assertEquals(1080 to 1920, PreviewFit.rotatedSize(1920, 1080, -90))
    }

    @Test fun previewAndStreamAgreeInSteadyStateForAllOrientations() {
        for (sensor in listOf(90, 270)) for (front in listOf(false, true)) for (dev in listOf(0, 90, 180, 270)) {
            val display = CameraRotation.displayForDevice(dev)
            assertEquals(CameraRotation.stream(sensor, dev, front), CameraRotation.preview(sensor, display, front),
                "sensor=$sensor front=$front device=$dev display=$display")
        }
    }

    @Test fun knownBackCameraValues() {
        // S21 FE back camera: sensor orientation 90
        assertEquals(90, CameraRotation.preview(90, 0, false))    // portrait
        assertEquals(0, CameraRotation.preview(90, 90, false))    // landscape, top to the left (ROTATION_90)
        assertEquals(180, CameraRotation.preview(90, 270, false)) // landscape, top to the right (ROTATION_270)
        assertEquals(270, CameraRotation.preview(90, 180, false)) // upside down
        assertEquals(0, CameraRotation.stream(90, 270, false))
        assertEquals(90, CameraRotation.stream(90, 20, false))    // snapped to 0
        assertEquals(180, CameraRotation.stream(90, 80, false))   // snapped to 90
    }

    @Test
    fun orientationLockKeepsFamilyButFollowsFlip() {
        assertEquals(270, CameraRotation.locked("landscape", 0))
        assertEquals(270, CameraRotation.locked("landscape", 280))
        assertEquals(90, CameraRotation.locked("landscape", 95))
        assertEquals(0, CameraRotation.locked("portrait", 270))
        assertEquals(180, CameraRotation.locked("portrait", 170))
        assertEquals(90, CameraRotation.locked(null, 80))
    }

    @Test
    fun previewTapMapsToStreamCoordinates() {
        // same rotation, not mirrored: identity
        fun near(ex: Float, ey: Float, p: Pair<Float, Float>) { assertEquals(ex, p.first, 1e-5f); assertEquals(ey, p.second, 1e-5f) }
        for (r in listOf(0, 90, 180, 270)) near(0.2f, 0.7f, CameraRotation.previewTapToStream(0.2f, 0.7f, r, r, false))
        // front camera, same rotation: only the mirror is undone
        near(0.8f, 0.7f, CameraRotation.previewTapToStream(0.2f, 0.7f, 90, 90, true))
        // screen locked in landscape (preview 0) while the phone is held upside-down landscape (stream 180)
        val (x, y) = CameraRotation.previewTapToStream(0.25f, 0.1f, 0, 180, false)
        assertEquals(0.75f, x, 1e-6f); assertEquals(0.9f, y, 1e-6f)
        // centre always stays the centre
        for (p in listOf(0, 90, 180, 270)) for (q in listOf(0, 90, 180, 270)) for (m in listOf(true, false)) {
            val (cx, cy) = CameraRotation.previewTapToStream(0.5f, 0.5f, p, q, m)
            assertEquals(0.5f, cx, 1e-6f); assertEquals(0.5f, cy, 1e-6f)
        }
    }
}
