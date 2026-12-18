package app.lumaia.core.camera

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.tan

/**
 * Zoom ratios at which a logical multi-camera switches to another real lens (e.g. 0.5 ultrawide,
 * 1 wide, 3 tele), the way phone camera apps offer them. Only facts from the camera are used:
 * the field of view of each physical lens relative to the logical camera, and Android's rule
 * that a zoom ratio below 1.0 is served by a wider lens.
 */
object LensStops {
    fun compute(baseFovDeg: Float?, physicalFovsDeg: List<Float>, zoomMin: Float, zoomMax: Float): List<Float> {
        val stops = sortedSetOf(1f)
        if (baseFovDeg != null && baseFovDeg > 1f) {
            for (f in physicalFovsDeg) {
                if (f <= 1f) continue
                val r = (tan(Math.toRadians(baseFovDeg / 2.0)) / tan(Math.toRadians(f / 2.0))).toFloat()
                val rounded = (r * 10f).roundToInt() / 10f
                if (abs(rounded - 1f) < 0.2f) continue
                if (rounded < zoomMin - 0.05f || rounded > zoomMax + 0.05f) continue
                stops += rounded.coerceIn(zoomMin, zoomMax)
            }
        }
        // CONTROL_ZOOM_RATIO_RANGE below 1.0 means an ultrawide lens is reachable through zoom
        if (zoomMin <= 0.7f && stops.none { it < 0.95f }) stops += (zoomMin * 10f).roundToInt() / 10f
        return stops.toList()
    }
}
