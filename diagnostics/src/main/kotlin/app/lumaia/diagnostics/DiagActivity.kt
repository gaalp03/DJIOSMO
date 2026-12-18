package app.lumaia.diagnostics

import android.app.LocaleManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.LocaleList
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import app.lumaia.core.motion.GimbalLink
import app.lumaia.gimbal.BlePermissions
import app.lumaia.gimbal.ProtocolVerdict
import app.lumaia.uikit.GhostButton
import app.lumaia.uikit.KeyValue
import app.lumaia.uikit.Lumaia
import app.lumaia.uikit.LumaiaTheme
import app.lumaia.uikit.Note
import app.lumaia.uikit.PrimaryButton
import app.lumaia.uikit.Section
import app.lumaia.uikit.StatusLine

class DiagActivity : ComponentActivity() {
    private val vm: DiagViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { LumaiaTheme { DiagScreen(vm, ::switchLanguage) } }
    }

    /** Safety: leaving the screen stops and disarms the motor test. */
    override fun onPause() { super.onPause(); vm.emergencyStop() }

    private fun switchLanguage() {
        if (Build.VERSION.SDK_INT < 33) return
        val lm = getSystemService(LocaleManager::class.java)
        val current = resources.configuration.locales[0].language
        lm.applicationLocales = LocaleList.forLanguageTags(if (current == "hu") "en" else "hu")
    }
}

@Composable
private fun DiagScreen(vm: DiagViewModel, switchLanguage: () -> Unit) {
    val ctx = LocalContext.current
    var permTick by remember { mutableStateOf(0) }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { permTick++ }
    val hits by vm.scanner.hits.collectAsState()
    val scanning by vm.scanner.scanning.collectAsState()
    val link by vm.driver.link.collectAsState()
    val report by vm.driver.report.collectAsState()
    val stats by vm.driver.stats.collectAsState()
    val writes by vm.driver.writes.collectAsState()
    val battery by vm.driver.battery.collectAsState()
    val candidate by vm.driver.candidateAttitude.collectAsState()
    val armed by vm.armed.collectAsState()
    val speed by vm.speedDps.collectAsState()
    val units by vm.speedUnits.collectAsState()
    val lastFrame by vm.lastFrame.collectAsState()
    val observations by vm.observations.collectAsState()
    val logRev by vm.log.revision.collectAsState()
    var ack1 by remember { mutableStateOf(false) }
    var ack2 by remember { mutableStateOf(false) }
    var ack3 by remember { mutableStateOf(false) }
    var savedTo by remember { mutableStateOf<String?>(null) }

    val permitted = remember(permTick) { BlePermissions.granted(ctx) }
    val btOn = remember(permTick, scanning) { BlePermissions.adapterEnabled(ctx) }

    LazyColumn(
        Modifier.fillMaxSize().background(Lumaia.Bg).safeDrawingPadding().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.title), color = Lumaia.Text, fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
                    Text(stringResource(R.string.subtitle), color = Lumaia.Muted, fontSize = 13.sp)
                }
                if (Build.VERSION.SDK_INT >= 33) GhostButton(stringResource(R.string.lang), switchLanguage)
            }
            Spacer(Modifier.height(8.dp))
            Note(stringResource(R.string.disclaimer), Lumaia.Warn)
        }
        item {
            Section(stringResource(R.string.sec_status)) {
                when {
                    !BlePermissions.hasBle(ctx) -> StatusLine(Lumaia.Bad, stringResource(R.string.no_ble))
                    !permitted -> {
                        StatusLine(Lumaia.Warn, stringResource(R.string.perm_needed))
                        PrimaryButton(stringResource(R.string.perm_grant), { permLauncher.launch(BlePermissions.required()) })
                    }
                    !btOn -> StatusLine(Lumaia.Bad, stringResource(R.string.bt_off))
                    else -> StatusLine(Lumaia.Ok, stringResource(R.string.bt_ready))
                }
            }
        }
        item {
            Section(stringResource(R.string.sec_scan)) {
                Note(stringResource(R.string.scan_hint))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PrimaryButton(stringResource(if (scanning) R.string.scan_stop else R.string.scan_start),
                        { if (scanning) vm.scanner.stop() else { vm.scanner.start(); permTick++ } }, enabled = permitted)
                }
                if (hits.isEmpty()) Note(stringResource(R.string.no_devices))
                hits.take(25).forEach { h ->
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Lumaia.Panel2)
                            .clickable { vm.connect(h.address) }.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(h.name ?: "—", color = Lumaia.Text, fontWeight = FontWeight.Medium)
                            Text("${h.address}  ${h.rssi} dBm", color = Lumaia.Muted, fontSize = 12.sp, fontFamily = Lumaia.Mono)
                            if (h.serviceUuids.isNotEmpty()) Text(h.serviceUuids.joinToString { it.take(8) }, color = Lumaia.Dim, fontSize = 11.sp, fontFamily = Lumaia.Mono)
                        }
                        if (h.likelyOsmo) Text(stringResource(R.string.likely_osmo), color = Lumaia.Accent, fontSize = 12.sp, modifier = Modifier.padding(end = 10.dp))
                        Text(stringResource(R.string.connect), color = Lumaia.Accent, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
        item {
            Section(stringResource(R.string.sec_conn)) {
                Note(stringResource(R.string.read_only_note), Lumaia.Accent)
                KeyValue(stringResource(R.string.link_state), linkText(link) + (vm.driver.deviceName?.let { " · $it" } ?: ""))
                KeyValue(stringResource(R.string.mtu), report?.mtu?.toString() ?: "–")
                val verdictText = when {
                    stats.crcOk > 0 && report?.verdict == ProtocolVerdict.CANDIDATE -> stringResource(R.string.v_duml)
                    report == null -> stringResource(R.string.v_not_checked)
                    report?.verdict == ProtocolVerdict.NOT_FOUND -> stringResource(R.string.v_not_found)
                    report?.verdict == ProtocolVerdict.PARTIAL -> stringResource(R.string.v_partial)
                    else -> stringResource(R.string.v_candidate)
                }
                Text(stringResource(R.string.verdict), color = Lumaia.Muted, fontSize = 12.sp)
                Note(verdictText, if (report?.verdict == ProtocolVerdict.CANDIDATE) Lumaia.Ok else if (report == null) Lumaia.Muted else Lumaia.Bad)
                Note(stringResource(R.string.notify_stats, stats.chunks, stats.frames, stats.crcOk, stats.crcBad))
                Note(stringResource(R.string.writes, writes.written, writes.blocked), if (writes.written == 0) Lumaia.Ok else Lumaia.Warn)
                battery?.let { KeyValue(stringResource(R.string.battery), "${it.level}%" + if (it.charging) " · " + stringResource(R.string.charging) else "") }
                report?.let { r ->
                    Text(stringResource(R.string.services), color = Lumaia.Muted, fontSize = 12.sp)
                    Box(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                        Text(r.services.joinToString("\n") { s -> s.uuid + (s.name?.let { " ($it)" } ?: "") + "\n" + s.characteristics.joinToString("\n") { c -> "   " + c.uuid.take(8) + " " + c.properties.joinToString(",") } },
                            color = Lumaia.Text, fontSize = 11.sp, fontFamily = Lumaia.Mono, lineHeight = 15.sp)
                    }
                }
                if (link != GimbalLink.DISCONNECTED) GhostButton(stringResource(R.string.disconnect), vm::disconnect)
            }
        }
        item {
            Section(stringResource(R.string.sec_attitude)) {
                Note(stringResource(R.string.attitude_hint))
                val a = candidate
                if (a == null) Note(stringResource(R.string.attitude_none)) else {
                    KeyValue("yaw / pitch / roll", "%.1f° / %.1f° / %.1f°".format(a.yaw, a.pitch, a.roll))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        GhostButton(stringResource(R.string.attitude_ok), { vm.setAttitudeVerified(true) })
                        GhostButton(stringResource(R.string.attitude_no), { vm.setAttitudeVerified(false) })
                    }
                }
            }
        }
        item {
            Section(stringResource(R.string.sec_motor)) {
                // Same rule as DiagViewModel.readOnlyPassed(): framing proven by valid frames from the gimbal.
                val allowed = link == GimbalLink.CONNECTED && report?.verdict == ProtocolVerdict.CANDIDATE && stats.crcOk > 0
                if (!allowed) { Note(stringResource(R.string.motor_locked)); return@Section }
                Ack(stringResource(R.string.ack_mount), ack1) { ack1 = it }
                Ack(stringResource(R.string.ack_space), ack2) { ack2 = it }
                Ack(stringResource(R.string.ack_experimental), ack3) { ack3 = it }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (!armed) PrimaryButton(stringResource(R.string.arm), vm::arm, enabled = ack1 && ack2 && ack3)
                    else GhostButton(stringResource(R.string.disarm), { vm.disarm("user") })
                    PrimaryButton(stringResource(R.string.stop), vm::emergencyStop, color = Lumaia.Rec)
                }
                if (armed) {
                    Note(stringResource(R.string.hold_hint))
                    Text(stringResource(R.string.speed, speed), color = Lumaia.Text)
                    Slider(speed.toFloat(), { vm.speedDps.value = it.toInt() }, valueRange = 2f..30f)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        HoldPad(stringResource(R.string.left), { vm.startHold(-1, 0) }, vm::endHold)
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            HoldPad(stringResource(R.string.up), { vm.startHold(0, 1) }, vm::endHold)
                            HoldPad(stringResource(R.string.down), { vm.startHold(0, -1) }, vm::endHold)
                        }
                        HoldPad(stringResource(R.string.right), { vm.startHold(1, 0) }, vm::endHold)
                    }
                    Text(stringResource(R.string.step_title), color = Lumaia.Muted, fontSize = 12.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        GhostButton("yaw −5°", { vm.step(-5f, 0f) }); GhostButton("yaw +5°", { vm.step(5f, 0f) })
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        GhostButton("pitch −5°", { vm.step(0f, -5f) }); GhostButton("pitch +5°", { vm.step(0f, 5f) })
                    }
                    Text(stringResource(R.string.units, units), color = Lumaia.Text)
                    Slider(units.toFloat(), { vm.setSpeedUnits(it.toInt()) }, valueRange = 1f..40f)
                    Note(stringResource(R.string.units_hint))
                    if (lastFrame.isNotEmpty()) KeyValue(stringResource(R.string.last_frame), lastFrame)
                }
                Text(stringResource(R.string.observe), color = Lumaia.Muted, fontSize = 12.sp)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(R.string.obs_moved, R.string.obs_wrong, R.string.obs_none, R.string.obs_fault).forEach { id ->
                        val label = stringResource(id)
                        GhostButton(label, { vm.observe(label) })
                    }
                }
                observations.takeLast(5).forEach { Text(it, color = Lumaia.Muted, fontSize = 11.sp, fontFamily = Lumaia.Mono) }
            }
        }
        item {
            Section(stringResource(R.string.sec_log)) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PrimaryButton(stringResource(R.string.share), {
                        val f = vm.writeShareFile()
                        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
                        ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"; putExtra(Intent.EXTRA_STREAM, uri); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }, null))
                    })
                    GhostButton(stringResource(R.string.save), { savedTo = vm.saveToDownloads() })
                    GhostButton(stringResource(R.string.clear), { vm.log.clear() })
                }
                savedTo?.let { Note(stringResource(R.string.saved, it), Lumaia.Ok) }
                val lines = remember(logRev) { vm.log.tail(60) }
                Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Color(0xFF050506)).padding(10.dp).horizontalScroll(rememberScrollState())) {
                    Text(lines.joinToString("\n"), color = Lumaia.Muted, fontSize = 10.5.sp, fontFamily = Lumaia.Mono, lineHeight = 14.sp)
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun linkText(l: GimbalLink) = stringResource(when (l) {
    GimbalLink.CONNECTED -> R.string.state_connected
    GimbalLink.CONNECTING -> R.string.state_connecting
    GimbalLink.SCANNING -> R.string.state_scanning
    GimbalLink.FAULT -> R.string.state_fault
    GimbalLink.UNAVAILABLE -> R.string.state_unavailable
    GimbalLink.DISCONNECTED -> R.string.state_disconnected
})

@Composable
private fun Ack(text: String, checked: Boolean, onChange: (Boolean) -> Unit) =
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }, verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, onChange, colors = CheckboxDefaults.colors(checkedColor = Lumaia.Accent))
        Text(text, color = Lumaia.Text, fontSize = 13.sp)
    }

/** Press-and-hold pad: motion only while the finger is down. */
@Composable
private fun HoldPad(label: String, onPress: () -> Unit, onRelease: () -> Unit) =
    Box(
        Modifier.size(84.dp).clip(RoundedCornerShape(18.dp)).background(Lumaia.Panel2)
            .border(1.dp, Lumaia.Line2, RoundedCornerShape(18.dp))
            .pointerInput(Unit) { detectTapGestures(onPress = { onPress(); try { tryAwaitRelease() } finally { onRelease() } }) },
        contentAlignment = Alignment.Center,
    ) { Text(label, color = Lumaia.Text, fontWeight = FontWeight.Medium) }
