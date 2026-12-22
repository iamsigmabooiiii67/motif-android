package app.motif.player.browse

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.flowWithLifecycle
import androidx.paging.LoadState
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemKey
import app.motif.library.Library
import app.motif.library.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext

@Composable
internal fun SearchScreen(actions: SongActions) {
    var query by rememberSaveable { mutableStateOf("") }
    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
        PageTitle("Search", Modifier.padding(top = 16.dp, bottom = 12.dp))
        SearchField(query) { query = it }
        SearchResults(actions.library, query, Modifier.weight(1f)) { track, loaded ->
            SongRow(track, actions) {
                val index = loaded.indexOfFirst { it.id == track.id }
                if (index >= 0) actions.playback.play(loaded, index)
            }
        }
    }
}

@Composable
private fun SearchField(query: String, onQuery: (String) -> Unit) {
    val focus = LocalFocusManager.current
    OutlinedTextField(
        value = query, onValueChange = onQuery, modifier = Modifier.fillMaxWidth(), singleLine = true,
        shape = RoundedCornerShape(20.dp), label = { Text("Songs, artists or albums") },
        leadingIcon = { Icon(Icons.Rounded.Search, null) },
        trailingIcon = {
            if (query.isNotEmpty()) IconButton(onClick = { onQuery("") }) {
                Icon(Icons.Rounded.Close, "Clear search")
            }
        },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
    )
}

@Composable
private fun SearchResults(
    library: Library,
    query: String,
    modifier: Modifier,
    song: @Composable (Track, List<Track>) -> Unit,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val term = query.trim()
    val results = remember(library, lifecycle, term) {
        flow {
            if (term.isNotEmpty()) delay(220)
            emitAll(library.search(term))
        }.flowWithLifecycle(lifecycle)
    }.collectAsLazyPagingItems()
    val loads = results.loadState
    val failed = loads.refresh is LoadState.Error || loads.append is LoadState.Error || loads.prepend is LoadState.Error
    key(term) {
        LazyColumn(modifier.fillMaxWidth(), contentPadding = PaddingValues(vertical = 12.dp)) {
            items(results.itemCount, key = results.itemKey { "result:${it.id}" }) { index ->
                val track = results[index]
                if (track == null) Spacer(Modifier.height(64.dp))
                else song(track, results.itemSnapshotList.items)
            }
            when {
                failed -> item("error") {
                    Column {
                        Hint("Couldn't load songs from your library.")
                        TextButton(onClick = results::retry) { Text("Retry") }
                    }
                }
                loads.refresh is LoadState.Loading || loads.append is LoadState.Loading -> item("progress") { Loading() }
                results.itemCount == 0 -> item("empty") {
                    Hint(if (term.isEmpty()) "Add music to your library to search it here." else "No matches. Try a different title or artist.",
                        Modifier.padding(vertical = 12.dp))
                }
            }
        }
    }
}

@Composable
internal fun AddSongsDialog(id: Long, actions: SongActions, close: () -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var selected by rememberSaveable { mutableStateOf(emptyList<String>()) }
    val submission = rememberSubmission()
    Dialog(onDismissRequest = { if (!submission.busy) close() }) {
        Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Column(Modifier.fillMaxWidth().heightIn(max = 600.dp).padding(18.dp)) {
                SectionTitle("Add songs", Modifier.padding(bottom = 8.dp))
                SearchField(query) { query = it }
                SearchResults(actions.library, query, Modifier.weight(1f)) { track, _ ->
                    val checked = track.id in selected
                    Row(
                        modifier = Modifier.fillMaxWidth().toggleable(checked, enabled = !submission.busy, role = Role.Checkbox) {
                            selected = if (it) selected + track.id else selected - track.id
                        }.heightIn(min = 56.dp).padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Cover(track.artwork, 40.dp)
                        Column(Modifier.weight(1f)) {
                            Text(track.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Hint(track.artist.ifBlank { "Unknown artist" })
                        }
                        Checkbox(checked = checked, onCheckedChange = null)
                    }
                }
                submission.ErrorText()
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, itemVerticalAlignment = Alignment.CenterVertically) {
                    TextButton(close, enabled = !submission.busy) { Text("Cancel") }
                    Button(enabled = selected.isNotEmpty() && !submission.busy, onClick = {
                        val ids = selected
                        submission.submit("Couldn't add these songs. Check that they're still available.") {
                            val additions = withContext(Dispatchers.Default) {
                                val tracks = actions.library.tracks.first().associateBy(Track::id)
                                ids.map { tracks.getValue(it).asEntry() }
                            }
                            actions.library.changeEntries(id) { it + additions }
                            close()
                            actions.message("Added ${songCount(additions.size)}")
                        }
                    }) { Text(if (submission.busy) "Adding…" else "Add (${selected.size})") }
                }
            }
        }
    }
}
