package app.motif.library

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class YouTubeTest {
    private val videoId = "AbC-12_xyZ9"
    private val song = youtubeTrack(videoId, "One", "Artist", 123_000L)
    private val other = youtubeTrack("abcDEF012_-", "Two", "Artist", 0L)
    private val playlist = Playlist(42L, "Mix", "youtube:playlist:PL-A_b42")
    private val source = TrackSource(playlist.youtubeSource, song.id, song.uri)
    private val local = Track("storage:primary:One.mp3", "content://media/external/audio/media/1", "One")

    @Test
    fun identityUsesTheExactCaseSensitiveVideoId() {
        assertEquals("youtube:AbC-12_xyZ9", song.id)
        assertEquals("https://www.youtube.com/watch?v=AbC-12_xyZ9", song.uri)
        assertEquals("https://i.ytimg.com/vi/AbC-12_xyZ9/hqdefault.jpg", song.artwork)
        assertEquals("YouTube", song.folder)
        assertEquals(videoId, song.youtubeId)
        assertEquals(videoId, youtubeVideoId(song.uri))
        assertNull(local.youtubeId)
        assertNull(song.copy(id = song.id.lowercase()).youtubeId)
        assertNull(song.copy(uri = other.uri).youtubeId)
        for (id in listOf("", videoId.dropLast(1), videoId + "0", "AbC-12.xyZ9", "AbC-12/xyZ9", "AbC-12_éyZ9")) {
            assertThrows(IllegalArgumentException::class.java) { youtubeTrack(id, "One", "", 0L) }
            assertNull(youtubeVideoId("https://www.youtube.com/watch?v=$id"))
        }
    }

    @Test
    fun onlyCanonicalWatchLinksCanReachTracksAndSources() {
        for (uri in listOf(
            "http://www.youtube.com/watch?v=$videoId", "https://youtu.be/$videoId",
            "https://www.youtube.com.example.org/watch?v=$videoId", "https://user@www.youtube.com/watch?v=$videoId",
            "https://www.youtube.com:443/watch?v=$videoId", "https://example.org/videoplayback?token=temporary",
            song.uri + "&list=PL1", song.uri + "#t=5", song.uri + "\n", local.uri,
        )) {
            assertNull(youtubeVideoId(uri))
            assertThrows(IllegalArgumentException::class.java) { song.copy(uri = uri).validateMetadata() }
            assertThrows(IllegalArgumentException::class.java) { source.copy(uri = uri).validateMetadata() }
        }
        for (track in listOf(song.copy(id = other.id), song.copy(folder = "Music"),
            song.copy(artwork = other.artwork), song.copy(artwork = "${song.artwork}?token=temporary"),
            local.copy(uri = song.uri), local.copy(artwork = song.artwork), local.copy(id = song.id))) {
            assertThrows(IllegalArgumentException::class.java) { track.validateMetadata() }
        }
        assertThrows(IllegalArgumentException::class.java) { source.copy(trackId = other.id).validateMetadata() }
        assertThrows(IllegalArgumentException::class.java) { source.copy(trackId = local.id).validateMetadata() }
    }

    @Test
    fun entriesRetainOrderRepeatsAndEachOriginalSnapshot() {
        val repeat = song.copy(title = "One (reprise)")
        val entries = listOf(song, other, repeat).youtubeEntries()
        assertEquals(listOf(song.id, other.id, song.id), entries.map { it.trackId })
        assertEquals(listOf(song.uri, other.uri, song.uri), entries.map { it.link })
        assertEquals(listOf("One", "Two", "One (reprise)"), entries.map { it.title })
        assertEquals(Entry("One", "Artist", durationMs = 123_000L, artwork = song.artwork,
            link = song.uri, trackId = song.id), entries.first())
        entries.forEach { it.validateMetadata() }
        assertThrows(IllegalArgumentException::class.java) { entries.first().copy(link = other.uri).validateMetadata() }
        assertThrows(IllegalArgumentException::class.java) { entries.first().copy(artwork = other.artwork).validateMetadata() }
        assertThrows(IllegalArgumentException::class.java) { listOf(local).youtubeEntries() }
        assertThrows(IllegalArgumentException::class.java) { listOf(song.copy(artwork = null), song).youtubeEntries() }
    }

    @Test
    fun importsLocalCopiesAndFavoritesHaveIndependentMemberships() {
        playlist.validateMetadata()
        val copy = Playlist(43L, "Mix")
        val imported = Playlist(44L, "Mix", "another:provider")
        val keys = setOf(playlist.youtubeSource, copy.youtubeSource, imported.youtubeSource, YOUTUBE_FAVORITES)
        assertEquals(setOf("youtube:playlist:PL-A_b42", "youtube:local:43", "youtube:local:44", "youtube:favorites"), keys)
        for (key in keys) source.copy(source = key).validateMetadata()
        for (key in listOf("", "device", "device:owned", "youtube:local:0", "youtube:playlist:",
            "youtube:playlist:PL-A?token=temporary", "youtube:playlist:https://example.com/list")) {
            assertThrows(IllegalArgumentException::class.java) { source.copy(source = key).validateMetadata() }
            if (key.startsWith("youtube:playlist:")) {
                assertThrows(IllegalArgumentException::class.java) { playlist.copy(source = key).validateMetadata() }
            }
        }
        TrackSource("device", local.id, local.uri).validateMetadata()
        assertThrows(IllegalArgumentException::class.java) { TrackSource(source.source, local.id, local.uri).validateMetadata() }
    }

    @Test
    fun historyAcceptsOnlyPermanentMatchingVideoIdentities() {
        val history = source.copy(source = YOUTUBE_HISTORY)
        history.validateMetadata()
        assertThrows(IllegalArgumentException::class.java) { history.copy(uri = other.uri).validateMetadata() }
        assertThrows(IllegalArgumentException::class.java) {
            TrackSource(YOUTUBE_HISTORY, local.id, local.uri).validateMetadata()
        }
        assertThrows(IllegalArgumentException::class.java) { history.copy(source = "youtube:history:query").validateMetadata() }
    }

    @Test
    fun restoredVideoKeepsHistoryAndUserTagsOnReimport() {
        val played = song.copy(addedAt = 12L, favorite = true, playCount = 7, lastPlayed = 99L)
        val edited = TrackRow(played, rowid = 32L).edit(played.copy(title = "My title"))
        val restored = Json.decodeFromString(TrackRow.serializer(), Json.encodeToString(TrackRow.serializer(), edited))
        val membership = Json.decodeFromString(TrackSource.serializer(), Json.encodeToString(TrackSource.serializer(), source))
        restored.track.validateMetadata()
        membership.validateMetadata()
        assertEquals(source, membership)
        val fresh = youtubeTrack(videoId, "Changed", "New artist", 130_000L)
        val updated = restored.rescan(fresh)
        assertEquals(played.copy(title = "My title", artist = "New artist", durationMs = 130_000L), updated.track)
        assertEquals(0L, updated.rowid)
    }
}
