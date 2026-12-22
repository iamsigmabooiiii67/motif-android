package app.motif.designsystem

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.unit.dp
import kotlin.random.Random

/** The original Motif jacket and its partially exposed LP. */
@Composable
public fun Sleeve(modifier: Modifier = Modifier): Unit {
    val mark = rememberMark()
    Canvas(modifier.size(296.dp), contentDescription = "A record sliding out of a printed Motif sleeve") {
        // At thumbnail size the fine grooves would alias into a single gray band.
        val fine = size.minDimension >= 440f
        square(1000f) {
            drawVinyl(fine)
            translate(44f, 308f) {
                rotate(-10f, Offset.Zero) { drawJacket(mark, fine) }
            }
        }
    }
}

private val Hub = Offset(655f, 335f)
private val Vinyl = Brush.sweepGradient(
    0f to Color(0xFF111212),
    0.065f to Color(0xFF464944),
    0.087f to Color(0xFF2B2F30),
    0.12f to Color(0xFF111211),
    0.40f to Color(0xFF242827),
    0.60f to Color(0xFF121312),
    0.69f to Color(0xFF343734),
    0.76f to Color(0xFF111211),
    0.84f to Color(0xFF515551),
    0.862f to Color(0xFF343837),
    0.902f to Color(0xFF141514),
    1f to Color(0xFF111212),
    center = Hub,
)

private fun DrawScope.drawVinyl(fine: Boolean) {
    drawCircle(Color.Black.copy(alpha = 0.12f), 305f, Hub + Offset(7f, 14f))
    drawCircle(Color.Black, 302f, Hub + Offset(0f, 5f))
    drawCircle(Vinyl, 302f, Hub)
    drawCircle(Bone.copy(alpha = 0.48f), 301f, Hub, style = Stroke(2.5f))
    drawCircle(Color.Black, 294f, Hub, style = Stroke(5f))

    val ridge = Stroke(if (fine) 1.7f else 3.2f)
    val pitch = if (fine) 5 else 10
    for (radius in 120..285 step pitch) {
        if (radius == 170 || radius == 230) continue
        drawCircle(Bone.copy(alpha = 0.22f), radius.toFloat(), Hub, style = ridge)
        drawCircle(Color.Black.copy(alpha = 0.54f), radius - 2.4f, Hub + Offset(1f, 0f), style = ridge)
    }
    drawCircle(Color.Black, 110f, Hub, style = Stroke(8f))
    translate(Hub.x, Hub.y) {
        rotate(14f, Offset.Zero) { drawLabel() }
    }
}

private val SideA = stencil("M-22,-25 L-6,-66 H6 L22,-25 H9 L7,-32 H-7 L-9,-25 Z M-4,-41 H4 L0,-53 Z")

private fun DrawScope.drawLabel() {
    drawCircle(Bone, 103f, Offset.Zero)
    drawCircle(Citrus, 100f, Offset.Zero)
    drawArc(Tangerine, 0f, 180f, true, Offset(-100f, -100f), Size(200f, 200f))
    drawCircle(Ink, 89f, Offset.Zero, style = Stroke(2f))
    drawPath(SideA, Ink)
    drawRect(Ink, Offset(-39f, 34f), Size(78f, 6f))
    drawRect(Ink, Offset(-25f, 47f), Size(50f, 4f))
    drawCircle(Bone, 17f, Offset.Zero)
    drawCircle(Ink, 11f, Offset.Zero)
}

private val Jacket = stencil(
    "M8,0 H366 C366,140 480,254 620,254 V612 Q620,620 612,620 H8 Q0,620 0,612 V8 Q0,0 8,0 Z",
)

private fun DrawScope.drawJacket(mark: Path, fine: Boolean) {
    translate(14f, 22f) { drawPath(Jacket, Color.Black.copy(alpha = 0.13f)) }
    translate(5f, 10f) { drawPath(Jacket, Color(0xFF9D390D)) }
    translate(2f, 5f) { drawPath(Jacket, Bone) }
    drawPath(Jacket, Tangerine)
    clipPath(Jacket) {
        drawSleevePrint(fine)
        translate(3f, 3f) { drawWordmark(mark, Bone) }
        drawWordmark(mark, Ink)
        if (fine) drawGrain()
        drawLine(Ink.copy(alpha = 0.18f), Offset(11f, 0f), Offset(11f, 620f), 3f)
        drawLine(Bone.copy(alpha = 0.4f), Offset(7f, 0f), Offset(7f, 620f), 3f)
    }
    drawPath(Jacket, Bone.copy(alpha = 0.44f), style = Stroke(2f))
}

private const val Crest = "M-25,214 C117,214 114,45 249,45 C384,45 340,258 486,258 C558,258 578,193 654,190"
private val Groove = stencil(Crest)
private val Ribbon = stencil(
    "$Crest V310 C578,313 558,378 486,378 C340,378 384,165 249,165 C114,165 117,334 -25,334 Z",
)
private val Halftone = Path().apply {
    for (row in -7..7) {
        for (column in -7..7) {
            val x = column * 13f + if (row % 2 == 0) 6.5f else 0f
            val y = row * 13f
            if (x * x + y * y > 94f * 94f) continue
            addOval(Rect(Offset(249f + x, 280f + y), 3.3f + x * 0.022f + y * 0.012f))
        }
    }
}

private fun DrawScope.drawSleevePrint(fine: Boolean) {
    drawCircle(Citrus, 207f, Offset(50f, 42f))
    repeat(6) { ray ->
        rotate(ray * 30f, Offset(78f, 78f)) {
            drawRect(Ink, Offset(71f, 26f), Size(14f, 104f))
        }
    }
    drawCircle(Bone, 101f, Offset(249f, 280f))
    drawPath(Halftone, Ink)
    drawPath(Ribbon, Ink)
    val line = Stroke(if (fine) 4f else 6f)
    for (i in 1..6) {
        translate((3.5f - i) * 1.5f, i * 17f) { drawPath(Groove, Bone, style = line) }
    }
}

private val Lettering = stencil(
    """
    M208,523 A66,66 0,1 0,340,523 A66,66 0,1 0,208,523 Z
    M247,523 A27,27 0,1 0,301,523 A27,27 0,1 0,247,523 Z
    M361,425 L400,410 V460 H433 V494 H400 V533 Q400,552 420,552 H433 V588 H413
    Q361,588 361,534 V494 H346 V460 H361 Z
    M446,460 H486 V588 H446 Z
    M445,427 A21,21 0,1 0,487,427 A21,21 0,1 0,445,427 Z
    M516,588 V494 H499 V460 H516 Q516,408 572,408 H595 V442 H575 Q555,442 555,460
    H590 V494 H555 V588 Z
    """,
)

private fun DrawScope.drawWordmark(mark: Path, color: Color) {
    drawPath(Lettering, color)
    translate(24f, 458f) {
        scale(3.15f, Offset.Zero) {
            translate(-26f, -32f) {
                drawCircle(Citrus, 5f, Spindle)
                drawPath(mark, color)
            }
        }
    }
}

// Fixed, batched point clouds keep the paper fibers in register across redraws and resizing.
private fun flecks(seed: Int, count: Int): FloatArray {
    val random = Random(seed)
    return FloatArray(count * 2) { random.nextFloat() * 620f }
}

private val Pigment = flecks(91, 5100)
private val Fibers = flecks(37, 2800)
private val PigmentPaint = Paint().apply {
    color = Ink.copy(alpha = 0.23f)
    strokeWidth = 1.6f
}
private val FiberPaint = Paint().apply {
    color = Bone.copy(alpha = 0.36f)
    strokeWidth = 2.1f
}

private fun DrawScope.drawGrain() {
    drawIntoCanvas { canvas ->
        canvas.drawRawPoints(PointMode.Points, Pigment, PigmentPaint)
        canvas.drawRawPoints(PointMode.Points, Fibers, FiberPaint)
    }
}
