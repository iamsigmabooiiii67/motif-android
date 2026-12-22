package app.motif.library

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryDataTest {
    private val song = Track(
        id = "storage:primary:Music/One.flac",
        uri = "content://media/external/audio/media/12",
        title = "One",
        artist = "Artist",
        album = "Album",
        artwork = "content://media/external/audio/albumart/84",
        addedAt = 123L,
        favorite = true,
        playCount = 5,
        lastPlayed = 456L,
        size = 9_000L,
    )

    @Test
    fun staleEditAndLaterScanPreserveHistoryAndOnlyEditedFields() {
        val oldScreen = song.copy(favorite = false, playCount = 0, lastPlayed = 0, size = 0)
        val edited = TrackRow(song, rowid = 8).edit(oldScreen.copy(title = "My title", artwork = null))
        assertEquals(song.copy(title = "My title", artwork = null), edited.track)

        val scan = Track(song.id, "content://media/external/audio/media/16", "Other title",
            artist = "New artist", album = "New album", artwork = song.artwork, addedAt = 900L,
            durationMs = 185_000L, size = 8_000L, gainDb = -6.5f)
        val refreshed = edited.rescan(scan)
        assertEquals(8L, refreshed.rowid)
        assertEquals(scan.copy(title = "My title", artwork = null, addedAt = 123L,
            favorite = true, playCount = 5, lastPlayed = 456L), refreshed.track)
        assertEquals(refreshed, refreshed.rescan(scan))
    }

    @Test
    fun restoredOverridesSurviveAnotherScanWithoutReusingDatabaseRowIds() {
        val cover = "content://com.android.providers.media.documents/document/image%3A140"
        val first = TrackRow(song, rowid = 101L).edit(song.copy(artist = "", artwork = cover))
        val edited = first.edit(first.track.copy(genre = "Folk", isrc = "USABC2600001"))
        val encoded = Json.encodeToString(TrackRow.serializer(), edited)
        val restored = Json.decodeFromString(TrackRow.serializer(), encoded)
        assertEquals(0L, restored.rowid)
        assertEquals(edited.track, restored.rescan(song).track)
        restored.track.validateMetadata()
    }

    @Test
    fun aMissingEntryNeedsNeitherALocalMatchNorAnOnlineLink() {
        val original = PlaylistEntry(1L, 3, Entry("Not downloaded", artist = "Artist"))
        val text = Json.encodeToString(PlaylistEntry.serializer(), original)
        val restored = Json.decodeFromString(PlaylistEntry.serializer(), text)
        restored.entry.validateMetadata()
        assertNull(restored.entry.trackId)
        assertEquals(original, restored)
    }

    @Test
    fun ftsOperatorsAndPunctuationCannotChangeQueryStructure() {
        val match = searchTerms("AC/DC \"OR\" NEAR/2:* -artist:(Au\u0308ra)")
        assertEquals("\"AC*\" \"DC*\" \"OR*\" \"NEAR*\" \"2*\" \"artist*\" \"Aüra*\"", match)
        assertTrue(searchTerms("_\"*@!%\u0000").isEmpty())
        assertEquals(12, searchTerms("字 ".repeat(2_000)).split(' ').size)
    }

    @Test
    fun documentsMayUseEncodedFolderSeparatorsButCannotEscapeTheirProvider() {
        val tree = "content://com.android.externalstorage.documents/tree/primary%3AMusic/document/"
        song.copy(uri = tree + "primary%3AMusic%2FOne.flac",
            sidecar = tree + "primary%3AMusic%2FOne.lrc").validateMetadata()
        for (value in listOf(
            "file:///data/private", "https://example.com/song", "content://media/external/file/12",
            "content://contacts/people/1", "content://user@host/document/file",
            tree + "primary%3AMusic%2F%2E%2E%2Fprivate", tree + "a%00b",
        )) {
            assertThrows(IllegalArgumentException::class.java) { song.copy(uri = value).validateMetadata() }
        }
        assertThrows(IllegalArgumentException::class.java) { song.copy(sidecar = song.uri).validateMetadata() }
        assertThrows(IllegalArgumentException::class.java) { song.copy(artwork = "file:///cover").validateMetadata() }
    }

    @Test
    fun externalMetadataAcceptsHttpsWithoutCredentials() {
        val entry = Entry("One", link = "https://example.com/song", artwork = "https://images.example.com/one.png")
        entry.validateMetadata()
        for (value in listOf("http://example.com/one", "https://user:pass@example.com/one",
            "javascript:alert(1)", "https://127.0.0.1/path", "https://example.com/%0Aname", song.uri)) {
            assertThrows(IllegalArgumentException::class.java) { entry.copy(link = value).validateMetadata() }
        }
    }

    @Test
    fun malformedValuesCannotReachTheIndexOrSmartLists() {
        for (track in listOf(song.copy(title = "a\u0000b"), song.copy(playCount = -1),
            song.copy(durationMs = Long.MAX_VALUE), song.copy(gainDb = Float.NaN),
            song.copy(lastPlayed = -1L), song.copy(id = "x".repeat(MAX_FIELD + 1)))) {
            assertThrows(IllegalArgumentException::class.java) { track.validateMetadata() }
        }
    }

    @Test
    fun splitEscapedQuotesCannotResetTheRawStringLimit() {
        val guard = BackupLimit()
        val chunk = ("\"" + "x".repeat(MAX_FIELD * 6 - 1) + "\\").toByteArray()
        guard.accept(chunk, chunk.size)
        assertThrows(IllegalArgumentException::class.java) { guard.accept("\"".toByteArray(), 1) }
    }
}
