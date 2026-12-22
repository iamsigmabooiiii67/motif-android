package app.motif.download

import android.content.Context
import android.graphics.BitmapFactory
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.io.OutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

internal class DownloadProblem(val explanation: String) : IOException(explanation)

internal val audioTypes = mapOf(
    "mp3" to "audio/mpeg", "flac" to "audio/flac", "m4a" to "audio/mp4",
    "ogg" to "audio/ogg", "opus" to "audio/opus", "wav" to "audio/wav", "aac" to "audio/aac",
)

private val excludedHost = Regex(
    """(?:^|[.-])(?:youtube\w*|youtu|ytimg|googlevideo|spotify\w*|spoti|scdn|soundcloud\w*|sndcdn|tidal|deezer|dzcdn)(?:[.-]|$)""",
)
private val playlistPath = Regex("""\.(?:m3u8?|mpd|ism[lc]?|f4m|pls|xspf)(?:[./]|$)""", RegexOption.IGNORE_CASE)

private fun publicLink(value: String): HttpUrl? {
    if (value.length > 4096 || !value.startsWith("https://", ignoreCase = true) ||
        value.drop(8).startsWith('/') || value.any { it.isISOControl() || it == '\\' } ||
        '@' in value.drop(8).substringBefore('/')
    ) return null
    val url = value.toHttpUrlOrNull() ?: return null
    if (!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty() ||
        url.query != null || url.fragment != null || excludedHost.containsMatchIn(url.host) ||
        playlistPath.containsMatchIn(url.pathSegments.joinToString("/")) ||
        url.pathSegments.any { part -> part.any { it.isISOControl() || it in "/\\?#;" } }
    ) return null
    return url
}

private fun HttpUrl.suffix() = pathSegments.last().substringAfterLast('.', "").lowercase()

internal fun directAudioLink(value: String): HttpUrl? = publicLink(value.trim())?.takeIf {
    !it.host.trimEnd('.').endsWith(".jamendo.com") && it.suffix() in audioTypes &&
        it.pathSegments.last().substringBeforeLast('.').isNotBlank()
}

internal fun coverLink(value: String): HttpUrl? = publicLink(value.trim())?.takeIf {
    it.suffix() in setOf("jpg", "jpeg", "png")
}

private fun HttpUrl.jamendoFile() = host.endsWith(".storage.jamendo.com") && port == 443 &&
    encodedPath.matches(Regex("/download/track/[0-9]+/mp32/?"))

internal fun DownloadSource.checked(): DownloadSource {
    val url = publicLink(this.url) ?: throw DownloadProblem("Use a direct HTTPS link without sign-in details or query parameters.")
    val ext = extension.lowercase()
    val catalogFile = license != null && ext == "mp3" && url.jamendoFile()
    if (ext !in audioTypes || (server == null && !catalogFile && directAudioLink(url.toString())?.suffix() != ext)) {
        throw DownloadProblem("Choose a supported audio file, not a page or a stream.")
    }
    if (artwork != null && publicLink(artwork) == null) throw DownloadProblem("Check the HTTPS cover link.")
    if (lyrics != null && lyrics.length > 65_536) throw DownloadProblem("Lyrics must be 65,536 characters or fewer.")
    return copy(
        url = url.toString(), extension = ext, title = title.trim().take(256).ifBlank { "Untitled" },
        artist = artist.trim().take(256), album = album.trim().take(256),
    )
}

private val fileClient by lazy {
    OkHttpClient.Builder().followRedirects(false).callTimeout(20, TimeUnit.SECONDS).build()
}

private fun request(url: HttpUrl) = Request.Builder().url(url)
    .header("User-Agent", "Motif/0.1.0 (https://github.com/iamsigmabooiiii67/motif-android)")
    .header("Accept-Encoding", "identity")

private fun String.isArchive() = this == "archive.org" || endsWith(".archive.org")

private fun audioHeader(bytes: ByteArray, ext: String): Boolean {
    if (bytes.size < 12) return false
    val magic = bytes.toString(Charsets.ISO_8859_1)
    return when (ext) {
        "mp3", "aac" -> magic.startsWith("ID3") || (bytes[0].toInt() == -1 && bytes[1].toInt() and 0xe0 == 0xe0)
        "ogg", "opus" -> magic.startsWith("OggS")
        "flac" -> magic.startsWith("fLaC") || magic.startsWith("ID3")
        "wav" -> magic.startsWith("RIFF") && magic.startsWith("WAVE", 8)
        "m4a" -> magic.startsWith("ftyp", 4)
        else -> false
    }
}

private fun Response.fileLength(): Long? = when (code) {
    200 -> body.contentLength()
    206 -> header("Content-Range")?.let { Regex("bytes 0-[0-9]+/([0-9]+)").matchEntire(it) }
        ?.groupValues?.get(1)?.toLongOrNull()
    else -> null
}

private data class DirectFile(val url: String, val length: Long, val validator: String?)

// Inspect a bounded prefix before handing any URL to the blocking transfer bridge.
private fun probe(source: DownloadSource, checkActive: () -> Unit): DirectFile {
    var url = publicLink(source.url) ?: throw DownloadProblem("Invalid file link.")
    repeat(5) {
        checkActive()
        val req = request(url).header("Range", "bytes=0-4095").build()
        fileClient.newCall(req).execute().use { response ->
            if (response.isRedirect) {
                val next = response.header("Location")?.let(url::resolve)?.let { publicLink(it.toString()) }
                if (next == null || next.port != url.port ||
                    (next.host != url.host && !(next.host.isArchive() && url.host.isArchive())) ||
                    (directAudioLink(next.toString())?.suffix() != source.extension && !(source.license != null && next.jamendoFile()))
                ) throw DownloadProblem("The link redirects away from the audio file.")
                url = next
                return@repeat
            }
            if (!response.isSuccessful) throw DownloadProblem("The file server returned HTTP ${response.code}.")
            val length = response.fileLength()
            if (length != null && length > 512L * 1024 * 1024) throw DownloadProblem("Choose an audio file of 512 MiB or less.")
            val mime = response.body.contentType()?.let { "${it.type}/${it.subtype}" }.orEmpty()
            if (length == null || length < 32 || response.header("icy-metaint") != null || "mpegurl" in mime ||
                (!mime.startsWith("audio/") && mime !in setOf("application/octet-stream", "application/ogg")) ||
                !audioHeader(response.body.source().readByteArray(32), source.extension)
            ) throw DownloadProblem("This isn't a complete, downloadable audio file in the selected format.")
            return DirectFile(url.toString(), length, response.header("ETag") ?: response.header("Last-Modified"))
        }
    }
    throw DownloadProblem("Too many redirects. Use the final audio file link.")
}

private fun cover(url: String): ByteArray? {
    val link = publicLink(url) ?: return null
    return try {
        fileClient.newCall(request(link).build()).execute().use { response ->
            val body = response.body
            if (!response.isSuccessful || body.source().request(4_194_305L)) return null
            val bytes = body.bytes()
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            bytes.takeIf {
                bounds.outMimeType in setOf("image/jpeg", "image/png") &&
                    bounds.outWidth in 1..4096 && bounds.outHeight in 1..4096
            }
        }
    } catch (_: IOException) {
        null
    }
}

private fun verifyAudio(file: File) {
    val extractor = MediaExtractor()
    try {
        val header = ByteArray(32)
        require(file.inputStream().use { it.read(header) } == header.size && audioHeader(header, file.extension))
        file.inputStream().use { extractor.setDataSource(it.fd) }
        require(extractor.drmInitData == null)
        val tracks = (0 until extractor.trackCount).map { extractor.getTrackFormat(it) }
        require(tracks.none { it.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true })
        val index = tracks.indexOfFirst {
            val mime = it.getString(MediaFormat.KEY_MIME)
            when (file.extension) {
                "mp3" -> mime == MediaFormat.MIMETYPE_AUDIO_MPEG
                "aac" -> mime == MediaFormat.MIMETYPE_AUDIO_AAC
                "opus" -> mime == MediaFormat.MIMETYPE_AUDIO_OPUS
                "flac" -> mime == MediaFormat.MIMETYPE_AUDIO_FLAC
                else -> mime?.startsWith("audio/") == true
            }
        }
        require(index >= 0)
        extractor.selectTrack(index)
        require(extractor.sampleTrackIndex == index && extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED == 0)
        require(extractor.advance())
    } catch (_: RuntimeException) {
        throw DownloadProblem("The file isn't playable, unprotected audio. Check the link and format.")
    } catch (_: IOException) {
        throw DownloadProblem("Android couldn't read the downloaded audio.")
    } finally {
        extractor.release()
    }
}

internal fun File.copyChecked(out: OutputStream, checkActive: () -> Unit) {
    inputStream().use { input ->
        val buffer = ByteArray(128 * 1024)
        while (true) {
            checkActive()
            val count = input.read(buffer)
            if (count < 0) break
            out.write(buffer, 0, count)
        }
    }
}

internal data class PreparedAudio(val file: File, val digest: String, val note: String?)

internal fun prepareAudio(
    context: Context,
    item: DownloadItem,
    file: File,
    active: () -> Boolean,
    progress: (Long, Long) -> Unit,
): PreparedAudio {
    fun checkActive() {
        if (!active()) throw InterruptedIOException()
    }
    val source = item.source.checked()
    val folder = requireNotNull(file.parentFile)
    if (!folder.isDirectory && !folder.mkdirs()) throw DownloadProblem("Couldn't create download storage.")
    checkActive()
    if (!file.exists()) {
        val direct = if (source.server == null) probe(source, ::checkActive) else null
        if (direct != null) {
            val revision = File(folder, "revision")
            val key = MessageDigest.getInstance("SHA-256").digest("${direct.length}:${direct.validator.orEmpty()}".toByteArray())
            val part = File("${file.path}.part")
            if (part.exists() && (!revision.exists() || !revision.readBytes().contentEquals(key) || part.length() > direct.length)) {
                if (!part.delete()) throw DownloadProblem("Couldn't restart the changed download. Remove it and add it again.")
            }
            revision.writeBytes(key)
            progress(part.length(), direct.length)
        }
        val report: (Long, Long) -> Boolean = { done, total ->
            active().also { if (it) progress(done, direct?.length ?: total) }
        }
        checkActive()
        if (direct != null) {
            AudioTransfer.fetch(context, direct.url, file, emptyMap(), report)
        } else {
            ServerFiles.fetch(context, source, file, report)
        }
        if (direct != null && file.exists() && file.length() != direct.length) {
            file.delete()
            throw DownloadProblem("The download was incomplete. Retry to fetch a fresh copy.")
        }
    }
    checkActive()
    try {
        verifyAudio(file)
    } catch (e: DownloadProblem) {
        file.delete()
        throw e
    }
    progress(file.length(), file.length())
    val digest = MessageDigest.getInstance("SHA-256")
    val tagged = File(folder, "tagged.${source.extension}")
    // Keep the verified original for retries and deduplicate before metadata changes the bytes.
    tagged.outputStream().use { out ->
        file.copyChecked(java.security.DigestOutputStream(out, digest), ::checkActive)
    }
    val fingerprint = android.util.Base64.encodeToString(digest.digest(), android.util.Base64.NO_WRAP)
    checkActive()
    val image = source.artwork?.let(::cover)
    checkActive()
    return try {
        AudioTransfer.tag(context, tagged, source.title, source.artist, source.album, image)
        verifyAudio(tagged)
        val note = if (source.artwork != null && image == null) "Cover unavailable." else null
        PreparedAudio(tagged, fingerprint, note)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        tagged.delete()
        PreparedAudio(file, fingerprint, "Saved with the original tags.")
    }
}
