package app.motif.player.now

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.motif.library.Library
import app.motif.library.Track
import app.motif.playback.Playback
import app.motif.playback.PlaybackState
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun MiniStrip(
    track: Track,
    state: PlaybackState,
    clock: TrackClock,
    playback: Playback,
    colors: PlayerColors,
    showNext: Boolean,
    modifier: Modifier,
) {
    Row(
        modifier.drawBehind {
            if (clock.duration > 0) {
                val left = 18.dp.toPx()
                val width = (size.width - 2 * left).coerceAtLeast(0f)
                val y = size.height - 1.5.dp.toPx()
                drawLine(colors.ink.copy(.12f), Offset(left, y), Offset(left + width, y), 3.dp.toPx())
                drawLine(colors.accent, Offset(left, y), Offset(left + width * clock.slider.value, y),
                    3.dp.toPx(), StrokeCap.Round)
            }
        }.padding(start = 70.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 6.dp)) {
            Text(
                track.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold,
                color = colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            val subtitle = state.error ?: track.artist.ifBlank { track.album }
            if (subtitle.isNotBlank()) Text(
                subtitle, color = colors.subtle, style = MaterialTheme.typography.bodySmall,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(48.dp))
        if (showNext) TransportButton(Glyph.Next, "Next track", colors.ink, playback::next, enabled = state.canAdvance)
    }
}

@Composable
internal fun PlayButton(state: PlaybackState, colors: PlayerColors, playback: Playback, modifier: Modifier) {
    val feedback = LocalHapticFeedback.current
    val label = if (state.playing) "Pause" else "Play"
    Box(
        modifier.clip(CircleShape).background(colors.accent)
            .semantics {
                contentDescription = label
                if (state.buffering) stateDescription = "Buffering"
            }
            .clickable(role = Role.Button) {
                feedback.performHapticFeedback(HapticFeedbackType.VirtualKey)
                playback.toggle()
            },
        contentAlignment = Alignment.Center,
    ) {
        PlayPauseIcon(state.playing, colors.onAccent, Modifier.fillMaxSize(.55f))
        if (state.buffering) CircularProgressIndicator(
            modifier = Modifier.fillMaxSize(.88f), color = colors.onAccent, strokeWidth = 2.dp,
        )
    }
}

@Composable
internal fun PlayerHeader(
    album: String,
    sleepLabel: String?,
    colors: PlayerColors,
    onSleep: (Int) -> Unit,
    onCollapse: () -> Unit,
    modifier: Modifier,
) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onCollapse) {
            Icon(Icons.Default.KeyboardArrowDown, "Minimize player", Modifier.size(30.dp), tint = colors.ink)
        }
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                "NOW PLAYING", style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold, letterSpacing = 1.7.sp, color = colors.ink,
                modifier = Modifier.semantics { heading() },
            )
            val context = sleepLabel?.let { "Sleep · $it" } ?: album
            if (context.isNotBlank()) Text(
                context, color = colors.subtle, style = MaterialTheme.typography.bodySmall,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        var menu by remember { mutableStateOf(false) }
        Box {
            IconButton(
                onClick = { menu = true },
                modifier = Modifier.semantics {
                    contentDescription = "Sleep timer"
                    stateDescription = sleepLabel ?: "Off"
                },
            ) {
                PlayerIcon(Glyph.Sleep, if (sleepLabel == null) colors.ink else colors.accent)
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                for (minutes in listOf(0, -1, 10, 15, 30, 45, 60, 90)) {
                    val option = when (minutes) {
                        0 -> "Off"
                        -1 -> "End of track"
                        else -> "$minutes minutes"
                    }
                    DropdownMenuItem(
                        text = { Text(option) },
                        onClick = { menu = false; onSleep(minutes) },
                        enabled = minutes != 0 || sleepLabel != null,
                    )
                }
            }
        }
    }
}

@Composable
internal fun TrackIdentity(track: Track, error: String?, colors: PlayerColors, library: Library, modifier: Modifier) {
    val favorite = track.favorite
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val feedback = LocalHapticFeedback.current
    Column(modifier) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                Text(
                    track.title, color = colors.ink, style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold, letterSpacing = (-.6).sp,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                if (track.artist.isNotBlank()) Text(
                    track.artist, color = colors.subtle, style = MaterialTheme.typography.bodyLarge,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(
                modifier = Modifier.semantics { stateDescription = if (favorite) "Favorite" else "Not a favorite" },
                onClick = {
                    feedback.performHapticFeedback(if (favorite) HapticFeedbackType.ToggleOff else HapticFeedbackType.ToggleOn)
                    scope.launch {
                        try {
                            library.toggleFavorite(track.id)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            Toast.makeText(context, "Couldn't update favorites", Toast.LENGTH_SHORT).show()
                        }
                    }
                },
            ) {
                Icon(
                    if (favorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                    if (favorite) "Remove from favorites" else "Add to favorites",
                    Modifier.size(28.dp), tint = if (favorite) colors.accent else colors.ink,
                )
            }
        }
        if (!error.isNullOrBlank()) Text(
            error, Modifier.padding(top = 6.dp).semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error,
        )
    }
}

@Composable
private fun TransportButton(
    glyph: Glyph,
    label: String,
    color: Color,
    onClick: () -> Unit,
    status: String? = null,
    active: Boolean = false,
    iconSize: Dp = 26.dp,
    enabled: Boolean = true,
) {
    val feedback = LocalHapticFeedback.current
    IconButton(
        enabled = enabled,
        onClick = {
            feedback.performHapticFeedback(HapticFeedbackType.VirtualKey)
            onClick()
        },
        modifier = Modifier.size(48.dp).semantics {
            contentDescription = label
            if (status != null) stateDescription = status
        }.drawBehind {
            if (active) {
                drawCircle(color.copy(.12f))
                drawCircle(color, 2.dp.toPx(), Offset(center.x, size.height - 7.dp.toPx()))
            }
        },
    ) { PlayerIcon(glyph, if (enabled) color else color.copy(alpha = .38f), iconSize) }
}

internal val PlaybackState.canAdvance: Boolean
    get() = repeatMode == 2 || (if (shuffle) queue.size > 1 else index < queue.lastIndex)

@Composable
internal fun Transport(
    state: PlaybackState,
    playback: Playback,
    colors: PlayerColors,
    playSize: Dp,
    narrow: Boolean,
    modifier: Modifier,
) {
    val shuffle: @Composable () -> Unit = {
        TransportButton(
            Glyph.Shuffle, "Shuffle", if (state.shuffle) colors.accent else colors.subtle,
            playback::shuffle, if (state.shuffle) "On" else "Off", state.shuffle, 22.dp,
        )
    }
    val repeat: @Composable () -> Unit = {
        val mode = when (state.repeatMode) { 1 -> "One track"; 2 -> "All tracks"; else -> "Off" }
        TransportButton(
            if (state.repeatMode == 1) Glyph.RepeatOne else Glyph.Repeat, "Repeat",
            if (state.repeatMode == 0) colors.subtle else colors.accent,
            playback::repeat, mode, state.repeatMode != 0, 22.dp,
        )
    }
    Column(modifier) {
        Row(
            Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            if (!narrow) shuffle()
            TransportButton(Glyph.Previous, "Previous track", colors.ink, playback::previous, iconSize = 34.dp)
            Spacer(Modifier.size(playSize))
            TransportButton(Glyph.Next, "Next track", colors.ink, playback::next, iconSize = 34.dp, enabled = state.canAdvance)
            if (!narrow) repeat()
        }
        if (narrow) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            shuffle()
            repeat()
        }
    }
}

private fun speedLabel(speed: Float) = String.format(Locale.ROOT, "%.2f", speed)
    .trimEnd('0').trimEnd('.') + "×"

@Composable
internal fun PlayerTools(
    speed: Float,
    colors: PlayerColors,
    onSpeed: (Float) -> Unit,
    onAudio: () -> Unit,
    onLyrics: () -> Unit,
    onQueue: () -> Unit,
    modifier: Modifier,
) {
    var menu by remember { mutableStateOf(false) }
    FlowRow(
        modifier.clip(RoundedCornerShape(24.dp)).background(colors.ink.copy(.065f)),
        maxItemsInEachRow = if (LocalDensity.current.fontScale > 1.4f) 2 else 4,
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Tool("Lyrics", colors.ink, onLyrics, Modifier.weight(1f)) { PlayerIcon(Glyph.Lyrics, colors.ink) }
        Tool("Queue", colors.ink, onQueue, Modifier.weight(1f)) {
            Icon(Icons.AutoMirrored.Filled.List, null, tint = colors.ink)
        }
        Tool("Audio", colors.ink, onAudio, Modifier.weight(1f)) { PlayerIcon(Glyph.Audio, colors.ink) }
        Box(Modifier.weight(1f)) {
            Tool("Speed", colors.ink, { menu = true }, Modifier.fillMaxWidth()) {
                Text(speedLabel(speed), color = colors.ink, style = MaterialTheme.typography.titleSmall)
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                for (factor in listOf(.5f, .75f, 1f, 1.1f, 1.25f, 1.5f, 1.75f, 2f)) {
                    DropdownMenuItem(
                        text = { Text(if (factor == 1f) "Normal · 1×" else speedLabel(factor)) },
                        trailingIcon = { if (speed == factor) Icon(Icons.Default.Check, "Selected") },
                        onClick = { menu = false; onSpeed(factor) },
                    )
                }
            }
        }
    }
}

@Composable
private fun Tool(label: String, color: Color, action: () -> Unit, modifier: Modifier, icon: @Composable () -> Unit) {
    Column(
        modifier.heightIn(min = 56.dp).clickable(role = Role.Button, onClick = action).padding(vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
    ) {
        Box(Modifier.heightIn(min = 24.dp), contentAlignment = Alignment.Center) { icon() }
        Text(label, style = MaterialTheme.typography.labelMedium, color = color, textAlign = TextAlign.Center)
    }
}
