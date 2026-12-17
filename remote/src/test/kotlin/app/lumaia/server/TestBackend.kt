package app.lumaia.server

import app.lumaia.core.api.RemoteBackend
import app.lumaia.core.api.RtcBackend
import app.lumaia.core.model.SystemState
import app.lumaia.core.model.Telemetry
import app.lumaia.core.protocol.ClientIdentity
import app.lumaia.core.protocol.CommandResult
import app.lumaia.core.protocol.JoystickInput
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.JsonObject
import java.util.concurrent.CopyOnWriteArrayList

/** Records what the server forwards. Test-only. */
class TestBackend : RemoteBackend {
    override val state = MutableStateFlow(SystemState())
    override val telemetry: Flow<Telemetry> = MutableSharedFlow()
    val commands = CopyOnWriteArrayList<Pair<String, String>>()
    val joysticks = CopyOnWriteArrayList<Pair<JoystickInput, String>>()
    val lost = CopyOnWriteArrayList<String>()
    override val rtc: RtcBackend? = null

    override suspend fun executeCommand(name: String, args: JsonObject, client: ClientIdentity): CommandResult {
        commands += name to client.clientId
        return CommandResult.OK
    }
    override fun onJoystick(input: JoystickInput, client: ClientIdentity) { joysticks += input to client.clientId }
    override fun onControllerLost(reason: String) { lost += reason }
}
