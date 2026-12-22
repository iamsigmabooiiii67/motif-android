package app.motif.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import app.motif.library.Library
import app.motif.library.Track
import kotlinx.coroutines.flow.first

internal const val SONGS = "motif:songs"
internal const val FAVORITES = "motif:favorites"
internal const val RECENT = "motif:recent"
internal const val PLAYLISTS = "motif:playlists"
private const val ROOT = "motif:root"
private const val PLAYLIST = "motif:list:"

private fun folder(id: String, title: String, type: Int = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED): MediaItem =
    MediaItem.Builder().setMediaId(id).setMediaMetadata(
        MediaMetadata.Builder()
            .setTitle(title)
            .setIsBrowsable(true)
            .setIsPlayable(false)
            .setMediaType(type)
            .build(),
    ).build()

internal class Selection(val items: List<MediaItem>, val start: Int)

/** All lookups, including requests from the platform session, resolve against the local index. */
internal class MediaCatalog(private val library: Library) {
    val root = folder(ROOT, "Motif")
    private val categories = listOf(
        folder(SONGS, "Songs"),
        folder(FAVORITES, "Favorites"),
        folder(RECENT, "Recently played"),
        folder(PLAYLISTS, "Playlists", MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS),
    )

    suspend fun children(parent: String, page: Int, size: Int): List<MediaItem> = when (parent) {
        ROOT -> categories.queuePage(page, size)
        PLAYLISTS -> library.playlists.first().queuePage(page, size).map {
            folder("$PLAYLIST${it.id}", it.name, MediaMetadata.MEDIA_TYPE_PLAYLIST)
        }
        else -> {
            val songs = songsIn(parent, playableSongs())
            songs.queuePage(page, size).mapIndexed { index, song ->
                // Preserve the source list and occurrence when Auto sends only the selected ID.
                song.mediaItem().buildUpon().setMediaId("$parent/${page * size + index}/${song.id}").build()
            }
        }
    }

    suspend fun item(id: String): MediaItem? {
        if (id == ROOT) return root
        categories.firstOrNull { it.mediaId == id }?.let { return it }
        if (id.startsWith(PLAYLIST) && '/' !in id) {
            val playlist = library.playlists.first().find { "$PLAYLIST${it.id}" == id } ?: return null
            return folder(id, playlist.name, MediaMetadata.MEDIA_TYPE_PLAYLIST)
        }
        val target = browseId(id)?.track ?: id
        val song = playableSongs().find { it.id == target } ?: return null
        return song.mediaItem().buildUpon().setMediaId(id).build()
    }

    suspend fun search(query: String): List<Track> {
        val terms = query.take(512).trim().split(Regex("\\s+")).take(12)
        return playableSongs().filter { song ->
            terms.all { term ->
                song.title.contains(term, true) || song.artist.contains(term, true) ||
                    song.album.contains(term, true) || song.genre.contains(term, true)
            }
        }
    }

    suspend fun resolve(requests: List<MediaItem>, start: Int, expand: Boolean, ownRequest: Boolean): Selection {
        if (requests.isEmpty()) return Selection(emptyList(), -1)
        val single = requests.singleOrNull()
        single?.requestMetadata?.searchQuery?.let { query ->
            val results = search(query)
            require(results.isNotEmpty())
            return Selection(results.map { it.mediaItem() }, 0)
        }
        val browse = single?.let { browseId(it.mediaId) }
        // The app supplies both an ID and request URI. Rebuild the source if the controller
        // dropped its LocalConfiguration, without issuing a full Room query for each tap.
        val supplied = ownRequest && browse == null && requests.all {
            it.mediaId.isNotBlank() && it.requestMetadata.mediaUri != null && it.mediaMetadata.title != null
        }
        if (supplied) {
            return Selection(requests.map { it.queueTrack().mediaItem() }, start.coerceIn(requests.indices))
        }
        val songs = playableSongs()
        if (expand && browse != null) {
            val group = songsIn(browse.parent, songs)
            val slot = if (group.getOrNull(browse.slot)?.id == browse.track) browse.slot
                else group.indexOfFirst { it.id == browse.track }
            require(slot >= 0)
            return Selection(group.map { it.mediaItem() }, slot)
        }
        val byId = songs.associateBy(Track::id)
        val byUri by lazy { songs.associateBy(Track::uri) }
        val items = requests.map { request ->
            val id = browseId(request.mediaId)?.track ?: request.mediaId
            val uri = request.requestMetadata.mediaUri ?: request.localConfiguration?.uri
            val song = byId[id] ?: byUri[uri?.toString() ?: id]
            // External controllers can select indexed tracks but cannot supply arbitrary sources.
            requireNotNull(song).mediaItem()
        }
        return Selection(items, start.coerceIn(items.indices))
    }

    private suspend fun playableSongs() = library.tracks.first().filter { it.isPlayableSong() }

    private suspend fun songsIn(parent: String, songs: List<Track>): List<Track> = when (parent) {
        SONGS -> songs
        FAVORITES -> songs.filter(Track::favorite)
        RECENT -> songs.filter { it.lastPlayed > 0 }.sortedByDescending(Track::lastPlayed).take(100)
        else -> {
            val id = parent.takeIf { it.startsWith(PLAYLIST) }?.removePrefix(PLAYLIST)?.toLongOrNull()
            if (id == null) emptyList() else {
                val byId = songs.associateBy(Track::id)
                library.entries(id).first().mapNotNull { entry -> entry.trackId?.let(byId::get) }
            }
        }
    }

    private class BrowseId(val parent: String, val slot: Int, val track: String)

    private fun browseId(id: String): BrowseId? {
        if (!id.startsWith("motif:")) return null
        val parts = id.split('/', limit = 3)
        if (parts.size != 3) return null
        return BrowseId(parts[0], parts[1].toIntOrNull() ?: return null, parts[2])
    }
}
