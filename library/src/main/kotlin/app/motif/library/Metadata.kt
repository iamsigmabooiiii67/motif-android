package app.motif.library

import java.net.URI
import java.net.URISyntaxException

internal const val MAX_FIELD = 8_192
private const val MAX_EPOCH = 253_402_300_799_999L
private const val MAX_DURATION = 31_536_000_000L
private val authority = Regex("[a-zA-Z0-9][a-zA-Z0-9._-]{0,254}")
private val document = Regex("/(?:tree/[^/]+/)?document/[^/]+")
private val mediaAudio = Regex("/[a-zA-Z0-9_-]+/audio/media/[0-9]+")
private val mediaArt = Regex("/[a-zA-Z0-9_-]+/(?:audio/albumart|images/media)/[0-9]+")
private val webSuffix = Regex("[a-z]{2,63}|xn--[a-z0-9-]{2,59}")

private fun String.checkText(limit: Int, required: Boolean = false) {
    require(length <= limit && (!required || isNotBlank())) { "Missing or oversized library field." }
    var i = 0
    while (i < length) {
        val point = codePointAt(i)
        require(point !in 0xD800..0xDFFF && (point >= 32 || point == 9 || point == 10 || point == 13)) {
            "Invalid text in library record."
        }
        i += Character.charCount(point)
    }
}

private fun parseUri(value: String): URI {
    value.checkText(MAX_FIELD, required = true)
    val uri = try {
        URI(value)
    } catch (_: URISyntaxException) {
        throw IllegalArgumentException("Invalid library URI.")
    }
    require(!uri.isOpaque && uri.rawUserInfo == null && uri.rawAuthority != null)
    require(uri.schemeSpecificPart.none { it.isISOControl() || it == '\\' || it == '\uFFFD' })
    return uri
}

private fun contentUri(value: String): URI {
    val uri = parseUri(value)
    require(uri.scheme == "content" && authority.matches(uri.rawAuthority.orEmpty()))
    require(uri.rawQuery == null && uri.rawFragment == null)
    require(uri.path.orEmpty().split('/', ':').none { it == ".." || it == "." })
    return uri
}

internal fun requireDocument(value: String) {
    val uri = contentUri(value)
    require(uri.rawAuthority != "media" && document.matches(uri.rawPath.orEmpty())) {
        "Select a document with the file picker."
    }
}

private fun requireMedia(value: String, path: Regex) {
    val uri = contentUri(value)
    val pattern = if (uri.rawAuthority == "media") path else document
    require(pattern.matches(uri.rawPath.orEmpty())) {
        "Expected a MediaStore item or a document."
    }
}

private fun requireWebLink(value: String) {
    val uri = parseUri(value)
    val host = requireNotNull(uri.host).lowercase()
    require(uri.scheme.equals("https", ignoreCase = true) && uri.port in -1..65535 && uri.port != 0)
    require('.' in host && ':' !in host && webSuffix.matches(host.substringAfterLast('.')))
    require(!host.endsWith(".localhost") && !host.endsWith(".local") && !host.endsWith(".internal"))
}

private fun requireTrackArtwork(value: String, videoId: String?) {
    if (videoId != null && value == youtubeArtwork(videoId)) return
    // A user can replace the original cover with a local image.
    requireMedia(value, mediaArt)
}

internal fun Track.validateMetadata() {
    id.checkText(MAX_FIELD, required = true)
    val videoId = if (id.startsWith(YOUTUBE_PREFIX)) {
        require(folder == "YouTube")
        requireNotNull(youtubeId) { "Invalid YouTube track identity." }
    } else {
        requireMedia(uri, mediaAudio)
        null
    }
    title.checkText(4096, required = true)
    artist.checkText(4096)
    album.checkText(4096)
    genre.checkText(1024)
    folder.checkText(MAX_FIELD)
    isrc?.checkText(128)
    artwork?.let { requireTrackArtwork(it, videoId) }
    sidecar?.let(::requireDocument)
    require(size >= 0L && durationMs in 0L..MAX_DURATION)
    require(addedAt in 0L..MAX_EPOCH && lastPlayed in 0L..MAX_EPOCH && playCount >= 0)
    require(gainDb.isFinite() && gainDb in -160f..160f)
}

internal fun Playlist.validateMetadata() {
    name.checkText(1024, required = true)
    source?.checkText(MAX_FIELD, required = true)
    if (source?.startsWith(YOUTUBE_PLAYLIST_PREFIX) == true) require(youtubePlaylistKey.matches(source))
}

internal fun Entry.validateMetadata() {
    title.checkText(4096, required = true)
    artist.checkText(4096)
    album.checkText(4096)
    isrc?.checkText(128)
    trackId?.checkText(MAX_FIELD, required = true)
    require(durationMs in 0L..MAX_DURATION)
    if (trackId?.startsWith(YOUTUBE_PREFIX) == true) {
        val videoId = trackId.removePrefix(YOUTUBE_PREFIX)
        val watchUri = youtubeWatchUri(videoId)
        require(link == null || link == watchUri)
        artwork?.let { requireTrackArtwork(it, videoId) }
        return
    }
    link?.let(::requireWebLink)
    artwork?.let { if (it.startsWith("content:")) requireMedia(it, mediaArt) else requireWebLink(it) }
}

internal fun String.validateSource() = checkText(MAX_FIELD, required = true)

internal fun TrackSource.validateMetadata() {
    // The empty source is reserved for individually selected files.
    if (source.isNotEmpty()) source.validateSource()
    trackId.checkText(MAX_FIELD, required = true)
    if (trackId.startsWith(YOUTUBE_PREFIX)) {
        require(source == YOUTUBE_FAVORITES || source == YOUTUBE_HISTORY ||
            youtubePlaylistKey.matches(source) || youtubeLocalKey.matches(source))
        require(youtubeIdFor(trackId, uri) != null) { "Invalid YouTube track source." }
        return
    }
    require(!source.startsWith(YOUTUBE_PREFIX))
    requireMedia(uri, mediaAudio)
}
