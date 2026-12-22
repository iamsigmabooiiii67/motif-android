package app.motif.lyrics

import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.LongState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import app.motif.library.Track
import app.motif.playback.Playback
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private enum class Panel { Settings, Search, Editor }

/** Full-page lyrics tied to the current item in the player's queue. */
@Composable
fun LyricsScreen(playback: Playback, onBack: () -> Unit) {
    val state by playback.state.collectAsStateWithLifecycle()
    val track = state.current
    val export = rememberLyricsExport()
    var fullscreen by rememberSaveable { mutableStateOf(false) }
    Surface(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 760.dp).fillMaxSize()) {
                if (track == null) {
                    LyricsHeader(onBack, null)
                    EmptyLyrics("Nothing playing", "Play a song to see its lyrics.")
                } else {
                    LyricWindow(fullscreen)
                    key(track.id) {
                        SongLyrics(track, playback, state.playing, fullscreen, { fullscreen = !fullscreen }, export, onBack)
                    }
                }
            }
        }
    }
}

@Composable
private fun LyricWindow(fullscreen: Boolean) {
    val view = LocalView.current
    val window = LocalActivity.current?.window
    DisposableEffect(view) {
        val previous = view.keepScreenOn
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = previous }
    }
    if (fullscreen && window != null) {
        DisposableEffect(view, window) {
            val controller = WindowCompat.getInsetsController(window, view)
            val insets = ViewCompat.getRootWindowInsets(view)
            val previous = controller.systemBarsBehavior
            val status = WindowInsetsCompat.Type.statusBars()
            val navigation = WindowInsetsCompat.Type.navigationBars()
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(status or navigation)
            onDispose {
                controller.systemBarsBehavior = previous
                if (insets?.isVisible(status) != false) controller.show(status)
                if (insets?.isVisible(navigation) != false) controller.show(navigation)
            }
        }
    }
}

@Composable
private fun playbackPosition(playback: Playback): LongState {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val position = remember(playback) { mutableLongStateOf(playback.positionMs()) }
    LaunchedEffect(playback, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                withFrameNanos { position.longValue = playback.positionMs() }
            }
        }
    }
    return position
}

@Composable
private fun ColumnScope.SongLyrics(
    track: Track,
    playback: Playback,
    playing: Boolean,
    fullscreen: Boolean,
    onFullscreen: () -> Unit,
    onExport: (Int) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val store = remember(context) { LyricsStore.get(context) }
    val position = playbackPosition(playback)
    val settings = lyricSettings(track.id)
    if (settings == null) {
        LyricsHeader(onBack, null)
        return
    }
    val bluetooth = bluetoothAudio()
    val outputDelay = if (bluetooth) settings.bluetoothMs else 0
    val scope = rememberCoroutineScope()
    var panel by rememberSaveable { mutableStateOf<Panel?>(null) }
    var lookup by remember { mutableStateOf<Lookup?>(null) }
    var chosen by remember { mutableStateOf<Sheet?>(null) }
    var saving by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }

    LaunchedEffect(track, settings.online, attempt, chosen, saving) {
        if (chosen != null || saving) return@LaunchedEffect
        lookup = null
        val result = try {
            store.lookup(track, settings.online)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            Lookup(error = "Couldn't load lyrics. Check the song file or your connection and try again.")
        }
        ensureActive()
        lookup = result
    }

    val sheet = chosen ?: lookup?.sheet
    val matches = lookup?.choices.orEmpty()
    fun useSheet(selected: Sheet) {
        chosen = selected
        panel = null
    }
    fun choose(selected: Sheet) {
        if (saving) return
        saving = true
        scope.launch {
            try {
                store.save(track, selected)
                ensureActive()
                useSheet(selected)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Toast.makeText(context, "Couldn't save these lyrics. Try again.", Toast.LENGTH_LONG).show()
            } finally {
                saving = false
            }
        }
    }

    if (fullscreen) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onFullscreen, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Default.Close, "Exit full screen")
            }
            Text(track.title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            PlayButton(playing, playback::toggle)
        }
    } else {
        LyricsHeader(onBack, sheet) {
            IconButton(onClick = { panel = Panel.Search }, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Default.Search, "Find lyrics and view matches")
            }
            IconButton(onClick = { panel = Panel.Settings }, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Default.Settings, "Lyric size, timing and online settings")
            }
        }
    }

    Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
        when {
            saving || (lookup == null && sheet == null) -> CircularProgressIndicator(
                Modifier.semantics { contentDescription = if (saving) "Saving lyrics" else "Looking for lyrics" },
            )
            sheet == null && matches.isNotEmpty() -> LyricMatches(matches, ::choose)
            sheet != null && !sheet.instrumental && (sheet.lines.isNotEmpty() || sheet.plain.isNotBlank()) -> {
                key(sheet) {
                    LyricLines(sheet, settings.sizeSp, position, settings.songMs + outputDelay) { time ->
                        // Output latency affects when the line is heard, not the media timestamp.
                        val end = track.durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE
                        playback.seek((time + settings.songMs).coerceIn(0L, end))
                    }
                }
            }
            else -> {
                val instrumental = sheet?.instrumental == true
                EmptyLyrics(
                    if (instrumental) "Instrumental" else "No lyrics found",
                    when {
                        instrumental -> "This version is marked as instrumental."
                        !lookup?.error.isNullOrBlank() -> lookup?.error.orEmpty()
                        !settings.online -> "No local lyrics for this song. Turn on online lyrics to search LRCLIB."
                        else -> "Try a different spelling or add your own words."
                    },
                ) {
                    if (!settings.online) LyricsPreference()
                    if (settings.online) {
                        Button(onClick = { panel = Panel.Search }, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text("Find lyrics")
                        }
                    }
                    TextButton(onClick = { panel = Panel.Editor }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text("Add lyrics and timing")
                    }
                    if (!instrumental) {
                        TextButton(onClick = { attempt++ }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Try again") }
                    }
                }
            }
        }
    }
    if (!fullscreen) {
        TrackBar(track, playing, position, playback::toggle, { panel = Panel.Editor }, onFullscreen)
    }
    when (panel) {
        Panel.Settings -> LyricsPanel("Lyric settings", { panel = null }) {
            LyricControls(track.id, settings, bluetooth, sheet?.lines.orEmpty(), position)
        }
        Panel.Search -> LyricsPanel("Find lyrics", { panel = null }, busy = saving) {
            LyricsSearch(track, store, matches, settings.online, saving, ::choose)
        }
        Panel.Editor -> LyricsEditor(
            track, sheet, playback, playing, position, settings.songMs, outputDelay,
            onExport = onExport, onDismiss = { panel = null }, onSaved = ::useSheet,
        )
        null -> Unit
    }
}

internal fun Sheet.description(): String {
    val kind = when {
        instrumental -> "Instrumental"
        lines.isEmpty() -> "Plain text"
        lines.any { it.words.isNotEmpty() } -> "Word sync"
        else -> "Line sync"
    }
    return if (source.isBlank()) kind else "$kind · $source"
}

@Composable
private fun LyricsHeader(onBack: () -> Unit, sheet: Sheet?, actions: @Composable () -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
        Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
            Text("Lyrics", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            if (sheet != null) {
                Text(
                    remember(sheet) { sheet.description() },
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        actions()
    }
}

@Composable
private fun EmptyLyrics(title: String, detail: String, actions: @Composable () -> Unit = {}) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Canvas(Modifier.size(96.dp)) {
            drawCircle(colors.surfaceContainerHighest)
            repeat(5) { drawCircle(colors.outlineVariant, (28 + 4 * it).dp.toPx(), style = Stroke(1.dp.toPx())) }
            drawCircle(colors.primary, 20.dp.toPx(), center + Offset(2.dp.toPx(), -2.dp.toPx()))
            drawCircle(colors.onPrimary, 4.dp.toPx())
        }
        Text(title, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        Text(detail, color = colors.onSurfaceVariant, textAlign = TextAlign.Center)
        actions()
    }
}

@Composable
private fun TrackBar(
    track: Track,
    playing: Boolean,
    position: LongState,
    onPlay: () -> Unit,
    onEdit: () -> Unit,
    onFullscreen: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(color = colors.surfaceContainerLow) {
        Row(
            Modifier.fillMaxWidth().drawBehind {
                if (track.durationMs > 0) {
                    val progress = (position.longValue.toFloat() / track.durationMs).coerceIn(0f, 1f)
                    drawRect(colors.surfaceContainerHighest, size = Size(size.width, 2.dp.toPx()))
                    drawRect(colors.primary, size = Size(size.width * progress, 2.dp.toPx()))
                }
            }.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PlayButton(playing, onPlay)
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(track.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (track.artist.isNotBlank()) {
                    Text(
                        track.artist, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            IconButton(onClick = onEdit, modifier = Modifier.size(48.dp)) { Icon(Icons.Default.Edit, "Edit and sync lyrics") }
            IconButton(onClick = onFullscreen, modifier = Modifier.size(48.dp)) {
                val tint = LocalContentColor.current
                Canvas(Modifier.size(24.dp).semantics { contentDescription = "Full screen lyrics" }) {
                    for (dx in listOf(-1, 1)) for (dy in listOf(-1, 1)) {
                        val corner = center + Offset(dx * 8.dp.toPx(), dy * 8.dp.toPx())
                        drawLine(tint, corner, corner - Offset(dx * 5.dp.toPx(), 0f), 2.dp.toPx(), StrokeCap.Round)
                        drawLine(tint, corner, corner - Offset(0f, dy * 5.dp.toPx()), 2.dp.toPx(), StrokeCap.Round)
                    }
                }
            }
        }
    }
}

@Composable
internal fun PlayButton(playing: Boolean, onToggle: () -> Unit) {
    FilledIconButton(onClick = onToggle, modifier = Modifier.size(48.dp)) {
        if (playing) {
            val tint = LocalContentColor.current
            Canvas(Modifier.size(24.dp).semantics { contentDescription = "Pause" }) {
                val bar = Size(4.dp.toPx(), 16.dp.toPx())
                drawRect(tint, Offset(5.dp.toPx(), 4.dp.toPx()), bar)
                drawRect(tint, Offset(15.dp.toPx(), 4.dp.toPx()), bar)
            }
        } else {
            Icon(Icons.Default.PlayArrow, "Play")
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LyricsPanel(
    title: String,
    onClose: () -> Unit,
    busy: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetState = rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        ),
        sheetGesturesEnabled = !busy,
        properties = ModalBottomSheetProperties(shouldDismissOnBackPress = !busy, shouldDismissOnClickOutside = !busy),
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            IconButton(onClick = onClose, enabled = !busy, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Default.Close, "Close $title")
            }
        }
        content()
    }
}
