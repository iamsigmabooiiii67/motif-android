package app.motif.playback

import app.motif.library.Track
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueTest {
    private val songs = listOf("a", "b", "c").associateWith { id ->
        Track(id, "content://media/external/audio/$id", id, durationMs = 90_000L)
    }

    @Test
    fun restoreKeepsTheSelectedOccurrenceAndShuffleAfterARescan() {
        val saved = SavedQueue(
            ids = listOf("gone", "b", "a", "b", "c"),
            order = listOf(2, 0, 3, 4, 1),
            head = Playhead(3, 18_000, repeatMode = 2, speed = 1.25f, shuffle = true),
        )
        val refreshed = songs + ("b" to songs.getValue("b").copy(uri = "content://tree/new/b"))
        val restored = requireNotNull(saved.resolve(refreshed))
        assertEquals(listOf("b", "a", "b", "c"), restored.tracks.map(Track::id))
        assertEquals("content://tree/new/b", restored.tracks[2].uri)
        assertEquals(saved.head.copy(index = 2), restored.head)
        assertArrayEquals(intArrayOf(1, 2, 3, 0), restored.order)
    }

    @Test
    fun missingSelectionStartsFollowingTrackAtZeroOrFallsBackToLast() {
        val saved = SavedQueue(listOf("a", "gone", "c", "gone"), emptyList(), Playhead(1, 23_000))
        val next = requireNotNull(saved.resolve(songs))
        assertEquals("c", next.tracks[next.head.index].id)
        assertEquals(0L, next.head.positionMs)
        val last = requireNotNull(saved.copy(head = Playhead(3, 51_000)).resolve(songs))
        assertEquals(Playhead(1, 0), last.head)
        assertNull(saved.resolve(emptyMap()))
    }

    @Test
    fun invalidOrderSpeedAndPositionDoNotReachThePlayer() {
        val saved = SavedQueue(
            listOf("b", "a"), listOf(0, 0),
            Playhead(1, 93_000, repeatMode = 9, speed = Float.NaN, shuffle = true),
        )
        val restored = requireNotNull(saved.resolve(songs))
        assertEquals(Playhead(1, 0, shuffle = true), restored.head)
        assertNull(restored.order)
    }

    @Test
    fun staleCheckpointCannotSeekAReplacementPlaylist() {
        val saved = SavedQueue(listOf("a", "c"), emptyList(), Playhead(1, 0, revision = 7))
        val previous = Playhead(0, 43_000, revision = 6)
        assertEquals(saved, saved.withCheckpoint(previous))
        val current = previous.copy(revision = 7)
        assertEquals(current, saved.withCheckpoint(current).head)
    }

    @Test
    fun playNextWorksEvenWhenTheNewItemWasShuffledBehindThePlayhead() {
        val order = intArrayOf(4, 0, 3, 1, 2)
        assertArrayEquals(intArrayOf(0, 3, 4, 1, 2), order.prioritize(4, after = 3))
        assertArrayEquals(intArrayOf(2, 4, 0, 3, 1), order.prioritize(2))
        assertArrayEquals(intArrayOf(4, 0, 3, 1, 2), order)
    }

    @Test
    fun onlyLocalAudioCanReenterTheQueue() {
        assertTrue("content://provider/tree/Music%3A/sound.ogg".isLocalSource())
        assertTrue("file:///storage/Music/track.opus".isLocalSource())
        for (uri in listOf("https://example.org/a.mp3", "rtsp://host", "file://host/song", "content:///a", "")) {
            assertFalse(uri.isLocalSource())
        }
        val library = songs + ("b" to songs.getValue("b").copy(uri = "https://example.org/song"))
        assertNull(SavedQueue(listOf("b"), emptyList(), Playhead(0, 0)).resolve(library))
    }

    @Test
    fun autoPaginationHandlesLegacyUnlimitedPagesAndLargeOffsets() {
        val list = listOf(1, 2, 3, 4, 5)
        assertEquals(list, list.queuePage(0, Int.MAX_VALUE))
        assertEquals(listOf(5), list.queuePage(2, 2))
        assertTrue(list.queuePage(Int.MAX_VALUE, Int.MAX_VALUE).isEmpty())
        assertTrue(list.queuePage(-1, 2).isEmpty())
    }
}
