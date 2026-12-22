package app.motif.player.now

import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxState
import androidx.compose.material3.SwipeToDismissBoxValue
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
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.motif.designsystem.Sleeve
import app.motif.library.Track
import app.motif.playback.Playback
import coil3.compose.AsyncImage
import kotlinx.coroutines.launch

/** Edit the player's queue by slot, including repeated occurrences of the same song. */
@Composable
public fun QueueScreen(playback: Playback, onBack: () -> Unit) {
    val state by playback.state.collectAsStateWithLifecycle()
    val queue = state.queue
    val list = rememberLazyListState(initialFirstVisibleItemIndex = (state.index - 1).coerceAtLeast(0))
    val drag = rememberQueueDrag(playback, queue, list)
    val scope = rememberCoroutineScope()
    val reduced = scope.coroutineContext[MotionDurationScale]?.scaleFactor == 0f
    val scheme = MaterialTheme.colorScheme
    val total = remember(queue) {
        if (queue.isEmpty() || queue.any { it.durationMs <= 0 }) null else timeLabel(queue.sumOf { it.durationMs })
    }
    BoxWithConstraints(
        Modifier.fillMaxSize().background(scheme.surface), contentAlignment = Alignment.TopCenter,
    ) {
        val compact = maxWidth < 360.dp || LocalDensity.current.fontScale >= 1.4f
        val showHelp = maxHeight >= 440.dp && !compact
        Column(Modifier.widthIn(max = 800.dp).fillMaxSize().padding(horizontal = 16.dp)) {
            Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                    Text("Queue", Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
                    if (queue.isNotEmpty()) {
                        val count = if (queue.size == 1) "1 track" else "${queue.size} tracks"
                        val info = if (compact) count else listOfNotNull(
                            count, total, "Shuffle on".takeIf { state.shuffle },
                        ).joinToString(" · ")
                        Text(info, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                    }
                }
                if (state.index in queue.indices) {
                    val showCurrent: () -> Unit = {
                        val target = state.index
                        scope.launch {
                            if (reduced) list.scrollToItem(target) else list.animateScrollToItem(target)
                        }
                    }
                    val label = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "Show current track" }
                    if (compact) {
                        IconButton(onClick = showCurrent, enabled = drag.active == null, modifier = label) {
                            PlayerIcon(Glyph.Current, scheme.primary)
                        }
                    } else TextButton(onClick = showCurrent, enabled = drag.active == null, modifier = label) {
                        Text("Current")
                    }
                }
            }
            if (queue.isEmpty()) {
                Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Sleeve(Modifier.size(154.dp).clearAndSetSemantics { })
                    Text("Your queue is empty", style = MaterialTheme.typography.titleLarge)
                    Text("Play a song or add one from your library.", color = scheme.onSurfaceVariant)
                }
                return@Column
            }
            if (showHelp && queue.size > 1) Text(
                "Drag a handle to reorder. Swipe to remove.",
                Modifier.padding(start = 10.dp, top = 4.dp, bottom = 12.dp),
                style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
            )
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(), state = list,
                contentPadding = PaddingValues(bottom = 18.dp),
            ) {
                itemsIndexed(drag.rows, key = { _, item -> item.key }) { slot, item ->
                    val lifted = drag.active == item
                    val animation = if (lifted || reduced) Modifier else Modifier.animateItem(
                        fadeInSpec = null, placementSpec = spring(stiffness = 640f), fadeOutSpec = null,
                    )
                    val current = item.index == state.index
                    QueueRow(
                        item, slot, queue.lastIndex, current, state.playing, compact, drag,
                        onSelect = {
                            if (!drag.pending && queue == playback.state.value.queue && drag.active == null) {
                                playback.skipTo(item.index)
                            }
                        },
                        modifier = Modifier.zIndex(if (lifted) 1f else 0f).then(animation).graphicsLayer {
                            translationY = drag.translation(item)
                            shadowElevation = if (lifted) 10.dp.toPx() else 0f
                            shape = RoundedCornerShape(18.dp)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun QueueRow(
    item: QueueEntry,
    slot: Int,
    lastIndex: Int,
    current: Boolean,
    playing: Boolean,
    compact: Boolean,
    drag: QueueDrag,
    onSelect: () -> Unit,
    modifier: Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val track = item.track
    val active = drag.active == item
    val fill = when {
        active -> colors.surfaceContainerHighest
        current -> colors.primaryContainer
        else -> colors.surface
    }
    val ink = if (current && !active) colors.onPrimaryContainer else colors.onSurface
    val onUp = { drag.edit(item.index, item.index - 1) }
    val onDown = { drag.edit(item.index, item.index + 1) }
    val onRemove = { drag.edit(item.index, null) }
    val dismiss = remember(drag, item.key, drag.revision) {
        SwipeToDismissBoxState(SwipeToDismissBoxValue.Settled) { distance -> distance * .38f }
    }
    SwipeToDismissBox(
        state = dismiss,
        modifier = modifier.padding(vertical = 3.dp).clip(RoundedCornerShape(16.dp)),
        gesturesEnabled = !drag.pending && drag.active == null,
        onDismiss = { onRemove() },
        backgroundContent = {
            Row(
                Modifier.fillMaxSize().background(colors.errorContainer).padding(horizontal = 22.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Default.Delete, null, tint = colors.onErrorContainer)
                Icon(Icons.Default.Delete, null, tint = colors.onErrorContainer)
            }
        },
    ) {
        Row(
            Modifier.fillMaxWidth().background(fill).padding(end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                Modifier.weight(1f).semantics {
                    val status = if (current) (if (playing) "Playing. " else "Paused. ") else ""
                    stateDescription = "${status}Track ${slot + 1} of ${lastIndex + 1}"
                    customActions = buildList {
                        if (slot > 0) add(CustomAccessibilityAction("Move up") { onUp(); true })
                        if (slot < lastIndex) add(CustomAccessibilityAction("Move down") { onDown(); true })
                        add(CustomAccessibilityAction("Remove from queue") { onRemove(); true })
                    }
                }.clickable(enabled = !drag.pending, role = Role.Button, onClickLabel = "Play track", onClick = onSelect)
                    .padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                QueueCover(track)
                Column(Modifier.weight(1f)) {
                    Text(
                        track.title, style = MaterialTheme.typography.titleMedium,
                        fontWeight = if (current) FontWeight.ExtraBold else FontWeight.SemiBold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, color = ink,
                    )
                    val artist = track.artist.ifBlank { track.album }
                    val caption = if (current) {
                        val status = if (playing) "Playing" else "Paused"
                        if (artist.isBlank()) status else "$status · $artist"
                    } else artist.ifBlank { "Track ${slot + 1}" }
                    Text(
                        caption, style = MaterialTheme.typography.bodySmall, color = ink.copy(alpha = .8f),
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                if (!compact && track.durationMs > 0) Text(
                    timeLabel(track.durationMs), color = ink.copy(alpha = .8f),
                    style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                )
            }
            Box {
                var menu by remember(drag) { mutableStateOf(false) }
                IconButton(
                    onClick = { menu = true },
                    enabled = !drag.pending,
                    modifier = Modifier.then(if (lastIndex > 0) drag.handle(item) else Modifier)
                        .semantics { contentDescription = "Move or remove ${track.title}" },
                ) { PlayerIcon(Glyph.Grip, ink) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text("Move up") }, enabled = slot > 0,
                        leadingIcon = { Icon(Icons.Default.KeyboardArrowUp, null) },
                        onClick = { menu = false; onUp() },
                    )
                    DropdownMenuItem(
                        text = { Text("Move down") }, enabled = slot < lastIndex,
                        leadingIcon = { Icon(Icons.Default.KeyboardArrowDown, null) },
                        onClick = { menu = false; onDown() },
                    )
                    DropdownMenuItem(
                        text = { Text("Remove from queue") },
                        leadingIcon = { Icon(Icons.Default.Delete, null) },
                        onClick = { menu = false; onRemove() },
                    )
                }
            }
        }
    }
}

@Composable
private fun QueueCover(track: Track) {
    var loaded by remember(track.artwork) { mutableStateOf(false) }
    Box(Modifier.size(48.dp).clip(RoundedCornerShape(9.dp)).clearAndSetSemantics { }) {
        if (!loaded) Sleeve(Modifier.fillMaxSize())
        if (track.artwork != null) AsyncImage(
            model = track.artwork, contentDescription = null,
            onSuccess = { loaded = true }, onError = { loaded = false },
            contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
        )
    }
}
