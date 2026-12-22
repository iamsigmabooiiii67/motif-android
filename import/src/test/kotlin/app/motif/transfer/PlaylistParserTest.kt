package app.motif.transfer

import app.motif.library.Entry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class PlaylistParserTest {
    private fun parse(filename: String, input: String) =
        PlaylistParser.parse(filename, "content://provider/document/$filename", if (input.startsWith('\n')) input.trimIndent() else input)

    @Test
    fun extendedM3uKeepsTrackMetadataUntilTheNextPathOnly() {
        val mix = parse("export.M3U8", "\uFEFF" + """
            #EXTM3U
            #PLAYLIST:Night shift
            #EXTINF:182.5,North - Red, blue - live
            #EXTALB:Stage
            #EXTISRC:USA1B2401234
            # a comment
            ../Disc%201/01.flac
            .\Disc 2\02 - South - A+B.mp3
            #EXTINF:-1,Last song
            https://example.org/audio/3
        """.trimIndent()).single()
        assertEquals("Night shift", mix.name)
        assertEquals(3, mix.entries.size)
        assertEquals(Entry("Red, blue - live", "North", "Stage", 182_500, "USA1B2401234"), mix.entries[0].forLibrary(null))
        assertEquals(Entry("A+B", "South"), mix.entries[1].forLibrary(null))
        assertEquals(Entry("Last song", link = "https://example.org/audio/3"), mix.entries[2])
    }

    @Test
    fun plainM3uUsesDecodedNamesAndPreservesRepeatedTracks() {
        val mix = parse("Road.m3u", "A%20Band%20-%20One.mp3\n99 Problems.wav\nA%20Band%20-%20One.mp3").single()
        assertEquals("Road", mix.name)
        assertEquals(listOf("One", "99 Problems", "One"), mix.entries.map { it.title })
        assertEquals("A Band", mix.entries[0].artist)
        assertEquals(mix.source, parse("Road.m3u", "new.flac").single().source)
        assertNotEquals(mix.source, parse("Road2.m3u", "new.flac").single().source)
    }

    @Test
    fun spotifyDataKeepsSeparateListsWithTheSameNameAndSkipsUnavailableItems() {
        val lists = parse("Playlist1.json", """
            {"playlists":[
                {"name":"Set", "items":[
                    {"track":{"trackName":"One","artistName":"A","albumName":"B","trackUri":"spotify:track:ABC123"}},
                    {"track":null,"episode":{"episodeName":"Talk"}},
                    {"track":null,"localTrack":{"trackName":"Local","artistName":"C"}}
                ]},
                {"name":"Set", "items":[{"track":{"trackName":"Two"}}]}
            ]}
        """)
        assertEquals(2, lists.size)
        assertNotEquals(lists[0].source, lists[1].source)
        assertEquals(listOf(
            Entry("One", "A", "B", link = "https://open.spotify.com/track/ABC123"),
            Entry("Local", "C"),
        ), lists[0].entries)
        assertEquals("Two", lists[1].entries.single().title)
    }

    @Test
    fun spotifyLibrarySupportsTrackStringsAndWrappedTrackObjects() {
        val songs = parse("YourLibrary.json", """
            {"tracks":[
                {"track":"A song","artist":"An artist","album":"An album","uri":"spotify:track:abc"},
                {"track":{"name":"Duet","artists":[{"name":"A"},{"name":"B"}],
                    "album":{"name":"Together"},"duration_ms":230000,"external_ids":{"isrc":"USA1B2401234"}}}
            ],"albums":[{"album":"Not a song"}]}
        """).single().entries
        assertEquals(Entry("A song", "An artist", "An album", link = "https://open.spotify.com/track/abc"), songs.first())
        assertEquals(Entry("Duet", "A, B", "Together", 230_000, "USA1B2401234"), songs.last())
    }

    @Test
    fun porterKeepsStablePlaylistAndLikedSongsSourcesAcrossDocuments() {
        val liked = "spotify:liked:${"a_".repeat(21)}x"
        for (source in listOf("spotify:AbC123", liked)) {
            val export = """{"name":"Saved","source":"$source","entries":[{
                "title":"Short","artist":"A","album":"B","durationMs":4500,"isrc":"USA1B2401234",
                "link":"https://open.spotify.com/track/abc","artwork":"https://i.scdn.co/image/abc","trackId":"foreign"
            }]}"""
            val list = parse("First.json", export).single()
            assertEquals(source, list.source)
            assertEquals(list.source, parse("Second.json", export).single().source)
            assertEquals(Entry("Short", "A", "B", 4500, "USA1B2401234", "https://i.scdn.co/image/abc",
                "https://open.spotify.com/track/abc"), list.entries.single())
        }
    }

    @Test
    fun motifLibraryUsesPlaylistPositionsAndRematchesForeignIds() {
        val export = """{"format":"app.motif.library","playlists":[{"id":8,"name":"Live"}],"entries":[
            {"playlistId":8,"position":1,"entry":{"title":"Two","trackId":"device-2"}},
            {"playlistId":8,"position":0,"entry":{"title":"One","trackId":"device-1"}}
        ]}"""
        assertEquals(listOf(Entry("One"), Entry("Two")), parse("library.json", export).single().entries)
    }

    @Test
    fun spotifyCsvAcceptsQuotedCommasEscapedQuotesAndEmbeddedLineBreaks() {
        val input = "\uFEFFTrack URI,Track Name,Album Name,Artist Name(s),Duration (ms),ISRC\r\n" +
            "spotify:track:abc,\"Time, \"\"Again\"\"\",\"Side\nB\",\"North, South\",3234,USA1B2401234\r\n" +
            "spotify:track:def,End,,South,6543,\r\n"
        val songs = parse("Mix.csv", input).single().entries
        assertEquals(Entry("Time, \"Again\"", "North, South", "Side\nB", 3234, "USA1B2401234",
            link = "https://open.spotify.com/track/abc"), songs.first())
        assertEquals(Entry("End", "South", durationMs = 6543, link = "https://open.spotify.com/track/def"), songs.last())
    }

    @Test
    fun genericCsvGroupsPlaylistsAndReadsClockDurations() {
        val lists = parse("sets.csv", """
            sep=;
            Playlist;Artist;Title;Duration;URL
            First;One;"A; B";1:02:03.5;file:///private/file
            Second;Two;C;2:45;
            First;Three;D;120;
        """)
        assertEquals(listOf("First", "Second"), lists.map { it.name })
        assertEquals(listOf(3_723_500L, 120_000L), lists.first().entries.map { it.durationMs })
        assertEquals(165_000L, lists.last().entries.single().durationMs)
        assertEquals("A; B", lists.first().entries.first().title)
        assertNull(lists.first().entries.first().link)
    }

    @Test
    fun pasteSplitsOnlyTheFirstSeparatorAndIdentifiesTheListByName() {
        val list = PlaylistParser.paste("  Singles  ", "A-B - Title - Edit\r\n\nC – Song\nTitle alone")
        assertEquals(listOf(Entry("Title - Edit", "A-B"), Entry("Song", "C"), Entry("Title alone")), list.entries)
        assertEquals(list.source, PlaylistParser.paste("singles", "New - Music").source)
    }

    @Test
    fun brokenOrEmptyExportsDoNotBecomePartialPlaylists() {
        assertThrows(IllegalArgumentException::class.java) { parse("x.csv", "Artist,Title\nA,B\nC,\"Missing end") }
        assertThrows(IllegalArgumentException::class.java) { parse("x.json", "{\"tracks\":[") }
        assertThrows(IllegalArgumentException::class.java) { parse("x.m3u", "#EXTM3U\n# no songs") }
        assertThrows(IllegalArgumentException::class.java) {
            parse("x.json", """{"source":"spotify:abc","entries":[{"noSong":true}]}""")
        }
        assertEquals(emptyList<Entry>(), parse("x.json", """{"source":"spotify:abc","entries":[]}""").single().entries)
        assertThrows(IllegalArgumentException::class.java) { PlaylistParser.paste("Empty", "\n ") }
    }
}
