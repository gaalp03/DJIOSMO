package app.lumaia.server

import app.lumaia.core.api.RemoteBackend
import app.lumaia.core.api.RtcSession
import app.lumaia.core.api.RtcSessionListener
import app.lumaia.core.model.SystemState
import app.lumaia.core.model.Telemetry
import app.lumaia.core.protocol.ClientIdentity
import app.lumaia.core.protocol.ClientRole
import app.lumaia.core.protocol.CommandResult
import app.lumaia.core.protocol.Errors
import app.lumaia.core.protocol.Grant
import app.lumaia.core.protocol.IceCandidateDto
import app.lumaia.core.protocol.JoystickInput
import app.lumaia.core.protocol.StreamProfile
import app.lumaia.core.protocol.Wire
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.plugins.origin
import io.ktor.server.request.header
import io.ktor.server.request.receiveChannel
import io.ktor.server.request.receiveText
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.server.websocket.DefaultWebSocketServerSession
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.webSocket
import io.ktor.utils.io.readAvailable
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** Snapshot of connected clients for the phone UI. */
data class ConnectedClient(
    val id: String,
    val name: String,
    val role: ClientRole,
    val ip: String,
    val isController: Boolean,
    val deviceId: String?,
    val streaming: Boolean,
)

data class SessionSnapshot(val clients: List<ConnectedClient> = emptyList(), val controllerId: String? = null) {
    val controllerName: String? get() = clients.firstOrNull { it.id == controllerId }?.name
}

/**
 * Embedded HTTP + WebSocket server (Ktor CIO). Serves the web UI, handles pairing, enforces one
 * active controller, relays WebRTC signalling and forwards commands to the [RemoteBackend].
 */
class LumaiaServer(
    val config: ServerConfig,
    private val backend: RemoteBackend,
    val auth: AuthManager,
    private val modules: List<RemoteModule> = emptyList(),
    val assets: StaticAssets = StaticAssets(),
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var engine: EmbeddedServer<*, *>? = null
    private val clients = ConcurrentHashMap<String, Client>()
    private val arbiter = ControlArbiter(clock)
    private val idCounter = AtomicInteger(0)
    private val rnd = SecureRandom()
    private val _sessions = MutableStateFlow(SessionSnapshot())
    val sessions: StateFlow<SessionSnapshot> = _sessions

    @Volatile var boundPort: Int = -1
        private set

    private val moduleContext = object : ModuleContext {
        override val config: ServerConfig get() = this@LumaiaServer.config
        override val assets: StaticAssets get() = this@LumaiaServer.assets
    }

    private inner class Client(
        val id: String,
        val name: String,
        val role: ClientRole,
        val grants: Set<Grant>,
        val ip: String,
        val deviceId: String?,
        val ws: DefaultWebSocketServerSession,
    ) {
        val outbox = Channel<String>(512)
        @Volatile var rtc: RtcSession? = null
        @Volatile var lastRx: Long = clock()
        @Volatile var heartbeatLost = false
        val identity get() = ClientIdentity(id, name, role, ip)
        fun send(text: String) { if (outbox.trySend(text).isFailure) scope.launch { runCatching { ws.close(CloseReason(CloseReason.Codes.TRY_AGAIN_LATER, "slow")) } } }
        fun sendLossy(text: String) { outbox.trySend(text) }
    }

    // ------------------------------------------------------------------ lifecycle

    fun start(): Int {
        var lastError: Throwable? = null
        for (i in 0..config.portFallbacks) {
            val port = config.port + i
            try {
                val srv = embeddedServer(CIO, port = port, host = "0.0.0.0") { configure() }
                srv.start(wait = false)
                engine = srv
                boundPort = port
                startLoops()
                return port
            } catch (t: Throwable) {
                lastError = t
            }
        }
        throw IllegalStateException("No free port from ${config.port}", lastError)
    }

    fun stop() {
        clients.values.forEach { c -> c.rtc?.close() }
        scope.cancel()
        engine?.stop(500, 1500)
        engine = null
        clients.clear()
    }

    /** Local override from the phone UI (null = nobody controls remotely). */
    fun forceController(clientId: String?) {
        val old = arbiter.controllerId
        arbiter.force(clientId)
        if (old != null && old != clientId) backend.onControllerLost("handover")
        publishSessions()
    }

    fun kick(clientId: String) {
        clients[clientId]?.let { c -> scope.launch { runCatching { c.ws.close(CloseReason(CloseReason.Codes.NORMAL, "kicked")) } } }
    }

    fun revokeDevice(deviceId: String) {
        auth.revoke(deviceId)
        clients.values.filter { it.deviceId == deviceId }.forEach { kick(it.id) }
    }

    fun revokeAllDevices() {
        auth.revokeAll()
        clients.values.filter { it.role != ClientRole.OBS }.forEach { kick(it.id) }
    }

    fun moduleInfo(baseUrl: String): Map<String, Map<String, String>> = modules.associate { it.id to it.describe(baseUrl) }

    // ------------------------------------------------------------------ HTTP

    private fun Application.configure() {
        install(WebSockets) {
            pingPeriodMillis = 10_000
            timeoutMillis = 25_000
            maxFrameSize = 512 * 1024
            masking = false
        }
        intercept(ApplicationCallPipeline.Plugins) {
            val r = context.response
            r.header("X-Content-Type-Options", "nosniff")
            r.header("Referrer-Policy", "no-referrer")
            r.header("Cache-Control", "no-cache")
            r.header(
                "Content-Security-Policy",
                "default-src 'self'; img-src 'self' data: blob:; media-src 'self' blob: mediastream:; " +
                    "connect-src 'self' ws: wss:; style-src 'self' 'unsafe-inline'; script-src 'self'; frame-ancestors 'none'",
            )
        }
        routing {
            page("/", "web/index.html")
            page("/pair", "web/index.html")
            page("/control", "web/control.html")
            page("/monitor", "web/monitor.html")
            page("/tools/network", "web/network.html")
            page("/tools/clock", "web/clock.html")
            page("/manifest.webmanifest", "web/manifest.webmanifest")
            get("/favicon.ico") { serve(call, "web/static/img/icon-192.png") }
            get("/static/{path...}") {
                val p = call.parameters.getAll("path")?.joinToString("/") ?: ""
                serve(call, "web/static/$p")
            }
            get("/api/info") {
                call.respondJson(buildJsonObject {
                    put("name", config.appName); put("version", config.appVersion); put("protocol", Wire.PROTOCOL_VERSION)
                })
            }
            get("/api/ping") { call.respondJson(buildJsonObject { put("t", clock()) }) }
            post("/api/pair") { handlePair(call) }
            get("/api/session") {
                val dev = authorize(call) ?: return@get
                call.respondJson(buildJsonObject {
                    put("deviceId", dev.id); put("name", dev.name)
                    put("grants", buildJsonArray { dev.grants.forEach { add(JsonPrimitive(it.name.lowercase())) } })
                })
            }
            post("/api/logout") {
                val dev = authorize(call) ?: return@post
                revokeDevice(dev.id)
                call.respondJson(buildJsonObject { put("ok", true) })
            }
            get("/api/net/download") {
                authorize(call) ?: return@get
                val size = (call.request.queryParameters["bytes"]?.toIntOrNull() ?: 1_000_000).coerceIn(1, 20_000_000)
                val buf = ByteArray(size).also { rnd.nextBytes(it) }
                call.respondBytes(buf, ContentType.Application.OctetStream)
            }
            post("/api/net/upload") {
                authorize(call) ?: return@post
                val start = System.nanoTime()
                val ch = call.receiveChannel()
                val buf = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val n = ch.readAvailable(buf, 0, buf.size)
                    if (n < 0) break
                    total += n
                    if (total > 50_000_000) break
                }
                val ms = (System.nanoTime() - start) / 1_000_000.0
                call.respondJson(buildJsonObject { put("bytes", total); put("ms", ms) })
            }
            webSocket("/ws") { handleSocket(this) }
            modules.forEach { it.install(this, moduleContext) }
        }
    }

    private fun Route.page(path: String, resource: String) { get(path) { serve(call, resource) } }

    private suspend fun serve(call: ApplicationCall, resource: String) {
        val asset = assets.get(resource)
        if (asset == null) { call.respondText("Not found", status = HttpStatusCode.NotFound); return }
        if (call.request.header(HttpHeaders.IfNoneMatch) == asset.etag) { call.respond(HttpStatusCode.NotModified); return }
        call.response.header(HttpHeaders.ETag, asset.etag)
        call.respondBytes(asset.bytes, ContentType.parse(asset.contentType))
    }

    private suspend fun ApplicationCall.respondJson(obj: JsonObject, status: HttpStatusCode = HttpStatusCode.OK) =
        respondText(Wire.json.encodeToString(JsonObject.serializer(), obj), ContentType.Application.Json, status)

    private suspend fun authorize(call: ApplicationCall): DeviceRecord? {
        val bearer = call.request.header(HttpHeaders.Authorization)?.removePrefix("Bearer ")?.trim()
        val token = bearer ?: call.request.queryParameters["token"]
        val dev = auth.authenticate(token)
        if (dev == null) call.respondJson(buildJsonObject { put("error", "unauthorized") }, HttpStatusCode.Unauthorized)
        return dev
    }

    private suspend fun handlePair(call: ApplicationCall) {
        val ip = call.request.origin.remoteAddress
        val body = runCatching { Wire.json.parseToJsonElement(call.receiveText().take(4096)).jsonObject }.getOrNull()
        if (body == null) { call.respondJson(buildJsonObject { put("error", "bad_request") }, HttpStatusCode.BadRequest); return }
        val outcome = auth.pair(body.str("pin"), body.str("secret"), body.str("name") ?: "Eszköz", ip)
        when (outcome) {
            is PairOutcome.Success -> call.respondJson(buildJsonObject {
                put("token", outcome.token); put("deviceId", outcome.device.id)
                put("grants", buildJsonArray { outcome.device.grants.forEach { add(JsonPrimitive(it.name.lowercase())) } })
            })
            is PairOutcome.Failure -> call.respondJson(
                buildJsonObject { put("error", outcome.code); put("retryAfter", outcome.retryAfterSec) },
                if (outcome.code == "locked") HttpStatusCode.TooManyRequests else HttpStatusCode.Unauthorized,
            )
        }
    }

    // ------------------------------------------------------------------ WebSocket

    private suspend fun handleSocket(ws: DefaultWebSocketServerSession) {
        val ip = ws.call.request.origin.remoteAddress
        val first = withTimeoutOrNull(5_000) { ws.incoming.receiveCatching().getOrNull() } as? Frame.Text
        val hello = first?.let { runCatching { Wire.json.parseToJsonElement(it.readText()).jsonObject }.getOrNull() }
        if (hello == null || hello.str("t") != "hello") { ws.close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "hello expected")); return }
        if (clients.size >= config.maxClients) { deny(ws, "full"); return }

        val requested = hello.str("role") ?: "viewer"
        var name = hello.str("name")?.take(40) ?: "Eszköz"
        val role: ClientRole
        val grants: Set<Grant>
        var deviceId: String? = null
        var preferredProfile: StreamProfile? = null
        val device = auth.authenticate(hello.str("token"))
        if (device != null) {
            deviceId = device.id
            name = device.name
            grants = device.grants
            role = if (requested == "controller" && Grant.CONTROL in grants) ClientRole.CONTROLLER else ClientRole.VIEWER
        } else {
            val modAuth = modules.firstNotNullOfOrNull { runCatching { it.authenticateHello(hello, ip) }.getOrNull() }
            if (modAuth == null) { deny(ws, "auth"); return }
            name = modAuth.name
            role = modAuth.role
            grants = setOf(Grant.VIEW)
            preferredProfile = modAuth.profile
        }

        val id = "c" + idCounter.incrementAndGet().toString(36) + Integer.toHexString(rnd.nextInt(0xFFFF))
        val client = Client(id, name, role, grants, ip, deviceId, ws)
        clients[id] = client
        val sender = scope.launch {
            for (m in client.outbox) {
                runCatching { ws.send(Frame.Text(m)) }.onFailure { return@launch }
            }
        }
        var controlGranted = false
        if (role == ClientRole.CONTROLLER) {
            controlGranted = arbiter.request(id, name, true) is ControlArbiter.Decision.Granted
            if (controlGranted) backend.onControllerLost("new_controller") // make sure nothing is moving
        }
        client.send(encode(buildJsonObject {
            put("t", "welcome")
            put("clientId", id)
            put("role", role.name.lowercase())
            put("grants", buildJsonArray { grants.forEach { add(JsonPrimitive(it.name.lowercase())) } })
            put("isController", controlGranted)
            put("serverTime", clock())
            put("protocol", Wire.PROTOCOL_VERSION)
            preferredProfile?.let { put("profile", it.wire) }
            put("state", stateJson(backend.state.value))
        }))
        publishSessions()

        try {
            for (frame in ws.incoming) {
                if (frame !is Frame.Text) continue
                client.lastRx = clock()
                if (client.heartbeatLost) client.heartbeatLost = false
                val text = frame.readText()
                if (text.length > 256 * 1024) continue
                val msg = runCatching { Wire.json.parseToJsonElement(text).jsonObject }.getOrNull() ?: continue
                runCatching { handleMessage(client, msg) }
            }
        } finally {
            clients.remove(id)
            client.rtc?.close()
            client.rtc = null
            if (arbiter.clientGone(id)) backend.onControllerLost("disconnect")
            client.outbox.close()
            sender.cancel()
            publishSessions()
        }
    }

    private suspend fun deny(ws: DefaultWebSocketServerSession, reason: String) {
        runCatching { ws.send(Frame.Text(encode(buildJsonObject { put("t", "denied"); put("reason", reason) }))) }
        ws.close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, reason))
    }

    private fun isController(c: Client) = arbiter.controllerId == c.id

    private suspend fun handleMessage(c: Client, msg: JsonObject) {
        when (msg.str("t")) {
            "ping" -> c.send(encode(buildJsonObject {
                put("t", "pong"); msg["id"]?.let { put("id", it) }; msg["ts"]?.let { put("ts", it) }; put("srv", clock())
            }))
            "joy" -> handleJoy(c, msg)
            "focus" -> if (isController(c) && msg.str("state") == "lost") backend.onControllerLost("focus_lost")
            "cmd" -> handleCommand(c, msg)
            "control.request" -> requestControl(c)
            "control.release" -> if (arbiter.release(c.id)) { backend.onControllerLost("released"); publishSessions() }
            "control.respond" -> {
                val granted = arbiter.respond(c.id, msg.str("requestId") ?: "", msg.bool("accept") == true)
                if (granted != null) { backend.onControllerLost("handover"); publishSessions() }
                else msg.str("requestId")?.let { rid -> notifyDenied(rid) }
            }
            "rtc.request" -> startRtc(c, msg)
            "rtc.answer" -> msg.str("sdp")?.let { c.rtc?.onRemoteAnswer(it) }
            "rtc.ice" -> msg.str("candidate")?.let { cand ->
                c.rtc?.onRemoteIce(IceCandidateDto(cand, msg.str("sdpMid"), msg.int("sdpMLineIndex") ?: 0))
            }
            "rtc.profile" -> c.rtc?.setProfile(StreamProfile.fromWire(msg.str("profile")))
            "rtc.stop" -> { c.rtc?.close(); c.rtc = null; publishSessions() }
        }
    }

    private val pendingRequesters = ConcurrentHashMap<String, String>() // requestId -> clientId

    private fun notifyDenied(requestId: String) {
        val who = pendingRequesters.remove(requestId) ?: return
        clients[who]?.send(encode(buildJsonObject { put("t", "control.denied") }))
    }

    private fun requestControl(c: Client) {
        when (val d = arbiter.request(c.id, c.name, Grant.CONTROL in c.grants)) {
            is ControlArbiter.Decision.Granted -> { backend.onControllerLost("new_controller"); publishSessions() }
            is ControlArbiter.Decision.Denied -> c.send(encode(buildJsonObject { put("t", "control.denied"); put("reason", d.reason) }))
            is ControlArbiter.Decision.Asked -> {
                pendingRequesters[d.pending.requestId] = c.id
                val owner = clients[d.pending.ownerClientId]
                if (owner == null) { arbiter.force(c.id); publishSessions() }
                else {
                    owner.send(encode(buildJsonObject {
                        put("t", "control.requested"); put("requestId", d.pending.requestId); put("from", c.name)
                    }))
                    c.send(encode(buildJsonObject { put("t", "control.pending") }))
                }
            }
        }
    }

    private fun handleJoy(c: Client, msg: JsonObject) {
        if (!isController(c)) return
        val x = msg.float("x") ?: return
        val y = msg.float("y") ?: return
        val seq = msg.long("seq") ?: return
        backend.onJoystick(JoystickInput(seq, x.coerceIn(-1f, 1f), y.coerceIn(-1f, 1f), (msg.float("z") ?: 0f).coerceIn(-1f, 1f)), c.identity)
    }

    private suspend fun handleCommand(c: Client, msg: JsonObject) {
        val name = msg.str("name") ?: return
        val reqId = msg["id"]
        val args = (msg["args"] as? JsonObject) ?: JsonObject(emptyMap())
        val result: CommandResult = when {
            // OBS sources are receive-only: they may at most ask for a keyframe.
            c.role == ClientRole.OBS && name != "stream.keyframe" -> CommandResult.fail(Errors.NOT_CONTROLLER)
            name.startsWith("auth.") || name.startsWith("session.") -> serverCommand(c, name, args)
            isController(c) || name in backend.viewerCommands -> runCatching { backend.executeCommand(name, args, c.identity) }
                .getOrElse { CommandResult.fail(Errors.INTERNAL) }
            else -> CommandResult.fail(Errors.NOT_CONTROLLER)
        }
        c.send(encode(buildJsonObject {
            put("t", "ack"); reqId?.let { put("id", it) }; put("name", name); put("ok", result.ok)
            result.error?.let { put("error", it) }; result.data?.let { put("data", it) }
        }))
    }

    private fun serverCommand(c: Client, name: String, args: JsonObject): CommandResult {
        if (!isController(c)) return CommandResult.fail(Errors.NOT_CONTROLLER)
        return when (name) {
            "auth.devices" -> CommandResult(true, data = buildJsonObject {
                put("devices", buildJsonArray {
                    auth.list().forEach { d -> add(buildJsonObject {
                        put("id", d.id); put("name", d.name); put("lastSeen", d.lastSeen)
                        put("control", Grant.CONTROL in d.grants)
                    }) }
                })
            })
            "auth.revoke" -> { val id = args.str("deviceId") ?: return CommandResult.fail(Errors.BAD_ARGS); revokeDevice(id); CommandResult.OK }
            "auth.rotatePin" -> { auth.rotatePin(); CommandResult.OK }
            "session.kick" -> { val id = args.str("clientId") ?: return CommandResult.fail(Errors.BAD_ARGS); if (id != c.id) kick(id); CommandResult.OK }
            else -> CommandResult.fail(Errors.UNKNOWN_COMMAND)
        }
    }

    private fun startRtc(c: Client, msg: JsonObject) {
        val rtcBackend = backend.rtc
        if (rtcBackend == null) { c.send(encode(buildJsonObject { put("t", "rtc.error"); put("reason", "unavailable") })); return }
        c.rtc?.close()
        c.rtc = null
        val default = when (c.role) { ClientRole.OBS -> StreamProfile.QUALITY; else -> StreamProfile.fromWire(backend.state.value.stream.defaultProfile) }
        val profile = msg.str("profile")?.let { StreamProfile.fromWire(it) } ?: default
        val listener = object : RtcSessionListener {
            override fun onLocalOffer(sdp: String) = c.send(encode(buildJsonObject { put("t", "rtc.offer"); put("sdp", sdp) }))
            override fun onLocalIce(candidate: IceCandidateDto) = c.send(encode(buildJsonObject {
                put("t", "rtc.ice"); put("candidate", candidate.candidate); candidate.sdpMid?.let { put("sdpMid", it) }; put("sdpMLineIndex", candidate.sdpMLineIndex)
            }))
            override fun onConnectionState(state: String) {
                c.send(encode(buildJsonObject { put("t", "rtc.state"); put("state", state) }))
                publishSessions()
            }
            override fun onDataMessage(text: String) {
                c.lastRx = clock()
                val m = runCatching { Wire.json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
                when (m.str("t")) {
                    "joy" -> handleJoy(c, m)
                    "ping" -> c.rtc?.sendData(encode(buildJsonObject { put("t", "pong"); m["id"]?.let { put("id", it) }; m["ts"]?.let { put("ts", it) }; put("srv", clock()) }))
                }
            }
        }
        val session = rtcBackend.createSession(c.identity, profile, Grant.CONTROL in c.grants, listener)
        if (session == null) { c.send(encode(buildJsonObject { put("t", "rtc.error"); put("reason", "limit") })); return }
        c.rtc = session
        session.start()
        publishSessions()
    }

    // ------------------------------------------------------------------ broadcast loops

    private var loopsJob: Job? = null

    private fun startLoops() {
        loopsJob = scope.launch {
            launch {
                var last: SystemState? = null
                while (isActive) {
                    val s = backend.state.value
                    if (s !== last) {
                        last = s
                        val text = encode(buildJsonObject { put("t", "state"); put("state", stateJson(s)) })
                        clients.values.forEach { it.sendLossy(text) }
                    }
                    delay(200)
                }
            }
            launch {
                backend.telemetry.collect { t ->
                    val text = encode(buildJsonObject { put("t", "telemetry"); put("d", Wire.json.encodeToJsonElement(Telemetry.serializer(), t)) })
                    clients.values.forEach { if (it.role != ClientRole.OBS) it.sendLossy(text) }
                }
            }
            launch {
                while (isActive) {
                    delay(250)
                    val now = clock()
                    arbiter.expire().forEach { notifyDenied(it.requestId) }
                    val ctl = arbiter.controllerId?.let { clients[it] }
                    if (ctl != null && !ctl.heartbeatLost && now - ctl.lastRx > 1_500) {
                        ctl.heartbeatLost = true
                        backend.onControllerLost("heartbeat")
                    }
                    clients.values.filter { now - it.lastRx > 30_000 }.forEach { kick(it.id) }
                }
            }
        }
    }

    private fun publishSessions() {
        val ctl = arbiter.controllerId
        val list = clients.values.sortedBy { it.id }.map {
            ConnectedClient(it.id, it.name, it.role, it.ip, it.id == ctl, it.deviceId, it.rtc != null)
        }
        _sessions.value = SessionSnapshot(list, ctl)
        val base = buildJsonObject {
            put("t", "session")
            put("controllerId", ctl)
            put("controllerName", list.firstOrNull { it.isController }?.name)
            put("clients", JsonArray(list.map { cl -> buildJsonObject {
                put("id", cl.id); put("name", cl.name); put("role", cl.role.name.lowercase()); put("controller", cl.isController); put("streaming", cl.streaming)
            } }))
        }
        clients.values.forEach { c ->
            val personal = JsonObject(base + ("you" to JsonPrimitive(c.id)) + ("isController" to JsonPrimitive(c.id == ctl)))
            c.send(encode(personal))
        }
    }

    // ------------------------------------------------------------------ helpers

    private fun stateJson(s: SystemState): JsonElement = Wire.json.encodeToJsonElement(SystemState.serializer(), s)
    private fun encode(o: JsonObject): String = Wire.json.encodeToString(JsonObject.serializer(), o)
}

internal fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.contentOrNull
internal fun JsonObject.bool(k: String): Boolean? = (this[k] as? JsonPrimitive)?.booleanOrNull
internal fun JsonObject.int(k: String): Int? = (this[k] as? JsonPrimitive)?.intOrNull
internal fun JsonObject.long(k: String): Long? = (this[k] as? JsonPrimitive)?.longOrNull
internal fun JsonObject.float(k: String): Float? = (this[k] as? JsonPrimitive)?.floatOrNull?.takeIf { it.isFinite() }
