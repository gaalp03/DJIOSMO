package app.lumaia.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.lumaia.app.R
import app.lumaia.uikit.GhostButton
import app.lumaia.uikit.Lumaia
import app.lumaia.uikit.Note
import app.lumaia.uikit.PrimaryButton

@Composable
fun PermissionScreen(missing: List<String>, onGrant: () -> Unit, onSettings: () -> Unit) {
    Box(Modifier.fillMaxSize().background(Lumaia.Bg), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 520.dp).padding(24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(stringResource(R.string.app_name), color = Lumaia.Accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Text(stringResource(R.string.perm_title), color = Lumaia.Text, fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
            Note(stringResource(R.string.perm_body))
            missing.forEach { Note(stringResource(R.string.perm_missing, it.substringAfterLast('.')), Lumaia.Warn) }
            PrimaryButton(stringResource(R.string.perm_grant), onGrant)
            GhostButton(stringResource(R.string.perm_settings), onSettings)
        }
    }
}
