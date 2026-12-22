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
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.motif.designsystem.MotifMark
import app.motif.designsystem.Sleeve
import java.net.URI
import java.net.URISyntaxException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

private const val RELEASES = "https://github.com/iamsigmabooiiii67/motif-android/releases"
private val youtubeHosts = setOf("youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com", "youtu.be")
private val playlistId = Regex("(?:PL|EC|OLAK5uy_)[A-Za-z0-9_-]{10,64}")
private val actionSize = Modifier.fillMaxWidth().heightIn(min = 52.dp)

private fun playlistUrl(input: String): String? {
    val text = input.trim()
    // URI rejects malformed authorities and whitespace that a browser-style parser can repair.
    val uri = try {
        URI(text)
    } catch (_: URISyntaxException) {
        return null
    }
    if (uri.host == null || uri.rawUserInfo != null) return null
    val url = text.toHttpUrlOrNull() ?: return null
    if (!url.isHttps || url.port != 443 || url.host !in youtubeHosts) return null
    val path = uri.rawPath.removeSuffix("/")
    if (url.host == "youtu.be") {
        if (!Regex("/[A-Za-z0-9_-]{11}").matches(path)) return null
    } else if (path != "/playlist" && path != "/watch") return null
    val id = url.queryParameterValues("list").singleOrNull() ?: return null
    if (!playlistId.matches(id)) return null
    return "https://www.youtube.com/playlist?list=$id"
}

@Composable
internal fun PorterScreen(
    link: String,
    changeLink: (String) -> Unit,
    send: (String) -> Boolean,
    open: (String) -> Boolean,
    spotify: () -> Unit,
) {
    var invalid by rememberSaveable(link) { mutableStateOf(false) }
    var playerMissing by rememberSaveable { mutableStateOf(false) }
    val field = remember { FocusRequester() }
    val focus = LocalFocusManager.current

    fun submit() {
        val url = playlistUrl(link)
        if (url == null) {
            invalid = true
            field.requestFocus()
            return
        }
        focus.clearFocus()
        playerMissing = !send(url)
    }

    Surface(Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.safeDrawingPadding(), contentAlignment = Alignment.Center) {
            val wide = maxWidth >= 680.dp
            val gutter = if (maxWidth < 360.dp) 16.dp else 24.dp
            val cover = (maxHeight * 0.22f).coerceIn(88.dp, 160.dp)
            val stackedCover = !wide && maxHeight >= 480.dp
            Row(
                modifier = Modifier.widthIn(max = if (wide) 760.dp else 492.dp)
                    .fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = gutter, vertical = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(36.dp),
            ) {
                if (wide) Sleeve(Modifier.size(184.dp).clearAndSetSemantics { })
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    if (stackedCover) Sleeve(Modifier.padding(bottom = 24.dp).size(cover).clearAndSetSemantics { })
                    Text(
                        stringResource(R.string.porter_name),
                        Modifier.semantics { heading() },
                        style = MaterialTheme.typography.headlineLarge,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        "Paste a public YouTube or YouTube Music playlist link.",
                        Modifier.padding(top = 8.dp, bottom = 20.dp),
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = link,
                        onValueChange = changeLink,
                        modifier = Modifier.fillMaxWidth().focusRequester(field),
                        label = { Text("Playlist link") },
                        placeholder = { Text("https://") },
                        singleLine = true,
                        shape = MaterialTheme.shapes.medium,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(onGo = { submit() }),
                        trailingIcon = {
                            if (link.isNotEmpty()) IconButton(onClick = { changeLink("") }) {
                                Icon(Icons.Default.Close, contentDescription = "Clear playlist link")
                            }
                        },
                        isError = invalid,
                        supportingText = if (!invalid) null else {
                            {
                                Text(
                                    "Use a public YouTube HTTPS link with a list= value.",
                                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                )
                            }
                        },
                    )
                    Button(onClick = ::submit, modifier = Modifier.padding(top = 16.dp).then(actionSize)) {
                        Text("Open in Motif", style = MaterialTheme.typography.titleMedium)
                        Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null, modifier = Modifier.padding(start = 8.dp))
                    }
                    Text(
                        "Requires the Motif player. No audio downloads.",
                        Modifier.padding(top = 12.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    TextButton(onClick = spotify, modifier = Modifier.padding(top = 16.dp).heightIn(min = 48.dp)) {
                        Text("Export from Spotify")
                    }
                }
            }
        }
    }
    if (playerMissing) PlayerRequired(open, dismiss = { playerMissing = false })
}

@Composable
private fun PlayerRequired(open: (String) -> Boolean, dismiss: () -> Unit) {
    var browserMissing by rememberSaveable { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("Motif player required") },
        text = {
            if (browserMissing) {
                SelectionContainer { Text("Copy this address into a browser to get the Motif player APK:\n\n$RELEASES") }
            } else {
                Text("Install the Motif player APK from GitHub Releases, then try again to save your playlist.")
            }
        },
        confirmButton = {
            if (!browserMissing) {
                TextButton(onClick = { if (open(RELEASES)) dismiss() else browserMissing = true }) {
                    Text("GitHub Releases")
                }
            }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("Close") } },
    )
}

@Composable
internal fun SpotifyExport(
    state: PorterState,
    model: PorterViewModel,
    open: (String) -> Unit,
    save: (String) -> Unit,
    back: () -> Unit,
) {
    val progress = state.progress
    val idle = progress == null && !state.waiting && state.draft == null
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
    BackHandler(enabled = progress == null || progress.cancellable) {
        when {
            progress != null -> model.cancel()
            state.waiting -> model.disconnect()
            state.draft != null -> model.discard()
            else -> back()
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
                        if (idle) {
                            IconButton(onClick = back) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to playlist link")
                            }
                        } else {
                            MotifMark()
                        }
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
