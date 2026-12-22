package app.motif.lyrics

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.AtomicFile
import android.util.LruCache
import app.motif.library.Track
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

private const val OFFLINE = "You're offline. Connect to search LRCLIB."
private const val MAX_CACHE_BYTES = 4 * 1024 * 1024
internal const val MISS_TTL_MS = 6 * 60 * 60 * 1_000L

@Serializable
internal data class CachedLyrics(val lookup: Lookup, val signature: String, val storedAt: Long) {
    fun usableFor(trackSignature: String, now: Long): Boolean {
        if (signature.isNotEmpty() && signature != trackSignature) return false
        return lookup.sheet != null || now - storedAt in 0 until MISS_TTL_MS
    }
}

private fun digest(vararg fields: String): String {
    val key = fields.joinToString("") { "${it.length}:$it" }
    val bytes = MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
}

private class TrackKey(track: Track) {
    val id = digest(track.id, track.uri)
    val signature = digest(
        track.title, track.artist, track.album, track.durationMs.toString(), track.size.toString(),
        track.isrc.orEmpty(), track.sidecar.orEmpty(),
    )
}

class LyricsStore private constructor(private val context: Context) {
    companion object {
        @Volatile private var instance: LyricsStore? = null

        fun get(context: Context): LyricsStore = instance ?: synchronized(this) {
            instance ?: LyricsStore(context.applicationContext).also { instance = it }
        }
    }

    private val local = LocalLyrics(context.contentResolver)
    private val remote: LyricsProvider by lazy { LrcLibProvider() }
    private val savedDir by lazy { File(context.filesDir, "lyrics") }
    private val cacheDir by lazy { File(context.cacheDir, "lyrics") }
    private val json = Json { ignoreUnknownKeys = true }
    private val memory = object : LruCache<String, CachedLyrics>(64) {
        override fun sizeOf(key: String, value: CachedLyrics): Int = maxOf(1, value.lookup.choices.size)
    }
    private val cache = Mutex()
    private var revision = 0L
    private val fetches = Array(32) { Mutex() }

    /** Offline callers can always read previously downloaded lyrics without joining a network job. */
    suspend fun lookup(track: Track, online: Boolean): Lookup = withContext(Dispatchers.IO) {
        val key = TrackKey(track)
        val started = cache.withLock {
            cached(key)?.let { return@withContext it }
            revision
        }
        val found = local.lookup(track)
        if (found.sheet != null) return@withContext remember(key, found, started)
        if (!online || track.title.isBlank()) return@withContext found

        // Coalesce prefetch and screen requests without holding the disk lock over I/O to LRCLIB.
        fetches[key.id.hashCode() and (fetches.size - 1)].withLock {
            cache.withLock { cached(key) }?.let { return@withContext it }
            if (!connected()) return@withContext Lookup(error = OFFLINE)
            val result = try {
                withTimeoutOrNull(25_000) { remote.lookup(track) }
                    ?: Lookup(error = "LRCLIB timed out. Try again.")
            } catch (e: IOException) {
                Lookup(error = e.message ?: "Could not reach LRCLIB.")
            }
            if (result.error != null) return@withContext result
            if (result.sheet == null && found.error != null) return@withContext result.copy(error = found.error)
            remember(key, result, started)
        }
    }

    /** Explicit user search. A failed request throws IOException; an empty list means no results. */
    suspend fun search(query: String): List<Sheet> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()
        if (!connected()) throw IOException(OFFLINE)
        withTimeoutOrNull(25_000) { remote.search(query) } ?: throw IOException("LRCLIB timed out. Try again.")
    }

    /** A chosen or edited sheet belongs to the file, even after the user edits its tags. */
    suspend fun save(track: Track, sheet: Sheet): Unit = withContext(Dispatchers.IO) {
        val key = TrackKey(track)
        val entry = CachedLyrics(Lookup(sheet), "", System.currentTimeMillis())
        cache.withLock {
            write(File(savedDir, key.id), entry)
            memory.put(key.id, entry)
            revision++
        }
    }

    /** Clear automatically acquired lyrics and misses, preserving manual saves. */
    suspend fun clear(): Unit = withContext(Dispatchers.IO) {
        cache.withLock {
            revision++
            memory.evictAll()
            if (cacheDir.exists() && !cacheDir.deleteRecursively()) throw IOException("Couldn't clear cached lyrics.")
        }
    }

    private fun connected(): Boolean {
        if (context.checkSelfPermission(Manifest.permission.ACCESS_NETWORK_STATE) != PackageManager.PERMISSION_GRANTED) {
            return true
        }
        val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return true
        val active = connectivity.activeNetwork ?: return false
        return connectivity.getNetworkCapabilities(active)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    }

    private fun cached(key: TrackKey): Lookup? {
        val hit = memory.get(key.id)
        val entry = hit ?: read(File(savedDir, key.id)) ?: read(File(cacheDir, key.id)) ?: return null
        if (!entry.usableFor(key.signature, System.currentTimeMillis())) {
            memory.remove(key.id)
            return null
        }
        if (hit == null) memory.put(key.id, entry)
        return entry.lookup
    }

    private suspend fun remember(key: TrackKey, result: Lookup, started: Long): Lookup = cache.withLock {
        currentCoroutineContext().ensureActive()
        // A manual save or clear can finish while a prefetch is in flight.
        if (revision != started) return@withLock cached(key) ?: result
        val entry = CachedLyrics(result, key.signature, System.currentTimeMillis())
        memory.put(key.id, entry)
        try {
            write(File(cacheDir, key.id), entry)
        } catch (_: IOException) {
            return@withLock result // The in-memory copy still works with a full disk.
        }
        result
    }

    private fun read(file: File): CachedLyrics? {
        if (file.length() > MAX_CACHE_BYTES) return null
        return try {
            val text = AtomicFile(file).openRead().bufferedReader().use { it.readText() }
            json.decodeFromString<CachedLyrics>(text)
        } catch (_: IOException) {
            null
        } catch (_: SerializationException) {
            null
        }
    }

    private fun write(file: File, entry: CachedLyrics) {
        val bytes = json.encodeToString(entry).toByteArray()
        if (bytes.size > MAX_CACHE_BYTES) throw IOException("Lyrics are too large to save.")
        val atomic = AtomicFile(file)
        val stream = atomic.startWrite()
        try {
            stream.write(bytes)
            atomic.finishWrite(stream)
        } catch (e: IOException) {
            atomic.failWrite(stream)
            throw e
        }
    }
}
