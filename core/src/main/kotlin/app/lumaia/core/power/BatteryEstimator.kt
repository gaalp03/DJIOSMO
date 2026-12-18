package app.lumaia.core.power

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max

/**
 * Remaining-runtime estimate (minutes) for a battery that reports whole percents.
 *
 * Main source: the measured rate of level drops. Only the moments the level *changes* are used,
 * so the integer steps do not bias the rate; if no drop happens for longer than usual (lighter
 * load), the estimate stretches accordingly. Until enough drops were seen, the phone's own
 * current and charge-counter readings give a first estimate (if they look plausible).
 * Returns null when there is nothing trustworthy to show — never a made-up number.
 */
class BatteryEstimator(
    private val windowMs: Long = 20 * 60_000L,
    private val minDrops: Int = 2,
    private val minSpanMs: Long = 3 * 60_000L,
) {
    private val drops = ArrayDeque<Long>()   // times at which the level dropped by one or more steps
    private var lastPct: Int? = null
    private var lastCharging: Boolean? = null
    private var instMinutes: Float? = null
    private var instTs = 0L

    /** Which source produced the last estimate: "level", "current" or null. */
    var source: String? = null
        private set

    fun reset() { drops.clear(); lastPct = null; instMinutes = null; source = null }

    /**
     * Feed one reading (call about once a second). [currentMa] magnitude of the battery current,
     * [chargeMah] remaining charge, both optional and only from the phone. Returns minutes left
     * while discharging, else null.
     */
    fun update(nowMs: Long, pct: Int?, charging: Boolean, currentMa: Float? = null, chargeMah: Float? = null): Int? {
        if (pct == null || pct !in 0..100) { source = null; return null }
        if (lastCharging != null && lastCharging != charging) reset()
        lastCharging = charging
        val prev = lastPct
        lastPct = pct
        if (charging) { source = null; return null }
        if (prev != null && pct < prev) repeat(prev - pct) { drops.addLast(nowMs) }
        if (prev != null && pct > prev) drops.clear()       // recalibration jump: start over
        // old drops age out, but the last few always stay so a quiet spell does not wipe the estimate
        while (drops.size > minDrops + 1 && nowMs - drops.first() > windowMs) drops.removeFirst()

        // first estimate from current / charge counter, smoothed over about a minute
        val inst = instant(pct, currentMa, chargeMah)
        if (inst != null) {
            val dt = if (instTs == 0L) 0L else nowMs - instTs
            val a = if (instMinutes == null) 1f else (1f - exp(-dt / 60_000f)).coerceIn(0f, 1f)
            instMinutes = instMinutes?.let { it + (inst - it) * a } ?: inst
            instTs = nowMs
        }

        val k = drops.size
        if (k >= minDrops + 1 && drops.last() - drops.first() >= minSpanMs) {
            val avgInterval = (drops.last() - drops.first()).toFloat() / (k - 1)
            val interval = max(avgInterval, (nowMs - drops.last()).toFloat())
            val minutes = pct * interval / 60_000f
            source = "level"
            return clamp(minutes)
        }
        val m = instMinutes
        source = if (m != null) "current" else null
        return m?.let(::clamp)
    }

    private fun instant(pct: Int, currentMa: Float?, chargeMah: Float?): Float? {
        if (currentMa == null || chargeMah == null) return null
        val i = abs(currentMa)
        if (i < 30f || i > 8000f) return null
        if (chargeMah < 20f || chargeMah > 20000f) return null
        // the counter must agree with the level: implied full capacity of a phone battery
        if (pct >= 5) {
            val capacity = chargeMah * 100f / pct
            if (capacity < 1000f || capacity > 12000f) return null
        }
        return chargeMah / i * 60f
    }

    private fun clamp(m: Float): Int? = if (m.isNaN() || m <= 0f) null else m.toInt().coerceIn(1, 48 * 60)

    companion object {
        /** BatteryManager CURRENT_NOW is µA by spec but some devices report mA. */
        fun normaliseCurrentMa(raw: Int): Float? = when {
            raw == Int.MIN_VALUE || raw == 0 -> null
            abs(raw) > 20_000 -> abs(raw) / 1000f
            else -> abs(raw).toFloat()
        }

        /** BatteryManager CHARGE_COUNTER is µAh by spec but some devices report mAh. */
        fun normaliseChargeMah(raw: Int): Float? = when {
            raw == Int.MIN_VALUE || raw <= 0 -> null
            raw > 20_000 -> raw / 1000f
            else -> raw.toFloat()
        }
    }
}
