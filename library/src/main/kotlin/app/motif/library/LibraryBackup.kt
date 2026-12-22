package app.motif.library

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.util.JsonReader
import android.util.JsonToken
import androidx.room.withTransaction
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

private const val FORMAT = "app.motif.library"
private const val VERSION = 1
private const val MAX_BYTES = 64 * 1024 * 1024
private const val MAX_ENTRIES = 250_000

internal class LibraryBackup(private val context: Context, private val db: LibraryDatabase) {
    private val dao = db.libraryDao()
    private fun sections(providers: DocumentProviders? = null) = listOf(
        Section("tracks", 100_000, TrackRow.serializer(), dao::exportTracks, dao::insertTracks) {
            require(it.edits in 0..ALL_EDITS)
            it.track.validateMetadata()
            providers?.check(it.track.uri)
            providers?.check(it.track.sidecar)
            providers?.check(it.track.artwork)
        },
        Section("sources", 250_000, TrackSource.serializer(), dao::exportSources, dao::restoreSources) {
            it.validateMetadata()
            providers?.check(it.uri)
        },
        Section("playlists", 10_000, Playlist.serializer(), dao::exportPlaylists, dao::restorePlaylists) {
            // Keep room for subsequent AUTOINCREMENT inserts, even with an untrusted backup.
            require(it.id in 1L..9_007_199_254_740_991L)
            it.validateMetadata()
        },
        Section("entries", MAX_ENTRIES, PlaylistEntry.serializer(), dao::exportEntries, dao::insertEntries) {
            require(it.playlistId > 0 && it.position in 0 until MAX_ENTRIES)
            it.entry.validateMetadata()
            providers?.check(it.entry.artwork)
        },
    )

    suspend fun write(uri: Uri) = staged(uri) { file ->
        file.outputStream().buffered().use { out ->
            var bytes = 0
            fun emit(text: String) {
                val block = text.toByteArray()
                bytes += block.size
                require(bytes <= MAX_BYTES) { "Library backup exceeds 64 MiB." }
                out.write(block)
            }
            db.withTransaction {
                emit("""{"format":"$FORMAT","version":$VERSION""")
                for (section in sections()) section.write(::emit)
                emit("}")
            }
        }
        // Only truncate the destination after a complete, consistent snapshot exists locally.
        currentCoroutineContext().ensureActive()
        val output = context.contentResolver.openOutputStream(uri, "wt")
            ?: throw IOException("Couldn't open backup for writing.")
        output.use { to -> file.inputStream().use { from -> transfer(from, to) } }
    }

    suspend fun read(uri: Uri) = staged(uri) { file ->
        val input = context.contentResolver.openInputStream(uri)
            ?: throw IOException("Couldn't open backup for reading.")
        input.use { from -> file.outputStream().use { to -> transfer(from, to, BackupLimit()) } }
        val reader = InputStreamReader(file.inputStream(), Charsets.UTF_8.newDecoder())
        JsonReader(reader).use { json ->
            json.beginObject()
            require(json.nextName() == "format" && json.nextString() == FORMAT)
            require(json.nextName() == "version" && json.peek() == JsonToken.NUMBER && json.nextString() == VERSION.toString())
            db.withTransaction {
                dao.deletePlaylists()
                dao.deleteTracks()
                // Strict inserts enforce unique IDs, unique import keys and foreign keys.
                for (section in sections(DocumentProviders(context))) section.read(json)
                json.endObject()
                require(json.peek() == JsonToken.END_DOCUMENT)
                require(!dao.hasEntryGaps() && !dao.hasInconsistentSources())
                currentCoroutineContext().ensureActive()
            }
        }
    }

    private suspend fun staged(uri: Uri, action: suspend (File) -> Unit) = withContext(Dispatchers.IO) {
        requireDocument(uri.toString())
        val file = File.createTempFile("library-", ".json", context.cacheDir)
        try {
            action(file)
        } finally {
            file.delete()
        }
    }

    private suspend fun transfer(input: InputStream, output: OutputStream, limit: BackupLimit? = null) {
        val buffer = ByteArray(32 * 1024)
        while (true) {
            currentCoroutineContext().ensureActive()
            val n = input.read(buffer)
            if (n == -1) return
            if (n == 0) throw IOException("Document provider stopped responding.")
            limit?.accept(buffer, n)
            output.write(buffer, 0, n)
        }
    }
}

// A document-shaped path alone doesn't establish that the authority is a SAF provider.
private class DocumentProviders(private val context: Context) {
    private val known = hashSetOf("media")

    fun check(value: String?) {
        if (value == null || !value.startsWith("content://")) return
        val uri = Uri.parse(value)
        if (known.add(requireNotNull(uri.authority))) {
            require(DocumentsContract.isDocumentUri(context, uri)) { "Unknown document provider." }
        }
    }
}

/** Bound escaped strings before JsonReader can allocate them. Quotes may straddle read buffers. */
internal class BackupLimit {
    private var bytes = 0
    private var span = 0
    private var escaped = false

    fun accept(buffer: ByteArray, count: Int) {
        bytes += count
        require(bytes <= MAX_BYTES) { "Backup exceeds 64 MiB." }
        for (i in 0 until count) {
            val c = buffer[i].toInt()
            if (c == '"'.code && !escaped) span = 0 else require(++span <= MAX_FIELD * 6)
            escaped = c == '\\'.code && !escaped
        }
    }
}

private class Section<T : Any>(
    private val name: String,
    private val limit: Int,
    private val serializer: KSerializer<T>,
    private val fetch: suspend (Int, Int) -> List<T>,
    private val insert: suspend (List<T>) -> Unit,
    private val validate: (T) -> Unit,
) {
    suspend fun write(emit: (String) -> Unit) {
        emit(",\"$name\":[")
        var count = 0
        do {
            val rows = fetch(BATCH_SIZE, count)
            require(count + rows.size <= limit) { "Too many $name to back up." }
            for (row in rows) {
                currentCoroutineContext().ensureActive()
                validate(row)
                if (count++ > 0) emit(",")
                emit(Json.encodeToString(serializer, row))
            }
        } while (rows.size == BATCH_SIZE)
        emit("]")
    }

    suspend fun read(reader: JsonReader) {
        require(reader.nextName() == name) { "Expected $name in backup." }
        reader.beginArray()
        val rows = ArrayList<T>(BATCH_SIZE)
        var count = 0
        while (reader.hasNext()) {
            currentCoroutineContext().ensureActive()
            require(++count <= limit) { "Too many $name in backup." }
            val row = Json.decodeFromJsonElement(serializer, reader.record(serializer.descriptor))
            validate(row)
            rows.add(row)
            if (rows.size == BATCH_SIZE) {
                insert(rows)
                rows.clear()
            }
        }
        reader.endArray()
        if (rows.isNotEmpty()) insert(rows)
    }
}

// Only descend into objects in the generated schema. Reject duplicate keys and quoted numbers.
@OptIn(ExperimentalSerializationApi::class)
private fun JsonReader.record(schema: SerialDescriptor): JsonObject {
    val values = mutableMapOf<String, JsonElement>()
    beginObject()
    while (hasNext()) {
        val key = nextName()
        val index = schema.getElementIndex(key)
        require(index >= 0 && key !in values)
        val field = schema.getElementDescriptor(index)
        val token = peek()
        values[key] = when {
            token == JsonToken.NULL && field.isNullable -> {
                nextNull()
                JsonNull
            }
            field.kind == StructureKind.CLASS -> record(field)
            field.kind == PrimitiveKind.STRING && token == JsonToken.STRING ->
                JsonPrimitive(nextString().also { require(it.length <= MAX_FIELD) })
            field.kind == PrimitiveKind.BOOLEAN && token == JsonToken.BOOLEAN -> JsonPrimitive(nextBoolean())
            field.kind == PrimitiveKind.FLOAT && token == JsonToken.NUMBER -> JsonPrimitive(nextString().toFloat())
            (field.kind == PrimitiveKind.INT || field.kind == PrimitiveKind.LONG) && token == JsonToken.NUMBER ->
                JsonPrimitive(nextString().toLong())
            else -> throw IllegalArgumentException("Unexpected backup field type.")
        }
    }
    endObject()
    return JsonObject(values)
}
