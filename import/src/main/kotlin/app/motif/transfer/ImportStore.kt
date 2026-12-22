package app.motif.transfer

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.util.AtomicFile
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.charset.CharacterCodingException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

private const val READ = Intent.FLAG_GRANT_READ_URI_PERMISSION
private const val MAX_BYTES = 16 * 1024 * 1024

private class DocumentProvider(private val resolver: ContentResolver, private val uri: Uri) : ImportProvider {
    override suspend fun load(): List<IncomingPlaylist> = withContext(Dispatchers.IO) {
        val filename = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: uri.lastPathSegment?.substringAfterLast('/') ?: "Playlist"
        val bytes = ByteArrayOutputStream()
        val buffer = ByteArray(32 * 1024)
        val input = resolver.openInputStream(uri) ?: throw IOException("Can't open $filename.")
        input.use {
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = it.read(buffer)
                if (count < 0) break
                if (count == 0) throw IOException("The file provider stopped responding.")
                require(bytes.size() + count <= MAX_BYTES) { "$filename exceeds 16 MB. Split the export into smaller files." }
                bytes.write(buffer, 0, count)
            }
        }
        val data = bytes.toByteArray()
        val utf16 = data.size >= 2 && ((data[0] == (-1).toByte() && data[1] == (-2).toByte()) ||
            (data[0] == (-2).toByte() && data[1] == (-1).toByte()))
        val text = when {
            utf16 -> data.toString(Charsets.UTF_16)
            filename.endsWith(".m3u", true) -> try {
                data.decodeToString(throwOnInvalidSequence = true)
            } catch (_: CharacterCodingException) {
                data.toString(charset("windows-1252"))
            }
            else -> data.decodeToString()
        }
        PlaylistParser.parse(filename, uri.toString(), text)
    }
}

@Serializable
internal data class SavedPlaylist(val id: Long, val name: String, val total: Int, val unresolved: Int)

@Serializable
internal data class ImportQueue(
    val documents: List<String> = emptyList(),
    val grants: Set<String> = emptySet(),
    val playlists: List<String> = emptyList(),
    val choices: Map<Int, String?> = emptyMap(),
    val saved: List<SavedPlaylist> = emptyList(),
    val position: Int = 1,
) {
    val hasNext get() = documents.size + playlists.size > 1
    val finished get() = documents.isEmpty() && playlists.isEmpty()
}

/** Immutable song lists and a small atomic cursor keep a review edit independent of playlist size. */
internal class ImportStore(context: Context) {
    private val resolver = context.contentResolver
    private val directory = context.noBackupFilesDir.resolve("playlist-import")
    private val cursor = AtomicFile(directory.resolve("queue.json"))
    private val json = Json { ignoreUnknownKeys = true }

    fun restore(): ImportQueue = try {
        json.decodeFromString<ImportQueue>(cursor.readFully().decodeToString())
    } catch (e: FileNotFoundException) {
        if (cursor.baseFile.exists()) throw e
        ImportQueue()
    }

    fun recover(): ImportQueue {
        val state = restore()
        val active = state.playlists.toSet()
        directory.listFiles()?.filter { it.name.startsWith("list-") && it.name !in active }?.forEach { it.delete() }
        return state
    }

    fun begin(uris: List<Uri>): ImportQueue {
        val documents = uris.distinct().filter { it.scheme == ContentResolver.SCHEME_CONTENT }
        require(documents.isNotEmpty()) { "Choose a playlist from the system file picker." }
        val existing = resolver.persistedUriPermissions.filter { it.isReadPermission }.mapTo(hashSetOf()) { it.uri }
        val grants = mutableSetOf<String>()
        try {
            for (uri in documents) {
                if (uri in existing) continue
                try {
                    resolver.takePersistableUriPermission(uri, READ)
                    grants += uri.toString()
                } catch (_: SecurityException) {
                    // Some providers issue transient grants only. Snapshot those while the picker grant is live.
                }
            }
            return checkpoint(ImportQueue(documents = documents.map { it.toString() }, grants = grants))
        } catch (e: Exception) {
            grants.forEach(::release)
            throw e
        }
    }

    suspend fun readDocument(queue: ImportQueue): ImportQueue {
        val uri = Uri.parse(queue.documents.first())
        val lists = DocumentProvider(resolver, uri).load()
        return stage(lists, queue)
    }

    suspend fun stage(lists: List<IncomingPlaylist>, queue: ImportQueue = ImportQueue()): ImportQueue {
        require(lists.isNotEmpty()) { "No playlists found." }
        val names = lists.mapIndexed { index, list ->
            currentCoroutineContext().ensureActive()
            require(list.source.isNotBlank() && list.name.isNotBlank()) { "A playlist name and source are required." }
            val name = "list-${queue.playlists.size + index}.json"
            AtomicFile(directory.resolve(name)).write(json.encodeToString(list))
            name
        }
        val document = queue.documents.firstOrNull()
        val next = checkpoint(queue.copy(
            documents = queue.documents.drop(1),
            grants = if (document != null) queue.grants - document else queue.grants,
            playlists = queue.playlists + names,
        ))
        if (document != null && document in queue.grants) release(document)
        return next
    }

    fun current(queue: ImportQueue): IncomingPlaylist {
        val file = AtomicFile(directory.resolve(queue.playlists.first()))
        return json.decodeFromString(file.readFully().decodeToString())
    }

    fun checkpoint(queue: ImportQueue): ImportQueue {
        if (queue.finished) cursor.delete() else cursor.write(json.encodeToString(queue))
        return queue
    }

    fun advance(queue: ImportQueue, saved: SavedPlaylist? = null): ImportQueue {
        val skipped = queue.documents.firstOrNull()
        if (skipped != null) {
            val next = checkpoint(queue.copy(documents = queue.documents.drop(1), grants = queue.grants - skipped))
            if (skipped in queue.grants) release(skipped)
            return next
        }
        val next = checkpoint(queue.copy(
            playlists = queue.playlists.drop(1),
            choices = emptyMap(),
            saved = if (saved == null) queue.saved else queue.saved + saved,
            position = queue.position + 1,
        ))
        queue.playlists.firstOrNull()?.let { AtomicFile(directory.resolve(it)).delete() }
        return next
    }

    fun discard(queue: ImportQueue?) {
        queue?.grants?.forEach(::release)
        if (directory.exists() && !directory.deleteRecursively()) throw IOException("Couldn't discard the import.")
    }

    private fun release(document: String) {
        try {
            resolver.releasePersistableUriPermission(Uri.parse(document), READ)
        } catch (_: SecurityException) {
            // The document or its grant was already removed.
        }
    }
}

private fun AtomicFile.write(text: String) {
    val out = startWrite()
    try {
        out.write(text.encodeToByteArray())
        finishWrite(out)
    } catch (e: Exception) {
        failWrite(out)
        throw e
    }
}
