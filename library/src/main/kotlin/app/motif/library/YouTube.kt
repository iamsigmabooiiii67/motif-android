package app.motif.library

internal const val YOUTUBE_PREFIX = "youtube:"
internal const val YOUTUBE_PLAYLIST_PREFIX = "youtube:playlist:"
internal const val YOUTUBE_LOCAL_PREFIX = "youtube:local:"
internal const val YOUTUBE_FAVORITES = "youtube:favorites"
internal const val YOUTUBE_HISTORY = "youtube:history"
private const val WATCH_PREFIX = "https://www.youtube.com/watch?v="
private val videoIdPattern = Regex("[A-Za-z0-9_-]{11}")
internal val youtubePlaylistKey = Regex("${YOUTUBE_PLAYLIST_PREFIX}[A-Za-z0-9_-]+")
internal val youtubeLocalKey = Regex("${YOUTUBE_LOCAL_PREFIX}[1-9][0-9]{0,18}")

/** Only canonical, permanent watch links are playable YouTube identities. */
fun youtubeVideoId(uri: String): String? {
    if (uri.length != WATCH_PREFIX.length + 11 || !uri.startsWith(WATCH_PREFIX)) return null
    return uri.substring(WATCH_PREFIX.length).takeIf(videoIdPattern::matches)
}

internal fun youtubeIdFor(trackId: String, uri: String): String? =
    youtubeVideoId(uri)?.takeIf { trackId == "$YOUTUBE_PREFIX$it" }

/** A mismatched ID and URI must never resolve to a different recording. */
val Track.youtubeId: String? get() = youtubeIdFor(id, uri)

internal fun youtubeWatchUri(videoId: String): String {
    require(videoIdPattern.matches(videoId)) { "Invalid YouTube video ID." }
    return "$WATCH_PREFIX$videoId"
}

internal fun youtubeArtwork(videoId: String) = "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"

/** Builds library metadata without resolving a stream or fetching artwork. */
fun youtubeTrack(videoId: String, title: String, artist: String, durationMs: Long): Track = Track(
    id = "$YOUTUBE_PREFIX$videoId",
    uri = youtubeWatchUri(videoId),
    title = title,
    artist = artist,
    durationMs = durationMs,
    artwork = youtubeArtwork(videoId),
    folder = "YouTube",
).also { it.validateMetadata() }

internal fun List<Track>.youtubeEntries(): List<Entry> = map { track ->
    val videoId = requireNotNull(track.youtubeId) { "Expected a YouTube track." }
    require(track.artwork == youtubeArtwork(videoId)) { "Invalid YouTube thumbnail." }
    track.validateMetadata()
    Entry(
        title = track.title,
        artist = track.artist,
        album = track.album,
        durationMs = track.durationMs,
        isrc = track.isrc,
        artwork = track.artwork,
        link = track.uri,
        trackId = track.id,
    )
}

// A video copied to a local or third-party list must survive removal of its original import.
internal val Playlist.youtubeSource: String
    get() = source?.takeIf { it.startsWith(YOUTUBE_PLAYLIST_PREFIX) } ?: "$YOUTUBE_LOCAL_PREFIX$id"
