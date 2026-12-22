package app.motif.transfer

import app.motif.library.Entry
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal const val SOUND_CLOUD_PREFIX = "soundcloud:"
private const val API = "https://api.soundcloud.com"
internal val soundCloudJson = Json { ignoreUnknownKeys = true }

@Serializable
internal data class SoundCloudProfile(val id: String, val name: String, val link: String) {
    val likes get() = SoundCloudList(id, null, "SoundCloud likes", "https://soundcloud.com/you/likes")
}

internal data class SoundCloudList(
    val owner: String,
    val playlistId: String?,
    val name: String,
    val link: String,
    val count: Int? = null,
) {
    val source = "$SOUND_CLOUD_PREFIX$owner:" + (playlistId?.let { "playlist:$it" } ?: "likes")
}

@Serializable
private class Page<T>(val collection: List<T>, @SerialName("next_href") val next: String? = null)

@Serializable
private class User(
    val urn: String? = null,
    val username: String? = null,
    @SerialName("permalink_url") val link: String? = null,
)

@Serializable
private class SetInfo(
    val urn: String? = null,
    val title: String? = null,
    val user: User? = null,
    val sharing: String? = null,
    @SerialName("user_urn") val owner: String? = null,
    @SerialName("permalink_url") val link: String? = null,
    @SerialName("track_count") val count: Int? = null,
) {
    fun ownedBy(profile: SoundCloudProfile): SoundCloudList? {
        val id = urn.resourceId("playlists") ?: return null
        if ((owner ?: user?.urn).resourceId("users") != profile.id) return null
        if (user?.urn != null && user.urn.resourceId("users") != profile.id) return null
        val name = title?.trim()?.takeIf(String::isNotEmpty) ?: return null
        val publicLink = if (sharing == "public") link.webLink(3) else null
        return SoundCloudList(profile.id, id, name, publicLink ?: profile.link, count)
    }
}

@Serializable
private class TrackInfo(
    val title: String? = null,
    val user: User? = null,
    val duration: Long? = null,
    val isrc: String? = null,
    val sharing: String? = null,
    val access: String? = null,
    @SerialName("permalink_url") val link: String? = null,
) {
    fun entry(profile: SoundCloudProfile): Entry? {
        if (access != null && access != "playable") return null
        val author = user ?: return null
        val credit = author.username?.trim()?.takeIf(String::isNotEmpty) ?: return null
        val permalink = when (sharing) {
            "public" -> link.webLink(2) ?: author.link.webLink(1)
            "private" -> if (author.urn.resourceId("users") == profile.id) profile.link else null
            else -> null
        } ?: return null
        return Entry(
            title = title?.trim()?.takeIf(String::isNotEmpty) ?: return null,
            artist = credit,
            durationMs = duration?.coerceAtLeast(0) ?: 0L,
            isrc = isrc?.trim()?.takeIf(String::isNotEmpty),
            link = permalink,
        )
    }
}

private val resourceIdPattern = Regex("[A-Za-z0-9_-]{1,128}")

private fun String?.resourceId(kind: String): String? {
    val prefix = "soundcloud:$kind:"
    if (this == null || !startsWith(prefix)) return null
    return removePrefix(prefix).takeIf(resourceIdPattern::matches)
}

// Only public SoundCloud pages belong in the library, never secret URLs or query parameters.
private fun String?.webLink(segments: Int): String? {
    val url = this?.toHttpUrlOrNull() ?: return null
    if (!url.isHttps || url.host != "soundcloud.com" || url.port != 443 ||
        url.username.isNotEmpty() || url.password.isNotEmpty() || url.pathSize != segments ||
        url.pathSegments.any { it.isBlank() || '/' in it || '\\' in it }
    ) return null
    return url.newBuilder().query(null).fragment(null).build().toString()
}

/** Calls run under the account mutex, including the read/rotate/commit of a refresh token. */
internal class SoundCloudApi(private val vault: SoundCloudVault, private var record: SoundCloudRecord) {
    private val tokens get() = checkNotNull(record.tokens)
    private val profile get() = checkNotNull(record.profile)

    suspend fun identify(): SoundCloudProfile {
        val me = soundCloudJson.decodeFromString<User>(request("$API/me".toHttpUrl()))
        val id = me.urn.resourceId("users") ?: throw SoundCloudProblem("SoundCloud didn't return an account ID.")
        val account = SoundCloudProfile(
            id, me.username?.takeIf(String::isNotBlank) ?: "Your account",
            me.link.webLink(1) ?: "https://soundcloud.com/you",
        )
        record = record.copy(profile = account)
        vault.save(record)
        return account
    }

    suspend fun playlists(): List<SoundCloudList> {
        val url = "$API/me/playlists?show_tracks=false&linked_partitioning=true&limit=200".toHttpUrl()
        return pages<SetInfo, SoundCloudList>(url) { it.ownedBy(profile) }.distinctBy { it.source }
    }

    suspend fun load(list: SoundCloudList): IncomingPlaylist {
        check(list.owner == profile.id)
        val selected: SoundCloudList
        val url: HttpUrl
        if (list.playlistId == null) {
            selected = profile.likes
            url = "$API/me/likes/tracks?access=playable&linked_partitioning=true&limit=200".toHttpUrl()
        } else {
            check(resourceIdPattern.matches(list.playlistId))
            val set = "$API/playlists/soundcloud:playlists:${list.playlistId}"
            val info = soundCloudJson.decodeFromString<SetInfo>(request("$set?show_tracks=false".toHttpUrl()))
            selected = info.ownedBy(profile)?.takeIf { it.source == list.source }
                ?: throw SoundCloudProblem("This playlist doesn't belong to the connected account.")
            url = "$set/tracks?access=playable&linked_partitioning=true".toHttpUrl()
        }
        val entries = pages<TrackInfo, Entry>(url) { it.entry(profile) }
        return IncomingPlaylist(selected.name, selected.source, entries)
    }

    suspend fun revoke() {
        request("$API/disconnect".toHttpUrl(), disconnect = true)
    }

    private suspend inline fun <reified T, R : Any> pages(start: HttpUrl, map: (T) -> R?): List<R> {
        val result = mutableListOf<R>()
        val seen = mutableSetOf<HttpUrl>()
        var url = start
        while (true) {
            currentCoroutineContext().ensureActive()
            if (seen.size >= 500 || !seen.add(url)) {
                throw SoundCloudProblem("SoundCloud returned too many pages or repeated a page. Try again later.")
            }
            val body = request(url)
            val page = if (body.trimStart().startsWith('[')) {
                Page(soundCloudJson.decodeFromString<List<T>>(body))
            } else {
                soundCloudJson.decodeFromString<Page<T>>(body)
            }
            page.collection.mapNotNullTo(result, map)
            val href = page.next?.takeIf(String::isNotBlank) ?: break
            url = nextPage(start, href)
        }
        return result
    }

    // Some next_href values use an alias for /me. Keep the original account route and filters.
    private fun nextPage(start: HttpUrl, href: String): HttpUrl {
        val next = href.toHttpUrlOrNull()
        if (next == null || !next.isHttps || next.host != start.host || next.port != 443 ||
            next.username.isNotEmpty() || next.password.isNotEmpty() || next.encodedQuery.isNullOrBlank() ||
            next.queryParameterNames.any { it.contains("token", ignoreCase = true) }
        ) throw SoundCloudProblem("SoundCloud returned an invalid page link.")
        return start.newBuilder().encodedQuery(next.encodedQuery).apply {
            for (key in start.queryParameterNames) setQueryParameter(key, start.queryParameter(key))
        }.build()
    }

    private suspend fun request(url: HttpUrl, disconnect: Boolean = false): String {
        val expiring = !disconnect && tokens.expiresAt <= System.currentTimeMillis() + 60_000L
        if (expiring) rotate()
        return try {
            SoundCloudHttp.api(url, tokens.access, disconnect)
        } catch (e: SoundCloudProblem) {
            if (e.status != 401 || expiring) throw e
            // Disconnect has already erased the vault. Never write credentials back during revocation.
            rotate(persist = !disconnect)
            SoundCloudHttp.api(url, tokens.access, disconnect)
        }
    }

    private suspend fun rotate(persist: Boolean = true) {
        // A successful exchange spends the old refresh token even if the user leaves the screen.
        withContext(NonCancellable) {
            val replacement = SoundCloudHttp.refresh(record.setup, tokens.refresh)
            record = record.copy(tokens = replacement)
            if (persist) vault.save(record)
        }
        currentCoroutineContext().ensureActive()
    }
}
