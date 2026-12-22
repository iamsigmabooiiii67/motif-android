package app.motif.player.now

import android.graphics.Bitmap
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.motif.library.Library
import app.motif.library.Track
import app.motif.playback.Playback
import app.motif.playback.PlaybackState
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private class Expansion(expanded: Boolean) {
    var fraction by mutableFloatStateOf(if (expanded) 1f else 0f)
    var destination = expanded
        private set
    private var springJob: Job? = null

    fun grab() = springJob?.cancel()

    fun settle(scope: CoroutineScope, open: Boolean, reduced: Boolean, velocity: Float = 0f) {
        grab()
        destination = open
        val end = if (open) 1f else 0f
        if (reduced || fraction == end) {
            fraction = end
            return
        }
        springJob = scope.launch {
            animate(
                initialValue = fraction, targetValue = end, initialVelocity = velocity.coerceIn(-8f, 8f),
                animationSpec = spring(dampingRatio = .96f, stiffness = 360f, visibilityThreshold = .0005f),
            ) { value, _ -> fraction = value.coerceIn(0f, 1f) }
        }
    }
}

/** The app owns the expansion destination. A drag or predictive back owns its in-between position. */
@Composable
public fun PlayerHost(
    playback: Playback,
    library: Library,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onQueue: () -> Unit,
    onLyrics: () -> Unit,
    onAudio: () -> Unit,
    visible: Boolean,
    content: @Composable (bottomPadding: Dp) -> Unit,
) {
    val state by playback.state.collectAsStateWithLifecycle()
    val track = state.current
    val scope = rememberCoroutineScope()
    val reduced = scope.coroutineContext[MotionDurationScale]?.scaleFactor == 0f
    val motion = remember { Expansion(expanded) }
    val focus = LocalFocusManager.current
    val feedback = LocalHapticFeedback.current
    val miniHeight = (68 + 36 * (LocalDensity.current.fontScale - 1f).coerceAtLeast(0f)).dp
    val present = track != null
    var hadTrack by remember { mutableStateOf(present) }
    LaunchedEffect(present) {
        if (hadTrack && !present && expanded) onExpandedChange(false)
        hadTrack = present
    }
    LaunchedEffect(expanded, reduced) {
        if (expanded) focus.clearFocus()
        if (motion.destination != expanded || reduced) motion.settle(scope, expanded, reduced)
    }

    fun settle(open: Boolean, velocity: Float) {
        motion.settle(scope, open, reduced, velocity)
        if (open != expanded) {
            feedback.performHapticFeedback(HapticFeedbackType.GestureEnd)
            onExpandedChange(open)
        }
    }

    Box(Modifier.fillMaxSize()) {
        val underlay = if (visible && expanded && present) {
            Modifier.clearAndSetSemantics { }.focusProperties { canFocus = false }
        } else Modifier
        Box(Modifier.fillMaxSize().then(underlay)) {
            content(if (visible && present) miniHeight + 16.dp else 0.dp)
        }
        if (visible && track != null) {
            PlayerSheet(
                playback, library, track, state, expanded, motion, miniHeight, reduced,
                ::settle, onQueue, onLyrics, onAudio,
            )
        }
    }

    PredictiveBackHandler(enabled = visible && expanded && present) { progress ->
        motion.grab()
        val start = motion.fraction
        try {
            progress.collect { event ->
                if (!reduced) motion.fraction = start * (1f - event.progress.coerceIn(0f, 1f))
            }
            settle(false, 0f)
        } catch (cancelled: CancellationException) {
            motion.settle(scope, motion.destination, reduced)
            throw cancelled
        }
    }
}

@Composable
private fun PlayerSheet(
    playback: Playback,
    library: Library,
    track: Track,
    state: PlaybackState,
    expanded: Boolean,
    motion: Expansion,
    miniHeight: Dp,
    reduced: Boolean,
    settle: (Boolean, Float) -> Unit,
    onQueue: () -> Unit,
    onLyrics: () -> Unit,
    onAudio: () -> Unit,
) {
    val clock = rememberTrackClock(playback, track, state.index, state.playing)
    val waveform = rememberWaveform(track, expanded)
    var bitmap by remember(track.artwork) { mutableStateOf<Bitmap?>(null) }
    val colors = playerColors(bitmap)
    val scroll = rememberScrollState()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val p = motion.fraction
        val fullWidth = maxWidth
        val fullHeight = maxHeight
        val miniWidth = (fullWidth - 24.dp).coerceIn(0.dp, 592.dp)
        val showNext = miniWidth >= 282.dp
        val split = fullWidth >= 740.dp || (fullWidth >= 550.dp && fullHeight < 510.dp)
        val side = if (fullWidth < 360.dp) 16.dp else 24.dp
        val bodyWidth = (fullWidth - side * 2).coerceIn(0.dp, if (split) 1060.dp else 498.dp)
        val panelWidth = if (split) (bodyWidth - 32.dp) * .52f else bodyWidth
        val narrow = panelWidth < 260.dp
        val playSize = if (narrow || fullHeight < 400.dp) 64.dp else (panelWidth - 192.dp).coerceAtMost(80.dp)
        val travel = with(LocalDensity.current) { (fullHeight - miniHeight - 8.dp).toPx().coerceAtLeast(1f) }
        val velocityThreshold = with(LocalDensity.current) { 720.dp.toPx() }
        val drag = Modifier.draggable(
            state = rememberDraggableState { delta ->
                motion.fraction = (motion.fraction - delta / travel).coerceIn(0f, 1f)
            },
            orientation = Orientation.Vertical,
            onDragStarted = { motion.grab() },
            onDragStopped = { speed ->
                val velocity = -speed / travel
                val open = if (abs(speed) > velocityThreshold) speed < 0 else motion.fraction + velocity * .16f > .5f
                settle(open, velocity)
            },
        )
        val scrollable = expanded && scroll.maxValue > 0
        val sheet = if (expanded) Modifier.semantics { paneTitle = "Now playing" }
        else Modifier.clickable(role = Role.Button, onClickLabel = "Expand player") { settle(true, 0f) }
        val radius = lerp(22.dp, 0.dp, p)
        Layout(
            modifier = Modifier.align(Alignment.BottomCenter)
                .padding(bottom = lerp(8.dp, 0.dp, p))
                .size(lerp(miniWidth, fullWidth, p), lerp(miniHeight, fullHeight, p))
                .shadow(lerp(6.dp, 0.dp, p), RoundedCornerShape(radius), clip = true)
                .playerPaper(colors, p).then(drag).then(sheet)
                .verticalScroll(scroll, overscrollEffect = null, enabled = scrollable),
            content = {
                SharedCover(track.artwork, playback, p, reduced, colors, { bitmap = it }, Modifier.layoutId(Slot.Art))
                PlayButton(state, colors, playback, Modifier.layoutId(Slot.Play))
                if (p < .18f) MiniStrip(
                    track, state, clock, playback, colors, showNext, Modifier.layoutId(Slot.Mini),
                )
                if (p > 0f || expanded) {
                    val full = if (expanded) Modifier else Modifier.clearAndSetSemantics { }
                    PlayerHeader(
                        track.album, state.sleepLabel, colors, playback::sleep, { settle(false, 0f) },
                        full.layoutId(Slot.Header).then(drag),
                    )
                    TrackIdentity(track, state.error, colors, library, full.layoutId(Slot.Identity))
                    Box(full.layoutId(Slot.Time)) { Timeline(clock, waveform, colors, playback) }
                    Transport(state, playback, colors, playSize, narrow, full.layoutId(Slot.Transport))
                    PlayerTools(state.speed, colors, playback::speed, onAudio, onLyrics, onQueue, full.layoutId(Slot.Tools))
                }
            },
        ) { children, bounds ->
            val width = bounds.maxWidth
            val height = bounds.minHeight
            val miniW = miniWidth.roundToPx()
            val miniH = miniHeight.roundToPx()
            val fullH = fullHeight.roundToPx()
            val bodyW = bodyWidth.roundToPx()
            val panelW = panelWidth.roundToPx()
            val leftW = if (split) bodyW - panelW - 32.dp.roundToPx() else bodyW
            val bodyX = (width - bodyW) / 2
            val panelX = bodyX + bodyW - panelW
            fun item(slot: Slot) = children.firstOrNull { it.layoutId == slot }
            val mini = item(Slot.Mini)?.measure(Constraints.fixed(miniW, miniH))
            val header = item(Slot.Header)?.measure(Constraints.fixedWidth(bodyW))
            val panel = Constraints.fixedWidth(panelW)
            val identity = item(Slot.Identity)?.measure(panel)
            val time = item(Slot.Time)?.measure(panel)
            val transport = item(Slot.Transport)?.measure(panel)
            val tools = item(Slot.Tools)?.measure(panel)

            // Measure text and controls first. The sleeve gets the remaining space, then the
            // whole deck scrolls if large type or a short window needs more than one viewport.
            val gap = if (fullHeight < 460.dp) 6.dp.roundToPx() else 12.dp.roundToPx()
            val panelH = (identity?.height ?: 0) + (time?.height ?: 0) + (transport?.height ?: 0) +
                (tools?.height ?: 0) + 3 * gap
            val top = (header?.height ?: 0) + gap * 2
            val available = fullH - top - gap * 2
            val sleeveRoom = if (split) available else available - panelH - 2 * gap
            val artSize = minOf(leftW, sleeveRoom.coerceAtLeast(144.dp.roundToPx()))
            val bodyH = if (split) maxOf(artSize, panelH) else artSize + panelH + 2 * gap
            val extra = (available - bodyH).coerceAtLeast(0)
            val artY = top + if (split) (maxOf(bodyH, available) - artSize) / 2 else extra / 3
            val identityY = if (split) top + (maxOf(bodyH, available) - panelH) / 2
                else artY + artSize + 2 * gap + extra / 3
            val timeY = identityY + (identity?.height ?: 0) + gap
            val transportY = timeY + (time?.height ?: 0) + gap
            val toolsY = transportY + (transport?.height ?: 0) + gap
            fun between(from: Int, to: Int) = (from + (to - from) * p).roundToInt()
            val small = 48.dp.roundToPx()
            val artSide = between(small, artSize)
            val playSide = between(small, playSize.roundToPx())
            val art = item(Slot.Art)?.measure(Constraints.fixed(artSide, artSide))
            val play = item(Slot.Play)?.measure(Constraints.fixed(playSide, playSide))
            val overflow = if (p == 0f) 0 else (bodyH - available).coerceAtLeast(0)
            layout(width, height + overflow) {
                val miniX = (width - miniW) / 2
                val miniY = scroll.value
                val thumbY = miniY + (miniH - small) / 2
                val playX = miniX + miniW - 8.dp.roundToPx() - small * (if (showNext) 2 else 1)
                val playLeft = between(playX, panelX + (panelW - playSize.roundToPx()) / 2)
                val fade = ((p - .54f) / .38f).coerceIn(0f, 1f)
                mini?.placeRelativeWithLayer(miniX, miniY) { alpha = 1f - p / .18f }
                if (fade > 0f) {
                    header?.placeRelativeWithLayer(bodyX, gap / 2) {
                        alpha = fade
                        translationY = -size.height * (1f - p)
                    }
                    // The transport and type fan out from the moving play button's center.
                    val center = playLeft + (playSide - panelW) / 2
                    fun position(child: Placeable?, y: Int) {
                        child?.placeRelativeWithLayer(center, between(thumbY + small / 2, y)) {
                            transformOrigin = TransformOrigin(.5f, 0f)
                            scaleX = p
                            scaleY = p
                            alpha = fade
                        }
                    }
                    position(identity, identityY)
                    position(time, timeY)
                    position(transport, transportY)
                    position(tools, toolsY)
                }
                art?.placeRelative(
                    between(miniX + 10.dp.roundToPx(), bodyX + (leftW - artSize) / 2),
                    between(thumbY, artY),
                )
                play?.placeRelative(playLeft, between(thumbY, transportY))
            }
        }
    }
}

private enum class Slot { Art, Play, Mini, Header, Identity, Time, Transport, Tools }
