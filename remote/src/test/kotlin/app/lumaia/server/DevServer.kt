package app.lumaia.server

import app.lumaia.core.api.InMemoryKeyValueStore

/**
 * UI development server: real web server + pairing, with a recording stand-in backend
 * (no camera, no video). Used for browser tests of the web UI only.
 */
fun main(args: Array<String>) {
    val port = args.firstOrNull()?.toIntOrNull() ?: 8099
    val backend = TestBackend()
    val server = LumaiaServer(ServerConfig(port = port, portFallbacks = 0), backend, AuthManager(InMemoryKeyValueStore()),
        assets = StaticAssets(cache = false))
    server.start()
    println("DEV SERVER http://127.0.0.1:$port  PIN=${server.auth.pin}  QR-secret=${server.auth.controlSecret}")
    Thread.currentThread().join()
}
