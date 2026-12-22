package app.motif.player.browse

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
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
    linkCard: @Composable () -> Unit,
) {
    key(section) {
        MusicPage(library, playback, onPlaylist) { actions ->
            when (section) {
                "search" -> SearchScreen(actions)
                "library" -> LibraryScreen(actions, rememberMusicAccess(scanner, actions), onPlaylist)
                else -> HomeScreen(actions, rememberMusicAccess(scanner, actions), onSettings, onImport, onDownloads, onPlaylist, linkCard)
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
    linkCard: @Composable () -> Unit,
) {
    val music by remember(actions.library) {
        actions.library.tracks.map { tracks ->
            val shelf = if (tracks.any { it.lastPlayed > 0 }) SmartList.History else SmartList.Recent
            HomeMusic(tracks.filter { it.youtubeId == null }, shelf, shelf.select(tracks).take(8))
        }.flowOn(Dispatchers.Default)
    }.collectAsStateWithLifecycle(initialValue = null)
    val playlists by actions.library.playlists.collectAsStateWithLifecycle(initialValue = emptyList())
    val songs = music?.songs.orEmpty()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = listPadding) {
        item("wordmark") { Wordmark(onSettings) }
        item("link") { linkCard() }
        if (playlists.isNotEmpty()) playlistRows(playlists, actions, onPlaylist)
        item("shortcuts") {
            SectionTitle("Quick access", Modifier.padding(top = 22.dp, bottom = 12.dp))
            Shortcuts(onImport, onDownloads)
        }
        music?.takeIf { it.recent.isNotEmpty() }?.let { home ->
            item("recent") { RecentSongs(home, actions) { onPlaylist(home.shelf.id) } }
            item("favorites") { SmartRow(SmartList.Favorites, onPlaylist) }
            item("most-played") { SmartRow(SmartList.MostPlayed, onPlaylist) }
        }
        if (playlists.isEmpty()) playlistRows(playlists, actions, onPlaylist)
        item("collection") {
            Spacer(Modifier.height(12.dp))
            if (songs.isNotEmpty()) CollectionHero(songs, actions, access)
            else {
                SectionTitle("On this device", Modifier.padding(bottom = 12.dp))
                FileButtons(access)
            }
        }
        item("access") { Box(Modifier.padding(top = 12.dp)) { ScanOptions(access) } }
    }
}

@Composable
private fun Wordmark(onSettings: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(bottom = 16.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        MotifMark(Modifier.size(38.dp).clearAndSetSemantics { })
        Spacer(Modifier.width(10.dp))
        Text(
            "Motif", Modifier.weight(1f).semantics { heading() },
            style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Black, letterSpacing = (-1.6).sp,
        )
        TextButton(onClick = onSettings, modifier = Modifier.semantics { contentDescription = "Settings" }) {
            Icon(Icons.Rounded.Settings, null)
            if (LocalDensity.current.fontScale <= 1.25f) {
                Spacer(Modifier.width(6.dp))
                Text("Settings")
            }
        }
    }
}

@Composable
private fun CollectionHero(songs: List<Track>, actions: SongActions, access: MusicAccess) {
    Surface(
        shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(18.dp)) {
            val scale = LocalDensity.current.fontScale
            val wide = maxWidth >= 500.dp * scale
            val narrow = maxWidth < 244.dp * scale
            val edge = (maxWidth * if (wide) 0.34f else 0.44f).coerceIn(96.dp, 216.dp)
            @Composable fun Headline() {
                Text(
                    "ON THIS DEVICE", style = MaterialTheme.typography.labelMedium,
                    letterSpacing = 1.5.sp, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    if (songs.isEmpty()) "Add your music" else songCount(songs.size),
                    style = if (wide) MaterialTheme.typography.displaySmall else MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold, letterSpacing = (-0.8).sp,
                )
                if (songs.isNotEmpty()) {
                    Spacer(Modifier.height(12.dp))
                    PlayButton(songs, actions)
                }
            }
            if (narrow) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Sleeve(Modifier.size(edge).align(Alignment.CenterHorizontally))
                    Headline()
                    FileButtons(access)
                }
            } else {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Column(Modifier.weight(1f)) {
                            Headline()
                            if (wide) {
                                Spacer(Modifier.height(20.dp))
                                FileButtons(access)
                            }
                        }
                        Sleeve(Modifier.size(edge))
                    }
                    if (!wide) {
                        Spacer(Modifier.height(18.dp))
                        FileButtons(access)
                    }
                }
            }
        }
    }
}

@Composable
private fun Shortcuts(onImport: () -> Unit, onDownloads: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val down = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 90f else -90f
    @Composable fun Shortcut(title: String, icon: ImageVector, action: () -> Unit, modifier: Modifier, color: Color, angle: Float = 0f) {
        Surface(onClick = action, modifier = modifier, shape = MaterialTheme.shapes.medium, color = color) {
            Row(
                Modifier.heightIn(min = 64.dp).padding(horizontal = 10.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(icon, null, Modifier.rotate(angle))
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            }
        }
    }
    @Composable fun Buttons(modifier: Modifier) {
        Shortcut("Import", Icons.AutoMirrored.Rounded.List, onImport, modifier, colors.secondaryContainer)
        Shortcut("Downloads", Icons.AutoMirrored.Rounded.ArrowForward, onDownloads, modifier, colors.tertiaryContainer, down)
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth < 276.dp * LocalDensity.current.fontScale) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Buttons(Modifier.fillMaxWidth())
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Buttons(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun RecentSongs(home: HomeMusic, actions: SongActions, showAll: () -> Unit) {
    Row(Modifier.padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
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
