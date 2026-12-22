package app.motif.player.now

import android.graphics.Bitmap
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.palette.graphics.Palette
import app.motif.designsystem.Sleeve
import app.motif.playback.Playback
import coil3.BitmapImage
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.allowHardware
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class PlayerColors(
    val paper: Color,
    val wash: Color,
    val glow: Color,
    val ink: Color,
    val subtle: Color,
    val accent: Color,
    val onAccent: Color,
)

@Composable
internal fun playerColors(bitmap: Bitmap?): PlayerColors {
    var palette by remember(bitmap) { mutableStateOf<Palette?>(null) }
    LaunchedEffect(bitmap) {
        if (bitmap != null && !bitmap.isRecycled && bitmap.config != Bitmap.Config.HARDWARE) {
            palette = withContext(Dispatchers.Default) {
                Palette.from(bitmap).resizeBitmapArea(128 * 128).maximumColorCount(18).generate()
            }
        }
    }
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.surface.luminance() < .4f
    val swatch = palette?.vibrantSwatch ?: palette?.dominantSwatch
    val tint = swatch?.let { Color(it.rgb) } ?: scheme.primary
    val ambient = (palette?.mutedSwatch ?: palette?.dominantSwatch)?.let { Color(it.rgb) } ?: scheme.tertiary
    val paper by animateColorAsState(lerp(scheme.surface, ambient, .09f), tween(360), label = "Paper")
    val wash by animateColorAsState(lerp(scheme.surface, tint, .26f), tween(420), label = "Cover wash")
    val glow by animateColorAsState(lerp(scheme.surface, ambient, .39f), tween(420), label = "Halo")
    val key = remember(swatch, dark, scheme.primary) {
        if (swatch == null) scheme.primary else {
            val hsl = swatch.hsl
            var lightness = if (dark) .72f else .37f
            var color = Color.hsl(hsl[0], hsl[1], lightness)
            while ((dark && color.luminance() < .48f) || (!dark && color.luminance() > .135f)) {
                lightness += if (dark) .03f else -.03f
                color = Color.hsl(hsl[0], hsl[1], lightness.coerceIn(0f, 1f))
            }
            color
        }
    }
    val accent by animateColorAsState(key, tween(320), label = "Record label")
    return PlayerColors(
        paper, wash, glow, scheme.onSurface, lerp(paper, scheme.onSurface, .78f), accent,
        if (accent.luminance() > .18f) Color.Black else Color.White,
    )
}

internal fun Modifier.playerPaper(colors: PlayerColors, expansion: Float) = drawWithCache {
    val background = Brush.linearGradient(
        listOf(colors.wash, colors.paper, colors.paper),
        start = Offset(size.width * .77f, 0f), end = Offset(size.width * .25f, size.height),
    )
    val origin = Offset(size.width * .82f, size.height * .19f)
    val radius = size.minDimension.coerceAtLeast(1f) * .64f
    val halo = Brush.radialGradient(listOf(colors.glow, colors.glow.copy(alpha = 0f)), origin, radius)
    val groove = Stroke(.8.dp.toPx())
    onDrawBehind {
        drawRect(background)
        drawRect(halo, alpha = expansion * .74f)
        repeat(7) { i ->
            drawCircle(colors.ink.copy(alpha = .054f), radius * (.64f + i * .044f), origin, style = groove)
        }
    }
}

@Composable
internal fun SharedCover(
    model: String?,
    playback: Playback,
    expansion: Float,
    reduceMotion: Boolean,
    colors: PlayerColors,
    onBitmap: (Bitmap?) -> Unit,
    modifier: Modifier,
) {
    val context = LocalContext.current
    // Decode once at sleeve resolution even if the first layout is the mini player.
    val request = remember(context, model) {
        model?.let { ImageRequest.Builder(context).data(it).size(1200).allowHardware(false).build() }
    }
    val feedback = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    var loaded by remember(request) { mutableStateOf(false) }
    var settling by remember { mutableStateOf<Job?>(null) }
    var drag by remember { mutableFloatStateOf(0f) }
    var width by remember { mutableFloatStateOf(1f) }
    val fling = with(LocalDensity.current) { 640.dp.toPx() }
    val hint by remember {
        derivedStateOf {
            when {
                drag > width * .13f -> Glyph.Previous
                drag < -width * .13f -> Glyph.Next
                else -> null
            }
        }
    }
    val swipe = rememberDraggableState { delta ->
        drag = (drag + delta).coerceIn(-width * .65f, width * .65f)
    }
    Box(
        modifier.onSizeChanged { width = it.width.toFloat().coerceAtLeast(1f) }
            .draggable(
                state = swipe,
                orientation = Orientation.Horizontal,
                enabled = expansion == 1f,
                onDragStarted = { settling?.cancel() },
                onDragStopped = { velocity ->
                    val intent = if (abs(velocity) >= fling) velocity else drag
                    val canSkip = intent > 0f || playback.state.value.canAdvance
                    if (canSkip && (abs(velocity) >= fling || abs(drag) > width * .21f)) {
                        feedback.performHapticFeedback(HapticFeedbackType.GestureEnd)
                        if (intent < 0) playback.next() else playback.previous()
                    }
                    if (reduceMotion) drag = 0f
                    else settling = scope.launch {
                        animate(drag, 0f, velocity, spring(dampingRatio = .86f, stiffness = 440f)) { v, _ ->
                            drag = v.coerceIn(-width * .75f, width * .75f)
                        }
                    }
                },
            ),
    ) {
        hint?.let { direction ->
            Box(Modifier.align(if (direction == Glyph.Next) Alignment.CenterEnd else Alignment.CenterStart)) {
                PlayerIcon(direction, colors.accent, 32.dp)
            }
        }
        Box(
            Modifier.fillMaxSize().graphicsLayer {
                translationX = drag * expansion
                rotationZ = if (reduceMotion) 0f else drag / width * 9f
            }.shadow((2 + expansion * 14).dp, RoundedCornerShape((10 + expansion * 10).dp))
                .background(colors.wash).clearAndSetSemantics { },
        ) {
            if (!loaded) Sleeve(Modifier.fillMaxSize())
            if (request != null) {
                AsyncImage(
                    model = request,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    onSuccess = {
                        loaded = true
                        onBitmap((it.result.image as? BitmapImage)?.bitmap)
                    },
                    onError = {
                        loaded = false
                        onBitmap(null)
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}
