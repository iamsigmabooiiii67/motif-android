package app.motif.download

import java.io.IOException
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class YouTubeClientTest {
    private val playlistId = "PLWz5rJ2EKKc8jQTUYvIfqA9lMvSGQWtte"
    private val videoId = "aqz-KE-bpKQ"
    private val albumId = "OLAK5uy_abcDEF0123456789-_abcdef012345678"

    @Test
    fun searchAcceptsLiteralUnicodeAndCountsCodePoints() {
        val text = "ytsearchall: 夜に駆ける & Zoë #1"
        assertEquals(text, youtubeSearchQuery("  $text  "))
        assertEquals("歌", youtubeSearchQuery("歌"))
        val limit = "\uD834\uDD1E".repeat(160)
        assertEquals(limit, youtubeSearchQuery(limit))
        assertThrows(IOException::class.java) { youtubeSearchQuery(limit + "a") }
    }

    @Test
    fun searchRejectsBlankOrControlTextWithoutEchoingTheInput() {
        for (query in listOf("", "   ", "\tsecret", "secret\n", "a\u0000b", "a\u0085b", "a\u2028b", "\uD800")) {
            val error = assertThrows(IOException::class.java) { youtubeSearchQuery(query) }
            assertFalse(error.message.orEmpty().contains("secret"))
        }
    }

    @Test
    fun searchKeepsFirstValidMatchPerVideoInOrderAndStopsAtTwenty() {
        val hits = List(24) { YouTubeTrack(it.toString().padStart(11, '0'), "Song $it", "Artist", 1234) }
        val input = listOf(
            hits[1].copy(title = " "), hits[0], hits[0].copy(title = "Duplicate"),
            hits[1].copy(id = "invalid"), hits[2].copy(durationMs = -1),
        ) + hits
        assertEquals(hits.take(20), YouTubeReply(tracks = input).search())
    }

    @Test
    fun emptySearchIsSuccessfulAndFailuresAreSanitized() {
        assertTrue(Json.decodeFromString<YouTubeReply>("""{"tracks":[]}""").search().isEmpty())
        val error = assertThrows(IOException::class.java) { YouTubeReply(error = "secret query").search() }
        assertFalse(error.message.orEmpty().contains("secret query"))
        assertNull(error.cause)
        val offline = assertThrows(IOException::class.java) { YouTubeReply(error = "network").search() }
        assertTrue(offline.message.orEmpty().contains("connection"))
    }

    @Test
    fun playlistWatchAndShareLinksHaveOneStableId() {
        val share = "a_9-".repeat(1800)
        for (link in listOf(
            "https://www.youtube.com/playlist?list=$playlistId&si=$share",
            " https://youtube.com/playlist/?si=$share&list=$playlistId ",
            "HTTPS://M.YOUTUBE.COM:443/watch?v=$videoId&list=$playlistId&index=23",
            "https://music.youtube.com/watch?list=$playlistId&v=$videoId&feature=shared",
            "https://youtu.be/$videoId?si=short&list=$playlistId#t=10",
            "https://youtube.com/watch?list=$playlistId#list=$albumId",
        )) assertEquals(playlistId, YouTubeClient.playlistId(link))
        assertEquals(albumId, YouTubeClient.playlistId("https://music.youtube.com/playlist?list=$albumId"))
        assertEquals(albumId, YouTubeClient.playlistId("https://music.youtube.com/watch?v=$videoId&list=${albumId.replace("-", "%2D")}"))
    }

    @Test
    fun onlyAcceptsKnownHttpsAuthoritiesAndPlaylistPaths() {
        for (prefix in listOf(
            "http://youtube.com/playlist", "//youtube.com/playlist", "https:youtube.com/playlist",
            "https://youtube.com.example.org/playlist", "https://example.org@youtube.com/playlist",
            "https://youtube.com@other.example/playlist", "https://youtube.com:444/playlist",
            "https://youtube.com:/playlist", "https://@youtube.com/playlist", "https://www.youtube.com./playlist",
            "https://example.org\\@youtube.com/playlist", "https://youtube.com/redirect",
            "https://youtube.com/embed/$videoId", "https://youtube.com/channel/../playlist",
            "https://youtube.com/%70laylist", "https://youtu.be/playlist", "https://youtu.be/$videoId/more",
        )) assertNull(YouTubeClient.playlistId("$prefix?list=$playlistId"))
    }

    @Test
    fun rejectsMissingAmbiguousAndMalformedListParameters() {
        for (query in listOf(
            "", "list", "list=", "v=$videoId", "v=$videoId#list=$playlistId", "playlist=$playlistId",
            "list=$playlistId&list=$playlistId", "list=$playlistId&list=$albumId", "list&list=$playlistId",
            "list=$playlistId&li%73t=$albumId", "list=$playlistId%26list%3D$albumId",
            "list=PLshort", "list=$playlistId%2F", "list=$playlistId%00", "list=$playlistId%",
            "list=PL${"a".repeat(128)}", "list=$playlistId&si=${"a".repeat(40_000)}",
        )) assertNull(YouTubeClient.playlistId("https://youtube.com/playlist?$query"))
        assertNull(YouTubeClient.playlistId(playlistId))
    }

    @Test
    fun rejectsMixesAndAccountSpecificLists() {
        for (id in listOf("RD$videoId", "RDMM$videoId", "RDAMVM$videoId", "RDCLAK5uy_$videoId", "WL", "LM", "LL",
            "HL", "LL$videoId", "FL$videoId", "UL$videoId", "TL$videoId")) {
            assertNull(YouTubeClient.playlistId("https://music.youtube.com/watch?v=$videoId&list=$id"))
        }
    }

    @Test
    fun keepsRepeatedTracksInOrderAndCountsOnlyUnavailableEntries() {
        val result = Json.decodeFromString<YouTubeReply>("""
            {"id":"$playlistId","title":"Set","skipped":2,"tracks":[
              {"id":"$videoId","title":"First","artist":"A","durationMs":12500},
              {"id":"invalid","title":"Skip","artist":"B","durationMs":2000},
              {"id":"AbcD_123-45","title":"Second","artist":"","durationMs":0},
              {"id":"$videoId","title":"Repeat","artist":"A","durationMs":12500}
            ]}
        """).playlist(playlistId)
        assertEquals(YouTubePlaylist(playlistId, "Set", listOf(
            YouTubeTrack(videoId, "First", "A", 12_500), YouTubeTrack("AbcD_123-45", "Second", "", 0),
            YouTubeTrack(videoId, "Repeat", "A", 12_500),
        ), 3), result)
    }

    @Test
    fun playlistLimitCountsUnavailableItemsAndRejectsEmptyOrWrongLists() {
        val tracks = listOf(YouTubeTrack(videoId, "First", "Artist", 1234))
        val reply = YouTubeReply(id = playlistId, tracks = tracks, skipped = 499)
        assertEquals(499, reply.playlist(playlistId).skipped)
        assertThrows(IOException::class.java) { reply.playlist(albumId) }
        assertThrows(IOException::class.java) { YouTubeReply(id = playlistId, skipped = 5).playlist(playlistId) }
        val error = assertThrows(IOException::class.java) {
            YouTubeReply(id = playlistId, tracks = tracks, skipped = 500).playlist(playlistId)
        }
        assertTrue(error.message.orEmpty().contains("500"))
    }

    @Test
    fun streamOnlyExposesUserAgentAndPreservesSignedQueryInMemory() {
        val url = "https://rr1.example.googlevideo.com/videoplayback?token=fixture%2Bvalue&expire=100"
        val reply = Json.decodeFromString<YouTubeReply>("""{"id":"$videoId","url":"$url","userAgent":"Test/1"}""")
        val stream = reply.stream(videoId)
        assertTrue(url == stream.url)
        assertEquals(mapOf("User-Agent" to "Test/1"), stream.headers)
        assertFalse(stream.toString().contains("fixture"))
        assertThrows(IOException::class.java) { reply.stream("AbcD_123-45") }
        assertThrows(IOException::class.java) {
            YouTubeReply(id = videoId, url = url, userAgent = "Test\r\nHeader: value").stream(videoId)
        }
    }

    @Test
    fun rejectsNonMediaUrlsAndNeverForwardsExtractorDetails() {
        for (base in listOf(
            "http://r.googlevideo.com/videoplayback", "https://notgooglevideo.com/videoplayback",
            "https://r.googlevideo.com.example.org/videoplayback", "https://user@r.googlevideo.com/videoplayback",
            "https://r.googlevideo.com:8443/videoplayback", "https://r.googlevideo.com/manifest.m3u8",
        )) {
            val reply = YouTubeReply(id = videoId, url = "$base?token=fixture", userAgent = "Test/1")
            val error = assertThrows(IOException::class.java) { reply.stream(videoId) }
            assertFalse(error.message.orEmpty().contains("fixture"))
            assertNull(error.cause)
        }
        val error = assertThrows(IOException::class.java) { YouTubeReply(error = "private details").playlist(playlistId) }
        assertFalse(error.message.orEmpty().contains("private details"))
        assertNull(error.cause)
    }
}
