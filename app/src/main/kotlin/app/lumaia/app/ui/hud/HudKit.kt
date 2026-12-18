package app.lumaia.app.ui.hud

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.max

/** Matte, cinema-monitor style palette for the camera screen. */
object HudColors {
    val Bg = Color(0xFF000000)
    val Bar = Color(0xB8070708)
    val BarSolid = Color(0xFF070708)
    val Button = Color(0xCC141416)
    val ButtonActive = Color(0x332E9BFF)
    val Panel = Color(0xF20C0C0E)
    val Line = Color(0x1FFFFFFF)
    val LineStrong = Color(0x40FFFFFF)
    val Text = Color(0xFFEDEDEF)
    val Label = Color(0xFF8C8C93)
    val Dim = Color(0xFF4C4C52)
    val Accent = Color(0xFF2E9BFF)
    val Rec = Color(0xFFFF2D20)
    val Ok = Color(0xFF34D058)
    val Warn = Color(0xFFFFB020)
    val Bad = Color(0xFFFF453A)
}

/** Compact, tabular-figure type for values that change every frame. */
object HudType {
    val value = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 12.sp, fontFeatureSettings = "tnum", letterSpacing = 0.2.sp)
    val label = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, fontSize = 9.5.sp, letterSpacing = 0.8.sp)
    val title = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 12.sp, letterSpacing = 1.2.sp)
    val body = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 13.sp, lineHeight = 17.sp)
    val mono = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, fontFeatureSettings = "tnum")
}

// ------------------------------------------------------------------ test probe

/**
 * Records where every control ended up and whether any single-line text overflowed. Null (no-op) in the
 * app; the UI tests install one to check every configuration for off-screen, overlapping or cut text.
 */
class HudProbe {
    data class Item(val id: String, val bounds: Rect, val clickable: Boolean)
    val items = LinkedHashMap<String, Item>()
    val overflow = LinkedHashSet<String>()
}

val LocalHudProbe = staticCompositionLocalOf<HudProbe?> { null }

fun Modifier.probe(id: String, clickable: Boolean = false): Modifier = composed {
    val p = LocalHudProbe.current
    if (p == null) this else onGloballyPositioned { c ->
        val pos = c.positionInRoot()
        p.items[id] = HudProbe.Item(id, Rect(pos, Size(c.size.width.toFloat(), c.size.height.toFloat())), clickable)
    }
}

/** Single-line text that never wraps; overflow is reported to the probe (and is a test failure). */
@Composable
fun HudText(text: String, style: TextStyle, color: Color, modifier: Modifier = Modifier, id: String? = null, size: TextUnit = TextUnit.Unspecified) {
    val probe = LocalHudProbe.current
    Text(text, modifier = modifier, color = color, style = style, fontSize = size, maxLines = 1, softWrap = false, overflow = TextOverflow.Clip,
        onTextLayout = { if (it.hasVisualOverflow && probe != null) probe.overflow += (id ?: text) })
}

// ------------------------------------------------------------------ priority row

/** Marks a child of [PriorityRow]: lower [priority] = more important; [end] = right-aligned group. */
data class Slot(val priority: Int, val end: Boolean = false)

/**
 * A single row that never overlaps or truncates: children are measured at their natural width and the
 * least important ones are left out when the row is too narrow (e.g. portrait, big font, display zoom).
 */
@Composable
fun PriorityRow(modifier: Modifier = Modifier, gap: Dp = 14.dp, content: @Composable () -> Unit) {
    Layout(content, modifier) { measurables, constraints ->
        val gapPx = gap.roundToPx()
        val loose = constraints.copy(minWidth = 0, maxWidth = androidx.compose.ui.unit.Constraints.Infinity, minHeight = 0)
        val placeables = measurables.map { it.measure(loose) }
        val slots = measurables.map { (it.layoutId as? Slot) ?: Slot(5) }
        val order = slots.indices.sortedBy { slots[it].priority }
        val chosen = HashSet<Int>()
        var used = 0
        for (i in order) {
            val w = placeables[i].width + if (chosen.isEmpty()) 0 else gapPx
            if (used + w <= constraints.maxWidth) { chosen += i; used += w }
        }
        val height = if (constraints.hasBoundedHeight) constraints.maxHeight else placeables.maxOfOrNull { it.height } ?: 0
        layout(constraints.maxWidth, height) {
            var x = 0
            for (i in slots.indices) if (i in chosen && !slots[i].end) {
                placeables[i].place(x, (height - placeables[i].height) / 2); x += placeables[i].width + gapPx
            }
            var r = constraints.maxWidth
            for (i in slots.indices.reversed()) if (i in chosen && slots[i].end) {
                r -= placeables[i].width; placeables[i].place(r, (height - placeables[i].height) / 2); r -= gapPx
            }
        }
    }
}

fun Modifier.slot(priority: Int, end: Boolean = false) = layoutId(Slot(priority, end))

// ------------------------------------------------------------------ controls

@Composable
fun ToolButton(
    icon: ImageVector, desc: String, onClick: () -> Unit, id: String, modifier: Modifier = Modifier, size: Dp = 44.dp,
    active: Boolean = false, enabled: Boolean = true, tint: Color = HudColors.Text, badge: Color? = null, frame: Color? = null,
) {
    val shape = RoundedCornerShape(size * 0.24f)
    Box(
        modifier.probe(id, clickable = true).size(size).clip(shape)
            .background(if (active) HudColors.ButtonActive else HudColors.Button)
            .border(1.dp, frame ?: if (active) HudColors.Accent else HudColors.Line, shape)
            .clickable(enabled = enabled, role = Role.Button, onClickLabel = desc, onClick = onClick)
            .semantics { contentDescription = desc },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, null, tint = if (!enabled) HudColors.Dim else if (active) HudColors.Accent else tint, modifier = Modifier.size(size * 0.5f))
        if (badge != null) Box(Modifier.align(Alignment.TopEnd).padding(size * 0.12f).size(7.dp).background(badge, CircleShape).border(1.dp, HudColors.BarSolid, CircleShape))
    }
}

/** Cinema-style record button: white ring, red disc; a red rounded square while recording. */
@Composable
fun RecordButton(recording: Boolean, desc: String, onClick: () -> Unit, size: Dp = 64.dp, modifier: Modifier = Modifier) {
    Box(
        modifier.probe("rec", clickable = true).size(size).clip(CircleShape)
            .clickable(role = Role.Button, onClickLabel = desc, onClick = onClick).semantics { contentDescription = desc },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(size)) {
            val ring = 3.dp.toPx()
            drawCircle(Color(0x66000000), radius = this.size.minDimension / 2)
            drawCircle(if (recording) HudColors.Rec else Color.White, radius = this.size.minDimension / 2 - ring / 2, style = Stroke(ring))
            if (recording) {
                val s = this.size.minDimension * 0.36f
                drawRoundRect(HudColors.Rec, topLeft = Offset(center.x - s / 2, center.y - s / 2), size = Size(s, s), cornerRadius = CornerRadius(s * 0.18f))
            } else drawCircle(HudColors.Rec, radius = this.size.minDimension / 2 - ring - 3.dp.toPx())
        }
    }
}

@Composable
fun ZoomGroup(zoom: String, vertical: Boolean, onIn: () -> Unit, onOut: () -> Unit, onReset: () -> Unit, enabled: Boolean,
              descIn: String, descOut: String, descReset: String, button: Dp = 36.dp) {
    val label: @Composable () -> Unit = {
        Box(Modifier.probe("zoom.value", clickable = true).width(button + 8.dp).height(if (vertical) 26.dp else button).clip(RoundedCornerShape(6.dp))
            .clickable(enabled = enabled, role = Role.Button, onClickLabel = descReset, onClick = onReset).semantics { contentDescription = descReset },
            contentAlignment = Alignment.Center) {
            HudText(zoom, HudType.value, if (enabled) HudColors.Text else HudColors.Dim, id = "zoom.value")
        }
    }
    val shape = RoundedCornerShape(12.dp)
    val mod = Modifier.background(HudColors.Button, shape).border(1.dp, HudColors.Line, shape).padding(3.dp)
    if (vertical) Column(mod, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        BareIconButton(HudIcons.Plus, descIn, onIn, "zoom.in", button, enabled); label(); BareIconButton(HudIcons.Minus, descOut, onOut, "zoom.out", button, enabled)
    } else Row(mod, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        BareIconButton(HudIcons.Minus, descOut, onOut, "zoom.out", button, enabled); label(); BareIconButton(HudIcons.Plus, descIn, onIn, "zoom.in", button, enabled)
    }
}

@Composable
fun BareIconButton(icon: ImageVector, desc: String, onClick: () -> Unit, id: String, size: Dp, enabled: Boolean = true, tint: Color = HudColors.Text) {
    Box(Modifier.probe(id, clickable = true).size(size).clip(RoundedCornerShape(8.dp))
        .clickable(enabled = enabled, role = Role.Button, onClickLabel = desc, onClick = onClick).semantics { contentDescription = desc },
        contentAlignment = Alignment.Center) {
        Icon(icon, null, tint = if (enabled) tint else HudColors.Dim, modifier = Modifier.size(size * 0.52f))
    }
}

/** Label + value pair used in the status bars ("ISO 100"). Manual values are shown brighter. */
@Composable
fun Stat(label: String?, value: String, id: String, modifier: Modifier = Modifier, valueColor: Color = HudColors.Text, icon: ImageVector? = null, iconTint: Color = HudColors.Label) {
    Row(modifier.probe(id), verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) { Icon(icon, null, tint = iconTint, modifier = Modifier.size(14.dp)); Spacer(Modifier.width(4.dp)) }
        if (label != null) { HudText(label, HudType.label, HudColors.Label, id = "$id.label"); Spacer(Modifier.width(4.dp)) }
        HudText(value, HudType.value, valueColor, id = "$id.value")
    }
}

@Composable
fun BatteryGlyph(pct: Int?, charging: Boolean, modifier: Modifier = Modifier) {
    val color = when { pct == null -> HudColors.Label; charging -> HudColors.Ok; pct < 15 -> HudColors.Bad; pct < 30 -> HudColors.Warn; else -> HudColors.Text }
    Canvas(modifier.size(width = 22.dp, height = 11.dp)) {
        val sw = 1.2.dp.toPx(); val nub = 2.dp.toPx()
        val body = Size(size.width - nub - sw, size.height - sw)
        drawRoundRect(color, topLeft = Offset(sw / 2, sw / 2), size = body, cornerRadius = CornerRadius(2.5.dp.toPx()), style = Stroke(sw))
        drawRoundRect(color, topLeft = Offset(size.width - nub, size.height * 0.3f), size = Size(nub, size.height * 0.4f), cornerRadius = CornerRadius(1.dp.toPx()))
        val inset = 2.2.dp.toPx(); val frac = ((pct ?: 0) / 100f).coerceIn(0f, 1f)
        drawRoundRect(color, topLeft = Offset(inset, inset), size = Size((body.width - 2 * inset + sw) * frac, body.height - 2 * inset + sw), cornerRadius = CornerRadius(1.2.dp.toPx()))
    }
}

/** Two-channel peak meter (−60…0 dBFS) with yellow from −18 dB and red from −6 dB. */
@Composable
fun AudioMeters(peaksDb: List<Float>, running: Boolean, modifier: Modifier = Modifier, width: Dp = 64.dp) {
    val ch = if (peaksDb.isEmpty()) listOf(Float.NaN, Float.NaN) else if (peaksDb.size == 1) listOf(peaksDb[0], peaksDb[0]) else peaksDb.take(2)
    Canvas(modifier.probe("audio").size(width = width, height = 11.dp)) {
        val barH = 3.5.dp.toPx(); val gap = size.height - 2 * barH
        ch.forEachIndexed { i, db ->
            val y = i * (barH + gap)
            drawRoundRect(Color(0x33FFFFFF), topLeft = Offset(0f, y), size = Size(size.width, barH), cornerRadius = CornerRadius(barH / 2))
            if (!running) return@forEachIndexed
            val v = Fmt.meter(db)
            val yellow = Fmt.meter(-18f) * size.width; val red = Fmt.meter(-6f) * size.width; val x = v * size.width
            drawRect(HudColors.Ok, topLeft = Offset(0f, y), size = Size(minOf(x, yellow), barH))
            if (x > yellow) drawRect(HudColors.Warn, topLeft = Offset(yellow, y), size = Size(minOf(x, red) - yellow, barH))
            if (x > red) drawRect(HudColors.Rec, topLeft = Offset(red, y), size = Size(x - red, barH))
        }
    }
}

// ------------------------------------------------------------------ panels

@Composable
fun PanelFrame(title: String, icon: ImageVector, closeDesc: String, onClose: () -> Unit, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Column(modifier.probe("panel").clip(shape).background(HudColors.Panel).border(1.dp, HudColors.Line, shape)
        .clickable(enabled = false, onClick = {})) {
        Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = HudColors.Accent, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
            HudText(title.uppercase(), HudType.title, HudColors.Text, Modifier.weight(1f), id = "panel.title")
            BareIconButton(HudIcons.Close, closeDesc, onClose, "panel.close", 36.dp)
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(HudColors.Line))
        content()
    }
}

/**
 * Segmented control (matte). With more options than [perRow] it continues on further rows, so labels
 * keep their full width; a label that still does not fit is reported to the test probe.
 */
@Composable
fun Seg(options: List<Pair<String, String>>, selected: String?, onSelect: (String) -> Unit, id: String, enabled: (String) -> Boolean = { true }, perRow: Int = 4) {
    val probe = LocalHudProbe.current
    val shape = RoundedCornerShape(9.dp)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        options.chunked(perRow.coerceAtLeast(1)).forEach { row ->
            Row(Modifier.fillMaxWidth().clip(shape).border(1.dp, HudColors.Line, shape).background(HudColors.Button), verticalAlignment = Alignment.CenterVertically) {
                row.forEachIndexed { i, (value, label) ->
                    val on = value == selected; val en = enabled(value)
                    Box(Modifier.weight(1f).probe("$id.$value", clickable = true).background(if (on) HudColors.ButtonActive else Color.Transparent)
                        .clickable(enabled = en, role = Role.Button) { onSelect(value) }.padding(vertical = 9.dp, horizontal = 4.dp),
                        contentAlignment = Alignment.Center) {
                        Text(label, color = if (!en) HudColors.Dim else if (on) HudColors.Accent else HudColors.Text, style = HudType.body.copy(fontSize = 12.sp, fontWeight = FontWeight.Medium),
                            maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
                            onTextLayout = { if (it.hasVisualOverflow && probe != null) probe.overflow += "$id.$value" })
                    }
                    if (i < row.lastIndex) Box(Modifier.width(1.dp).height(34.dp).background(HudColors.Line))
                }
            }
        }
    }
}

@Composable
fun HudSlider(value: Float, onChange: (Float) -> Unit, range: ClosedFloatingPointRange<Float>, onDone: () -> Unit = {}, enabled: Boolean = true, id: String) {
    Slider(value.coerceIn(range.start, range.endInclusive), onChange, Modifier.probe(id, clickable = true).fillMaxWidth(), enabled = enabled, valueRange = range,
        onValueChangeFinished = onDone,
        colors = SliderDefaults.colors(thumbColor = HudColors.Text, activeTrackColor = HudColors.Accent, inactiveTrackColor = Color(0x33FFFFFF),
            activeTickColor = Color.Transparent, inactiveTickColor = Color.Transparent))
}

@Composable
fun PanelLabel(text: String, modifier: Modifier = Modifier) =
    Text(text.uppercase(), modifier, color = HudColors.Label, style = HudType.label)

@Composable
fun PanelNote(text: String, color: Color = HudColors.Label) = Text(text, color = color, style = HudType.body.copy(fontSize = 12.sp))

fun maxDp(a: Dp, b: Dp): Dp = Dp(max(a.value, b.value))
