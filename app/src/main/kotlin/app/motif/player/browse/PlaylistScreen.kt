package app.motif.player.browse

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.motif.library.Entry
import app.motif.library.Library
import app.motif.library.MusicScanner
import app.motif.library.youtubeId
import app.motif.playback.Playback
import java.text.DateFormat
import java.util.Date

@Composable
fun PlaylistScreen(id: Long, library: Library, scanner: MusicScanner, playback: Playback, onBack: () -> Unit) {
    key(id) {
        MusicPage(library, playback) { actions ->
            val smart = SmartList.entries.find { it.id == id }
            val data by remember(id, library) { library.playlistPage(id, smart) }.collectAsStateWithLifecycle(initialValue = null)
            val page = data
            if (page?.name == null) {
                Column(Modifier.fillMaxSize().padding(12.dp)) {
                    BackButton(onBack)
                    if (page == null) Loading() else Hint("This playlist no longer exists.", Modifier.padding(12.dp))
                }
            } else {
                PlaylistContent(id, page, smart, actions, scanner, onBack)
            }
        }
    }
}

@Composable
private fun BackButton(onBack: () -> Unit) {
    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
}

@Composable
private fun PlaylistContent(
    id: Long,
    page: PlaylistPage,
    smart: SmartList?,
    actions: SongActions,
    scanner: MusicScanner,
    onBack: () -> Unit,
) {
    val name = requireNotNull(page.name)
    val resolver = LocalContext.current.contentResolver
    var adding by rememberSaveable { mutableStateOf(false) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    var removing by rememberSaveable { mutableStateOf<String?>(null) }
    var locating by rememberSaveable { mutableStateOf<String?>(null) }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/vnd.apple.mpegurl")) { uri ->
        if (uri != null) actions.perform("Couldn't export this playlist. Try a different location.") {
            resolver.exportPlaylist(uri, page.queue)
            val skipped = if (page.missing == 0) "" else " · ${page.missing} missing"
            actions.message("Exported ${songCount(page.queue.size)}$skipped")
        }
    }
    val locate = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val key = locating
        locating = null
        if (uri != null) actions.perform("Couldn't link this file. Check access or choose another song.") {
            val position = page.rows.indexOfFirst { it.key == key }
            val original = page.rows.getOrNull(position) ?: error("Entry changed")
            val local = scanner.readFile(uri)
            actions.library.changeEntries(id) { entries ->
                check(entries.getOrNull(position) == original.entry)
                entries.toMutableList().apply { this[position] = original.entry.copy(trackId = local.id) }
            }
            actions.message("Linked ${local.title}")
        }
    }
    if (adding) AddSongsDialog(id, actions) { adding = false }
    if (deleting) ConfirmRemoval(
        title = "Delete playlist?", description = "Delete $name from Motif? Your music files will stay on this device.",
        confirm = "Delete", close = { deleting = false },
    ) {
        actions.library.deletePlaylist(id)
        onBack()
    }
    removing?.let { key ->
        val index = page.rows.indexOfFirst { it.key == key }
        val row = page.rows.getOrNull(index)
        if (row != null) ConfirmRemoval(
            title = "Remove song?", description = "Remove ${row.entry.title} from $name?",
            confirm = "Remove", close = { removing = null },
        ) {
            actions.library.changeEntries(id) { entries ->
                check(entries.getOrNull(index) == row.entry)
                entries.toMutableList().apply { removeAt(index) }
            }
            removing = null
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BackButton(onBack)
            Spacer(Modifier.weight(1f))
            if (page.queue.isNotEmpty()) TextButton(onClick = {
                openActivity(actions) { export.launch(exportName(name)) }
            }) { Text("Export M3U8") }
            if (smart == null) IconButton(onClick = { deleting = true }) {
                Icon(Icons.Rounded.Delete, "Delete playlist")
            }
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = listPadding) {
            item("playlist-header") { PlaylistHeader(page, smart, actions) { adding = true } }
            items(page.rows, key = PlaylistRow::key) { row ->
                val track = page.queue.getOrNull(row.playIndex)
                if (track == null) {
                    MissingSong(row.entry, actions, remove = { removing = row.key }) {
                        openActivity(actions) {
                            locating = row.key
                            locate.launch(audioMimeTypes())
                        }
                    }
                } else {
                    val detail = when (smart) {
                        SmartList.MostPlayed -> if (track.playCount == 1) "1 play" else "${track.playCount} plays"
                        SmartList.History -> DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
                            .format(Date(track.lastPlayed))
                        else -> null
                    }
                    val remove: (() -> Unit)? = if (smart == null) { { removing = row.key } } else null
                    SongRow(track, actions, detail, remove) {
                        actions.playback.play(page.queue, row.playIndex)
                    }
                }
            }
        }
    }
}

@Composable
private fun PlaylistHeader(page: PlaylistPage, smart: SmartList?, actions: SongActions, add: () -> Unit) {
    val cover = remember(page) {
        page.queue.firstNotNullOfOrNull { it.artwork } ?: page.rows.firstNotNullOfOrNull { it.entry.artwork }
    }
    val length = remember(page) { duration(page.queue.sumOf { it.durationMs }) }
    Column(Modifier.padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Cover(cover, 88.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(if (smart == null) "PLAYLIST" else "SMART PLAYLIST",
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                PageTitle(requireNotNull(page.name))
                Hint(listOf(songCount(page.rows.size), length).filter(String::isNotBlank).joinToString(" · "))
            }
        }
        when {
            page.rows.isEmpty() -> Hint(smart?.emptyMessage ?: "Add songs from your library to get started.")
            page.missing > 0 -> Hint("${page.missing} missing. Playback and export skip unresolved songs.")
        }
        if (page.queue.any { it.youtubeId != null }) Hint("YouTube tracks play online. This playlist saves links, not audio files.")
        if (smart == null || page.queue.isNotEmpty()) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                if (page.queue.isNotEmpty()) PlayButton(page.queue, actions)
                if (smart == null) FilledTonalButton(onClick = add, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Rounded.Add, null, Modifier.size(20.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Add songs")
                }
            }
        }
    }
}

@Composable
private fun MissingSong(entry: Entry, actions: SongActions, remove: () -> Unit, locate: () -> Unit) {
    val context = LocalContext.current
    val link = remember(entry.link) { originalLink(entry.link) }
    Surface(
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
        shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(Modifier.padding(start = 12.dp, end = 6.dp, top = 12.dp, bottom = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Cover(entry.artwork, 48.dp)
                Column(Modifier.weight(1f)) {
                    Text(entry.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (entry.artist.isNotBlank()) Hint(entry.artist)
                    Text("Missing file", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelMedium)
                }
                IconButton(onClick = remove) { Icon(Icons.Rounded.Delete, "Remove ${entry.title} from playlist") }
            }
            FlowRow(itemVerticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = locate) { Text("Locate file") }
                if (link != null) TextButton(onClick = {
                    openActivity(actions) {
                        context.startActivity(Intent(Intent.ACTION_VIEW, link).addCategory(Intent.CATEGORY_BROWSABLE))
                    }
                }) { Text("Open ${link.host}", maxLines = 2, overflow = TextOverflow.Ellipsis) }
            }
        }
    }
}

@Composable
private fun ConfirmRemoval(title: String, description: String, confirm: String, close: () -> Unit, remove: suspend () -> Unit) {
    val submission = rememberSubmission()
    AlertDialog(
        onDismissRequest = { if (!submission.busy) close() },
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(description)
                submission.ErrorText()
            }
        },
        dismissButton = { TextButton(close, enabled = !submission.busy) { Text("Cancel") } },
        confirmButton = {
            TextButton(enabled = !submission.busy, onClick = {
                submission.submit("Couldn't update this playlist. Try again.", remove)
            }) { Text(confirm, color = MaterialTheme.colorScheme.error) }
        },
    )
}
