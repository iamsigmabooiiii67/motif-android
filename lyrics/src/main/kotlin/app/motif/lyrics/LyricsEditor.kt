package app.motif.lyrics

import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.LongState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import app.motif.library.Track
import app.motif.playback.Playback
import java.io.IOException
import kotlin.math.absoluteValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class Cue(val text: String, val line: Line? = null)

private fun Line.shift(ms: Long): Line = if (ms == 0L) this else copy(
    timeMs = timeMs + ms,
    words = words.map { it.copy(timeMs = it.timeMs + ms) },
)

private class Draft(val track: Track, sheet: Sheet?) {
    val cues = mutableStateListOf<Cue>().apply {
        addAll(sheet?.lines.orEmpty().map { Cue(it.text, it) })
    }
    var text by mutableStateOf(if (cues.isEmpty()) sheet?.plain.orEmpty() else cues.joinToString("\n") { it.text })
    val undo = mutableStateListOf<Pair<Int, Cue>>()
    var syncing by mutableStateOf(false)
    var cursor by mutableIntStateOf(0)
    var saving by mutableStateOf(false)
    var saved by mutableStateOf<Sheet?>(null)
    var error by mutableStateOf<String?>(null)

    fun start() {
        val rows = text.lines().mapIndexedNotNull { index, value ->
            val previous = cues.getOrNull(index)
            when {
                previous?.text == value -> previous
                value.isBlank() -> null
                else -> Cue(value.trim())
            }
        }
        if (rows != cues) {
            cues.clear()
            cues.addAll(rows)
            undo.clear()
        }
        text = rows.joinToString("\n") { it.text }
        cursor = cues.indexOfFirst { it.line == null }.coerceAtLeast(0)
        syncing = true
        error = null
    }

    fun mark(index: Int, time: Long) {
        val before = cues[index]
        if (before.line == null && time == cues.getOrNull(index - 1)?.line?.timeMs) {
            error = "Play or seek forward before marking the next line."
            return
        }
        undo.add(index to before)
        val old = before.line
        cues[index] = Cue(before.text, if (old == null) Line(time, before.text) else old.shift(time - old.timeMs))
        cursor = (index + 1).coerceAtMost(cues.lastIndex)
        error = null
    }

    fun undoMark() {
        if (undo.isEmpty()) return
        val (index, previous) = undo.removeAt(undo.lastIndex)
        cues[index] = previous
        cursor = index
        error = null
    }

    suspend fun save(resolver: ContentResolver, uri: Uri, store: LyricsStore, songMs: Int) {
        var exported = false
        try {
            val sheet = withContext(Dispatchers.IO) {
                val lines = cues.map { requireNotNull(it.line) }
                // The document is portable. Motif applies the song adjustment separately at display time.
                val lrc = Lrc.format(lines.map { it.shift(songMs.toLong()) })
                val stream = resolver.openOutputStream(uri, "wt") ?: throw IOException("No document stream")
                stream.bufferedWriter(Charsets.UTF_8).use { it.write(lrc) }
                Sheet(track.title, track.artist, lines.joinToString("\n") { it.text }, lines, source = "My timings")
            }
            exported = true
            store.save(track, sheet)
            saved = sheet
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = if (exported) "LRC exported, but Motif couldn't keep a copy. Check free space and try again."
            else "Couldn't write the LRC file. Choose a different folder or check free space."
        } finally {
            saving = false
        }
    }
}

// Keep a single draft through rotation and the system file picker without putting lyrics in a Bundle.
private class EditorOwner : ViewModel() {
    var draft: Draft? = null
    var pending: Pair<Draft, Int>? = null
}

// The queue can advance while Android's picker is covering the song-specific UI.
@Composable
internal fun rememberLyricsExport(): (Int) -> Unit {
    val context = LocalContext.current.applicationContext
    val owner = viewModel { EditorOwner() }
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val (draft, songMs) = owner.pending ?: return@rememberLauncherForActivityResult
        owner.pending = null
        if (uri == null) {
            draft.saving = false
        } else {
            owner.viewModelScope.launch {
                draft.save(context.contentResolver, uri, LyricsStore.get(context), songMs)
                if (draft.saved != null && owner.draft === draft) owner.draft = null
                val message = draft.error ?: "LRC exported and saved with ${draft.track.title}"
                Toast.makeText(context, message, Toast.LENGTH_LONG).show()
            }
        }
    }
    return export@{ songMs ->
        val draft = owner.draft ?: return@export
        if (draft.saving) return@export
        draft.error = null
        draft.saving = true
        owner.pending = draft to songMs
        val title = draft.track.title.replace(Regex("""[\\/:*?"<>|]"""), "_").trim().take(100).ifBlank { "Lyrics" }
        try {
            create.launch("$title.lrc")
        } catch (_: ActivityNotFoundException) {
            owner.pending = null
            draft.saving = false
            draft.error = "No document picker is available to save the LRC file."
        }
    }
}

@Composable
internal fun LyricsEditor(
    track: Track,
    sheet: Sheet?,
    playback: Playback,
    playing: Boolean,
    position: LongState,
    songMs: Int,
    outputDelay: Int,
    onExport: (Int) -> Unit,
    onDismiss: () -> Unit,
    onSaved: (Sheet) -> Unit,
) {
    val owner = viewModel { EditorOwner() }
    val draft = remember(owner, track.id) {
        owner.draft?.takeIf { it.track.id == track.id } ?: Draft(track, sheet).also { owner.draft = it }
    }
    LaunchedEffect(draft.saved) {
        val saved = draft.saved ?: return@LaunchedEffect
        onSaved(saved)
    }
    LyricsPanel(
        title = if (draft.syncing) "Tap to sync" else "Edit lyrics",
        onClose = { owner.draft = null; onDismiss() },
        busy = draft.saving,
    ) {
        when {
            draft.saving -> {
                Text("Saving lyrics…", Modifier.padding(20.dp).semantics { liveRegion = LiveRegionMode.Polite })
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            !draft.syncing -> EditText(draft)
            else -> TimingControls(draft, playback, playing, position, songMs, { onExport(songMs) }) { index ->
                if (playback.state.value.current?.id == track.id) {
                    draft.mark(index, playback.positionMs() - songMs - outputDelay)
                }
            }
        }
    }
}

@Composable
private fun EditText(draft: Draft) {
    val focus = LocalFocusManager.current
    Column(
        Modifier.verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("Enter one line per cue. Play the song and tap each line as you hear it, then save an LRC file.")
        OutlinedTextField(
            value = draft.text,
            onValueChange = { draft.text = it },
            modifier = Modifier.fillMaxWidth(),
            minLines = 5,
            maxLines = 10,
            label = { Text("Lyrics") },
        )
        Button(
            onClick = { focus.clearFocus(); draft.start() },
            enabled = draft.text.isNotBlank(),
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        ) { Text("Set timing") }
    }
}

@Composable
private fun TimingControls(
    draft: Draft,
    playback: Playback,
    playing: Boolean,
    position: LongState,
    songMs: Int,
    onExport: () -> Unit,
    onMark: (Int) -> Unit,
) {
    val cues = draft.cues
    val missing = cues.indexOfFirst { it.line == null }
    val unordered = cues.indices.firstOrNull { index ->
        val previous = cues.getOrNull(index - 1)?.line ?: return@firstOrNull false
        val line = cues[index].line ?: return@firstOrNull false
        line.timeMs < previous.timeMs
    }
    val next = when {
        unordered != null -> unordered
        cues[draft.cursor].line == null -> draft.cursor
        else -> missing
    }
    val list = rememberLazyListState()
    LaunchedEffect(next) {
        if (next >= 0) list.animateScrollToItem(next)
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        EditorTransport(draft.track.durationMs, playback, playing, position)
        val error = draft.error ?: unordered?.let { "Line ${it + 1} starts before line $it. Tap it again at the right time." }
        if (error != null) {
            Text(error, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
        }
        LazyColumn(
            Modifier.weight(1f),
            state = list,
            contentPadding = PaddingValues(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            item { Text("Tap a line to set or replace its time.", style = MaterialTheme.typography.bodyMedium) }
            items(cues.size) { index ->
                val cue = cues[index]
                val active = next == index
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer,
                ) {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .semantics { if (active) stateDescription = "Next line" }
                            .clickable(role = Role.Button, onClickLabel = "Mark line ${index + 1} at the playhead") { onMark(index) }
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(cue.line?.let { clock(it.timeMs + songMs) } ?: "${index + 1}.", style = MaterialTheme.typography.labelLarge)
                        Text(cue.text.ifBlank { "Instrumental break" }, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            IconButton(onClick = { draft.syncing = false }, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Default.Edit, "Return to lyric text")
            }
            TextButton(
                onClick = draft::undoMark,
                enabled = draft.undo.isNotEmpty(),
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text("Undo") }
            Button(
                onClick = { if (next < 0) onExport() else onMark(next) },
                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
            ) { Text(if (next < 0) "Save LRC" else "Mark ${next + 1} of ${cues.size}") }
        }
    }
}

@Composable
private fun EditorTransport(durationMs: Long, playback: Playback, playing: Boolean, position: LongState) {
    val ticks by remember(position) { derivedStateOf { position.longValue / 100L } }
    var scrubbing by remember { mutableStateOf<Float?>(null) }
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PlayButton(playing, playback::toggle)
        IconButton(onClick = { playback.seek(0) }, modifier = Modifier.size(48.dp)) {
            Icon(Icons.Default.Refresh, "Seek to the beginning")
        }
        if (durationMs > 0) {
            Slider(
                value = scrubbing ?: (ticks * 100f / durationMs).coerceIn(0f, 1f),
                onValueChange = { scrubbing = it },
                onValueChangeFinished = {
                    scrubbing?.let { playback.seek((it * durationMs).toLong()) }
                    scrubbing = null
                },
                modifier = Modifier.weight(1f).semantics { contentDescription = "Song position" },
            )
        }
        Text(clock(scrubbing?.let { (it * durationMs).toLong() } ?: ticks * 100L), style = MaterialTheme.typography.labelLarge)
    }
}

private fun clock(ms: Long): String {
    val time = ms.absoluteValue
    val seconds = (time / 1000 % 60).toString().padStart(2, '0')
    return (if (ms < 0) "−" else "") + "${time / 60_000}:$seconds.${time / 100 % 10}"
}
