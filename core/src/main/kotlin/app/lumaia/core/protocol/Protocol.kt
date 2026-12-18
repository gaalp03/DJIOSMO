package app.lumaia.core.protocol

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * Wire protocol shared by the Android app, the embedded server and the web clients.
 *
 * Every WebSocket message is a JSON object with a `t` (type) field.
 * Client → server: hello, ping, cmd, joy, rtc.request, rtc.answer, rtc.ice, control.request,
 *                  control.release, control.respond, bye
 * Server → client: welcome, denied, pong, ack, state, telemetry, session, rtc.offer, rtc.ice,
 *                  control.requested, toast
 */
object Wire {
    const val PROTOCOL_VERSION = 1

    val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
        isLenient = false
    }
}

/** Roles a connected client can hold. Only one CONTROLLER at a time. */
enum class ClientRole { CONTROLLER, VIEWER, OBS }

/** Grants attached to a paired device token. */
enum class Grant { CONTROL, VIEW }

@Serializable
data class IceCandidateDto(val candidate: String, val sdpMid: String? = null, val sdpMLineIndex: Int = 0)

/** Normalised joystick sample as sent by a controller (already shaped client-side is NOT assumed). */
@Serializable
data class JoystickInput(
    val seq: Long,
    /** -1 (left) … 1 (right) */
    val x: Float,
    /** -1 (down) … 1 (up) */
    val y: Float,
    /** Optional continuous zoom rate -1 … 1 */
    val z: Float = 0f,
)

@Serializable
data class CommandResult(val ok: Boolean, val error: String? = null, val data: JsonObject? = null) {
    companion object {
        val OK = CommandResult(true)
        fun fail(code: String) = CommandResult(false, code)
    }
}

/** Identity of a client issuing commands (as resolved by the server). */
data class ClientIdentity(val clientId: String, val name: String, val role: ClientRole, val remoteAddress: String)

/** Streaming quality profiles requested in the specification. */
enum class StreamProfile(val wire: String) {
    PERFORMANCE("performance"), BALANCED("balanced"), QUALITY("quality");

    companion object {
        fun fromWire(s: String?): StreamProfile = entries.firstOrNull { it.wire == s } ?: BALANCED
    }
}

/** Error codes returned in [CommandResult.error]; the web UI translates them. */
object Errors {
    const val NOT_CONTROLLER = "not_controller"
    const val UNKNOWN_COMMAND = "unknown_command"
    const val BAD_ARGS = "bad_args"
    const val UNSUPPORTED = "unsupported"
    const val BUSY = "busy"
    const val NOT_READY = "not_ready"
    const val GIMBAL_UNAVAILABLE = "gimbal_unavailable"
    const val GIMBAL_NOT_ARMED = "gimbal_not_armed"
    const val GIMBAL_FAULT = "gimbal_fault"
    /** Connected, but no valid (CRC-checked) frame has arrived from the gimbal yet: motion stays locked. */
    const val GIMBAL_UNVERIFIED = "gimbal_unverified"
    const val GIMBAL_NOT_CALIBRATED = "gimbal_not_calibrated"
    const val GIMBAL_NO_POSITION = "gimbal_no_position"
    const val GIMBAL_ROLL_UNAVAILABLE = "gimbal_roll_unavailable"
    const val RECORDING_ACTIVE = "recording_active"
    const val STORAGE_FULL = "storage_full"
    const val INTERNAL = "internal"
}
