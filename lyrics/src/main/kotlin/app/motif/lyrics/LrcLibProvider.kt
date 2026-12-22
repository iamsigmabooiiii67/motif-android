package app.motif.lyrics

import app.motif.library.Track
import java.io.IOException
import java.io.InterruptedIOException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt
import kotlin.random.Random
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import retrofit2.http.GET
import retrofit2.http.Query

private const val CLIENT = "Motif/0.1.0 (https://github.com/iamsigmabooiiii67/motif-android)"

private interface LrcLibApi {
    @GET("api/get")
    suspend fun exact(
        @Query("track_name") title: String,
        @Query("artist_name") artist: String,
        @Query("album_name") album: String?,
        @Query("duration") seconds: Int,
    ): Response<LrcRecord>

    @GET("api/search")
    suspend fun search(
        @Query("q") query: String? = null,
        @Query("track_name") title: String? = null,
        @Query("artist_name") artist: String? = null,
    ): Response<List<LrcRecord>>
}

internal class LrcLibProvider : LyricsProvider {
    private val requests = Mutex()
    private var nextRequestMs = 0L
    private val client = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .callTimeout(9, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .addInterceptor { chain ->
            val request = chain.request().newBuilder()
                .header("User-Agent", CLIENT)
                .header("Accept", "application/json")
                .build()
            val response = chain.proceed(request)
            if (response.isSuccessful && response.body.contentType()?.subtype != "json") {
                response.close()
                throw IOException("Unexpected LRCLIB response.")
            }
            response
        }.build()
    private val api = Retrofit.Builder()
        .baseUrl("https://lrclib.net/")
        .client(client)
        .addConverterFactory(Json {
            ignoreUnknownKeys = true
            coerceInputValues = true
        }.asConverterFactory("application/json".toMediaType()))
        .build().create(LrcLibApi::class.java)

    override suspend fun lookup(track: Track): Lookup {
        val title = track.title.trim().ifEmpty { return Lookup() }
        val artist = track.knownArtist()
        val seconds = (track.durationMs / 1_000.0).roundToInt()
        val exact = if (artist != null && seconds in 1..3_600) {
            request { api.exact(title, artist, track.album.trim().ifEmpty { null }, seconds) }
        } else null
        val first = matchLyrics(track, listOfNotNull(exact))
        if (first.sheet != null) return first
        val more = try {
            request { api.search(title = title, artist = artist) }.orEmpty()
        } catch (e: IOException) {
            return first.copy(error = e.message)
        }
        currentCoroutineContext().ensureActive()
        return matchLyrics(track, listOfNotNull(exact) + more)
    }

    override suspend fun search(query: String): List<Sheet> {
        val text = query.trim().ifEmpty { return emptyList() }
        val results = request { api.search(query = text) }.orEmpty()
        return results.mapNotNull {
            currentCoroutineContext().ensureActive()
            it.sheet()
        }.distinct()
    }

    // All callers share LRCLIB's cooldown, even when a prefetch is cancelled or a
    // Retry-After is too long to keep a foreground request waiting.
    private suspend fun <T : Any> request(call: suspend () -> Response<T>): T? = requests.withLock {
        for (attempt in 0..1) {
            val wait = nextRequestMs - nowMs()
            if (wait > 4_000) throw IOException("LRCLIB is busy. Try again in ${wait / 1_000 + 1} seconds.")
            if (wait > 0) delay(wait)
            currentCoroutineContext().ensureActive()
            val response = try {
                call()
            } catch (e: SerializationException) {
                throw IOException("Could not read the lyrics from LRCLIB.", e)
            } catch (e: UnknownHostException) {
                throw IOException("Can't reach LRCLIB. Check your connection.", e)
            } catch (e: IOException) {
                currentCoroutineContext().ensureActive()
                if (attempt == 0) continue
                val reason = if (e is InterruptedIOException) "LRCLIB timed out." else "Could not reach LRCLIB."
                throw IOException("$reason Try again.", e)
            } finally {
                nextRequestMs = nowMs() + 300
            }
            if (response.isSuccessful) {
                return@withLock response.body() ?: throw IOException("LRCLIB returned an empty response.")
            }
            response.errorBody()?.close()
            val status = response.code()
            if (status == 404) return@withLock null
            if (status != 408 && status != 429 && status !in 500..599) {
                throw IOException("LRCLIB couldn't process this search ($status).")
            }
            val seconds = response.headers()["Retry-After"]?.toLongOrNull()?.coerceIn(0, Int.MAX_VALUE.toLong())
                ?: if (status == 429) 3L else 1L
            nextRequestMs = nowMs() + maxOf(300L, seconds * 1_000L) + Random.nextLong(50, 300)
        }
        throw IOException("LRCLIB is busy. Try again later.")
    }

    private fun nowMs(): Long = System.nanoTime() / 1_000_000L
}
