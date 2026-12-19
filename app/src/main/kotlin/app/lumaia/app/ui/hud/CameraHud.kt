package app.lumaia.app.ui.hud

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.times
import app.lumaia.app.R
import app.lumaia.core.geometry.PreviewFit
import app.lumaia.core.geometry.PxRect
import kotlinx.coroutines.delay

@Immutable
class HudActions(
    val record: () -> Unit = {},
    val photo: () -> Unit = {},
    val switchLens: () -> Unit = {},
    val zoomIn: () -> Unit = {},
    val zoomOut: () -> Unit = {},
    val zoomReset: () -> Unit = {},
    val estop: () -> Unit = {},
    val panel: (HudPanel?) -> Unit = {},
    val grid: () -> Unit = {},
    /** Tap on the image, normalised 0..1 in the image as shown on screen. */
    val tapImage: (Float, Float) -> Unit = { _, _ -> },
    val toggleScale: () -> Unit = {},
)

/** Safe-area insets (display cutout, system bars) in dp. */
data class HudInsets(val left: Dp = 0.dp, val top: Dp = 0.dp, val right: Dp = 0.dp, val bottom: Dp = 0.dp)

private object L {
    val edge = 6.dp; val gap = 6.dp
    val bar = 30.dp
    val leftW = 46.dp; val rightW = 72.dp
    val statusRow = 26.dp; val toolsRow = 50.dp; val infoRow = 28.dp; val controlsRow = 84.dp
}

/**
 * The camera screen: preview + status bars + toolbars + panels. Stateless – everything comes from [s] and
 * goes out through [a]; the preview itself and the system-bound panels are slots.
 */
@Composable
fun CameraHud(
    s: HudState,
    a: HudActions,
    insets: HudInsets,
    preview: @Composable (PxRect) -> Unit,
    panelContent: @Composable (HudPanel) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize().background(HudColors.Bg)) {
        val density = LocalDensity.current
        val w = maxWidth; val h = maxHeight
        val landscape = w >= h

        // ---- region reserved for the image (dp), then the frame placed inside it without distortion
        val region: DpBox = if (landscape) DpBox(
            insets.left + L.edge + L.leftW + L.gap, insets.top,
            w - insets.right - L.edge - L.rightW - L.gap, h - insets.bottom,
        ) else {
            val top = insets.top + 4.dp + L.statusRow * 2 + L.toolsRow + 4.dp
            val bottom = h - insets.bottom - 4.dp - 2 * L.infoRow - L.controlsRow
            DpBox(insets.left, top, w - insets.right, bottom)
        }
        val image: PxRect = with(density) {
            val rw = region.width.roundToPx(); val rh = region.height.roundToPx()
            val fw = if (s.frameW > 0) s.frameW else if (landscape) 16 else 9
            val fh = if (s.frameH > 0) s.frameH else if (landscape) 9 else 16
            val r = PreviewFit.place(rw, rh, fw, fh, s.scaleMode)
            PxRect(region.left.roundToPx() + r.left, region.top.roundToPx() + r.top, r.width, r.height)
        }

        preview(image)
        TapLayer(image, a)
        if (s.grid) GridOverlay(image)
        if (!s.cameraActive) {
            val msg = s.cameraError?.let { stringResource(R.string.camera_error, it) } ?: stringResource(R.string.camera_starting)
            Box(Modifier.offset(region.left, region.top).size(region.width, region.height), contentAlignment = Alignment.Center) {
                Text(msg, color = HudColors.Label, style = HudType.body, textAlign = TextAlign.Center, modifier = Modifier.padding(24.dp).probe("camera.status"))
            }
        }

        if (landscape) LandscapeChrome(s, a, insets, w, h, region) else PortraitChrome(s, a, insets, w, h, region)

        val warnTop = if (landscape) insets.top + L.bar else region.top
        val warnBottom = if (landscape) h - insets.bottom - L.bar else region.bottom
        if (s.panel == null) Warnings(s, Modifier.offset(region.left, warnTop).size(region.width, (warnBottom - warnTop).coerceAtLeast(0.dp)))

        // ---- panels
        val panel = s.panel
        if (panel == HudPanel.PAIR) {
            Box(Modifier.fillMaxSize().background(Color(0xC7000000)).clickable { a.panel(null) })
            val cw = if (landscape) minOf(w - insets.left - insets.right - 32.dp, 800.dp) else w - insets.left - insets.right - 20.dp
            val ch = if (landscape) h - insets.top - insets.bottom - 20.dp else minOf(h - insets.top - insets.bottom - 40.dp, 820.dp)
            Box(Modifier.offset(insets.left + (w - insets.left - insets.right - cw) / 2, insets.top + (h - insets.top - insets.bottom - ch) / 2).size(cw, ch)) {
                PanelFrame(stringResource(R.string.pair_title), HudIcons.Qr, stringResource(R.string.btn_close), { a.panel(null) }, Modifier.fillMaxSize()) {
                    panelContent(panel)
                }
            }
        } else if (panel != null) {
            val (px, py, pw, ph) = if (landscape) {
                val x = insets.left + L.edge + L.leftW + L.gap
                val y = insets.top + L.bar + L.gap
                listOf(x, y, minOf(360.dp, w - x - insets.right - L.edge - L.rightW - L.gap), h - insets.top - insets.bottom - 2 * L.bar - 2 * L.gap)
            } else listOf(insets.left + 8.dp, region.top + 4.dp, w - insets.left - insets.right - 16.dp, region.height - 8.dp)
            val (title, icon) = when (panel) {
                HudPanel.GIMBAL -> stringResource(R.string.gimbal_title) to HudIcons.Gimbal
                HudPanel.FOCUS -> stringResource(R.string.hud_focus) to HudIcons.Focus
                HudPanel.EXPOSURE -> stringResource(R.string.hud_exposure) to HudIcons.Exposure
                else -> stringResource(R.string.set_title) to HudIcons.Settings
            }
            PanelFrame(title, icon, stringResource(R.string.btn_close), { a.panel(null) }, Modifier.offset(px, py).size(pw, ph)) {
                Box(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) { panelContent(panel) }
            }
        }
    }
}

data class DpBox(val left: Dp, val top: Dp, val right: Dp, val bottom: Dp) {
    val width: Dp get() = right - left
    val height: Dp get() = bottom - top
}

// ------------------------------------------------------------------ landscape

@Composable
private fun LandscapeChrome(s: HudState, a: HudActions, ins: HudInsets, w: Dp, h: Dp, region: DpBox) {
    // bars: full-bleed strips, content inside the safe area
    Box(Modifier.fillMaxWidth().height(ins.top + L.bar).background(HudColors.Bar))
    Box(Modifier.offset(y = h - ins.bottom - L.bar).fillMaxWidth().height(ins.bottom + L.bar).background(HudColors.Bar))
    PriorityRow(Modifier.offset(ins.left + L.edge + 4.dp, ins.top).width(w - ins.left - ins.right - 2 * L.edge - 8.dp).height(L.bar)) { TopItems(s, a) }
    PriorityRow(Modifier.offset(ins.left + L.edge + 4.dp, h - ins.bottom - L.bar).width(w - ins.left - ins.right - 2 * L.edge - 8.dp).height(L.bar)) { BottomItems(s) }

    // left tools
    val top = ins.top + L.bar + L.gap
    val avail = h - ins.top - ins.bottom - 2 * L.bar - 2 * L.gap
    val tools = toolList(s, a)
    val btn = ((avail - 6.dp * (tools.size - 1)) / tools.size).coerceIn(32.dp, 44.dp)
    Column(Modifier.offset(ins.left + L.edge, top).width(L.leftW).height(avail), verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally) {
        tools.forEach { it(btn) }
    }

    // right: zoom, photo, record, switch
    val need = 34.dp * 2 + 26.dp + 10.dp + 44.dp * 2 + 64.dp + 30.dp
    val k = (avail / need).coerceIn(0.72f, 1f)
    Column(Modifier.offset(w - ins.right - L.edge - L.rightW, top).width(L.rightW).height(avail),
        verticalArrangement = Arrangement.spacedBy(10.dp * k, Alignment.CenterVertically), horizontalAlignment = Alignment.CenterHorizontally) {
        ZoomGroup(Fmt.zoom(s.zoom), vertical = true, onIn = a.zoomIn, onOut = a.zoomOut, onReset = a.zoomReset, enabled = s.canZoom,
            descIn = stringResource(R.string.hud_zoom_in), descOut = stringResource(R.string.hud_zoom_out), descReset = stringResource(R.string.hud_zoom_reset), button = 34.dp * k)
        ToolButton(HudIcons.Photo, stringResource(R.string.btn_photo), a.photo, "photo", size = 44.dp * k)
        RecordButton(s.recording, stringResource(if (s.recording) R.string.hud_record_stop else R.string.hud_record_start), a.record, size = 64.dp * k)
        ToolButton(HudIcons.SwitchCamera, stringResource(R.string.hud_switch_lens), a.switchLens, "lens", size = 44.dp * k, enabled = s.canSwitchLens)
    }
}

// ------------------------------------------------------------------ portrait

@Composable
private fun PortraitChrome(s: HudState, a: HudActions, ins: HudInsets, w: Dp, h: Dp, region: DpBox) {
    val innerW = w - ins.left - ins.right - 2 * L.edge - 8.dp
    Box(Modifier.fillMaxWidth().height(region.top).background(HudColors.BarSolid))
    Box(Modifier.offset(y = region.bottom).fillMaxWidth().height(h - region.bottom).background(HudColors.BarSolid))
    val x = ins.left + L.edge + 4.dp
    var y = ins.top + 4.dp
    PriorityRow(Modifier.offset(x, y).width(innerW).height(L.statusRow), gap = 12.dp) { TopItems(s, a, part = 1) }
    y += L.statusRow
    PriorityRow(Modifier.offset(x, y).width(innerW).height(L.statusRow), gap = 12.dp) { TopItems(s, a, part = 2) }
    y += L.statusRow
    val tools = toolList(s, a)
    Row(Modifier.offset(ins.left + L.edge, y).width(w - ins.left - ins.right - 2 * L.edge).height(L.toolsRow),
        horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) { tools.forEach { it(42.dp) } }

    PriorityRow(Modifier.offset(x, region.bottom + 2.dp).width(innerW).height(L.infoRow), gap = 12.dp) { BottomItems(s, part = 1) }
    PriorityRow(Modifier.offset(x, region.bottom + 2.dp + L.infoRow).width(innerW).height(L.infoRow), gap = 12.dp) { BottomItems(s, part = 2) }
    Row(Modifier.offset(ins.left + L.edge, region.bottom + 2.dp + 2 * L.infoRow).width(w - ins.left - ins.right - 2 * L.edge).height(L.controlsRow),
        horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
        ZoomGroup(Fmt.zoom(s.zoom), vertical = false, onIn = a.zoomIn, onOut = a.zoomOut, onReset = a.zoomReset, enabled = s.canZoom,
            descIn = stringResource(R.string.hud_zoom_in), descOut = stringResource(R.string.hud_zoom_out), descReset = stringResource(R.string.hud_zoom_reset), button = 34.dp)
        ToolButton(HudIcons.Photo, stringResource(R.string.btn_photo), a.photo, "photo", size = 44.dp)
        RecordButton(s.recording, stringResource(if (s.recording) R.string.hud_record_stop else R.string.hud_record_start), a.record, size = 68.dp)
        ToolButton(HudIcons.SwitchCamera, stringResource(R.string.hud_switch_lens), a.switchLens, "lens", size = 44.dp, enabled = s.canSwitchLens)
    }
}

// ------------------------------------------------------------------ shared pieces

/** Left toolbar (landscape) / tools row (portrait). The gimbal STOP appears first while a gimbal is linked. */
@Composable
private fun toolList(s: HudState, a: HudActions): List<@Composable (Dp) -> Unit> {
    val stop = stringResource(R.string.hud_estop)
    val gimbal = stringResource(R.string.btn_gimbal); val focus = stringResource(R.string.hud_focus)
    val exposure = stringResource(R.string.hud_exposure); val grid = stringResource(R.string.hud_grid); val settings = stringResource(R.string.btn_settings)
    fun toggle(p: HudPanel) = a.panel(if (s.panel == p) null else p)
    val list = mutableListOf<@Composable (Dp) -> Unit>()
    list.run {
        if (s.gimbalConnected) add { size -> ToolButton(HudIcons.Stop, stop, a.estop, "estop", size = size, tint = HudColors.Rec, frame = HudColors.Rec) }
        add { size ->
            val badge = when (s.gimbalLink) { "connected" -> if (s.gimbalEstop) HudColors.Rec else if (s.gimbalArmed) HudColors.Ok else HudColors.Warn
                "connecting", "scanning" -> HudColors.Warn; "fault" -> HudColors.Bad; else -> null }
            ToolButton(HudIcons.Gimbal, gimbal, { toggle(HudPanel.GIMBAL) }, "tool.gimbal", size = size, active = s.panel == HudPanel.GIMBAL, badge = badge)
        }
        add { size -> ToolButton(HudIcons.Focus, focus, { toggle(HudPanel.FOCUS) }, "tool.focus", size = size, active = s.panel == HudPanel.FOCUS) }
        add { size -> ToolButton(HudIcons.Exposure, exposure, { toggle(HudPanel.EXPOSURE) }, "tool.exposure", size = size, active = s.panel == HudPanel.EXPOSURE) }
        add { size -> ToolButton(HudIcons.Grid, grid, a.grid, "tool.grid", size = size, active = s.grid) }
        add { size -> ToolButton(HudIcons.Settings, settings, { toggle(HudPanel.SETTINGS) }, "tool.settings", size = size, active = s.panel == HudPanel.SETTINGS) }
    }
    return list
}

/** Status items. [part]: 0 = all (landscape), 1 = camera values, 2 = device/network (portrait rows). */
@Composable
private fun TopItems(s: HudState, a: HudActions, part: Int = 0) {
    if (part != 2) {
        Stat(null, "${s.resolution} ${s.fps}p", "top.res", Modifier.slot(0))
        Stat("ISO", s.iso?.toString() ?: "–", "top.iso", Modifier.slot(1), valueColor = if (s.isoManual) HudColors.Accent else HudColors.Text)
        Stat(null, s.shutter ?: "–", "top.shutter", Modifier.slot(1), valueColor = if (s.shutterManual) HudColors.Accent else HudColors.Text)
        Stat(null, s.wb, "top.wb", Modifier.slot(2), valueColor = if (s.wb != "AWB") HudColors.Accent else HudColors.Text)
        Stat(null, s.focus, "top.focus", Modifier.slot(3), valueColor = if (s.focus != "AF") HudColors.Accent else HudColors.Text)
    }
    if (part != 1) {
        val endGroup = part == 0
        val net = s.ip?.let { if (s.port == 80) it else "$it:${s.port}" } ?: stringResource(R.string.hud_no_network)
        Stat(null, net, "top.net", Modifier.slot(if (part == 2) 0 else 2, end = endGroup), icon = if (s.ip != null) HudIcons.Wifi else HudIcons.NoNetwork,
            iconTint = when { s.ip == null -> HudColors.Bad; s.netWeak -> HudColors.Warn; else -> HudColors.Ok },
            valueColor = if (s.ip == null) HudColors.Bad else HudColors.Text)
        s.tempC?.let { t ->
            Stat(null, "%.0f°".format(t), "top.temp", Modifier.slot(3, end = true), icon = HudIcons.Thermometer,
                iconTint = if (s.thermal >= 3) HudColors.Bad else if (s.thermal >= 2) HudColors.Warn else HudColors.Label,
                valueColor = if (s.thermal >= 3) HudColors.Bad else if (s.thermal >= 2) HudColors.Warn else HudColors.Text)
        }
        Row(Modifier.slot(1, end = true).probe("top.battery"), verticalAlignment = Alignment.CenterVertically) {
            BatteryGlyph(s.batteryPct, s.charging); Spacer(Modifier.width(5.dp))
            HudText(s.batteryPct?.let { "$it%" } ?: "–", HudType.value, if ((s.batteryPct ?: 100) < 15 && !s.charging) HudColors.Bad else HudColors.Text, id = "top.battery.value")
        }
        QrChip(stringResource(R.string.hud_pair), { a.panel(if (s.panel == HudPanel.PAIR) null else HudPanel.PAIR) }, Modifier.slot(0, end = true))
    }
}

@Composable
private fun QrChip(label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(7.dp)
    Row(modifier.probe("qr", clickable = true).height(24.dp).clip(shape).background(HudColors.ButtonActive).border(1.dp, HudColors.Accent.copy(alpha = 0.5f), shape)
        .clickable(onClickLabel = label, onClick = onClick).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(HudIcons.Qr, null, tint = HudColors.Accent, modifier = Modifier.size(15.dp))
        Spacer(Modifier.width(5.dp))
        HudText(label, HudType.value, HudColors.Accent, id = "qr.label")
    }
}

/** Bottom bar. [part]: 0 = all (landscape), 1 = recording/storage/audio, 2 = controllers/format (portrait rows). */
@Composable
private fun BottomItems(s: HudState, part: Int = 0) {
    if (part != 2) {
        Row(Modifier.slot(0).probe("bottom.tc"), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).background(if (s.recording) HudColors.Rec else HudColors.Dim, CircleShape))
            Spacer(Modifier.width(6.dp))
            if (s.recording) { HudText("REC", HudType.value, HudColors.Rec, id = "bottom.rec"); Spacer(Modifier.width(6.dp)) }
            HudText(Fmt.timecode(s.recordMs), HudType.value, if (s.recording) HudColors.Rec else HudColors.Text, id = "bottom.tc.value")
        }
        val left = s.minutesLeft
        val storage = when { left == null -> "–"; left >= 60 -> stringResource(R.string.hud_storage_h, left / 60, left % 60); else -> stringResource(R.string.hud_storage_m, left) }
        Stat(null, storage, "bottom.storage", Modifier.slot(1), icon = HudIcons.Storage, valueColor = if ((left ?: 999) < 10) HudColors.Bad else HudColors.Text)
        Row(Modifier.slot(2, end = part == 1), verticalAlignment = Alignment.CenterVertically) {
            Icon(HudIcons.Mic, null, tint = if (s.audioRunning) HudColors.Label else HudColors.Dim, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(5.dp))
            AudioMeters(s.audioPeaksDb, s.audioRunning)
        }
    }
    if (part != 1) {
        val max = if (part == 0) 28 else 20
        val who = s.controller?.let { if (it.length > max) it.take(max - 1) + "…" else it }
        Stat(null, if (who != null) "${s.clients} · $who" else s.clients.toString(), "bottom.clients", Modifier.slot(if (part == 2) 0 else 1, end = part == 0), icon = HudIcons.Devices,
            iconTint = if (s.controller != null) HudColors.Accent else HudColors.Label)
        Stat(null, s.format, "bottom.format", Modifier.slot(if (part == 2) 1 else 3, end = true), valueColor = HudColors.Label)
    }
}

@Composable
private fun Warnings(s: HudState, modifier: Modifier) {
    val msgs = s.warnings.mapNotNull { code ->
        when (code) {
            "band_24ghz" -> stringResource(R.string.warn_band_24ghz)
            "weak_signal" -> stringResource(R.string.warn_weak_signal)
            "no_network" -> stringResource(R.string.warn_no_network)
            "thermal" -> stringResource(R.string.warn_thermal)
            "thermal_critical" -> stringResource(R.string.warn_thermal_critical)
            "storage" -> stringResource(R.string.warn_storage, s.minutesLeft ?: 0)
            "no_clients" -> stringResource(R.string.warn_no_clients)
            "no_back_camera" -> stringResource(R.string.warn_no_back_camera)
            else -> null
        }
    } + listOfNotNull(s.gimbalFault?.let { stringResource(R.string.gimbal_fault, it) }, s.streamError?.let { stringResource(R.string.stream_unavailable, it) })
    if (msgs.isEmpty()) return
    Box(modifier.padding(8.dp), contentAlignment = Alignment.BottomCenter) {
        Column(Modifier.widthIn(max = 560.dp), verticalArrangement = Arrangement.spacedBy(4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            msgs.take(2).forEachIndexed { i, m ->
                Text(m, color = HudColors.Warn, style = HudType.body.copy(fontSize = 12.sp), maxLines = 2, textAlign = TextAlign.Center,
                    modifier = Modifier.probe("warn.$i").background(Color(0xD9000000), RoundedCornerShape(7.dp)).padding(horizontal = 10.dp, vertical = 5.dp))
            }
        }
    }
}

@Composable
private fun TapLayer(image: PxRect, a: HudActions) {
    var mark by remember { mutableStateOf<Offset?>(null) }
    LaunchedEffect(mark) { if (mark != null) { delay(1300); mark = null } }
    Box(Modifier.fillMaxSize().pointerInput(image) {
        detectTapGestures(
            onDoubleTap = { a.toggleScale() },
            onTap = { p ->
                if (image.width > 0 && p.x >= image.left && p.x <= image.right && p.y >= image.top && p.y <= image.bottom) {
                    mark = p
                    a.tapImage((p.x - image.left) / image.width, (p.y - image.top) / image.height)
                }
            })
    })
    mark?.let { m ->
        Canvas(Modifier.fillMaxSize()) {
            val s = 64.dp.toPx()
            drawRect(HudColors.Warn, topLeft = Offset(m.x - s / 2, m.y - s / 2), size = Size(s, s), style = Stroke(1.5.dp.toPx()))
        }
    }
}

@Composable
private fun GridOverlay(r: PxRect) {
    Canvas(Modifier.fillMaxSize().probe("grid")) {
        val c = Color(0x66FFFFFF); val sw = 1f
        val l = maxOf(0, r.left).toFloat(); val t = maxOf(0, r.top).toFloat()
        val rr = minOf(size.width.toInt(), r.right).toFloat(); val b = minOf(size.height.toInt(), r.bottom).toFloat()
        for (i in 1..2) {
            val x = r.left + r.width * i / 3f; val y = r.top + r.height * i / 3f
            drawLine(c, Offset(x, t), Offset(x, b), sw); drawLine(c, Offset(l, y), Offset(rr, y), sw)
        }
        val cx = r.left + r.width / 2f; val cy = r.top + r.height / 2f; val k = 9.dp.toPx()
        drawLine(c, Offset(cx - k, cy), Offset(cx + k, cy), sw); drawLine(c, Offset(cx, cy - k), Offset(cx, cy + k), sw)
    }
}

