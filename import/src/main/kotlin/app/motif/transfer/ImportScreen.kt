package app.motif.transfer

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.motif.library.Entry
import app.motif.library.Library
import app.motif.library.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
fun ImportScreen(
    library: Library,
    onPlaylist: (Long) -> Unit,
    onBack: () -> Unit,
    linkCard: @Composable () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val model: ImportViewModel = viewModel { ImportViewModel(context, library) }
    val state by model.state.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments(), model::files)
    val title = when (state) {
        is ImportUi.Reviewing -> "Review matches"
        is ImportUi.Finished -> "Import complete"
        else -> "Import playlists"
    }
    Box(Modifier.fillMaxSize().imePadding(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 720.dp).fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().padding(start = 8.dp, end = 20.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
            }
            when (val ui = state) {
                ImportUi.Sources -> Sources(model, linkCard) { picker.launch(arrayOf("*/*")) }
                is ImportUi.Working -> Working(ui)
                is ImportUi.Failed -> Failed(ui, model)
                is ImportUi.Reviewing -> key(ui.review.playlist.source, ui.review.queue.position) {
                    Review(ui, model)
                }
                is ImportUi.Finished -> Finished(ui.saved, onPlaylist, model::importMore)
            }
        }
    }
}

private val contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 24.dp)
private val wideButton = Modifier.fillMaxWidth().heightIn(min = 48.dp)

@Composable
private fun Sources(model: ImportViewModel, linkCard: @Composable () -> Unit, onFiles: () -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    var songs by remember { mutableStateOf("") }
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(contentPadding),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        linkCard()
        Surface(shape = MaterialTheme.shapes.extraLarge, color = colors.surfaceContainer) {
            Column(
                Modifier.fillMaxWidth().drawBehind {
                    val center = Offset(size.width * 1.08f, 12.dp.toPx())
                    repeat(7) { ring ->
                        drawCircle(colors.onPrimaryContainer.copy(alpha = 0.07f), (48 + ring * 10).dp.toPx(),
                            center, style = Stroke(1.dp.toPx()))
                    }
                }.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Heading("Playlist files")
                Text("Choose M3U, M3U8, CSV or JSON files. Motif matches each song to your local music.")
                Text(
                    "For Spotify, select a Porter export or the Playlist and YourLibrary JSON files from your unzipped data.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Button(onClick = onFiles, modifier = wideButton) { Text("Choose files") }
            }
        }
        ConnectedImports(onImport = model::connected)
        HorizontalDivider()
        Heading("Paste a list")
        OutlinedTextField(
            value = name, onValueChange = { name = it }, singleLine = true,
            label = { Text("Playlist name") }, modifier = Modifier.fillMaxWidth(),
            supportingText = { Text("Reusing a name updates that pasted playlist.") },
        )
        OutlinedTextField(
            value = songs, onValueChange = { songs = it },
            label = { Text("Artist - Title") }, modifier = Modifier.fillMaxWidth(),
            minLines = 4, maxLines = 10, supportingText = { Text("One song per line") },
        )
        OutlinedButton(
            onClick = { model.paste(name, songs) },
            enabled = name.isNotBlank() && songs.isNotBlank(), modifier = wideButton,
        ) { Text("Match pasted songs") }
    }
}

@Composable
private fun Working(ui: ImportUi.Working) {
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(contentPadding),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(ui.label, style = MaterialTheme.typography.titleMedium)
        if (ui.progress == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        else LinearProgressIndicator(progress = { ui.progress }, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun Failed(ui: ImportUi.Failed, model: ImportViewModel) {
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(contentPadding),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(ui.message, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
        Button(onClick = model::resume, modifier = wideButton) { Text("Retry") }
        if (ui.canSkip) OutlinedButton(onClick = model::skip, modifier = wideButton) { Text("Skip this item") }
        TextButton(onClick = model::discard, modifier = wideButton) { Text("Discard unfinished import") }
    }
}

@Composable
private fun Review(ui: ImportUi.Reviewing, model: ImportViewModel) {
    val review = ui.review
    val list = review.playlist
    val queue = review.queue
    var onlyUnresolved by rememberSaveable { mutableStateOf(review.unresolved.isNotEmpty()) }
    var editing by rememberSaveable { mutableStateOf<Int?>(null) }
    var confirm by remember { mutableStateOf<ReviewAction?>(null) }
    val total = list.entries.size
    val open = review.unresolved.size
    val visible = if (onlyUnresolved) review.unresolved else null
    val displayed = visible?.size ?: total
    val saveLabel = when {
        queue.hasNext -> "Save and continue"
        review.existingName != null -> "Update playlist"
        else -> "Save playlist"
    }
    val active = !ui.recording
    LazyColumn(Modifier.fillMaxSize(), contentPadding = contentPadding, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item(key = "summary") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val count = queue.position + queue.playlists.size - 1
                if (count > 1) Caption("Playlist ${queue.position} of $count")
                Heading(list.name)
                Text(
                    "${total - open} matched · $open unresolved",
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary,
                )
                if (total > 0) LinearProgressIndicator(progress = { (total - open).toFloat() / total }, modifier = Modifier.fillMaxWidth())
                if (review.existingName != null) {
                    Text("Saving replaces the contents of \"${review.existingName}\" in your library.")
                }
                if (open > 0) Caption("Tap a song to choose a local track. Unresolved songs stay in the playlist for later.")
                else if (total > 0) Caption("Tap any song to change its match.")
                else Caption("This playlist is empty.")
                Button(onClick = { model.save(false) }, modifier = wideButton, enabled = active) {
                    Text(saveLabel)
                }
                if (queue.hasNext) {
                    OutlinedButton(onClick = { confirm = ReviewAction.SaveAll }, modifier = wideButton, enabled = active) {
                        Text("Save all ${queue.playlists.size} remaining playlists")
                    }
                    TextButton(onClick = model::skip, modifier = wideButton, enabled = active) { Text("Skip this playlist") }
                }
                TextButton(onClick = { confirm = ReviewAction.Discard }, modifier = wideButton, enabled = active) {
                    Text("Discard unfinished import")
                }
                if (open < total && (open > 0 || onlyUnresolved)) {
                    OutlinedButton(onClick = { onlyUnresolved = !onlyUnresolved }, modifier = wideButton) {
                        Text(if (onlyUnresolved) "Show all songs ($total)" else "Show unresolved ($open)")
                    }
                }
            }
        }
        if (onlyUnresolved && open == 0) item { Caption("All songs have a match.") }
        items(count = displayed, key = { visible?.get(it) ?: it }) { row ->
            val index = visible?.get(row) ?: row
            SongRow(review, index, active) { editing = index }
        }
        if (displayed > 4) item(key = "save") {
            Button(onClick = { model.save(false) }, enabled = active, modifier = wideButton) {
                Text(saveLabel)
            }
        }
    }
    editing?.takeIf { it in list.entries.indices }?.let { index ->
        MatchPicker(review, index, onDismiss = { editing = null }) { track ->
            editing = null
            model.select(index, track)
        }
    }
    confirm?.let { action ->
        val save = action == ReviewAction.SaveAll
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(if (save) "Save remaining playlists?" else "Discard import?") },
            text = {
                Text(
                    if (save) "Existing lists from these sources will be updated. Motif will keep uncertain songs unresolved."
                    else "This removes the pending lists and your unsaved choices. Saved playlists will stay in your library.",
                    Modifier.verticalScroll(rememberScrollState()),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirm = null
                    if (save) model.save(true) else model.discard()
                }) { Text(if (save) "Save all" else "Discard") }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Keep reviewing") } },
        )
    }
}

private enum class ReviewAction { SaveAll, Discard }

@Composable
private fun SongRow(review: ImportReview, index: Int, enabled: Boolean, onClick: () -> Unit) {
    val entry = review.playlist.entries[index]
    val selected = review.selected(index)
    val suggestion = review.matches[index].suggestions.firstOrNull()
    val status = when {
        index in review.queue.choices -> if (selected == null) "Unresolved" else "Chosen by you"
        index in review.previous -> "Previous match"
        selected != null && suggestion != null -> "Matched · ${suggestion.reason} · ${suggestion.confidence}%"
        suggestion != null -> "Check match · ${suggestion.reason} · ${suggestion.confidence}%"
        else -> "Unresolved · Search your library"
    }
    Column(
        Modifier.fillMaxWidth().clickable(enabled = enabled, role = Role.Button,
            onClickLabel = "Choose a match for ${entry.title}", onClick = onClick)
            .heightIn(min = 48.dp).padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text("${index + 1}. ${entry.description()}", style = MaterialTheme.typography.titleMedium)
        Text(status, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
        if (selected != null) Caption(selected.description())
        else if (suggestion != null && index !in review.queue.choices) Caption("Possible: ${suggestion.track.description()}")
    }
    HorizontalDivider()
}

@Composable
private fun MatchPicker(review: ImportReview, index: Int, onDismiss: () -> Unit, onChoose: (Track?) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val results by produceState<List<Track>?>(null, query, review.matcher) {
        value = null
        if (query.isNotBlank()) {
            delay(140)
            value = withContext(Dispatchers.Default) { review.matcher.search(query) }
        }
    }
    val suggestions = review.matches[index].suggestions
    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            LazyColumn(
                Modifier.fillMaxWidth().heightIn(max = 640.dp), contentPadding = PaddingValues(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    Heading("Choose a match")
                    Text(review.playlist.entries[index].description())
                }
                item {
                    OutlinedTextField(
                        value = query, onValueChange = { query = it }, singleLine = true,
                        modifier = Modifier.fillMaxWidth(), label = { Text("Search local music") },
                        placeholder = { Text("Artist, title or album") },
                    )
                }
                item {
                    TextButton(onClick = { onChoose(null) }, modifier = wideButton) { Text("Leave unresolved") }
                }
                if (query.isBlank()) {
                    if (suggestions.isEmpty()) item { Caption("Search by artist, title or album to choose a track.") }
                    items(suggestions, key = { it.track.id }) { candidate ->
                        Candidate(candidate.track, "${candidate.reason} · ${candidate.confidence}%", onChoose)
                    }
                } else {
                    val found = results
                    when {
                        found == null -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                        found.isEmpty() -> item { Caption("No local matches. Try a different search.") }
                        else -> {
                            items(found, key = { it.id }) { Candidate(it, "", onChoose) }
                            if (found.size == 60) item { Caption("Showing the first 60. Refine your search for more.") }
                        }
                    }
                }
                item { OutlinedButton(onClick = onDismiss, modifier = wideButton) { Text("Cancel") } }
            }
        }
    }
}

@Composable
private fun Candidate(track: Track, detail: String, onChoose: (Track?) -> Unit) {
    Column(
        wideButton.clickable(role = Role.Button, onClickLabel = "Use ${track.title}") { onChoose(track) }
            .padding(vertical = 8.dp),
    ) {
        Text(track.description(), style = MaterialTheme.typography.titleMedium)
        val location = if (track.id.startsWith("storage:")) track.id.substringAfter(':').substringAfter(':') else track.folder
        if (location.isNotBlank()) Caption(location)
        if (detail.isNotBlank()) Caption(detail)
    }
    HorizontalDivider()
}

@Composable
private fun Finished(saved: List<SavedPlaylist>, onPlaylist: (Long) -> Unit, onMore: () -> Unit) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = contentPadding, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item { Heading(if (saved.size == 1) "Saved to your library" else "${saved.size} playlists saved") }
        items(saved) { list ->
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(list.name, style = MaterialTheme.typography.titleLarge)
                Caption("${list.total - list.unresolved} matched · ${list.unresolved} unresolved")
                Button(onClick = { onPlaylist(list.id) }, modifier = wideButton) { Text("Open ${list.name}") }
            }
        }
        item { OutlinedButton(onClick = onMore, modifier = wideButton) { Text("Import more") } }
    }
}

@Composable
private fun Heading(text: String) {
    Text(text, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
}

@Composable
private fun Caption(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

private fun Entry.description() = describe(title, artist, album, durationMs)
private fun Track.description() = describe(title, artist, album, durationMs)

private fun describe(title: String, artist: String, album: String, millis: Long): String {
    val time = if (millis > 0) "${millis / 60_000}:${(millis / 1_000 % 60).toString().padStart(2, '0')}" else ""
    return listOf(title, artist, album, time).filter { it.isNotBlank() }.joinToString(" · ")
}
