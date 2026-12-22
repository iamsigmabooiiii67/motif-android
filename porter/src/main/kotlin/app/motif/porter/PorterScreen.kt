package app.motif.porter

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.motif.designsystem.MotifMark
import app.motif.designsystem.Sleeve

private val actionSize = Modifier.fillMaxWidth().heightIn(min = 52.dp)

@Composable
internal fun PorterScreen(
    state: PorterState,
    model: PorterViewModel,
    open: (String) -> Unit,
    save: (String) -> Unit,
) {
    val progress = state.progress
    val browsing = state.connected && state.draft == null && progress == null
    val libraryScroll = rememberLazyListState()
    val screenScroll = rememberLazyListState()
    val scroll = if (browsing) libraryScroll else screenScroll
    var filter by remember(state.library?.userId) { mutableStateOf("") }
    val matches = remember(state.library?.owned, filter) {
        state.library?.owned?.filter { it.name.contains(filter.trim(), ignoreCase = true) }
    }
    LaunchedEffect(state.error, state.notice, browsing, state.waiting) {
        if (!browsing || state.error != null || state.notice != null) scroll.scrollToItem(0)
    }
    BackHandler(enabled = progress?.cancellable == true || progress == null && (state.waiting || state.draft != null)) {
        when {
            progress != null -> model.cancel()
            state.waiting -> model.disconnect()
            else -> model.discard()
        }
    }

    Surface(Modifier.fillMaxSize()) {
        Box(Modifier.safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                modifier = Modifier.widthIn(max = 620.dp).fillMaxSize(),
                state = scroll,
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        MotifMark()
                        Text(stringResource(R.string.porter_name), style = MaterialTheme.typography.headlineSmall)
                    }
                }
                if (progress != null) {
                    item { Busy(progress, model::cancel) }
                    return@LazyColumn
                }
                val status = state.error ?: state.notice
                if (status != null) item { Notice(status, error = state.error != null) }
                if (state.connected) {
                    item {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                Text("Spotify", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                                Text(state.library?.displayName ?: "Connected", style = MaterialTheme.typography.titleMedium)
                            }
                            TextButton(onClick = { model.disconnect() }, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text("Disconnect")
                            }
                        }
                        HorizontalDivider()
                    }
                }
                when {
                    state.waiting -> item {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Heading("Finish signing in")
                            Text("Approve access in your browser. If Android asks which app to open, choose Motif Porter.")
                            OutlinedButton(onClick = { model.disconnect() }, modifier = actionSize) { Text("Cancel sign-in") }
                        }
                    }
                    !state.connected -> item { Setup(state.clientId, model, open) }
                    state.draft != null -> item { Ready(state.draft, model::discard, open, save) }
                    else -> choices(state.library, matches, filter, { filter = it }, model, open)
                }
            }
        }
    }
}

@Composable
private fun Setup(id: String, model: PorterViewModel, open: (String) -> Unit) {
    val context = LocalContext.current
    val valid = clientIdPattern.matches(id)
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Spotify to JSON", Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.headlineLarge)
            Sleeve(Modifier.size(92.dp).clearAndSetSemantics { })
        }
        Text("Save the track details from a playlist you own or your Liked Songs. You choose where the file goes.")
        Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Set up a Personal app", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Register this exact redirect URI in the Spotify Developer Dashboard. The app owner needs Premium.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(REDIRECT, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium)
                OutlinedButton(onClick = { copyRedirect(context) }, modifier = actionSize) { Text("Copy redirect URI") }
                TextButton(onClick = { open("https://developer.spotify.com/dashboard") }, modifier = actionSize) {
                    Text("Open Spotify dashboard")
                }
            }
        }
        OutlinedTextField(
            value = id,
            onValueChange = model::editClientId,
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Client ID") },
            supportingText = { Text("Paste the 32-character ID. Never enter the client secret.") },
            isError = id.isNotEmpty() && !valid,
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Done),
        )
        Button(onClick = model::connect, enabled = valid, modifier = actionSize) { Text("Connect to Spotify") }
        Text(
            "Read-only access. Porter keeps your connection encrypted on this device until you disconnect.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TextButton(onClick = { open("https://www.spotify.com/account/apps/") }, modifier = actionSize) {
            Text("Manage access on Spotify")
        }
    }
}

private fun copyRedirect(context: Context) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboard.setPrimaryClip(ClipData.newPlainText("Spotify redirect URI", REDIRECT))
    if (Build.VERSION.SDK_INT < 33) Toast.makeText(context, "Redirect URI copied", Toast.LENGTH_SHORT).show()
}

private fun LazyListScope.choices(
    library: LibraryIndex?,
    matches: List<MusicList>?,
    filter: String,
    changeFilter: (String) -> Unit,
    model: PorterViewModel,
    open: (String) -> Unit,
) {
    item {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Choose a list", Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
            IconButton(onClick = model::refresh) { Icon(Icons.Default.Refresh, contentDescription = "Refresh Spotify playlists") }
        }
    }
    if (library == null) {
        item { OutlinedButton(onClick = model::refresh, modifier = actionSize) { Text("Load library") } }
        return
    }
    item { ListRow(likedSongs, model::prepare, open) }
    item { Text("Playlists you own", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge) }
    if (matches == null) {
        item { OutlinedButton(onClick = model::refresh, modifier = actionSize) { Text("Reload playlists") } }
        return
    }
    if (library.owned.orEmpty().size > 6 || filter.isNotEmpty()) {
        item {
            OutlinedTextField(
                value = filter,
                onValueChange = changeFilter,
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Find a playlist") },
                singleLine = true,
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                trailingIcon = {
                    if (filter.isNotEmpty()) IconButton(onClick = { changeFilter("") }) {
                        Icon(Icons.Default.Close, contentDescription = "Clear playlist search")
                    }
                },
            )
        }
    }
    if (matches.isEmpty()) item {
        Text(if (filter.isNotBlank()) "No playlists match your search." else "No playlists owned by this account.")
    }
    items(matches, key = { it.id.orEmpty() }) { list -> ListRow(list, model::prepare, open) }
}

@Composable
private fun ListRow(list: MusicList, prepare: (MusicList) -> Unit, open: (String) -> Unit) {
    val color = if (list.id == null) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer
    Surface(shape = MaterialTheme.shapes.medium, color = color) {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { open(list.link) }, modifier = Modifier.size(48.dp)) {
                Icon(
                    painterResource(R.drawable.porter_spotify),
                    contentDescription = "Open ${list.name} on Spotify",
                    tint = if (isSystemInDarkTheme()) Color.White else Color.Black,
                )
            }
            Row(
                Modifier.weight(1f)
                    .clickable(role = Role.Button, onClickLabel = "Prepare JSON export") { prepare(list) }
                    .heightIn(min = 72.dp).padding(horizontal = 12.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(list.name, style = MaterialTheme.typography.titleMedium)
                    val summary = when (list.total) {
                        null -> if (list.id == null) "Saved tracks" else "Playlist"
                        1 -> "1 item"
                        else -> "${list.total} items"
                    }
                    Text(summary, style = MaterialTheme.typography.bodyMedium)
                }
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
            }
        }
    }
}

@Composable
private fun Ready(draft: Draft, discard: () -> Unit, open: (String) -> Unit, save: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Heading("Ready to save")
        Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
            Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(draft.list.name, style = MaterialTheme.typography.titleLarge)
                Text(if (draft.written == 1) "1 track" else "${draft.written} tracks", style = MaterialTheme.typography.headlineLarge)
                if (draft.skipped > 0) Text("Skipped ${draft.skipped} unavailable, untitled or non-track items.")
                TextButton(onClick = { open(draft.list.link) }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(
                        painterResource(R.drawable.porter_spotify), contentDescription = null,
                        tint = if (isSystemInDarkTheme()) Color.White else Color.Black,
                    )
                    Text("View on Spotify", Modifier.padding(start = 12.dp))
                }
            }
        }
        Text("The JSON file includes track details and Spotify links. It contains no music or sign-in data.")
        Button(onClick = { save(draft.filename) }, modifier = actionSize) { Text("Save JSON") }
        OutlinedButton(onClick = discard, modifier = actionSize) { Text("Choose another list") }
    }
}

@Composable
private fun Busy(progress: Progress, cancel: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Heading(progress.label)
        if (progress.total > 0) {
            LinearProgressIndicator(progress = { progress.read.toFloat() / progress.total }, modifier = Modifier.fillMaxWidth())
            Text("${progress.read} of ${progress.total} items read")
        } else {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        if (progress.cancellable) OutlinedButton(onClick = cancel, modifier = actionSize) { Text("Cancel") }
    }
}

@Composable
private fun Heading(text: String) {
    Text(text, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
}

@Composable
private fun Notice(message: String, error: Boolean) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        shape = MaterialTheme.shapes.medium,
        color = if (error) colors.errorContainer else colors.tertiaryContainer,
    ) {
        Text(message, Modifier.padding(16.dp), style = MaterialTheme.typography.bodyLarge)
    }
}
