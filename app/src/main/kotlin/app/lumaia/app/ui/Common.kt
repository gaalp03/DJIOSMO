package app.lumaia.app.ui

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.lumaia.uikit.Lumaia
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter

/** QR code as an image (black modules on white with a quiet zone, readable by iOS Camera). */
fun qrBitmap(text: String, size: Int = 512): ImageBitmap {
    val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 2))
    val px = IntArray(m.width * m.height) { i -> if (m.get(i % m.width, i / m.width)) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }
    return Bitmap.createBitmap(px, m.width, m.height, Bitmap.Config.ARGB_8888).asImageBitmap()
}

/** Round, large touch target used on the camera screen. */
@Composable
fun RoundButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, size: Dp = 56.dp, color: Color = Lumaia.Panel2,
                ring: Color = Lumaia.Line2, textColor: Color = Lumaia.Text, enabled: Boolean = true, content: (@Composable () -> Unit)? = null) {
    Box(modifier.size(size).background(color.copy(alpha = if (enabled) 0.85f else 0.4f), CircleShape).border(1.5.dp, ring, CircleShape)
        .clickable(enabled = enabled, onClick = onClick), contentAlignment = Alignment.Center) {
        if (content != null) content() else Text(label, color = textColor, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun Pill(text: String, modifier: Modifier = Modifier, color: Color = Lumaia.Text, bg: Color = Color(0xB3000000)) {
    Text(text, color = color, fontSize = 12.sp, fontFamily = Lumaia.Mono, modifier = modifier.background(bg, RoundedCornerShape(50)).padding(horizontal = 10.dp, vertical = 5.dp))
}

@Composable
fun Chips(options: List<Pair<String, String>>, selected: String?, onSelect: (String) -> Unit, enabled: Boolean = true) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
        options.forEach { (v, label) ->
            val on = v == selected
            Text(label, color = if (on) Color.Black else Lumaia.Text, fontSize = 13.sp,
                modifier = Modifier.background(if (on) Lumaia.Accent else Lumaia.Panel2, RoundedCornerShape(8.dp))
                    .border(1.dp, Lumaia.Line2, RoundedCornerShape(8.dp)).clickable(enabled = enabled) { onSelect(v) }
                    .padding(horizontal = 12.dp, vertical = 9.dp))
        }
    }
}

/** Side sheet that slides over the preview. */
@Composable
fun Sheet(title: String, onClose: () -> Unit, closeLabel: String, content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().background(Color(0x99000000)).clickable(onClick = onClose)) {
        Column(Modifier.align(Alignment.CenterEnd).fillMaxWidth(0.62f).padding(10.dp)
            .background(Lumaia.Panel, RoundedCornerShape(16.dp)).border(1.dp, Lumaia.Line, RoundedCornerShape(16.dp))
            .clickable(enabled = false) {}.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, color = Lumaia.Text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                Text(closeLabel, color = Lumaia.Accent, fontSize = 14.sp, modifier = Modifier.clickable(onClick = onClose).padding(8.dp))
            }
            Spacer(Modifier.width(1.dp).padding(4.dp))
            content()
        }
    }
}

fun formatDuration(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%02d:%02d".format(s / 60, s % 60)
}
