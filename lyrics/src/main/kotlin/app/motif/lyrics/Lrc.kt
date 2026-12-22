package app.motif.lyrics

import kotlinx.serialization.Serializable

/** Word text includes its own spacing, including for languages without word separators. */
@Serializable
data class Word(val timeMs: Long, val text: String)

@Serializable
data class Line(val timeMs: Long, val text: String, val words: List<Word> = emptyList())

internal fun List<Word>.inTimeOrder(): Boolean = (1 until size).all { this[it - 1].timeMs <= this[it].timeMs }

object Lrc {
    private const val TIME = """([0-9]{1,6}):([0-5]?[0-9])(?:[.:]([0-9]{1,3}))?"""
    private val lineTag = Regex("""\[$TIME\]""")
    private val wordTag = Regex("<$TIME>")
    private val offsetTag = Regex("""\[offset\s*:\s*([+-]?[0-9]{1,9})\s*\]""", RegexOption.IGNORE_CASE)

    /** Expands repeated line tags and applies the file-wide signed offset to lines and words. */
    fun parse(raw: String): List<Line> {
        val offset = offsetTag.findAll(raw).lastOrNull()?.groupValues?.get(1)?.toLong() ?: 0L
        val lines = ArrayList<Line>()
        var remaining = 2_000_000
        for (row in raw.lineSequence()) {
            val input = row.trimStart { it == '\uFEFF' || it.isWhitespace() }
            if (!input.startsWith('[') && !input.startsWith('<')) continue
            val times = mutableListOf<Long>()
            var start = 0
            while (start < input.length) {
                val match = lineTag.matchAt(input, start) ?: break
                times += match.timeMs()
                if (lines.size + times.size > 20_000) return emptyList()
                start = match.range.last + 1
                while (start < input.length && input[start].isWhitespace()) start++
            }
            if (times.isEmpty()) {
                val firstWord = wordTag.matchAt(input, 0) ?: continue
                if (lines.size >= 20_000) return emptyList()
                times += firstWord.timeMs()
            }
            val body = input.substring(start).trimEnd()
            // A short file can contain a large number of repeats of one long, word-timed line.
            val cost = (body.length + 1L) * times.size
            if (cost > remaining) return emptyList()
            remaining -= cost.toInt()

            val words = words(body, times.first())
            val text = words?.joinToString("") { it.text } ?: body
            val timed = words?.takeIf { it.inTimeOrder() }.orEmpty()
            for (time in times) {
                val shift = time - times.first() + offset
                val shifted = if (shift == 0L) timed else timed.map { it.copy(timeMs = it.timeMs + shift) }
                lines += Line(time + offset, text, shifted)
            }
        }
        lines.sortBy { it.timeMs }
        return lines
    }

    private fun MatchResult.timeMs(): Long {
        val (minutes, seconds, fraction) = destructured
        return minutes.toLong() * 60_000 + seconds.toLong() * 1_000 + fraction.padEnd(3, '0').toLong()
    }

    private fun words(body: String, lineTime: Long): List<Word>? {
        if ('<' !in body) return null
        val result = ArrayList<Word>()
        var time = lineTime
        var start = 0
        for (tag in wordTag.findAll(body)) {
            if (tag.range.first > start) result += Word(time, body.substring(start, tag.range.first))
            time = tag.timeMs()
            start = tag.range.last + 1
        }
        if (start == 0) return null
        if (start < body.length) result += Word(time, body.substring(start))
        return result
    }

    /** Writes enhanced LRC without losing millisecond precision or clipping negative cues. */
    fun format(lines: List<Line>): String = buildString {
        var offset = 0L
        for (line in lines) {
            offset = minOf(offset, line.timeMs)
            for (word in line.words) offset = minOf(offset, word.timeMs)
        }
        if (offset < 0) appendLine("[offset:$offset]")
        lines.forEachIndexed { index, line ->
            if (index > 0) append('\n')
            append('[').append(timestamp(line.timeMs - offset)).append(']')
            if (line.words.isEmpty()) append(line.text)
            for (word in line.words) {
                append('<').append(timestamp(word.timeMs - offset)).append('>').append(word.text)
            }
        }
    }

    private fun timestamp(ms: Long): String {
        val minutes = (ms / 60_000).toString().padStart(2, '0')
        val seconds = (ms / 1_000 % 60).toString().padStart(2, '0')
        return "$minutes:$seconds.${(ms % 1_000).toString().padStart(3, '0')}"
    }

    /** Last cue at or before the playhead, including on seeks and equal timestamps. */
    fun indexAt(lines: List<Line>, positionMs: Long): Int {
        var low = 0
        var high = lines.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (lines[mid].timeMs <= positionMs) low = mid + 1 else high = mid
        }
        return low - 1
    }
}
