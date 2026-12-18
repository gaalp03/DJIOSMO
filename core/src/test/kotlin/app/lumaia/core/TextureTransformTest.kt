package app.lumaia.core

import app.lumaia.core.geometry.TextureTransform
import app.lumaia.core.geometry.TextureTransform.FLIP_Y
import app.lumaia.core.geometry.TextureTransform.MIRROR_X
import app.lumaia.core.geometry.TextureTransform.rotation
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TextureTransformTest {
    @Test
    fun quarterTurnsSwapAxes() {
        assertFalse(rotation(0).swaps); assertFalse(rotation(180).swaps)
        assertTrue(rotation(90).swaps); assertTrue(rotation(270).swaps)
        assertFalse(FLIP_Y.swaps); assertTrue((FLIP_Y * rotation(90)).swaps)
    }

    /**
     * Model of the framework transform: GL y-flip, then the sensor rotation (and a mirror for the front
     * camera). After the undo the texture must no longer contain a quarter turn, for every sensor
     * orientation – this is what keeps a 16:9 buffer from carrying rotated 9:16 content.
     */
    @Test
    fun undoRemovesTheOsRotation() {
        for (sensor in listOf(0, 90, 180, 270)) for (front in listOf(false, true)) {
            val os = FLIP_Y * rotation(sensor) * (if (front) MIRROR_X else rotation(0))
            val fixed = os * TextureTransform.undo(sensor, front)
            assertFalse(fixed.swaps, "sensor=$sensor front=$front still swaps axes")
            if (sensor % 180 == 90) assertTrue(os.swaps, "sensor=$sensor: the OS transform should swap axes")
        }
    }
}
