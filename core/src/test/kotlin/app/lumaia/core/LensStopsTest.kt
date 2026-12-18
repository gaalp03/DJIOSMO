package app.lumaia.core

import app.lumaia.core.camera.LensStops
import org.junit.Assert.assertEquals
import org.junit.Test

class LensStopsTest {
    @Test fun physicalLensesBecomeStops() {
        // logical 0 = wide 66°, physical ultrawide 109°, wide 66°, tele 24.6° (≈3×)
        assertEquals(listOf(0.5f, 1f, 3f), LensStops.compute(66f, listOf(109f, 66f, 24.6f), 0.5f, 10f))
    }

    @Test fun ultrawideFromZoomRangeWhenPhysicalLensesAreHidden() {
        assertEquals(listOf(0.5f, 1f), LensStops.compute(66f, emptyList(), 0.5f, 8f))
    }

    @Test fun singleLensCameraHasOnlyOneStop() {
        assertEquals(listOf(1f), LensStops.compute(66f, emptyList(), 1f, 8f))
    }
}
