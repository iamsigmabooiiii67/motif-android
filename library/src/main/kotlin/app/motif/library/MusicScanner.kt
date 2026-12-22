package app.motif.library

import android.Manifest
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import java.io.FileNotFoundException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class MusicScanner(context: Context, private val library: Library) {
    private val app = context.applicationContext
    private val resolver = app.contentResolver
    private val preferences by lazy { app.getSharedPreferences("music_sources", Context.MODE_PRIVATE) }
    private val metadata = ScanMetadata(resolver)
    private val progress = MutableStateFlow<String?>(null)
    val status: StateFlow<String?> = progress.asStateFlow()

    private sealed interface Request {
        data object Refresh : Request
        data class Folder(val uri: Uri) : Request
        data class Files(val uris: List<Uri>) : Request
    }

    private val requests = Channel<Request>(Channel.UNLIMITED)
    private val queued = AtomicBoolean()
    private val lock = Mutex()
    @Volatile private var worker: Job? = null
    private val changes = Channel<Unit>(Channel.CONFLATED)
    private val watching = mutableSetOf<Uri>()
    @Volatile private var selectedFiles = emptySet<Uri>()
    private val changedFiles = ConcurrentHashMap.newKeySet<Uri>()
    private val observer = object : ContentObserver(null) {
        override fun onChange(selfChange: Boolean) {
            changes.trySend(Unit)
        }

        override fun onChange(selfChange: Boolean, uri: Uri?) {
            if (uri != null && uri in selectedFiles) changedFiles.add(uri)
            onChange(selfChange)
        }
    }

    /** The application scope owns both the scan worker and provider subscriptions. */
    @Synchronized
    fun start(scope: CoroutineScope) {
        if (worker?.isActive == true) return
        worker = scope.launch(Dispatchers.IO) {
            launch {
                changes.receiveAsFlow().collectLatest {
                    delay(1_200)
                    refresh()
                }
            }
            try {
                refresh()
                for (request in requests) process(request)
            } finally {
                withContext(NonCancellable) { lock.withLock { stopWatching() } }
            }
        }
    }

    fun refresh() {
        if (queued.compareAndSet(false, true)) requests.trySend(Request.Refresh)
    }

    fun addFolder(uri: Uri) {
        requests.trySend(Request.Folder(uri))
    }

    fun addFiles(uris: List<Uri>) {
        if (uris.isNotEmpty()) requests.trySend(Request.Files(uris))
    }

    /** Returns only after the file has a durable read grant and a library entry. */
    suspend fun readFile(uri: Uri): Track = withContext(Dispatchers.IO) {
        process(Request.Files(listOf(uri))).singleOrNull()
            ?: throw ScanIssue("Couldn't add this song. Choose a readable audio file again.")
    }

    private suspend fun process(request: Request): List<Track> = lock.withLock {
        if (request === Request.Refresh) queued.set(false)
        val report = ScanReport()
        progress.value = if (request is Request.Files) "Reading audio files…" else "Scanning music…"
        try {
            report.attempt("update the music library") {
                if (request is Request.Files) return@attempt importFiles(request.uris, report)
                val folder = (request as? Request.Folder)?.uri
                if (folder != null) {
                    if (!DocumentsContract.isTreeUri(folder)) throw ScanIssue("Choose a music folder again.")
                    persist(folder)
                    remember(setOf(folder.toString()))
                }
                scan(folder, report)
                emptyList<Track>()
            }.orEmpty()
        } finally {
            progress.value = report.message()
        }
    }

    private fun persist(uri: Uri) {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) throw ScanIssue("Choose a file or folder on this device.")
        resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    private fun saved() = preferences.getStringSet("uris", emptySet()).orEmpty()

    private fun remember(uris: Set<String>) {
        val updated = saved() + uris
        if (!preferences.edit().putStringSet("uris", updated).commit()) {
            throw ScanIssue("Couldn't save the music locations. Check free space and try again.")
        }
    }

    private fun grants() = resolver.persistedUriPermissions.filter { it.isReadPermission }.mapTo(hashSetOf()) { it.uri }

    private fun canReadDevice(): Boolean {
        val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
        else Manifest.permission.READ_EXTERNAL_STORAGE
        return app.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    }

    private suspend fun importFiles(uris: List<Uri>, report: ScanReport): List<Track> {
        val previous = library.tracks.first().associateBy { it.id }
        val files = mutableListOf<Track>()
        metadata.begin()
        for (uri in uris.distinct()) {
            currentCoroutineContext().ensureActive()
            report.attempt("read a selected file") {
                if (uri.scheme != ContentResolver.SCHEME_CONTENT) throw ScanIssue("Choose an audio document.")
                val item = resolver.selectedAudio(uri)
                val old = previous[item.track.id]
                val song = metadata.read(item, old, selected = true).copy(
                    sidecar = old?.sidecar,
                    artwork = old?.artwork,
                )
                song.validateMetadata()
                persist(uri)
                files.add(song)
            }
        }
        if (files.isEmpty()) return emptyList()
        // Android can evict older persisted grants when the app reaches its quota.
        val active = grants()
        val readable = files.filter { Uri.parse(it.uri) in active }
        if (readable.size != files.size) report.note("Some file permissions expired. Try adding their folder instead.")
        if (readable.isNotEmpty()) {
            remember(readable.mapTo(hashSetOf()) { it.uri })
            library.upsert(readable)
            if (worker?.isActive == true) {
                selectedFiles = selectedFiles + readable.map { Uri.parse(it.uri) }
                watch(watching + selectedFiles, report)
            }
        }
        return readable
    }

    private suspend fun scan(added: Uri?, report: ScanReport) {
        val readAll = canReadDevice()
        val canQuery = readAll || Build.VERSION.SDK_INT >= 29
        val folders = mutableSetOf<Uri>()
        val picked = mutableMapOf<String, Uri>()
        report.attempt("check saved music locations") {
            val active = grants()
            for (source in saved()) {
                val uri = Uri.parse(source)
                if (uri !in active) {
                    report.note("Access to saved music has expired. Choose the files or folder again.")
                } else if (DocumentsContract.isTreeUri(uri) && uri.pathSegments.size == 2) {
                    folders.add(uri)
                } else {
                    picked[uri.audioId()] = uri
                }
            }
        }
        selectedFiles = picked.values.toSet()
        changedFiles.retainAll(selectedFiles)
        val notifications = folders.toMutableSet()
        notifications.addAll(selectedFiles)
        if (canQuery) notifications.add(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI)
        if (Build.VERSION.SDK_INT >= 29) {
            notifications.add(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY))
        }
        if (watching.isEmpty()) watch(notifications, report)
        val sources = linkedMapOf<String, List<ListedAudio>>()
        if (!readAll && preferences.getBoolean("device", false)) {
            report.note("Allow music access again to update device songs.")
        }
        if (canQuery) report.attempt("scan device audio") {
            val device = resolver.deviceAudio(app.packageName, readAll)
            if (readAll) sources[DEVICE] = device.shared
            if (Build.VERSION.SDK_INT >= 29) sources[OWNED] = device.owned
        }
        for (tree in folders) {
            report.attempt("read a saved folder") {
                val songs = resolver.folderAudio(tree, notifications)
                if (songs.isEmpty() && tree == added) report.note("No supported audio found in this folder.")
                sources[tree.toString()] = songs
            }
        }
        if (watching != notifications) watch(notifications, report)
        // A device change doesn't require querying every separately picked document again.
        val updated = selectedFiles.filter { changedFiles.remove(it) }.mapNotNull { uri ->
            report.attempt("refresh a selected file") { resolver.selectedAudio(uri) }
        }
        if (sources.isEmpty() && updated.isEmpty()) return

        val tracks = enrich(sources.values + listOf(updated), report)
        val active = if (folders.isEmpty() && picked.isEmpty()) emptySet() else grants()
        for ((source, entries) in sources) {
            currentCoroutineContext().ensureActive()
            report.attempt("save scanned music") {
                if (source == DEVICE && !canReadDevice()) throw ScanIssue("Allow music access again to scan device songs.")
                if (source != DEVICE && source != OWNED && Uri.parse(source) !in active) throw SecurityException()
                // Keep each source's URI so Room can switch grants if a song leaves another source.
                val songs = entries.mapNotNull { entry ->
                    val song = tracks[entry.track.id] ?: return@mapNotNull null
                    if (song.uri == entry.track.uri) song else song.copy(uri = entry.track.uri)
                }
                library.reconcile(source, songs)
                if (source == DEVICE) preferences.edit().putBoolean("device", true).apply()
            }
        }
        val individual = picked.mapNotNull { (id, uri) ->
            if (uri in active) tracks[id]?.copy(uri = uri.toString()) else null
        }
        if (individual.isNotEmpty()) report.attempt("save selected songs") { library.upsert(individual) }
    }

    private suspend fun enrich(
        sources: Collection<List<ListedAudio>>,
        report: ScanReport,
    ): Map<String, Track> {
        // A tree grant can supply a lyric sheet for an already indexed MediaStore song.
        val unique = linkedMapOf<String, ListedAudio>()
        for (entries in sources) for (item in entries) {
            val track = item.track
            val first = unique[track.id]
            if (first == null) {
                unique[track.id] = item
            } else if (track.sidecar != null || track.artwork != null) {
                unique[track.id] = first.copy(track = first.track.copy(
                    sidecar = track.sidecar ?: first.track.sidecar,
                    artwork = track.artwork ?: first.track.artwork,
                ))
            }
        }
        metadata.retain(unique.keys)
        if (unique.isEmpty()) return emptyMap()
        val previous = library.tracks.first().associateBy { it.id }
        val tracks = HashMap<String, Track>(unique.size)
        metadata.begin()
        for ((id, item) in unique) {
            currentCoroutineContext().ensureActive()
            val old = previous[id]
            val song = report.attempt("read some audio metadata") { metadata.read(item, old) }
                ?: if (item.indexed || old != null) metadata.fallback(item, old) else continue
            tracks[id] = song
        }
        return tracks
    }

    private suspend fun watch(uris: Set<Uri>, report: ScanReport) {
        if (!uris.containsAll(watching)) stopWatching()
        for (uri in uris - watching) {
            report.attempt("watch a music location for changes") {
                resolver.registerContentObserver(uri, true, observer)
                watching.add(uri)
            }
        }
    }

    private fun stopWatching() {
        if (watching.isEmpty()) return
        resolver.unregisterContentObserver(observer)
        watching.clear()
    }

    private companion object {
        const val DEVICE = "device"
        const val OWNED = "device:owned"
    }
}

private class ScanReport {
    private val notices = linkedSetOf<String>()

    fun note(message: String) {
        notices.add(message)
    }

    fun message(): String? = notices.takeIf { it.isNotEmpty() }?.joinToString(" ")

    suspend fun <T> attempt(task: String, block: suspend () -> T): T? {
        return try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            note(when (error) {
                is ScanIssue -> error.message ?: "Couldn't $task."
                is SecurityException -> "Couldn't $task. Check music access or choose the location again."
                is FileNotFoundException -> "A music file or folder has moved. Choose its new location."
                else -> "Couldn't $task. Check the storage location and try again."
            })
            null
        }
    }
}
