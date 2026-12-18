package app.lumaia.app.ui.hud

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import app.lumaia.core.geometry.PxRect
import app.lumaia.core.geometry.ScaleMode
import app.lumaia.core.model.CameraState
import app.lumaia.core.model.LensCapabilities
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.io.File
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

/**
 * Renders the camera HUD on the JVM (Robolectric native graphics) for the Galaxy S21 FE (2400×1080) at
 * different display-size settings, both orientations and a larger font, then checks every control:
 * inside the screen, no overlapping touch targets, no cut-off text, preview aspect kept, buttons
 * reachable by touch, and the pairing QR decodable from the rendered pixels. PNGs go to build/ui-shots.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class HudLayoutTest {

    data class Screen(val name: String, val qualifiers: String, val font: Float = 1f) {
        val landscape get() = "-land" in qualifiers
    }

    private val screens = listOf(
        Screen("s21fe-land-default", "w914dp-h411dp-land-420dpi"),
        Screen("s21fe-port-default", "w411dp-h914dp-port-420dpi"),
        Screen("s21fe-land-zoom450", "w853dp-h384dp-land-450dpi"),
        Screen("s21fe-port-zoom450", "w384dp-h853dp-port-450dpi"),
        Screen("s21fe-land-zoom480", "w800dp-h360dp-land-480dpi"),
        Screen("s21fe-port-zoom480", "w360dp-h800dp-port-480dpi"),
        Screen("s21fe-land-small360", "w1067dp-h480dp-land-360dpi"),
        Screen("s21fe-land-font130", "w914dp-h411dp-land-420dpi", 1.3f),
        Screen("s21fe-port-font130", "w411dp-h914dp-port-420dpi", 1.3f),
        Screen("fhd2340-land", "w891dp-h411dp-land-420dpi"),
        Screen("s21fe-land-english", "en-w914dp-h411dp-land-420dpi"),
        Screen("s21fe-port-english", "en-w411dp-h914dp-port-420dpi"),
    ).map { if (it.qualifiers.startsWith("en-")) it else it.copy(qualifiers = "hu-" + it.qualifiers) }

    private fun busy(land: Boolean) = HudState(
        cameraActive = true, resolution = "4K", fps = 30, iso = 3200, isoManual = true, shutter = "1/8000", shutterManual = true,
        wb = "5600K", focus = "AF-L", batteryPct = 78, charging = false, tempC = 41.5f, thermal = 2,
        ip = "172.20.10.10", port = 8080, netWeak = false, recording = true, recordMs = 4_754_000, minutesLeft = 579,
        audioPeaksDb = listOf(-9f, -21f), audioRunning = true, clients = 12, controller = "Gábor iPad Pro (Safari)",
        codec = "H.265", bitrateMbps = 100, zoom = 2.5f, zoomMin = 1f, zoomMax = 8f, lensCount = 3,
        gimbalLink = "connected", gimbalArmed = true, grid = true, scaleMode = ScaleMode.FIT,
        frameW = if (land) 1920 else 1080, frameH = if (land) 1080 else 1920, warnings = listOf("band_24ghz"),
    )

    private fun idle(land: Boolean) = HudState(
        cameraActive = true, ip = null, batteryPct = 9, charging = false, tempC = 30f, recording = false, minutesLeft = 8,
        audioRunning = false, clients = 0, controller = null, gimbalLink = "unavailable", lensCount = 1, zoomMax = 1f,
        frameW = if (land) 1920 else 1080, frameH = if (land) 1080 else 1920, warnings = listOf("no_network"),
    )

    private val caps = LensCapabilities(lensId = "0", zoomMin = 1f, zoomMax = 8f, isoMin = 50, isoMax = 3200, exposureMinNs = 100_000, exposureMaxNs = 500_000_000,
        evMin = -8, evMax = 8, evStep = 0.25f, manualSensor = true, manualFocus = true, minFocusDistance = 10f, tapToFocus = true,
        awbModes = listOf("auto", "daylight", "cloudy-daylight", "incandescent", "fluorescent"), manualWhiteBalance = true, aeLock = true, awbLock = true)
    private var cam = CameraState(active = true, lensId = "0", caps = caps, iso = 200, exposureNs = 16_666_666, focusMode = "auto", focusDistance = 0.5f, afState = "focused")

    private val pairing = PairingInfo(true, "172.20.10.10", 8080,
        listOf(PairAddress("wlan0", "172.20.10.10"), PairAddress("swlan0", "192.168.43.1")), null,
        "482913", "Zq3v9xY2b8Lr0mN5tW7cK1pD4sF6hJ0a", "AbCdEfGhIjKlMnOpQrStUvWxYz012345", null)

    class Rendered(val bmp: Bitmap, val probe: HudProbe, val preview: PxRect?, val calls: MutableList<String>, val act: ComponentActivity)

    private fun render(screen: Screen, s: HudState, shot: String?): Rendered {
        RuntimeEnvironment.setQualifiers(screen.qualifiers)
        RuntimeEnvironment.setFontScale(screen.font)
        val probe = HudProbe()
        val calls = mutableListOf<String>()
        var preview: PxRect? = null
        val act = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val a = HudActions(
            record = { calls += "record" }, photo = { calls += "photo" }, switchLens = { calls += "lens" },
            zoomIn = { calls += "zoomIn" }, zoomOut = { calls += "zoomOut" }, zoomReset = { calls += "zoomReset" },
            estop = { calls += "estop" }, panel = { calls += "panel:$it" }, grid = { calls += "grid" },
            tapImage = { u, v -> calls += "tap:%.2f,%.2f".format(java.util.Locale.ROOT, u, v) }, toggleScale = { calls += "scale" },
        )
        act.setContent {
            CompositionLocalProvider(LocalHudProbe provides probe) {
                CameraHud(s, a, HudInsets(), preview = { r -> preview = r; TestPattern() }, panelContent = { p ->
                    when (p) {
                        HudPanel.PAIR -> PairingContent(pairing, {}, {}) { Text("…", color = HudColors.Label) }
                        HudPanel.FOCUS -> FocusContent(cam, { _, _ -> })
                        HudPanel.EXPOSURE -> ExposureContent(cam, { _, _ -> })
                        HudPanel.SETTINGS -> DisplaySection(ScaleMode.FIT, {}, true, {}, {}, "Frame 1920×1080 · preview 0° · stream 0° · display 90°")
                        HudPanel.GIMBAL -> Text("gimbal", color = HudColors.Text)
                    }
                })
            }
        }
        idle()
        val v = act.window.decorView
        val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        if (shot != null) {
            val out = File(System.getProperty("lumaia.shots") ?: "build/ui-shots", "$shot.png").apply { parentFile?.mkdirs() }
            out.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        return Rendered(bmp, probe, preview, calls, act)
    }

    private fun idle(ms: Long = 0) {
        val l = shadowOf(Looper.getMainLooper())
        if (ms > 0) l.idleFor(Duration.ofMillis(ms)) else l.idle()
    }

    /** Fake camera frame: a circle must stay a circle on screen (aspect kept). */
    @androidx.compose.runtime.Composable
    private fun TestPattern() {
        Canvas(Modifier.fillMaxSize()) {
            drawRect(Color(0xFF1E2A33))
            val r = minOf(size.width, size.height) * 0.42f
            drawCircle(Color(0xFF6FA8C8), r, center, style = Stroke(6f))
            for (i in 1..15) drawLine(Color(0x22FFFFFF), Offset(size.width * i / 16, 0f), Offset(size.width * i / 16, size.height), 1f)
            for (i in 1..8) drawLine(Color(0x22FFFFFF), Offset(0f, size.height * i / 9), Offset(size.width, size.height * i / 9), 1f)
        }
    }

    private fun Rect.inside(o: Rect, tol: Float = 0.5f) = left >= o.left - tol && top >= o.top - tol && right <= o.right + tol && bottom <= o.bottom + tol
    private fun Rect.overlapsStrictly(o: Rect) = left < o.right - 0.5f && o.left < right - 0.5f && top < o.bottom - 0.5f && o.top < bottom - 0.5f

    private fun checkBase(r: Rendered, label: String) {
        val screen = Rect(0f, 0f, r.bmp.width.toFloat(), r.bmp.height.toFloat())
        assertTrue("$label: text cut off: ${r.probe.overflow}", r.probe.overflow.isEmpty())
        r.probe.items.values.forEach { assertTrue("$label: ${it.id} outside the screen ${it.bounds}", it.bounds.inside(screen)) }
        val clickables = r.probe.items.values.filter { it.clickable && !it.id.startsWith("panel") }
        for (i in clickables.indices) for (j in i + 1 until clickables.size) {
            val a = clickables[i]; val b = clickables[j]
            if (a.bounds.inside(b.bounds) || b.bounds.inside(a.bounds)) continue   // nested (e.g. a label inside its button)
            assertTrue("$label: ${a.id} ${a.bounds} overlaps ${b.id} ${b.bounds}", !a.bounds.overlapsStrictly(b.bounds))
        }
        clickables.forEach { assertTrue("$label: ${it.id} too small to tap (${it.bounds.size})", minOf(it.bounds.width, it.bounds.height) >= 24f * r.act.resources.displayMetrics.density - 1) }
    }

    private fun checkPreview(r: Rendered, s: HudState, label: String) {
        val p = r.preview ?: error("$label: preview slot not called")
        val want = s.frameW.toFloat() / s.frameH
        assertEquals("$label: preview aspect", want, p.width.toFloat() / p.height, 0.01f)
        if (s.scaleMode == ScaleMode.FIT) assertTrue("$label: FIT preview outside screen $p", p.left >= 0 && p.top >= 0 && p.right <= r.bmp.width && p.bottom <= r.bmp.height)
    }

    @Test
    fun everyScreenLaysOutCleanly() {
        val report = StringBuilder()
        for (sc in screens) for ((stateName, s) in listOf("busy" to busy(sc.landscape), "idle" to idle(sc.landscape))) {
            val label = "${sc.name}/$stateName"
            val r = render(sc, s, "hud-${sc.name}-$stateName")
            checkBase(r, label)
            checkPreview(r, s, label)
            val ids = r.probe.items.keys
            // always visible, whatever the size: recording state, record button, battery, network, QR, tools
            for (id in listOf("bottom.tc", "rec", "photo", "top.battery", "top.net", "qr", "tool.gimbal", "tool.focus", "tool.exposure", "tool.grid", "tool.settings"))
                assertTrue("$label: $id missing (have $ids)", id in ids)
            if (s.gimbalConnected) assertTrue("$label: STOP missing", "estop" in ids)
            report.append("$label: ${r.bmp.width}x${r.bmp.height} preview=${r.preview} items=${ids.size}\n")
        }
        // the phone as shipped (S21 FE, default display size and font): the complete status bar
        for (land in listOf(true, false)) {
            val sc = screens.first { it.landscape == land }
            val r = render(sc, busy(land), null)
            for (id in listOf("top.res", "top.iso", "top.shutter", "top.wb", "top.focus", "top.battery", "top.temp", "top.net", "qr",
                    "bottom.tc", "bottom.storage", "audio", "bottom.clients", "bottom.format", "zoom.in", "zoom.out", "lens"))
                assertTrue("${sc.name}: $id missing", id in r.probe.items)
        }
        File(System.getProperty("lumaia.shots") ?: "build/ui-shots", "hud-report.txt").writeText(report.toString())
    }

    @Test
    fun fillModeCoversTheRegionWithoutDistortion() {
        val sc = screens[0]
        val s = busy(true).copy(scaleMode = ScaleMode.FILL, frameW = 1440, frameH = 1080)   // 4:3 frame
        val r = render(sc, s, "hud-${sc.name}-fill-4x3")
        checkPreview(r, s, "fill")
        val p = r.preview!!
        assertTrue("FILL should be at least as tall as the screen: $p", p.height >= r.bmp.height - 1)
    }

    @Test
    fun panelsFitAndStayClearOfTheToolbars() {
        for (sc in listOf(screens[0], screens[1], screens[4], screens[5], screens[7], screens[10], screens[11])) for (panel in HudPanel.entries) {
            val s = busy(sc.landscape).copy(panel = panel)
            val r = render(sc, s, "panel-${sc.name}-${panel.name.lowercase()}")
            val label = "${sc.name}/$panel"
            val screen = Rect(0f, 0f, r.bmp.width.toFloat(), r.bmp.height.toFloat())
            val frame = r.probe.items["panel"]?.bounds ?: error("$label: no panel")
            assertTrue("$label: panel outside screen", frame.inside(screen))
            assertTrue("$label: text cut off: ${r.probe.overflow}", r.probe.overflow.isEmpty())
            if (panel != HudPanel.PAIR && sc.landscape) {
                for (id in listOf("tool.settings", "rec", "photo", "zoom.in"))
                    r.probe.items[id]?.let { assertTrue("$label: panel covers $id", !it.bounds.overlapsStrictly(frame)) }
            }
            // controls laid out inside the panel must not stick out sideways
            r.probe.items.values.filter { it.id.startsWith("pair.") || it.id.startsWith("focus.") || it.id.startsWith("exp.") || it.id.startsWith("wb.") || it.id.startsWith("disp.") }
                .forEach { assertTrue("$label: ${it.id} sticks out of the panel ${it.bounds} vs $frame", it.bounds.left >= frame.left - 0.5f && it.bounds.right <= frame.right + 0.5f) }
        }
    }

    @Test
    fun manualCameraPanelsFit() {
        cam = cam.copy(exposureMode = "manual", manualIso = 800, manualExposureNs = 10_000_000, focusMode = "manual", manualFocus = 0.3f, wbMode = "manual", wbKelvin = 4300)
        for (sc in listOf(screens[0], screens[1], screens[4], screens[7], screens[10])) for (panel in listOf(HudPanel.FOCUS, HudPanel.EXPOSURE)) {
            val r = render(sc, busy(sc.landscape).copy(panel = panel), "panel-${sc.name}-${panel.name.lowercase()}-manual")
            assertTrue("${sc.name}/$panel manual: text cut off: ${r.probe.overflow}", r.probe.overflow.isEmpty())
            val ids = r.probe.items.keys
            if (panel == HudPanel.EXPOSURE) for (id in listOf("exp.iso", "exp.shutter")) assertTrue("${sc.name}: $id missing", id in ids)
            if (panel == HudPanel.FOCUS) assertTrue("${sc.name}: focus slider missing", "focus.slider" in ids)
        }
    }

    @Test
    fun pairingQrDecodesFromTheRenderedScreen() {
        for (sc in listOf(screens[0], screens[1], screens[4], screens[5])) {
            val r = render(sc, busy(sc.landscape).copy(panel = HudPanel.PAIR), "pair-${sc.name}")
            val q = r.probe.items["pair.qr"]?.bounds ?: error("${sc.name}: no QR")
            val x = q.left.toInt().coerceAtLeast(0); val y = q.top.toInt().coerceAtLeast(0)
            val w = minOf(q.width.toInt(), r.bmp.width - x); val h = minOf(q.height.toInt(), r.bmp.height - y)
            val px = IntArray(w * h); r.bmp.getPixels(px, 0, w, x, y, w, h)
            val text = QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(w, h, px))), mapOf(DecodeHintType.TRY_HARDER to true)).text
            assertEquals(sc.name, pairing.url(false), text)
            val side = minOf(q.width, q.height) / r.act.resources.displayMetrics.density
            assertTrue("${sc.name}: QR only ${side}dp", side >= 180f)
        }
    }

    private fun tap(r: Rendered, id: String) {
        val b = r.probe.items[id]?.bounds ?: error("no $id")
        val t = SystemClock.uptimeMillis()
        val v = r.act.window.decorView
        v.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, b.center.x, b.center.y, 0))
        idle(20)
        v.dispatchTouchEvent(MotionEvent.obtain(t, t + 40, MotionEvent.ACTION_UP, b.center.x, b.center.y, 0))
        idle(400)
    }

    @Test
    fun everyButtonReactsToATap() {
        for (sc in listOf(screens[0], screens[1])) {
            val r = render(sc, busy(sc.landscape).copy(grid = false, recording = false), null)
            val expect = linkedMapOf(
                "rec" to "record", "photo" to "photo", "lens" to "lens", "zoom.in" to "zoomIn", "zoom.out" to "zoomOut", "zoom.value" to "zoomReset",
                "estop" to "estop", "tool.grid" to "grid", "tool.gimbal" to "panel:GIMBAL", "tool.focus" to "panel:FOCUS",
                "tool.exposure" to "panel:EXPOSURE", "tool.settings" to "panel:SETTINGS", "qr" to "panel:PAIR",
            )
            for ((id, call) in expect) {
                r.calls.clear(); tap(r, id)
                assertEquals("${sc.name}: tap on $id", listOf(call), r.calls)
            }
            // tapping the middle of the image focuses there (after the double-tap window)
            val p = r.preview!!
            r.calls.clear()
            val t = SystemClock.uptimeMillis(); val v = r.act.window.decorView
            val cx = p.left + p.width / 2f; val cy = p.top + p.height / 2f
            v.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, cx, cy, 0)); idle(20)
            v.dispatchTouchEvent(MotionEvent.obtain(t, t + 40, MotionEvent.ACTION_UP, cx, cy, 0)); idle(20)
            // the double-tap window runs on the coroutine default delay (wall clock), not the looper clock
            repeat(10) { if (r.calls.isEmpty()) { Thread.sleep(100); idle(100) } }
            assertEquals("${sc.name}: tap on image", listOf("tap:0.50,0.50"), r.calls)
            // switching cameras is blocked while recording
            val rec = render(sc, busy(sc.landscape), null)
            rec.calls.clear(); tap(rec, "lens")
            assertEquals("${sc.name}: lens switch must be disabled while recording", emptyList<String>(), rec.calls)
        }
    }

    @Test
    fun displayMathIsCorrectForTheS21Fe() {
        // sanity check of the device model used above: 2400×1080 px at 420 dpi = 914×411 dp
        val r = render(screens[0], idle(true), null)
        assertTrue(abs(2400 - maxOf(r.bmp.width, r.bmp.height)) <= 2)
        assertTrue(abs(1080 - minOf(r.bmp.width, r.bmp.height)) <= 2)
        assertTrue(abs(r.act.resources.displayMetrics.density - 2.625f) < 0.01f)
    }
}
