package app.lumaia.server

import app.lumaia.core.api.InMemoryKeyValueStore
import app.lumaia.core.protocol.Wire
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.WebSocket
import java.util.concurrent.CompletionStage
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class ServerIntegrationTest {
    private val backend = TestBackend()
    private lateinit var server: LumaiaServer
    private var port = 0
    private val http = HttpClient.newHttpClient()

    @Before fun start() {
        server = LumaiaServer(ServerConfig(port = 18000 + (Math.random() * 2000).toInt()), backend, AuthManager(InMemoryKeyValueStore()))
        port = server.start()
    }

    @After fun stop() = server.stop()

    private fun get(path: String) = http.send(HttpRequest.newBuilder(URI("http://127.0.0.1:$port$path")).build(), HttpResponse.BodyHandlers.ofString())
    private fun post(path: String, body: String) = http.send(
        HttpRequest.newBuilder(URI("http://127.0.0.1:$port$path")).POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString())

    private fun pair(): String {
        val r = post("/api/pair", """{"pin":"${server.auth.pin}","name":"Teszt iPhone"}""")
        assertEquals(200, r.statusCode())
        return Wire.json.parseToJsonElement(r.body()).jsonObject["token"]!!.jsonPrimitive.content
    }

    inner class Ws(hello: String) : WebSocket.Listener {
        val messages = LinkedBlockingQueue<JsonObject>()
        private val sb = StringBuilder()
        val ws: WebSocket = http.newWebSocketBuilder().buildAsync(URI("ws://127.0.0.1:$port/ws"), this).get(5, TimeUnit.SECONDS)
        init { ws.sendText(hello, true).get() }
        override fun onText(webSocket: WebSocket, data: CharSequence, last: Boolean): CompletionStage<*>? {
            sb.append(data)
            if (last) { messages += Wire.json.parseToJsonElement(sb.toString()).jsonObject; sb.clear() }
            webSocket.request(1)
            return null
        }
        fun send(s: String) = ws.sendText(s, true).get()
        fun next(type: String, timeoutMs: Long = 3000): JsonObject {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (true) {
                val left = deadline - System.currentTimeMillis()
                check(left > 0) { "no '$type' message" }
                val m = messages.poll(left, TimeUnit.MILLISECONDS) ?: continue
                if (m["t"]?.jsonPrimitive?.content == type) return m
            }
        }
        fun close() = ws.sendClose(WebSocket.NORMAL_CLOSURE, "bye").get()
    }

    @Test fun publicEndpointsAndSecurityHeaders() {
        val r = get("/api/info")
        assertEquals(200, r.statusCode())
        assertTrue(r.body().contains("Lumaia Remote"))
        assertTrue(r.headers().firstValue("Content-Security-Policy").isPresent)
        assertEquals(401, get("/api/session").statusCode())
        assertEquals(404, get("/static/../../etc/passwd").statusCode())
    }

    @Test fun wrongPinRejected() {
        val wrong = if (server.auth.pin == "000000") "111111" else "000000"
        assertEquals(401, post("/api/pair", """{"pin":"$wrong"}""").statusCode())
    }

    @Test fun unauthenticatedSocketDenied() {
        val ws = Ws("""{"t":"hello","token":"nope","role":"controller"}""")
        assertEquals("auth", ws.next("denied")["reason"]!!.jsonPrimitive.content)
    }

    @Test fun controllerFlowAndViewerRestrictions() {
        val t1 = pair(); val t2 = pair()
        val a = Ws("""{"t":"hello","token":"$t1","role":"controller"}""")
        val w = a.next("welcome")
        assertEquals("true", w["isController"]!!.jsonPrimitive.content)

        a.send("""{"t":"cmd","id":1,"name":"record.start","args":{}}""")
        assertEquals("true", a.next("ack")["ok"]!!.jsonPrimitive.content)
        a.send("""{"t":"joy","seq":1,"x":0.5,"y":0}""")

        val b = Ws("""{"t":"hello","token":"$t2","role":"controller"}""")
        assertEquals("false", b.next("welcome")["isController"]!!.jsonPrimitive.content)
        b.send("""{"t":"cmd","id":2,"name":"record.stop","args":{}}""")
        assertEquals("not_controller", b.next("ack")["error"]!!.jsonPrimitive.content)
        b.send("""{"t":"joy","seq":5,"x":1,"y":0}""")

        // hand-over request is routed to the current controller, who accepts
        b.send("""{"t":"control.request"}""")
        val req = a.next("control.requested")
        a.send("""{"t":"control.respond","requestId":"${req["requestId"]!!.jsonPrimitive.content}","accept":true}""")
        var s: JsonObject
        do { s = b.next("session") } while (s["isController"]!!.jsonPrimitive.content != "true")

        Thread.sleep(200)
        assertEquals(listOf("record.start"), backend.commands.map { it.first })
        assertEquals(1, backend.joysticks.size)
        assertTrue("handover stops motion", backend.lost.contains("handover"))

        b.close()
        Thread.sleep(300)
        assertTrue("disconnect of controller stops motion", backend.lost.contains("disconnect"))
        a.close()
    }

    @Test fun pingPong() {
        val t = pair()
        val a = Ws("""{"t":"hello","token":"$t","role":"viewer"}""")
        a.next("welcome")
        a.send("""{"t":"ping","id":7,"ts":123}""")
        val p = a.next("pong")
        assertEquals("7", p["id"]!!.jsonPrimitive.content)
        a.close()
    }
}
