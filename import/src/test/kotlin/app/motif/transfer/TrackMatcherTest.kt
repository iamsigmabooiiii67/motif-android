package app.motif.transfer

import app.motif.library.Entry
import app.motif.library.Track
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackMatcherTest {
    private val studio = Track("studio", "content://media/external/audio/media/1", "L'été!", "Björk", "Home", 181_000)
    private val live = studio.copy(id = "live", uri = "content://media/external/audio/media/2", durationMs = 220_000)

    @Test
    fun validRecordingCodeOutranksEvenExactMetadata() {
        val actual = live.copy(title = "Other spelling", artist = "Guest", isrc = "US-A1B-24-01234")
        val matcher = TrackMatcher(listOf(studio, actual))
        val match = matcher.match(Entry(studio.title, studio.artist, durationMs = studio.durationMs, isrc = "usa1b2401234"))
        assertEquals(actual, match.automatic)
        assertEquals(100, match.suggestions.first().confidence)
        assertTrue(matcher.match(Entry("Another song", isrc = "unknown")).suggestions.isEmpty())
    }

    @Test
    fun accentsCasePunctuationAndDurationDisambiguateDifferentRecordings() {
        val matcher = TrackMatcher(listOf(live, studio))
        val entry = Entry("  L’ETE ", "BJORK", durationMs = 180_300)
        val match = matcher.match(entry)
        assertEquals(studio, match.automatic)
        assertTrue(match.suggestions.first().confidence > match.suggestions.last().confidence)
        assertEquals(live, matcher.match(entry.copy(durationMs = 220_800)).automatic)
        assertNull(matcher.match(entry.copy(durationMs = 0)).automatic)
    }

    @Test
    fun conflictsAndAlternateVersionsNeedConfirmation() {
        val matcher = TrackMatcher(listOf(studio.copy(isrc = "USA1B2401234")))
        val entry = Entry(studio.title, studio.artist)
        val cases = listOf(
            entry.copy(isrc = "GBB1A2000111"),
            entry.copy(durationMs = 300_000),
            entry.copy(artist = ""),
            entry.copy(artist = "Someone else"),
            entry.copy(title = "L'été (Live at home)"),
        )
        for (item in cases) {
            val match = matcher.match(item)
            assertNull(match.automatic)
            assertEquals(studio.id, match.suggestions.single().track.id)
        }
    }

    @Test
    fun relativePathSelectsTheCorrectFileAcrossSafAndMediaStore() {
        val entry = PlaylistParser.parse(
            "mix.m3u8", "content://docs/document/primary%3AMusic%2FPlaylists%2Fmix.m3u8",
            "../Side%20B/01%20-%20C%2B%2B.flac",
        ).single().entries.single()
        val correct = studio.copy(id = "storage:primary:Music/Side B/01 - C++.flac")
        val other = live.copy(id = "storage:primary:Music/Side A/01 - C++.flac")
        val saf = studio.copy(uri = "content://docs/tree/primary%3AMusic/document/primary%3AMusic%2FSide%20B%2F01%20-%20C%2B%2B.flac")
        assertEquals("C++", entry.title)
        assertEquals(correct, TrackMatcher(listOf(other, correct)).match(entry).automatic)
        assertEquals(saf, TrackMatcher(listOf(saf, other)).match(entry).automatic)
        assertNull(entry.forLibrary(correct).link)
        assertEquals(correct.id, entry.forLibrary(correct).trackId)
    }

    @Test
    fun unresolvedMetadataSurvivesSavingAndManualSearchFindsAcrossFields() {
        val entry = Entry("Foreign title", "Guest", link = "https://example.org/song", trackId = "foreign")
        val matcher = TrackMatcher(listOf(live, studio.copy(album = "Summer")))
        val match = matcher.match(entry)
        assertTrue(match.suggestions.isEmpty())
        assertEquals(entry.copy(trackId = null), entry.forLibrary(match.automatic))
        val selected = matcher.search("sum bjork").single()
        assertEquals(studio.id, entry.forLibrary(selected).trackId)
    }

    @Test
    fun reSyncKeepsPerOccurrenceChoicesButDropsRemovedTracks() {
        val original = Entry("Duplicate", "Artist")
        val another = Entry("Moved")
        val saved = listOf(original.forLibrary(studio), original.forLibrary(live), another.copy(trackId = "deleted"))
        val remapped = priorMatches(listOf(another, original, original, original), saved, TrackMatcher(listOf(studio, live)))
        assertEquals(mapOf(1 to studio.id, 2 to live.id), remapped)
    }

    @Test
    fun explicitUnresolvedChoiceOverridesAnAutomaticMatchAfterRecovery() {
        val input = Entry(studio.title, studio.artist)
        val matcher = TrackMatcher(listOf(studio))
        val checkpoint = Json.encodeToString(ImportQueue(choices = mapOf(0 to null)))
        val review = ImportReview(
            IncomingPlaylist("Set", "test:set", listOf(input, input)),
            Json.decodeFromString<ImportQueue>(checkpoint), matcher, listOf(matcher.match(input), matcher.match(input)),
            existingName = null, previous = emptyMap(),
        )
        assertEquals(listOf(0), review.unresolved)
        assertNull(review.selected(0))
        assertEquals(studio, review.selected(1))
    }
}
