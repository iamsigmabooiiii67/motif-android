package app.motif.library

import androidx.paging.PagingSource
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Fts4
import androidx.room.FtsOptions
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Update
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

@Fts4(contentEntity = TrackRow::class, tokenizer = FtsOptions.TOKENIZER_UNICODE61, prefix = [2, 3])
@Entity(tableName = "track_fts")
internal data class TrackIndex(
    val title: String,
    val artist: String,
    val album: String,
    val genre: String,
    val folder: String,
    val isrc: String?,
)

@Serializable
@Entity(
    tableName = "track_sources",
    primaryKeys = ["source", "trackId"],
    indices = [Index("trackId")],
    foreignKeys = [ForeignKey(
        entity = TrackRow::class,
        parentColumns = ["id"],
        childColumns = ["trackId"],
        onDelete = ForeignKey.CASCADE,
    )],
)
internal data class TrackSource(val source: String, val trackId: String, val uri: String)

internal data class ScannedRow(@Embedded val row: TrackRow, val sourceUri: String?)

// Only the playlist owns the entry. Removing local media must not shorten a playlist.
@Serializable
@Entity(
    tableName = "playlist_entries",
    primaryKeys = ["playlistId", "position"],
    foreignKeys = [ForeignKey(
        entity = Playlist::class,
        parentColumns = ["id"],
        childColumns = ["playlistId"],
        onDelete = ForeignKey.CASCADE,
    )],
)
internal data class PlaylistEntry(
    val playlistId: Long,
    val position: Int,
    @Embedded val entry: Entry,
)

private const val VISIBLE_TRACKS = """
    SELECT t.id, t.uri, t.title, t.artist, t.album, t.durationMs, t.artwork, t.genre,
           t.folder, t.isrc, t.addedAt, t.favorite, t.playCount, t.lastPlayed, t.size,
           t.sidecar, t.gainDb
      FROM tracks t
     WHERE EXISTS (SELECT 1 FROM track_sources s WHERE s.trackId = t.id)
"""
private const val TRACK_ORDER = " ORDER BY t.title COLLATE NOCASE, t.id"

@Dao
internal interface LibraryDao {
    @Query(VISIBLE_TRACKS + TRACK_ORDER)
    fun tracks(): Flow<List<Track>>

    @Query(VISIBLE_TRACKS + TRACK_ORDER)
    fun browse(): PagingSource<Int, Track>

    @Query(VISIBLE_TRACKS + " AND t.rowid IN (SELECT rowid FROM track_fts WHERE track_fts MATCH :terms)" + TRACK_ORDER)
    fun search(terms: String): PagingSource<Int, Track>

    @Query(VISIBLE_TRACKS + " AND (instr(t.title, :text) OR instr(t.artist, :text) OR instr(t.album, :text))" + TRACK_ORDER)
    fun searchSymbols(text: String): PagingSource<Int, Track>

    @Query("SELECT * FROM tracks WHERE id = :id")
    suspend fun findTrack(id: String): TrackRow?

    @Query("""
        SELECT t.*, s.uri AS sourceUri FROM tracks t
        LEFT JOIN track_sources s ON s.trackId = t.id AND s.source = :source
        WHERE t.id IN (:ids)
    """)
    suspend fun findScanned(source: String, ids: List<String>): List<ScannedRow>

    @Insert
    suspend fun insertTracks(rows: List<TrackRow>)

    @Update
    suspend fun updateTracks(rows: List<TrackRow>)

    @Query("UPDATE tracks SET favorite = NOT favorite WHERE id = :id")
    suspend fun toggleFavorite(id: String)

    @Query("UPDATE tracks SET playCount = min(playCount + 1, 2147483647), lastPlayed = :now WHERE id = :id")
    suspend fun recordPlay(id: String, now: Long)

    @Query("SELECT trackId FROM track_sources WHERE source = :source")
    suspend fun sourceIds(source: String): List<String>

    @Query("SELECT EXISTS(SELECT 1 FROM track_sources WHERE trackId = :id AND source != '$YOUTUBE_FAVORITES')")
    suspend fun hasNonFavoriteSource(id: String): Boolean

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun attach(rows: List<TrackSource>)

    @Query("DELETE FROM track_sources WHERE source = :source AND trackId IN (:ids)")
    suspend fun detach(source: String, ids: List<String>)

    @Query("""
        UPDATE tracks SET uri = (
            SELECT s.uri FROM track_sources s WHERE s.trackId = tracks.id ORDER BY s.source LIMIT 1
        ) WHERE id IN (:ids)
          AND EXISTS (SELECT 1 FROM track_sources s WHERE s.trackId = tracks.id)
          AND NOT EXISTS (SELECT 1 FROM track_sources s WHERE s.trackId = tracks.id AND s.uri = tracks.uri)
    """)
    suspend fun switchToRemainingSource(ids: List<String>)

    @Query("""
        DELETE FROM tracks WHERE id IN (:ids)
          AND favorite = 0 AND playCount = 0 AND lastPlayed = 0 AND edits = 0
          AND NOT EXISTS (SELECT 1 FROM track_sources s WHERE s.trackId = tracks.id)
    """)
    suspend fun pruneUnreferenced(ids: List<String>)

    @Query("SELECT * FROM playlists ORDER BY name COLLATE NOCASE, id")
    fun playlists(): Flow<List<Playlist>>

    @Query("""
        SELECT title, artist, album, durationMs, isrc, artwork, link, trackId
          FROM playlist_entries WHERE playlistId = :playlistId ORDER BY position
    """)
    fun entries(playlistId: Long): Flow<List<Entry>>

    @Query("SELECT id FROM playlists WHERE source = :source")
    suspend fun idForSource(source: String): Long?

    @Query("SELECT * FROM playlists WHERE id = :id")
    suspend fun playlist(id: Long): Playlist?

    @Insert
    suspend fun createPlaylist(playlist: Playlist): Long

    @Query("UPDATE playlists SET name = :name WHERE id = :id")
    suspend fun renamePlaylist(id: Long, name: String)

    @Query("DELETE FROM playlists WHERE id = :id")
    suspend fun deletePlaylist(id: Long)

    @Query("DELETE FROM playlist_entries WHERE playlistId = :playlistId")
    suspend fun removeEntries(playlistId: Long)

    @Insert
    suspend fun insertEntries(rows: List<PlaylistEntry>)

    @Query("DELETE FROM playlists")
    suspend fun deletePlaylists()

    @Query("DELETE FROM tracks")
    suspend fun deleteTracks()

    @Query("SELECT * FROM tracks ORDER BY rowid LIMIT :count OFFSET :offset")
    suspend fun exportTracks(count: Int, offset: Int): List<TrackRow>

    @Query("SELECT * FROM track_sources ORDER BY source, trackId LIMIT :count OFFSET :offset")
    suspend fun exportSources(count: Int, offset: Int): List<TrackSource>

    @Query("SELECT * FROM playlists ORDER BY id LIMIT :count OFFSET :offset")
    suspend fun exportPlaylists(count: Int, offset: Int): List<Playlist>

    @Query("SELECT * FROM playlist_entries ORDER BY playlistId, position LIMIT :count OFFSET :offset")
    suspend fun exportEntries(count: Int, offset: Int): List<PlaylistEntry>

    @Insert
    suspend fun restoreSources(rows: List<TrackSource>)

    @Insert
    suspend fun restorePlaylists(rows: List<Playlist>)

    @Query("""
        SELECT EXISTS(
            SELECT 1 FROM playlist_entries GROUP BY playlistId
            HAVING min(position) != 0 OR max(position) != count(*) - 1
        )
    """)
    suspend fun hasEntryGaps(): Boolean

    // Restore must neither invent a visible video nor lose a membership. EXCEPT ignores repeats.
    @Query("""
        WITH expected AS (
            SELECT CASE WHEN p.source GLOB '$YOUTUBE_PLAYLIST_PREFIX*' THEN p.source
                        ELSE '$YOUTUBE_LOCAL_PREFIX' || p.id END AS source, e.trackId
              FROM playlist_entries e JOIN playlists p ON p.id = e.playlistId
             WHERE e.trackId GLOB '$YOUTUBE_PREFIX*'
            UNION ALL
            SELECT '$YOUTUBE_FAVORITES', id FROM tracks WHERE favorite = 1 AND id GLOB '$YOUTUBE_PREFIX*'
            UNION ALL
            SELECT '$YOUTUBE_HISTORY', t.id FROM tracks t JOIN track_sources s ON t.id = s.trackId
             WHERE s.source = '$YOUTUBE_HISTORY' AND t.playCount > 0 AND t.lastPlayed > 0
        ), actual AS (
            SELECT source, trackId FROM track_sources WHERE trackId GLOB '$YOUTUBE_PREFIX*'
        )
        SELECT EXISTS(
            SELECT 1 FROM tracks t
            WHERE EXISTS (SELECT 1 FROM track_sources s WHERE s.trackId = t.id)
              AND NOT EXISTS (SELECT 1 FROM track_sources s WHERE s.trackId = t.id AND s.uri = t.uri)
        ) OR EXISTS (SELECT * FROM expected EXCEPT SELECT * FROM actual)
          OR EXISTS (SELECT * FROM actual EXCEPT SELECT * FROM expected)
    """)
    suspend fun hasInconsistentSources(): Boolean
}

@Database(
    entities = [TrackRow::class, TrackIndex::class, TrackSource::class, Playlist::class, PlaylistEntry::class],
    version = 1,
    exportSchema = false,
)
internal abstract class LibraryDatabase : RoomDatabase() {
    abstract fun libraryDao(): LibraryDao
}
