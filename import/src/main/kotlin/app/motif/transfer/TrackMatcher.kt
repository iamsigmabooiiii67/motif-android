package app.motif.transfer

import app.motif.library.Entry
import app.motif.library.Track
import app.motif.library.youtubeId
import java.text.Normalizer
import kotlin.math.abs

internal data class Suggestion(val track: Track, val confidence: Int, val reason: String)

internal data class Match(val automatic: Track?, val suggestions: List<Suggestion>)

private val accents = Regex("[\u0300-\u036f]")
private val punctuation = Regex("""[^\p{L}\p{N}\p{M}]+""")
private val recordingCode = Regex("[A-Z]{2}[A-Z0-9]{3}[0-9]{7}")
private val version = Regex("""(?i)\s+(?:[\[(]|[-–—]\s+(?:live|remaster|radio|edit|mix|deluxe)|feat\.?\s)""")

private fun normalized(text: String): String = Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD)
    .replace(accents, "").replace("'", "").replace("’", "").replace("&", " and ")
    .replace(punctuation, " ").trim()

private fun code(raw: String?): String? {
    val value = raw?.uppercase()?.filter(Char::isLetterOrDigit) ?: return null
    val code = if (value.length == 16) value.removePrefix("ISRC") else value
    return code.takeIf(recordingCode::matches)
}

private fun baseTitle(title: String): String = normalized(title.split(version, limit = 2).first())

private fun fileKey(path: String) = path.lowercase().trimStart('/').replaceFirst(storageRoot, "primary:")
private val storageRoot = Regex("^(?:storage/emulated/0|sdcard)/")

private class IndexedTrack(val track: Track) {
    val title = normalized(track.title)
    val artist = normalized(track.artist)
    val album = normalized(track.album)
    val isrc = code(track.isrc)
    // MediaStore URIs end in a row number. The scanner's storage ID retains the original document path.
    val path = fileKey(if (track.id.startsWith("storage:")) track.id.removePrefix("storage:") else decodedPath(track.uri))
    val filename = path.substringAfterLast('/').substringAfterLast(':')
    val search = "$title $artist $album ${normalized(track.folder)} ${normalized(filename)}"
}

/** Reused across all entries, including manual lookups. Only the manual search scans the library. */
internal class TrackMatcher(tracks: List<Track>) {
    private val indexed = tracks.filter { it.youtubeId == null }.map(::IndexedTrack)
    private val byId = indexed.associate { it.track.id to it.track }
    private val byIsrc = indexed.filter { it.isrc != null }.groupBy { it.isrc }
    private val byTitle = indexed.groupBy { it.title }
    private val byBase = indexed.groupBy { baseTitle(it.track.title) }
    private val byFile = indexed.groupBy { it.filename }

    fun track(id: String?): Track? = id?.let(byId::get)

    fun search(query: String, limit: Int = 60): List<Track> {
        val terms = normalized(query).split(' ').filter { it.isNotBlank() }
        if (terms.isEmpty()) return emptyList()
        return indexed.asSequence().filter { song -> terms.all { it in song.search } }
            .take(limit).map { it.track }.toList()
    }

    fun match(entry: Entry): Match {
        val isrc = code(entry.isrc)
        val artist = normalized(entry.artist)
        val title = normalized(entry.title)
        val album = normalized(entry.album)
        val path = entry.link?.takeIf { it.startsWith(PATH_HINT) }?.removePrefix(PATH_HINT)?.let(::fileKey)
        val filename = path?.substringAfterLast('/')?.substringAfterLast(':')
        val recordings = byIsrc[isrc].orEmpty()
        val candidates: Collection<IndexedTrack> = if (recordings.isNotEmpty()) recordings else buildSet {
            if (filename != null) addAll(byFile[filename].orEmpty())
            if (title.isNotEmpty()) addAll(byTitle[title].orEmpty())
            val base = baseTitle(entry.title)
            if (base.isNotEmpty() && artist.isNotEmpty()) {
                byBase[base]?.filterTo(this) { it.artist == artist }
            }
        }
        val options = candidates.map { song ->
            val sameArtist = artist.isNotEmpty() && song.artist == artist
            val sameTitle = title.isNotEmpty() && song.title == title
            val sameFile = !filename.isNullOrEmpty() && song.filename == filename
            val samePath = sameFile && (path == song.path ||
                ('/' in path && song.path.endsWith("/$path")) || ('/' in song.path && path.endsWith("/${song.path}")))
            val diff = if (entry.durationMs > 0 && song.track.durationMs > 0) {
                abs(entry.durationMs - song.track.durationMs)
            } else null
            val albumBonus = if (album.isNotBlank() && album == song.album) 2 else 0
            val (score, reason) = when {
                isrc != null && isrc == song.isrc -> 100 to "Same ISRC"
                isrc != null && song.isrc != null -> 45 to "Different ISRC"
                diff != null && diff > 3_000 -> 60 to "Different length"
                samePath -> 99 to "Same file path"
                sameTitle && sameArtist && diff != null -> 96 + albumBonus to "Artist, title and length"
                sameTitle && sameArtist -> 91 + albumBonus to "Artist and title"
                sameFile -> 85 to "Same file name"
                sameTitle && artist.isEmpty() && diff != null -> 80 + albumBonus to "Title and length"
                sameTitle && artist.isEmpty() -> 74 + albumBonus to "Title only"
                sameTitle -> 55 to "Check the artist"
                else -> 65 + albumBonus to "Possible alternate version"
            }
            Suggestion(song.track, score, reason)
        }.sortedWith(compareByDescending<Suggestion> { it.confidence }.thenBy { it.track.id }).take(5)
        val top = options.firstOrNull() ?: return Match(null, emptyList())
        val close = options.getOrNull(1)?.let { top.confidence - it.confidence < 5 } == true
        val automatic = top.track.takeIf { top.confidence == 100 || (top.confidence >= 90 && !close) }
        return Match(automatic, options)
    }
}

internal fun Entry.forLibrary(track: Track?): Entry = copy(
    trackId = track?.id,
    link = link?.takeUnless { it.startsWith(PATH_HINT) },
)
