package app.lumaia.core.util

/** Monotonic millisecond clock, injectable for tests. */
fun interface Clock {
    fun nowMs(): Long

    companion object {
        val System: Clock = Clock { java.lang.System.nanoTime() / 1_000_000L }
    }
}

/** Manually advanced clock for deterministic unit tests. */
class ManualClock(var timeMs: Long = 0L) : Clock {
    override fun nowMs(): Long = timeMs
    fun advance(ms: Long) { timeMs += ms }
}

internal fun Float.clamp(min: Float, max: Float): Float = if (this < min) min else if (this > max) max else this
internal fun Double.clamp(min: Double, max: Double): Double = if (this < min) min else if (this > max) max else this
