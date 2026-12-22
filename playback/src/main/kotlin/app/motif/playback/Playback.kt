package app.motif.playback

import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import android.os.Looper
import androidx.annotation.MainThread
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import app.motif.library.Library
import app.motif.library.Track
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal val sleepCommand = SessionCommand("app.motif.playback.SLEEP", Bundle.EMPTY)
internal const val SLEEP_MINUTES = "minutes"
internal const val SLEEP_LABEL = "sleepLabel"
internal const val SERVICE_ERROR = "playbackError"

data class PlaybackState(
    val queue: List<Track> = emptyList(),
    val index: Int = -1,
    val playing: Boolean = false,
    val shuffle: Boolean = false,
    val repeatMode: Int = 0,
    val speed: Float = 1f,
    val buffering: Boolean = false,
    val error: String? = null,
    val sleepLabel: String? = null,
    val canAdvance: Boolean = false,
) {
    val current: Track? get() = queue.getOrNull(index)
}

private class Frame(val timeline: Timeline, val controls: PlaybackState)

/** A controller owned by the activity's view model. Only the service owns the audio player. */
@OptIn(UnstableApi::class)
class Playback(context: Context) {
    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val requests = Channel<suspend MediaController.() -> Unit>(Channel.UNLIMITED)
    private val frames = MutableStateFlow(Frame(Timeline.EMPTY, PlaybackState()))
    private val updates = MutableStateFlow(PlaybackState())
    val state: StateFlow<PlaybackState> = updates.asStateFlow()

    private var pending: ListenableFuture<MediaController>? = null
    private var active: MediaController? = null
    private var commandError: String? = null

    private val listener = object : Player.Listener, MediaController.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (player === active) publish()
        }

        override fun onExtrasChanged(controller: MediaController, extras: Bundle) {
            if (controller === active) publish()
        }

        override fun onError(controller: MediaController, sessionError: SessionError) {
            if (controller === active) showError(sessionError.message)
        }

        override fun onDisconnected(controller: MediaController) {
            if (controller !== active) return
            active = null
            showError("Playback disconnected. Reconnecting...")
            connect()
        }
    }

    init {
        scope.launch(Dispatchers.Default) { observeQueue() }
        // Keep taps in order even when binding or converting a large playlist suspends.
        scope.launch {
            for (request in requests) {
                try {
                    commandError = null
                    val controller = active?.takeIf { it.isConnected } ?: openController()
                    controller.request()
                    publish()
                } catch (_: CancellationException) {
                    ensureActive()
                    showError("Playback request was canceled. Try again.")
                } catch (_: Exception) {
                    showError(if (active == null) "Couldn't connect to playback. Try again."
                        else "Couldn't play this selection. Try again or choose another track.")
                }
            }
        }
    }

    fun connect() = submit { check(isConnected) }

    fun release() {
        scope.launch {
            requests.cancel()
            val controller = active
            active = null
            controller?.removeListener(listener)
            controller?.release()
            pending?.let { MediaController.releaseFuture(it) }
            scope.cancel()
        }
    }

    fun play(tracks: List<Track>, index: Int = 0) = submit {
        if (tracks.isEmpty()) return@submit
        val start = index.coerceIn(tracks.indices)
        val items = withContext(Dispatchers.Default) { tracks.map { it.mediaItem() } }
        val controller = if (isConnected) this else openController()
        controller.setMediaItems(items, start, 0L)
        controller.prepare()
        controller.play()
    }

    fun enqueue(track: Track, next: Boolean = false) = submit {
        val item = track.mediaItem()
        if (mediaItemCount == 0) {
            pause()
            setMediaItem(item)
        } else if (next) {
            addMediaItem(currentMediaItemIndex + 1, item)
        } else {
            addMediaItem(item)
        }
    }

    fun toggle() = submit {
        if (mediaItemCount > 0) Util.handlePlayPauseButtonAction(this)
    }

    fun next() = submit {
        if (hasNextMediaItem()) {
            val retry = playerError != null
            seekToNextMediaItem()
            if (retry) {
                prepare()
                play()
            }
        }
    }

    fun previous() = submit {
        if (mediaItemCount == 0) return@submit
        val retry = playerError != null
        if (hasPreviousMediaItem() && (retry || currentPosition <= maxSeekToPreviousPosition)) {
            seekToPreviousMediaItem()
        } else {
            seekTo(currentMediaItemIndex, 0L)
        }
        if (retry) {
            prepare()
            play()
        }
    }

    fun seek(ms: Long) = submit {
        if (mediaItemCount == 0) return@submit
        val limit = duration.takeIf { it > 0 } ?: currentMediaItem?.mediaMetadata?.durationMs
        seekTo(currentMediaItemIndex, ms.coerceIn(0L, limit ?: Long.MAX_VALUE))
    }

    @MainThread
    fun positionMs(): Long = active?.currentPosition?.coerceAtLeast(0L) ?: 0L

    fun skipTo(index: Int) = submit {
        if (index !in 0 until mediaItemCount) return@submit
        seekTo(index, 0L)
        if (playbackState == Player.STATE_IDLE) prepare()
        play()
    }

    fun move(from: Int, to: Int) = submit {
        val slots = 0 until mediaItemCount
        if (from != to && from in slots && to in slots) moveMediaItem(from, to)
    }

    fun remove(index: Int) = submit {
        if (index !in 0 until mediaItemCount) return@submit
        if (mediaItemCount == 1) pause()
        removeMediaItem(index)
    }

    fun shuffle() = submit { shuffleModeEnabled = !shuffleModeEnabled }

    fun repeat() = submit {
        repeatMode = when (repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
    }

    fun speed(factor: Float) = submit { setPlaybackSpeed(factor.playbackSpeed()) }

    fun sleep(minutes: Int) = submit {
        val args = Bundle().apply { putInt(SLEEP_MINUTES, minutes) }
        if (sendCustomCommand(sleepCommand, args).await().resultCode != SessionResult.RESULT_SUCCESS) {
            showError("Couldn't set the sleep timer.")
        }
    }

    private fun submit(request: suspend MediaController.() -> Unit) {
        requests.trySend(request)
    }

    private suspend fun openController(): MediaController {
        val token = withContext(Dispatchers.IO) { SessionToken(app, ComponentName(app, MotifService::class.java)) }
        val future = MediaController.Builder(app, token)
            .setApplicationLooper(Looper.getMainLooper())
            .setListener(listener)
            .buildAsync()
        pending = future
        try {
            val controller = future.await()
            check(controller.isConnected)
            active = controller
            controller.addListener(listener)
            return controller
        } finally {
            pending = null
        }
    }

    private fun showError(message: String) {
        commandError = message
        publish()
    }

    private fun publish() {
        val controller = active
        if (controller == null) {
            val last = frames.value
            frames.value = Frame(last.timeline, last.controls.copy(playing = false, buffering = false, error = commandError))
            return
        }
        val extras = controller.sessionExtras
        val controls = PlaybackState(
            index = if (controller.mediaItemCount > 0) controller.currentMediaItemIndex else -1,
            playing = !Util.shouldShowPlayButton(controller),
            buffering = controller.playbackState == Player.STATE_BUFFERING,
            shuffle = controller.shuffleModeEnabled,
            repeatMode = controller.repeatMode,
            speed = controller.playbackParameters.speed,
            error = controller.playerError?.explanation(controller.currentMediaItem)
                ?: commandError ?: extras.getString(SERVICE_ERROR),
            sleepLabel = extras.getString(SLEEP_LABEL),
            canAdvance = controller.hasNextMediaItem(),
        )
        frames.value = Frame(controller.currentTimeline, controls)
    }

    private suspend fun observeQueue() {
        val library = Library.get(app).tracks.map { songs -> songs.associateBy(Track::id) }
            .onStart { emit(emptyMap()) }
            .catch { emit(emptyMap()) }
        var lastTimeline: Timeline? = null
        var lastLibrary: Map<String, Track>? = null
        var queue = emptyList<Track>()
        combine(frames, library) { frame, songs ->
            if (lastTimeline !== frame.timeline || lastLibrary !== songs) {
                val window = Timeline.Window()
                queue = List(frame.timeline.windowCount) { index ->
                    val item = frame.timeline.getWindow(index, window).mediaItem
                    val track = songs[item.mediaId]?.takeIf { it.isPlayableSong() } ?: item.queueTrack()
                    if (track.durationMs <= 0 && window.durationMs > 0) {
                        track.copy(durationMs = window.durationMs)
                    } else track
                }
                lastTimeline = frame.timeline
                lastLibrary = songs
            }
            frame.controls.copy(queue = queue)
        }.collect { updates.value = it }
    }
}

internal fun PlaybackException.explanation(item: MediaItem?): String {
    val causes = generateSequence(cause) { it.cause }
    causes.filterIsInstance<YouTubeFailure>().firstOrNull()?.let { return it.detail }
    if (item?.isYouTubeSong() == true) {
        return when (errorCode) {
            PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE -> "Can't resume here. Restart the YouTube track."
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED -> "This device can't play this YouTube audio format. Try another track."
            else -> "Couldn't play this YouTube track. Check your connection or choose another track."
        }
    }
    // A revoked SAF grant can surface inside the loader's IOException instead of an I/O code.
    if (errorCode == PlaybackException.ERROR_CODE_IO_NO_PERMISSION ||
        errorCode == PlaybackException.ERROR_CODE_PERMISSION_DENIED ||
        causes.any { it is SecurityException }
    ) return "Audio access was lost. Grant access or add the file again."
    return when (errorCode) {
        PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND -> "File not found. Rescan your library or choose another song."
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED -> "This device can't play the file's audio format."
        else -> "Couldn't play this file. Check that it's available and try again."
    }
}
