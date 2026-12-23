package app.motif.player.browse

import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.flowWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.paging.LoadState
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemKey
import app.motif.download.YouTubeClient
import app.motif.library.Library
import app.motif.library.Track
import app.motif.library.youtubeTrack
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext

private enum class SearchSource(val label: String, val prompt: String) {
    YouTube("YouTube", "Search YouTube"),
    Library("Library only", "Songs, artists or albums"),
}

@Composable
internal fun SearchScreen(actions: SongActions, onSearchFocusChange: (Boolean) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var source by rememberSaveable { mutableStateOf(SearchSource.YouTube) }
    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
        PageTitle("Search", Modifier.padding(top = 12.dp, bottom = 8.dp))
        SearchField(query, source, Modifier.onFocusChanged { onSearchFocusChange(it.isFocused) }) { query = it }
        FlowRow(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SearchSource.entries.forEach { option ->
                FilterChip(
                    selected = source == option, onClick = { source = option },
                    label = { Text(option.label) },
                    leadingIcon = if (source == option) {
                        { Icon(Icons.Rounded.Check, null, Modifier.size(18.dp)) }
                    } else null,
                )
            }
        }
        if (source == SearchSource.YouTube) {
            YouTubeResults(query, actions, Modifier.weight(1f))
        } else {
            val focus = LocalFocusManager.current
            SearchResults(actions.library, query, Modifier.weight(1f)) { track, loaded ->
                SongRow(track, actions) {
                    focus.clearFocus()
                    val index = loaded.indexOfFirst { it.id == track.id }
                    if (index >= 0) actions.playback.play(loaded, index)
                }
            }
        }
    }
}

@Composable
private fun SearchField(
    query: String,
    source: SearchSource = SearchSource.Library,
    modifier: Modifier = Modifier,
    onQuery: (String) -> Unit,
) {
    val focus = LocalFocusManager.current
    OutlinedTextField(
        value = query, onValueChange = onQuery, modifier = modifier.fillMaxWidth(), singleLine = true,
        shape = RoundedCornerShape(20.dp), label = { Text(source.prompt) },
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

private sealed interface YouTubeSearch {
    data object Loading : YouTubeSearch
    data class Matches(val tracks: List<Track>) : YouTubeSearch
    data class Error(val message: String) : YouTubeSearch
}

@Composable
private fun YouTubeResults(query: String, actions: SongActions, modifier: Modifier) {
    if (query.isBlank()) {
        Hint("Type a song title or artist. No account needed.", Modifier.padding(top = 12.dp))
        return
    }

    var search by remember(query) { mutableStateOf<YouTubeSearch>(YouTubeSearch.Loading) }
    if (search == YouTubeSearch.Loading) {
        val context = LocalContext.current.applicationContext
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        LaunchedEffect(query, context, lifecycle) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                delay(450)
                val result = try {
                    val tracks = YouTubeClient.search(context, query.trim()).map {
                        youtubeTrack(it.id, it.title, it.artist, it.durationMs)
                    }
                    YouTubeSearch.Matches(tracks)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    YouTubeSearch.Error((e as? IOException)?.message ?: "Couldn't search YouTube. Try again later.")
                }
                ensureActive()
                search = result
            }
        }
    }

    key(query) {
        LazyColumn(modifier.fillMaxWidth(), contentPadding = PaddingValues(vertical = 8.dp)) {
            when (val result = search) {
                YouTubeSearch.Loading -> item {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Hint("Searching YouTube…")
                    }
                }
                is YouTubeSearch.Error -> item {
                    Column {
                        Hint(result.message)
                        TextButton(onClick = { search = YouTubeSearch.Loading }) { Text("Retry") }
                    }
                }
                is YouTubeSearch.Matches -> {
                    if (result.tracks.isEmpty()) item { Hint("No YouTube matches. Try a different title or artist.") }
                    items(result.tracks, key = { it.id }) { track -> YouTubeRow(track, actions) }
                }
            }
        }
    }
}

@Composable
private fun YouTubeRow(track: Track, actions: SongActions) {
    val focus = LocalFocusManager.current
    val colors = MaterialTheme.colorScheme
    val state = actions.state.value
    val current = state.current?.id == track.id
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClickLabel = "Play ${track.title}") {
                focus.clearFocus()
                actions.playback.play(listOf(track))
            }
            .semantics { if (current) stateDescription = if (state.playing) "Now playing" else "Current song" }
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Cover(track.artwork, 52.dp)
        Column(Modifier.weight(1f)) {
            Text(
                track.title, maxLines = 2, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleMedium, color = if (current) colors.primary else colors.onSurface,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    track.artist.ifBlank { "Unknown channel" }, Modifier.weight(1f, fill = false),
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
                )
                if (track.durationMs > 0) Hint(" · ${duration(track.durationMs)}")
            }
        }
        Icon(Icons.Rounded.PlayArrow, null, tint = colors.primary)
    }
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
