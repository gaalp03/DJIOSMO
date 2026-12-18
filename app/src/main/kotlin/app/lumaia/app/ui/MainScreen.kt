package app.lumaia.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import app.lumaia.app.R
import app.lumaia.app.system.LumaiaSystem
import app.lumaia.core.model.SystemState
import app.lumaia.uikit.Lumaia
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer

enum class PanelKind { PAIR, GIMBAL, SETTINGS }

@Composable
fun MainScreen(system: LumaiaSystem, onQuit: () -> Unit, onLanguage: (String?) -> Unit, onDim: (Boolean) -> Unit) {
    val st by system.state.collectAsState()
    val sessions by system.server.sessions.collectAsState()
    var panel by remember { mutableStateOf<PanelKind?>(null) }
    val dimmed = st.device.screenDimmed

    Box(Modifier.fillMaxSize().background(Lumaia.Bg)) {
        if (!dimmed) LocalPreview(system)
        if (!st.camera.active) {
            Text(st.camera.error?.let { stringResource(R.string.camera_error, it) } ?: stringResource(R.string.camera_starting),
                color = Lumaia.Muted, modifier = Modifier.align(Alignment.Center))
        }

        Box(Modifier.fillMaxSize().safeDrawingPadding().padding(10.dp)) {
            TopStatus(st, sessions.clients.size, sessions.controllerName, Modifier.align(Alignment.TopCenter))

            Column(Modifier.align(Alignment.CenterStart), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                RoundButton(stringResource(R.string.btn_pair), { panel = PanelKind.PAIR }, size = 64.dp, ring = Lumaia.Accent)
                RoundButton(stringResource(R.string.btn_gimbal), { panel = PanelKind.GIMBAL }, size = 64.dp,
                    ring = when (st.gimbal.link) { "connected" -> Lumaia.Ok; "fault" -> Lumaia.Bad; else -> Lumaia.Line2 })
                RoundButton(stringResource(R.string.btn_settings), { panel = PanelKind.SETTINGS }, size = 64.dp)
                RoundButton(stringResource(R.string.btn_dim), { system.setDimmed(true); onDim(true) }, size = 64.dp)
            }

            Column(Modifier.align(Alignment.CenterEnd), verticalArrangement = Arrangement.spacedBy(14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                val rec = st.recording.recording
                RoundButton("", { system.runLocal("record.toggle") }, size = 78.dp, color = Color(0x66000000), ring = Lumaia.Text) {
                    Box(Modifier.size(if (rec) 30.dp else 56.dp).background(Lumaia.Rec, if (rec) RoundedCornerShape(6.dp) else CircleShape))
                }
                RoundButton(stringResource(R.string.btn_photo), { system.runLocal("photo.capture") }, size = 58.dp)
                if (st.camera.lenses.size > 1) RoundButton(stringResource(R.string.btn_lens), {
                    val ls = st.camera.lenses; val i = ls.indexOfFirst { it.id == st.camera.lensId }
                    system.runLocal("camera.lens", kotlinx.serialization.json.buildJsonObject { put("id", kotlinx.serialization.json.JsonPrimitive(ls[(i + 1) % ls.size].id)) })
                }, size = 58.dp, enabled = !rec)
                if (st.gimbal.link == "connected") RoundButton(stringResource(R.string.gimbal_estop), { system.runLocal("gimbal.estop") }, size = 58.dp, color = Lumaia.Rec, ring = Lumaia.Rec)
            }

            Warnings(st, Modifier.align(Alignment.BottomCenter))
        }

        when (panel) {
            PanelKind.PAIR -> Sheet(stringResource(R.string.pair_title), { panel = null }, stringResource(R.string.btn_close)) { PairPanel(system, st, sessions) }
            PanelKind.GIMBAL -> Sheet(stringResource(R.string.gimbal_title), { panel = null }, stringResource(R.string.btn_close)) { GimbalPanel(system, st) }
            PanelKind.SETTINGS -> Sheet(stringResource(R.string.set_title), { panel = null }, stringResource(R.string.btn_close)) { SettingsPanel(system, st, onQuit, onLanguage) }
            null -> Unit
        }

        if (dimmed) {
            Box(Modifier.fillMaxSize().background(Color.Black).clickable { system.setDimmed(false); onDim(false) }) {
                Row(Modifier.align(Alignment.TopStart).padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (st.recording.recording) {
                        Box(Modifier.size(10.dp).background(Lumaia.Rec.copy(alpha = 0.6f), CircleShape))
                        Text("  " + formatDuration(st.recording.durationMs), color = Color(0x66FFFFFF), fontSize = 13.sp, fontFamily = Lumaia.Mono)
                    }
                }
                Text(stringResource(R.string.dim_hint), color = Color(0x33FFFFFF), fontSize = 12.sp, modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp))
            }
        }
    }
}

/** On-phone preview of exactly what viewers receive (including the digital crop). */
@Composable
private fun LocalPreview(system: LumaiaSystem) {
    val rtc = system.webrtc ?: return
    val renderer = remember { mutableStateOf<SurfaceViewRenderer?>(null) }
    AndroidView(factory = { ctx ->
        SurfaceViewRenderer(ctx).apply {
            init(rtc.eglBase.eglBaseContext, null)
            setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT)
            setEnableHardwareScaler(true)
            rtc.addLocalSink(this)
            renderer.value = this
        }
    }, modifier = Modifier.fillMaxSize())
    DisposableEffect(Unit) {
        onDispose { renderer.value?.let { rtc.removeLocalSink(it); it.release() } }
    }
}

@Composable
private fun TopStatus(st: SystemState, clients: Int, controller: String?, modifier: Modifier) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
        val ip = st.network.ip
        Pill(if (ip != null) "● http://$ip:${st.network.port}" else stringResource(R.string.status_no_network), color = if (ip != null) Lumaia.Ok else Lumaia.Warn)
        Pill(stringResource(R.string.status_clients, clients))
        Pill(controller?.let { stringResource(R.string.status_controller, it) } ?: stringResource(R.string.status_no_controller), color = if (controller != null) Lumaia.Accent else Lumaia.Muted)
        if (st.recording.recording) Pill(stringResource(R.string.status_rec, formatDuration(st.recording.durationMs)), color = Color.White, bg = Lumaia.Rec)
        st.device.batteryPct?.let { Pill("$it%" + (if (st.device.charging) "⚡" else ""), color = if (it < 15) Lumaia.Bad else Lumaia.Text) }
        st.device.batteryTempC?.let { Pill("%.0f°C".format(it), color = if (st.device.thermalStatus >= 3) Lumaia.Bad else if (st.device.thermalStatus >= 2) Lumaia.Warn else Lumaia.Text) }
        st.device.recordMinutesLeft?.let { Pill(stringResource(R.string.status_minutes_left, it)) }
    }
}

@Composable
private fun Warnings(st: SystemState, modifier: Modifier) {
    val msgs = st.network.warnings.mapNotNull { w ->
        when (w) {
            "band_24ghz" -> stringResource(R.string.warn_band_24ghz)
            "weak_signal" -> stringResource(R.string.warn_weak_signal)
            "no_network" -> stringResource(R.string.warn_no_network)
            "thermal" -> stringResource(R.string.warn_thermal)
            "thermal_critical" -> stringResource(R.string.warn_thermal_critical)
            "storage" -> stringResource(R.string.warn_storage, st.device.recordMinutesLeft ?: 0)
            "no_clients" -> stringResource(R.string.warn_no_clients)
            else -> null
        }
    } + listOfNotNull(st.gimbal.fault?.let { stringResource(R.string.gimbal_fault, it) }, st.stream.error?.let { stringResource(R.string.stream_unavailable, it) })
    if (msgs.isEmpty()) return
    Column(modifier.widthIn(max = 640.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        msgs.take(3).forEach { Text(it, color = Lumaia.Warn, fontSize = 12.5.sp, fontWeight = FontWeight.Medium,
            modifier = Modifier.background(Color(0xCC000000), RoundedCornerShape(8.dp)).padding(horizontal = 10.dp, vertical = 6.dp)) }
    }
}
