package app.motif.playback

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import androidx.core.util.writeBytes
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

// The last write must survive service destruction and precede a new service's first read.
private val disk = Dispatchers.IO.limitedParallelism(1)
private val writer = CoroutineScope(SupervisorJob() + disk)
private val json = Json { ignoreUnknownKeys = true }

internal class QueueStore(context: Context) {
    private val app = context.applicationContext
    private val playlist by lazy { AtomicFile(File(app.filesDir, "motif-queue.json")) }
    private val checkpoint by lazy { AtomicFile(File(app.filesDir, "motif-playhead.json")) }
    private var lastTimeline: Timeline? = null
    private var saved: SavedQueue? = null
    val error = MutableStateFlow<String?>(null)

    suspend fun read(): SavedQueue? = withContext(disk) {
        val queue = playlist.read<SavedQueue>() ?: return@withContext null
        val point = try {
            checkpoint.read<Playhead>()
        } catch (_: IllegalArgumentException) {
            null // The playlist also carries its initial playhead.
        }
        queue.withCheckpoint(point).also { saved = it }
    }

    fun save(player: Player) {
        val timeline = player.currentTimeline
        val head = Playhead(
            index = player.currentMediaItemIndex,
            positionMs = if (player.playbackState == Player.STATE_ENDED) 0 else player.currentPosition.coerceAtLeast(0),
            repeatMode = player.repeatMode,
            speed = player.playbackParameters.speed,
            shuffle = player.shuffleModeEnabled,
        )
        writer.launch {
            try {
                write(timeline, head)
                error.value = null
            } catch (e: IOException) {
                Log.w("MotifQueue", "Queue write failed", e)
                error.value = "Couldn't save your place. Check available storage."
            }
        }
    }

    private fun write(timeline: Timeline, point: Playhead) {
        val previous = saved
        if (timeline !== lastTimeline || point.shuffle != previous?.head?.shuffle) {
            val window = Timeline.Window()
            val ids = List(timeline.windowCount) { timeline.getWindow(it, window).mediaItem.mediaId }
            val order = if (point.shuffle) timeline.shuffledSlots().asList() else emptyList()
            if (previous == null || ids != previous.ids || order != previous.order) {
                val queue = SavedQueue(ids, order, point.copy(revision = Random.nextLong()))
                playlist.writeBytes(json.encodeToString(queue).encodeToByteArray())
                saved = queue
                lastTimeline = timeline
                return
            }
            lastTimeline = timeline
        }
        val queue = saved ?: return
        val next = point.copy(revision = queue.head.revision)
        if (next == queue.head) return
        checkpoint.writeBytes(json.encodeToString(next).encodeToByteArray())
        saved = queue.copy(head = next)
    }

    private inline fun <reified T> AtomicFile.read(): T? = try {
        json.decodeFromString<T>(readFully().decodeToString())
    } catch (_: FileNotFoundException) {
        null
    }
}

internal fun Timeline.shuffledSlots(): IntArray {
    var slot = getFirstWindowIndex(true)
    return IntArray(windowCount) {
        val current = slot
        slot = getNextWindowIndex(current, Player.REPEAT_MODE_OFF, true)
        current
    }
}
