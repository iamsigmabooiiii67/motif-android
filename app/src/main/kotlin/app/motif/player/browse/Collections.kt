package app.motif.player.browse

import app.motif.library.Entry
import app.motif.library.Library
import app.motif.library.Track
import app.motif.library.youtubeId
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal fun songCount(count: Int) = if (count == 1) "1 song" else "$count songs"

internal fun duration(ms: Long): String {
    val seconds = ms / 1_000
    return when {
        ms <= 0 -> ""
        seconds < 3_600 -> "%d:%02d".format(Locale.ROOT, seconds / 60, seconds % 60)
        else -> "%d:%02d:%02d".format(Locale.ROOT, seconds / 3_600, seconds / 60 % 60, seconds % 60)
    }
}

internal fun Track.asEntry() = Entry(
    title = title,
    artist = artist,
    album = album,
    durationMs = durationMs,
    isrc = isrc,
    artwork = artwork,
    link = uri.takeIf { youtubeId != null },
    trackId = id,
)

// Serialise UI read-modify-write operations, including additions from the song menu.
private val entryWrites = Mutex()

internal suspend fun Library.changeEntries(id: Long, edit: (List<Entry>) -> List<Entry>) {
    entryWrites.withLock {
        val entries = entries(id).first()
        replaceEntries(id, edit(entries))
    }
}

internal enum class LibraryTab(val title: String) {
    Songs("Songs"), Playlists("Playlists"), Albums("Albums"), Artists("Artists"),
    Genres("Genres"), Folders("Folders"), Duplicates("Duplicates"),
}

internal data class Group(val id: String, val name: String, val subtitle: String, val songs: List<Track>)

internal data class LibraryPage(val songs: List<Track>, val groups: List<Group>)

private val byTitle = compareBy(String.CASE_INSENSITIVE_ORDER, Track::title)
    .thenBy(String.CASE_INSENSITIVE_ORDER, Track::artist)
    .thenBy(Track::id)

private val spaces = Regex("\\s+")

private fun String.normalized() = trim().lowercase(Locale.ROOT).replace(spaces, " ")

internal fun libraryPage(tab: LibraryTab, tracks: List<Track>): LibraryPage {
    val songs = tracks.sortedWith(byTitle)
    if (tab == LibraryTab.Songs || tab == LibraryTab.Playlists) return LibraryPage(songs, emptyList())
    val groups = songs.groupBy { track ->
        when (tab) {
            LibraryTab.Albums -> track.album.normalized()
            LibraryTab.Artists -> track.artist.normalized()
            LibraryTab.Genres -> track.genre.normalized()
            LibraryTab.Folders -> track.folder
            LibraryTab.Duplicates -> track.title.normalized() + '\u0000' + track.artist.normalized()
            else -> error("Not a grouped tab")
        }
    }.mapNotNull { (key, members) ->
        val first = members.first()
        if (tab == LibraryTab.Duplicates && (members.size < 2 || first.title.isBlank())) {
            return@mapNotNull null
        }
        val name = when (tab) {
            LibraryTab.Albums -> first.album.ifBlank { "Unknown album" }
            LibraryTab.Artists -> first.artist.ifBlank { "Unknown artist" }
            LibraryTab.Genres -> first.genre.ifBlank { "Unknown genre" }
            LibraryTab.Folders -> key.trimEnd('/').substringAfterLast('/').ifBlank { "Unknown folder" }
            else -> first.title
        }
        val detail = when (tab) {
            LibraryTab.Albums -> if (members.all { it.artist == first.artist }) first.artist else "Various artists"
            LibraryTab.Folders -> key.takeUnless { it == name }.orEmpty()
            LibraryTab.Duplicates -> first.artist
            else -> ""
        }
        val count = if (tab == LibraryTab.Duplicates) "${members.size} copies" else songCount(members.size)
        Group(key, name, listOf(detail, count).filter(String::isNotBlank).joinToString(" · "), members)
    }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER, Group::name))
    return LibraryPage(songs, groups)
}

// Stored playlists have positive database IDs. Smart lists use the same navigation route.
internal enum class SmartList(val id: Long, val title: String, val emptyMessage: String) {
    Favorites(-1, "Favorites", "Tap the heart beside a song to save it here."),
    Recent(-2, "Recently added", "Your newest songs will appear here."),
    History(-3, "History", "Songs appear here after you play them."),
    MostPlayed(-4, "Most played", "Play a few songs to start your chart."),
    NeverPlayed(-5, "Never played", "No unplayed songs in your library."),
    ;

    fun select(tracks: List<Track>): List<Track> = when (this) {
        Favorites -> tracks.filter(Track::favorite).sortedWith(byTitle)
        Recent -> tracks.sortedByDescending(Track::addedAt).take(100)
        History -> tracks.filter { it.lastPlayed > 0 }.sortedByDescending(Track::lastPlayed)
        MostPlayed -> tracks.filter { it.playCount > 0 }.sortedWith(
            compareByDescending(Track::playCount).thenByDescending(Track::lastPlayed),
        )
        NeverPlayed -> tracks.filter { it.playCount == 0 }.sortedWith(byTitle)
    }
}

internal data class PlaylistRow(val key: String, val entry: Entry, val playIndex: Int)

internal data class PlaylistPage(
    val name: String?,
    val rows: List<PlaylistRow>,
    val queue: List<Track>,
) {
    val missing = rows.size - queue.size
}

internal fun Library.playlistPage(id: Long, smart: SmartList?): Flow<PlaylistPage> {
    if (smart != null) return tracks.map { all ->
        val queue = smart.select(all)
        val rows = queue.mapIndexed { index, track -> PlaylistRow("song:${track.id}", track.asEntry(), index) }
        PlaylistPage(smart.title, rows, queue)
    }.flowOn(Dispatchers.Default)

    return combine(playlists, entries(id), tracks) { lists, entries, all ->
        val byId = all.associateBy(Track::id)
        val queue = ArrayList<Track>(entries.size)
        val occurrences = mutableMapOf<String, Int>()
        val rows = entries.map { entry ->
            val track = entry.trackId?.let(byId::get)
            val identity = entry.link ?: entry.trackId ?: "${entry.artist}\u0000${entry.title}"
            val occurrence = occurrences.getOrDefault(identity, 0)
            occurrences[identity] = occurrence + 1
            val index = if (track == null) -1 else queue.size.also { queue.add(track) }
            PlaylistRow("entry:$occurrence:$identity", entry, index)
        }
        PlaylistPage(lists.find { it.id == id }?.name, rows, queue)
    }.flowOn(Dispatchers.Default)
}
