package app.motif.playback

import android.net.Uri
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ShuffleOrder.DefaultShuffleOrder
import app.motif.library.Track
import app.motif.library.youtubeId
import kotlin.random.Random

internal fun Track.mediaItem(): MediaItem {
    require(isPlayableSong())
    val source = Uri.parse(uri)
    val metadata = MediaMetadata.Builder()
        .setTitle(title)
        .setArtist(artist)
        .setAlbumTitle(album)
        .setGenre(genre)
        .setDurationMs(durationMs.takeIf { it > 0 })
        .setArtworkUri(playbackArtwork()?.let(Uri::parse))
        .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
        .setIsPlayable(true)
        .setIsBrowsable(false)
        .setExtras(Bundle().apply { putFloat("gainDb", gainDb.takeIf(Float::isFinite) ?: 0f) })
        .build()
    return MediaItem.Builder()
        .setMediaId(id)
        .setUri(source)
        .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(source).build())
        .setMediaMetadata(metadata)
        .build()
}

// Controller timelines may omit LocalConfiguration. Preserve the slot even during a rescan.
internal fun MediaItem.queueTrack(): Track = Track(
    id = mediaId,
    uri = (requestMetadata.mediaUri ?: localConfiguration?.uri)?.toString().orEmpty(),
    title = mediaMetadata.title?.toString().orEmpty(),
    artist = mediaMetadata.artist?.toString().orEmpty(),
    album = mediaMetadata.albumTitle?.toString().orEmpty(),
    durationMs = mediaMetadata.durationMs ?: 0,
    genre = mediaMetadata.genre?.toString().orEmpty(),
    artwork = mediaMetadata.artworkUri?.toString(),
    gainDb = mediaMetadata.extras?.getFloat("gainDb") ?: 0f,
)

internal fun MediaItem.isYouTubeSong() = mediaId.startsWith("youtube:") && queueTrack().youtubeId != null

@OptIn(UnstableApi::class)
internal class QueuePlayer(
    private val engine: ExoPlayer,
    private val readyForPlayback: () -> Boolean,
) : ForwardingPlayer(engine) {
    // Media3 also calls prepare/play after an empty resumption result. Don't take focus for silence.
    override fun prepare() {
        if (engine.mediaItemCount > 0) super.prepare()
    }

    override fun play() {
        if (engine.mediaItemCount > 0 && readyForPlayback()) super.play()
    }

    override fun setPlayWhenReady(playWhenReady: Boolean) {
        if (playWhenReady) play() else pause()
    }

    override fun seekToDefaultPosition() {
        if (engine.playbackState == Player.STATE_ENDED && engine.mediaItemCount > 0) {
            engine.seekToDefaultPosition(engine.currentTimeline.getFirstWindowIndex(engine.shuffleModeEnabled))
        } else {
            super.seekToDefaultPosition()
        }
    }

    override fun setShuffleModeEnabled(shuffleModeEnabled: Boolean) {
        if (shuffleModeEnabled && !engine.shuffleModeEnabled) startShuffleHere()
        super.setShuffleModeEnabled(shuffleModeEnabled)
    }

    override fun setMediaItems(mediaItems: List<MediaItem>, startIndex: Int, startPositionMs: Long) {
        // A headset wake-up can request resumption during restore. Media3 hands back the
        // exact items just installed by restore(); installing them twice loses shuffle order.
        if (startIndex in mediaItems.indices && startIndex == engine.currentMediaItemIndex &&
            mediaItems.size == engine.mediaItemCount && mediaItems[startIndex] === engine.currentMediaItem
        ) return
        super.setMediaItems(mediaItems, startIndex, startPositionMs)
        if (engine.shuffleModeEnabled) startShuffleHere()
        if (engine.playerError != null) prepare()
    }

    override fun removeMediaItem(index: Int) {
        if (index != engine.currentMediaItemIndex || engine.mediaItemCount <= 1) {
            super.removeMediaItem(index)
            return
        }
        // Navigate before deletion: ExoPlayer's automatic replacement can repeat the removed
        // slot in repeat-one mode, or reset to the first slot when removing the tail.
        if (engine.hasNextMediaItem()) {
            engine.seekToNextMediaItem()
        } else {
            engine.pause()
            engine.seekToPreviousMediaItem()
        }
        super.removeMediaItem(index)
        if (engine.playerError != null) prepare()
    }

    override fun addMediaItems(index: Int, mediaItems: List<MediaItem>) {
        val playNext = engine.mediaItemCount > 0 && index == engine.currentMediaItemIndex + 1
        super.addMediaItems(index, mediaItems)
        if (playNext && engine.shuffleModeEnabled && mediaItems.size == 1) {
            val order = engine.currentTimeline.shuffledSlots()
            setOrder(order.prioritize(index, engine.currentMediaItemIndex))
        }
    }

    override fun addMediaItems(mediaItems: List<MediaItem>) {
        val previous = engine.mediaItemCount
        super.addMediaItems(mediaItems)
        if (previous > 0 && engine.shuffleModeEnabled && mediaItems.size == 1) {
            val order = engine.currentTimeline.shuffledSlots()
            setOrder(order.prioritize(previous, order.last { it != previous }))
        }
    }

    fun restore(items: List<MediaItem>, head: Playhead, order: IntArray?) {
        engine.playWhenReady = false
        engine.repeatMode = head.repeatMode
        engine.setPlaybackSpeed(head.speed)
        engine.setMediaItems(items, head.index, head.positionMs)
        if (head.shuffle) {
            if (order == null) startShuffleHere() else setOrder(order)
        }
        engine.shuffleModeEnabled = head.shuffle
    }

    private fun startShuffleHere() {
        if (engine.mediaItemCount < 2) return
        val slots = IntArray(engine.mediaItemCount) { it }
        slots.shuffle()
        setOrder(slots.prioritize(engine.currentMediaItemIndex))
    }

    private fun setOrder(slots: IntArray) {
        engine.shuffleOrder = DefaultShuffleOrder(slots, Random.nextLong())
    }
}
