package app.motif.download

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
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

/** Inline server sign-in and search. The parent reviews each selection and owns the queue. */
@Composable
fun ServerDownloads(onDownload: (DownloadSource) -> Unit) {
    var kind by rememberSaveable { mutableStateOf(ServerKind.Jellyfin) }
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(
                Icons.Filled.Lock, contentDescription = null, tint = colors.onPrimaryContainer,
                modifier = Modifier.size(36.dp).background(colors.primaryContainer, CircleShape).padding(8.dp),
            )
            Text("Private library", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
        }
        Text(
            "Search your music server and download original files your account can access.",
            style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ServerKind.entries.forEach { option ->
                FilterChip(
                    selected = option == kind,
                    onClick = { kind = option },
                    label = { Text(option.label) },
                    leadingIcon = if (option == kind) {
                        { Icon(Icons.Filled.Check, contentDescription = null, Modifier.size(18.dp)) }
                    } else null,
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }
        }
        key(kind) { ServerPanel(kind, onDownload) }
    }
}

@Composable
private fun ServerPanel(kind: ServerKind, onDownload: (DownloadSource) -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    var account by remember { mutableStateOf<ServerAccount?>(null) }
    var loading by remember { mutableStateOf(true) }
    var unreadable by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    var page by remember { mutableStateOf<ServerPage?>(null) }

    LaunchedEffect(kind) {
        try {
            account = savedServer(context, kind)
        } catch (e: DownloadProblem) {
            unreadable = true
            error = e.explanation
        } finally {
            loading = false
        }
    }
    if (loading) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        return
    }

    fun perform(label: String, action: suspend () -> Unit) {
        if (busy != null) return
        focus.clearFocus()
        busy = label
        error = null
        scope.launch {
            try {
                action()
            } catch (e: DownloadProblem) {
                error = e.explanation
            } finally {
                busy = null
            }
        }
    }

    val connected = account
    val enabled = busy == null
    fun search(number: Int) {
        if (connected == null || query.isBlank()) return
        perform("Searching your library...") { page = searchServer(context, connected, query, number) }
    }

    if (connected == null && !unreadable) {
        ServerSignIn(kind, enabled) { address, token ->
            perform("Checking your account...") { account = connectServer(context, kind, address, token) }
        }
    } else {
        if (connected != null) {
            Text("Connected to ${connected.address.removeSuffix("/")}", style = MaterialTheme.typography.bodyMedium)
            OutlinedTextField(
                value = query,
                onValueChange = {
                    query = it.take(160)
                    page = null
                    error = null
                },
                label = { Text("Track or artist") },
                singleLine = true,
                enabled = enabled,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { search(0) }),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (connected != null) {
                Button(
                    onClick = { search(0) }, enabled = enabled && query.isNotBlank(),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Search library")
                }
            }
            TextButton(
                onClick = {
                    perform("Removing this connection...") {
                        disconnectServer(context, kind)
                        account = null
                        page = null
                        query = ""
                        unreadable = false
                    }
                },
                enabled = enabled,
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text("Disconnect") }
        }
    }
    busy?.let {
        ServerMessage(it)
        LinearProgressIndicator(Modifier.fillMaxWidth())
    }
    error?.let { ServerMessage(it, error = true) }
    page?.let { ServerResults(it, enabled, ::search, onDownload) }
}

@Composable
private fun ServerSignIn(kind: ServerKind, enabled: Boolean, connect: (String, String) -> Unit) {
    var address by remember { mutableStateOf("") }
    // A non-saveable state keeps the key out of the activity bundle and binds it to this address.
    val secret = remember(address) { TextFieldState() }
    val ready = enabled && address.isNotBlank() && secret.text.isNotBlank()
    fun submit() {
        if (!ready) return
        connect(address, secret.text.toString())
        secret.clearText()
    }
    OutlinedTextField(
        value = address,
        onValueChange = { address = it },
        label = { Text("HTTPS server address") },
        supportingText = { Text("Include the server's base path, if it has one.") },
        modifier = Modifier.fillMaxWidth(),
        enabled = enabled,
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Uri, autoCorrectEnabled = false, imeAction = ImeAction.Next,
        ),
        singleLine = true,
    )
    OutlinedSecureTextField(
        state = secret,
        label = { Text(kind.credentialLabel) },
        supportingText = { Text("Encrypted on this device until you disconnect.") },
        textObfuscationMode = TextObfuscationMode.Hidden,
        onKeyboardAction = { submit() },
        enabled = enabled,
        modifier = Modifier.fillMaxWidth(),
    )
    Button(onClick = ::submit, enabled = ready, modifier = Modifier.heightIn(min = 48.dp)) { Text("Connect") }
}

@Composable
private fun ServerResults(
    page: ServerPage, enabled: Boolean, search: (Int) -> Unit, onDownload: (DownloadSource) -> Unit,
) {
    if (page.number > 0 || page.hasNext) {
        ServerMessage("Page ${page.number + 1}")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(
                onClick = { search(page.number - 1) }, enabled = enabled && page.number > 0,
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text("Previous page") }
            TextButton(
                onClick = { search(page.number + 1) }, enabled = enabled && page.hasNext,
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text("Next page") }
        }
    }
    if (page.tracks.isEmpty()) ServerMessage("No downloadable tracks here. Try a different search or page.")
    page.tracks.forEach { track ->
        HorizontalDivider()
        Text(track.title, style = MaterialTheme.typography.titleMedium)
        val details = listOf(track.artist, track.album).filter { it.isNotBlank() }.joinToString(" · ")
        if (details.isNotBlank()) {
            Text(details, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        val format = track.extension.uppercase()
        val byArtist = if (track.artist.isBlank()) "" else " by ${track.artist}"
        OutlinedButton(onClick = { onDownload(track) }, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)) {
            Text("Download $format", Modifier.clearAndSetSemantics {
                contentDescription = "Download ${track.title}$byArtist as $format"
            })
        }
    }
}

@Composable
private fun ServerMessage(text: String, error: Boolean = false) {
    Text(
        text, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodyMedium,
        color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
