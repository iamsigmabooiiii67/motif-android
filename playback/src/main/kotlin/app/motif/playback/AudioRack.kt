package app.motif.playback

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private const val PREPARE_AHEAD_MS = 4_000L
private const val HANDOFF_LIMIT_MS = 180L

@OptIn(UnstableApi::class)
internal class AudioRack(
    context: Context,
    private val player: ExoPlayer,
    private val scope: CoroutineScope,
) : Player.Listener {
    private val app = context.applicationContext
    private val settings = AudioSettings.get(app)
    private val effects = AudioEffects(settings)
    private val originalPreload = player.preloadConfiguration
    private var options = settings.options.value ?: AudioOptions()
    private var baseVolume = player.volume
    private var outputVolume = baseVolume
    private var overlap: Overlap? = null
    private var invalidated = false
    private var automatic = false
    private var internalSeek = false
    private var released = false
    private var ticker: Job? = null
    private val observer: Job

    private class Overlap(
        val incoming: ExoPlayer,
        val from: Int,
        val to: Int,
        val item: MediaItem,
    ) {
        var started = false
        var paused = false
        var fraction = 0.0
        var handoffUntil = 0L
        val handingOff: Boolean get() = handoffUntil > 0
    }

    init {
        player.addListener(this)
        if (originalPreload.targetPreloadDurationUs < 5_000_000L) {
            player.preloadConfiguration = ExoPlayer.PreloadConfiguration(5_000_000L)
        }
        effects.apply(player.audioSessionId, options)
        refresh()
        observer = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                settings.options.filterNotNull().collect { next ->
                    if (next == options) return@collect
                    val reset = options.crossfade != next.crossfade || options.fadeSeconds != next.fadeSeconds
                    options = next
                    effects.apply(player.audioSessionId, next)
                    if (reset) discardOverlap()
                    refresh()
                }
            } finally {
                detach()
            }
        }
    }

    override fun onVolumeChanged(volume: Float) {
        if (released || volume == outputVolume || volume != player.volume) return
        baseVolume = volume
        mix()
    }

    override fun onTimelineChanged(timeline: Timeline, reason: Int) {
        if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) invalidated = true
    }

    override fun onPositionDiscontinuity(
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int,
    ) {
        if (internalSeek && reason == Player.DISCONTINUITY_REASON_SEEK) return
        val fade = overlap ?: return
        if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION &&
            oldPosition.mediaItemIndex == fade.from && newPosition.mediaItemIndex == fade.to
        ) {
            automatic = true
        } else {
            invalidated = true
        }
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        if (!isPlaying && !automatic && overlap?.handingOff != true) pauseIncoming()
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        if (!playWhenReady) pauseIncoming()
    }

    private fun pauseIncoming() {
        val fade = overlap ?: return
        fade.paused = true
        fade.incoming.volume = 0f
        fade.incoming.pause()
    }

    override fun onEvents(player: Player, events: Player.Events) {
        if (released || events.size() == 1 && events.contains(Player.EVENT_VOLUME_CHANGED)) return
        val reset = invalidated || (!automatic && events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION)) || events.containsAny(
            Player.EVENT_REPEAT_MODE_CHANGED, Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED,
            Player.EVENT_PLAYBACK_PARAMETERS_CHANGED, Player.EVENT_PLAYER_ERROR,
            Player.EVENT_AUDIO_SESSION_ID, Player.EVENT_AUDIO_ATTRIBUTES_CHANGED,
        )
        val transportChanged = events.containsAny(
            Player.EVENT_TIMELINE_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION,
            Player.EVENT_POSITION_DISCONTINUITY, Player.EVENT_PLAYBACK_STATE_CHANGED,
            Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_PLAY_WHEN_READY_CHANGED,
            Player.EVENT_PLAYBACK_SUPPRESSION_REASON_CHANGED,
        )
        if (!reset && !transportChanged) return
        val shouldHandoff = automatic && !reset
        invalidated = false
        automatic = false
        if (events.contains(Player.EVENT_AUDIO_SESSION_ID)) effects.apply(player.audioSessionId, options)
        if (reset) discardOverlap()
        if (shouldHandoff) handoff()
        refresh()
    }

    private fun refresh() {
        ticker?.cancel()
        settings.trackGainDb.value = player.currentMediaItem?.gainDb()
        settings.fadeNotice.value = null
        if (!options.crossfade || player.playbackState == Player.STATE_IDLE || player.playbackState == Player.STATE_ENDED) {
            discardOverlap()
            mix()
            return
        }
        if (!player.isPlaying && !bridging()) {
            if (overlap?.handingOff == true) discardOverlap() else pauseIncoming()
            mix()
            return
        }
        mix()
        ticker = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            while (isActive) delay(advance() ?: break)
        }
    }

    private fun advance(): Long? {
        if (bridging()) return 10L
        if (overlap?.handingOff == true) discardOverlap()
        if (!player.isPlaying || !options.crossfade) return skip()
        if (player.repeatMode == Player.REPEAT_MODE_ONE) return skip("Crossfade pauses while one track repeats.")
        if (player.pauseAtEndOfMediaItems) return skip("Playback is set to stop after this track.")
        val next = player.nextMediaItemIndex
        if (next == C.INDEX_UNSET || next == player.currentMediaItemIndex) return skip()
        val item = player.getMediaItemAt(next)
        if (player.currentMediaItem?.isLocalTrack() != true || !item.isLocalTrack() ||
            player.isPlayingAd || player.isCurrentMediaItemLive || !player.isCurrentMediaItemSeekable
        ) return skip("Crossfade needs two seekable local tracks.")

        // Schedule in real seconds, but measure the fade against the outgoing media clock.
        val speed = player.playbackParameters.speed.toDouble()
        val window = options.fadeSeconds * 1_000L
        if (player.duration == C.TIME_UNSET) return skip("Waiting for the track duration.")
        if (player.duration <= window * speed * 2) return skip("This track is too short to crossfade.")
        val remaining = ((player.duration - player.currentPosition) / speed).roundToLong()
        val untilFade = remaining - window
        if (untilFade > 0 && overlap?.started == true) return skip()
        if (untilFade > PREPARE_AHEAD_MS) return untilFade - PREPARE_AHEAD_MS
        if (overlap == null) {
            if (untilFade < 0) return null
            overlap = prepare(next, item, ((window + 1_000) * speed).roundToLong())
        }
        val fade = overlap ?: return skip("Couldn't prepare a second player for this transition.")
        if (fade.from != player.currentMediaItemIndex || fade.to != next || fade.item != item) return skip()
        val incoming = fade.incoming
        if (incoming.playerError != null) return skip("Couldn't preload the next track.")
        if (untilFade > 0) return untilFade.coerceAtMost(250L)
        if (!fade.started) {
            if (untilFade < -200L || incoming.playbackState != Player.STATE_READY) {
                return skip("The next track isn't ready for crossfade.")
            }
            if (!incoming.isCurrentMediaItemSeekable || incoming.duration <= (window + 250) * speed) {
                return skip("The next track is too short or doesn't support seeking.")
            }
        }
        if (incoming.playbackParameters != player.playbackParameters) return skip("Playback speeds don't match.")
        if (!fade.started || fade.paused) {
            fade.started = true
            fade.paused = false
            incoming.play()
        }
        if (!incoming.isPlaying) return skip("Crossfade stopped because the next track stalled.")
        // Silence the primary just before its automatic transition can render the same intro.
        fade.fraction = (-untilFade / (window - 60.0)).coerceIn(0.0, 1.0)
        mix()
        return 20L
    }

    private fun prepare(index: Int, item: MediaItem, limitMs: Long): Overlap? {
        var incoming: ExoPlayer? = null
        return try {
            // Only the service player owns focus. Both AudioTracks use the same session effects.
            incoming = ExoPlayer.Builder(app)
                .setAudioAttributes(player.audioAttributes, false)
                .setHandleAudioBecomingNoisy(true)
                .setWakeMode(C.WAKE_MODE_NONE)
                .build()
            incoming.volume = 0f
            if (player.audioSessionId > 0) incoming.setAudioSessionId(player.audioSessionId)
            incoming.playbackParameters = player.playbackParameters
            // Bound the helper at the source even if the application looper stalls.
            val clip = MediaItem.ClippingConfiguration.Builder().setEndPositionMs(limitMs).build()
            incoming.setMediaItem(item.buildUpon().setClippingConfiguration(clip).build())
            incoming.prepare()
            Overlap(incoming, player.currentMediaItemIndex, index, item)
        } catch (error: RuntimeException) {
            incoming?.release()
            Log.w("AudioRack", "Unable to preload overlap", error)
            null
        }
    }

    private fun handoff() {
        val fade = overlap ?: return
        if (!fade.started || !fade.incoming.isPlaying || player.currentMediaItemIndex != fade.to ||
            player.currentMediaItem != fade.item || !player.isCurrentMediaItemSeekable ||
            !player.playWhenReady || player.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE
        ) return discardOverlap()
        val heard = fade.incoming.currentPosition
        if (heard <= player.currentPosition) return discardOverlap()
        fade.fraction = 1.0
        fade.handoffUntil = SystemClock.elapsedRealtime() + HANDOFF_LIMIT_MS
        mix()
        // Seek only after a matching automatic transition. Manual next must start at zero.
        internalSeek = true
        try {
            player.seekTo(heard)
        } finally {
            internalSeek = false
        }
    }

    private fun bridging(): Boolean {
        val fade = overlap ?: return false
        return SystemClock.elapsedRealtime() < fade.handoffUntil && fade.incoming.isPlaying &&
            player.currentMediaItemIndex == fade.to && player.currentMediaItem == fade.item &&
            player.playWhenReady && player.playbackState == Player.STATE_BUFFERING &&
            player.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE
    }

    private fun mix() {
        val fade = overlap
        val fraction = if (fade == null || fade.paused) 0.0 else fade.fraction
        val angle = fraction * PI / 2
        outputVolume = if (fraction >= 1.0) 0f else level(player.currentMediaItem) * cos(angle).toFloat()
        if (player.volume != outputVolume) player.volume = outputVolume
        if (fade != null) fade.incoming.volume = level(fade.item) * sin(angle).toFloat()
    }

    private fun level(item: MediaItem?): Float {
        if (!options.replayGain || item == null) return baseVolume
        val db = options.adjustmentDb(item.gainDb())
        return baseVolume * 10.0.pow(db / 20.0).toFloat()
    }

    private fun skip(reason: String? = null): Long? {
        discardOverlap()
        settings.fadeNotice.value = reason
        return null
    }

    private fun discardOverlap() {
        val fade = overlap ?: return
        overlap = null
        fade.incoming.volume = 0f
        fade.incoming.pause()
        if (!released) mix()
        fade.incoming.release()
    }

    fun release() {
        detach()
        observer.cancel()
    }

    private fun detach() {
        if (released) return
        released = true
        player.removeListener(this)
        ticker?.cancel()
        discardOverlap()
        player.volume = baseVolume
        player.preloadConfiguration = originalPreload
        effects.release()
        settings.trackGainDb.value = null
        settings.fadeNotice.value = null
    }
}

private fun MediaItem.gainDb(): Float = mediaMetadata.extras?.getFloat("gainDb")
    ?.takeIf { it.isFinite() } ?: 0f

private fun MediaItem.isLocalTrack(): Boolean {
    val config = localConfiguration ?: return false
    return (config.uri.scheme == "file" || config.uri.scheme == "content") &&
        config.drmConfiguration == null && config.adsConfiguration == null &&
        clippingConfiguration == MediaItem.ClippingConfiguration.UNSET
}
