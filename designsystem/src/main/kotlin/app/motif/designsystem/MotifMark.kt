package app.motif.designsystem

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

/** Motif's twin arches and record spindle, set on the tangerine label. */
@Composable
public fun MotifMark(modifier: Modifier = Modifier): Unit {
    val mark = rememberMark()
    Canvas(modifier.size(40.dp)) {
        square(76f) {
            drawRoundRect(Tangerine, size = Size(76f, 76f), cornerRadius = CornerRadius(21f))
            translate(-16f, -16f) {
                drawCircle(Citrus, 5f, Spindle)
                drawPath(mark, Ink)
            }
        }
    }
}

internal val Spindle = Offset(72.5f, 64f)

@Composable
internal fun rememberMark(): Path {
    val data = stringResource(R.string.motif_mark_path)
    return remember(data) { stencil(data) }
}

internal fun stencil(data: String): Path = PathParser().parsePathString(data).toPath().apply {
    fillType = PathFillType.EvenOdd
}

internal inline fun DrawScope.square(units: Float, draw: DrawScope.() -> Unit) {
    val side = size.minDimension
    if (side == 0f) return
    translate((size.width - side) / 2, (size.height - side) / 2) {
        scale(side / units, pivot = Offset.Zero, block = draw)
    }
}
