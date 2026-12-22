package app.motif.player

import android.app.ActivityManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.motif.designsystem.ThemeMode
import app.motif.lyrics.LyricsPreference
import app.motif.transfer.Accounts
import java.time.LocalDate

@Composable
internal fun SettingsScreen(prefs: Preferences, model: PlayerViewModel, onAudio: () -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val busy by model.transferring.collectAsStateWithLifecycle()
    var restoring by rememberSaveable { mutableStateOf<Uri?>(null) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    val backup = rememberLauncherForActivityResult(CreateDocument("application/json")) { uri ->
        if (uri != null) model.transfer(uri, restore = false)
    }
    val restore = rememberLauncherForActivityResult(OpenDocument()) { restoring = it }
    val edit = Modifier.fillMaxWidth().heightIn(min = 52.dp)
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = 660.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                Text("Settings", Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
            }
            SectionTitle("Appearance")
            Column(Modifier.selectableGroup()) {
                ThemeMode.entries.forEach { mode ->
                    val selected = mode == prefs.mode
                    Row(
                        edit.selectable(selected, role = Role.RadioButton) { model.setTheme(mode) },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        RadioButton(selected = selected, onClick = null)
                        Text(when (mode) {
                            ThemeMode.Black -> "Pure black"
                            ThemeMode.System -> "Follow system"
                            else -> mode.name
                        })
                    }
                }
            }
            if (Build.VERSION.SDK_INT >= 31) {
                Row(
                    edit.toggleable(prefs.dynamic, role = Role.Switch, onValueChange = model::setDynamic),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Use wallpaper colors", Modifier.weight(1f))
                    Switch(prefs.dynamic, onCheckedChange = null)
                }
            }
            HorizontalDivider()
            SectionTitle("Listening")
            Button(onClick = onAudio, modifier = edit) { Text("Audio settings") }
            LyricsPreference()
            OutlinedButton(onClick = model::clearLyrics, modifier = edit) { Text("Clear cached lyrics") }
            Text("Manually selected and edited lyrics are kept.", style = MaterialTheme.typography.bodyMedium)
            HorizontalDivider()
            SectionTitle("Accounts")
            Accounts()
            HorizontalDivider()
            SectionTitle("Library backup")
            Text("Save your library records and playlists to a JSON file. Audio files, account credentials and access to folders stay on this device.")
            OutlinedButton(onClick = { backup.launch("Motif-${LocalDate.now()}.json") }, modifier = edit, enabled = !busy) {
                Text("Save backup")
            }
            OutlinedButton(onClick = { restore.launch(arrayOf("application/json", "application/octet-stream", "text/plain")) }, modifier = edit, enabled = !busy) {
                Text("Restore backup")
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            HorizontalDivider()
            SectionTitle("Privacy")
            Text("Your library stays on this device. Online features contact their providers when you use them. Motif has no ads or usage tracking.")
            TextButton(onClick = { deleting = true }, modifier = edit, enabled = !busy) {
                Text("Delete Motif data", color = MaterialTheme.colorScheme.error)
            }
        }
    }
    restoring?.let { uri ->
        Confirm(
            "Restore library?", "This replaces your current library and playlists. You may need to select your folders again.",
            "Restore", { restoring = null }, { restoring = null; model.transfer(uri, restore = true) },
        )
    }
    if (deleting) Confirm(
        "Delete Motif data?",
        "Android will close Motif and remove its local settings, accounts, playlists, lyrics cache and history. Shared music files and backups are untouched. This cannot be undone.",
        "Delete", { deleting = false }, {
            deleting = false
            context.getSystemService(ActivityManager::class.java)?.clearApplicationUserData()
        },
    )
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
}

@Composable
private fun Confirm(title: String, message: String, action: String, dismiss: () -> Unit, proceed: () -> Unit) {
    AlertDialog(
        onDismissRequest = dismiss, title = { Text(title) }, text = { Text(message) },
        dismissButton = { TextButton(dismiss) { Text("Cancel") } },
        confirmButton = { Button(proceed) { Text(action) } },
    )
}
