package app.motif.download

import android.content.Context
import androidx.annotation.WorkerThread
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.net.URLDecoder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

data class YouTubePlaylist(
    val id: String,
    val title: String,
    val tracks: List<YouTubeTrack>,
    val skipped: Int,
)

@Serializable
data class YouTubeTrack(val id: String, val title: String, val artist: String, val durationMs: Long)

/** Ephemeral playback details. Keep the video ID, never the signed URL. */
class YouTubeStream(val url: String, val headers: Map<String, String>)

private const val PLAYLIST_LIMIT = 500
private const val INVALID_QUERY = "Enter a song or artist in 1 to 160 characters on one line."
private const val SEARCH_UNAVAILABLE = "Couldn't search YouTube. Try again later."
private const val PLAYLIST_UNAVAILABLE = "Can't open this playlist. Check that it's public and available without signing in."
private const val TOO_LARGE = "Choose a YouTube playlist with $PLAYLIST_LIMIT tracks or fewer."
private const val TRACK_UNAVAILABLE = "This YouTube track isn't available for public playback. Try another track."
private const val NO_AUDIO = "YouTube didn't provide a direct, unprotected audio stream. Try another track."
private const val CONNECTION_ERROR = "Can't reach YouTube. Check your connection and try again."
private val playlistPattern = Regex("(?:PL|EC|OLAK5uy_)[A-Za-z0-9_-]{10,64}")
private val videoPattern = Regex("[A-Za-z0-9_-]{11}")
private val invalidQueryChar = Regex("""[\p{Cc}\p{Cs}\p{Zl}\p{Zp}]""")

internal fun youtubeSearchQuery(query: String): String {
    if (query.codePointCount(0, query.length) !in 1..160 || query.isBlank() || invalidQueryChar.containsMatchIn(query)) {
        throw IOException(INVALID_QUERY)
    }
    return query.trim()
}

private fun httpsUri(value: String): URI? {
    val uri = try {
        URI(value)
    } catch (_: URISyntaxException) {
        return null
    }
    val host = uri.host ?: return null
    if (!uri.scheme.equals("https", ignoreCase = true) || uri.rawAuthority?.removeSuffix(":443") != host) return null
    return uri
}

object YouTubeClient {
    /** Returns up to 20 public matches in YouTube's order, without resolving streams. */
    suspend fun search(context: Context, query: String): List<YouTubeTrack> = runInterruptible(Dispatchers.IO) {
        extract(context, "search", youtubeSearchQuery(query)).search()
    }

    /** Only the list ID crosses into the extractor, even for watch and short share links. */
    fun playlistId(link: String): String? {
        if (link.length > 32_768) return null
        val uri = httpsUri(link.trim()) ?: return null
        val path = uri.rawPath?.removeSuffix("/") ?: return null
        when (uri.host?.lowercase()) {
            "youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com" ->
                if (path != "/playlist" && path != "/watch") return null
            "youtu.be" -> if (!videoPattern.matches(path.removePrefix("/"))) return null
            else -> return null
        }
        val param = uri.rawQuery?.splitToSequence('&')?.singleOrNull {
            URLDecoder.decode(it.substringBefore('='), "UTF-8") == "list"
        } ?: return null
        return URLDecoder.decode(param.substringAfter('=', ""), "UTF-8").takeIf(playlistPattern::matches)
    }

    /** Reads flat metadata without resolving the individual streams. */
    suspend fun playlist(context: Context, link: String): YouTubePlaylist = withContext(Dispatchers.IO) {
        val id = playlistId(link) ?: throw IOException(
            "Paste an HTTPS link to a public YouTube or YouTube Music playlist. Mixes and personal lists aren't supported."
        )
        extract(context, "playlist", id).playlist(id)
    }

    @WorkerThread
    @Throws(IOException::class)
    fun resolve(context: Context, videoId: String): YouTubeStream {
        if (!videoPattern.matches(videoId)) throw IOException("Invalid YouTube track. Refresh the playlist and try again.")
        return extract(context, "resolve", videoId).stream(videoId)
    }

    private fun extract(context: Context, method: String, input: String): YouTubeReply = try {
        val reply = AudioTransfer.python(context).getModule("motif_youtube").callAttr(method, input)
        Json.decodeFromString<YouTubeReply>(reply.toString())
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // Both Python and JSON exceptions can include a signed URL in the message or cause.
        throw IOException("Couldn't read the YouTube response. Try again later.")
    } catch (_: LinkageError) {
        throw IOException("Couldn't start YouTube playback. Restart Motif and try again.")
    }
}

@Serializable
internal class YouTubeReply(
    private val error: String? = null,
    private val id: String = "",
    private val title: String = "",
    private val tracks: List<YouTubeTrack> = emptyList(),
    private val skipped: Int = 0,
    private val url: String = "",
    private val userAgent: String = "",
) {
    private fun checkReply(fallback: String, expectedId: String? = null) {
        if (error == null && (expectedId == null || id == expectedId)) return
        throw IOException(when (error) {
            "query" -> INVALID_QUERY
            "limit" -> TOO_LARGE
            "network" -> CONNECTION_ERROR
            "rate" -> "YouTube is limiting requests. Try again later."
            "audio" -> NO_AUDIO
            else -> fallback
        })
    }

    private fun validTracks() = tracks.filter {
        videoPattern.matches(it.id) && it.title.isNotBlank() && it.durationMs in 0..31_536_000_000L
    }

    fun search(): List<YouTubeTrack> {
        checkReply(SEARCH_UNAVAILABLE)
        return validTracks().distinctBy { it.id }.take(20)
    }

    fun playlist(expected: String): YouTubePlaylist {
        checkReply(PLAYLIST_UNAVAILABLE, expected)
        if (skipped !in 0..PLAYLIST_LIMIT || tracks.size > PLAYLIST_LIMIT - skipped) throw IOException(TOO_LARGE)
        val available = validTracks()
        if (available.isEmpty()) throw IOException("No public tracks are available. Choose another YouTube playlist.")
        return YouTubePlaylist(id, title.ifBlank { "YouTube playlist" }, available, skipped + tracks.size - available.size)
    }

    fun stream(expected: String): YouTubeStream {
        checkReply(TRACK_UNAVAILABLE, expected)
        val uri = httpsUri(url) ?: throw IOException(NO_AUDIO)
        val host = uri.host?.lowercase() ?: throw IOException(NO_AUDIO)
        if ((host != "googlevideo.com" && !host.endsWith(".googlevideo.com")) ||
            uri.rawPath != "/videoplayback" || uri.rawQuery.isNullOrEmpty() || uri.rawFragment != null ||
            userAgent.isBlank() || userAgent.length > 512 || userAgent.any { it !in ' '..'~' }
        ) throw IOException(NO_AUDIO)
        return YouTubeStream(url, mapOf("User-Agent" to userAgent))
    }
}
