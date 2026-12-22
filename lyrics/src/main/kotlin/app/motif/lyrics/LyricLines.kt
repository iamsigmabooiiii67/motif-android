package app.motif.lyrics

import android.animation.ValueAnimator
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.LongState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

@Composable
internal fun LyricLines(
    sheet: Sheet,
    sizeSp: Int,
    position: LongState,
    delayMs: Int,
    onSeek: (Long) -> Unit,
) {
    val lines = sheet.lines
    val style = MaterialTheme.typography.headlineMedium.copy(
        fontSize = sizeSp.sp,
        lineHeight = (sizeSp * 1.3f).sp,
        fontWeight = if (lines.isEmpty()) FontWeight.Medium else FontWeight.SemiBold,
    )
    if (lines.isEmpty()) {
        val plain = remember(sheet) { sheet.plain.lines() }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(24.dp)) {
            items(plain.size) { index ->
                Text(plain[index], Modifier.padding(vertical = 6.dp), style = style)
            }
        }
        return
    }

    val current by remember(lines, position, delayMs) {
        derivedStateOf { Lrc.indexAt(lines, position.longValue - delayMs) }
    }
    val list = rememberLazyListState(initialFirstVisibleItemIndex = current.coerceAtLeast(0))
    val animate = ValueAnimator.areAnimatorsEnabled()
    var following by rememberSaveable { mutableStateOf(true) }
    val manualScroll = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y != 0f) following = false
                return Offset.Zero
            }
        }
    }
    if (!following) {
        val timeout = LocalAccessibilityManager.current?.calculateRecommendedTimeoutMillis(
            originalTimeoutMillis = 7_000L, containsText = true, containsControls = true,
        ) ?: 7_000L
        LaunchedEffect(list.isScrollInProgress, timeout) {
            if (!list.isScrollInProgress) {
                delay(timeout)
                following = true
            }
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        LaunchedEffect(following, current, sizeSp, maxHeight, animate) {
            if (!following) return@LaunchedEffect
            val target = current.coerceAtLeast(0)
            if (animate) list.animateScrollToItem(target) else list.scrollToItem(target)
        }
        LazyColumn(
            modifier = Modifier.fillMaxSize().nestedScroll(manualScroll),
            state = list,
            contentPadding = PaddingValues(top = maxHeight * .32f, bottom = maxHeight * .58f),
        ) {
            items(lines.size) { index ->
                val line = lines[index]
                val active = index == current
                val accent = MaterialTheme.colorScheme.primary
                Box(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .drawBehind {
                            if (active) {
                                drawRect(accent.copy(alpha = .07f))
                                val x = if (layoutDirection == LayoutDirection.Ltr) 12.dp.toPx() else size.width - 12.dp.toPx()
                                val center = Offset(x, size.height / 2)
                                drawCircle(accent, 5.dp.toPx(), center, style = Stroke(1.5.dp.toPx()))
                                drawCircle(accent, 2.dp.toPx(), center)
                            }
                        }
                        .semantics { if (active) stateDescription = "Current lyric" }
                        .onFocusChanged { if (it.isFocused && !active) following = false }
                        .clickable(role = Role.Button, onClickLabel = "Seek to this line") {
                            onSeek(line.timeMs)
                            following = true
                        }
                        .heightIn(min = 48.dp)
                        .padding(start = 28.dp, end = 16.dp, top = 12.dp, bottom = 12.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (active && animate && line.words.isNotEmpty() && line.text.isNotBlank()) {
                        WordFill(line, lines.getOrNull(index + 1)?.timeMs, position, delayMs, style)
                    } else {
                        Text(
                            line.text.ifBlank { "Instrumental break" },
                            style = if (line.text.isBlank()) MaterialTheme.typography.labelLarge else style,
                            color = if (active) accent else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        if (!following) {
            FilledTonalButton(
                onClick = { following = true },
                modifier = Modifier.align(Alignment.BottomCenter).padding(12.dp).heightIn(min = 48.dp),
            ) { Text("Jump to current line") }
        }
    }
}

private data class WordRun(val start: Long, val end: Long, val bounds: Rect, val rtl: Boolean)

// Measure once per text layout. Word text includes separators and can wrap onto another row.
private fun TextLayoutResult.wordRuns(line: Line, nextLineMs: Long?): List<WordRun> = buildList {
    var offset = 0
    line.words.forEachIndexed { index, word ->
        val end = (offset + word.text.length).coerceAtMost(line.text.length)
        val until = line.words.getOrNull(index + 1)?.timeMs ?: nextLineMs ?: (word.timeMs + 900)
        val duration = (until - word.timeMs).coerceAtLeast(1)
        val start = offset
        while (offset < end) {
            val stop = minOf(end, getLineEnd(getLineForOffset(offset)).coerceAtLeast(offset + 1))
            add(
                WordRun(
                    word.timeMs + duration * (offset - start) / word.text.length,
                    word.timeMs + duration * (stop - start) / word.text.length,
                    getPathForRange(offset, stop).getBounds(),
                    getBidiRunDirection(offset) == ResolvedTextDirection.Rtl,
                ),
            )
            offset = stop
        }
    }
}

@Composable
private fun WordFill(line: Line, nextLineMs: Long?, position: LongState, delayMs: Int, style: TextStyle) {
    val accent = MaterialTheme.colorScheme.primary
    var layout by remember(line) { mutableStateOf<TextLayoutResult?>(null) }
    Text(
        text = line.text,
        style = style,
        color = MaterialTheme.colorScheme.onSurface,
        onTextLayout = { layout = it },
        modifier = Modifier.drawWithCache {
            val measured = layout
            val runs = measured?.wordRuns(line, nextLineMs).orEmpty()
            val mask = Path()
            onDrawWithContent {
                drawContent()
                if (measured == null) return@onDrawWithContent
                // Only invalidate drawing on a frame, not the layout or the lyric list.
                val now = position.longValue - delayMs
                mask.reset()
                for (run in runs) {
                    if (now < run.start) break
                    val box = run.bounds
                    if (now >= run.end) {
                        mask.addRect(box)
                        continue
                    }
                    val width = box.width * (now - run.start).toFloat() / (run.end - run.start)
                    mask.addRect(if (run.rtl) box.copy(left = box.right - width) else box.copy(right = box.left + width))
                    break
                }
                if (!mask.isEmpty) clipPath(mask) { drawText(measured, color = accent) }
            }
        },
    )
}
