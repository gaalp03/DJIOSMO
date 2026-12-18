package app.lumaia.core

import app.lumaia.core.geometry.Eptz
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class EptzTest {
    @Test fun noZoomIsFullFrame() {
        assertArrayEquals(intArrayOf(0, 0, 1920, 1080), Eptz.sensorCrop(0f, 0f, 1f, 0, 1920, 1080))
        assertArrayEquals(intArrayOf(0, 0, 1920, 1080), Eptz.sensorCrop(1f, -1f, 1f, 90, 1920, 1080))
    }

    @Test fun centredZoom2() {
        assertArrayEquals(intArrayOf(480, 270, 960, 540), Eptz.sensorCrop(0f, 0f, 2f, 0, 1920, 1080))
    }

    @Test fun panRightAtRotation0MovesCropRight() {
        val c = Eptz.sensorCrop(1f, 0f, 2f, 0, 1920, 1080)
        assertEquals(960, c[0]); assertEquals(960, c[2])
    }

    @Test fun panUpWithSensorRotated90() {
        // Viewer rotates sensor frames 90° clockwise: upright "up" is sensor "left" (x = 0 side).
        val c = Eptz.sensorCrop(0f, 1f, 2f, 90, 1920, 1080)
        assertEquals(0, c[0])
        assertEquals(270, c[1])
    }

    @Test fun displayMappingRoundTrip() {
        val (fx, fy) = Eptz.displayToFull(0.25f, 0.75f, 0.3f, -0.6f, 2.5f)
        val (dx, dy) = Eptz.fullToDisplay(fx, fy, 0.3f, -0.6f, 2.5f)
        assertEquals(0.25f, dx, 1e-5f); assertEquals(0.75f, dy, 1e-5f)
    }
}
