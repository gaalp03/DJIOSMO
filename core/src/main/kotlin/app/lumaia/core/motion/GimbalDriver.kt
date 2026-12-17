package app.lumaia.core.motion

import app.lumaia.core.model.GimbalCaps
import kotlinx.coroutines.flow.StateFlow

/** Link state of a gimbal driver. */
enum class GimbalLink { UNAVAILABLE, DISCONNECTED, SCANNING, CONNECTING, CONNECTED, FAULT }

data class Attitude(val yaw: Float, val pitch: Float, val roll: Float, val timestampMs: Long)

/**
 * Hardware abstraction for a motorised gimbal. Implementations must be thread-safe and
 * non-blocking (commands are queued to the transport).
 *
 * Every speed command carries a validity window: a well-behaved device stops on its own when no
 * new command arrives within that window, which acts as a hardware-side dead-man switch.
 */
interface GimbalDriver {
    val id: String
    val displayName: String
    val experimental: Boolean
    val caps: GimbalCaps
    val link: StateFlow<GimbalLink>
    /** Attitude feedback if the device reports it, else null. */
    val attitude: StateFlow<Attitude?>

    fun sendSpeed(yawDps: Float, pitchDps: Float, rollDps: Float, windowMs: Int): Boolean
    fun sendAbsolute(yaw: Float, pitch: Float, roll: Float, durationMs: Int): Boolean
    fun sendRelative(yaw: Float, pitch: Float, roll: Float, durationMs: Int): Boolean
    /** Commands zero speed immediately. */
    fun stop(): Boolean
}
