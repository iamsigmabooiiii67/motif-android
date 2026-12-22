package app.motif.transfer

import app.motif.library.Entry
import java.net.URI
import java.net.URLDecoder
import java.util.UUID
import kotlin.math.roundToLong
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** The stable source identifies one remote list or document, independent of its contents. */
@Serializable
data class IncomingPlaylist(val name: String, val source: String, val entries: List<Entry>)

interface ImportProvider {
    suspend fun load(): List<IncomingPlaylist>
}

internal object PlaylistParser {
    private val separator = Regex("""\s+[-–—]\s+""")
    private val trackNumber = Regex("""^(?:\d{1,3}\s*[-._]\s*|0\d\s+)(?=\D)""")
    private val spotifySource = Regex("spotify:(?:playlist:)?([A-Za-z0-9]+)")
    private val spotifyLikes = Regex("spotify:liked:[A-Za-z0-9_-]{43}")

    fun parse(filename: String, document: String, text: String): List<IncomingPlaylist> {
        val input = text.removePrefix("\uFEFF").trim()
        require(input.isNotEmpty() && '\u0000' !in input) { "Choose a non-empty text playlist." }
        val name = filename.substringBeforeLast('.').trim().ifBlank { "Imported playlist" }
        val source = "file:${sourceToken(document)}"
        val extension = filename.substringAfterLast('.', "").lowercase()
        val lists = when {
            extension in setOf("m3u", "m3u8") || input.startsWith("#EXT", true) ->
                listOf(m3u(input, name, source, document)).filter { it.entries.isNotEmpty() }
            extension in setOf("csv", "tsv") -> parseCsv(input, name, source)
            extension == "json" || input.first() in "[{" -> json(input, name, source)
            extension == "txt" -> listOf(paste(name, input).copy(source = source))
            input.lineSequence().first().any { it in ",;\t" } -> parseCsv(input, name, source)
            else -> throw IllegalArgumentException("Choose an M3U, M3U8, JSON or CSV playlist.")
        }
        require(lists.isNotEmpty()) { "No songs found in $filename." }
        return lists
    }

    fun paste(name: String, text: String): IncomingPlaylist {
        val label = name.trim().ifEmpty { "Pasted playlist" }
        val tracks = text.lineSequence().map { it.trim() }.filter { it.isNotBlank() }.map(::song).toList()
        require(tracks.isNotEmpty()) { "Paste one song per line." }
        return IncomingPlaylist(label, "paste:${sourceToken(label.lowercase())}", tracks)
    }

    private fun song(value: String): Entry {
        val parts = value.split(separator, limit = 2)
        return Entry(title = parts.last().trim(), artist = if (parts.size == 2) parts.first().trim() else "")
    }

    private fun m3u(input: String, fallback: String, source: String, document: String): IncomingPlaylist {
        var name = fallback
        var info: Entry? = null
        var artist = ""
        var album = ""
        var isrc: String? = null
        val location = decodedPath(document)
        val folder = when {
            '/' in location -> location.substringBeforeLast('/')
            ':' in location -> location.substringBefore(':') + ":"
            else -> ""
        }
        val tracks = mutableListOf<Entry>()
        for (raw in input.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (line.startsWith('#')) {
                val value = line.substringAfter(':', "").trim()
                when (line.substringBefore(':').uppercase()) {
                    "#PLAYLIST" -> name = value.ifBlank { name }
                    "#EXTART" -> artist = value
                    "#EXTALB" -> album = value
                    "#EXTISRC" -> isrc = value.ifBlank { null }
                    "#EXTINF" -> info = song(value.substringAfter(',', "").trim()).copy(
                        durationMs = duration(value.substringBefore(',').substringBefore(' '), seconds = true),
                    )
                }
                continue
            }
            val path = line.removeSurrounding("\"")
            val remote = externalLink(path)
            val local = when {
                remote != null -> null
                "://" !in path || path.startsWith("file:") || path.startsWith("content:") -> localPath(path, folder)
                else -> null
            }
            val file = (local ?: decodedPath(path.substringBefore('?'))).substringAfterLast('/').substringAfterLast(':')
            val base = file.substringBeforeLast('.').replaceFirst(trackNumber, "").replace('_', ' ').trim()
            val fallbackSong = song(base)
            val title = info?.title.orEmpty().ifBlank { fallbackSong.title }
            if (title.isNotEmpty()) {
                tracks += Entry(
                    title = title,
                    artist = artist.ifBlank { info?.artist.orEmpty().ifBlank { fallbackSong.artist } },
                    album = album,
                    durationMs = info?.durationMs ?: 0L,
                    isrc = isrc,
                    link = remote ?: local?.let { "$PATH_HINT$it" },
                )
            }
            info = null
            artist = ""
            album = ""
            isrc = null
        }
        return IncomingPlaylist(name, source, tracks)
    }

    private fun localPath(raw: String, base: String): String {
        val path = decodedPath(raw)
        if (path.startsWith("content://")) return path
        val full = when {
            path.startsWith('/') || ':' in path.substringBefore('/') || base.isEmpty() -> path
            base.endsWith(':') -> base + path
            else -> "$base/$path"
        }
        val parts = mutableListOf<String>()
        for (part in full.split('/')) {
            when (part) {
                "", "." -> Unit
                ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.lastIndex)
                else -> parts += part
            }
        }
        return parts.joinToString("/")
    }

    private fun json(input: String, filename: String, source: String): List<IncomingPlaylist> {
        val root = try {
            Json.parseToJsonElement(input)
        } catch (e: SerializationException) {
            throw IllegalArgumentException("Invalid JSON. Choose an unpacked playlist or library export.", e)
        }
        val obj = root as? JsonObject
        val library = obj?.get("library") as? JsonObject ?: obj
        if (library?.text("format") == "app.motif.library") return motifLibrary(library, filename, source)
        val lists = library?.get("playlists") as? JsonArray
            ?: (root as? JsonArray)?.takeIf { array -> array.any { (it as? JsonObject)?.rows() != null } }
        if (lists != null && lists.isNotEmpty()) {
            val occurrences = mutableMapOf<String, Int>()
            return lists.mapNotNull { element ->
                val list = element as? JsonObject ?: return@mapNotNull null
                val rows = list.rows() ?: return@mapNotNull null
                val name = list.text("name", "title", "playlistName") ?: filename
                val id = list.text("id", "playlistId") ?: name
                val occurrence = occurrences.getOrDefault(id, 0) + 1
                occurrences[id] = occurrence
                val child = "$source:${sourceToken(id)}:$occurrence"
                jsonPlaylist(name, list.sourceKey(child), rows)
            }
        }
        val rows = root as? JsonArray ?: library?.rows() ?: obj?.get("library") as? JsonArray
            ?: throw IllegalArgumentException("Expected a playlist or a library with tracks.")
        val name = library?.text("name", "title", "playlistName") ?: filename
        return listOfNotNull(jsonPlaylist(name, library?.sourceKey(source) ?: source, rows))
    }

    private fun jsonPlaylist(name: String, source: String, rows: JsonArray): IncomingPlaylist? {
        val entries = rows.mapNotNull(::entry)
        // An explicitly emptied Porter list can be re-synced. Unrecognized records must not erase a list.
        if (entries.isEmpty() && (rows.isNotEmpty() || !source.startsWith("spotify:"))) return null
        return IncomingPlaylist(name, source, entries)
    }

    private fun motifLibrary(root: JsonObject, filename: String, source: String): List<IncomingPlaylist> {
        val grouped = (root["entries"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
            .groupBy { it.text("playlistId") }
        val lists = (root["playlists"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().mapNotNull { playlist ->
            val id = playlist.text("id") ?: return@mapNotNull null
            val tracks = grouped[id].orEmpty().sortedBy { it.text("position")?.toIntOrNull() }
                .mapNotNull { row -> row["entry"]?.let(::entry) }
            IncomingPlaylist(playlist.text("name") ?: filename, "$source:${sourceToken(id)}", tracks)
        }
        if (lists.any { it.entries.isNotEmpty() }) return lists.filter { it.entries.isNotEmpty() }
        val tracks = root["tracks"] as? JsonArray ?: return emptyList()
        return listOfNotNull(jsonPlaylist(filename, source, tracks))
    }

    private fun JsonObject.rows(): JsonArray? = this["entries"] as? JsonArray
        ?: this["items"] as? JsonArray ?: this["tracks"] as? JsonArray
        ?: (this["tracks"] as? JsonObject)?.get("items") as? JsonArray ?: this["songs"] as? JsonArray

    private fun JsonObject.sourceKey(fallback: String): String {
        val external = text("source", "playlistUri", "uri") ?: return fallback
        if (spotifyLikes.matches(external)) return external
        val id = spotifySource.matchEntire(external)?.groupValues?.get(1) ?: return fallback
        return "spotify:$id"
    }

    private fun entry(element: JsonElement): Entry? {
        if (element is JsonPrimitive) return element.contentOrNull?.trim()?.takeIf { element.isString && it.isNotEmpty() }?.let(::song)
        val item = element as? JsonObject ?: return null
        val track = item["track"] as? JsonObject ?: item["localTrack"] as? JsonObject ?: item["item"] as? JsonObject ?: item
        if (track.text("type") == "episode") return null
        val title = track.text("trackName", "track_name", "title", "track", "name", "song") ?: return null
        val album = track["album"] as? JsonObject
        val image = (album?.get("images") as? JsonArray)?.firstOrNull() as? JsonObject
        val artists = (track["artists"] as? JsonArray)?.mapNotNull {
            (it as? JsonObject)?.text("name") ?: (it as? JsonPrimitive)?.contentOrNull
        }?.joinToString(", ")
        val ms = track.text("durationMs", "duration_ms", "durationInMilliseconds")
        val seconds = track.text("durationSeconds", "duration_seconds")
        val url = track.text("link", "url", "trackUri", "track_uri", "uri")
            ?: (track["external_urls"] as? JsonObject)?.text("spotify")
        return Entry(
            title = title,
            artist = track.text("artistName", "artist_name", "artist", "artists") ?: artists.orEmpty(),
            album = track.text("albumName", "album_name", "album") ?: album?.text("name").orEmpty(),
            durationMs = duration(ms ?: seconds ?: track.text("duration"), ms != null, seconds != null),
            isrc = track.text("isrc", "ISRC") ?: (track["external_ids"] as? JsonObject)?.text("isrc"),
            artwork = externalLink(track.text("artwork", "cover", "artworkUrl") ?: image?.text("url")),
            link = externalLink(url),
        )
    }

    private fun JsonObject.text(vararg names: String): String? = names.firstNotNullOfOrNull { key ->
        (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
    }
}

// Temporary matching hints are never opened or sent to the library as web links.
internal const val PATH_HINT = "motif-path:"

internal fun decodedPath(raw: String): String {
    val decoded = try {
        URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8")
    } catch (_: IllegalArgumentException) {
        raw
    }
    return decoded.replace('\\', '/').substringAfterLast("/document/").removePrefix("file:")
}

internal fun sourceToken(value: String): String = UUID.nameUUIDFromBytes(value.toByteArray()).toString()

private val spotifyTrack = Regex("spotify:track:([A-Za-z0-9]+)")

internal fun externalLink(raw: String?): String? {
    if (raw == null) return null
    val id = spotifyTrack.matchEntire(raw)?.groupValues?.get(1)
    if (id != null) return "https://open.spotify.com/track/$id"
    if (!raw.startsWith("https://", ignoreCase = true)) return null
    val uri = try {
        URI.create(raw)
    } catch (_: IllegalArgumentException) {
        return null
    }
    val host = uri.host?.lowercase() ?: return null
    return raw.takeIf {
        uri.userInfo == null && uri.port in -1..65535 && uri.port != 0 && '.' in host && ':' !in host &&
            host.substringAfterLast('.').any { it in 'a'..'z' } &&
            !host.endsWith(".localhost") && !host.endsWith(".local") && !host.endsWith(".internal") &&
            uri.schemeSpecificPart.none { it.isISOControl() || it == '\\' || it == '\uFFFD' }
    }
}

internal fun duration(raw: String?, millis: Boolean = false, seconds: Boolean = false): Long {
    if (raw.isNullOrBlank()) return 0
    val parts = raw.trim().split(':', limit = 4)
    if (parts.size > 3) return 0
    var value = 0.0
    for (part in parts) {
        val number = part.toDoubleOrNull() ?: return 0
        if (!number.isFinite() || number < 0) return 0
        value = value * 60 + number
    }
    val inMs = parts.size == 1 && (millis || (!seconds && value >= 10_000))
    val result = if (inMs) value else value * 1_000
    return if (result in 0.0..Long.MAX_VALUE.toDouble()) result.roundToLong() else 0
}
