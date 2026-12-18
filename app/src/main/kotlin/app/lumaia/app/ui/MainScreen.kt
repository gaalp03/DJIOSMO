package app.lumaia.app.ui

import android.content.Context
import android.hardware.display.DisplayManager
import android.view.Surface
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import app.lumaia.app.R
import app.lumaia.app.system.LumaiaSystem
import app.lumaia.app.ui.hud.CameraHud
import app.lumaia.app.ui.hud.DisplaySection
import app.lumaia.app.ui.hud.ExposureContent
import app.lumaia.app.ui.hud.FocusContent
import app.lumaia.app.ui.hud.Fmt
import app.lumaia.app.ui.hud.HudActions
import app.lumaia.app.ui.hud.HudInsets
import app.lumaia.app.ui.hud.HudPanel
import app.lumaia.app.ui.hud.PairingContent
import app.lumaia.app.ui.hud.PairingInfo
import app.lumaia.app.ui.hud.cmd
import app.lumaia.app.ui.hud.parseAddresses
import app.lumaia.core.geometry.CameraRotation
import app.lumaia.core.geometry.PxRect
import app.lumaia.core.geometry.ScaleMode
import app.lumaia.streaming.PreviewSink
import app.lumaia.streaming.WebRtcEngine
import kotlinx.serialization.json.JsonObject
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer

/** The pairing sheet opens by itself once per app process (first launch, nobody paired yet). */
private object AutoPair { var shown = false }

@Composable
fun MainScreen(system: LumaiaSystem, onQuit: () -> Unit, onLanguage: (String?) -> Unit, onDim: (Boolean) -> Unit) {
    val st by system.state.collectAsState()
    val sessions by system.server.sessions.collectAsState()
    val levels by system.audio.levels.collectAsState()
    val serverReady by system.serverReady.collectAsState()
    var panel by rememberSaveable { mutableStateOf<HudPanel?>(null) }
    var grid by remember { mutableStateOf(system.prefs.getString("ui.grid") == "1") }
    var scale by remember { mutableStateOf(ScaleMode.fromWire(system.prefs.getString("ui.scale"))) }
    var pairRev by remember { mutableIntStateOf(0) }

    // ---- preview plumbing: display rotation → frame rotation for the screen, frame geometry → layout
    val displayDeg = rememberDisplayRotation()
    val rtc = system.webrtc
    val previewSink = remember { PreviewSink() }
    SideEffect { previewSink.rotation = { system.camera.previewRotation(displayDeg) } }
    if (rtc != null) DisposableEffect(rtc) { rtc.addLocalSink(previewSink); onDispose { rtc.removeLocalSink(previewSink) } }
    val frame by previewSink.info.collectAsState()
    val texture by (rtc?.texture ?: remember { kotlinx.coroutines.flow.MutableStateFlow(null) }).collectAsState()

    LaunchedEffect(serverReady, st.network.ip) {
        if (!AutoPair.shown && serverReady && st.network.ip != null && system.auth.list().isEmpty()) { AutoPair.shown = true; panel = HudPanel.PAIR }
    }

    val send: (String, JsonObject) -> Unit = { name, args -> system.runLocal(name, args) }
    val hud = Fmt.hudState(st, sessions.clients.size, sessions.controllerName, levels.peakDb, frame?.drawnWidth ?: 0, frame?.drawnHeight ?: 0, grid, scale, panel)
    val front = system.camera.activeLensIsFront()

    val actions = HudActions(
        record = { system.runLocal("record.toggle") },
        photo = { system.runLocal("photo.capture") },
        switchLens = {
            val ls = st.camera.lenses
            if (ls.size > 1) { val i = ls.indexOfFirst { it.id == st.camera.lensId }; send("camera.lens", cmd("id" to ls[(i + 1) % ls.size].id)) }
        },
        zoomIn = { send("camera.zoom", cmd("ratio" to Fmt.zoomStep(hud.zoom, hud.zoomMin, hud.zoomMax, +1))) },
        zoomOut = { send("camera.zoom", cmd("ratio" to Fmt.zoomStep(hud.zoom, hud.zoomMin, hud.zoomMax, -1))) },
        zoomReset = { send("camera.zoom", cmd("ratio" to 1f.coerceIn(hud.zoomMin, hud.zoomMax))) },
        estop = { system.runLocal("gimbal.estop") },
        panel = { panel = it },
        grid = { grid = !grid; system.prefs.putString("ui.grid", if (grid) "1" else "0") },
        tapImage = { u, v ->
            val (x, y) = CameraRotation.previewTapToStream(u, v, frame?.rotation ?: 0, system.camera.frameRotation(), front)
            send("camera.focus.tap", cmd("x" to x, "y" to y))
        },
        toggleScale = { scale = if (scale == ScaleMode.FIT) ScaleMode.FILL else ScaleMode.FIT; system.prefs.putString("ui.scale", scale.wire) },
    )

    if (st.device.screenDimmed) { DimOverlay(st.recording.recording, st.recording.durationMs) { system.setDimmed(false); onDim(false) }; return }

    CameraHud(
        s = hud, a = actions, insets = rememberSafeInsets(),
        preview = { rect -> if (rtc != null) LocalPreview(rtc, previewSink, rect, front) },
        panelContent = { p ->
            when (p) {
                HudPanel.PAIR -> {
                    @Suppress("UNUSED_EXPRESSION") pairRev  // re-read the codes after "New codes"
                    val info = PairingInfo(serverReady, st.network.ip, st.network.port, parseAddresses(st.network.interfaces), system.network.preferredIp,
                        system.auth.pin, system.auth.controlSecret, system.auth.viewSecret, st.network.hotspotHint)
                    PairingContent(info, onRegenerate = { system.auth.rotateAllCodes(); pairRev++ },
                        onAddress = { system.setPreferredAddress(it); pairRev++ }) { PairManagement(system, st, sessions, info.base) }
                }
                HudPanel.FOCUS -> FocusContent(st.camera, send)
                HudPanel.EXPOSURE -> ExposureContent(st.camera, send)
                HudPanel.GIMBAL -> GimbalPanel(system, st)
                HudPanel.SETTINGS -> SettingsPanel(system, st, onQuit, onLanguage) {
                    val f = frame
                    val info = if (f == null) stringResource(R.string.disp_frame_none)
                        else stringResource(R.string.disp_frame_info, f.drawnWidth, f.drawnHeight, f.rotation, system.camera.frameRotation(), displayDeg) +
                            (texture?.let { t -> "\nOS: " + (if (t.osRotated) "${t.sensor}°" else "0°") + (if (t.corrected) " → OK" else " (raw)") + (if (t.residualSwap) " !" else "") } ?: "")
                    DisplaySection(scale, { scale = it; system.prefs.putString("ui.scale", it.wire) }, grid,
                        { grid = it; system.prefs.putString("ui.grid", if (it) "1" else "0") }, { panel = null; system.setDimmed(true); onDim(true) }, info)
                }
            }
        },
    )
}

/**
 * The on-phone preview. The view is laid out at exactly the frame's aspect ratio ([rect] comes from
 * PreviewFit), so neither the renderer nor the surface ever has to adapt the image to a different box:
 * no stretching, no hidden crop. The hardware scaler stays off so the surface always matches the view.
 */
@Composable
private fun LocalPreview(rtc: WebRtcEngine, sink: PreviewSink, rect: PxRect, mirror: Boolean) {
    val holder = remember { mutableStateOf<SurfaceViewRenderer?>(null) }
    AndroidView(
        factory = { ctx ->
            SurfaceViewRenderer(ctx).apply {
                init(rtc.eglBase.eglBaseContext, null)
                setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT)
                setEnableHardwareScaler(false)
                sink.target = this
                holder.value = this
            }
        },
        update = { it.setMirror(mirror) },
        modifier = Modifier.layout { m, c ->
            val p = m.measure(Constraints.fixed(rect.width.coerceAtLeast(1), rect.height.coerceAtLeast(1)))
            layout(c.maxWidth, c.maxHeight) { p.place(rect.left, rect.top) }
        },
    )
    DisposableEffect(Unit) { onDispose { sink.target = null; holder.value?.release() } }
}

private fun rotationDeg(r: Int): Int = when (r) { Surface.ROTATION_90 -> 90; Surface.ROTATION_180 -> 180; Surface.ROTATION_270 -> 270; else -> 0 }

/** Display rotation in degrees (Surface.ROTATION_*), including 180° turns that cause no configuration change. */
@Composable
private fun rememberDisplayRotation(): Int {
    val ctx = LocalContext.current
    val config = LocalConfiguration.current
    val dm = remember { ctx.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager }
    fun read(): Int {
        val d = if (android.os.Build.VERSION.SDK_INT >= 30) ctx.display else dm.getDisplay(android.view.Display.DEFAULT_DISPLAY)
        return rotationDeg(d?.rotation ?: Surface.ROTATION_0)
    }
    var deg by remember { mutableIntStateOf(read()) }
    LaunchedEffect(config.orientation, config.screenWidthDp) { deg = read() }
    DisposableEffect(dm) {
        val l = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) {}
            override fun onDisplayRemoved(displayId: Int) {}
            override fun onDisplayChanged(displayId: Int) { deg = read() }
        }
        dm.registerDisplayListener(l, null)
        onDispose { dm.unregisterDisplayListener(l) }
    }
    return deg
}

@Composable
private fun rememberSafeInsets(): HudInsets {
    val d = LocalDensity.current
    val dir = LocalLayoutDirection.current
    val i = WindowInsets.safeDrawing
    return with(d) {
        val l = if (dir == LayoutDirection.Ltr) i.getLeft(this, dir) else i.getRight(this, dir)
        val r = if (dir == LayoutDirection.Ltr) i.getRight(this, dir) else i.getLeft(this, dir)
        HudInsets(l.toDp(), i.getTop(this).toDp(), r.toDp(), i.getBottom(this).toDp())
    }
}

@Composable
private fun DimOverlay(recording: Boolean, durationMs: Long, onWake: () -> Unit) {
    Box(Modifier.fillMaxSize().background(Color.Black).clickable(onClick = onWake)) {
        Row(Modifier.align(Alignment.TopStart).padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
            if (recording) {
                Box(Modifier.size(10.dp).background(Color(0x99FF2D20), CircleShape))
                Text("  " + Fmt.timecode(durationMs), color = Color(0x66FFFFFF), fontSize = 13.sp)
            }
        }
        Text(stringResource(R.string.dim_hint), color = Color(0x33FFFFFF), fontSize = 12.sp, modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp))
    }
}
