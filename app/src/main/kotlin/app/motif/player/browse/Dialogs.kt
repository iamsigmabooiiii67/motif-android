package app.motif.player.browse

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.motif.library.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class Submission(private val scope: CoroutineScope) {
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    fun submit(failure: String, write: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                write()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                error = failure
            } finally {
                busy = false
            }
        }
    }
}

@Composable
internal fun rememberSubmission(): Submission {
    val scope = rememberCoroutineScope()
    return remember(scope) { Submission(scope) }
}

@Composable
internal fun Submission.ErrorText() {
    error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
}

@Composable
internal fun CreatePlaylistDialog(track: Track?, actions: SongActions, onCreated: ((Long) -> Unit)?, close: () -> Unit) {
    val submission = rememberSubmission()
    var name by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = { if (!submission.busy) close() },
        title = { Text("New playlist") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (track != null) Hint("First song: ${track.title}")
                OutlinedTextField(name, { if (it.length <= 1024) name = it }, label = { Text("Playlist name") }, singleLine = true,
                    enabled = !submission.busy, modifier = Modifier.fillMaxWidth())
                submission.ErrorText()
            }
        },
        dismissButton = { TextButton(close, enabled = !submission.busy) { Text("Cancel") } },
        confirmButton = {
            TextButton(enabled = name.isNotBlank() && !submission.busy, onClick = {
                submission.submit("Couldn't save this playlist. Try again.") {
                    val id = actions.library.savePlaylist(name.trim(), null, listOfNotNull(track?.asEntry()))
                    close()
                    if (track == null && onCreated != null) onCreated(id) else actions.message("Created ${name.trim()}")
                }
            }) { Text(if (submission.busy) "Creating…" else "Create") }
        },
    )
}

@Composable
internal fun ChoosePlaylistDialog(track: Track, actions: SongActions, create: () -> Unit, close: () -> Unit) {
    val playlists by actions.library.playlists.collectAsStateWithLifecycle(initialValue = null)
    val submission = rememberSubmission()
    AlertDialog(
        onDismissRequest = { if (!submission.busy) close() },
        title = { Text("Add to playlist") },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 400.dp)) {
                item("status") {
                    submission.ErrorText()
                    if (submission.busy || playlists == null) Loading()
                    if (playlists?.isEmpty() == true) Hint("Create your first playlist with ${track.title}.")
                }
                items(playlists.orEmpty(), key = { it.id }) { playlist ->
                    Text(
                        playlist.name,
                        modifier = Modifier.fillMaxWidth().clickable(enabled = !submission.busy, role = Role.Button) {
                            submission.submit("Couldn't add this song. Try again.") {
                                actions.library.changeEntries(playlist.id) { it + track.asEntry() }
                                close()
                                actions.message("Added to ${playlist.name}")
                            }
                        }.heightIn(min = 48.dp).padding(vertical = 12.dp),
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
            }
        },
        dismissButton = { TextButton(close, enabled = !submission.busy) { Text("Cancel") } },
        confirmButton = { TextButton(create, enabled = !submission.busy) { Text("New playlist") } },
    )
}

@Composable
internal fun EditTagsDialog(track: Track, actions: SongActions, close: () -> Unit) {
    val context = LocalContext.current
    val resolver = context.contentResolver
    val submission = rememberSubmission()
    var title by rememberSaveable { mutableStateOf(track.title) }
    var artist by rememberSaveable { mutableStateOf(track.artist) }
    var album by rememberSaveable { mutableStateOf(track.album) }
    var genre by rememberSaveable { mutableStateOf(track.genre) }
    var isrc by rememberSaveable { mutableStateOf(track.isrc.orEmpty()) }
    var cover by rememberSaveable { mutableStateOf(track.artwork) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) cover = uri.toString()
    }
    val format = rememberAudioExtension(track.uri)
    val saveCopy = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null && format != null) {
            submission.submit("Couldn't write a tagged copy. Check the format, cover size and destination.") {
                val newCover = cover?.takeIf { it != track.artwork }
                writeTaggedCopy(context, track.uri, uri, format, title, artist, album, newCover)
                close()
                actions.message("Saved a tagged copy")
            }
        }
    }

    @Composable fun Field(name: String, value: String, limit: Int = 4096, onChange: (String) -> Unit) {
        OutlinedTextField(value, { if (it.length <= limit) onChange(it) }, label = { Text(name) }, singleLine = true,
            enabled = !submission.busy, modifier = Modifier.fillMaxWidth())
    }

    AlertDialog(
        onDismissRequest = { if (!submission.busy) close() },
        title = { Text("Edit tags and cover") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Hint("Save changes in Motif without modifying the original file.")
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Cover(cover, 76.dp)
                    Column {
                        TextButton(enabled = !submission.busy, onClick = {
                            openActivity(actions) { picker.launch(arrayOf("image/*")) }
                        }) { Text("Choose cover") }
                        if (cover != null) TextButton({ cover = null }, enabled = !submission.busy) { Text("Remove cover") }
                    }
                }
                Field("Title", title) { title = it }
                Field("Artist", artist) { artist = it }
                Field("Album", album) { album = it }
                Field("Genre", genre, 1024) { genre = it }
                Field("ISRC", isrc, 128) { isrc = it }
                if (format != null) {
                    Hint("Or export a copy with the new title, artist, album and any new cover (JPEG or PNG, up to 4 MiB). Blank fields keep their original tags.")
                    TextButton(enabled = title.isNotBlank() && !submission.busy, onClick = {
                        val stem = exportName(title).removeSuffix(".m3u8")
                        openActivity(actions) { saveCopy.launch("$stem.$format") }
                    }) { Text("Export tagged copy") }
                }
                submission.ErrorText()
            }
        },
        dismissButton = { TextButton(close, enabled = !submission.busy) { Text("Cancel") } },
        confirmButton = {
            TextButton(enabled = title.isNotBlank() && !submission.busy, onClick = {
                val artwork = cover
                submission.submit("Couldn't save these edits. Check access to the cover and try again.") {
                    if (artwork != null && artwork != track.artwork) withContext(Dispatchers.IO) {
                        val uri = Uri.parse(artwork)
                        require(uri.scheme == "content" && resolver.getType(uri)?.startsWith("image/") == true)
                        resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    actions.library.updateTags(track.copy(
                        title = title.trim(), artist = artist.trim(), album = album.trim(),
                        genre = genre.trim(), isrc = isrc.trim().ifEmpty { null }, artwork = artwork,
                    ))
                    close()
                    actions.message("Song details saved")
                }
            }) { Text(if (submission.busy) "Saving…" else "Save") }
        },
    )
}
