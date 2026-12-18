package app.lumaia.core.gimbal

/**
 * Listen-only guard for an unverified gimbal protocol.
 *
 * - After every (re)connection the gate is closed: no protocol frame reaches the device.
 * - Movement frames pass only while [motionAllowed] is true, which only an explicit user "arm" sets.
 * - A stop frame passes only if a movement frame was actually written on this link; otherwise there
 *   is nothing to stop and the device is left untouched (no stop on disconnect, pause or shutdown).
 *
 * The counters let the diagnostic report prove how many frames were written and how many were held back.
 */
class WriteGate {
    enum class Kind { MOTION, STOP }
    data class Counts(val written: Int = 0, val blocked: Int = 0)

    @Volatile var motionAllowed: Boolean = false
    private var motionSent = false
    private var written = 0
    private var blocked = 0

    /** Call when the link comes up or goes down: closes the gate, keeps the counters. */
    @Synchronized fun linkReset() { motionAllowed = false; motionSent = false }

    /** Returns true if the frame may be written, and counts it either way. */
    @Synchronized fun tryWrite(kind: Kind): Boolean {
        val ok = when (kind) {
            Kind.MOTION -> motionAllowed
            Kind.STOP -> motionSent
        }
        if (ok) { written++; if (kind == Kind.MOTION) motionSent = true } else blocked++
        return ok
    }

    @Synchronized fun counts() = Counts(written, blocked)
}
