package app.motif.transfer

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.motif.library.Library
import coil3.compose.AsyncImage
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private const val LOGO = "https://developers.soundcloud.com/assets/logo_big_black-d47b355ab3424b49e91892ef82152fa47b253f26aaab5581a1552b838cdd8f3e.png"
private val cloudButton = Modifier.fillMaxWidth().heightIn(min = 48.dp)
private val announcement = Modifier.semantics { liveRegion = LiveRegionMode.Polite }

/** Opens one personal list at a time in the shared playlist matcher. */
@Composable
fun ConnectedImports(onImport: (IncomingPlaylist) -> Unit) = SoundCloudPanel(onImport)

/** Account controls for Settings, shared with the import screen. */
@Composable
fun Accounts() = SoundCloudPanel(null)

@Composable
private fun SoundCloudPanel(onImport: ((IncomingPlaylist) -> Unit)?) {
    val context = LocalContext.current
    val account = remember { SoundCloudAccount.get(context) }
    val state by account.state.collectAsStateWithLifecycle()
    val library = remember { Library.get(context) }
    val playlists by library.playlists.collectAsStateWithLifecycle(initialValue = emptyList())
    val saved = remember(playlists) {
        playlists.mapNotNullTo(hashSetOf()) { it.source?.takeIf { key -> key.startsWith(SOUND_CLOUD_PREFIX) } }
    }
    val scope = rememberCoroutineScope()
    var setup by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }

    Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("SoundCloud", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            when (val status = state) {
                is SoundCloudState.Working -> Progress(status.label)
                is SoundCloudState.SignedOut -> {
                    Text("Match your liked tracks and playlists you own to local music. You'll need a SoundCloud API app and a personal token Worker.")
                    status.detail?.let { Text(it, announcement) }
                    if (status.checkAccess) {
                        TextButton({ context.openPage("https://soundcloud.com/settings") }, cloudButton) {
                            Text("Manage access on SoundCloud")
                        }
                    }
                    OutlinedButton({ setup = true }, cloudButton) { Text("Set up SoundCloud") }
                    if (saved.isNotEmpty()) {
                        TextButton({ confirm = true }, cloudButton) { Text("Remove SoundCloud imports") }
                    }
                }
                is SoundCloudState.Waiting -> {
                    Text("Finish signing in with SoundCloud in your browser.", announcement)
                    OutlinedButton({ account.cancel() }, cloudButton) { Text("Cancel sign-in") }
                }
                is SoundCloudState.Connected -> {
                    val profile = status.profile
                    if (profile == null) {
                        Text(status.problem ?: "Check your SoundCloud profile to continue.", announcement)
                        OutlinedButton(account::retryProfile, cloudButton) { Text("Retry profile") }
                    } else {
                        ProfileLink(profile)
                        if (onImport == null) {
                            Text("Use Import playlists to choose a list or re-sync it.")
                        } else {
                            CloudSources(account, profile, saved, onImport)
                        }
                    }
                    TextButton({ confirm = true }, cloudButton) { Text("Disconnect SoundCloud") }
                }
                SoundCloudState.NeedsCleanup -> {
                    Text("Motif couldn't access or clear all SoundCloud data. Check device storage and remove the connection.",
                        announcement, color = MaterialTheme.colorScheme.error)
                    OutlinedButton({ confirm = true }, cloudButton) { Text("Remove connection and imports") }
                }
            }
        }
    }
    if (setup) SetupDialog(onDismiss = { setup = false }) { config ->
        setup = false
        scope.launch {
            val uri = account.start(config) ?: return@launch
            if (!context.openPage(uri.toString())) account.cancel("Couldn't open a browser.")
        }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("Remove SoundCloud data?") },
        text = {
            Text("This disconnects the account and removes all SoundCloud imports and any unfinished SoundCloud review from Motif. Your music files and lists on SoundCloud stay in place.",
                Modifier.verticalScroll(rememberScrollState()))
        },
        confirmButton = {
            TextButton({
                confirm = false
                account.disconnect()
            }) {
                Text("Remove", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton({ confirm = false }) { Text("Cancel") } },
    )
}

@Composable
private fun SetupDialog(onDismiss: () -> Unit, onConnect: (SoundCloudSetup) -> Unit) {
    val context = LocalContext.current
    var client by remember { mutableStateOf("") }
    var endpoint by remember { mutableStateOf("") }
    var key by remember { mutableStateOf("") }
    val clientOk = SoundCloudSetup.validClient(client)
    val endpointOk = SoundCloudSetup.validEndpoint(endpoint)
    val keyOk = SoundCloudSetup.validKey(key)
    val keyboard = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Next)

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn)) {
        Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("Connect SoundCloud", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                Text("Register this redirect URI in your SoundCloud app, then set up the Worker in server/README.md.")
                SelectionContainer { Text(SOUND_CLOUD_REDIRECT, style = MaterialTheme.typography.bodyMedium) }
                OutlinedButton({ context.openPage("https://soundcloud.com/you/apps") }, cloudButton) {
                    Text("Your SoundCloud apps")
                }
                OutlinedTextField(
                    client, { client = it.trim() }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("SoundCloud client ID") }, keyboardOptions = keyboard,
                    supportingText = {
                        Text(if (client.isNotEmpty() && !clientOk) "Check the ID for spaces or punctuation."
                            else "Keep the client secret on your Worker.")
                    },
                    isError = client.isNotEmpty() && !clientOk,
                )
                OutlinedTextField(
                    endpoint, { endpoint = it.trim() }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("Worker URL") }, keyboardOptions = keyboard.copy(keyboardType = KeyboardType.Uri),
                    supportingText = { Text("Use your own https://host/token address.") },
                    isError = endpoint.isNotEmpty() && !endpointOk,
                )
                OutlinedTextField(
                    key, { key = it.trim() }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("Worker key") }, visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                    supportingText = { Text("The 64 hex characters you generated for MOTIF_KEY.") },
                    isError = key.isNotEmpty() && !keyOk,
                )
                Text("Your Worker exchanges sign-in codes and refresh tokens. Motif reads your profile and selected lists to match tracks locally. Disconnect in Settings to delete the imports.",
                    style = MaterialTheme.typography.bodyMedium)
                Button({ onConnect(SoundCloudSetup(client, endpoint, key)) }, cloudButton,
                    enabled = clientOk && endpointOk && keyOk) { Text("Connect with SoundCloud") }
                TextButton(onDismiss, cloudButton) { Text("Cancel") }
            }
        }
    }
}

@Composable
private fun ProfileLink(profile: SoundCloudProfile) {
    val context = LocalContext.current
    var failed by remember { mutableStateOf(false) }
    Surface(color = Color(0xFFFF5500), shape = MaterialTheme.shapes.medium) {
        Column(
            cloudButton.clickable(role = Role.Button, onClickLabel = "View profile on SoundCloud") {
                context.openPage(profile.link)
            }.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (!failed) AsyncImage(
                model = LOGO, contentDescription = null, modifier = Modifier.size(150.dp, 18.dp),
                onError = { failed = true },
            )
            Text("View ${profile.name} on SoundCloud", color = Color.Black, style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
private fun CloudSources(
    account: SoundCloudAccount,
    profile: SoundCloudProfile,
    saved: Set<String>,
    onImport: (IncomingPlaylist) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var picker by remember { mutableStateOf<List<SoundCloudList>?>(null) }
    var preview by remember { mutableStateOf<IncomingPlaylist?>(null) }
    var progress by remember { mutableStateOf<String?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    fun fetch(label: String, action: suspend () -> Unit) {
        if (progress != null) return
        progress = label
        error = null
        job = scope.launch {
            try {
                action()
            } catch (e: Exception) {
                error = e.soundCloudMessage()
            } finally {
                progress = null
            }
        }
    }

    fun choose(list: SoundCloudList) {
        picker = null
        fetch("Reading ${list.name}") { preview = account.read(profile) { load(list) } }
    }

    Text("Transfer track details and links. Motif skips blocked and preview-only tracks. Re-sync to review changes before saving.",
        style = MaterialTheme.typography.bodyMedium)
    error?.let { Text(it, announcement, color = MaterialTheme.colorScheme.error) }
    val label = progress
    if (label != null) {
        Progress(label)
        OutlinedButton({ job?.cancel() }, cloudButton) { Text("Cancel transfer") }
    } else {
        Button({ choose(profile.likes) }, cloudButton) {
            Text(if (profile.likes.source in saved) "Re-sync liked tracks" else "Import liked tracks")
        }
        OutlinedButton({
            fetch("Reading your playlists") {
                picker = account.read(profile) { playlists() }
            }
        }, cloudButton) { Text("Choose a playlist") }
    }
    picker?.let { lists -> PlaylistPicker(lists, saved, { picker = null }, ::choose) }
    preview?.let { list ->
        TrackPreview(list, { preview = null }) {
            preview = null
            onImport(list)
        }
    }
}

@Composable
private fun PlaylistPicker(
    lists: List<SoundCloudList>,
    saved: Set<String>,
    close: () -> Unit,
    choose: (SoundCloudList) -> Unit,
) {
    val context = LocalContext.current
    Dialog(onDismissRequest = close) {
        Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 600.dp), contentPadding = PaddingValues(20.dp)) {
                item {
                    Text("Your SoundCloud playlists", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                    if (lists.isEmpty()) Text("No playlists you own are available to this app.")
                    TextButton(close, cloudButton) { Text("Cancel") }
                }
                items(lists, key = { it.source }) { list ->
                    val action = if (list.source in saved) "Re-sync" else "Import"
                    HorizontalDivider()
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(
                            Modifier.weight(1f).clickable(role = Role.Button, onClickLabel = "$action ${list.name}") {
                                choose(list)
                            }.heightIn(min = 48.dp).padding(vertical = 12.dp),
                        ) {
                            Text(list.name, style = MaterialTheme.typography.titleMedium)
                            val count = list.count?.let { if (it == 1) " · 1 track" else " · $it tracks" }.orEmpty()
                            Text("$action$count", color = MaterialTheme.colorScheme.primary)
                        }
                        TextButton(
                            { context.openPage(list.link) },
                            Modifier.semantics { contentDescription = "Open ${list.name} on SoundCloud" },
                        ) { Text("Open") }
                    }
                }
            }
        }
    }
}

@Composable
private fun TrackPreview(list: IncomingPlaylist, close: () -> Unit, review: () -> Unit) {
    val context = LocalContext.current
    Dialog(onDismissRequest = close) {
        Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 600.dp), contentPadding = PaddingValues(20.dp)) {
                item {
                    Text(list.name, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                    val detail = if (list.entries.isEmpty()) {
                        "No eligible tracks. Saving this list will leave it empty."
                    } else {
                        "${list.entries.size} available · Tap a title to open SoundCloud."
                    }
                    Text(detail, Modifier.padding(vertical = 8.dp))
                    Button(review, cloudButton) { Text("Review local matches") }
                    TextButton(close, cloudButton) { Text("Cancel") }
                }
                items(list.entries) { entry ->
                    HorizontalDivider()
                    Column(cloudButton.clickable(role = Role.Button, onClickLabel = "Open on SoundCloud") {
                        entry.link?.let { context.openPage(it) }
                    }.padding(vertical = 12.dp)) {
                        Text(entry.title, style = MaterialTheme.typography.titleMedium)
                        Text("Uploaded by ${entry.artist}", style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
    }
}

@Composable
private fun Progress(label: String) {
    Text(label, announcement)
    LinearProgressIndicator(Modifier.fillMaxWidth())
}

private fun Context.openPage(url: String): Boolean {
    val uri = Uri.parse(url)
    if (uri.scheme != "https") return false
    try {
        startActivity(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE))
        return true
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(this, "Install a browser to open SoundCloud.", Toast.LENGTH_SHORT).show()
    } catch (_: SecurityException) {
        Toast.makeText(this, "Can't open this page on this device.", Toast.LENGTH_SHORT).show()
    }
    return false
}
