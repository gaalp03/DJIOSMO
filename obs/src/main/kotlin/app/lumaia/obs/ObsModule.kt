package app.lumaia.obs

import app.lumaia.core.api.KeyValueStore
import app.lumaia.core.protocol.ClientRole
import app.lumaia.core.protocol.StreamProfile
import app.lumaia.server.AuthManager
import app.lumaia.server.ModuleAuth
import app.lumaia.server.ModuleContext
import app.lumaia.server.RemoteModule
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.security.SecureRandom
import java.util.Base64

/**
 * OPTIONAL OBS Studio integration.
 *
 * Adds a clean, overlay-free receiver page at `/obs?k=<key>` for an OBS Browser Source. The key is
 * persistent (so the OBS scene keeps working after app restarts) and independent from the
 * controller pairing; OBS connections are read-only and survive controller disconnects.
 *
 * Remove this module from the app's module list (or from settings.gradle) and nothing else changes.
 */
class ObsModule(private val store: KeyValueStore, private val random: SecureRandom = SecureRandom()) : RemoteModule {
    companion object { private const val KEY = "obs.key.v1" }

    override val id: String = "obs"

    @Volatile var key: String = store.getString(KEY) ?: newKey().also { store.putString(KEY, it) }
        private set

    fun rotateKey(): String { key = newKey(); store.putString(KEY, key); return key }

    private fun newKey(): String {
        val b = ByteArray(16); random.nextBytes(b)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b)
    }

    fun url(baseUrl: String) = "$baseUrl/obs?k=$key"

    override fun install(route: Route, ctx: ModuleContext) {
        route.get("/obs") {
            val k = call.request.queryParameters["k"]
            if (k == null || !AuthManager.constantTimeEquals(k, key)) {
                call.respondText("<!doctype html><meta charset=utf-8><body style=\"background:#000;color:#666;font:16px sans-serif\">" +
                    "Lumaia OBS: hiányzó vagy érvénytelen kulcs / missing or invalid key</body>", ContentType.Text.Html, HttpStatusCode.Forbidden)
                return@get
            }
            val asset = ctx.assets.get("web-obs/obs.html") ?: return@get call.respondText("missing asset", status = HttpStatusCode.InternalServerError)
            call.respondBytes(asset.bytes, ContentType.parse(asset.contentType))
        }
        route.get("/obs/{file}") {
            val f = call.parameters["file"] ?: ""
            if (!f.matches(Regex("[a-z0-9_-]+\\.(js|css)"))) return@get call.respondText("Not found", status = HttpStatusCode.NotFound)
            val asset = ctx.assets.get("web-obs/$f") ?: return@get call.respondText("Not found", status = HttpStatusCode.NotFound)
            call.respondBytes(asset.bytes, ContentType.parse(asset.contentType))
        }
    }

    override fun authenticateHello(hello: JsonObject, remoteIp: String): ModuleAuth? {
        if ((hello["role"] as? JsonPrimitive)?.contentOrNull != "obs") return null
        val k = (hello["obsKey"] as? JsonPrimitive)?.contentOrNull ?: return null
        if (!AuthManager.constantTimeEquals(k, key)) return null
        val profile = (hello["profile"] as? JsonPrimitive)?.contentOrNull?.let { StreamProfile.fromWire(it) } ?: StreamProfile.QUALITY
        return ModuleAuth("OBS ($remoteIp)", ClientRole.OBS, profile)
    }

    override fun describe(baseUrl: String): Map<String, String> = mapOf("url" to url(baseUrl))

    override fun rotateSecret(): Boolean { rotateKey(); return true }
}
