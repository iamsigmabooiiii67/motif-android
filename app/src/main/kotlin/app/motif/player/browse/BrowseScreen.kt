package app.motif.player.browse

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Button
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.motif.designsystem.MotifMark
import app.motif.designsystem.Sleeve
import app.motif.library.Library
import app.motif.library.MusicScanner
import app.motif.library.Track
import app.motif.library.youtubeId
import app.motif.playback.Playback
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

@Composable
fun BrowseScreen(
    section: String,
    library: Library,
    scanner: MusicScanner,
    playback: Playback,
    onSettings: () -> Unit,
    onImport: () -> Unit,
    onDownloads: () -> Unit,
    onPlaylist: (Long) -> Unit,
    onSearch: () -> Unit,
    onSearchFocusChange: (Boolean) -> Unit,
) {
    key(section) {
        MusicPage(library, playback, onPlaylist) { actions ->
            when (section) {
                "search" -> SearchScreen(actions, onSearchFocusChange)
                "library" -> LibraryScreen(actions, rememberMusicAccess(scanner, actions), onPlaylist)
                else -> HomeScreen(actions, rememberMusicAccess(scanner, actions), onSettings, onImport, onDownloads, onPlaylist, onSearch)
            }
        }
    }
}

private data class HomeMusic(val songs: List<Track>, val shelf: SmartList, val recent: List<Track>)

@Composable
private fun HomeScreen(
    actions: SongActions,
    access: MusicAccess,
    onSettings: () -> Unit,
    onImport: () -> Unit,
    onDownloads: () -> Unit,
    onPlaylist: (Long) -> Unit,
    onSearch: () -> Unit,
) {
    val music by remember(actions.library) {
        actions.library.tracks.map { tracks ->
            val shelf = if (tracks.any { it.lastPlayed > 0 }) SmartList.History else SmartList.Recent
            HomeMusic(tracks.filter { it.youtubeId == null }, shelf, shelf.select(tracks).take(8))
        }.flowOn(Dispatchers.Default)
    }.collectAsStateWithLifecycle(initialValue = null)
    val playlists by actions.library.playlists.collectAsStateWithLifecycle(initialValue = emptyList())
    LazyColumn(Modifier.fillMaxSize(), contentPadding = listPadding) {
        item("wordmark") { Wordmark(onSettings, onImport) }
        val home = music ?: return@LazyColumn
        if (home.recent.isEmpty()) {
            item("discover") { DiscoveryHero(onSearch) }
        } else {
            item("recent") { RecentSongs(home, actions) { onPlaylist(home.shelf.id) } }
            item("favorites") { SmartRow(SmartList.Favorites, onPlaylist) }
            item("most-played") { SmartRow(SmartList.MostPlayed, onPlaylist) }
        }
        item("downloads") { DownloadsRow(onDownloads) }
        playlistRows(playlists, actions, onPlaylist)
        item("collection") {
            Spacer(Modifier.height(12.dp))
            val songs = home.songs
            if (songs.isNotEmpty()) {
                SleeveHero("ON THIS DEVICE", songCount(songs.size), access) { PlayButton(songs, actions) }
            } else {
                SectionTitle("On this device", Modifier.padding(bottom = 12.dp))
                FileButtons(access)
            }
        }
        item("access") { Box(Modifier.padding(top = 12.dp)) { ScanOptions(access) } }
    }
}

@Composable
private fun Wordmark(onSettings: () -> Unit, onImport: () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
        val compact = maxWidth < 280.dp * LocalDensity.current.fontScale
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            MotifMark(Modifier.size(38.dp).clearAndSetSemantics {
                if (compact) {
                    contentDescription = "Motif"
                    heading()
                }
            })
            if (compact) Spacer(Modifier.weight(1f)) else {
                Spacer(Modifier.width(10.dp))
                Text(
                    "Motif", Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Black, letterSpacing = (-1.6).sp,
                )
            }
            FilledTonalButton(onClick = onImport, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp)) {
                Text("Import")
            }
            Spacer(Modifier.width(8.dp))
            IconButton(onClick = onSettings) { Icon(Icons.Rounded.Settings, "Settings") }
        }
    }
}

@Composable
private fun DiscoveryHero(onSearch: () -> Unit) {
    SleeveHero("SEARCH YOUTUBE", "First spin") {
        Button(
            onClick = onSearch, modifier = Modifier.heightIn(min = 48.dp),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
        ) {
            Icon(Icons.Rounded.Search, null, Modifier.size(20.dp))
            Spacer(Modifier.width(6.dp))
            Text("Find music")
        }
    }
    Spacer(Modifier.height(12.dp))
}

@Composable
private fun SleeveHero(label: String, title: String, access: MusicAccess? = null, action: @Composable () -> Unit) {
    Surface(
        shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(18.dp)) {
            val scale = LocalDensity.current.fontScale
            val wide = maxWidth >= 500.dp * scale
            val narrow = maxWidth < 264.dp * scale
            val edge = (maxWidth * if (wide) 0.34f else 0.44f).coerceIn(96.dp, 216.dp)
            @Composable fun Headline() {
                Text(
                    label, style = MaterialTheme.typography.labelMedium,
                    letterSpacing = 1.5.sp, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    title, Modifier.semantics { heading() },
                    style = if (wide) MaterialTheme.typography.displayMedium else MaterialTheme.typography.headlineLarge,
                    fontWeight = FontWeight.Black, letterSpacing = (-1).sp,
                )
                Spacer(Modifier.height(12.dp))
                action()
            }
            if (narrow) {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Sleeve(Modifier.size(edge))
                    Spacer(Modifier.height(12.dp))
                    Headline()
                    if (access != null) {
                        Spacer(Modifier.height(12.dp))
                        FileButtons(access)
                    }
                }
            } else {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Column(Modifier.weight(1f)) {
                            Headline()
                            if (wide && access != null) {
                                Spacer(Modifier.height(20.dp))
                                FileButtons(access)
                            }
                        }
                        Sleeve(Modifier.size(edge))
                    }
                    if (!wide && access != null) {
                        Spacer(Modifier.height(18.dp))
                        FileButtons(access)
                    }
                }
            }
        }
    }
}

@Composable
private fun DownloadsRow(onDownloads: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val down = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 90f else -90f
    BrowseRow("Downloads", null, onDownloads) {
        Box(Modifier.size(44.dp).background(colors.tertiaryContainer, CircleShape), contentAlignment = Alignment.Center) {
            Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, Modifier.rotate(down), tint = colors.onTertiaryContainer)
        }
    }
}

@Composable
private fun RecentSongs(home: HomeMusic, actions: SongActions, showAll: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        val title = if (home.shelf == SmartList.History) "Play again" else "Recently added"
        SectionTitle(title, Modifier.weight(1f))
        TextButton(onClick = showAll) { Text("See all") }
    }
    LazyRow(Modifier.padding(top = 6.dp, bottom = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        itemsIndexed(home.recent, key = { _, track -> track.id }) { index, track ->
            Column(Modifier.width(128.dp).clip(RoundedCornerShape(14.dp)).clickable(
                role = Role.Button, onClickLabel = "Play ${track.title}",
            ) { actions.playback.play(home.recent, index) }) {
                Box {
                    Cover(track.artwork, 128.dp)
                    Icon(
                        Icons.Rounded.PlayArrow, null,
                        Modifier.align(Alignment.BottomEnd).padding(8.dp).background(MaterialTheme.colorScheme.surface, CircleShape)
                            .padding(6.dp).size(20.dp), tint = MaterialTheme.colorScheme.onSurface,
                    )
                }
                Text(track.title, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(track.artist.ifBlank { "Unknown artist" }, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
