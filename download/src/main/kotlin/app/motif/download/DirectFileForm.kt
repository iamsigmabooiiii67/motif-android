package app.motif.download

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

// Unvalidated links stay in memory, never in the Activity's saved state.
internal class FileDraft {
    var url by mutableStateOf("")
    var title by mutableStateOf("")
    var artist by mutableStateOf("")
    var album by mutableStateOf("")
    var cover by mutableStateOf("")
    var lyrics by mutableStateOf("")
    var details by mutableStateOf(false)
}

@Composable
internal fun DirectFileForm(draft: FileDraft, onReview: (DownloadSource) -> Unit) {
    val link = remember(draft.url) { directAudioLink(draft.url) }
    val invalid = draft.url.isNotBlank() && link == null
    val art = remember(draft.cover) { coverLink(draft.cover) }
    val invalidCover = draft.cover.isNotBlank() && art == null
    val fileName = link?.pathSegments?.last().orEmpty()
    val fallback = fileName.substringBeforeLast('.').replace('_', ' ')
    val uriKeyboard = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Direct audio file", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
        Text(
            "Use a file you have permission to save. Webpages, streaming services and protected audio aren't supported.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
            value = draft.url,
            onValueChange = { draft.url = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("HTTPS file link") },
            isError = invalid,
            supportingText = {
                Text(if (invalid) "Use a direct HTTPS file URL without login details, query parameters or fragments."
                    else "MP3, FLAC, M4A, OGG, Opus, WAV or AAC · Up to 512 MiB")
            },
            singleLine = true,
            keyboardOptions = uriKeyboard,
        )
        TextButton(onClick = { draft.details = !draft.details }, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(if (draft.details) "Hide track details" else "Track details, cover and lyrics")
            Icon(if (draft.details) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown, null)
        }
        if (draft.details) {
            val next = KeyboardOptions(imeAction = ImeAction.Next)
            OutlinedTextField(
                value = draft.title, onValueChange = { draft.title = it.take(256) }, modifier = Modifier.fillMaxWidth(),
                label = { Text("Title") }, placeholder = { Text(fallback.ifBlank { "From filename" }) },
                singleLine = true, keyboardOptions = next,
            )
            OutlinedTextField(
                value = draft.artist, onValueChange = { draft.artist = it.take(256) }, modifier = Modifier.fillMaxWidth(),
                label = { Text("Artist") }, singleLine = true, keyboardOptions = next,
            )
            OutlinedTextField(
                value = draft.album, onValueChange = { draft.album = it.take(256) }, modifier = Modifier.fillMaxWidth(),
                label = { Text("Album") }, singleLine = true, keyboardOptions = next,
            )
            OutlinedTextField(
                value = draft.cover, onValueChange = { draft.cover = it }, modifier = Modifier.fillMaxWidth(),
                label = { Text("HTTPS cover link") }, singleLine = true, isError = invalidCover,
                supportingText = { Text("Direct JPEG or PNG file, up to 4 MB and 4096 pixels per side.") },
                keyboardOptions = uriKeyboard,
            )
            OutlinedTextField(
                value = draft.lyrics, onValueChange = { draft.lyrics = it }, modifier = Modifier.fillMaxWidth(),
                label = { Text("Lyrics (.lrc text)") }, minLines = 3, maxLines = 6,
                isError = draft.lyrics.length > 65_536,
                supportingText = { Text(if (draft.lyrics.length > 65_536) "Use up to 65,536 characters." else "Optional companion file") },
            )
        }
        if (!draft.details && (invalidCover || draft.lyrics.length > 65_536)) {
            Text("Check the cover link or lyrics in Track details.", color = MaterialTheme.colorScheme.error)
        }
        Button(
            onClick = {
                if (link != null) onReview(
                    DownloadSource(
                        url = link.toString(), extension = fileName.substringAfterLast('.').lowercase(),
                        title = draft.title.trim().ifEmpty { fallback }, artist = draft.artist.trim(), album = draft.album.trim(),
                        artwork = art?.toString(), lyrics = draft.lyrics.trim().ifBlank { null },
                    )
                )
            },
            enabled = link != null && !invalidCover && draft.lyrics.length <= 65_536,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        ) { Text("Review download") }
    }
}
