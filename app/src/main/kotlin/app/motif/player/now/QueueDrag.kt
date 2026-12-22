package app.motif.player.now

import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.toMutableStateList
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import app.motif.library.Track
import app.motif.playback.Playback
import kotlin.math.abs
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

internal data class QueueEntry(val index: Int, val track: Track, val key: String)

@Composable
internal fun rememberQueueDrag(playback: Playback, queue: List<Track>, list: LazyListState): QueueDrag {
    val haptic = LocalHapticFeedback.current
    val drag = remember(queue, list, playback, haptic) { QueueDrag(queue, list, playback, haptic) }
    val speed = with(LocalDensity.current) { 720.dp.toPx() }
    LaunchedEffect(drag, drag.pending) {
        if (!drag.pending) return@LaunchedEffect
        // A new controller snapshot replaces this drag state. If the command failed,
        // roll back the visual move or dismissal and let the user retry.
        delay(2_000)
        drag.rollback()
    }
    LaunchedEffect(drag, drag.active, speed) {
        if (drag.active == null) return@LaunchedEffect
        var previous = withFrameNanos { it }
        while (isActive) {
            val now = withFrameNanos { it }
            val dt = ((now - previous) / 1_000_000_000f).coerceAtMost(.05f)
            previous = now
            val distance = drag.edgePressure() * speed * dt
            if (distance != 0f && list.scrollBy(distance) != 0f) drag.shift(0f)
        }
    }
    return drag
}

/** Move rows locally during a gesture. Send one slot move to the player on release. */
internal class QueueDrag(
    private val queue: List<Track>,
    private val list: LazyListState,
    private val playback: Playback,
    private val haptic: HapticFeedback,
) {
    private val initial = run {
        val occurrences = mutableMapOf<String, Int>()
        queue.mapIndexed { index, track ->
            val nth = occurrences.getOrDefault(track.id, 0)
            occurrences[track.id] = nth + 1
            QueueEntry(index, track, "$nth:${track.id}")
        }
    }
    val rows = initial.toMutableStateList()
    var active by mutableStateOf<QueueEntry?>(null)
        private set
    var pending by mutableStateOf(false)
        private set
    var revision by mutableIntStateOf(0)
        private set
    private var top by mutableFloatStateOf(0f)
    private var height = 0f
    private var destination = 0

    private fun start(entry: QueueEntry) {
        if (pending || active != null || queue.size < 2) return
        val item = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == entry.key } ?: return
        top = item.offset.toFloat()
        height = item.size.toFloat()
        destination = item.index
        active = entry
        haptic.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
    }

    fun edgePressure(): Float {
        if (active == null || height == 0f) return 0f
        val layout = list.layoutInfo
        val nearTop = (layout.viewportStartOffset - top) / height + .45f
        val nearEnd = (top + height - layout.viewportEndOffset) / height + .45f
        return nearEnd.coerceIn(0f, 1f) - nearTop.coerceIn(0f, 1f)
    }

    fun shift(delta: Float) {
        if (active == null) return
        val layout = list.layoutInfo
        top = (top + delta).coerceIn(layout.viewportStartOffset - height / 2, layout.viewportEndOffset - height / 2)
        val center = top + height / 2
        val closest = layout.visibleItemsInfo.minByOrNull { abs(it.offset + it.size / 2f - center) }
        val target = closest?.index ?: return
        if (target == destination || target !in rows.indices) return
        val first = list.firstVisibleItemIndex
        if (target == first || destination == first) {
            // Keep the viewport anchored to a slot when the top visible row changes key.
            list.requestScrollToItem(first, list.firstVisibleItemScrollOffset)
        }
        rows.add(target, rows.removeAt(destination))
        destination = target
        haptic.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
    }

    fun translation(entry: QueueEntry): Float {
        if (active != entry) return 0f
        val item = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == entry.key } ?: return 0f
        return top - item.offset
    }

    private fun finish(entry: QueueEntry, commit: Boolean) {
        if (active != entry) return
        active = null
        if (entry.index == destination) return
        if (commit) edit(entry.index, destination)
        if (!pending) rollback()
    }

    fun edit(from: Int, to: Int?) {
        if (pending || active != null || queue != playback.state.value.queue) return
        if (to == null) {
            pending = true
            playback.remove(from)
        } else {
            if (to !in queue.indices || from == to) return
            // Moving a duplicate across identical entries can leave the list equal.
            pending = (minOf(from, to)..maxOf(from, to)).any { queue[it] != queue[from] }
            playback.move(from, to)
        }
        haptic.performHapticFeedback(HapticFeedbackType.Confirm)
    }

    fun rollback() {
        pending = false
        revision++
        rows.clear()
        rows.addAll(initial)
    }

    fun handle(entry: QueueEntry): Modifier = Modifier.pointerInput(this, entry.key) {
        try {
            detectVerticalDragGestures(
                onDragStart = { start(entry) },
                onDragEnd = { finish(entry, commit = true) },
                onDragCancel = { finish(entry, commit = false) },
            ) { _, dy -> if (active == entry) shift(dy) }
        } finally {
            finish(entry, commit = false)
        }
    }
}
