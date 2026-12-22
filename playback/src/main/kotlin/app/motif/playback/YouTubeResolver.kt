package app.motif.playback

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.annotation.WorkerThread
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.HttpUtil
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo
import app.motif.download.YouTubeClient
import app.motif.download.YouTubeStream
import app.motif.library.youtubeVideoId
import com.google.common.io.ByteStreams
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.URI
import java.net.URISyntaxException
import javax.net.ssl.HttpsURLConnection

private const val UNAVAILABLE = "This YouTube stream is unavailable. Try another track."
private const val CONNECTION_ERROR = "Can't reach YouTube. Check your connection and try again."

internal class YouTubeFailure(val detail: String, val retry: Boolean = false) : IOException(detail)

internal fun googleVideoUri(value: String, base: URI? = null): URI? {
    val uri = try {
        val link = URI(value)
        base?.resolve(link) ?: link
    } catch (_: URISyntaxException) {
        return null
    }
    val host = uri.host ?: return null
    if (!uri.scheme.equals("https", true) || !host.endsWith(".googlevideo.com", true) ||
        (uri.rawAuthority != host && uri.rawAuthority != "$host:443") || uri.rawFragment != null ||
        uri.rawPath != "/videoplayback" || uri.rawQuery.isNullOrEmpty()
    ) return null
    return uri
}

internal class StreamCache(
    private val now: () -> Long = { System.currentTimeMillis() / 1_000 },
    private val resolve: (String) -> YouTubeStream,
) {
    class Entry(val id: String, val uri: URI, val userAgent: String?, val validUntil: Long)

    private val entries = LinkedHashMap<String, Entry>(8, 0.75f, true)

    @WorkerThread
    fun load(id: String): Entry {
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
        synchronized(entries) {
            entries[id]?.takeIf { now() < it.validUntil }?.let { return it }
        }
        // A slow preload must not hold the cache lock while the user seeks elsewhere.
        val stream = try {
            resolve(id)
        } catch (e: IOException) {
            // The client supplies a UI-safe message. Never forward its exception chain to Media3.
            throw YouTubeFailure(e.message ?: UNAVAILABLE)
        }
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
        val uri = googleVideoUri(stream.url) ?: throw YouTubeFailure(UNAVAILABLE)
        val userAgent = stream.headers.entries.firstOrNull { it.key.equals("User-Agent", true) }?.value
            ?.takeIf { it.isNotBlank() && it.length <= 512 && it.all { ch -> ch in ' '..'~' } }
        val expiry = uri.rawQuery.orEmpty().splitToSequence('&').firstOrNull { it.startsWith("expire=") }
            ?.substringAfter('=')?.toLongOrNull() ?: Long.MAX_VALUE
        val current = now()
        if (expiry <= current) throw YouTubeFailure("The YouTube stream expired. Try again.", retry = true)
        val entry = Entry(id, uri, userAgent, minOf(current + 600, expiry - 60))
        synchronized(entries) {
            entries[id] = entry
            if (entries.size > 8) entries.remove(entries.keys.first())
        }
        return entry
    }

    fun invalidate(entry: Entry) {
        synchronized(entries) { entries.remove(entry.id, entry) }
    }
}

@OptIn(UnstableApi::class)
internal class YouTubeResolver(context: Context) : ResolvingDataSource.Resolver {
    private val app = context.applicationContext
    private val streams = StreamCache { id -> YouTubeClient.resolve(app, id) }

    fun mediaSourceFactory(): DefaultMediaSourceFactory {
        val upstream = DefaultDataSource.Factory(app) { GoogleVideoSource(streams) }
        return DefaultMediaSourceFactory(ResolvingDataSource.Factory(upstream, this))
            .setLoadErrorHandlingPolicy(object : DefaultLoadErrorHandlingPolicy() {
                override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorInfo): Long {
                    val failure = loadErrorInfo.exception as? YouTubeFailure
                        ?: return super.getRetryDelayMsFor(loadErrorInfo)
                    return if (failure.retry && loadErrorInfo.errorCount == 1) 500L else C.TIME_UNSET
                }
            })
    }

    @WorkerThread
    override fun resolveDataSpec(dataSpec: DataSpec): DataSpec {
        val uri = dataSpec.uri.toString()
        if (uri.isLocalSource()) return dataSpec
        val id = youtubeVideoId(uri) ?: throw YouTubeFailure(UNAVAILABLE)
        if (dataSpec.httpMethod != DataSpec.HTTP_METHOD_GET || dataSpec.httpBody != null) {
            throw YouTubeFailure(UNAVAILABLE)
        }
        // Keep the watch URI even in DataSpec.toString(). Only the HTTPS source sees the entry.
        return dataSpec.buildUpon().setHttpRequestHeaders(emptyMap()).setCustomData(streams.load(id)).build()
    }
}

// DefaultHttpDataSource automatically follows same-protocol redirects to arbitrary hosts.
@OptIn(UnstableApi::class)
private class GoogleVideoSource(private val streams: StreamCache) : BaseDataSource(true) {
    private var connection: HttpsURLConnection? = null
    private var input: InputStream? = null
    private var watchUri: Uri? = null
    private var remaining = 0L

    override fun getUri(): Uri? = watchUri

    override fun open(dataSpec: DataSpec): Long {
        val stream = dataSpec.customData as? StreamCache.Entry ?: throw YouTubeFailure(UNAVAILABLE)
        val request = dataSpec.buildUpon().setCustomData(null).build()
        transferInitializing(request)
        remaining = network { connect(stream, request) }
        watchUri = request.uri
        transferStarted(request)
        return if (request.length == C.LENGTH_UNSET.toLong()) remaining else request.length
    }

    private fun connect(stream: StreamCache.Entry, request: DataSpec): Long {
        var target = stream.uri
        val range = HttpUtil.buildRangeRequestHeader(request.position, request.length)
        repeat(5) {
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
            val response = target.toURL().openConnection() as HttpsURLConnection
            connection = response
            response.instanceFollowRedirects = false
            response.useCaches = false
            response.connectTimeout = 10_000
            response.readTimeout = 15_000
            response.setRequestProperty("Accept-Encoding", "identity")
            stream.userAgent?.let { response.setRequestProperty("User-Agent", it) }
            range?.let { response.setRequestProperty("Range", it) }
            when (val status = response.responseCode) {
                200, 206 -> return openBody(response, status, request)
                301, 302, 303, 307, 308 -> {
                    val location = response.getHeaderField("Location") ?: throw YouTubeFailure(UNAVAILABLE)
                    response.disconnect()
                    target = googleVideoUri(location, target) ?: throw YouTubeFailure(UNAVAILABLE)
                }
                403, 410 -> {
                    streams.invalidate(stream)
                    throw YouTubeFailure("YouTube rejected the stream. Retry or choose another track.", retry = true)
                }
                416 -> {
                    if (HttpUtil.getDocumentSize(response.getHeaderField("Content-Range")) == request.position) return 0
                    throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
                }
                429 -> throw YouTubeFailure("YouTube is limiting requests. Try again later.")
                in 500..599 -> throw YouTubeFailure(CONNECTION_ERROR, retry = true)
                else -> throw YouTubeFailure(UNAVAILABLE)
            }
        }
        throw YouTubeFailure(UNAVAILABLE)
    }

    private fun openBody(response: HttpsURLConnection, status: Int, request: DataSpec): Long {
        if (status == 206 && response.getHeaderField("Content-Range")
                ?.startsWith("bytes ${request.position}-", ignoreCase = true) != true
        ) throw YouTubeFailure(UNAVAILABLE)
        val skip = if (status == 200) request.position else 0L
        val length = response.contentLengthLong
        if (length >= 0 && skip > length) {
            throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        }
        val body = response.inputStream
        input = body
        if (skip > 0) ByteStreams.skipFully(body, skip)
        if (length < 0) return request.length
        return if (request.length < 0) length - skip else minOf(request.length, length - skip)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        val limit = if (remaining < 0) length else minOf(remaining, length.toLong()).toInt()
        val count = network { checkNotNull(input).read(buffer, offset, limit) }
        if (count < 0) {
            if (remaining > 0) throw YouTubeFailure(CONNECTION_ERROR, retry = true)
            return C.RESULT_END_OF_INPUT
        }
        if (remaining > 0) remaining -= count
        bytesTransferred(count)
        return count
    }

    override fun close() {
        try {
            network { input?.close() }
        } finally {
            input = null
            connection?.disconnect()
            connection = null
            if (watchUri != null) {
                watchUri = null
                transferEnded()
            }
        }
    }

    // Platform I/O errors can include the signed URL. ExoPlayer logs the full cause chain.
    private inline fun <T> network(block: () -> T): T = try {
        block()
    } catch (e: YouTubeFailure) {
        throw e
    } catch (e: DataSourceException) {
        throw e
    } catch (_: IOException) {
        throw YouTubeFailure(CONNECTION_ERROR, retry = true)
    } catch (_: IllegalArgumentException) {
        throw YouTubeFailure(UNAVAILABLE)
    } catch (_: SecurityException) {
        throw YouTubeFailure(CONNECTION_ERROR)
    }
}
