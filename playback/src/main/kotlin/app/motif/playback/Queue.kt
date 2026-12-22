package app.motif.playback

import app.motif.library.Track
import app.motif.library.youtubeId
import kotlinx.serialization.Serializable

internal fun String.isLocalSource(): Boolean = when {
    startsWith("content://") -> getOrNull("content://".length)?.let { it !in "/?#" && !it.isWhitespace() } == true
    startsWith("file:///") -> length > "file:///".length && !startsWith("file:////")
    startsWith("file:/") -> !startsWith("file://") && length > "file:/".length
    else -> false
}

internal fun Track.isPlayableSong(): Boolean = if (id.startsWith("youtube:")) {
    youtubeId != null
} else {
    id.isNotBlank() && uri.isLocalSource()
}

internal fun Track.playbackArtwork(): String? = artwork?.takeIf { cover ->
    cover.isLocalSource() || youtubeId?.let { cover == "https://i.ytimg.com/vi/$it/hqdefault.jpg" } == true
}

internal fun Float.playbackSpeed() = if (isFinite()) coerceIn(0.25f, 4f) else 1f

@Serializable
internal data class Playhead(
    val index: Int,
    val positionMs: Long,
    val repeatMode: Int = 0,
    val speed: Float = 1f,
    val shuffle: Boolean = false,
    val revision: Long = 0,
    val counted: Boolean = false,
)

@Serializable
internal data class SavedQueue(
    val ids: List<String>,
    val order: List<Int>,
    val head: Playhead,
) {
    // An interrupted two-file update must never apply a position from another playlist.
    fun withCheckpoint(checkpoint: Playhead?): SavedQueue =
        if (checkpoint != null && checkpoint.revision == head.revision) copy(head = checkpoint) else this

    fun resolve(library: Map<String, Track>): RestoredQueue? {
        val tracks = ArrayList<Track>(ids.size)
        val indices = IntArray(ids.size) { -1 }
        for ((slot, id) in ids.withIndex()) {
            val track = library[id]?.takeIf { it.isPlayableSong() } ?: continue
            indices[slot] = tracks.size
            tracks.add(track)
        }
        if (tracks.isEmpty()) return null

        val shuffled = order.mapNotNull { indices.getOrNull(it)?.takeIf { slot -> slot >= 0 } }
            .takeIf { it.size == tracks.size && it.toSet().size == tracks.size }
        // Match occurrences by slot. An ID alone cannot distinguish duplicates in a playlist.
        val selected = indices.getOrNull(head.index) ?: -1
        val index = when {
            selected >= 0 -> selected
            head.shuffle && shuffled != null -> {
                val after = order.indexOf(head.index) + 1
                order.asSequence().drop(after).mapNotNull { indices.getOrNull(it) }.firstOrNull { it >= 0 }
                    ?: if (head.repeatMode == 2) shuffled.first() else shuffled.last()
            }
            else -> indices.asSequence().drop(head.index.coerceIn(0, indices.size)).firstOrNull { it >= 0 }
                ?: if (head.repeatMode == 2) 0 else tracks.lastIndex
        }
        val position = when {
            selected < 0 || head.positionMs < 0 -> 0L
            tracks[index].durationMs in 1..head.positionMs -> 0L
            else -> head.positionMs
        }
        val cursor = head.copy(
            index = index,
            positionMs = position,
            repeatMode = head.repeatMode.takeIf { it in 0..2 } ?: 0,
            speed = head.speed.playbackSpeed(),
            counted = head.counted && position > 0,
        )
        return RestoredQueue(tracks, cursor, shuffled?.toIntArray())
    }
}

internal class RestoredQueue(val tracks: List<Track>, val head: Playhead, val order: IntArray?)

/** Move a slot in the shuffled play order, leaving the visible playlist indices intact. */
internal fun IntArray.prioritize(slot: Int, after: Int? = null): IntArray {
    if (slot !in indices || slot == after) return this
    val result = IntArray(size)
    var write = 0
    if (after == null) result[write++] = slot
    for (entry in this) {
        if (entry == slot) continue
        result[write++] = entry
        if (entry == after) result[write++] = slot
    }
    return if (write == size) result else this
}

internal fun <T> List<T>.queuePage(page: Int, pageSize: Int): List<T> {
    if (page < 0 || pageSize <= 0) return emptyList()
    val start = page.toLong() * pageSize
    if (start >= size) return emptyList()
    return subList(start.toInt(), minOf(size.toLong(), start + pageSize).toInt())
}
