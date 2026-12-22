package app.motif.transfer

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.motif.library.Entry
import app.motif.library.Library
import app.motif.library.Track
import java.io.FileNotFoundException
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException

internal sealed interface ImportUi {
    data object Sources : ImportUi
    data class Working(val label: String, val progress: Float? = null) : ImportUi
    data class Reviewing(val review: ImportReview, val recording: Boolean = false) : ImportUi
    data class Failed(val message: String, val canSkip: Boolean) : ImportUi
    data class Finished(val saved: List<SavedPlaylist>) : ImportUi
}

internal data class ImportReview(
    val playlist: IncomingPlaylist,
    val queue: ImportQueue,
    val matcher: TrackMatcher,
    val matches: List<Match>,
    val existingName: String?,
    val previous: Map<Int, String>,
) {
    fun selected(index: Int): Track? = when {
        index in queue.choices -> matcher.track(queue.choices[index])
        index in previous -> matcher.track(previous[index])
        else -> matches[index].automatic
    }

    val unresolved = playlist.entries.indices.filter { selected(it) == null }
}

internal class ImportViewModel(context: Context, private val library: Library) : ViewModel() {
    private val store by lazy { ImportStore(context.applicationContext) }
    private val ui = MutableStateFlow<ImportUi>(ImportUi.Working("Checking for unfinished imports"))
    val state = ui.asStateFlow()

    private var job: Job? = null
    private var current: ImportQueue? = null
    private var index: TrackMatcher? = null

    init {
        resume()
    }

    fun resume() = work(ImportUi.Working("Reading import")) {
        index = null
        prepare(store.recover())
    }

    fun files(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            // Android can deliver a picker result while a recreated screen is still restoring its queue.
            job?.join()
            if (ui.value is ImportUi.Sources) {
                work(ImportUi.Working("Opening files")) { prepare(store.begin(uris)) }
            }
        }
    }

    fun paste(name: String, songs: String) {
        if (ui.value !is ImportUi.Sources) return
        work(ImportUi.Working("Reading songs")) { prepare(store.stage(listOf(PlaylistParser.paste(name, songs)))) }
    }

    fun connected(playlist: IncomingPlaylist) {
        if (ui.value !is ImportUi.Sources) return
        work(ImportUi.Working("Preparing ${playlist.name}")) { prepare(store.stage(listOf(playlist))) }
    }

    fun select(position: Int, track: Track?) {
        val review = (ui.value as? ImportUi.Reviewing)?.review ?: return
        work(ImportUi.Reviewing(review, recording = true)) {
            val queue = store.checkpoint(review.queue.copy(choices = review.queue.choices + (position to track?.id)))
            current = queue
            ui.value = ImportUi.Reviewing(review.copy(queue = queue))
        }
    }

    fun save(all: Boolean) {
        val review = (ui.value as? ImportUi.Reviewing)?.review ?: return
        work(ImportUi.Working("Saving ${review.playlist.name}")) { prepare(persist(review), all) }
    }

    fun skip() = work(ImportUi.Working("Skipping item")) { prepare(store.advance(requireNotNull(current))) }

    fun discard() = work(ImportUi.Working("Clearing import")) {
        val receipts = current?.saved.orEmpty()
        store.discard(current)
        finish(receipts)
    }

    fun importMore() {
        if (ui.value is ImportUi.Finished) ui.value = ImportUi.Sources
    }

    private fun work(start: ImportUi, action: suspend () -> Unit) {
        if (job?.isActive == true) return
        ui.value = start
        job = viewModelScope.launch(Dispatchers.IO) {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                val message = when (e) {
                    is FileNotFoundException, is SecurityException -> "Can't read this file. Check access or choose it again."
                    is SerializationException -> "The staged import is unreadable. Discard it and choose the file again."
                    is IllegalArgumentException -> e.message ?: "Check the playlist format and try again."
                    is IOException -> "Couldn't read or write the import. Check file access and available space."
                    else -> "Couldn't finish this import. Retry or discard the remaining items."
                }
                ui.value = ImportUi.Failed(message, current?.hasNext == true)
            }
        }
    }

    private suspend fun prepare(initial: ImportQueue, saveAll: Boolean = false) {
        var queue = initial
        current = queue
        val remaining = queue.documents.size
        while (queue.documents.isNotEmpty()) {
            val done = remaining - queue.documents.size
            val progress = if (remaining > 1) done.toFloat() / remaining else null
            ui.value = ImportUi.Working("Reading file ${done + 1} of $remaining", progress)
            queue = store.readDocument(queue)
            current = queue
        }
        while (!queue.finished) {
            val review = review(queue)
            if (!saveAll) {
                ui.value = ImportUi.Reviewing(review)
                return
            }
            queue = persist(review)
            current = queue
        }
        finish(queue.saved)
    }

    private suspend fun review(queue: ImportQueue): ImportReview {
        val playlist = store.current(queue)
        val existing = library.playlists.first().find { it.source == playlist.source }
        val entries = existing?.let { library.entries(it.id).first() }.orEmpty()
        return withContext(Dispatchers.Default) {
            val matcher = index ?: run {
                ui.value = ImportUi.Working("Indexing your music")
                TrackMatcher(library.tracks.first()).also { index = it }
            }
            val size = playlist.entries.size
            val matches = playlist.entries.mapIndexed { i, item ->
                if (i % 64 == 0) {
                    currentCoroutineContext().ensureActive()
                    ui.value = ImportUi.Working("Matching ${playlist.name} · ${i + 1} of $size", (i + 1f) / size)
                }
                matcher.match(item)
            }
            val previous = priorMatches(playlist.entries, entries, matcher)
            ImportReview(playlist, queue, matcher, matches, existing?.name, previous)
        }
    }

    private suspend fun persist(review: ImportReview): ImportQueue {
        val playlist = review.playlist
        ui.value = ImportUi.Working("Saving ${playlist.name}")
        val entries = playlist.entries.mapIndexed { i, item -> item.forLibrary(review.selected(i)) }
        // Commit to Room first. If the process stops before advancing, the same source upserts in place.
        val id = library.savePlaylist(playlist.name, playlist.source, entries)
        val receipt = SavedPlaylist(id, playlist.name, entries.size, review.unresolved.size)
        return store.advance(review.queue, receipt)
    }

    private fun finish(receipts: List<SavedPlaylist>) {
        current = null
        index = null
        ui.value = if (receipts.isEmpty()) ImportUi.Sources else ImportUi.Finished(receipts)
    }
}

// Consume one old match per occurrence. Reordering or repeating a song preserves manual selections.
internal fun priorMatches(incoming: List<Entry>, saved: List<Entry>, matcher: TrackMatcher): Map<Int, String> {
    if (saved.isEmpty()) return emptyMap()
    val previous = mutableMapOf<Entry, ArrayDeque<Entry>>()
    fun identity(entry: Entry) = entry.forLibrary(null).copy(artwork = null)
    for (entry in saved) previous.getOrPut(identity(entry)) { ArrayDeque() }.add(entry)
    return buildMap {
        incoming.forEachIndexed { position, entry ->
            val prior = previous[identity(entry)]?.removeFirstOrNull()
            matcher.track(prior?.trackId)?.let { put(position, it.id) }
        }
    }
}
