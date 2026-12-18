package app.lumaia.uikit

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Lumaia palette – matches the web controller (static/css/app.css). */
object Lumaia {
    val Bg = Color(0xFF000000)
    val Panel = Color(0xFF0F1012)
    val Panel2 = Color(0xFF17181B)
    val Line = Color(0x1AFFFFFF)
    val Line2 = Color(0x2EFFFFFF)
    val Text = Color(0xFFF4F5F7)
    val Muted = Color(0xFF8B9098)
    val Dim = Color(0xFF4A4E55)
    val Rec = Color(0xFFFF3B30)
    val Ok = Color(0xFF32D75F)
    val Warn = Color(0xFFFFCC00)
    val Bad = Color(0xFFFF453A)
    val Accent = Color(0xFF33B5FF)
    val AccentSoft = Color(0x2433B5FF)
    val Mono = FontFamily.Monospace
}

private val scheme = darkColorScheme(
    primary = Lumaia.Accent, onPrimary = Color.Black, secondary = Lumaia.Ok, background = Lumaia.Bg, onBackground = Lumaia.Text,
    surface = Lumaia.Panel, onSurface = Lumaia.Text, surfaceVariant = Lumaia.Panel2, onSurfaceVariant = Lumaia.Muted,
    error = Lumaia.Bad, outline = Lumaia.Line2,
)

@Composable
fun LumaiaTheme(content: @Composable () -> Unit) = MaterialTheme(colorScheme = scheme, content = content)

@Composable
fun Section(title: String, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Lumaia.Panel)
            .border(1.dp, Lumaia.Line, RoundedCornerShape(16.dp)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(title.uppercase(), style = TextStyle(color = Lumaia.Muted, fontSize = 11.sp, letterSpacing = 1.4.sp, fontWeight = FontWeight.Medium))
        content()
    }
}

@Composable
fun StatusDot(color: Color, modifier: Modifier = Modifier) =
    Box(modifier.size(9.dp).clip(CircleShape).background(color))

@Composable
fun StatusLine(color: Color, text: String, modifier: Modifier = Modifier) =
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        StatusDot(color); Text(text, Modifier.padding(start = 8.dp), color = Lumaia.Text, fontSize = 14.sp)
    }

@Composable
fun KeyValue(key: String, value: String, mono: Boolean = true) = Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    Text(key, Modifier.weight(1f), color = Lumaia.Muted, fontSize = 13.sp)
    Text(value, color = Lumaia.Text, fontSize = 13.sp, fontFamily = if (mono) Lumaia.Mono else FontFamily.Default)
}

@Composable
fun PrimaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, color: Color = Lumaia.Accent) =
    Button(onClick, modifier.heightIn(min = 48.dp), enabled = enabled, shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.buttonColors(containerColor = color, contentColor = if (color == Lumaia.Rec) Color.White else Color.Black),
        contentPadding = PaddingValues(horizontal = 18.dp)) { Text(text, fontWeight = FontWeight.SemiBold) }

@Composable
fun GhostButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) =
    OutlinedButton(onClick, modifier.heightIn(min = 48.dp), enabled = enabled, shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = Lumaia.Text)) { Text(text) }

@Composable
fun Note(text: String, color: Color = Lumaia.Muted) = Text(text, color = color, fontSize = 12.5.sp, lineHeight = 17.sp)
