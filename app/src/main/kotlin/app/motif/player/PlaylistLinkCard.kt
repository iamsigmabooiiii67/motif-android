package app.motif.player

import android.content.ClipboardManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.motif.designsystem.Sleeve

@Composable
internal fun PlaylistLinkCard(link: PlaylistLink) {
    val lists by link.playlists.collectAsStateWithLifecycle(initialValue = emptyList())
    val existing = link.id?.let { id -> lists.firstOrNull { it.source == "youtube:playlist:$id" } }
    val colors = MaterialTheme.colorScheme
    val focus = LocalFocusManager.current
    val context = LocalContext.current
    val progress = link.progress
    val save = { focus.clearFocus(); link.save() }
    Surface(shape = MaterialTheme.shapes.extraLarge, color = colors.surfaceContainer) {
        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val showArt = maxWidth >= 250.dp * LocalDensity.current.fontScale
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Add a playlist", Modifier.semantics { heading() },
                            style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, letterSpacing = (-0.8).sp)
                        Text("Use a public link from YouTube or YouTube Music.",
                            style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                    }
                    if (showArt) Sleeve(Modifier.size(98.dp).clearAndSetSemantics { })
                }
            }
            OutlinedTextField(
                value = link.text, onValueChange = link::edit,
                singleLine = true, readOnly = progress != null,
                isError = link.problem != null,
                modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
                label = { Text("Playlist link") },
                trailingIcon = {
                    if (progress == null && link.text.isNotEmpty()) {
                        IconButton(onClick = { link.edit("") }) { Icon(Icons.Rounded.Close, "Clear playlist link") }
                    } else if (progress == null) {
                        TextButton(onClick = {
                            val clipboard = context.getSystemService(ClipboardManager::class.java)
                            val value = clipboard?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text
                            link.paste(value?.take(4096)?.toString().orEmpty())
                        }) { Text("Paste") }
                    }
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { save() }),
            )
            val hint = link.problem ?: existing?.let { "This replaces your saved copy of ${it.name}." }
            if (hint != null) Text(hint, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                color = if (link.problem != null) colors.error else colors.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium)
            if (progress == null) {
                Button(onClick = save, enabled = link.text.isNotBlank(), modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                    Text(if (existing == null) "Save playlist" else "Update playlist", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.width(10.dp))
                    Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, Modifier.size(20.dp))
                }
            } else Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(12.dp))
                Text(progress, Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite })
                if (progress == PlaylistLink.READING) TextButton(link::cancel) { Text("Cancel") }
            }
        }
    }
}
