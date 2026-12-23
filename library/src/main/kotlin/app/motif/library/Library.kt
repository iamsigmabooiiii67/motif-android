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

    /** Re-imports update the same playlist and its recordings in one transaction. */
    suspend fun saveYouTubePlaylist(playlistId: String, name: String, tracks: List<Track>): Long = db.withTransaction {
        val source = "$YOUTUBE_PLAYLIST_PREFIX$playlistId"
        require(youtubePlaylistKey.matches(source)) { "Invalid YouTube playlist ID." }
        val entries = tracks.youtubeEntries()
        ingest(source, tracks)
        savePlaylist(name, source, entries)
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
        writeEntries(playlist.copy(id = id), entries)
        id
    }

    suspend fun replaceEntries(playlistId: Long, entries: List<Entry>) {
        db.withTransaction {
            val playlist = requireNotNull(dao.playlist(playlistId)) { "Playlist no longer exists." }
            writeEntries(playlist, entries)
        }
    }

    private suspend fun writeEntries(playlist: Playlist, entries: List<Entry>) {
        val videos = mutableSetOf<String>()
        dao.removeEntries(playlist.id)
        for (start in entries.indices step BATCH_SIZE) {
            currentCoroutineContext().ensureActive()
            val end = minOf(start + BATCH_SIZE, entries.size)
            dao.insertEntries((start until end).map { position ->
                val entry = entries[position]
                entry.validateMetadata()
                if (entry.trackId?.startsWith(YOUTUBE_PREFIX) == true) videos.add(entry.trackId)
                PlaylistEntry(playlist.id, position, entry)
            })
        }
        syncYouTubeSources(playlist.youtubeSource, videos)
    }

    // Positions can repeat a video; the source lasts until its final occurrence is removed.
    private suspend fun syncYouTubeSources(source: String, videos: Set<String>) {
        val previous = dao.sourceIds(source).toHashSet()
        if (previous == videos) return
        for (ids in (videos - previous).asSequence().chunked(BATCH_SIZE)) {
            currentCoroutineContext().ensureActive()
            dao.attach(ids.map { id -> TrackSource(source, id, youtubeWatchUri(id.removePrefix(YOUTUBE_PREFIX))) })
        }
        detach(source, previous - videos)
    }

    suspend fun deletePlaylist(id: Long) = db.withTransaction {
        val playlist = dao.playlist(id) ?: return@withTransaction
        dao.deletePlaylist(id)
        syncYouTubeSources(playlist.youtubeSource, emptySet())
    }

    suspend fun toggleFavorite(track: Track) {
        val id = track.id
        if (!id.startsWith(YOUTUBE_PREFIX)) return dao.toggleFavorite(id)
        db.withTransaction {
            // A listener can tap the heart while a search result is still buffering.
            val stored = ensureVideo(track)
            dao.toggleFavorite(id)
            if (stored.favorite) detach(YOUTUBE_FAVORITES, listOf(id))
            else dao.attach(listOf(TrackSource(YOUTUBE_FAVORITES, id, stored.uri)))
        }
    }

    /** Only a result that starts playing enters history. Browsing never adds songs. */
    suspend fun recordPlay(track: Track) {
        val now = System.currentTimeMillis()
        if (!track.id.startsWith(YOUTUBE_PREFIX)) return dao.recordPlay(track.id, now)
        db.withTransaction {
            if (!dao.hasNonFavoriteSource(track.id)) {
                val stored = ensureVideo(track)
                dao.attach(listOf(TrackSource(YOUTUBE_HISTORY, stored.id, stored.uri)))
            }
            dao.recordPlay(track.id, now)
        }
    }

    private suspend fun ensureVideo(track: Track): Track {
        val videoId = requireNotNull(track.youtubeId)
        dao.findTrack(track.id)?.let { return it.track }
        val song = youtubeTrack(videoId, track.title, track.artist, track.durationMs)
            .copy(addedAt = System.currentTimeMillis())
        dao.insertTracks(listOf(TrackRow(song)))
        return song
    }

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
        require(!source.startsWith(YOUTUBE_PREFIX)) { "YouTube sources are managed by playlists." }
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
                    if (existing?.sourceUri != track.uri) {
                        val membership = TrackSource(source, id, track.uri)
                        membership.validateMetadata()
                        added.add(membership)
                        if (old == null && track.favorite && id.startsWith(YOUTUBE_PREFIX)) {
                            added.add(membership.copy(source = YOUTUBE_FAVORITES))
                        }
                    }
                }
                if (new.isNotEmpty()) dao.insertTracks(new)
                if (changed.isNotEmpty()) dao.updateTracks(changed)
                if (added.isNotEmpty()) dao.attach(added)
            }
            if (previous != null) detach(source, previous)
        }
    }

    private suspend fun detach(source: String, removed: Collection<String>) {
        for (ids in removed.asSequence().chunked(BATCH_SIZE)) {
            currentCoroutineContext().ensureActive()
            dao.detach(source, ids)
            // The same local file can be reachable via a document grant and MediaStore.
            if (!source.startsWith(YOUTUBE_PREFIX)) dao.switchToRemainingSource(ids)
            // Unavailable tracks with user data stay hidden until their stable ID returns.
            dao.pruneUnreferenced(ids)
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
