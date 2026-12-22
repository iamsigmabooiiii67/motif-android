package app.motif.library

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

private const val TITLE = 1
private const val ARTIST = 2
private const val ALBUM = 4
private const val GENRE = 8
private const val ARTWORK = 16
private const val ISRC = 32
private const val GAIN = 64
internal const val ALL_EDITS = 127

@Serializable
@Entity(
    tableName = "tracks",
    indices = [Index(value = ["id"], unique = true), Index(value = ["title", "id"])],
)
internal data class TrackRow(
    @Embedded val track: Track,
    val edits: Int = 0,
    @Transient @PrimaryKey(autoGenerate = true) val rowid: Long = 0L,
) {
    fun edit(changes: Track): TrackRow {
        // Remember explicit clears too. A null cover can be a deliberate override.
        var mask = edits
        if (track.title != changes.title) mask = mask or TITLE
        if (track.artist != changes.artist) mask = mask or ARTIST
        if (track.album != changes.album) mask = mask or ALBUM
        if (track.genre != changes.genre) mask = mask or GENRE
        if (track.artwork != changes.artwork) mask = mask or ARTWORK
        if (track.isrc != changes.isrc) mask = mask or ISRC
        if (track.gainDb != changes.gainDb) mask = mask or GAIN
        return copy(track = track.withOverrides(changes, mask), edits = mask)
    }

    fun rescan(scanned: Track): TrackRow {
        val merged = scanned.withOverrides(track, edits).copy(
            addedAt = track.addedAt.takeIf { it > 0L } ?: scanned.addedAt,
            favorite = track.favorite,
            playCount = track.playCount,
            lastPlayed = track.lastPlayed,
        )
        return copy(track = merged)
    }
}

private fun Track.withOverrides(other: Track, mask: Int): Track {
    if (mask == 0) return this
    return copy(
        title = if (mask and TITLE != 0) other.title else title,
        artist = if (mask and ARTIST != 0) other.artist else artist,
        album = if (mask and ALBUM != 0) other.album else album,
        genre = if (mask and GENRE != 0) other.genre else genre,
        artwork = if (mask and ARTWORK != 0) other.artwork else artwork,
        isrc = if (mask and ISRC != 0) other.isrc else isrc,
        gainDb = if (mask and GAIN != 0) other.gainDb else gainDb,
    )
}
