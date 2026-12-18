package app.lumaia.core.tracking

import app.lumaia.core.geometry.NRect
import kotlin.math.sqrt

/**
 * Cheap colour signature of a detected subject, used to keep the *same* person locked when people
 * cross or when the subject briefly disappears. Two parts (upper body / lower body for persons,
 * the whole box for faces), each a hue×saturation histogram plus a few grey levels for
 * low-saturation pixels. Pure Kotlin so it is unit-testable on the JVM.
 */
object Appearance {
    private const val HUE_BINS = 8
    private const val SAT_BINS = 3
    private const val GREY_BINS = 4
    const val PART_BINS = HUE_BINS * SAT_BINS + GREY_BINS
    private const val GRID = 14

    /**
     * Signature of [box] (normalised upright coordinates) in an ARGB image [px] of [w]×[h].
     * Returns null for boxes too small to say anything useful.
     */
    fun signature(px: IntArray, w: Int, h: Int, box: NRect, isFace: Boolean): FloatArray? {
        if (box.width * w < 6 || box.height * h < 10) return null
        val out = FloatArray(PART_BINS * 2)
        val parts = if (isFace) listOf(
            NRect(box.left + box.width * 0.15f, box.top + box.height * 0.15f, box.right - box.width * 0.15f, box.top + box.height * 0.55f),
            NRect(box.left + box.width * 0.15f, box.top + box.height * 0.55f, box.right - box.width * 0.15f, box.bottom - box.height * 0.05f),
        ) else listOf(
            // torso (clothing) and legs; arms and background at the sides are mostly excluded
            NRect(box.left + box.width * 0.25f, box.top + box.height * 0.18f, box.right - box.width * 0.25f, box.top + box.height * 0.55f),
            NRect(box.left + box.width * 0.25f, box.top + box.height * 0.58f, box.right - box.width * 0.25f, box.top + box.height * 0.92f),
        )
        parts.forEachIndexed { pi, r -> accumulate(px, w, h, r, out, pi * PART_BINS) }
        for (pi in 0..1) {
            var sum = 0f
            for (i in 0 until PART_BINS) sum += out[pi * PART_BINS + i]
            if (sum <= 0f) return null
            for (i in 0 until PART_BINS) out[pi * PART_BINS + i] /= sum
        }
        return out
    }

    private fun accumulate(px: IntArray, w: Int, h: Int, r: NRect, out: FloatArray, base: Int) {
        val x0 = (r.left * w).toInt().coerceIn(0, w - 1); val x1 = (r.right * w).toInt().coerceIn(x0 + 1, w)
        val y0 = (r.top * h).toInt().coerceIn(0, h - 1); val y1 = (r.bottom * h).toInt().coerceIn(y0 + 1, h)
        val sx = maxOf(1, (x1 - x0) / GRID); val sy = maxOf(1, (y1 - y0) / GRID)
        var y = y0
        while (y < y1) {
            var x = x0
            while (x < x1) {
                add(px[y * w + x], out, base)
                x += sx
            }
            y += sy
        }
    }

    /**
     * Adds one ARGB pixel. Dark or washed-out pixels go to grey bins (their hue is noise);
     * coloured pixels are split between the two nearest hue bins, so a slight change of light
     * does not throw a colour into a different bin.
     */
    fun add(c: Int, out: FloatArray, base: Int = 0) {
        val r = c shr 16 and 0xFF; val g = c shr 8 and 0xFF; val b = c and 0xFF
        val max = maxOf(r, g, b); val min = minOf(r, g, b)
        val v = max / 255f
        val s = if (max == 0) 0f else (max - min).toFloat() / max
        if (v < 0.22f || s < 0.25f || (s < 0.4f && v < 0.35f)) {
            out[base + HUE_BINS * SAT_BINS + (v * GREY_BINS).toInt().coerceIn(0, GREY_BINS - 1)] += 1f
            return
        }
        val d = (max - min).toFloat()
        var hue = when (max) {
            r -> ((g - b) / d) % 6f
            g -> (b - r) / d + 2f
            else -> (r - g) / d + 4f
        } * 60f
        if (hue < 0f) hue += 360f
        val sb = (((s - 0.25f) / 0.75f) * SAT_BINS).toInt().coerceIn(0, SAT_BINS - 1)
        val p = hue / 360f * HUE_BINS - 0.5f
        val f = kotlin.math.floor(p)
        val frac = p - f
        val h0 = ((f.toInt() % HUE_BINS) + HUE_BINS) % HUE_BINS
        val h1 = (h0 + 1) % HUE_BINS
        out[base + h0 * SAT_BINS + sb] += 1f - frac
        out[base + h1 * SAT_BINS + sb] += frac
    }

    /** Bhattacharyya coefficient averaged over both parts: 1 = identical, ~0 = nothing in common. */
    fun similarity(a: FloatArray, b: FloatArray): Float {
        if (a.size != b.size) return 0f
        var s = 0f
        for (i in a.indices) s += sqrt(a[i] * b[i])
        return (s / 2f).coerceIn(0f, 1f)
    }

    /** Running blend of a stored signature with a new observation. */
    fun blend(old: FloatArray?, new: FloatArray, weight: Float): FloatArray {
        if (old == null || old.size != new.size) return new.copyOf()
        val out = FloatArray(new.size) { old[it] * (1f - weight) + new[it] * weight }
        for (pi in 0..1) {
            var sum = 0f
            for (i in 0 until PART_BINS) sum += out[pi * PART_BINS + i]
            if (sum > 0f) for (i in 0 until PART_BINS) out[pi * PART_BINS + i] /= sum
        }
        return out
    }
}
