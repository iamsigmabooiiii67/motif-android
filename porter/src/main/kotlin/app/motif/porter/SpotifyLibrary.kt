package app.motif.porter

import android.content.ContentResolver
import android.net.Uri
import android.util.JsonWriter
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.math.BigInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

private const val API = "https://api.spotify.com/v1"
private val spotifyId = Regex("[a-zA-Z0-9]+")

internal data class MusicList(val name: String, val id: String? = null, val total: Int? = null) {
    val link = if (id == null) "https://open.spotify.com/collection/tracks" else "https://open.spotify.com/playlist/$id"
}

internal val likedSongs = MusicList("Liked Songs")

internal data class LibraryIndex(
    val userId: String,
    val displayName: String,
    val savedSource: String,
    val owned: List<MusicList>? = null,
)

internal class SpotifyLibrary(private val client: SpotifyClient) {
    suspend fun profile(): LibraryIndex {
        val me = client.get("$API/me".toHttpUrl())
        val userId = me.text("id") ?: throw PorterError("Spotify didn't identify the playlist owner. Try again.")
        val account = me.text("account_id") ?: userId
        // Motif accepts a single alphanumeric list ID. Keep saved tracks distinct across accounts.
        val savedId = BigInteger(1, account.sha256()).toString(36)
        return LibraryIndex(userId, me.text("display_name") ?: userId, "spotify:liked$savedId")
    }

    suspend fun playlists(userId: String, progress: (Int, Int) -> Unit): List<MusicList> {
        val owned = linkedMapOf<String, MusicList>()
        pages("me/playlists", 50, progress) { playlist ->
            if (playlist == null || playlist.ownerId() != userId) return@pages
            val id = playlist.text("id")?.takeIf(spotifyId::matches) ?: return@pages
            val total = (playlist["items"] as? JsonObject)?.text("total")?.toIntOrNull()
            owned[id] = MusicList(playlist.text("name") ?: "Untitled playlist", id, total)
        }
        return owned.values.toList()
    }

    suspend fun prepare(
        cache: File,
        library: LibraryIndex,
        selected: MusicList,
        progress: (Int, Int) -> Unit,
    ): Draft {
        val id = selected.id
        val list = if (id == null) likedSongs else {
            check(library.owned?.contains(selected) == true)
            val details = client.get("$API/playlists/$id?fields=owner.id,name".toHttpUrl())
            if (details.ownerId() != library.userId) {
                throw PorterError("Spotify couldn't confirm that you own this playlist. Refresh your lists.")
            }
            selected.copy(name = details.text("name") ?: selected.name)
        }
        val source = if (id == null) library.savedSource else "spotify:$id"
        val endpoint = if (id == null) "me/tracks" else "playlists/$id/items"
        val file = File.createTempFile("porter-", ".json", cache)
        var input: FileInputStream? = null
        var written = 0
        var skipped = 0
        try {
            JsonWriter(file.bufferedWriter()).use { writer ->
                // Open both handles, then unlink. Even process death discards the private draft.
                input = file.inputStream()
                if (!file.delete()) throw PorterError("Couldn't create a private export on this device.")
                writer.beginObject().name("name").value(list.name).name("source").value(source)
                writer.name("entries").beginArray()
                pages(endpoint, if (id == null) 50 else 100, progress) { row ->
                    val item = if (id == null) row?.get("track") else row?.get("item") ?: row?.get("track")
                    val track = item as? JsonObject
                    val title = track?.text("name")
                    if (track == null || title == null || track.text("type") != "track") {
                        skipped++
                    } else {
                        writer.entry(track, title, list.link)
                        written++
                    }
                }
                writer.endArray().endObject()
            }
            currentCoroutineContext().ensureActive()
            return Draft(list, written, skipped, checkNotNull(input))
        } catch (e: Exception) {
            input?.close()
            file.delete()
            throw e
        }
    }

    private suspend fun pages(
        endpoint: String,
        limit: Int,
        progress: (Int, Int) -> Unit,
        consume: (JsonObject?) -> Unit,
    ) {
        val first = "$API/$endpoint?limit=$limit".toHttpUrl().newBuilder().apply {
            if (endpoint.endsWith("/items")) addQueryParameter("additional_types", "track,episode")
        }.build()
        var url = first
        var count = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            val page = client.get(url)
            val items = page["items"] as? JsonArray ?: incomplete()
            val total = page.text("total")?.toIntOrNull() ?: incomplete()
            if (page.text("offset")?.toIntOrNull() != count || count + items.size > total) incomplete()
            items.forEach { consume(it as? JsonObject) }
            count += items.size
            progress(count, total)
            val next = page.text("next")
            if (next == null) {
                if (count < total) incomplete()
                return
            }
            url = next.toHttpUrlOrNull() ?: incomplete()
            if (items.isEmpty() || !url.isHttps || url.host != first.host || url.port != first.port ||
                url.username.isNotEmpty() || url.password.isNotEmpty() || url.encodedPath != first.encodedPath ||
                url.queryParameter("offset")?.toIntOrNull() != count
            ) incomplete()
        }
    }

    private fun incomplete(): Nothing = throw PorterError("Spotify returned an incomplete list. Refresh and try again.")

    private fun JsonObject.ownerId() = (get("owner") as? JsonObject)?.text("id")

    private fun JsonWriter.entry(track: JsonObject, title: String, fallbackLink: String) {
        val album = track["album"] as? JsonObject
        val artists = (track["artists"] as? JsonArray).orEmpty()
            .mapNotNull { (it as? JsonObject)?.text("name") }
        val artwork = (album?.get("images") as? JsonArray)?.firstNotNullOfOrNull {
            (it as? JsonObject)?.text("url")?.takeIf { url -> url.toHttpUrlOrNull()?.isHttps == true }
        }
        val id = track.text("id")?.takeIf(spotifyId::matches)
        val link = if (id != null) "https://open.spotify.com/track/$id" else fallbackLink
        beginObject()
        name("title").value(title)
        name("artist").value(artists.joinToString(", "))
        name("album").value(album?.text("name").orEmpty())
        name("durationMs").value(track.text("duration_ms")?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L)
        name("isrc").value((track["external_ids"] as? JsonObject)?.text("isrc"))
        name("artwork").value(artwork)
        name("link").value(link)
        endObject()
    }
}

internal class Draft(
    val list: MusicList,
    val written: Int,
    val skipped: Int,
    private val input: FileInputStream,
) {
    val handle: Closeable get() = input

    val filename: String
        get() {
            val safe = list.name.replace(Regex("[\\p{Cntrl}\\\\/:*?\"<>|]"), "_")
                .trim(' ', '.').take(60).trimEnd { it.isHighSurrogate() }
            return "${safe.ifBlank { "Playlist" }}.json"
        }

    fun save(resolver: ContentResolver, uri: Uri) {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) throw PorterError("Choose a document in Android's file picker.")
        try {
            input.channel.position(0)
            val output = resolver.openOutputStream(uri, "wt") ?: throw IOException("No output stream")
            output.use { input.copyTo(it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw PorterError("Couldn't finish writing the file. Remove any partial copy and choose another location.", e)
        }
    }
}
