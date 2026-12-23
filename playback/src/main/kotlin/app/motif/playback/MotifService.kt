package app.motif.playback

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.MediaStyleNotificationHelper
import app.motif.library.Library
import app.motif.library.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(UnstableApi::class)
class MotifService : MediaLibraryService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val restored = CompletableDeferred<Unit>()
    private lateinit var player: ExoPlayer
    private lateinit var session: MediaLibrarySession
    private lateinit var rack: AudioRack
    private lateinit var widget: Player.Listener
    private lateinit var store: QueueStore
    private lateinit var library: Library
    private var hadQueue = false
    private var counted = false
    private var consecutiveSkips = 0
    private var checkpointJob: Job? = null
    private var timer: Job? = null
    private var sleepLabel: String? = null
    private var issue: String? = null

    override fun onCreate() {
        super.onCreate()
        library = Library.get(this)
        store = QueueStore(this)
        val music = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()
        player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(YouTubeResolver(this).mediaSourceFactory())
            .setAudioAttributes(music, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
            .build()
        val queue = QueuePlayer(player, ::readyForPlayback)
        val callbacks = MotifSession(scope, MediaCatalog(library), packageManager, restored, ::setSleep)
        val openPlayer = Intent(WidgetProvider.ACTION_OPEN_PLAYER)
            .setClassName(this, "app.motif.player.MainActivity")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        session = MediaLibrarySession.Builder(this, queue, callbacks)
            .setSessionActivity(PendingIntent.getActivity(
                this, 0, openPlayer, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            ))
            .build()
        setListener(object : MediaSessionService.Listener {
            override fun onForegroundServiceStartNotAllowedException() {
                foregroundDenied()
            }
        })
        player.addListener(events)
        rack = AudioRack(this, player, scope)
        widget = WidgetSync.attach(this, player)
        scope.launch { store.error.collect { publishExtras() } }
        scope.launch { restore(queue) }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession = session

    private suspend fun restore(queue: QueuePlayer) {
        try {
            val saved = store.read() ?: return
            if (saved.ids.isEmpty()) return
            val (resolved, items) = withContext(Dispatchers.Default) {
                val tracks = library.tracks.first().associateBy(Track::id)
                val result = saved.resolve(tracks) ?: return@withContext null
                result to result.tracks.map { it.mediaItem() }
            } ?: return
            if (player.mediaItemCount == 0) {
                // Leave the player idle until an explicit play request, including at device boot.
                queue.restore(items, resolved.head, resolved.order)
                counted = resolved.head.counted
                hadQueue = true
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("MotifService", "Unable to restore playback", e)
            issue = "Couldn't restore the saved queue. Select a song to start again."
            publishExtras()
        } finally {
            restored.complete(Unit)
        }
    }

    private val events = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            counted = false
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) consecutiveSkips = 0
            val online = mediaItem?.isYouTubeSong() == true
            player.setWakeMode(if (online) C.WAKE_MODE_NETWORK else C.WAKE_MODE_LOCAL)
            if (mediaItem == null) {
                player.pause()
                player.stop()
                setSleep(0)
                return
            }
            if (!player.pauseAtEndOfMediaItems) return
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO || reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) {
                player.pause()
            }
            setSleep(0)
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_IDLE && player.playWhenReady && skipUnavailableStream()) return
            // Media buttons toggle playWhenReady, which ExoPlayer retains after errors and at EOF.
            if (playbackState == Player.STATE_ENDED || playbackState == Player.STATE_IDLE) {
                if (player.playWhenReady) player.pause()
            }
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) {
                setSleep(0)
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            checkpointJob?.cancel()
            if (!isPlaying) return
            consecutiveSkips = 0
            issue = null
            publishExtras()
            checkpointJob = scope.launch {
                while (isActive) {
                    delay(5_000L)
                    save()
                }
            }
        }

        override fun onEvents(player: Player, events: Player.Events) {
            if (player.playbackState == Player.STATE_ENDED) counted = false
            if (player.isPlaying && !counted) {
                player.currentMediaItem?.let { item ->
                    counted = true
                    recordPlay(item.queueTrack())
                }
            }
            val changed = events.containsAny(
                Player.EVENT_TIMELINE_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION,
                Player.EVENT_POSITION_DISCONTINUITY, Player.EVENT_PLAYBACK_STATE_CHANGED,
                Player.EVENT_PLAY_WHEN_READY_CHANGED, Player.EVENT_IS_PLAYING_CHANGED,
                Player.EVENT_PLAYBACK_PARAMETERS_CHANGED, Player.EVENT_REPEAT_MODE_CHANGED,
                Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED,
            )
            if (changed) save()
        }
    }

    private fun skipUnavailableStream(): Boolean {
        val error = player.playerError ?: return false
        val item = player.currentMediaItem ?: return false
        if (error.type != ExoPlaybackException.TYPE_SOURCE || !item.isYouTubeSong() ||
            error.errorCode == PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE ||
            player.pauseAtEndOfMediaItems || player.repeatMode == Player.REPEAT_MODE_ONE ||
            player.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE || consecutiveSkips >= 2
        ) return false

        // Never wrap a failed queue, even in repeat-all. Bound consecutive attempts when offline.
        val next = player.currentTimeline.getNextWindowIndex(
            player.currentMediaItemIndex, Player.REPEAT_MODE_OFF, player.shuffleModeEnabled,
        )
        if (next == C.INDEX_UNSET || !readyForPlayback()) return false
        consecutiveSkips++
        issue = "Skipped a track. ${error.explanation(item)}"
        publishExtras()
        player.seekToDefaultPosition(next)
        player.prepare()
        return true
    }

    private fun recordPlay(track: Track) {
        scope.launch {
            try {
                library.recordPlay(track)
                session.notifyChildrenChanged(RECENT, Int.MAX_VALUE, null)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                issue = "Couldn't update listening history."
                publishExtras()
            }
        }
    }

    private fun save() {
        if (!restored.isCompleted || (!hadQueue && player.mediaItemCount == 0)) return
        store.save(player, counted)
        hadQueue = player.mediaItemCount > 0
    }

    private fun setSleep(minutes: Int) {
        timer?.cancel()
        timer = null
        player.pauseAtEndOfMediaItems = minutes == -1 && player.mediaItemCount > 0
        if (minutes <= 0) {
            sleepLabel = if (player.pauseAtEndOfMediaItems) "End of track" else null
            publishExtras()
            return
        }
        val deadline = SystemClock.elapsedRealtime() + minutes * 60_000L
        timer = scope.launch {
            while (true) {
                val remaining = deadline - SystemClock.elapsedRealtime()
                if (remaining <= 0) break
                sleepLabel = "${(remaining + 59_999L) / 60_000L} min left"
                publishExtras()
                delay((remaining - 1) % 60_000L + 1)
            }
            player.pause()
            sleepLabel = null
            publishExtras()
        }
    }

    private fun publishExtras() {
        session.sessionExtras = Bundle().apply {
            putString(SLEEP_LABEL, sleepLabel)
            putString(SERVICE_ERROR, issue ?: store.error.value)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val result = super.onStartCommand(intent, flags, startId)
        if (intent?.action == Intent.ACTION_MEDIA_BUTTON && !isPlaybackOngoing && player.mediaItemCount == 0) {
            // MediaButtonReceiver starts an FGS before the disk read. A missing file or empty
            // library can otherwise leave it without any notification until Android kills it.
            startResumption(startId)
        }
        return result
    }

    private fun startResumption(startId: Int) {
        if (!startPlaybackForeground()) {
            stopSelfResult(startId)
            return
        }
        scope.launch {
            restored.await()
            if (player.mediaItemCount == 0 && !isPlaybackOngoing) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelfResult(startId)
            }
        }
    }

    private fun readyForPlayback(): Boolean {
        // On Android 15+ a widget or car can start playback before Media3's first notification.
        // The service must already be foreground when ExoPlayer requests audio focus.
        if (Build.VERSION.SDK_INT < 35 || foregroundServiceType != 0) return true
        return startPlaybackForeground()
    }

    private fun startPlaybackForeground(): Boolean {
        val channel = DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID
        getSystemService(NotificationManager::class.java)?.createNotificationChannel(
            NotificationChannel(channel, "Playback", NotificationManager.IMPORTANCE_LOW),
        )
        val metadata = player.currentMediaItem?.mediaMetadata
        val notification = NotificationCompat.Builder(this, channel)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(metadata?.title ?: "Motif")
            .setContentText(metadata?.artist ?: "Restoring queue")
            .setStyle(MediaStyleNotificationHelper.MediaStyle(session))
            .setContentIntent(session.sessionActivity)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .build()
        return try {
            ServiceCompat.startForeground(this, DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID,
                notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            true
        } catch (_: IllegalStateException) {
            foregroundDenied()
            false
        } catch (_: SecurityException) {
            foregroundDenied()
            false
        }
    }

    private fun foregroundDenied() {
        player.pause()
        issue = "Open Motif to resume background playback."
        publishExtras()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        save()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        save()
        clearListener()
        player.removeListener(events)
        player.removeListener(widget)
        WidgetSync.stopped(this)
        rack.release()
        scope.cancel()
        session.release()
        player.release()
        super.onDestroy()
    }
}
