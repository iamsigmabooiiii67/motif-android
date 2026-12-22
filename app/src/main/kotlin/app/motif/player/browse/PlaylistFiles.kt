package app.motif.player.browse

import android.content.ContentResolver
import android.net.Uri
import app.motif.library.Track
import app.motif.library.youtubeId
import java.net.URI
import java.net.URISyntaxException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal fun originalLink(link: String?): Uri? {
    if (link.isNullOrBlank()) return null
    val url = try {
        URI(link)
    } catch (_: URISyntaxException) {
        return null
    }
    if (!url.scheme.equals("https", ignoreCase = true) || url.rawUserInfo != null ||
        url.host.isNullOrEmpty() || url.port !in listOf(-1, 443)) return null
    val uri = Uri.parse(url.toASCIIString())
    return uri.takeIf { it.host.equals(url.host, ignoreCase = true) && it.userInfo == null }
}

internal fun exportName(name: String): String {
    val stem = name.replace(Regex("[\\p{Cntrl}\\\\/:*?\"<>|]"), "_").trim(' ', '.').take(96)
    return "${stem.ifBlank { "Playlist" }}.m3u8"
}

private fun String.singleLine() = replace('\r', ' ').replace('\n', ' ').replace('\u0000', ' ')

internal suspend fun ContentResolver.exportPlaylist(destination: Uri, tracks: List<Track>) = withContext(Dispatchers.IO) {
    val output = checkNotNull(openOutputStream(destination, "wt"))
    output.bufferedWriter(Charsets.UTF_8).use { writer ->
        writer.appendLine("#EXTM3U")
        for (track in tracks) {
            ensureActive()
            val location = track.uri
            require(location.singleLine() == location)
            require(track.youtubeId != null || location.startsWith('/') || Uri.parse(location).scheme in listOf("content", "file"))
            val seconds = if (track.durationMs > 0) track.durationMs / 1000L else -1L
            val title = listOf(track.artist, track.title).filter(String::isNotBlank).joinToString(" - ")
            writer.appendLine("#EXTINF:$seconds,${title.singleLine()}")
            writer.appendLine(location)
        }
    }
}
