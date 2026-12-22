package app.motif.playback

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import androidx.annotation.MainThread
import androidx.annotation.StringRes
import androidx.media3.common.Player
import androidx.media3.common.util.Util
import app.motif.library.Library
import coil3.BitmapImage
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.request.transformations
import coil3.transform.RoundedCornersTransformation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal enum class WidgetStatus(@StringRes val label: Int, @StringRes val button: Int) {
    PLAYING(R.string.widget_label, R.string.widget_pause),
    BUFFERING(R.string.widget_buffering, R.string.widget_pause),
    PAUSED(R.string.widget_paused, R.string.widget_play),
    FINISHED(R.string.widget_finished, R.string.widget_replay),
    ERROR(R.string.widget_error, R.string.widget_retry),
    RECENT(R.string.widget_recent, R.string.widget_resume),
}

internal data class WidgetTrack(
    val title: String,
    val artist: String,
    val artwork: Uri?,
    val status: WidgetStatus = WidgetStatus.RECENT,
    val previous: Boolean = false,
    val next: Boolean = false,
)

private fun Player.widgetTrack(): WidgetTrack? {
    val item = currentMediaItem ?: return null
    val metadata = mediaMetadata
    val status = when {
        playerError != null -> WidgetStatus.ERROR
        playbackState == Player.STATE_ENDED -> WidgetStatus.FINISHED
        Util.shouldShowPlayButton(this) -> WidgetStatus.PAUSED
        playbackState == Player.STATE_BUFFERING -> WidgetStatus.BUFFERING
        else -> WidgetStatus.PLAYING
    }
    return WidgetTrack(
        title = (metadata.title ?: metadata.displayTitle ?: item.mediaMetadata.title)?.toString().orEmpty(),
        artist = (metadata.artist ?: metadata.albumArtist ?: item.mediaMetadata.artist)?.toString().orEmpty(),
        artwork = metadata.artworkUri ?: item.mediaMetadata.artworkUri,
        status = status,
        previous = isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS),
        next = isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT),
    )
}

internal object WidgetSync {
    private var attached = false
    private var current: WidgetTrack? = null
    private var rendering: Job? = null
    private val renderer = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private var coverUri: Uri? = null
    private var cover: Bitmap? = null

    @MainThread
    fun attach(context: Context, player: Player): Player.Listener {
        val app = context.applicationContext
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                val track = player.widgetTrack()
                if (track == current) return
                current = track
                render(app, track)
            }
        }
        attached = true
        player.addListener(listener)
        current = player.widgetTrack()
        render(app, current)
        return listener
    }

    @MainThread
    fun stopped(context: Context) {
        val recent = current?.copy(status = WidgetStatus.RECENT)
        attached = false
        current = null
        render(context.applicationContext, recent, restore = recent == null)
    }

    @MainThread
    suspend fun refresh(context: Context) {
        render(context.applicationContext, current, restore = !attached).join()
    }

    private fun render(context: Context, track: WidgetTrack?, restore: Boolean = false): Job {
        // Serialize launcher writes; late artwork or a cold queue read must never replace a newer track.
        rendering?.cancel()
        return renderer.launch {
            try {
                val manager = AppWidgetManager.getInstance(context) ?: return@launch
                val ids = manager.getAppWidgetIds(ComponentName(context, WidgetProvider::class.java))
                if (ids.isEmpty()) return@launch
                val song = if (restore) restoredTrack(context) else track
                ensureActive()
                val views = WidgetViews(context, song)
                val uri = song?.artwork?.takeIf { it.scheme == "content" }
                if (coverUri != uri) {
                    coverUri = uri
                    cover = null
                }
                views.update(manager, ids, cover)
                if (uri == null || cover != null) return@launch
                val bitmap = loadCover(context, uri) ?: return@launch
                ensureActive()
                cover = bitmap
                views.update(manager, ids, bitmap)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: RuntimeException) {
                Log.w("MotifWidget", "Unable to update home screen", error)
            }
        }.also { rendering = it }
    }
}

private suspend fun restoredTrack(context: Context): WidgetTrack? = try {
    withTimeoutOrNull(3_500L) {
        val saved = QueueStore(context).read() ?: return@withTimeoutOrNull null
        if (saved.ids.isEmpty()) return@withTimeoutOrNull null
        val library = Library.get(context).tracks.first().associateBy { it.id }
        val queue = saved.resolve(library) ?: return@withTimeoutOrNull null
        val head = queue.head
        val track = queue.tracks[head.index]
        val hasNext = when {
            head.repeatMode == Player.REPEAT_MODE_ALL -> true
            !head.shuffle -> head.index < queue.tracks.lastIndex
            queue.order != null -> queue.order.last() != head.index
            else -> queue.tracks.size > 1
        }
        WidgetTrack(track.title, track.artist, track.artwork?.let(Uri::parse), previous = true, next = hasNext)
    }
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (error: Exception) {
    Log.w("MotifWidget", "Saved queue unavailable", error)
    null
}

private suspend fun loadCover(context: Context, uri: Uri): Bitmap? = withTimeoutOrNull(1_500L) {
    // A single thumbnail is shared across all layouts. The launcher has no access to SAF grants.
    val request = ImageRequest.Builder(context)
        .data(uri)
        .size(192, 192)
        .allowHardware(false)
        .transformations(RoundedCornersTransformation(24f))
        .build()
    val result = context.imageLoader.execute(request) as? SuccessResult
    (result?.image as? BitmapImage)?.bitmap
}
