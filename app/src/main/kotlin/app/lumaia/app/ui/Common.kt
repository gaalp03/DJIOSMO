package app.lumaia.app.ui

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.lumaia.app.ui.hud.HudColors
import app.lumaia.app.ui.hud.HudType
import app.lumaia.app.ui.hud.probe

/** Option chips for the settings/gimbal panels. They wrap onto a new line instead of truncating. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Chips(options: List<Pair<String, String>>, selected: String?, onSelect: (String) -> Unit, enabled: Boolean = true) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        options.forEach { (v, label) ->
            val on = v == selected
            val shape = RoundedCornerShape(8.dp)
            Text(label, color = if (!enabled) HudColors.Dim else if (on) HudColors.Accent else HudColors.Text, style = HudType.body.copy(fontSize = 13.sp),
                maxLines = 1, softWrap = false,
                modifier = Modifier.probe("chip.$v", clickable = true).clip(shape).background(if (on) HudColors.ButtonActive else HudColors.Button)
                    .border(1.dp, if (on) HudColors.Accent else HudColors.Line, shape)
                    .clickable(enabled = enabled, role = Role.Button) { onSelect(v) }.padding(horizontal = 12.dp, vertical = 9.dp))
        }
    }
}
