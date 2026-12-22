package app.motif.lyrics

import app.motif.library.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsMatchTest {
    private val track = Track("1", "content://audio/1", "Don't Stop!", "Écho & Fün", durationMs = 120_250)
    private val record = LrcRecord(
        trackName = "DON\u2019T  STOP", artistName = "echo and fun", duration = 120.25,
        syncedLyrics = "[00:01.00]First\n[00:02.00]Second",
    )

    @Test fun durationWindowIsInclusiveAndUsesTheUnroundedTrackDuration() {
        for (seconds in listOf(118.25, 122.25)) {
            val match = matchLyrics(track, listOf(record.copy(duration = seconds)))
            assertEquals("First\nSecond", match.sheet?.plain)
        }
        for (seconds in listOf(118.249, 122.251, 0.0, null)) {
            val result = matchLyrics(track, listOf(record.copy(duration = seconds)))
            assertNull(result.sheet)
            assertEquals(1, result.choices.size)
        }
    }

    @Test fun incompleteOrDifferentMetadataGoesToTheChooserEvenForASingleHit() {
        for (candidate in listOf(
            record.copy(artistName = "Echo"), record.copy(trackName = "Don't Stop (Live)"),
            record.copy(artistName = ""), record.copy(trackName = "Don't"),
        )) {
            val result = matchLyrics(track, listOf(candidate))
            assertNull(result.sheet)
            assertEquals(1, result.choices.size)
        }
        assertNull(matchLyrics(track.copy(durationMs = 0), listOf(record)).sheet)
        assertNull(matchLyrics(track.copy(artist = "<unknown>"), listOf(record.copy(artistName = "unknown"))).sheet)
    }

    @Test fun conflictingTranscriptsStayUnselectedUnlessAlbumDisambiguatesThem() {
        val alt = record.copy(albumName = "Sessions", syncedLyrics = null, plainLyrics = "Alternate")
        val result = matchLyrics(track, listOf(record, alt))
        assertNull(result.sheet)
        assertEquals(2, result.choices.size)
        assertEquals("Alternate", matchLyrics(track.copy(album = "Sessions"), listOf(record, alt)).sheet?.plain)
        assertNull(matchLyrics(track.copy(album = "Studio"), listOf(alt)).sheet)
        val same = alt.copy(plainLyrics = "First\nSecond")
        assertEquals(2, matchLyrics(track, listOf(same, record)).sheet?.lines?.size)
    }

    @Test fun emptyResponsesAreNotInstrumentals() {
        val empty = record.copy(syncedLyrics = "[00:00]", plainLyrics = "  ")
        assertEquals(Lookup(), matchLyrics(track, listOf(empty)))
        val instrumental = matchLyrics(track, listOf(empty.copy(instrumental = true)))
        assertEquals(true, instrumental.sheet?.instrumental)
    }

    @Test fun lyricsfileTimingMustAgreeWithTheProjectedLine() {
        val yaml = """
            version: '1.0'
            lines:
              - start_ms: 1009
                words:
                  - text: 'Fir'
                    start_ms: 1009
                  - text: st
                    start_ms: 1400
              - start_ms: 2000
                words:
                  - text: wrong
                    start_ms: 2100
        """.trimIndent()
        val lines = requireNotNull(record.copy(hasWordSync = true, lyricsfile = yaml).sheet()).lines
        assertEquals(listOf(Word(1_009, "Fir"), Word(1_400, "st")), lines[0].words)
        assertEquals(Line(2_000, "Second"), lines[1])
    }

    @Test fun missesExpireAndChangesToTheTrackInvalidateAutomaticMatches() {
        val miss = CachedLyrics(Lookup(), "first", 1_000)
        assertTrue(miss.usableFor("first", 1_000 + MISS_TTL_MS - 1))
        assertFalse(miss.usableFor("first", 1_000 + MISS_TTL_MS))
        assertFalse(miss.usableFor("first", 999))
        val hit = miss.copy(lookup = Lookup(sheet = record.sheet()))
        assertTrue(hit.usableFor("first", 1_000 + MISS_TTL_MS))
        assertFalse(hit.usableFor("edited", 1_000))
    }
}
