package app.motif.lyrics

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.motif.library.Track
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive

@Composable
internal fun LyricMatches(choices: List<Sheet>, onChoose: (Sheet) -> Unit) {
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        matches(choices, onChoose)
    }
}

@Composable
internal fun LyricsSearch(
    track: Track,
    store: LyricsStore,
    choices: List<Sheet>,
    online: Boolean,
    saving: Boolean,
    onChoose: (Sheet) -> Unit,
) {
    val focus = LocalFocusManager.current
    var query by rememberSaveable { mutableStateOf("${track.title} ${track.artist}".trim()) }
    var submitted by rememberSaveable { mutableStateOf("") }
    var attempt by remember { mutableIntStateOf(0) }
    var results by remember { mutableStateOf<List<Sheet>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val searching = online && submitted.isNotEmpty() && results == null && error == null
    fun search() {
        if (!online || saving || searching || query.isBlank()) return
        focus.clearFocus()
        results = null
        error = null
        submitted = query.trim()
        attempt++
    }
    LaunchedEffect(submitted, attempt, online) {
        if (!online || submitted.isEmpty()) return@LaunchedEffect
        try {
            val found = store.search(submitted)
            ensureActive()
            results = found
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            ensureActive()
            error = (failure as? IOException)?.message ?: "Couldn't search LRCLIB. Try again."
        }
    }
    LazyColumn(
        Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (online) {
            item {
                OutlinedTextField(
                    value = query,
                    onValueChange = {
                        query = it
                        submitted = ""
                        error = null
                        results = null
                    },
                    enabled = !saving,
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("Song title or artist") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { search() }),
                    trailingIcon = {
                        IconButton(
                            onClick = ::search,
                            modifier = Modifier.size(48.dp),
                            enabled = query.isNotBlank() && !searching && !saving,
                        ) { Icon(Icons.Default.Search, "Search LRCLIB") }
                    },
                )
            }
        } else {
            item { LyricsPreference() }
        }
        val visible = if (online && submitted.isNotEmpty()) results.orEmpty() else choices
        when {
            saving || searching -> item {
                LinearProgressIndicator(Modifier.fillMaxWidth().semantics {
                    contentDescription = if (saving) "Saving lyrics" else "Searching LRCLIB"
                })
            }
            online && error != null -> item {
                Text(error.orEmpty(), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
            }
            visible.isNotEmpty() -> matches(visible, onChoose)
            online && results != null -> item {
                Text("No matches. Try a shorter title or leave out the artist.", Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
            online -> item { Text("Search LRCLIB, then choose a version to keep with this song.") }
            else -> Unit
        }
    }
}

private fun LazyListScope.matches(choices: List<Sheet>, onChoose: (Sheet) -> Unit) {
    item {
        Text(
            "Choose a match (${choices.size})",
            Modifier.semantics {
                heading()
                liveRegion = LiveRegionMode.Polite
            },
            style = MaterialTheme.typography.titleMedium,
        )
    }
    items(choices.size) { index ->
        val sheet = choices[index]
        Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Column(
                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .clickable(role = Role.Button, onClickLabel = "Use these lyrics for this song") { onChoose(sheet) }
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(sheet.title, style = MaterialTheme.typography.titleMedium)
                if (sheet.artist.isNotBlank()) Text(sheet.artist, style = MaterialTheme.typography.bodyMedium)
                Text(sheet.description(), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                if (sheet.plain.isNotBlank()) {
                    Text(
                        sheet.plain.take(180), style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
