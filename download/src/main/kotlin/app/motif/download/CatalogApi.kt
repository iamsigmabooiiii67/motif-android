package app.motif.download

import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/** Queue metadata. Server credentials are resolved separately from [server] at transfer time. */
@Serializable
data class DownloadSource(
    val url: String,
    val title: String,
    val artist: String = "",
    val album: String = "",
    val extension: String = "mp3",
    val artwork: String? = null,
    val license: String? = null,
    val lyrics: String? = null,
    val server: String? = null,
)

internal enum class MusicCatalog(val label: String) {
    Archive("Internet Archive"), Jamendo("Jamendo")
}

internal data class CatalogLicense(val label: String, val url: String)

internal data class CatalogEntry(
    val id: String,
    val title: String,
    val artist: String,
    val license: CatalogLicense,
    val jamendoTrack: DownloadSource? = null,
) {
    val page: String
        get() = if (jamendoTrack == null) "https://archive.org/details/$id" else "https://www.jamendo.com/track/$id"
}

internal class CatalogError(val reason: String) : IOException(reason)

private const val INVALID_CLIENT = "Jamendo couldn't verify this client ID. Check it in the developer portal."
private const val RATE_LIMIT = "The catalog has reached its request limit. Try again later."
private const val INVALID_REPLY = "The catalog sent an unreadable response. Try again later."
private const val OFFLINE = "Can't reach the catalog. If you're offline, reconnect and try again."
private const val MAX_RESPONSE_BYTES = 2L * 1024 * 1024

private val http by lazy {
    OkHttpClient.Builder()
        .followRedirects(false)
        .callTimeout(25, TimeUnit.SECONDS)
        .build()
}

private suspend fun requestJson(url: HttpUrl): JsonObject {
    val request = Request.Builder().url(url)
        .header("User-Agent", "Motif/0.1.1 (https://github.com/iamsigmabooiiii67/motif-android)")
        .header("Accept", "application/json")
        .build()
    val body = suspendCancellableCoroutine<String> { continuation ->
        val call = http.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)

            override fun onResponse(call: Call, response: Response) {
                try {
                    val text = response.use {
                        when {
                            it.code == 429 -> throw CatalogError(RATE_LIMIT)
                            (it.code == 401 || it.code == 403) && url.host == "api.jamendo.com" -> throw CatalogError(INVALID_CLIENT)
                            !it.isSuccessful -> throw CatalogError("Catalog unavailable (HTTP ${it.code}). Try again later.")
                        }
                        if (it.body.source().request(MAX_RESPONSE_BYTES + 1)) {
                            throw CatalogError("This catalog entry is too large to display. Try another release.")
                        }
                        it.body.string()
                    }
                    continuation.resume(text)
                } catch (e: IOException) {
                    continuation.resumeWithException(e)
                }
            }
        })
    }
    return Json.parseToJsonElement(body) as? JsonObject ?: throw CatalogError(INVALID_REPLY)
}

private suspend fun <T> catalogRequest(load: suspend () -> T): T = withContext(Dispatchers.IO) {
    try {
        load()
    } catch (e: CatalogError) {
        throw e
    } catch (_: UnknownHostException) {
        throw CatalogError(OFFLINE)
    } catch (_: ConnectException) {
        throw CatalogError(OFFLINE)
    } catch (_: InterruptedIOException) {
        throw CatalogError("The catalog took too long to respond. Try again.")
    } catch (_: IOException) {
        throw CatalogError("Couldn't load the catalog. Check your connection and try again.")
    } catch (_: SerializationException) {
        throw CatalogError(INVALID_REPLY)
    }
}

private fun JsonElement?.scalar() = (this as? JsonPrimitive)?.contentOrNull

private fun JsonObject.text(field: String): String? {
    val value = this[field]
    val text = if (value is JsonArray) value.mapNotNull { it.scalar() }.joinToString(", ") else value.scalar()
    return text?.trim()?.takeIf { it.isNotEmpty() }
}

private fun JsonObject.credit(field: String) = text(field)?.take(256)

private fun JsonObject.records(field: String): List<JsonObject> =
    (this[field] as? JsonArray)?.filterIsInstance<JsonObject>() ?: throw CatalogError(INVALID_REPLY)

// Older records use HTTP license identifiers. Only canonical, known deeds become links.
private val ccUrl = Regex(
    """https?://(?:www\.)?creativecommons\.org/(publicdomain/zero/1\.0|licenses/(by(?:-nc)?(?:-sa|-nd)?)/(2\.0|2\.5|3\.0|4\.0))/?"""
)

private fun JsonObject.license(field: String): CatalogLicense? {
    val match = ccUrl.matchEntire(text(field) ?: return null) ?: return null
    val (path, type, version) = match.destructured
    val label = if (type.isEmpty()) "CC0 1.0" else "CC ${type.uppercase()} $version"
    return CatalogLicense(label, "https://creativecommons.org/$path/")
}

internal suspend fun searchCatalog(
    catalog: MusicCatalog,
    query: String,
    clientId: String,
): List<CatalogEntry> = catalogRequest {
    when (catalog) {
        MusicCatalog.Archive -> searchArchive(query)
        MusicCatalog.Jamendo -> jamendo(clientId, query = query)
    }.distinctBy { it.id }
}

private suspend fun jamendo(clientId: String, query: String? = null, id: String? = null): List<CatalogEntry> {
    val url = "https://api.jamendo.com/v3.0/tracks/".toHttpUrl().newBuilder()
        .addQueryParameter("client_id", clientId)
        .addQueryParameter("format", "json")
        .addQueryParameter("type", "single albumtrack")
        .addQueryParameter("audiodlformat", "mp32")
        .addQueryParameter("limit", if (id == null) "30" else "1")
        .apply {
            if (id != null) addQueryParameter("id", id) else addQueryParameter("search", query)
        }.build()
    val reply = requestJson(url)
    val headers = reply["headers"] as? JsonObject ?: throw CatalogError(INVALID_REPLY)
    when (headers.text("code")) {
        "0" -> if (headers.text("status") == "failed") throw CatalogError(INVALID_REPLY)
        "4", "5", "11" -> throw CatalogError(INVALID_CLIENT)
        "6" -> throw CatalogError(RATE_LIMIT)
        else -> throw CatalogError("Jamendo couldn't complete this search. Try again later.")
    }
    return reply.records("results").mapNotNull(::jamendoEntry)
}

private fun jamendoEntry(track: JsonObject): CatalogEntry? {
    if (track["audiodownload_allowed"] != JsonPrimitive(true)) return null
    val id = track.text("id")?.toLongOrNull()?.takeIf { it > 0 }?.toString() ?: return null
    val license = track.license("license_ccurl") ?: return null
    val file = track.text("audiodownload")?.toHttpUrlOrNull() ?: return null
    // Jamendo's MP3 download endpoint has no filename extension. Its stream endpoint is different.
    if (!file.isHttps || file.port != 443 || file.username.isNotEmpty() || file.password.isNotEmpty() ||
        !file.host.endsWith(".storage.jamendo.com") || file.encodedPath.removeSuffix("/") != "/download/track/$id/mp32" ||
        file.query != null || file.fragment != null
    ) return null
    val source = DownloadSource(
        url = file.toString(),
        title = track.credit("name") ?: return null,
        artist = track.credit("artist_name") ?: return null,
        album = track.credit("album_name").orEmpty(),
        license = license.url,
    )
    return CatalogEntry(id, source.title, source.artist, license, source)
}

internal suspend fun jamendoDownload(entry: CatalogEntry, clientId: String): DownloadSource = catalogRequest {
    // The artist can withdraw permission while the results are open.
    val current = jamendo(clientId, id = entry.id).singleOrNull()
    if (current == null || current.id != entry.id || current.license != entry.license ||
        current.title != entry.title || current.artist != entry.artist || current.jamendoTrack == null
    ) throw CatalogError("This track or its license has changed. Search again for current downloads.")
    current.jamendoTrack
}

private val archiveId = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,99}")
private val accessFlags = setOf(
    "access-restricted-item", "access-restricted", "private", "is_dark", "nodownload", "hidden",
    "geo_restricted", "noindex", "neverindex", "stream_only", "is_collection", "restricted", "no_download",
)
private val disabledFlags = setOf("false", "0", "no")
private val rightsConflict = Regex("""\b(all rights reserved|no downloads?|stream(?:ing)? only)\b""", RegexOption.IGNORE_CASE)

private fun JsonObject.restricted(): Boolean = accessFlags.any { key ->
    key in this && this[key].scalar()?.lowercase() !in disabledFlags
} || rightsConflict.containsMatchIn(text("rights").orEmpty())

private suspend fun searchArchive(query: String): List<CatalogEntry> {
    val phrase = query.replace('"', ' ').replace('\\', ' ').trim()
    if (phrase.isEmpty()) throw CatalogError("Enter an artist, release title or genre.")
    val filter = "mediatype:audio AND (collection:netlabels OR collection:freemusicarchive OR collection:audio_music) " +
        "AND licenseurl:* AND NOT access-restricted-item:true " +
        "AND (title:\"$phrase\" OR creator:\"$phrase\" OR subject:\"$phrase\")"
    val url = "https://archive.org/advancedsearch.php".toHttpUrl().newBuilder()
        .addQueryParameter("q", filter)
        .addQueryParameter("output", "json")
        .addQueryParameter("rows", "30")
        .apply {
            for (field in listOf("identifier", "title", "creator", "licenseurl", "rights", "mediatype")) {
                addQueryParameter("fl[]", field)
            }
        }.build()
    val response = requestJson(url)["response"] as? JsonObject ?: throw CatalogError(INVALID_REPLY)
    return response.records("docs").mapNotNull { doc ->
        if (doc.text("mediatype") != "audio" || doc.restricted()) return@mapNotNull null
        CatalogEntry(
            id = doc.text("identifier")?.takeIf(archiveId::matches) ?: return@mapNotNull null,
            title = doc.credit("title") ?: return@mapNotNull null,
            artist = doc.credit("creator") ?: return@mapNotNull null,
            license = doc.license("licenseurl") ?: return@mapNotNull null,
        )
    }
}

internal suspend fun archiveDownloads(entry: CatalogEntry): List<DownloadSource> = catalogRequest {
    val url = "https://archive.org/metadata/".toHttpUrl().newBuilder().addPathSegment(entry.id).build()
    val record = requestJson(url)
    val metadata = record["metadata"] as? JsonObject ?: throw CatalogError("This release is unavailable.")
    if ("error" in record || record.restricted() || metadata.restricted() || metadata.text("identifier") != entry.id ||
        metadata.text("mediatype") != "audio" || metadata.license("licenseurl") != entry.license
    ) throw CatalogError("This release is no longer available under the listed license.")

    val artist = metadata.credit("creator") ?: entry.artist
    val album = metadata.credit("title") ?: entry.title
    val base = "https://archive.org/download/".toHttpUrl().newBuilder().addPathSegment(entry.id).build()
    record.records("files").mapNotNull { file ->
        if (file.restricted() || ("licenseurl" in file && file.license("licenseurl") != entry.license)) {
            return@mapNotNull null
        }
        val name = file["name"].scalar() ?: return@mapNotNull null
        if (name.length > 1024 || name.any { it in "\\?#;" || it.isISOControl() }) return@mapNotNull null
        val segments = name.split('/')
        if (segments.any { it.isBlank() || it.startsWith('.') }) return@mapNotNull null
        val ext = name.substringAfterLast('.', "").lowercase()
        val format = file.text("format")?.lowercase() ?: return@mapNotNull null
        val audio = when (ext) {
            "mp3" -> format == "mp3" || format.endsWith(" mp3")
            "flac" -> format == "flac" || format.endsWith(" flac")
            "ogg" -> format == "ogg vorbis"
            else -> false
        }
        if (!audio || (file.text("size")?.toLongOrNull() ?: 0) <= 0) return@mapNotNull null
        val download = base.newBuilder()
        segments.forEach { download.addPathSegment(it) }
        val link = download.build().toString().takeIf { it.length <= 4096 } ?: return@mapNotNull null
        DownloadSource(
            url = link,
            title = file.credit("title") ?: segments.last().substringBeforeLast('.').take(256),
            artist = file.credit("artist") ?: file.credit("creator") ?: artist,
            album = file.credit("album") ?: album,
            extension = ext,
            license = entry.license.url,
        )
    }.distinctBy { it.url }
}
