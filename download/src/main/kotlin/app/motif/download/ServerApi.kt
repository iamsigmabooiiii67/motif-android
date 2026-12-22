package app.motif.download

import android.content.Context
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.GeneralSecurityException
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

private const val BAD_ADDRESS = "Enter the HTTPS server address without sign-in details, a query or a fragment."
private const val BAD_REPLY = "Unexpected server response. Check the server type and base address."
private const val BAD_LOGIN = "The server rejected these credentials. Check your user token or API key."
private const val DENIED = "This account doesn't have permission to download the original file."
private const val PAGE_SIZE = 8
private val segment = Regex("[a-zA-Z0-9._~-]+")
private val songId = Regex("[a-zA-Z0-9._~:-]{1,256}")
private val jellyfinId = Regex("[a-fA-F0-9]{8}(-?[a-fA-F0-9]{4}){3}-?[a-fA-F0-9]{12}")
private val client by lazy {
    OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()
}

internal data class ServerPage(val tracks: List<DownloadSource>, val number: Int, val hasNext: Boolean)

// URLs on transport exceptions may contain apiKey. Neither causes nor server response text leave here.
internal fun serverProblem(e: Exception, fallback: String): DownloadProblem = when (e) {
    is CancellationException -> throw e
    is DownloadProblem -> DownloadProblem(e.explanation)
    is SSLException -> DownloadProblem("Couldn't verify the HTTPS connection to this server.")
    is UnknownHostException, is ConnectException, is SocketTimeoutException ->
        DownloadProblem("Can't reach the server. Check the address and your connection.")
    is GeneralSecurityException -> DownloadProblem("Couldn't access the saved key. Disconnect and sign in again.")
    is SerializationException -> DownloadProblem(BAD_REPLY)
    else -> DownloadProblem(fallback)
}

internal fun Response.checkServerStatus() {
    when (code) {
        200, 206 -> return
        in 300..399 -> throw DownloadProblem("Use the final HTTPS address. Server redirects are blocked.")
        401 -> throw DownloadProblem(BAD_LOGIN)
        403 -> throw DownloadProblem(DENIED)
        404 -> throw DownloadProblem("The server couldn't find this item or API. Check the server address.")
        429 -> throw DownloadProblem("The server is busy. Try again later.")
        else -> throw DownloadProblem("The server couldn't complete this request (HTTP $code).")
    }
}

private fun baseAddress(input: String): String {
    val raw = input.trim()
    val url = raw.toHttpUrlOrNull() ?: throw DownloadProblem(BAD_ADDRESS)
    if (!raw.startsWith("https://", ignoreCase = true) || !url.isHttps || raw.length > 2048 ||
        raw.drop(8).startsWith('/') || raw.any { it.isISOControl() || it.isWhitespace() || it in "@\\%" } ||
        url.username.isNotEmpty() || url.password.isNotEmpty() || url.query != null || url.fragment != null ||
        raw.drop(8).substringAfter('/', "").trimEnd('/').split('/').any {
            it == "." || it == ".." || (it.isNotEmpty() && !segment.matches(it))
        }
    ) throw DownloadProblem(BAD_ADDRESS)
    return url.toString().trimEnd('/') + "/"
}

private fun ServerAccount.endpoint(path: String) = address.toHttpUrl().newBuilder().addPathSegments(path)

private fun ServerLogin.request(url: HttpUrl): Request.Builder {
    if (!url.isHttps || !url.toString().startsWith(account.address)) throw DownloadProblem(BAD_ADDRESS)
    val request = Request.Builder()
        .header("User-Agent", "Motif/0.1.0 (https://github.com/iamsigmabooiiii67/motif-android)")
        .header("Cache-Control", "no-store")
    return when (account.kind) {
        ServerKind.Jellyfin -> request.url(url).header(
            "Authorization",
            "MediaBrowser Client=\"Motif\", Device=\"Android\", DeviceId=\"${account.id}\", Version=\"0.1.0\", Token=\"$token\"",
        )
        ServerKind.Subsonic -> request.url(
            url.newBuilder()
                .addQueryParameter("v", "1.16.1")
                .addQueryParameter("c", "Motif")
                .addQueryParameter("f", "json")
                .addQueryParameter("apiKey", token)
                .build(),
        )
    }
}

private fun JsonObject.text(name: String) = (get(name) as? JsonPrimitive)?.contentOrNull.orEmpty()
private fun JsonObject.flag(name: String) = (get(name) as? JsonPrimitive)?.booleanOrNull
private fun JsonObject.child(name: String) = get(name) as? JsonObject ?: throw DownloadProblem(BAD_REPLY)

private fun ServerLogin.jsonCall(url: HttpUrl) = client.newCall(
    request(url).header("Accept", "application/json").build(),
).apply { timeout().timeout(30, TimeUnit.SECONDS) }

private suspend fun Call.json(kind: ServerKind): JsonObject {
    val body = suspendCancellableCoroutine<String> { continuation ->
        continuation.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)

            override fun onResponse(call: Call, response: Response) {
                try {
                    val text = response.use {
                        it.checkServerStatus()
                        if (it.code != 200 || it.body.source().request(2_097_153L)) throw DownloadProblem(BAD_REPLY)
                        it.body.string()
                    }
                    continuation.resume(text)
                } catch (e: Exception) {
                    continuation.resumeWithException(e)
                }
            }
        })
    }
    val root = Json.parseToJsonElement(body) as? JsonObject ?: throw DownloadProblem(BAD_REPLY)
    if (kind == ServerKind.Jellyfin) return root
    val result = root.child("subsonic-response")
    if (result.text("status") == "ok") return result
    throw DownloadProblem(
        when ((result["error"] as? JsonObject)?.text("code")) {
            "40", "44" -> BAD_LOGIN
            "10", "41", "42", "43" -> "This server must support OpenSubsonic API key authentication."
            "50" -> DENIED
            else -> BAD_REPLY
        },
    )
}

private suspend fun <T> serverIo(fallback: String, action: suspend () -> T): T = withContext(Dispatchers.IO) {
    try {
        action()
    } catch (e: Exception) {
        ensureActive()
        throw serverProblem(e, fallback)
    }
}

internal suspend fun savedServer(context: Context, kind: ServerKind) =
    serverIo("Couldn't read this connection. Disconnect and sign in again.") { ServerAccounts.current(context, kind) }

internal suspend fun disconnectServer(context: Context, kind: ServerKind) =
    serverIo("Couldn't remove this connection. Try again.") { ServerAccounts.disconnect(context, kind) }

internal suspend fun connectServer(context: Context, kind: ServerKind, address: String, credential: String) =
    serverIo("Couldn't connect. Check the server address and try again.") {
        val token = credential.trim()
        val base = baseAddress(address)
        if (token.isEmpty() || token.length >= 2048 || token.any { it.isISOControl() } ||
            (kind == ServerKind.Jellyfin && !segment.matches(token)) || token in base
        ) throw DownloadProblem("Enter a valid ${kind.credentialLabel.lowercase()}.")
        val account = ServerAccount(kind, base, UUID.randomUUID().toString())
        val login = ServerLogin(account, token)
        val path = if (kind == ServerKind.Jellyfin) "Users/Me" else "rest/tokenInfo.view"
        val user = login.jsonCall(account.endpoint(path).build()).json(kind)
        when (kind) {
            ServerKind.Jellyfin -> {
                if (!jellyfinId.matches(user.text("Id"))) throw DownloadProblem(BAD_LOGIN)
                if (user.child("Policy").flag("EnableContentDownloading") != true) throw DownloadProblem(DENIED)
            }
            ServerKind.Subsonic -> if (user.child("tokenInfo").text("username").isBlank()) {
                throw DownloadProblem(BAD_LOGIN)
            }
        }
        currentCoroutineContext().ensureActive()
        ServerAccounts.save(context, login)
        account
    }

private fun ServerAccount.searchUrl(query: String, page: Int): HttpUrl {
    val offset = (page * PAGE_SIZE).toString()
    val count = (PAGE_SIZE + 1).toString()
    return when (kind) {
        ServerKind.Jellyfin -> endpoint("Items")
            .addQueryParameter("SearchTerm", query)
            .addQueryParameter("IncludeItemTypes", "Audio")
            .addQueryParameter("Recursive", "true")
            .addQueryParameter("Fields", "CanDownload,MediaSources")
            .addQueryParameter("EnableImages", "false")
            .addQueryParameter("EnableUserData", "false")
            .addQueryParameter("StartIndex", offset)
            .addQueryParameter("Limit", count)
        ServerKind.Subsonic -> endpoint("rest/search3.view")
            .addQueryParameter("query", query)
            .addQueryParameter("artistCount", "0")
            .addQueryParameter("albumCount", "0")
            .addQueryParameter("songOffset", offset)
            .addQueryParameter("songCount", count)
    }.build()
}

private fun ServerAccount.downloadUrl(id: String): HttpUrl? = when (kind) {
    ServerKind.Jellyfin -> if (jellyfinId.matches(id)) endpoint("Items/$id/Download").build() else null
    ServerKind.Subsonic -> if (songId.matches(id)) endpoint("rest/download.view").build() else null
}

private fun ServerLogin.track(item: JsonObject): DownloadSource? {
    val jellyfin = account.kind == ServerKind.Jellyfin
    val id = item.text(if (jellyfin) "Id" else "id")
    val url = account.downloadUrl(id) ?: return null
    val title = item.text(if (jellyfin) "Name" else "title").trim()
    val album = item.text(if (jellyfin) "Album" else "album")
    val artist: String
    val container: String
    if (jellyfin) {
        if (item.text("Type") != "Audio" || item.flag("CanDownload") != true) return null
        val media = (item["MediaSources"] as? JsonArray)?.firstOrNull() as? JsonObject
        if (media?.flag("IsRemote") == true || media?.text("Protocol").orEmpty() !in setOf("", "File") ||
            item.text("LocationType") in setOf("Remote", "Virtual")
        ) return null
        container = media?.text("Container").orEmpty().ifBlank { item.text("Container") }
        artist = (item["Artists"] as? JsonArray).orEmpty()
            .mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.joinToString(", ")
            .ifBlank { item.text("AlbumArtist") }
    } else {
        if (item.flag("isDir") == true || item.flag("isVideo") == true || item.text("type") !in setOf("", "music")) {
            return null
        }
        container = item.text("suffix")
        artist = item.text("artist")
    }
    val ext = container.lowercase().split(',').firstOrNull { it in audioTypes } ?: return null
    if (title.isBlank() || listOf(id, title, album, artist).any { token in it }) return null
    return DownloadSource(
        url = url.toString(), title = title.take(256), artist = artist.take(256), album = album.take(256),
        extension = ext, server = "${account.reference}|$id",
    )
}

internal suspend fun searchServer(context: Context, account: ServerAccount, term: String, page: Int) =
    serverIo("Couldn't search this library. Check your connection and try again.") {
        val (login, call) = ServerAccounts.open(context, account.reference) {
            it.jsonCall(it.account.searchUrl(term.trim(), page))
        }
        try {
            val result = call.json(account.kind)
            val songs = when (account.kind) {
                ServerKind.Jellyfin -> result["Items"] as? JsonArray ?: throw DownloadProblem(BAD_REPLY)
                ServerKind.Subsonic -> (result.child("searchResult3")["song"] as? JsonArray).orEmpty()
            }
            val tracks = songs.take(PAGE_SIZE).filterIsInstance<JsonObject>().mapNotNull(login::track)
            ServerPage(tracks, page, songs.size > PAGE_SIZE)
        } finally {
            ServerAccounts.release(call)
        }
    }

internal fun serverDownloadCall(
    context: Context, source: DownloadSource, offset: Long, validator: String?,
): Pair<ServerLogin, Call> {
    val descriptor = source.server.orEmpty()
    return ServerAccounts.open(context, descriptor.substringBefore('|')) { login ->
        // Rebuild the endpoint from the encrypted account. Never send a credential to a queued URL.
        val id = descriptor.substringAfter('|', "")
        val url = login.account.downloadUrl(id)
        if (url == null || url.toString() != source.url || source.extension !in audioTypes) {
            throw DownloadProblem("This download no longer matches the server. Add the track again.")
        }
        val endpoint = if (login.account.kind == ServerKind.Subsonic) {
            url.newBuilder().addQueryParameter("id", id).addQueryParameter("format", "raw").build()
        } else url
        val request = login.request(endpoint).header("Accept-Encoding", "identity")
        if (offset > 0) {
            request.header("Range", "bytes=$offset-")
            if (validator != null) request.header("If-Range", validator)
        }
        client.newCall(request.build())
    }
}
