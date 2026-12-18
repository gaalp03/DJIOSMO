package app.lumaia.app.ui.hud

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.lumaia.app.R
import app.lumaia.core.geometry.ScaleMode
import app.lumaia.core.model.CameraState
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.roundToLong

typealias Send = (String, JsonObject) -> Unit

fun cmd(vararg kv: Pair<String, Any>): JsonObject = buildJsonObject {
    kv.forEach { (k, v) -> put(k, when (v) { is Number -> JsonPrimitive(v); is Boolean -> JsonPrimitive(v); else -> JsonPrimitive(v.toString()) }) }
}

// ------------------------------------------------------------------ small building blocks

@Composable
fun HudToggle(label: String, on: Boolean, onChange: (Boolean) -> Unit, id: String, enabled: Boolean = true) {
    Row(Modifier.fillMaxWidth().probe(id, clickable = true).clip(RoundedCornerShape(8.dp))
        .clickable(enabled = enabled, role = Role.Switch) { onChange(!on) }.padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = if (enabled) HudColors.Text else HudColors.Dim, style = HudType.body, modifier = Modifier.weight(1f), maxLines = 2)
        Switch(on, null, enabled = enabled, colors = SwitchDefaults.colors(checkedTrackColor = HudColors.Accent, checkedThumbColor = HudColors.Text,
            uncheckedTrackColor = HudColors.Button, uncheckedThumbColor = HudColors.Label, uncheckedBorderColor = HudColors.LineStrong))
    }
}

@Composable
fun HudAction(icon: ImageVector, label: String, onClick: () -> Unit, id: String, modifier: Modifier = Modifier, enabled: Boolean = true, accent: Boolean = false) {
    val shape = RoundedCornerShape(9.dp)
    Row(modifier.probe(id, clickable = true).height(40.dp).clip(shape).background(if (accent) HudColors.ButtonActive else HudColors.Button)
        .border(1.dp, if (accent) HudColors.Accent else HudColors.Line, shape)
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        Icon(icon, null, tint = if (!enabled) HudColors.Dim else if (accent) HudColors.Accent else HudColors.Text, modifier = Modifier.size(17.dp))
        Spacer(Modifier.width(7.dp))
        Text(label, color = if (enabled) HudColors.Text else HudColors.Dim, style = HudType.body.copy(fontSize = 13.sp, fontWeight = FontWeight.Medium),
            maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun ValueRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        PanelLabel(label, Modifier.weight(1f))
        Text(value, color = HudColors.Text, style = HudType.mono)
    }
}

// ------------------------------------------------------------------ focus

@Composable
fun FocusContent(c: CameraState, send: Send) {
    val caps = c.caps
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        PanelLabel(stringResource(R.string.focus_mode))
        Seg(listOf("auto" to stringResource(R.string.focus_auto), "locked" to stringResource(R.string.focus_locked), "manual" to stringResource(R.string.focus_manual)),
            c.focusMode, { send("camera.focus.mode", cmd("mode" to it)) }, "focus.mode", enabled = { it != "manual" || caps?.manualFocus == true })
        if (c.focusMode == "manual" && caps?.manualFocus == true) {
            var v by remember(c.lensId) { mutableFloatStateOf(c.manualFocus) }
            ValueRow(stringResource(R.string.focus_distance), if (v <= 0.001f) "∞" else "%.2f m".format(1f / (v * caps.minFocusDistance).coerceAtLeast(0.01f)))
            HudSlider(v, { v = it; send("camera.focus.manual", cmd("value" to it)) }, 0f..1f, id = "focus.slider")
            Row { Text("∞", color = HudColors.Label, style = HudType.label, modifier = Modifier.weight(1f)); Text(stringResource(R.string.focus_near), color = HudColors.Label, style = HudType.label) }
        } else {
            c.focusDistance?.let { d -> ValueRow(stringResource(R.string.focus_distance), if (d <= 0.001f) "∞" else "%.2f m".format(1f / d)) }
            c.afState?.let { ValueRow("AF", it) }
        }
        PanelNote(stringResource(if (caps?.tapToFocus == true) R.string.focus_tap_hint else R.string.focus_tap_unsupported))
        if (caps?.manualFocus != true) PanelNote(stringResource(R.string.focus_manual_unsupported))
    }
}

// ------------------------------------------------------------------ exposure + white balance

private fun logPos(v: Double, min: Double, max: Double) = ((ln(v) - ln(min)) / (ln(max) - ln(min))).toFloat().coerceIn(0f, 1f)
private fun logVal(p: Float, min: Double, max: Double) = exp(ln(min) + p * (ln(max) - ln(min)))

@Composable
fun ExposureContent(c: CameraState, send: Send) {
    val caps = c.caps
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        PanelLabel(stringResource(R.string.exp_mode))
        Seg(listOf("auto" to stringResource(R.string.exp_auto), "manual" to stringResource(R.string.exp_manual)), c.exposureMode,
            { send("camera.exposure.mode", cmd("mode" to it)) }, "exp.mode", enabled = { it != "manual" || caps?.manualSensor == true })

        if (c.exposureMode == "manual" && caps?.manualSensor == true && caps.isoMin != null && caps.isoMax != null && caps.exposureMinNs != null && caps.exposureMaxNs != null) {
            val isoMin = caps.isoMin!!.toDouble(); val isoMax = caps.isoMax!!.toDouble()
            // keep shutter usable for video: at most 1/fps
            val eMin = caps.exposureMinNs!!.toDouble(); val eMax = minOf(caps.exposureMaxNs!!.toDouble(), 1e9 / c.fps.coerceAtLeast(1))
            var iso by remember(c.lensId) { mutableFloatStateOf(logPos((c.manualIso ?: c.iso ?: 100).toDouble(), isoMin, isoMax)) }
            var sh by remember(c.lensId) { mutableFloatStateOf(logPos((c.manualExposureNs ?: c.exposureNs ?: 10_000_000L).toDouble().coerceIn(eMin, eMax), eMin, eMax)) }
            val isoV = logVal(iso, isoMin, isoMax).roundToInt(); val shV = logVal(sh, eMin, eMax).roundToLong()
            fun apply() = send("camera.exposure.manual", cmd("iso" to logVal(iso, isoMin, isoMax).roundToInt(), "exposureNs" to logVal(sh, eMin, eMax).roundToLong()))
            ValueRow("ISO", isoV.toString())
            HudSlider(iso, { iso = it }, 0f..1f, onDone = { apply() }, id = "exp.iso")
            ValueRow(stringResource(R.string.exp_shutter), Fmt.shutter(shV) ?: "–")
            HudSlider(sh, { sh = it }, 0f..1f, onDone = { apply() }, id = "exp.shutter")
        } else {
            if (caps != null && caps.evMax > caps.evMin) {
                var ev by remember(c.lensId) { mutableIntStateOf(c.evIndex) }
                LaunchedEffect(c.evIndex) { ev = c.evIndex }
                ValueRow("EV", "%+.1f".format(ev * caps.evStep))
                HudSlider(ev.toFloat(), { val i = it.roundToInt(); if (i != ev) { ev = i; send("camera.ev", cmd("index" to i)) } },
                    caps.evMin.toFloat()..caps.evMax.toFloat(), id = "exp.ev")
            }
            HudToggle(stringResource(R.string.exp_ae_lock), c.aeLocked, { send("camera.ae.lock", cmd("locked" to it)) }, "exp.aelock", enabled = caps?.aeLock == true)
            ValueRow("ISO · " + stringResource(R.string.exp_shutter), "${c.iso ?: "–"} · ${Fmt.shutter(c.exposureNs) ?: "–"}")
        }
        if (caps?.manualSensor != true) PanelNote(stringResource(R.string.exp_manual_unsupported))

        Spacer(Modifier.height(2.dp))
        PanelLabel(stringResource(R.string.wb_title))
        val modes = buildList {
            add("auto" to "AWB")
            listOf("daylight" to stringResource(R.string.wb_daylight), "cloudy-daylight" to stringResource(R.string.wb_cloudy),
                "incandescent" to stringResource(R.string.wb_tungsten), "fluorescent" to stringResource(R.string.wb_fluorescent))
                .filter { (m, _) -> caps?.awbModes?.contains(m) == true }.forEach { add(it) }
            if (caps?.manualWhiteBalance == true) add("manual" to "K")
        }
        Seg(modes, c.wbMode, { send("camera.wb.mode", cmd("mode" to it)) }, "wb.mode", perRow = 3)
        if (c.wbMode == "manual" && caps?.manualWhiteBalance == true) {
            var k by remember(c.lensId) { mutableFloatStateOf(c.wbKelvin.toFloat()) }
            ValueRow(stringResource(R.string.wb_kelvin), "${(k / 50).roundToInt() * 50} K")
            HudSlider(k, { k = it }, 2000f..10000f, onDone = { send("camera.wb.kelvin", cmd("kelvin" to (k / 50).roundToInt() * 50)) }, id = "wb.kelvin")
        }
        HudToggle(stringResource(R.string.wb_lock), c.awbLocked, { send("camera.awb.lock", cmd("locked" to it)) }, "wb.lock", enabled = caps?.awbLock == true)
    }
}

// ------------------------------------------------------------------ display (top of the settings panel)

@Composable
fun DisplaySection(scale: ScaleMode, onScale: (ScaleMode) -> Unit, grid: Boolean, onGrid: (Boolean) -> Unit, onDim: () -> Unit, frameInfo: String) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        PanelLabel(stringResource(R.string.disp_title))
        Seg(listOf(ScaleMode.FIT.wire to stringResource(R.string.disp_fit), ScaleMode.FILL.wire to stringResource(R.string.disp_fill)), scale.wire,
            { onScale(ScaleMode.fromWire(it)) }, "disp.scale")
        PanelNote(stringResource(R.string.disp_scale_hint))
        HudToggle(stringResource(R.string.hud_grid), grid, onGrid, "disp.grid")
        HudAction(HudIcons.Moon, stringResource(R.string.btn_dim), onDim, "disp.dim", Modifier.fillMaxWidth())
        Text(frameInfo, color = HudColors.Label, style = HudType.mono.copy(fontSize = 11.sp))
        Box(Modifier.fillMaxWidth().height(1.dp).background(HudColors.Line))
    }
}

// ------------------------------------------------------------------ pairing

/** Interface name → user-facing kind. Samsung: wlan0 = Wi-Fi client, swlan0 = own hotspot. */
fun addressKind(iface: String): String = when {
    iface.startsWith("swlan") || iface.startsWith("ap") || iface.startsWith("softap") || iface == "wlan1" -> "hotspot"
    iface.startsWith("wlan") -> "wifi"
    iface.startsWith("rndis") || iface.startsWith("usb") -> "usb"
    iface.startsWith("eth") -> "ethernet"
    else -> "other"
}

data class PairAddress(val iface: String, val ip: String) { val kind: String get() = addressKind(iface) }

/** "wlan0 172.20.10.10" strings (NetworkState.interfaces) → addresses. */
fun parseAddresses(interfaces: List<String>): List<PairAddress> = interfaces.mapNotNull { s ->
    val p = s.trim().split(' ').filter { it.isNotBlank() }
    if (p.size >= 2) PairAddress(p[0], p[1]) else null
}

data class PairingInfo(
    val serverReady: Boolean,
    val ip: String?,
    val port: Int,
    val addresses: List<PairAddress>,
    val preferredIp: String?,
    val pin: String,
    val controlSecret: String,
    val viewSecret: String,
    val hotspotHint: String?,
) {
    val base: String? get() = ip?.let { if (port == 80) "http://$it" else "http://$it:$port" }
    fun url(viewOnly: Boolean): String? = base?.let { if (viewOnly) "$it/pair?view=1#k=$viewSecret" else "$it/pair#k=$controlSecret" }
}

@Composable
fun PairingContent(
    p: PairingInfo,
    onRegenerate: () -> Unit,
    onAddress: (String?) -> Unit,
    extra: @Composable () -> Unit,
) {
    val ctx = LocalContext.current
    var viewOnly by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) { if (copied) { delay(1800); copied = false } }

    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val wide = maxWidth >= 560.dp
        val url = p.url(viewOnly)
        // wide (landscape): QR + its mode switch must fit the panel height without scrolling
        val qrSide = if (wide) minOf(maxWidth * 0.42f, 300.dp, maxHeight - 24.dp - 8.dp - 46.dp) else minOf(maxWidth - 40.dp, 300.dp)

        val qr: @Composable () -> Unit = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.probe("pair.qr").size(qrSide).clip(RoundedCornerShape(10.dp)).background(androidx.compose.ui.graphics.Color.White), contentAlignment = Alignment.Center) {
                    when {
                        !p.serverReady -> Text(stringResource(R.string.pair_server_starting), color = androidx.compose.ui.graphics.Color.Black, style = HudType.body)
                        url == null -> Text(stringResource(R.string.pair_no_ip), color = androidx.compose.ui.graphics.Color.Black, style = HudType.body, modifier = Modifier.padding(16.dp))
                        else -> QrImage(url, qrSide, stringResource(R.string.pair_qr_desc))
                    }
                }
                Box(Modifier.width(qrSide)) {
                    Seg(listOf("control" to stringResource(R.string.pair_qr_control), "view" to stringResource(R.string.pair_qr_view)),
                        if (viewOnly) "view" else "control", { viewOnly = it == "view" }, "pair.mode")
                }
            }
        }
        val info: @Composable () -> Unit = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PanelNote(stringResource(R.string.pair_step1), HudColors.Text)
                PanelLabel(stringResource(R.string.pair_url))
                Text(p.base ?: "–", color = HudColors.Text, style = HudType.mono.copy(fontSize = 19.sp, fontWeight = FontWeight.SemiBold), modifier = Modifier.probe("pair.url"))
                PanelLabel(stringResource(R.string.pair_pin))
                Text(p.pin.chunked(3).joinToString(" "), color = HudColors.Text, style = HudType.mono.copy(fontSize = 30.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp),
                    modifier = Modifier.probe("pair.pin"))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    HudAction(HudIcons.Copy, stringResource(if (copied) R.string.pair_copied else R.string.pair_copy), {
                        p.base?.let { b -> ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Lumaia", b)); copied = true }
                    }, "pair.copy", Modifier.weight(1f), enabled = p.base != null, accent = copied)
                    HudAction(HudIcons.Refresh, stringResource(R.string.pair_regenerate), onRegenerate, "pair.regenerate", Modifier.weight(1f))
                }
                PanelNote(stringResource(R.string.pair_regenerate_note))
                if (p.addresses.size > 1) {
                    PanelLabel(stringResource(R.string.pair_address))
                    val opts = listOf("" to stringResource(R.string.pair_address_auto)) + p.addresses.map { a ->
                        a.ip to "${stringResource(when (a.kind) { "wifi" -> R.string.net_wifi; "hotspot" -> R.string.net_hotspot; "usb" -> R.string.net_usb; else -> R.string.net_other })} ${a.ip}"
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Seg(opts, p.preferredIp ?: "", { onAddress(it.ifEmpty { null }) }, "pair.addr", perRow = if (wide) 2 else 1)
                    }
                }
                when (p.hotspotHint) {
                    "phone_hotspot" -> PanelNote(stringResource(R.string.warn_hotspot))
                    "windows_hotspot" -> PanelNote(stringResource(R.string.warn_windows_hotspot))
                }
                PanelNote(stringResource(R.string.pair_step2))
            }
        }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (wide) Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) { qr(); Box(Modifier.weight(1f)) { info() } }
            else { Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { qr() }; info() }
            Box(Modifier.fillMaxWidth().height(1.dp).background(HudColors.Line))
            extra()
        }
    }
}
