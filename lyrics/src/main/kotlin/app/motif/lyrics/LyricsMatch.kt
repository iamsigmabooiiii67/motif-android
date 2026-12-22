package app.motif.lyrics

import app.motif.library.Track
import java.text.Normalizer
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlinx.serialization.Serializable

private val accents = Regex("""[\u0300-\u036f]""")
private val separators = Regex("""[^\p{L}\p{M}\p{N}]+""")
private val unknownArtists = setOf("", "unknown", "unknown artist", "various artists")

// Keep version names, featured artists and track numbers: they can distinguish recordings.
private fun normalize(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFKD)
    .lowercase()
    .replace(accents, "")
    .replace("'", "")
    .replace("\u2019", "")
    .replace("&", " and ")
    .replace(separators, " ")
    .trim()

internal fun Track.knownArtist(): String? = artist.trim().takeUnless { normalize(it) in unknownArtists }

@Serializable
internal data class LrcRecord(
    val trackName: String = "",
    val name: String = "",
    val artistName: String = "",
    val albumName: String = "",
    val duration: Double? = null,
    val instrumental: Boolean = false,
    val plainLyrics: String? = null,
    val syncedLyrics: String? = null,
    val hasWordSync: Boolean = false,
    val lyricsfile: String? = null,
) {
    fun sheet(): Sheet? {
        val title = trackName.ifBlank { name }.trim()
        if (title.isEmpty()) return null
        val source = buildString {
            append("LRCLIB")
            if (albumName.isNotBlank()) append(" · ").append(albumName.trim())
            if (duration != null && duration.isFinite() && duration > 0) {
                val seconds = duration.roundToLong()
                append(" · ${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}")
            }
        }
        if (instrumental) return Sheet(title, artistName, "", instrumental = true, source = source)
        val synced = syncedLyrics?.let(Lrc::parse).orEmpty().takeIf { lines ->
            lines.any { it.text.isNotBlank() }
        }.orEmpty()
        val lines = if (hasWordSync && lyricsfile != null) synced.withWordTimes(lyricsfile) else synced
        val plain = plainLyrics.orEmpty().trim().ifBlank { lines.plainText() }
        if (plain.isBlank()) return null
        return Sheet(title, artistName, plain, lines, source = source)
    }
}

/** Even /api/get can return a different version. Apply the same checks as for search. */
internal fun matchLyrics(track: Track, records: List<LrcRecord>): Lookup {
    val title = normalize(track.title)
    val artist = normalize(track.artist)
    val album = normalize(track.album)
    val candidates = records.mapNotNull { record -> record.sheet()?.let { record to it } }
        .sortedBy { (record, _) ->
            record.duration?.let { abs(track.durationMs - it * 1_000) } ?: Double.MAX_VALUE
        }
    val (matches, others) = candidates.partition { (record, sheet) ->
        val seconds = record.duration
        title.isNotEmpty() && title == normalize(sheet.title) &&
            artist !in unknownArtists && artist == normalize(sheet.artist) &&
            track.durationMs > 0 && seconds != null && seconds > 0 &&
            seconds in (track.durationMs - 2_000) / 1_000.0..(track.durationMs + 2_000) / 1_000.0
    }
    val sameAlbum = matches.filter { (record, _) -> album.isNotEmpty() && album == normalize(record.albumName) }
    val best = sameAlbum.ifEmpty {
        matches.filter { (record, _) -> album.isEmpty() || record.albumName.isBlank() }
    }
    val versions = best.map { (_, sheet) -> sheet.plain.trim() to sheet.instrumental }.distinct()
    if (versions.size == 1) {
        val preferred = best.maxBy { (_, sheet) ->
            when {
                sheet.lines.any { it.words.isNotEmpty() } -> 2
                sheet.lines.isNotEmpty() -> 1
                else -> 0
            }
        }
        return Lookup(sheet = preferred.second)
    }
    return Lookup(choices = (matches + others).map { it.second }.distinct())
}
