package app.motif.download

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/** Inline section. The downloads screen owns scrolling and the transfer queue. */
@Composable
fun Catalogs(onDownload: (DownloadSource) -> Unit) {
    var catalog by rememberSaveable { mutableStateOf(MusicCatalog.Archive) }
    var query by rememberSaveable { mutableStateOf("") }
    var clientId by remember(catalog) { mutableStateOf("") }
    var submitted by remember(catalog, query, clientId) { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val canSearch = query.isNotBlank() && (catalog == MusicCatalog.Archive || clientId.isNotBlank())
    val search: () -> Unit = {
        if (canSearch) {
            focus.clearFocus()
            submitted = true
        }
    }

    Column(
        Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        CatalogHeading()
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MusicCatalog.entries.forEach { option ->
                FilterChip(
                    selected = option == catalog,
                    onClick = { catalog = option },
                    label = { Text(option.label) },
                    leadingIcon = if (option == catalog) {
                        { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(18.dp)) }
                    } else null,
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }
        }
        if (catalog == MusicCatalog.Jamendo) {
            OutlinedTextField(
                value = clientId,
                onValueChange = { clientId = it.trim().take(128) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Jamendo client ID") },
                supportingText = { Text("Use your app's client ID. Motif sends it only to Jamendo and doesn't save it.") },
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Ascii,
                    autoCorrectEnabled = false,
                    imeAction = ImeAction.Next,
                ),
                singleLine = true,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CatalogLink("Get a client ID", "https://devportal.jamendo.com/")
                CatalogLink("API terms", "https://devportal.jamendo.com/api_terms_of_use")
            }
        }
        OutlinedTextField(
            value = query,
            onValueChange = { query = it.take(160) },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Title, artist or genre") },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { search() }),
            singleLine = true,
        )
        if (!submitted) {
            Button(onClick = search, enabled = canSearch, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Search ${catalog.label}")
            }
        } else {
            TextButton(onClick = { submitted = false }, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Close results")
            }
            var expanded by remember { mutableStateOf<String?>(null) }
            CatalogList(
                loading = "Searching ${catalog.label}...",
                empty = "No matching Creative Commons downloads. Try another title, artist or genre.",
                more = "Show more results",
                fetch = { searchCatalog(catalog, query.trim(), clientId) },
            ) { entry ->
                key(entry.id) {
                    CatalogResult(
                        catalog = catalog,
                        entry = entry,
                        clientId = clientId,
                        expanded = expanded == entry.id,
                        toggle = { expanded = if (expanded == entry.id) null else entry.id },
                        onDownload = onDownload,
                    )
                }
            }
        }
    }
}

@Composable
private fun CatalogHeading() {
    val colors = MaterialTheme.colorScheme
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.size(36.dp)) {
            val radius = size.minDimension / 2
            drawCircle(colors.onSurface, radius)
            drawCircle(colors.surface, radius * 0.79f, style = Stroke(1.dp.toPx()))
            drawCircle(colors.primary, radius * 0.38f, center + Offset(radius * 0.08f, 0f))
            drawCircle(colors.onPrimary, radius * 0.09f)
        }
        Text("Music catalogs", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
    }
    Text(
        "Find Creative Commons music for personal listening. Open a license to see its terms.",
        style = MaterialTheme.typography.bodyMedium,
        color = colors.onSurfaceVariant,
    )
}

private sealed interface Lookup<out T> {
    data object Loading : Lookup<Nothing>
    data class Failed(val message: String) : Lookup<Nothing>
    data class Results<T>(val items: List<T>) : Lookup<T>
}

@Composable
private fun <T> CatalogList(
    loading: String,
    empty: String,
    more: String,
    fetch: suspend () -> List<T>,
    row: @Composable (T) -> Unit,
) {
    var attempt by remember { mutableIntStateOf(0) }
    val state by produceState<Lookup<T>>(Lookup.Loading, attempt) {
        value = Lookup.Loading
        value = try {
            Lookup.Results(fetch())
        } catch (e: CatalogError) {
            Lookup.Failed(e.reason)
        }
    }
    when (val result = state) {
        Lookup.Loading -> {
            CatalogNotice(loading)
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        is Lookup.Failed -> {
            CatalogNotice(result.message, error = true)
            TextButton(onClick = { attempt++ }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Try again") }
        }
        is Lookup.Results -> {
            var visible by remember { mutableIntStateOf(5) }
            if (result.items.isEmpty()) CatalogNotice(empty)
            result.items.take(visible).forEach { row(it) }
            if (result.items.size > visible) {
                TextButton(onClick = { visible += 5 }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("$more (${result.items.size - visible} left)")
                }
            }
        }
    }
}

@Composable
private fun CatalogResult(
    catalog: MusicCatalog,
    entry: CatalogEntry,
    clientId: String,
    expanded: Boolean,
    toggle: () -> Unit,
    onDownload: (DownloadSource) -> Unit,
) {
    HorizontalDivider()
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(entry.title, style = MaterialTheme.typography.titleMedium)
        Text(entry.artist, style = MaterialTheme.typography.bodyMedium)
        val album = entry.jamendoTrack?.album.orEmpty()
        if (album.isNotBlank() && album != entry.title) {
            Text(album, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CatalogLink(catalog.label, entry.page, "Open ${entry.title} on ${catalog.label}")
            CatalogLink(entry.license.label, entry.license.url, "${entry.license.label} license for ${entry.title}")
        }
        if (catalog == MusicCatalog.Jamendo) {
            JamendoButton(entry, clientId, onDownload)
        } else {
            val action = if (expanded) "Hide tracks" else "Show tracks"
            OutlinedButton(onClick = toggle, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(action, Modifier.clearAndSetSemantics { contentDescription = "$action for ${entry.title}" })
            }
            if (expanded) {
                CatalogList(
                    loading = "Checking available files...",
                    empty = "No public MP3, FLAC or Ogg Vorbis files under this license.",
                    more = "Show more files",
                    fetch = { archiveDownloads(entry) },
                ) { track ->
                    Column(Modifier.padding(start = 12.dp, top = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(track.title, style = MaterialTheme.typography.titleSmall)
                        if (track.artist != entry.artist) Text(track.artist, style = MaterialTheme.typography.bodyMedium)
                        DownloadButton(track.title, track.extension) { onDownload(track) }
                    }
                }
            }
        }
    }
}

@Composable
private fun JamendoButton(entry: CatalogEntry, clientId: String, onDownload: (DownloadSource) -> Unit) {
    val scope = rememberCoroutineScope()
    val send by rememberUpdatedState(onDownload)
    var checking by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    DownloadButton(entry.title, "mp3", checking) {
        if (checking) return@DownloadButton
        checking = true
        error = null
        scope.launch {
            try {
                val source = jamendoDownload(entry, clientId)
                send(source)
            } catch (e: CatalogError) {
                error = e.reason
            } finally {
                checking = false
            }
        }
    }
    error?.let { CatalogNotice(it, error = true) }
}

@Composable
private fun DownloadButton(title: String, extension: String, checking: Boolean = false, onClick: () -> Unit) {
    val format = extension.uppercase()
    OutlinedButton(onClick = onClick, enabled = !checking, modifier = Modifier.heightIn(min = 48.dp)) {
        Text(
            if (checking) "Checking permission..." else "Download $format",
            Modifier.clearAndSetSemantics {
                contentDescription = if (checking) "Checking permission for $title" else "Download $title as $format"
            },
        )
    }
}

@Composable
private fun CatalogLink(label: String, url: String, description: String = label) {
    val handler = LocalUriHandler.current
    var failed by remember(url) { mutableStateOf(false) }
    TextButton(
        onClick = {
            failed = try {
                handler.openUri(url)
                false
            } catch (_: IllegalArgumentException) {
                true
            } catch (_: SecurityException) {
                true
            }
        },
        modifier = Modifier.heightIn(min = 48.dp),
    ) {
        Text(label, Modifier.clearAndSetSemantics { contentDescription = description })
    }
    if (failed) SelectionContainer { CatalogNotice("Couldn't open a browser. Copy this link: $url", error = true) }
}

@Composable
private fun CatalogNotice(text: String, error: Boolean = false) {
    Text(
        text,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyMedium,
    )
}
