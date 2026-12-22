package app.motif.player

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.motif.download.YouTubeClient
import app.motif.library.Library
import app.motif.library.youtubeTrack
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class PlaylistLink(
    private val context: Context,
    private val library: Library,
    private val scope: CoroutineScope,
) {
    private var job: Job? = null
    data class Saved(val key: Long, val skipped: Int)
    private val saved = Channel<Saved>(Channel.CONFLATED)
    val results: ReceiveChannel<Saved> = saved
    val playlists = library.playlists
    var text by mutableStateOf("")
        private set
    var progress by mutableStateOf<String?>(null)
        private set
    var problem by mutableStateOf<String?>(null)
        private set
    val id get() = YouTubeClient.playlistId(text.trim())

    fun edit(value: String) {
        if (progress != null) return
        problem = null
        text = value.take(4096)
    }

    fun receive(shared: String): Boolean {
        val url = shared.split(Regex("\\s+")).firstOrNull { YouTubeClient.playlistId(it) != null } ?: return false
        if (progress != null) return false
        edit(url)
        return true
    }

    fun paste(shared: String) {
        if (receive(shared)) return
        problem = if (shared.contains("spotify.com/", ignoreCase = true)) SPOTIFY_ERROR
            else "Copy a public YouTube playlist link first."
    }

    fun cancel() {
        if (progress == READING) {
            job?.cancel()
            progress = null
        }
    }

    fun save() {
        if (progress != null) return
        val link = text.trim()
        if (id == null) {
            problem = if (link.contains("spotify.com/", ignoreCase = true)) {
                SPOTIFY_ERROR
            } else "Paste a public YouTube playlist URL that includes list=."
            return
        }
        progress = READING
        problem = null
        job = scope.launch {
            try {
                val playlist = YouTubeClient.playlist(context, link)
                currentCoroutineContext().ensureActive()
                progress = "Saving playlist…"
                val key = withContext(Dispatchers.Default) {
                    val songs = playlist.tracks.map { youtubeTrack(it.id, it.title, it.artist, it.durationMs) }
                    library.saveYouTubePlaylist(playlist.id, playlist.title, songs)
                }
                text = ""
                progress = null
                saved.send(Saved(key, playlist.skipped))
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                currentCoroutineContext().ensureActive()
                problem = if (progress == READING) e.message ?: "Couldn't read this playlist. Check your connection." else SAVE_ERROR
                progress = null
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                problem = SAVE_ERROR
                progress = null
            }
        }
    }

    companion object {
        const val READING = "Reading playlist…"
        private const val SPOTIFY_ERROR = "Spotify doesn't share the track list through this link. Import a Spotify JSON file or paste a YouTube playlist."
        private const val SAVE_ERROR = "Couldn't save this playlist. Check the link and available storage."
    }
}
