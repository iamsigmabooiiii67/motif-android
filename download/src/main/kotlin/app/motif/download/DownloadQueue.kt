package app.motif.download

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class DownloadQueue private constructor(private val context: Context) {
    companion object {
        @Volatile private var instance: DownloadQueue? = null

        fun get(context: Context): DownloadQueue = instance ?: synchronized(this) {
            instance ?: DownloadQueue(context.applicationContext).also { instance = it }
        }
    }

    private val store by lazy { QueueStore(context) }
    private val music = MusicFolder(context)
    private val runner = Mutex()
    private val publication = Mutex()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val data = MutableStateFlow<QueueState?>(null)
    val state = data.asStateFlow()
    val notice = MutableStateFlow<String?>(null)

    @Volatile private var accepting: Job? = null

    suspend fun load() = withContext(Dispatchers.IO) { restore() }

    @Synchronized
    private fun restore() {
        if (data.value != null) return
        val stored = store.read()
        val items = stored.items.map { item ->
            if (item.stage == Stage.Saved) return@map item
            if (item.output != null) music.recover(item)?.let { return@map it }
            val file = store.destination(item)
            val bytes = if (file.exists()) file.length() else File("${file.path}.part").length()
            item.copy(
                stage = if (item.active) Stage.Waiting else item.stage, bytes = bytes,
                output = null, digest = null, filename = null,
            )
        }
        val restored = stored.copy(items = items, parallel = stored.parallel.coerceIn(1, MAX_PARALLEL))
        if (stored != restored) store.write(restored)
        store.prune(restored.items)
        data.value = restored
    }

    @Synchronized
    private fun edit(persist: Boolean = true, change: (QueueState) -> QueueState) {
        val old = checkNotNull(data.value)
        val next = change(old)
        if (old == next) return
        if (persist) store.write(next)
        data.value = next
        if (persist) wake.trySend(Unit)
    }

    private fun update(id: String, persist: Boolean = true, change: (DownloadItem) -> DownloadItem) {
        edit(persist) { state -> state.copy(items = state.items.map { if (it.id == id) change(it) else it }) }
    }

    private fun find(id: String) = data.value?.items?.find { it.id == id }

    suspend fun enqueue(source: DownloadSource, authorized: Boolean) = withContext(Dispatchers.IO) {
        if (!authorized) throw DownloadProblem("Confirm you have permission to download this audio.")
        val checked = source.checked()
        edit { state ->
            val old = state.items.find { it.source.url == checked.url && it.source.server == checked.server }
            if (old != null && old.stage != Stage.Saved) throw DownloadProblem("This file is already in the queue.")
            if (old != null && music.exists(old)) throw DownloadProblem("This file is already in Music/Motif.")
            val item = DownloadItem(source = checked, id = UUID.randomUUID().toString())
            state.copy(items = state.items.filterNot { it.id == old?.id } + item)
        }
    }

    suspend fun options(wifiOnly: Boolean? = null, parallel: Int? = null) = withContext(Dispatchers.IO) {
        edit { it.copy(wifiOnly = wifiOnly ?: it.wifiOnly, parallel = parallel?.coerceIn(1, MAX_PARALLEL) ?: it.parallel) }
    }

    suspend fun pause(id: String? = null, message: String? = null) = withContext(Dispatchers.IO) {
        restore()
        edit { state ->
            val items = state.items.map {
                if ((id == null || id == it.id) && (it.stage == Stage.Waiting || it.stage == Stage.Downloading)) {
                    it.copy(stage = Stage.Paused, message = message)
                } else it
            }
            if (items.none { it.remaining }) accepting = null
            state.copy(items = items)
        }
    }

    suspend fun resume(id: String) = withContext(Dispatchers.IO) {
        update(id) {
            if (it.stage == Stage.Paused || it.stage == Stage.Failed) it.copy(stage = Stage.Waiting, message = null) else it
        }
    }

    suspend fun remove(id: String) = withContext(Dispatchers.IO) {
        val item = find(id) ?: return@withContext
        edit { state ->
            state.copy(items = state.items.filterNot {
                it.id == id && (it.stage == Stage.Paused || it.stage == Stage.Failed)
            })
        }
        if (find(id) == null) store.destination(item).parentFile?.deleteRecursively()
    }

    suspend fun saveLyrics(id: String, uri: Uri) = withContext(Dispatchers.IO) {
        restore()
        val text = find(id)?.source?.lyrics ?: throw DownloadProblem("These lyrics are no longer available.")
        context.contentResolver.openOutputStream(uri, "wt")?.bufferedWriter()?.use { it.write(text) }
            ?: throw DownloadProblem("Choose a writable folder for the lyrics.")
        update(id) { it.copy(source = it.source.copy(lyrics = null)) }
    }

    fun needsJob(replace: Boolean) = (replace || accepting?.isActive != true) && data.value?.items?.any { it.remaining } == true

    @Synchronized
    private fun finished(): Boolean {
        if (data.value?.items?.any { it.stage == Stage.Waiting } == true) return false
        // Close admission under the enqueue lock so a late addition always gets a new job.
        accepting = null
        return true
    }

    private fun connected(required: Network?): Boolean {
        // Both blocking bridges use the default route. A matching secondary network alone isn't enough.
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val route = manager.activeNetwork ?: return false
        if (Build.VERSION.SDK_INT >= 34 && required != route) return false
        val caps = manager.getNetworkCapabilities(route) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            (data.value?.wifiOnly != true || caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI))
    }

    /** True asks the OS to reschedule after a network interruption. */
    suspend fun drain(network: () -> Network?): Boolean = withContext(Dispatchers.IO) {
        runner.withLock {
            restore()
            if (!context.canSaveMusic()) {
                pause(message = "Allow storage access, then resume.")
                return@withLock false
            }
            accepting = currentCoroutineContext().job
            try {
                runSlots { connected(network()) }
            } finally {
                accepting = null
            }
        }
    }

    private suspend fun runSlots(online: () -> Boolean): Boolean = coroutineScope {
        val jobs = linkedMapOf<String, Job>()
        while (isActive) {
            jobs.entries.removeAll { it.value.isCompleted }
            if (jobs.isEmpty() && finished()) return@coroutineScope false
            if (!online()) {
                jobs.values.forEach { it.cancel() }
                return@coroutineScope true
            }
            val snapshot = checkNotNull(data.value)
            jobs.values.drop(snapshot.parallel).forEach { it.cancel() }
            val available = (snapshot.parallel - jobs.size).coerceAtLeast(0)
            val pending = snapshot.items.asSequence().filter { it.stage == Stage.Waiting && it.id !in jobs }
            for (item in pending.take(available)) {
                val task = launch { transfer(item, online) }
                jobs[item.id] = task
                task.invokeOnCompletion { wake.trySend(Unit) }
            }
            wake.receive()
        }
        false
    }

    private suspend fun transfer(item: DownloadItem, online: () -> Boolean) {
        val id = item.id
        update(id) { if (it.stage == Stage.Waiting) it.copy(stage = Stage.Downloading) else it }
        if (find(id)?.stage != Stage.Downloading) return
        val job = currentCoroutineContext().job
        var lastNetworkCheck = 0L
        var lastReport = 0L
        var interrupted = false
        fun active(): Boolean {
            if (!job.isActive || interrupted || find(id)?.stage != Stage.Downloading) return false
            val now = SystemClock.elapsedRealtime()
            if (now - lastNetworkCheck >= 250) {
                lastNetworkCheck = now
                interrupted = !online()
            }
            return !interrupted
        }

        val file = store.destination(item)
        var failure: String? = null
        try {
            val audio = prepareAudio(context, item, file, ::active) { done, total ->
                val now = SystemClock.elapsedRealtime()
                if (now - lastReport >= 250 || done == total) {
                    lastReport = now
                    val size = total.coerceAtLeast(0)
                    update(id, persist = size > 0 && find(id)?.total != size) {
                        if (it.stage == Stage.Downloading) it.copy(bytes = done.coerceAtLeast(0), total = size) else it
                    }
                }
            }
            publication.withLock {
                job.ensureActive()
                update(id) { if (it.stage == Stage.Downloading) it.copy(stage = Stage.Saving) else it }
                val current = find(id)?.takeIf { it.stage == Stage.Saving } ?: return@withLock
                val duplicate = data.value?.items?.any {
                    it.stage == Stage.Saved && it.digest == audio.digest && music.exists(it)
                } == true
                if (duplicate) {
                    edit { state -> state.copy(items = state.items.filterNot { it.id == id }) }
                    notice.value = "This audio was already saved in Music/Motif."
                    return@withLock
                }
                val saved = music.publish(current, audio, { pending -> update(id) { pending } }) { job.ensureActive() }
                update(id) { saved }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (job.isActive && !interrupted && (find(id)?.stage == Stage.Saving || online())) {
                failure = when (e) {
                    is DownloadProblem -> e.explanation
                    is SecurityException -> "Check access to the source and your Music folder."
                    is UnknownHostException, is SocketTimeoutException -> "Can't reach the file server. Check your connection."
                    is IOException -> "Transfer failed. Check the file link and free space, then retry."
                    else -> "Couldn't transfer the file. Check the source and retry."
                }
            }
        } finally {
            val current = find(id)
            if (current?.active == true) {
                val saved = music.recover(current)
                update(id) {
                    if (!it.active) it else saved ?: it.copy(
                        stage = if (failure == null) Stage.Waiting else Stage.Failed, message = failure,
                        output = null, digest = null, filename = null,
                    )
                }
            }
            val stage = find(id)?.stage
            if (stage == null || stage == Stage.Saved) file.parentFile?.deleteRecursively()
            else File(file.parentFile, "tagged.${item.source.extension}").delete()
        }
    }
}
