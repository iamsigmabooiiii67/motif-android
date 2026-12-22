package app.motif.lyrics

import app.motif.library.Track
import kotlinx.serialization.Serializable

@Serializable
data class Sheet(
    val title: String,
    val artist: String,
    val plain: String,
    val lines: List<Line> = emptyList(),
    val instrumental: Boolean = false,
    val source: String = "",
)

/** Only [sheet] is safe to display automatically. [choices] require explicit selection. */
@Serializable
data class Lookup(
    val sheet: Sheet? = null,
    val choices: List<Sheet> = emptyList(),
    val error: String? = null,
)

interface LyricsProvider {
    suspend fun lookup(track: Track): Lookup
    suspend fun search(query: String): List<Sheet>
}

internal fun List<Line>.plainText(): String = joinToString("\n") { it.text }.trim()

private val metadata = Regex("""\[(?:ar|ti|al|au|by|re|ve|length|offset|tool):.*\]""", RegexOption.IGNORE_CASE)
private val instrumentalTag = Regex("""\[au:\s*instrumental\s*\]""", RegexOption.IGNORE_CASE)

internal fun Track.localSheet(raw: String, source: String): Sheet? {
    val text = raw.trim('\u0000', '\uFEFF').trim()
    if (text.isEmpty()) return null
    if (text.lineSequence().any { instrumentalTag.matches(it.trim()) }) {
        return Sheet(title, artist, "", instrumental = true, source = source)
    }
    val lines = Lrc.parse(text)
    val plain = if (lines.isEmpty()) {
        text.lineSequence().filterNot { metadata.matches(it.trim()) }.joinToString("\n").trim()
    } else {
        lines.plainText()
    }
    if (plain.isBlank()) return null
    return Sheet(title, artist, plain, lines, source = source)
}
