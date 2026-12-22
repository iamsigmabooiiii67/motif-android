package app.motif.player.now

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.motif.library.Track
import app.motif.playback.Playback
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.roundToLong

internal fun timeLabel(ms: Long): String {
    val seconds = ms.coerceAtLeast(0L) / 1000
    val hours = seconds / 3600
    val minutes = seconds / 60 % 60
    return buildString {
        if (hours > 0) {
            append(hours).append(':')
            if (minutes < 10) append('0')
        }
        append(minutes).append(':')
        if (seconds % 60 < 10) append('0')
        append(seconds % 60)
    }
}

internal class TrackClock(val duration: Long) {
    val slider = SliderState()
    var position by mutableLongStateOf(0L)
        private set
    var seeking by mutableStateOf(false)
        private set

    fun tick(ms: Long) {
        if (seeking) return
        position = ms.coerceAtLeast(0L)
        slider.value = if (duration > 0) position.toFloat() / duration else 0f
    }

    fun preview(fraction: Float) {
        if (duration <= 0L || !fraction.isFinite()) return
        seeking = true
        slider.value = fraction
        position = (duration.toDouble() * fraction).roundToLong().coerceIn(0L, duration)
    }

    fun finish(playback: Playback) {
        if (!seeking) return
        seeking = false
        playback.seek(position)
    }

    fun cancelPreview() {
        seeking = false
    }
}

@Composable
internal fun rememberTrackClock(playback: Playback, track: Track, index: Int, playing: Boolean): TrackClock {
    val clock = remember(playback, track.uri, track.durationMs, index) { TrackClock(track.durationMs) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(clock, playing, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                clock.tick(playback.positionMs())
                if (playing) withFrameNanos { } else delay(250)
            }
        }
    }
    return clock
}

@Composable
internal fun rememberWaveform(track: Track, expanded: Boolean): FloatArray? {
    val context = LocalContext.current.applicationContext
    var levels by remember(track.uri, track.size, track.durationMs) { mutableStateOf<FloatArray?>(null) }
    var attempted by remember(track.uri, track.size, track.durationMs) { mutableStateOf(false) }
    LaunchedEffect(track.uri, track.size, track.durationMs, expanded) {
        if (expanded && !attempted) {
            levels = decodeWaveform(context, track)
            attempted = true
        }
    }
    return levels
}

@Composable
internal fun Timeline(clock: TrackClock, waveform: FloatArray?, colors: PlayerColors, playback: Playback) {
    val feedback = LocalHapticFeedback.current
    val known = clock.duration > 0
    val elapsed by remember(clock) { derivedStateOf { clock.position / 1000L } }
    val position = timeLabel(elapsed * 1000L)
    val duration = if (known) timeLabel(clock.duration) else "--:--"
    DisposableEffect(clock) {
        onDispose { clock.cancelPreview() }
    }
    Column {
        Slider(
            state = clock.slider,
            enabled = known,
            onValueChange = clock::preview,
            onValueChangeFinished = {
                if (clock.seeking) feedback.performHapticFeedback(HapticFeedbackType.GestureEnd)
                clock.finish(playback)
            },
            modifier = Modifier.fillMaxWidth().semantics {
                contentDescription = "Seek"
                stateDescription = if (known) "$position of $duration" else "Duration unavailable"
            },
            thumb = {
                Spacer(
                    Modifier.size(5.dp, if (clock.seeking) 44.dp else 36.dp)
                        .background(if (known) colors.accent else colors.subtle, CircleShape),
                )
            },
            track = { slider ->
                Spacer(Modifier.fillMaxWidth().height(40.dp).drawWithCache {
                    val dim = colors.ink.copy(alpha = .32f)
                    val gap = 4.dp.toPx()
                    val width = 2.5.dp.toPx()
                    val count = (size.width / gap).toInt().coerceIn(1, waveform?.size ?: 1)
                    val heights = waveform?.let { data ->
                        FloatArray(count) { bar ->
                            val start = bar * data.size / count
                            val end = (bar + 1) * data.size / count
                            var peak = 0f
                            for (i in start until end) peak = maxOf(peak, data[i])
                            peak * (size.height - width) / 2
                        }
                    }
                    onDrawBehind {
                        val head = slider.value * size.width
                        scale(if (layoutDirection == LayoutDirection.Rtl) -1f else 1f, 1f) {
                            if (heights == null) {
                                drawLine(dim, Offset(0f, center.y), Offset(size.width, center.y), width)
                                drawLine(colors.accent, Offset(0f, center.y), Offset(head, center.y), width)
                            } else {
                                for (i in heights.indices) {
                                    val height = heights[i]
                                    if (height <= 0f) continue
                                    val x = (i + .5f) * size.width / count
                                    drawLine(
                                        if (x <= head) colors.accent else dim,
                                        Offset(x, center.y - height), Offset(x, center.y + height),
                                        width, StrokeCap.Round,
                                    )
                                }
                            }
                        }
                    }
                })
            },
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            val style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum")
            Text(position, color = if (clock.seeking) colors.accent else colors.subtle, style = style)
            Text(duration, color = colors.subtle, style = style)
        }
    }
}
