package app.motif.lyrics

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

// LRCLIB projects Lyricsfile to centisecond LRC and drops word times. Only enrich cues
// when both the projected time and the complete text agree with the block-style YAML.
internal fun List<Line>.withWordTimes(document: String): List<Line> {
    if (isEmpty() || document.length > 512_000) return this
    val rows = document.lineSequence()
        .dropWhile { it.trimEnd() != "lines:" }.drop(1)
        .takeWhile { it.isBlank() || it.startsWith(' ') || it.startsWith("- ") }
        .filter { it.isNotBlank() }.toList()
    val cues = mutableMapOf<Pair<Long, String>, List<Word>>()
    for (block in rows.items()) {
        val time = block.startTime() ?: continue
        val header = block.indexOfFirst { it.trimEnd() == "words:" }
        if (header < 0) continue
        val words = block.drop(header + 1).items().map { it.word() }
        if (words.isEmpty() || null in words) continue
        val timed = words.filterNotNull()
        if (!timed.inTimeOrder()) continue
        cues[time / 10 to timed.joinToString("") { it.text }] = timed
    }
    return map { line ->
        val words = cues[line.timeMs / 10 to line.text]
        if (words == null || line.words.isNotEmpty()) line else line.copy(words = words)
    }
}

private fun List<String>.items(): List<List<String>> {
    val first = firstOrNull { it.trimStart().startsWith("- ") } ?: return emptyList()
    val prefix = first.takeWhile { it == ' ' } + "- "
    val boundaries = indices.filter { this[it].startsWith(prefix) } + size
    return boundaries.zipWithNext { from, to -> subList(from, to).map { it.drop(prefix.length) } }
}

private fun List<String>.startTime(): Long? = firstOrNull { it.startsWith("start_ms:") }
    ?.substringAfter(':')?.trim()?.toLongOrNull()?.takeIf { it in 0..86_400_000L }

private fun List<String>.word(): Word? {
    val time = startTime() ?: return null
    val raw = firstOrNull { it.startsWith("text:") }?.substringAfter(':')?.trim() ?: return null
    val text = when {
        raw.startsWith('"') -> try {
            Json.decodeFromString<String>(raw)
        } catch (_: SerializationException) {
            return null
        }
        raw.startsWith('\'') && raw.endsWith('\'') -> raw.removeSurrounding("'").replace("''", "'")
        else -> raw
    }
    return Word(time, text)
}
