package app.lumaia.app.ui.hud

import org.junit.Assert.assertEquals
import org.junit.Test

class FmtTest {
    @Test fun shutter() {
        assertEquals("1/50", Fmt.shutter(20_000_000))
        assertEquals("1/30", Fmt.shutter(33_333_333))
        assertEquals("1/1000", Fmt.shutter(1_000_000))
        assertEquals("0.5s", Fmt.shutter(500_000_000))
        assertEquals("2s", Fmt.shutter(2_000_000_000))
        assertEquals(null, Fmt.shutter(null))
    }
    @Test fun labels() {
        assertEquals("4K", Fmt.resolution(3840, 2160))
        assertEquals("1080p", Fmt.resolution(1920, 1080))
        assertEquals("720p", Fmt.resolution(1280, 720))
        assertEquals("AWB", Fmt.wb("auto", 5500))
        assertEquals("5600K", Fmt.wb("manual", 5600))
        assertEquals("H.265", Fmt.codec("hevc"))
        assertEquals("00:00:00", Fmt.timecode(0))
        assertEquals("01:02:03", Fmt.timecode(3_723_000))
        assertEquals("1.0×", Fmt.zoom(1f))
        assertEquals(0f, Fmt.meter(-80f)); assertEquals(1f, Fmt.meter(0f)); assertEquals(0.5f, Fmt.meter(-30f))
    }
    @Test fun zoomSteps() {
        assertEquals(1.25f, Fmt.zoomStep(1f, 0.5f, 8f, +1))
        assertEquals(1f, Fmt.zoomStep(1.25f, 0.5f, 8f, -1))
        assertEquals(8f, Fmt.zoomStep(7.9f, 0.5f, 8f, +1))
        assertEquals(1f, Fmt.zoomStep(1f, 1f, 1f, -1))
    }
}
