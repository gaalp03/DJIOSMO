package app.lumaia.core.api

import app.lumaia.core.model.SystemState
import app.lumaia.core.model.Telemetry
import app.lumaia.core.protocol.ClientIdentity
import app.lumaia.core.protocol.CommandResult
import app.lumaia.core.protocol.IceCandidateDto
import app.lumaia.core.protocol.JoystickInput
import app.lumaia.core.protocol.StreamProfile
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.JsonObject

/**
 * Everything the remote-control server needs from the camera system.
 *
 * The server never talks to Camera2, WebRTC or Bluetooth directly – the Android app implements
 * this interface and routes commands to the camera, streaming and gimbal modules. This keeps the
 * server (and the optional OBS module) replaceable and testable on a plain JVM.
 */
interface RemoteBackend {
    val state: StateFlow<SystemState>
    val telemetry: Flow<Telemetry>

    /** Executes a named command (see docs/PROTOCOL.md). Only called for the active controller,
     *  except for commands listed in [viewerCommands]. */
    suspend fun executeCommand(name: String, args: JsonObject, client: ClientIdentity): CommandResult

    /** High-rate joystick sample from the active controller. Must be cheap and non-blocking. */
    fun onJoystick(input: JoystickInput, client: ClientIdentity)

    /** The active controller disconnected, went to background or lost control: stop all motion now. */
    fun onControllerLost(reason: String)

    /** WebRTC signalling, or null when streaming is not available. */
    val rtc: RtcBackend?

    /** Commands a read-only viewer may run (e.g. requesting a keyframe). */
    val viewerCommands: Set<String> get() = setOf("stream.keyframe")
}

interface RtcBackend {
    /** Creates a WebRTC send session for a client. Returns null when the session limit is reached. */
    fun createSession(client: ClientIdentity, profile: StreamProfile, withDataChannel: Boolean, listener: RtcSessionListener): RtcSession?
}

interface RtcSession {
    val id: String
    fun start()
    fun onRemoteAnswer(sdp: String)
    fun onRemoteIce(candidate: IceCandidateDto)
    fun setProfile(profile: StreamProfile)
    /** Sends text on the control data channel (no-op if it is not open). */
    fun sendData(text: String)
    fun close()
}

interface RtcSessionListener {
    fun onLocalOffer(sdp: String)
    fun onLocalIce(candidate: IceCandidateDto)
    /** new | connecting | connected | disconnected | failed | closed */
    fun onConnectionState(state: String)
    /** Text received on the unreliable control data channel. */
    fun onDataMessage(text: String)
}

/** Simple persistent key/value store (SharedPreferences on Android, in-memory in tests). */
interface KeyValueStore {
    fun getString(key: String): String?
    fun putString(key: String, value: String?)
}

class InMemoryKeyValueStore : KeyValueStore {
    private val map = java.util.concurrent.ConcurrentHashMap<String, String>()
    override fun getString(key: String): String? = map[key]
    override fun putString(key: String, value: String?) { if (value == null) map.remove(key) else map[key] = value }
}
