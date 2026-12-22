package app.motif.player.browse

import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.motif.library.Library
import app.motif.library.Track
import app.motif.library.youtubeId
import app.motif.playback.Playback
import app.motif.playback.PlaybackState
import coil3.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal val listPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 28.dp)

internal class SongActions(
    val library: Library,
    val playback: Playback,
    val state: State<PlaybackState>,
    val edit: (String) -> Unit,
    val choosePlaylist: (String?) -> Unit,
    private val scope: CoroutineScope,
    private val messages: SnackbarHostState,
) {
    fun message(text: String) {
        scope.launch {
            messages.currentSnackbarData?.dismiss()
            messages.showSnackbar(text)
        }
    }

    fun perform(error: String, task: suspend () -> Unit) {
        scope.launch {
            try {
                task()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                message(error)
            }
        }
    }
}

private enum class Panel { Edit, Choose, Create }

@Composable
internal fun MusicPage(
    library: Library,
    playback: Playback,
    onCreated: ((Long) -> Unit)? = null,
    content: @Composable (SongActions) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val messages = remember { SnackbarHostState() }
    val state = playback.state.collectAsStateWithLifecycle()
    var panel by rememberSaveable { mutableStateOf<Panel?>(null) }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    val actions = remember(library, playback, state) {
        SongActions(
            library, playback, state,
            edit = { selectedId = it; panel = Panel.Edit },
            choosePlaylist = { selectedId = it; panel = if (it == null) Panel.Create else Panel.Choose },
            scope = scope,
            messages = messages,
        )
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Box(Modifier.widthIn(max = 840.dp).fillMaxSize()) {
            content(actions)
            SnackbarHost(messages, Modifier.align(Alignment.BottomCenter))
        }
    }

    val currentPanel = panel ?: return
    val selected = selectedId?.let { id ->
        val tracks by library.tracks.collectAsStateWithLifecycle(initialValue = null)
        val song = tracks?.find { it.id == id }
        if (song == null) {
            if (tracks != null) LaunchedEffect(id) {
                panel = null
                actions.message("This song is no longer in your library.")
            }
            return
        }
        song
    }
    val close = { panel = null }
    when (currentPanel) {
        Panel.Edit -> EditTagsDialog(requireNotNull(selected), actions, close)
        Panel.Choose -> ChoosePlaylistDialog(requireNotNull(selected), actions, { panel = Panel.Create }, close)
        Panel.Create -> CreatePlaylistDialog(selected, actions, onCreated, close)
    }
}

@Composable
internal fun PageTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text, modifier.semantics { heading() },
        style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold,
    )
}

@Composable
internal fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text, modifier.semantics { heading() },
        style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold,
    )
}

@Composable
internal fun Hint(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun Loading() {
    Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(Modifier.size(28.dp))
    }
}

@Composable
internal fun Cover(uri: String?, edge: Dp, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier.size(edge).clip(RoundedCornerShape(edge * 0.14f)).drawBehind {
            drawRect(colors.surfaceContainerHighest)
            val r = size.minDimension * 0.41f
            val center = Offset(size.width * 0.56f, size.height * 0.54f)
            drawCircle(colors.onSurface, r, center)
            for (i in 4..8) {
                drawCircle(colors.surface.copy(alpha = 0.21f), r * i / 9, center, style = Stroke(r / 38))
            }
            drawCircle(colors.primaryContainer, r * 0.36f, center)
            drawCircle(colors.onPrimaryContainer, r * 0.09f, center)
        },
    ) {
        if (!uri.isNullOrBlank()) AsyncImage(
            model = uri,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

@Composable
internal fun BrowseRow(
    title: String,
    subtitle: String?,
    onClick: () -> Unit,
    leading: @Composable () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClick = onClick).heightIn(min = 60.dp).padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        leading()
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (!subtitle.isNullOrBlank()) Hint(subtitle)
        }
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun PlayButton(queue: List<Track>, actions: SongActions, label: String = "Play all") {
    Button(
        onClick = { actions.playback.play(queue) }, enabled = queue.isNotEmpty(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp), modifier = Modifier.heightIn(min = 48.dp),
    ) {
        Icon(Icons.Rounded.PlayArrow, null, Modifier.size(22.dp))
        Spacer(Modifier.width(4.dp))
        Text(label)
    }
}

@Composable
internal fun SongRow(
    track: Track,
    actions: SongActions,
    detail: String? = null,
    remove: (() -> Unit)? = null,
    onPlay: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val state = actions.state.value
    val current = state.current?.id == track.id
    val subtitle = remember(track.id, track.artist, track.durationMs) {
        listOf(track.artist.ifBlank { "Unknown artist" }, duration(track.durationMs), if (track.youtubeId != null) "YouTube" else "")
            .filter(String::isNotBlank).joinToString(" · ")
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).clip(RoundedCornerShape(12.dp))
                .clickable(role = Role.Button, onClickLabel = "Play ${track.title}", onClick = onPlay)
                .semantics { if (current) stateDescription = if (state.playing) "Now playing" else "Current song" }
                .padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            Cover(track.artwork, 48.dp)
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (current) Icon(Icons.Rounded.PlayArrow, null, Modifier.size(18.dp), tint = colors.primary)
                    Text(
                        track.title.ifBlank { "Untitled" }, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        color = if (current) colors.primary else colors.onSurface,
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
                Text(subtitle, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                if (!detail.isNullOrBlank()) Hint(detail)
            }
        }
        IconToggleButton(checked = track.favorite, onCheckedChange = {
            actions.perform("Couldn't update favorites.") { actions.library.toggleFavorite(track.id) }
        }) {
            Icon(
                if (track.favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                if (track.favorite) "Remove ${track.title} from favorites" else "Add ${track.title} to favorites",
                tint = if (track.favorite) colors.primary else colors.onSurfaceVariant,
            )
        }
        SongMenu(track, actions, remove)
    }
}

@Composable
private fun SongMenu(track: Track, actions: SongActions, remove: (() -> Unit)?) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(Icons.Rounded.MoreVert, "More options for ${track.title}")
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            @Composable fun Choice(label: String, action: () -> Unit) {
                DropdownMenuItem(text = { Text(label) }, onClick = { open = false; action() })
            }
            Choice("Play next") {
                actions.playback.enqueue(track, next = true)
                actions.message("Playing next: ${track.title}")
            }
            Choice("Add to queue") {
                actions.playback.enqueue(track)
                actions.message("Added to queue")
            }
            Choice("Add to playlist") { actions.choosePlaylist(track.id) }
            Choice("Edit tags and cover") { actions.edit(track.id) }
            if (remove != null) Choice("Remove from playlist", remove)
        }
    }
}
