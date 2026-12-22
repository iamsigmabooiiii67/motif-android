package app.motif.player.now

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Composable
internal fun PlayPauseIcon(playing: Boolean, color: Color, modifier: Modifier = Modifier) {
    val morph by animateFloatAsState(
        targetValue = if (playing) 1f else 0f,
        animationSpec = spring(dampingRatio = .84f, stiffness = 580f),
        label = "Play and pause",
    )
    Canvas(modifier) {
        scale(size.width / 24f, size.height / 24f, Offset.Zero) {
            fun polygon(left: Float, right: Float, insetLeft: Float, insetRight: Float) {
                val shape = Path().apply {
                    moveTo(left, insetLeft)
                    lineTo(right, insetRight)
                    lineTo(right, 24f - insetRight)
                    lineTo(left, 24f - insetLeft)
                    close()
                }
                drawPath(shape, color)
                drawPath(shape, color, style = Stroke(width = 1.5f, join = StrokeJoin.Round))
            }
            val seam = 8f - 4f * morph
            polygon(6f, 13f - 3.5f * morph, 4f, seam)
            polygon(13f + 1.5f * morph, 20f - 2f * morph, seam, 12f - 8f * morph)
        }
    }
}

internal enum class Glyph { Previous, Next, Shuffle, Repeat, RepeatOne, Sleep, Audio, Lyrics, Grip, Current }

@Composable
internal fun PlayerIcon(icon: Glyph, color: Color, size: Dp = 24.dp) {
    Canvas(Modifier.size(size)) {
        scale(this.size.width / 24f, this.size.height / 24f, Offset.Zero) {
            val pen = Stroke(width = 2f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            fun line(x: Float, y: Float, x2: Float, y2: Float) {
                drawLine(color, Offset(x, y), Offset(x2, y2), 2f, StrokeCap.Round)
            }
            fun trace(build: Path.() -> Unit) = drawPath(Path().apply(build), color, style = pen)
            when (icon) {
                Glyph.Next, Glyph.Previous -> {
                    val forward = icon == Glyph.Next
                    val left = if (forward) 5f else 19f
                    val right = if (forward) 15f else 9f
                    val stop = if (forward) 18f else 6f
                    val triangle = Path().apply {
                        moveTo(left, 5.5f); lineTo(right, 12f); lineTo(left, 18.5f); close()
                    }
                    drawPath(triangle, color)
                    drawPath(triangle, color, style = Stroke(1.25f, join = StrokeJoin.Round))
                    drawLine(color, Offset(stop, 5.5f), Offset(stop, 18.5f), 2.5f, StrokeCap.Round)
                }
                Glyph.Shuffle -> {
                    trace {
                        moveTo(3f, 18f); lineTo(5f, 18f)
                        cubicTo(11f, 18f, 12f, 6f, 18f, 6f); lineTo(21f, 6f)
                        moveTo(18f, 3f); lineTo(21f, 6f); lineTo(18f, 9f)
                        moveTo(3f, 6f); lineTo(5f, 6f); quadraticTo(7f, 6f, 9f, 9f)
                        moveTo(14f, 15f); quadraticTo(16f, 18f, 18f, 18f); lineTo(21f, 18f)
                        moveTo(18f, 15f); lineTo(21f, 18f); lineTo(18f, 21f)
                    }
                }
                Glyph.Repeat, Glyph.RepeatOne -> {
                    trace {
                        moveTo(3f, 12f); lineTo(3f, 9f); quadraticTo(3f, 6f, 6f, 6f); lineTo(20f, 6f)
                        moveTo(17f, 3f); lineTo(20f, 6f); lineTo(17f, 9f)
                        moveTo(21f, 12f); lineTo(21f, 15f); quadraticTo(21f, 18f, 18f, 18f); lineTo(4f, 18f)
                        moveTo(7f, 15f); lineTo(4f, 18f); lineTo(7f, 21f)
                    }
                    if (icon == Glyph.RepeatOne) trace {
                        moveTo(10.5f, 10.5f); lineTo(12.5f, 9.5f); lineTo(12.5f, 14.5f)
                    }
                }
                Glyph.Sleep -> {
                    trace {
                        moveTo(10f, 3f)
                        cubicTo(5f, 4f, 2f, 9f, 3.5f, 14.5f)
                        cubicTo(6f, 23f, 18f, 23f, 21f, 14f)
                        cubicTo(14f, 16.5f, 7.5f, 10f, 10f, 3f); close()
                    }
                    line(17f, 3f, 17f, 9f); line(14f, 6f, 20f, 6f)
                }
                Glyph.Audio -> {
                    for (i in 0..2) {
                        val y = 5f + 7f * i
                        val x = if (i == 1) 15f else 9f
                        line(3f, y, x - 2.5f, y); line(x + 2.5f, y, 21f, y)
                        drawCircle(color, 2.25f, Offset(x, y), style = pen)
                    }
                }
                Glyph.Lyrics -> {
                    line(3f, 5f, 16f, 5f); line(3f, 10f, 12f, 10f); line(3f, 15f, 8f, 15f)
                    drawOval(color, Offset(11f, 15f), Size(7f, 6f))
                    trace { moveTo(17f, 18f); lineTo(17f, 9f); lineTo(21f, 10.5f) }
                }
                Glyph.Grip -> for (x in 9..15 step 6) {
                    for (y in 6..18 step 6) drawCircle(color, 1.6f, Offset(x.toFloat(), y.toFloat()))
                }
                Glyph.Current -> {
                    drawCircle(color, 7f, Offset(12f, 12f), style = pen)
                    drawCircle(color, 2f, Offset(12f, 12f))
                    line(2f, 12f, 5f, 12f); line(19f, 12f, 22f, 12f)
                    line(12f, 2f, 12f, 5f); line(12f, 19f, 12f, 22f)
                }
            }
        }
    }
}
