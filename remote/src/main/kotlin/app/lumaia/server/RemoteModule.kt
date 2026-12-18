package app.lumaia.server

import app.lumaia.core.protocol.ClientRole
import app.lumaia.core.protocol.StreamProfile
import io.ktor.server.routing.Route
import kotlinx.serialization.json.JsonObject

/**
 * Optional server extension (e.g. the OBS receiver). Modules add routes and may authenticate
 * special clients, but they never reach into camera, streaming or gimbal code.
 */
interface RemoteModule {
    val id: String

    fun install(route: Route, ctx: ModuleContext)

    /** Alternative authentication for a WebSocket `hello` (e.g. OBS key). */
    fun authenticateHello(hello: JsonObject, remoteIp: String): ModuleAuth? = null

    /** Information for the phone UI (URLs etc.), keyed by module id. */
    fun describe(baseUrl: String): Map<String, String> = emptyMap()

    /** Replaces the module's access secret (e.g. the OBS key). Returns false if it has none. */
    fun rotateSecret(): Boolean = false
}

data class ModuleAuth(val name: String, val role: ClientRole, val profile: StreamProfile? = null)

interface ModuleContext {
    val config: ServerConfig
    val assets: StaticAssets
}

data class ServerConfig(
    val port: Int = 8080,
    val portFallbacks: Int = 10,
    val appName: String = "Lumaia Remote",
    val appVersion: String = "1.0.0",
    val maxClients: Int = 16,
)
