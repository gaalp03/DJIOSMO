package app.lumaia.core

import app.lumaia.core.power.BatteryEstimator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BatteryEstimatorTest {
    private val min = 60_000L

    @Test fun levelRateGivesMinutesLeft() {
        val e = BatteryEstimator()
        var out: Int? = null
        // 1 % every 3 minutes from 80 %, readings once a second
        for (s in 0..(12 * 60)) {
            val t = s * 1000L
            val pct = 80 - (t / (3 * min)).toInt()
            out = e.update(t, pct, charging = false)
        }
        // 76 % left at 1 %/3 min ≈ 228 min
        assertEquals("level", e.source)
        assertEquals(228f, out!!.toFloat(), 8f)
    }

    @Test fun nothingBeforeEnoughDataAndNothingWhileCharging() {
        val e = BatteryEstimator()
        for (s in 0..60) assertNull(e.update(s * 1000L, 90, charging = false))
        assertNull(e.source)
        for (s in 61..120) assertNull(e.update(s * 1000L, 90, charging = true))
    }

    @Test fun currentAndCounterGiveAFirstEstimate() {
        val e = BatteryEstimator()
        // 3600 mAh left at 1200 mA -> 180 min
        val m = e.update(0, 80, false, BatteryEstimator.normaliseCurrentMa(-1_200_000), BatteryEstimator.normaliseChargeMah(3_600_000))
        assertEquals("current", e.source)
        assertEquals(180, m)
        // implausible counter (does not match the level) is ignored
        val e2 = BatteryEstimator()
        assertNull(e2.update(0, 80, false, 1200f, 90f))
    }

    @Test fun lighterLoadStretchesTheEstimate() {
        val e = BatteryEstimator()
        for (s in 0..(9 * 60)) { val t = s * 1000L; e.update(t, 60 - (t / (3 * min)).toInt(), false) }
        val busy = e.update(9 * min + 1000, 57, false)!!
        // then the level stays for 15 minutes (lighter load): the estimate must grow
        var later = busy
        for (s in 1..(15 * 60)) later = e.update(9 * min + 1000 + s * 1000L, 57, false)!!
        assertTrue("$later > $busy", later > busy * 2)
    }

    @Test fun unitNormalisation() {
        assertEquals(1500f, BatteryEstimator.normaliseCurrentMa(1500)!!, 0f)       // mA devices
        assertEquals(1500f, BatteryEstimator.normaliseCurrentMa(-1_500_000)!!, 0f) // µA, discharging negative
        assertNull(BatteryEstimator.normaliseCurrentMa(Int.MIN_VALUE))
        assertEquals(4200f, BatteryEstimator.normaliseChargeMah(4_200_000)!!, 0f)
        assertEquals(4200f, BatteryEstimator.normaliseChargeMah(4200)!!, 0f)
    }
}
