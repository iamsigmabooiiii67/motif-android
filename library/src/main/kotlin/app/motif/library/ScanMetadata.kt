package app.motif.library

import android.content.ContentResolver
import android.content.res.AssetFileDescriptor
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.SystemClock
import android.provider.MediaStore
import java.io.FileNotFoundException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

private data class ProbeStamp(val size: Long, val modified: Long, val indexed: Boolean)

/** One reader per scanner, used serially. Room holds the actual fields between passes. */
internal class ScanMetadata(private val resolver: ContentResolver) {
    private val stamps = mutableMapOf<String, ProbeStamp>()
    private val buffer by lazy { ByteArray(RecordingTags.HEADER_BYTES) }
    private var remainingHeaders = 0
    private var remainingDocuments = 0
    private var deadline = 0L

    fun begin() {
        remainingHeaders = 48
        remainingDocuments = 24
        deadline = SystemClock.elapsedRealtime() + 2_000
    }

    fun retain(ids: Set<String>) {
        stamps.keys.retainAll(ids)
    }

    suspend fun read(item: ListedAudio, old: Track?, selected: Boolean = false): Track {
        val track = item.track
        val budget = if (item.indexed) remainingHeaders else remainingDocuments
        if (budget == 0 || (!selected && SystemClock.elapsedRealtime() >= deadline)) return fallback(item, old)
        val stamp = ProbeStamp(track.size, item.modified, item.indexed)
        if (!selected && old != null && stamps[track.id] == stamp) return fallback(item, old)
        val uri = Uri.parse(track.uri)
        // Opening a cloud document can download the entire song even for a short read.
        if (!selected && !item.indexed && uri.authority !in localProviders) return fallback(item, old)
        if (item.indexed) remainingHeaders-- else remainingDocuments--

        val context = currentCoroutineContext()
        context.ensureActive()
        val descriptor = resolver.openAssetFileDescriptor(uri, "r") ?: throw FileNotFoundException()
        val enriched = descriptor.use { file ->
            file.createInputStream().use { input ->
                val header = RecordingTags.read(input, buffer)
                context.ensureActive()
                val details = if (item.indexed || file.length <= 0L) null else file.metadata(track)
                if (!item.indexed && details == null && !header.audioHeader) {
                    throw ScanIssue("A selected file doesn't contain supported audio.")
                }
                (details ?: fallback(item, old)).copy(isrc = header.isrc, gainDb = header.gainDb ?: 0f)
            }
        }
        stamps[track.id] = stamp
        return enriched
    }

    fun fallback(item: ListedAudio, old: Track?): Track {
        val track = item.track
        if (old == null || old.size != track.size) return track
        if (item.indexed) {
            if (old.isrc == null && old.gainDb == 0f) return track
            return track.copy(isrc = old.isrc, gainDb = old.gainDb)
        }
        return track.copy(
            title = old.title,
            artist = old.artist,
            album = old.album,
            genre = old.genre,
            durationMs = old.durationMs,
            isrc = old.isrc,
            gainDb = old.gainDb,
        )
    }

    private fun AssetFileDescriptor.metadata(track: Track): Track? {
        val retriever = MediaMetadataRetriever()
        fun value(key: Int) = retriever.extractMetadata(key).orEmpty().audioTag()
        try {
            retriever.setDataSource(fileDescriptor, startOffset, length)
            if (value(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) == "yes") {
                throw ScanIssue("A selected file contains video. Choose an audio file.")
            }
            if (value(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) != "yes") return null
            return track.copy(
                title = value(MediaMetadataRetriever.METADATA_KEY_TITLE).ifBlank { track.title },
                artist = value(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                    .ifBlank { value(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST) },
                album = value(MediaMetadataRetriever.METADATA_KEY_ALBUM),
                genre = value(MediaMetadataRetriever.METADATA_KEY_GENRE),
                durationMs = value(MediaMetadataRetriever.METADATA_KEY_DURATION).toLongOrNull()
                    ?.takeIf { it in 1L..31_536_000_000L } ?: 0L,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (denied: SecurityException) {
            throw denied
        } catch (_: RuntimeException) {
            // Some valid audio containers aren't understood by the platform retriever.
            return null
        } finally {
            retriever.release()
        }
    }
}

private val localProviders = setOf(
    "com.android.externalstorage.documents",
    "com.android.providers.media.documents",
    "com.android.providers.downloads.documents",
    MediaStore.AUTHORITY,
)
