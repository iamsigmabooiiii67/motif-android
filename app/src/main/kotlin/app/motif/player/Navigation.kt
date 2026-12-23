package app.motif.player

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import app.motif.designsystem.MotifMark
import app.motif.download.DownloadsScreen
import app.motif.lyrics.LyricsScreen
import app.motif.lyrics.PrefetchLyrics
import app.motif.playback.AudioScreen
import app.motif.player.browse.BrowseScreen
import app.motif.player.browse.PlaylistScreen
import app.motif.player.now.PlayerHost
import app.motif.player.now.QueueScreen
import app.motif.transfer.ImportScreen
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable

@Serializable private data class Browse(val section: String)
@Serializable private data class Playlist(val id: Long)
@Serializable private data object Lyrics
@Serializable private data object Queue
@Serializable private data object Audio
@Serializable private data object Settings
@Serializable private data object Transfers
@Serializable private data object Downloads

private enum class Tab(val id: String, @StringRes val title: Int, val icon: ImageVector) {
    Home("home", R.string.home, Icons.Default.Home),
    Library("library", R.string.library, Icons.AutoMirrored.Filled.List),
    Search("search", R.string.search, Icons.Default.Search),
}

@Composable
internal fun MotifNavigation(model: PlayerViewModel, preferences: Preferences) {
    val nav = rememberNavController()
    val back: () -> Unit = { nav.navigateUp() }
    val playlist: (Long) -> Unit = { nav.navigate(Playlist(it)) { launchSingleTop = true } }
    LaunchedEffect(model) { model.connect() }
    LaunchedEffect(model, nav) {
        for (saved in model.playlistLink.results) {
            val destination = nav.currentDestination
            if (destination?.hasRoute<Transfers>() == true) {
                nav.navigate(Playlist(saved.key)) { popUpTo<Transfers> { inclusive = true } }
            } else model.notify("Playlist saved in Library")
            if (saved.skipped > 0) model.notify("Skipped ${saved.skipped} unavailable entries")
        }
    }
    PrefetchLyrics(model.playback)
    WithPlayer(model, nav) {
        Routes(nav, model, preferences, playlist, back)
    }
}

@Composable
private fun Routes(
    nav: NavHostController,
    model: PlayerViewModel,
    preferences: Preferences,
    playlist: (Long) -> Unit,
    back: () -> Unit,
) {
    NavHost(nav, startDestination = Browse(Tab.Home.id), modifier = Modifier.fillMaxSize()) {
        composable<Browse> { entry ->
            val section = entry.toRoute<Browse>().section
            var searchFocused by remember(entry) { mutableStateOf(false) }
            val hideBottomBar = section == Tab.Search.id && searchFocused && WindowInsets.isImeVisible
            val selectTab: (String) -> Unit = { target ->
                if (target != section) {
                    if (target == Tab.Home.id) nav.popBackStack(Browse(Tab.Home.id), inclusive = false)
                    else nav.navigate(Browse(target)) { popUpTo(Browse(Tab.Home.id)) }
                }
            }
            Tabs(section, hideBottomBar, onSelect = selectTab) {
                BrowseScreen(
                    section, model.library, model.scanner, model.playback,
                    onSettings = { nav.navigate(Settings) },
                    onImport = { nav.navigate(Transfers) },
                    onDownloads = { nav.navigate(Downloads) },
                    onPlaylist = playlist,
                    onSearch = { selectTab(Tab.Search.id) },
                    onSearchFocusChange = { searchFocused = it },
                )
            }
        }
        composable<Playlist> { entry ->
            PlaylistScreen(entry.toRoute<Playlist>().id, model.library, model.scanner, model.playback, back)
        }
        composable<Queue> { QueueScreen(model.playback, back) }
        composable<Lyrics> { LyricsScreen(model.playback, back) }
        composable<Audio> { AudioScreen(back) }
        composable<Transfers> {
            val open: (Long) -> Unit = { id ->
                nav.navigate(Playlist(id)) { popUpTo<Transfers> { inclusive = true } }
            }
            ImportScreen(model.library, onPlaylist = open, onBack = back) {
                PlaylistLinkCard(model.playlistLink)
            }
        }
        composable<Downloads> { DownloadsScreen(back) }
        composable<Settings> {
            SettingsScreen(preferences, model, onAudio = { nav.navigate(Audio) }, onBack = back)
        }
    }
}

@Composable
private fun WithPlayer(model: PlayerViewModel, nav: NavHostController, content: @Composable () -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val entry by nav.currentBackStackEntryAsState()
    val destination = entry?.destination
    LaunchedEffect(model, nav) {
        for (request in model.importRequests) {
            expanded = false
            nav.navigate(Transfers) {
                popUpTo(Browse(Tab.Home.id))
                launchSingleTop = true
            }
        }
    }
    LaunchedEffect(model, nav) {
        for (request in model.playerRequests) {
            val active = withTimeoutOrNull(5_000) { model.playback.state.first { it.current != null } }
            if (active != null) {
                nav.popBackStack(Browse(Tab.Home.id), inclusive = false)
                expanded = true
            }
        }
    }
    PlayerHost(
        playback = model.playback,
        library = model.library,
        expanded = expanded,
        onExpandedChange = { expanded = it },
        onQueue = { nav.navigate(Queue) },
        onLyrics = { nav.navigate(Lyrics) },
        onAudio = { nav.navigate(Audio) },
        visible = destination == null || destination.hasRoute<Browse>() || destination.hasRoute<Playlist>(),
    ) { bottomPadding ->
        Box(Modifier.fillMaxSize().padding(bottom = bottomPadding)) { content() }
    }
}

@Composable
private fun Tabs(section: String, hideBottomBar: Boolean, onSelect: (String) -> Unit, content: @Composable () -> Unit) {
    val noInsets = WindowInsets(0, 0, 0, 0)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val rail = maxWidth >= 600.dp || (maxWidth >= 480.dp && maxHeight < 420.dp)
        val showLabels = LocalDensity.current.fontScale < 1.6f && maxHeight >= 420.dp
        val showRailHeader = maxHeight > 440.dp
        Row(Modifier.fillMaxSize()) {
            if (rail) NavigationRail(
                windowInsets = noInsets,
                header = if (showRailHeader) {{
                    Spacer(Modifier.height(20.dp))
                    MotifMark(Modifier.size(44.dp))
                    Spacer(Modifier.height(20.dp))
                }} else null,
            ) {
                Tab.entries.forEach { tab ->
                    val title = stringResource(tab.title)
                    NavigationRailItem(
                        selected = section == tab.id,
                        onClick = { onSelect(tab.id) },
                        icon = { Icon(tab.icon, if (showLabels) null else title) },
                        label = if (showLabels) {{ Text(title) }} else null,
                    )
                }
            }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.weight(1f).widthIn(max = 1200.dp).fillMaxSize()) { content() }
                if (!rail && !hideBottomBar) NavigationBar(windowInsets = noInsets) {
                    Tab.entries.forEach { tab ->
                        val title = stringResource(tab.title)
                        NavigationBarItem(
                            selected = section == tab.id,
                            onClick = { onSelect(tab.id) },
                            icon = { Icon(tab.icon, if (showLabels) null else title) },
                            label = if (showLabels) {{ Text(title) }} else null,
                        )
                    }
                }
            }
        }
    }
}
