package app.lumaia.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.lumaia.app.R
import app.lumaia.app.system.LumaiaSystem
import app.lumaia.core.model.SystemState
import app.lumaia.gimbal.BlePermissions
import app.lumaia.server.SessionSnapshot
import app.lumaia.uikit.GhostButton
import app.lumaia.uikit.KeyValue
import app.lumaia.uikit.Lumaia
import app.lumaia.uikit.Note
import app.lumaia.uikit.PrimaryButton
import app.lumaia.uikit.Section
import app.lumaia.uikit.StatusLine
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

private fun args(vararg kv: Pair<String, Any>) = buildJsonObject {
    kv.forEach { (k, v) -> put(k, when (v) { is Boolean -> JsonPrimitive(v); is Number -> JsonPrimitive(v); else -> JsonPrimitive(v.toString()) }) }
}

// ------------------------------------------------------------------ pairing

@Composable
fun PairPanel(system: LumaiaSystem, st: SystemState, sessions: SessionSnapshot) {
    var rev by remember { mutableIntStateOf(0) }
    val ip = st.network.ip
    val base = ip?.let { "http://$it:${st.network.port}" }
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Note(stringResource(R.string.pair_step1))
        Note(stringResource(R.string.pair_step2))
        if (base == null) { Note(stringResource(R.string.pair_no_ip), Lumaia.Warn); return@Column }
        val pin = remember(rev) { system.auth.pin }
        val ctl = remember(rev, base) { qrBitmap("$base/pair#k=${system.auth.controlSecret}") }
        val view = remember(rev, base) { qrBitmap("$base/pair?view=1#k=${system.auth.viewSecret}") }
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Image(ctl, null, Modifier.size(190.dp).background(Color.White, RoundedCornerShape(8.dp)))
                Text(stringResource(R.string.pair_qr_control), color = Lumaia.Accent, fontSize = 12.sp)
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Image(view, null, Modifier.size(130.dp).background(Color.White, RoundedCornerShape(8.dp)))
                Text(stringResource(R.string.pair_qr_view), color = Lumaia.Muted, fontSize = 12.sp)
            }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.pair_url), color = Lumaia.Muted, fontSize = 12.sp)
                Text(base, color = Lumaia.Text, fontSize = 18.sp, fontFamily = Lumaia.Mono)
                Text(stringResource(R.string.pair_pin), color = Lumaia.Muted, fontSize = 12.sp)
                Text(pin.chunked(3).joinToString(" "), color = Lumaia.Text, fontSize = 34.sp, fontFamily = Lumaia.Mono, fontWeight = FontWeight.Bold)
                GhostButton(stringResource(R.string.pair_rotate_pin), { system.auth.rotatePin(); rev++ })
            }
        }

        Section(stringResource(R.string.pair_connected)) {
            sessions.clients.forEach { c ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val role = when { c.isController -> stringResource(R.string.role_controller); c.role.name == "OBS" -> stringResource(R.string.role_obs); else -> stringResource(R.string.role_viewer) }
                    Text("${c.name} · $role · ${c.ip}", color = if (c.isController) Lumaia.Accent else Lumaia.Text, fontSize = 13.sp, modifier = Modifier.weight(1f))
                    GhostButton(stringResource(R.string.pair_kick), { system.server.kick(c.id) })
                }
            }
        }
        Section(stringResource(R.string.pair_devices)) {
            val devices = remember(rev) { system.auth.list() }
            if (devices.isEmpty()) Note(stringResource(R.string.pair_no_devices))
            devices.forEach { d ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${d.name} · ${d.grants.joinToString { it.name.lowercase() }}", color = Lumaia.Text, fontSize = 13.sp, modifier = Modifier.weight(1f))
                    GhostButton(stringResource(R.string.pair_revoke), { system.server.revokeDevice(d.id); rev++ })
                }
            }
            GhostButton(stringResource(R.string.pair_rotate_all), { system.auth.rotateAllCodes(); system.server.revokeAllDevices(); rev++ })
        }

        Section(stringResource(R.string.obs_title)) {
            val obs = system.obsModule
            if (obs == null) Note(stringResource(R.string.obs_missing)) else {
                val url = remember(rev, base) { obs.describe(base)["url"] ?: "" }
                Text(stringResource(R.string.obs_url), color = Lumaia.Muted, fontSize = 12.sp)
                Text(url, color = Lumaia.Text, fontSize = 13.sp, fontFamily = Lumaia.Mono)
                Note(stringResource(R.string.obs_hint))
                GhostButton(stringResource(R.string.obs_rotate), { obs.rotateSecret(); rev++ })
            }
        }
    }
}

// ------------------------------------------------------------------ gimbal

@Composable
fun GimbalPanel(system: LumaiaSystem, st: SystemState) {
    val ctx = LocalContext.current
    val hits by system.scanner.hits.collectAsState()
    val scanning by system.scanner.scanning.collectAsState()
    val report by system.osmo.report.collectAsState()
    val g = st.gimbal
    var units by remember { mutableStateOf(system.osmo.tuning.speedUnitsPerDps) }
    var verified by remember { mutableStateOf(system.osmo.tuning.attitudeVerified) }
    var permOk by remember { mutableStateOf(BlePermissions.granted(ctx)) }
    val notify by system.osmo.stats.collectAsState()
    LaunchedEffect(Unit) { while (true) { permOk = BlePermissions.granted(ctx); delay(1000) } }

    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Note(stringResource(R.string.gimbal_warning), Lumaia.Warn)
        if (!permOk) Note(stringResource(R.string.gimbal_need_perm), Lumaia.Bad)
        else if (!BlePermissions.adapterEnabled(ctx)) Note(stringResource(R.string.gimbal_bt_off), Lumaia.Bad)

        val linkColor = when (g.link) { "connected" -> Lumaia.Ok; "fault" -> Lumaia.Bad; "connecting", "scanning" -> Lumaia.Warn; else -> Lumaia.Muted }
        StatusLine(linkColor, stringResource(R.string.gimbal_link, g.link) + (g.deviceName?.let { " · $it" } ?: ""))
        report?.let { KeyValue(stringResource(R.string.gimbal_verdict, ""), it.verdict.name) }
        g.battery?.let { KeyValue("", stringResource(R.string.gimbal_battery, it)) }
        g.fault?.let { Note(stringResource(R.string.gimbal_fault, it), Lumaia.Bad) }
        g.message?.let { Note(it) }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (g.link == "connected" || g.link == "connecting" || g.link == "fault") GhostButton(stringResource(R.string.gimbal_disconnect), { system.disconnectGimbal() })
            PrimaryButton(if (scanning) stringResource(R.string.gimbal_scanning) else stringResource(R.string.gimbal_scan), { system.scanner.start() }, enabled = permOk && !scanning)
        }
        if (g.link != "connected") {
            if (!scanning && hits.isEmpty()) Note(stringResource(R.string.gimbal_none_found))
            hits.take(12).forEach { h ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text("${h.name ?: "?"} · ${h.address} · ${h.rssi} dBm" + if (h.likelyOsmo) " · " + stringResource(R.string.gimbal_likely) else "",
                        color = if (h.likelyOsmo) Lumaia.Accent else Lumaia.Text, fontSize = 13.sp, modifier = Modifier.weight(1f))
                    GhostButton(stringResource(R.string.gimbal_connect), { system.scanner.stop(); system.connectGimbal(h.address) }, enabled = h.connectable)
                }
            }
        }

        if (g.link == "connected" && notify.crcOk == 0) Note(stringResource(R.string.gimbal_unverified), Lumaia.Warn)
        if (g.link == "connected") Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            when {
                g.estop || g.fault != null -> PrimaryButton(stringResource(R.string.gimbal_rearm), { system.runLocal("gimbal.rearm") }, color = Lumaia.Warn)
                g.armed -> GhostButton(stringResource(R.string.gimbal_disarm), { system.runLocal("gimbal.disarm") })
                else -> PrimaryButton(stringResource(R.string.gimbal_arm), { system.runLocal("gimbal.arm") }, color = Lumaia.Ok, enabled = notify.crcOk > 0)
            }
            PrimaryButton(stringResource(R.string.gimbal_estop), { system.runLocal("gimbal.estop") }, color = Lumaia.Rec)
            GhostButton(stringResource(R.string.gimbal_recenter), { system.runLocal("gimbal.recenter") }, enabled = g.armed && !g.estop)
        }

        Section(stringResource(R.string.gimbal_tuning)) {
            Text(stringResource(R.string.gimbal_units, units), color = Lumaia.Text, fontSize = 13.sp)
            Slider(units, { units = (it * 2).toInt() / 2f }, valueRange = 1f..40f,
                onValueChangeFinished = { system.setGimbalTuning(system.osmo.tuning.copy(speedUnitsPerDps = units)) })
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(verified, { verified = it; system.setGimbalTuning(system.osmo.tuning.copy(attitudeVerified = it)) },
                    colors = CheckboxDefaults.colors(checkedColor = Lumaia.Accent))
                Text(stringResource(R.string.gimbal_attitude_verified), color = Lumaia.Text, fontSize = 13.sp)
            }
            Note(stringResource(R.string.gimbal_attitude_note))
        }
    }
}

// ------------------------------------------------------------------ settings

@Composable
fun SettingsPanel(system: LumaiaSystem, st: SystemState, onQuit: () -> Unit, onLanguage: (String?) -> Unit) {
    var maxMbps by remember { mutableStateOf(system.userMaxKbps / 1000f) }
    var thermal by remember { mutableStateOf(system.thermalAuto) }
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Section(stringResource(R.string.set_language)) {
            Chips(listOf("hu" to stringResource(R.string.set_lang_hu), "en" to stringResource(R.string.set_lang_en)), null, { onLanguage(it) })
        }
        Section(stringResource(R.string.set_stream)) {
            Text(stringResource(R.string.set_profile), color = Lumaia.Muted, fontSize = 12.sp)
            Chips(listOf("performance" to stringResource(R.string.set_profile_performance), "balanced" to stringResource(R.string.set_profile_balanced),
                "quality" to stringResource(R.string.set_profile_quality)), st.stream.defaultProfile, { system.runLocal("stream.profile.default", args("profile" to it)) })
            Text(stringResource(R.string.set_max_bitrate, maxMbps.toInt()), color = Lumaia.Text, fontSize = 13.sp)
            Slider(maxMbps, { maxMbps = it.toInt().toFloat() }, valueRange = 1f..25f,
                onValueChangeFinished = { system.runLocal("stream.bitrate.max", args("kbps" to maxMbps.toInt() * 1000)) })
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(thermal, { thermal = it; system.setThermalAutoPref(it) })
                Text("  " + stringResource(R.string.set_thermal_auto), color = Lumaia.Text, fontSize = 13.sp)
            }
        }
        Section(stringResource(R.string.set_orientation)) {
            val cur = system.prefs.getString("camera.orientation") ?: "auto"
            var sel by remember { mutableStateOf(cur) }
            Chips(listOf("auto" to stringResource(R.string.set_orient_auto), "landscape" to stringResource(R.string.set_orient_landscape),
                "portrait" to stringResource(R.string.set_orient_portrait)), sel, { sel = it; system.runLocal("camera.orientation", args("mode" to it)) })
        }
        Section(stringResource(R.string.set_network)) {
            val n = st.network
            Note(stringResource(R.string.set_interfaces, n.interfaces.joinToString(", ").ifEmpty { "–" }))
            Note(stringResource(R.string.set_wifi, n.rssiDbm?.toString() ?: "–", n.linkMbps?.toString() ?: "–", n.frequencyMhz?.toString() ?: "–"))
            when (n.hotspotHint) { "phone_hotspot" -> Note(stringResource(R.string.warn_hotspot)); "windows_hotspot" -> Note(stringResource(R.string.warn_windows_hotspot)) }
            n.ip?.let { Note("http://$it:${n.port}/tools/network") }
        }
        Section(stringResource(R.string.set_features)) {
            st.features.forEach { f ->
                val c = when (f.status) { "implemented" -> Lumaia.Ok; "experimental" -> Lumaia.Warn; "not_implemented", "unsupported" -> Lumaia.Muted; else -> Lumaia.Bad }
                Text("${f.id}: ${f.status}" + (f.note?.let { " – $it" } ?: ""), color = c, fontSize = 12.sp, fontFamily = Lumaia.Mono)
            }
        }
        Section(stringResource(R.string.set_about)) {
            Note(stringResource(R.string.set_about_text, st.app.version))
            Note("${st.app.deviceModel} · Android ${st.app.androidVersion}")
        }
        PrimaryButton(stringResource(R.string.btn_quit), onQuit, color = Lumaia.Rec, modifier = Modifier.padding(bottom = 8.dp))
    }
}
