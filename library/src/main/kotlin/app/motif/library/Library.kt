package app.motif.library

import android.content.Context
import android.net.Uri
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.room.Room
import androidx.room.withTransaction
import java.text.Normalizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn

// Below the 999-parameter limit on older framework SQLite versions.
internal const val BATCH_SIZE = 400
private const val INDIVIDUAL_FILES = ""
private val word = Regex("""[\p{L}\p{N}][\p{L}\p{M}\p{N}]*""")

internal fun searchTerms(text: String): String {
    val normalized = Normalizer.normalize(text.take(512), Normalizer.Form.NFC)
    // FTS4 recognizes prefix stars inside phrases. Quoting each token also neutralizes OR/NEAR.
    return word.findAll(normalized).take(12).joinToString(" ") { "\"${it.value}*\"" }
}

class Library private constructor(context: Context) {
    private val db = Room.databaseBuilder(context, LibraryDatabase::class.java, "motif-library.db").build()
    private val dao = db.libraryDao()
    private val backups = LibraryBackup(context, db)

    val tracks: Flow<List<Track>> = dao.tracks().distinctUntilChanged().flowOn(Dispatchers.Default)
    val playlists: Flow<List<Playlist>> = dao.playlists().distinctUntilChanged()

    fun entries(playlistId: Long): Flow<List<Entry>> =
        dao.entries(playlistId).distinctUntilChanged().flowOn(Dispatchers.Default)

    fun search(query: String): Flow<PagingData<Track>> {
        val text = query.take(512).replace("\u0000", "").trim()
        val terms = searchTerms(text)
        return Pager(PagingConfig(pageSize = 60, enablePlaceholders = false)) {
            when {
                text.isEmpty() -> dao.browse()
                terms.isEmpty() -> dao.searchSymbols(text)
                else -> dao.search(terms)
            }
        }.flow
    }

    /** Non-null import keys replace a list in place. A local list always gets a new ID. */
    suspend fun savePlaylist(name: String, source: String?, entries: List<Entry>): Long = db.withTransaction {
        val playlist = Playlist(0, name.trim(), source)
        playlist.validateMetadata()
        val existing = source?.let { dao.idForSource(it) }
        val id = if (existing == null) {
            dao.createPlaylist(playlist)
        } else {
            dao.renamePlaylist(existing, playlist.name)
            existing
        }
        writeEntries(id, entries)
        id
    }

    suspend fun replaceEntries(playlistId: Long, entries: List<Entry>) {
        db.withTransaction {
            require(dao.hasPlaylist(playlistId)) { "Playlist no longer exists." }
            writeEntries(playlistId, entries)
        }
    }

    private suspend fun writeEntries(playlistId: Long, entries: List<Entry>) {
        dao.removeEntries(playlistId)
        for (start in entries.indices step BATCH_SIZE) {
            currentCoroutineContext().ensureActive()
            val end = minOf(start + BATCH_SIZE, entries.size)
            dao.insertEntries((start until end).map { position ->
                val entry = entries[position]
                entry.validateMetadata()
                PlaylistEntry(playlistId, position, entry)
            })
        }
    }

    suspend fun deletePlaylist(id: Long) = dao.deletePlaylist(id)

    suspend fun toggleFavorite(id: String) = dao.toggleFavorite(id)

    suspend fun recordPlay(id: String) = dao.recordPlay(id, System.currentTimeMillis())

    suspend fun updateTags(track: Track) {
        db.withTransaction {
            val stored = dao.findTrack(track.id) ?: return@withTransaction
            val updated = stored.edit(track)
            if (updated != stored) {
                updated.track.validateMetadata()
                dao.updateTracks(listOf(updated))
            }
        }
    }

    /** File-picker additions have an independent membership and survive folder rescans. */
    suspend fun upsert(tracks: List<Track>) {
        if (tracks.isNotEmpty()) ingest(INDIVIDUAL_FILES, tracks)
    }

    /** Call only after a complete scan. An empty successful scan removes this source's membership. */
    suspend fun reconcile(source: String, tracks: List<Track>) {
        source.validateSource()
        ingest(source, tracks)
    }

    private suspend fun ingest(source: String, tracks: List<Track>) {
        db.withTransaction {
            val previous = if (source == INDIVIDUAL_FILES) null else dao.sourceIds(source).toHashSet()
            val now = System.currentTimeMillis()
            for (batch in tracks.asSequence().chunked(BATCH_SIZE)) {
                currentCoroutineContext().ensureActive()
                val incoming = batch.associateBy { it.id }
                val stored = dao.findScanned(source, incoming.keys.toList()).associateBy { it.row.track.id }
                val new = mutableListOf<TrackRow>()
                val changed = mutableListOf<TrackRow>()
                val added = mutableListOf<TrackSource>()
                for ((id, item) in incoming) {
                    val track = if (item.addedAt == 0L) item.copy(addedAt = now) else item
                    val existing = stored[id]
                    val old = existing?.row
                    val row = old?.rescan(track) ?: TrackRow(track)
                    if (row != old) {
                        row.track.validateMetadata()
                        if (old == null) new.add(row) else changed.add(row)
                    }
                    previous?.remove(id)
                    if (existing?.sourceUri != track.uri) added.add(TrackSource(source, id, track.uri))
                }
                if (new.isNotEmpty()) dao.insertTracks(new)
                if (changed.isNotEmpty()) dao.updateTracks(changed)
                if (added.isNotEmpty()) dao.attach(added)
            }
            if (previous == null) return@withTransaction
            for (ids in previous.asSequence().chunked(BATCH_SIZE)) {
                currentCoroutineContext().ensureActive()
                dao.detach(source, ids)
                // The same stable ID can be reachable via a document grant and MediaStore.
                dao.switchToRemainingSource(ids)
                // Unavailable tracks with user data stay hidden until their stable ID returns.
                dao.pruneUnreferenced(ids)
            }
        }
    }

    suspend fun clear() {
        db.withTransaction {
            dao.deletePlaylists()
            dao.deleteTracks()
        }
    }

    suspend fun backup(uri: Uri) = backups.write(uri)

    suspend fun restore(uri: Uri) = backups.read(uri)

    companion object {
        @Volatile private var instance: Library? = null

        fun get(context: Context): Library = instance ?: synchronized(this) {
            instance ?: Library(context.applicationContext).also { instance = it }
        }
    }
}
