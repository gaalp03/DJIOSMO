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
fun PairManagement(system: LumaiaSystem, st: SystemState, sessions: SessionSnapshot, base: String?) {
    var rev by remember { mutableIntStateOf(0) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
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
                val url = remember(rev, base) { base?.let { obs.describe(it)["url"] } ?: "" }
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
private fun gimbalLinkText(link: String) = when (link) {
    "connected" -> stringResource(R.string.gimbal_link_connected)
    "connecting" -> stringResource(R.string.gimbal_link_connecting)
    "scanning" -> stringResource(R.string.gimbal_link_scanning)
    "disconnected" -> stringResource(R.string.gimbal_link_disconnected)
    "fault" -> stringResource(R.string.gimbal_link_fault)
    "unavailable" -> stringResource(R.string.gimbal_link_unavailable)
    else -> link
}

@Composable
private fun gimbalMessageText(code: String) = when (code) {
    "not_found" -> stringResource(R.string.gimbal_none_found)
    "bluetooth_unavailable" -> stringResource(R.string.gimbal_bt_unavailable)
    "protocol_not_found" -> stringResource(R.string.gimbal_protocol_not_found)
    else -> code
}

private fun fmt1(v: Float) = String.format(java.util.Locale.ROOT, "%.1f", v)

@Composable
private fun calibStageText(stage: String?) = when (stage) {
    "yaw" -> stringResource(R.string.gimbal_axis_yaw)
    "pitch" -> stringResource(R.string.gimbal_axis_pitch)
    "roll" -> stringResource(R.string.gimbal_axis_roll)
    "verify" -> stringResource(R.string.gimbal_calib_verify)
    else -> ""
}

@Composable
private fun calibErrorText(code: String?) = when (code) {
    "not_still" -> stringResource(R.string.gimbal_cerr_not_still)
    "no_response" -> stringResource(R.string.gimbal_cerr_no_response)
    "unexpected_motion" -> stringResource(R.string.gimbal_cerr_unexpected)
    "axis_mismatch" -> stringResource(R.string.gimbal_cerr_axis)
    "tilt_out_of_range" -> stringResource(R.string.gimbal_cerr_tilt)
    "no_imu" -> stringResource(R.string.gimbal_imu_missing)
    "aborted_by_user", "aborted", "stopped" -> stringResource(R.string.gimbal_cerr_aborted)
    else -> code ?: ""
}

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
        StatusLine(linkColor, stringResource(R.string.gimbal_link, gimbalLinkText(g.link)) + (g.deviceName?.let { " · $it" } ?: ""))
        report?.let { KeyValue(stringResource(R.string.gimbal_verdict, ""), it.verdict.name) }
        g.battery?.let { KeyValue("", stringResource(R.string.gimbal_battery, it)) }
        g.fault?.let { Note(stringResource(R.string.gimbal_fault, it), Lumaia.Bad) }
        g.message?.let { Note(gimbalMessageText(it), if (it == "not_found") Lumaia.Warn else Lumaia.Bad) }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (g.link == "connected" || g.link == "connecting" || g.link == "fault") GhostButton(stringResource(R.string.gimbal_disconnect), { system.disconnectGimbal() })
            PrimaryButton(if (scanning) stringResource(R.string.gimbal_scanning) else stringResource(R.string.gimbal_scan), { system.findAndConnectGimbal() }, enabled = permOk && !scanning)
        }
        if (g.link != "connected") {
            if (!scanning && hits.isEmpty() && g.message == null) Note(stringResource(R.string.gimbal_none_found))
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
            GhostButton(stringResource(R.string.gimbal_recenter), { system.runLocal("gimbal.recenter") }, enabled = g.armed && !g.estop && g.calibration.calibrated)
        }

        if (g.link == "connected") Section(stringResource(R.string.gimbal_calib_title)) {
            val cal = g.calibration
            if (!g.imuAvailable) Note(stringResource(R.string.gimbal_imu_missing), Lumaia.Bad)
            if (g.positionSource == "phone_imu") Text(stringResource(R.string.gimbal_position, fmt1(g.yaw), fmt1(g.pitch), fmt1(g.roll)), color = Lumaia.Text, fontSize = 13.sp)
            when (cal.state) {
                "running" -> StatusLine(Lumaia.Warn, stringResource(R.string.gimbal_calib_running, calibStageText(cal.stage), (cal.progress * 100).toInt()))
                "failed" -> Note(stringResource(R.string.gimbal_calib_failed, calibErrorText(cal.error)), Lumaia.Bad)
                else -> Unit
            }
            if (cal.calibrated) StatusLine(Lumaia.Ok, stringResource(R.string.gimbal_calib_done, cal.latencyMs ?: 0,
                cal.verifyErrorDeg?.let { fmt1(it) + "°" } ?: "–") + if (cal.rollScale == null) " · " + stringResource(R.string.gimbal_roll_none) else "")
            else if (cal.state != "running") Note(stringResource(R.string.gimbal_calib_none), Lumaia.Warn)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (cal.state == "running") GhostButton(stringResource(R.string.gimbal_calib_cancel), { system.runLocal("gimbal.automation.stop") })
                else PrimaryButton(stringResource(R.string.gimbal_calib_run), { system.runLocal("gimbal.calibrate") }, enabled = g.armed && !g.estop && g.fault == null && g.imuAvailable)
                GhostButton(stringResource(R.string.gimbal_home_here), { system.runLocal("gimbal.home") })
                GhostButton(stringResource(R.string.gimbal_level), { system.runLocal("gimbal.horizon.level") }, enabled = g.armed && cal.rollScale != null)
            }
            Note(stringResource(R.string.gimbal_calib_hint))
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
private fun lensName(kind: String) = when (kind) {
    "multi" -> stringResource(R.string.lens_back_main)
    "wide" -> stringResource(R.string.lens_back_wide)
    "ultrawide" -> stringResource(R.string.lens_back_ultrawide)
    "tele" -> stringResource(R.string.lens_back_tele)
    "front" -> stringResource(R.string.lens_front)
    else -> kind
}

/** Camera, resolution and frame rate for local recording, right on the phone (the same commands the browser uses). */
@Composable
private fun RecordSection(system: LumaiaSystem, st: SystemState) {
    val c = st.camera
    val caps = c.caps
    val rec = st.recording.recording
    Section(stringResource(R.string.set_record)) {
        if (!c.scan.backAvailable) {
            Note(stringResource(R.string.set_no_back), Lumaia.Warn)
            val unreadable = stringResource(R.string.lens_unreadable)
            val ids = c.scan.listedIds.map { id -> c.lenses.firstOrNull { it.id == id }?.let { "$id (${lensName(it.kind)})" } ?: "$id ($unreadable)" }
            Note(stringResource(R.string.set_scan_ids, ids.joinToString(", ").ifEmpty { "–" }))
            if (c.scan.failed.isNotEmpty()) Note(stringResource(R.string.set_scan_failed, c.scan.failed.entries.joinToString("; ") { "${it.key}: ${it.value}" }), Lumaia.Bad)
            GhostButton(stringResource(R.string.set_rescan), { system.runLocal("camera.rescan") })
        }
        if (c.lenses.size > 1) {
            Text(stringResource(R.string.set_record_lens), color = Lumaia.Muted, fontSize = 12.sp)
            val labels = c.lenses.map { l -> lensName(l.kind) + (l.focalLengthMm?.let { " · ${fmt1(it)} mm" } ?: "") }
            Chips(c.lenses.mapIndexed { i, l -> l.id to (labels[i] + if (labels.count { it == labels[i] } > 1) " #${l.id}" else "") },
                c.lensId, { system.runLocal("camera.lens", args("id" to it)) }, enabled = !rec)
        }
        val sizes = caps?.recordSizes.orEmpty()
        if (sizes.isNotEmpty()) {
            Text(stringResource(R.string.set_record_size), color = Lumaia.Muted, fontSize = 12.sp)
            Chips(sizes.map { "${it.width}x${it.height}" to (if (it.height >= 2160) "4K" else "${it.height}p") }, "${c.recordWidth}x${c.recordHeight}", { v ->
                val (w, h) = v.split('x').map { it.toInt() }
                system.runLocal("camera.record.size", args("width" to w, "height" to h))
            }, enabled = !rec)
            if (sizes.none { it.height >= 2160 }) {
                val front = c.lenses.firstOrNull { it.id == c.lensId }?.facing == "front"
                Note(stringResource(if (front) R.string.set_no4k_front else R.string.set_no4k_lens), Lumaia.Warn)
            }
            val fps = caps?.recordFps?.get("${c.recordWidth}x${c.recordHeight}") ?: caps?.fpsOptions.orEmpty()
            if (fps.size > 1) {
                Text(stringResource(R.string.set_record_fps), color = Lumaia.Muted, fontSize = 12.sp)
                Chips(fps.map { "$it" to "$it fps" }, "${c.fps}", { system.runLocal("camera.fps", args("fps" to it.toInt())) }, enabled = !rec)
            }
        }
        Note(stringResource(if (rec) R.string.set_record_locked else R.string.set_record_saved))
    }
}

@Composable
fun SettingsPanel(system: LumaiaSystem, st: SystemState, onQuit: () -> Unit, onLanguage: (String?) -> Unit, header: @Composable () -> Unit = {}) {
    var maxMbps by remember { mutableStateOf(system.userMaxKbps / 1000f) }
    var thermal by remember { mutableStateOf(system.thermalAuto) }
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        header()
        RecordSection(system, st)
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
