package app.motif.player.browse

import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DateRange
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Star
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.motif.library.Playlist
import app.motif.library.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

@Composable
internal fun LibraryScreen(actions: SongActions, access: MusicAccess, onPlaylist: (Long) -> Unit) {
    var tab by rememberSaveable { mutableStateOf(LibraryTab.Songs) }
    var groupId by rememberSaveable { mutableStateOf<String?>(null) }
    var showAccess by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = groupId != null && !showAccess) { groupId = null }
    if (showAccess) MusicAccessDialog(access) { showAccess = false }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            PageTitle("Library", Modifier.weight(1f))
            if (LocalDensity.current.fontScale > 1.35f) {
                IconButton(onClick = { showAccess = true }) { Icon(Icons.Rounded.Add, "Add music") }
            } else {
                TextButton(onClick = { showAccess = true }) {
                    Icon(Icons.Rounded.Add, null)
                    Spacer(Modifier.width(4.dp))
                    Text("Add music")
                }
            }
        }
        LazyRow(
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(LibraryTab.entries, key = { it.name }) { category ->
                val active = tab == category
                Surface(
                    selected = active, onClick = { tab = category; groupId = null }, shape = CircleShape,
                    color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh,
                ) {
                    Box(Modifier.heightIn(min = 48.dp).padding(horizontal = 18.dp), contentAlignment = Alignment.Center) {
                        Text(category.title, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
        key(tab) {
            if (tab == LibraryTab.Playlists) {
                val lists by actions.library.playlists.collectAsStateWithLifecycle(initialValue = emptyList())
                LazyColumn(Modifier.fillMaxSize(), contentPadding = listPadding) {
                    playlistRows(lists, actions, onPlaylist)
                    item("smart") { SectionTitle("Smart playlists", Modifier.padding(top = 20.dp, bottom = 8.dp)) }
                    items(SmartList.entries, key = { it.id }) { SmartRow(it, onPlaylist) }
                }
            } else {
                SongBrowser(tab, groupId, actions, access) { groupId = it }
            }
        }
    }
}

@Composable
private fun SongBrowser(
    tab: LibraryTab,
    groupId: String?,
    actions: SongActions,
    access: MusicAccess,
    selectGroup: (String?) -> Unit,
) {
    val content by remember(actions.library, tab) {
        actions.library.tracks.map { libraryPage(tab, it) }.flowOn(Dispatchers.Default)
    }.collectAsStateWithLifecycle(initialValue = null)
    val page = content
    if (page == null) {
        Loading()
        return
    }
    val selected = if (groupId == null) null else page.groups.find { it.id == groupId }
    val groupList = rememberLazyListState()
    key(selected?.id) {
        val state = if (selected == null) groupList else rememberLazyListState()
        LazyColumn(Modifier.fillMaxSize(), state = state, contentPadding = listPadding) {
            if (page.songs.isNotEmpty()) {
                access.status?.takeIf(String::isNotBlank)?.let { status -> item("status") { ScanStatus(status) } }
            }
            when {
                page.songs.isEmpty() -> item("empty") {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        SectionTitle("Add your first song")
                        FileButtons(access)
                        ScanOptions(access)
                    }
                }
                tab == LibraryTab.Songs || selected != null -> {
                    val queue = selected?.songs ?: page.songs
                    if (selected != null) item("group") {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = { selectGroup(null) }) {
                                Icon(Icons.AutoMirrored.Rounded.ArrowBack, "All ${tab.title.lowercase()}")
                            }
                            SectionTitle(selected.name, Modifier.weight(1f))
                        }
                    }
                    item("play") {
                        Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Hint(songCount(queue.size), Modifier.weight(1f))
                            PlayButton(queue, actions)
                        }
                    }
                    itemsIndexed(queue, key = { _, song -> "song:${song.id}" }) { index, song ->
                        val detail = if (tab == LibraryTab.Duplicates) copyDetails(song) else null
                        SongRow(song, actions, detail) { actions.playback.play(queue, index) }
                    }
                }
                else -> {
                    if (tab == LibraryTab.Duplicates) item("explanation") {
                        val text = if (page.groups.isEmpty()) "No matching titles and artists found."
                        else "Possible duplicates share a title and artist. Open a group to compare files."
                        Hint(text, Modifier.padding(bottom = 12.dp))
                    }
                    items(page.groups, key = { "group:${it.id}" }) { group ->
                        BrowseRow(group.name, group.subtitle, { selectGroup(group.id) }) {
                            Cover(group.songs.first().artwork, 52.dp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun copyDetails(song: Track): String {
    val size = if (song.size > 0) Formatter.formatShortFileSize(LocalContext.current, song.size) else ""
    return listOf(song.album, size, song.folder, song.uri).filter(String::isNotBlank).joinToString(" · ")
}

internal fun LazyListScope.playlistRows(lists: List<Playlist>, actions: SongActions, onPlaylist: (Long) -> Unit) {
    item("playlists") {
        Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            SectionTitle("Playlists", Modifier.weight(1f))
            if (LocalDensity.current.fontScale > 1.35f) {
                IconButton(onClick = { actions.choosePlaylist(null) }) { Icon(Icons.Rounded.Add, "New playlist") }
            } else {
                TextButton(onClick = { actions.choosePlaylist(null) }) {
                    Icon(Icons.Rounded.Add, null, Modifier.size(20.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("New playlist")
                }
            }
        }
    }
    items(lists, key = { "playlist:${it.id}" }) { list ->
        val source = when {
            list.source == null -> null
            list.source?.startsWith("youtube:playlist:") == true -> "YouTube · Online"
            else -> "Imported"
        }
        BrowseRow(list.name, source, { onPlaylist(list.id) }) {
            Box(Modifier.size(44.dp).background(MaterialTheme.colorScheme.surfaceContainerHigh, RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center) {
                Icon(Icons.AutoMirrored.Rounded.List, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
internal fun SmartRow(list: SmartList, onPlaylist: (Long) -> Unit) {
    val icon = when (list) {
        SmartList.Favorites -> Icons.Rounded.Favorite
        SmartList.Recent -> Icons.Rounded.DateRange
        SmartList.History -> Icons.Rounded.Refresh
        SmartList.MostPlayed -> Icons.Rounded.Star
        SmartList.NeverPlayed -> Icons.Rounded.PlayArrow
    }
    BrowseRow(list.title, null, { onPlaylist(list.id) }) {
        Box(Modifier.size(44.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
            contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
        }
    }
}
