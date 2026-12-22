package app.motif.library

import android.content.ContentResolver
import android.content.ContentUris
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.MediaStore
import android.provider.MediaStore.Audio.Media as Audio
import java.io.FileNotFoundException
import java.io.IOException
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine

internal class ScanIssue(message: String) : IOException(message)

internal data class ListedAudio(val track: Track, val modified: Long, val indexed: Boolean = false)

internal data class DeviceAudio(val shared: List<ListedAudio>, val owned: List<ListedAudio>)

private const val STORAGE = "com.android.externalstorage.documents"
private val extensions = setOf("mp3", "aac", "m4a", "flac", "ogg", "oga", "opus", "wav", "wave")
private val audioTypes = setOf(
    "audio/mpeg", "audio/mp3", "audio/x-mp3", "audio/mpeg3", "audio/x-mpeg",
    "audio/aac", "audio/aacp", "audio/x-aac", "audio/aac-adts", "audio/mp4a-latm",
    "audio/mp4", "audio/x-mp4", "audio/m4a", "audio/x-m4a", "audio/flac", "audio/x-flac",
    "audio/ogg", "audio/x-ogg", "application/ogg", "audio/vorbis", "audio/opus", "audio/x-opus", "audio/x-opus+ogg",
    "audio/wav", "audio/wave", "audio/x-wav", "audio/vnd.wave",
)

private fun isAudio(name: String, mime: String): Boolean {
    if (name.isBlank() || name.startsWith('.')) return false
    val ext = name.substringAfterLast('.', "").lowercase()
    val type = mime.substringBefore(';').trim().lowercase()
    if (ext.isEmpty()) return type in audioTypes
    return ext in extensions && (type in audioTypes || type.isEmpty() ||
        type == "application/octet-stream" || type == "audio/*")
}

// The external storage provider and MediaStore describe the same local file with different URIs.
// Keep the playable URI separate so either grant can supply it without a per-file provider call.
private fun storageId(volume: String, path: String): String {
    val key = if (volume == "external_primary") "primary" else volume.lowercase()
    return "storage:$key:${path.trimStart('/')}"
}

internal fun Uri.audioId(documentId: String = lastPathSegment.orEmpty()): String = when {
    authority == STORAGE && ':' in documentId -> storageId(documentId.substringBefore(':'), documentId.substringAfter(':'))
    documentId.isBlank() || authority == MediaStore.AUTHORITY -> toString()
    else -> DocumentsContract.buildDocumentUri(requireNotNull(authority), documentId).toString()
}

private class Columns(val cursor: Cursor) {
    private val indices = cursor.columnNames.withIndex().associate { it.value to it.index }

    fun text(column: String): String = indices[column]?.let(cursor::getString).orEmpty()

    fun number(column: String): Long? = indices[column]?.takeUnless(cursor::isNull)?.let(cursor::getLong)
}

private suspend fun <T> ContentResolver.rows(
    uri: Uri,
    projection: Array<String>?,
    selection: String? = null,
    args: Array<String>? = null,
    sort: String? = null,
    read: Columns.(CoroutineContext) -> T,
): T = suspendCancellableCoroutine { continuation ->
    val signal = CancellationSignal()
    continuation.invokeOnCancellation { signal.cancel() }
    continuation.resumeWith(runCatching {
        val cursor = query(uri, projection, selection, args, sort, signal)
            ?: throw ScanIssue("The storage provider didn't respond. Try scanning again.")
        cursor.use {
            val result = Columns(cursor).read(continuation.context)
            val extras = cursor.extras
            if (extras.getBoolean(DocumentsContract.EXTRA_LOADING)) {
                throw ScanIssue("The folder is still loading. Try scanning again in a moment.")
            }
            if (!extras.getString(DocumentsContract.EXTRA_ERROR).isNullOrBlank()) {
                throw ScanIssue("The storage provider couldn't finish listing files. Try scanning again.")
            }
            result
        }
    })
}

private val invalidTagText = Regex("[\\p{Cc}\\p{Cs}]")

internal fun String.audioTag(): String {
    val text = take(1024).trim()
    if (text.equals(MediaStore.UNKNOWN_STRING, true)) return ""
    return if (text.any { it.isISOControl() || it.isSurrogate() }) invalidTagText.replace(text, " ").trim() else text
}

@Suppress("DEPRECATION") // DATA is the only folder information available before Android 10.
internal suspend fun ContentResolver.deviceAudio(packageName: String, readAll: Boolean): DeviceAudio {
    val projection = mutableListOf(
        Audio._ID, Audio.DISPLAY_NAME, Audio.MIME_TYPE, Audio.IS_MUSIC, Audio.TITLE, Audio.ARTIST,
        Audio.ALBUM, Audio.ALBUM_ID, Audio.DURATION, Audio.SIZE, Audio.DATE_ADDED, Audio.DATE_MODIFIED,
    )
    val exclusions = mutableListOf(Audio.IS_ALARM, Audio.IS_NOTIFICATION, Audio.IS_RINGTONE, Audio.IS_PODCAST)
    if (Build.VERSION.SDK_INT >= 29) {
        projection.addAll(listOf(Audio.RELATIVE_PATH, Audio.VOLUME_NAME, Audio.OWNER_PACKAGE_NAME))
        exclusions.addAll(listOf(Audio.IS_PENDING, Audio.IS_AUDIOBOOK))
    } else {
        projection.add(Audio.DATA)
    }
    if (Build.VERSION.SDK_INT >= 30) {
        projection.add(Audio.GENRE)
        exclusions.addAll(listOf(Audio.IS_TRASHED, Audio.IS_DRM))
    }
    if (Build.VERSION.SDK_INT >= 31) exclusions.add(Audio.IS_RECORDING)
    val selection = exclusions.joinToString(" AND ") { "($it IS NULL OR $it = 0)" } +
        if (!readAll && Build.VERSION.SDK_INT >= 29) " AND ${Audio.OWNER_PACKAGE_NAME} = ?" else ""
    val args = if (readAll) null else arrayOf(packageName)
    val collection = Audio.EXTERNAL_CONTENT_URI
    val artwork = Uri.parse("content://media/external/audio/albumart")
    return rows(collection, projection.toTypedArray(), selection, args, "${Audio.DATE_MODIFIED} DESC") { context ->
        cursor.getColumnIndexOrThrow(Audio._ID)
        cursor.getColumnIndexOrThrow(Audio.DISPLAY_NAME)
        cursor.getColumnIndexOrThrow(Audio.SIZE)
        val owned = mutableListOf<ListedAudio>()
        val shared = mutableListOf<ListedAudio>()
        while (cursor.moveToNext()) {
            context.ensureActive()
            val name = text(Audio.DISPLAY_NAME)
            val size = number(Audio.SIZE) ?: 0L
            if (size <= 0L || !isAudio(name, text(Audio.MIME_TYPE))) continue
            val uri = ContentUris.withAppendedId(collection, number(Audio._ID) ?: throw IOException()).toString()
            val folder: String
            val volume: String
            if (Build.VERSION.SDK_INT >= 29) {
                folder = text(Audio.RELATIVE_PATH).trim('/')
                volume = text(Audio.VOLUME_NAME)
            } else {
                val parent = text(Audio.DATA).substringBeforeLast('/', "")
                val parts = parent.removePrefix("/storage/").split('/', limit = 3)
                volume = if (parts.first() == "emulated") "primary" else parts.first()
                folder = if (volume == "primary") parts.getOrNull(2).orEmpty() else parts.drop(1).joinToString("/")
            }
            // Some download providers don't set IS_MUSIC when inserting a new song.
            val root = folder.substringBefore('/').lowercase()
            if (number(Audio.IS_MUSIC) != 1L && root !in musicRoots) continue
            if (root in excludedRoots || folder.startsWith('.') || "/." in folder) continue
            val albumId = number(Audio.ALBUM_ID)?.takeIf { it > 0L }
            val track = Track(
                id = if (volume.isBlank()) uri else storageId(volume, "$folder/$name"),
                uri = uri,
                title = text(Audio.TITLE).audioTag().ifEmpty { name.substringBeforeLast('.').audioTag().ifBlank { name } },
                artist = text(Audio.ARTIST).audioTag(),
                album = text(Audio.ALBUM).audioTag(),
                durationMs = number(Audio.DURATION)?.takeIf { it in 1L..31_536_000_000L } ?: 0L,
                artwork = albumId?.let { ContentUris.withAppendedId(artwork, it).toString() },
                genre = if (Build.VERSION.SDK_INT >= 30) text(Audio.GENRE).audioTag() else "",
                folder = folder,
                addedAt = (number(Audio.DATE_ADDED)?.takeIf { it in 1L..253_402_300_799L } ?: 0L) * 1000L,
                size = size,
            )
            val isOwned = Build.VERSION.SDK_INT >= 29 && text(Audio.OWNER_PACKAGE_NAME) == packageName
            val output = if (isOwned || !readAll) owned else shared
            output.add(ListedAudio(track, (number(Audio.DATE_MODIFIED) ?: 0L) * 1000L, indexed = true))
        }
        DeviceAudio(shared, owned)
    }
}

private val musicRoots = setOf("music", "download", "downloads")
private val excludedRoots = setOf("alarms", "ringtones", "notifications", "recordings", "podcasts", "audiobooks")
private val covers = listOf("cover.jpg", "folder.jpg", "cover.png", "folder.png", "front.jpg", "cover.webp")
private val documentProjection = arrayOf(
    Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
    Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS,
)

private data class DocumentInfo(
    val id: String,
    val name: String,
    val mime: String,
    val size: Long?,
    val modified: Long,
    val flags: Int,
) {
    val isDirectory get() = mime == Document.MIME_TYPE_DIR
    val readable get() = flags and Document.FLAG_VIRTUAL_DOCUMENT == 0 &&
        (Build.VERSION.SDK_INT < 29 || flags and Document.FLAG_PARTIAL == 0)

    fun audio(uri: Uri, folder: String, sidecar: String? = null, cover: String? = null): ListedAudio {
        val local = uri.authority == STORAGE && ':' in id
        return ListedAudio(
            Track(
                id = uri.audioId(id),
                uri = uri.toString(),
                title = name.substringBeforeLast('.').audioTag().ifBlank { name },
                folder = if (local) id.substringAfter(':').substringBeforeLast('/', "") else folder,
                addedAt = System.currentTimeMillis(),
                size = size?.coerceAtLeast(0L) ?: 0L,
                sidecar = sidecar,
                artwork = cover,
            ),
            modified,
        )
    }
}

private fun Columns.document() = DocumentInfo(
    text(Document.COLUMN_DOCUMENT_ID), text(Document.COLUMN_DISPLAY_NAME), text(Document.COLUMN_MIME_TYPE),
    number(Document.COLUMN_SIZE), number(Document.COLUMN_LAST_MODIFIED) ?: 0L,
    number(Document.COLUMN_FLAGS)?.toInt() ?: 0,
)

private suspend fun ContentResolver.document(uri: Uri) = rows(uri, null) {
    if (!cursor.moveToFirst()) throw FileNotFoundException()
    document()
}

internal suspend fun ContentResolver.selectedAudio(uri: Uri): ListedAudio {
    val info = document(uri)
    if (!info.readable || info.isDirectory || info.size == 0L ||
        !isAudio(info.name, info.mime.ifBlank { getType(uri).orEmpty() })
    ) {
        throw ScanIssue("Choose a readable MP3, AAC, M4A, FLAC, Ogg, Opus or WAV file.")
    }
    return info.audio(uri, "")
}

internal suspend fun ContentResolver.folderAudio(tree: Uri, notifications: MutableSet<Uri>): List<ListedAudio> {
    val rootId = DocumentsContract.getTreeDocumentId(tree)
    val root = document(DocumentsContract.buildDocumentUriUsingTree(tree, rootId))
    if (!root.isDirectory) throw ScanIssue("Choose the music folder again.")
    val context = currentCoroutineContext()
    val pending = ArrayDeque<Pair<String, String>>()
    pending.add(rootId to root.name)
    val visited = mutableSetOf<String>()
    val result = mutableListOf<ListedAudio>()
    while (pending.isNotEmpty()) {
        context.ensureActive()
        val (id, folder) = pending.removeLast()
        if (!visited.add(id)) continue
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id)
        // DocumentFile.listFiles() needs extra provider round trips for every name, MIME type and size.
        val docs = rows(children, documentProjection) { job ->
            // Providers can notify a canonical /document/.../children URI outside the tree URI.
            if (notifications.size < 64) {
                cursor.notificationUri?.takeIf { it.authority == tree.authority }?.let(notifications::add)
            }
            buildList<DocumentInfo> {
                while (cursor.moveToNext()) {
                    job.ensureActive()
                    val info = document()
                    if (info.id.isEmpty() || info.name.isEmpty()) throw IOException("Incomplete directory record")
                    if (info.name == ".nomedia") {
                        clear()
                        break
                    }
                    if (!info.name.startsWith('.') && info.readable) add(info)
                }
            }
        }
        fun uri(doc: DocumentInfo) = DocumentsContract.buildDocumentUriUsingTree(tree, doc.id)
        val extras = mutableMapOf<String, String?>()
        for (doc in docs) {
            if (doc.isDirectory) {
                pending.add(doc.id to "$folder/${doc.name}")
                continue
            }
            val name = doc.name.lowercase()
            if ((name.endsWith(".lrc") || name in covers) && doc.size != 0L) {
                extras[name] = if (name in extras) null else uri(doc).toString()
            }
        }
        val cover = covers.firstNotNullOfOrNull { extras[it] }
        for (doc in docs) {
            context.ensureActive()
            if (doc.isDirectory || doc.size == 0L || !isAudio(doc.name, doc.mime)) continue
            val lyrics = extras[doc.name.substringBeforeLast('.').lowercase() + ".lrc"]
            result.add(doc.audio(uri(doc), folder, lyrics, cover))
        }
    }
    return result
}
