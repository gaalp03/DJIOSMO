package app.lumaia.core

import app.lumaia.core.gimbal.WriteGate
import app.lumaia.core.gimbal.WriteGate.Kind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WriteGateTest {
    @Test fun listenOnlyByDefault() {
        val g = WriteGate()
        assertFalse(g.tryWrite(Kind.MOTION))
        assertFalse(g.tryWrite(Kind.STOP), "no stop when nothing was ever sent (pause / disconnect / shutdown)")
        assertEquals(WriteGate.Counts(written = 0, blocked = 2), g.counts())
    }

    @Test fun motionOnlyAfterArmAndStopOnlyAfterMotion() {
        val g = WriteGate()
        g.motionAllowed = true
        assertFalse(g.tryWrite(Kind.STOP), "armed but not moved yet: still nothing to stop")
        assertTrue(g.tryWrite(Kind.MOTION))
        assertTrue(g.tryWrite(Kind.STOP))
        g.motionAllowed = false
        assertFalse(g.tryWrite(Kind.MOTION), "disarmed: motion refused")
        assertTrue(g.tryWrite(Kind.STOP), "a stop after real motion is still allowed")
    }

    @Test fun reconnectClosesTheGate() {
        val g = WriteGate()
        g.motionAllowed = true
        assertTrue(g.tryWrite(Kind.MOTION))
        g.linkReset()
        assertFalse(g.motionAllowed)
        assertFalse(g.tryWrite(Kind.MOTION))
        assertFalse(g.tryWrite(Kind.STOP))
        assertEquals(WriteGate.Counts(written = 1, blocked = 2), g.counts())
    }
}
