package app.lumaia.app.ui.hud

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Line icons drawn for Lumaia on a 24-unit grid (1.7-unit strokes, round caps), tinted by the caller.
 * Own drawings – no icon font or extended icon library in the APK.
 */
object HudIcons {
    private class Spec { val strokes = ArrayList<PathBuilder.() -> Unit>(); val fills = ArrayList<PathBuilder.() -> Unit>() }

    private fun icon(name: String, build: Spec.() -> Unit): ImageVector {
        val spec = Spec().apply(build)
        val b = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
        spec.strokes.forEach { p ->
            b.path(stroke = SolidColor(Color.White), strokeLineWidth = 1.7f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round, pathBuilder = p)
        }
        spec.fills.forEach { p -> b.path(fill = SolidColor(Color.White), pathBuilder = p) }
        return b.build()
    }

    private fun Spec.stroke(p: PathBuilder.() -> Unit) { strokes += p }
    private fun Spec.fill(p: PathBuilder.() -> Unit) { fills += p }

    private fun PathBuilder.line(x1: Float, y1: Float, x2: Float, y2: Float) { moveTo(x1, y1); lineTo(x2, y2) }
    private fun PathBuilder.circle(cx: Float, cy: Float, r: Float) {
        moveTo(cx - r, cy); arcTo(r, r, 0f, false, true, cx + r, cy); arcTo(r, r, 0f, false, true, cx - r, cy); close()
    }
    private fun PathBuilder.rrect(l: Float, t: Float, r: Float, b: Float, rad: Float) {
        moveTo(l + rad, t); lineTo(r - rad, t); arcTo(rad, rad, 0f, false, true, r, t + rad)
        lineTo(r, b - rad); arcTo(rad, rad, 0f, false, true, r - rad, b)
        lineTo(l + rad, b); arcTo(rad, rad, 0f, false, true, l, b - rad)
        lineTo(l, t + rad); arcTo(rad, rad, 0f, false, true, l + rad, t); close()
    }
    private fun PathBuilder.rect(l: Float, t: Float, r: Float, b: Float) { moveTo(l, t); lineTo(r, t); lineTo(r, b); lineTo(l, b); close() }

    private fun px(cx: Float, r: Float, deg: Float) = cx + r * cos(deg * PI / 180).toFloat()
    private fun py(cy: Float, r: Float, deg: Float) = cy + r * sin(deg * PI / 180).toFloat()

    /** Clockwise arc around (cx, cy) from [from]° to [to]° (screen angles, 0° = right, 90° = down) with an arrow head at the end. */
    private fun PathBuilder.arrowArc(cx: Float, cy: Float, r: Float, from: Float, to: Float, head: Float = 3f) {
        val sweep = ((to - from) % 360 + 360) % 360
        moveTo(px(cx, r, from), py(cy, r, from))
        arcTo(r, r, 0f, sweep > 180f, true, px(cx, r, to), py(cy, r, to))
        val tx = px(cx, r, to); val ty = py(cy, r, to)
        // tangent of a clockwise arc at angle a: (-sin a, cos a)
        val a = to * PI / 180
        val dx = -sin(a).toFloat(); val dy = cos(a).toFloat()
        for (s in listOf(1, -1)) {
            val ang = PI * (180 + s * 35) / 180
            val hx = (dx * cos(ang) - dy * sin(ang)).toFloat(); val hy = (dx * sin(ang) + dy * cos(ang)).toFloat()
            moveTo(tx, ty); lineTo(tx + hx * head, ty + hy * head)
        }
    }

    val Qr = icon("qr") {
        stroke { rrect(3f, 3f, 10f, 10f, 1.2f); rrect(14f, 3f, 21f, 10f, 1.2f); rrect(3f, 14f, 10f, 21f, 1.2f) }
        fill {
            rect(5.6f, 5.6f, 7.4f, 7.4f); rect(16.6f, 5.6f, 18.4f, 7.4f); rect(5.6f, 16.6f, 7.4f, 18.4f)
            rect(13.5f, 13.5f, 16f, 16f); rect(18.5f, 13.5f, 21f, 16f); rect(16f, 16f, 18.5f, 18.5f)
            rect(13.5f, 18.5f, 16f, 21f); rect(18.5f, 18.5f, 21f, 21f)
        }
    }

    val Gimbal = icon("gimbal") {
        stroke {
            rrect(3.5f, 2.5f, 20.5f, 7.5f, 1.2f)  // phone in the clamp
            line(17.5f, 7.5f, 17.5f, 11.5f); line(17.5f, 11.5f, 14.2f, 11.5f)   // arm
            circle(12f, 11.5f, 2.2f)              // motor
            line(12f, 13.7f, 12f, 15f)            // neck
            rrect(10.2f, 15f, 13.8f, 22f, 1.5f)   // handle
        }
    }

    val Focus = icon("focus") {
        stroke {
            moveTo(3f, 8f); lineTo(3f, 3f); lineTo(8f, 3f)
            moveTo(16f, 3f); lineTo(21f, 3f); lineTo(21f, 8f)
            moveTo(21f, 16f); lineTo(21f, 21f); lineTo(16f, 21f)
            moveTo(8f, 21f); lineTo(3f, 21f); lineTo(3f, 16f)
            rrect(8.5f, 8.5f, 15.5f, 15.5f, 1f)
        }
    }

    val Exposure = icon("exposure") {
        stroke {
            rrect(3f, 3f, 21f, 21f, 3f)
            line(19.5f, 4.5f, 4.5f, 19.5f)
            line(6.3f, 8.5f, 10.7f, 8.5f); line(8.5f, 6.3f, 8.5f, 10.7f)
            line(13.3f, 15.5f, 17.7f, 15.5f)
        }
    }

    val Grid = icon("grid") {
        stroke {
            rrect(3f, 3f, 21f, 21f, 2f)
            line(9f, 3.5f, 9f, 20.5f); line(15f, 3.5f, 15f, 20.5f)
            line(3.5f, 9f, 20.5f, 9f); line(3.5f, 15f, 20.5f, 15f)
        }
    }

    val Settings = icon("settings") {
        stroke {
            val teeth = 8; val outer = 9.6f; val inner = 7.3f
            for (k in 0 until teeth) {
                val a = k * 360f / teeth
                val pts = listOf(inner to a - 17f, outer to a - 9f, outer to a + 9f, inner to a + 17f)
                pts.forEachIndexed { i, (r, d) -> if (k == 0 && i == 0) moveTo(px(12f, r, d), py(12f, r, d)) else lineTo(px(12f, r, d), py(12f, r, d)) }
            }
            close()
            circle(12f, 12f, 3f)
        }
    }

    val Photo = icon("photo") {
        stroke {
            moveTo(8f, 7f); lineTo(9.6f, 4.6f); lineTo(14.4f, 4.6f); lineTo(16f, 7f)
            rrect(2.5f, 7f, 21.5f, 19.5f, 2.5f)
            circle(12f, 13.2f, 3.6f)
        }
    }

    val SwitchCamera = icon("switch_camera") {
        stroke {
            arrowArc(12f, 12f, 8f, 200f, 335f)
            arrowArc(12f, 12f, 8f, 20f, 155f)
            circle(12f, 12f, 2.2f)
        }
    }

    val Plus = icon("plus") { stroke { line(12f, 5f, 12f, 19f); line(5f, 12f, 19f, 12f) } }
    val Minus = icon("minus") { stroke { line(5f, 12f, 19f, 12f) } }

    val Wifi = icon("wifi") {
        stroke {
            for (r in listOf(4f, 8f, 12f)) { moveTo(px(12f, r, 225f), py(19.5f, r, 225f)); arcTo(r, r, 0f, false, true, px(12f, r, 315f), py(19.5f, r, 315f)) }
        }
        fill { circle(12f, 19.5f, 1.4f) }
    }

    val NoNetwork = icon("no_network") {
        stroke {
            for (r in listOf(4f, 8f, 12f)) { moveTo(px(12f, r, 225f), py(19.5f, r, 225f)); arcTo(r, r, 0f, false, true, px(12f, r, 315f), py(19.5f, r, 315f)) }
            line(4f, 4f, 20f, 20f)
        }
    }

    val Thermometer = icon("thermometer") {
        stroke {
            moveTo(10f, 14.2f); lineTo(10f, 5f); arcTo(2f, 2f, 0f, false, true, 14f, 5f); lineTo(14f, 14.2f)
            arcTo(3.8f, 3.8f, 0f, true, true, 10f, 14.2f); close()
        }
        fill { circle(12f, 17.6f, 1.6f) }
    }

    val Storage = icon("storage") {
        stroke {
            moveTo(7.5f, 2.5f); lineTo(16f, 2.5f); lineTo(19.5f, 6f); lineTo(19.5f, 21.5f); lineTo(4.5f, 21.5f); lineTo(4.5f, 5.5f); close()
            line(9f, 3.5f, 9f, 7f); line(12f, 3.5f, 12f, 7f); line(15f, 3.5f, 15f, 7f)
        }
    }

    val Devices = icon("devices") {
        stroke { rrect(7f, 2.5f, 17f, 21.5f, 2.2f); line(10.5f, 18.5f, 13.5f, 18.5f) }
    }

    val Mic = icon("mic") {
        stroke {
            rrect(9f, 2.8f, 15f, 14f, 3f)
            moveTo(5.5f, 11f); arcTo(6.5f, 6.5f, 0f, false, false, 18.5f, 11f)
            line(12f, 17.5f, 12f, 21f); line(8.5f, 21f, 15.5f, 21f)
        }
    }

    val Close = icon("close") { stroke { line(6f, 6f, 18f, 18f); line(18f, 6f, 6f, 18f) } }

    val Copy = icon("copy") {
        stroke {
            rrect(8.5f, 8.5f, 20f, 20f, 2f)
            moveTo(15.5f, 8.5f); lineTo(15.5f, 4f); lineTo(4f, 4f); lineTo(4f, 15.5f); lineTo(8.5f, 15.5f)
        }
    }

    val Refresh = icon("refresh") { stroke { arrowArc(12f, 12f, 8f, 40f, 320f, head = 3.4f) } }

    val Moon = icon("moon") {
        stroke { moveTo(19.5f, 14.8f); arcTo(8.5f, 8.5f, 0f, true, true, 9.2f, 4.5f); arcTo(6.8f, 6.8f, 0f, false, false, 19.5f, 14.8f); close() }
    }

    val Stop = icon("stop") {
        stroke {
            for (k in 0..8) { val d = 22.5f + 45f * k; if (k == 0) moveTo(px(12f, 9.8f, d), py(12f, 9.8f, d)) else lineTo(px(12f, 9.8f, d), py(12f, 9.8f, d)) }
            close()
        }
        fill { rrect(7.5f, 10.6f, 16.5f, 13.4f, 0.8f) }
    }

    val Eye = icon("eye") {
        stroke {
            moveTo(2.5f, 12f); arcTo(11f, 9f, 0f, false, true, 21.5f, 12f); arcTo(11f, 9f, 0f, false, true, 2.5f, 12f); close()
            circle(12f, 12f, 3.2f)
        }
    }

    val Lens = icon("lens") { stroke { circle(12f, 12f, 8.5f); circle(12f, 12f, 4f) } }
}
