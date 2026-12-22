package app.motif.playback

import app.motif.download.YouTubeStream
import app.motif.library.Track
import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class YouTubeResolverTest {
    private val id = "aB3cd_67-90"
    private val watch = "https://www.youtube.com/watch?v=$id"
    private val cover = "https://i.ytimg.com/vi/$id/hqdefault.jpg"
    private val remote = Track("youtube:$id", watch, "Stream", artwork = cover)
    private val local = Track("local", "content://media/external/audio/media/1", "Local")
    private val endpoint = "https://rr1.example.googlevideo.com/videoplayback?itag=140"

    @Test
    fun mixedQueueRestoresTheSelectedVideoAndDropsInvalidSources() {
        val invalid = remote.copy(id = "youtube:12345678901")
        val tracks = listOf(local, remote, invalid).associateBy(Track::id)
        val saved = SavedQueue(
            listOf(remote.id, invalid.id, local.id, remote.id), listOf(1, 3, 2, 0),
            Playhead(3, 4_200, shuffle = true, counted = true),
        )
        val restored = requireNotNull(saved.resolve(tracks))
        assertEquals(listOf(remote, local, remote), restored.tracks)
        assertEquals(saved.head.copy(index = 2), restored.head)
        assertArrayEquals(intArrayOf(2, 1, 0), restored.order)
        assertEquals(watch, restored.tracks[restored.head.index].uri)
    }

    @Test
    fun onlyMatchingWatchLinksAndCoversAreAccepted() {
        assertTrue(remote.isPlayableSong())
        assertEquals(cover, remote.playbackArtwork())
        assertEquals(local.uri, remote.copy(artwork = local.uri).playbackArtwork())
        assertNull(local.copy(artwork = cover).playbackArtwork())
        assertNull(remote.copy(artwork = "$cover?other").playbackArtwork())
        assertFalse(local.copy(uri = watch).isPlayableSong())
        for (uri in listOf(local.uri, endpoint, "$watch&t=2", "https://youtu.be/$id", watch.dropLast(1))) {
            assertFalse(remote.copy(uri = uri).isPlayableSong())
        }
    }

    @Test
    fun redirectsAreSubjectToTheSameEndpointRules() {
        val base = requireNotNull(googleVideoUri(endpoint))
        val next = "https://rr2.googlevideo.com:443/videoplayback?itag=140"
        assertEquals(next, googleVideoUri(next, base)?.toString())
        assertEquals(endpoint, googleVideoUri("/videoplayback?itag=140", base)?.toString())
        for (host in listOf(
            "googlevideo.com", "notgooglevideo.com", "rr.googlevideo.com.example.org",
            "rr.googlevideo.com:8080", "user@rr.googlevideo.com", "rr.googlevideo.com@host.example",
        )) {
            assertNull(googleVideoUri("//$host/videoplayback?x=1", base))
        }
        assertNull(googleVideoUri(endpoint.replace("https:", "http:"), base))
        assertNull(googleVideoUri("/other?x=1", base))
        assertNull(googleVideoUri("$endpoint#fragment"))
        assertNull(googleVideoUri("not a URL"))
    }

    @Test
    fun seeksReuseTheStreamUntilExpiryOrRejection() {
        var seconds = 1_000L
        var calls = 0
        val cache = StreamCache(now = { seconds }) {
            calls++
            YouTubeStream("$endpoint&expire=${seconds + 120}", mapOf("User-Agent" to "Player"))
        }
        val first = cache.load(id)
        seconds += 59
        assertSame(first, cache.load(id))
        seconds++
        val second = cache.load(id)
        assertNotSame(first, second)
        cache.invalidate(second)
        val refreshed = cache.load(id)
        cache.invalidate(second)
        assertSame(refreshed, cache.load(id))
        assertEquals(3, calls)
    }

    @Test
    fun failuresAreNotCachedAndDoNotForwardTheExceptionChain() {
        var calls = 0
        val cache = StreamCache {
            when (++calls) {
                1 -> throw IOException("Try another track.", IOException(endpoint))
                2 -> YouTubeStream(watch, emptyMap())
                3 -> YouTubeStream("$endpoint&expire=1", emptyMap())
                else -> YouTubeStream(endpoint, mapOf("User-Agent" to "Player\r\nCookie: unwanted"))
            }
        }
        val failure = assertThrows(YouTubeFailure::class.java) { cache.load(id) }
        assertEquals("Try another track.", failure.detail)
        assertNull(failure.cause)
        assertThrows(YouTubeFailure::class.java) { cache.load(id) }
        assertTrue(assertThrows(YouTubeFailure::class.java) { cache.load(id) }.retry)
        assertNull(cache.load(id).userAgent)
        assertEquals(4, calls)
    }
}
