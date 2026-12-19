package app.lumaia.server

import app.lumaia.core.api.InMemoryKeyValueStore
import app.lumaia.core.api.KeyValueStore
import app.lumaia.core.model.CameraScanDto
import app.lumaia.core.model.CameraState
import app.lumaia.core.model.SizeDto
import app.lumaia.core.model.DeviceState
import app.lumaia.core.model.GimbalCalibrationDto
import app.lumaia.core.model.GimbalState
import app.lumaia.core.model.LensCapabilities
import app.lumaia.core.model.LensInfo
import app.lumaia.core.model.SystemState
import app.lumaia.core.model.TrackingState
import java.io.File
import java.net.URL
import java.net.URLClassLoader
import java.security.SecureRandom
import kotlin.concurrent.thread

/**
 * UI development server: real web server + pairing, with a recording stand-in backend
 * (no camera, no video). The gimbal is a stand-in that starts disconnected; `gimbal.connect` shows a
 * short search that finds nothing. Used for browser tests of the web UI only.
 *
 * The optional OBS module is loaded by reflection when it is on the classpath, the same way the
 * Android app can leave it out without touching this module.
 */
fun main(args: Array<String>) {
    val port = args.firstOrNull()?.toIntOrNull() ?: 8099
    val store = InMemoryKeyValueStore()
    val modules = listOfNotNull(loadOptionalModule("app.lumaia.obs.ObsModule", store))
    val backend = TestBackend()
    val idle = GimbalState(driverId = "osmo_ble_experimental", driverName = "DJI Osmo Mobile – BLE (experimental)",
        experimental = true, link = "disconnected")
    backend.state.value = SystemState(gimbal = idle)
    if ("--demo" in args) {
        // UI screenshots only: plausible values so every element has something to show (stand-in, no hardware)
        backend.state.value = SystemState(
            camera = if ("--demo-noback" in args) CameraState(  // the S21 FE report: Android listed only the two front cameras
                lenses = listOf(LensInfo("1", "front", "front", 3.8f, 72f), LensInfo("3", "front", "front", 3.8f, 72f)), lensId = "1",
                caps = LensCapabilities("1", recordSizes = listOf(SizeDto(1920, 1080), SizeDto(1280, 720)), fpsOptions = listOf(24, 30)),
                scan = CameraScanDto(listedIds = listOf("1", "3"), backAvailable = false, scans = 3, fallback = true))
            else CameraState(lenses = listOf(LensInfo("0", "back", "multi", 5.4f, 66f, true), LensInfo("1", "front", "front", 2.7f, 80f)),
                lensId = "0", zoom = 1.4f, caps = LensCapabilities("0", zoomMin = 0.5f, zoomMax = 10f, lensStops = listOf(0.5f, 1f, 3f),
                    recordSizes = listOf(SizeDto(3840, 2160), SizeDto(1920, 1080), SizeDto(1280, 720)))),
            device = DeviceState(batteryPct = 78, batteryMinutesLeft = 192, batteryEstimate = "level", batteryTempC = 36f),
            gimbal = idle.copy(link = "connected", deviceName = "OM SE", battery = 64, charging = false, batteryMinutesLeft = 285,
                armed = true, yaw = 12.4f, pitch = -3.1f, roll = 0.2f, positionSource = "phone_imu", imuAvailable = true, homeSet = true,
                calibration = if ("--demo-calibrating" in args) GimbalCalibrationDto(state = "running", stage = "pitch", progress = 0.42f)
                else GimbalCalibrationDto(state = "done", calibrated = true, atEpochMs = 1_797_600_000_000, yawScale = 0.96f, yawDir = 1,
                    pitchScale = 1.08f, pitchDir = -1, rollScale = null, rollDir = null, latencyMs = 140, verifyErrorDeg = 0.3f),
                lastMove = "reached", lastMoveErrorDeg = 0.3f),
            tracking = TrackingState(available = true, enabled = true, status = "locked", detectorFps = 14.6f, detectMs = 23f),
        )
    }
    thread(isDaemon = true, name = "dev-gimbal") {
        var seen = 0
        while (true) {
            Thread.sleep(200)
            val n = backend.commands.count { it.first == "gimbal.connect" }
            if (n == seen) continue
            seen = n
            backend.state.value = backend.state.value.copy(gimbal = idle.copy(link = "scanning"))
            Thread.sleep(1500)
            backend.state.value = backend.state.value.copy(gimbal = idle.copy(message = "not_found"))
        }
    }
    val server = LumaiaServer(ServerConfig(port = port, portFallbacks = 0), backend, AuthManager(store),
        modules = modules, assets = StaticAssets(loader = sourceFirstLoader(), cache = false))
    server.start()
    val base = "http://127.0.0.1:$port"
    println("DEV SERVER $base  PIN=${server.auth.pin}  QR-secret=${server.auth.controlSecret}")
    server.moduleInfo(base).forEach { (id, info) -> println("MODULE $id ${info["url"] ?: ""}") }
    Thread.currentThread().join()
}

private fun loadOptionalModule(className: String, store: KeyValueStore): RemoteModule? = runCatching {
    Class.forName(className).getConstructor(KeyValueStore::class.java, SecureRandom::class.java)
        .newInstance(store, SecureRandom()) as RemoteModule
}.getOrNull()

/** Serves web files straight from the source folders (edit → reload), falling back to the classpath. */
private fun sourceFirstLoader(): ClassLoader {
    val dirs = listOf("src/main/resources", "../obs/src/main/resources").map(::File).filter { it.isDirectory }
    val fallback = StaticAssets::class.java.classLoader
    val src = URLClassLoader(dirs.map { it.toURI().toURL() }.toTypedArray(), null)
    return object : ClassLoader(fallback) {
        override fun getResource(name: String): URL? = src.findResource(name) ?: fallback.getResource(name)
        override fun getResourceAsStream(name: String) = getResource(name)?.openStream()
    }
}
