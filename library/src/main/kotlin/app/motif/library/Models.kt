package app.motif.library

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

@Serializable
data class Track(
    val id: String,
    val uri: String,
    @ColumnInfo(collate = ColumnInfo.NOCASE) val title: String,
    val artist: String = "",
    val album: String = "",
    val durationMs: Long = 0L,
    val artwork: String? = null,
    val genre: String = "",
    val folder: String = "",
    val isrc: String? = null,
    val addedAt: Long = 0L,
    val favorite: Boolean = false,
    val playCount: Int = 0,
    val lastPlayed: Long = 0L,
    val size: Long = 0L,
    val sidecar: String? = null,
    val gainDb: Float = 0f,
)

@Serializable
@Entity(tableName = "playlists", indices = [Index(value = ["source"], unique = true)])
data class Playlist(
    @PrimaryKey(autoGenerate = true) val id: Long,
    val name: String,
    val source: String? = null,
)

/** A snapshot of the original item, even if its local match is missing. */
@Serializable
data class Entry(
    val title: String,
    val artist: String = "",
    val album: String = "",
    val durationMs: Long = 0L,
    val isrc: String? = null,
    val artwork: String? = null,
    val link: String? = null,
    val trackId: String? = null,
)
