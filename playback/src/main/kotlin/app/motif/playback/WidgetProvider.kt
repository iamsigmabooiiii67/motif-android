package app.motif.playback

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.media3.common.Player
import androidx.media3.common.util.Util
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Home-screen controls for the app's single playback session. */
class WidgetProvider : AppWidgetProvider() {
    companion object {
        const val ACTION_OPEN_PLAYER = "app.motif.player.OPEN_PLAYER"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val command = WidgetCommand.entries.firstOrNull { it.action == intent.action }
        if (command == null) {
            super.onReceive(context, intent)
            return
        }
        dispatch(context, command)
    }

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        dispatch(context)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        manager: AppWidgetManager,
        id: Int,
        newOptions: Bundle,
    ) {
        if (Build.VERSION.SDK_INT < 31) dispatch(context)
    }

    override fun onRestored(context: Context, oldWidgetIds: IntArray, newWidgetIds: IntArray) {
        if (Build.VERSION.SDK_INT < 30) return
        val manager = AppWidgetManager.getInstance(context)
        val options = Bundle().apply { putBoolean(AppWidgetManager.OPTION_APPWIDGET_RESTORE_COMPLETED, true) }
        newWidgetIds.forEach { manager.updateAppWidgetOptions(it, options) }
    }

    private fun dispatch(context: Context, command: WidgetCommand? = null) {
        val pending = goAsync()
        val app = context.applicationContext
        CoroutineScope(Dispatchers.Main.immediate).launch {
            try {
                withTimeoutOrNull(8_000L) {
                    if (command == null) {
                        WidgetSync.refresh(app)
                    } else if (!command.send(app)) {
                        Toast.makeText(app, R.string.widget_unavailable, Toast.LENGTH_SHORT).show()
                        WidgetSync.refresh(app)
                    }
                }
            } finally {
                pending.finish()
            }
        }
    }
}

internal enum class WidgetCommand {
    PREVIOUS, PLAY, PAUSE, NEXT;

    val action = "app.motif.playback.widget.$name"

    fun intent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context,
        0,
        Intent(context, WidgetProvider::class.java).setAction(action).addFlags(Intent.FLAG_RECEIVER_FOREGROUND),
        PendingIntent.FLAG_IMMUTABLE,
    )

    suspend fun send(context: Context): Boolean = try {
        withTimeoutOrNull(6_000L) { connectAndSend(context) } == true
    } catch (_: CancellationException) {
        currentCoroutineContext().ensureActive()
        false
    } catch (error: Exception) {
        Log.w("MotifWidget", "Could not reach the playback session", error)
        false
    }

    private suspend fun connectAndSend(context: Context): Boolean {
        val token = withContext(Dispatchers.IO) {
            SessionToken(context, ComponentName(context, MotifService::class.java))
        }
        val future = MediaController.Builder(context, token).buildAsync()
        try {
            val controller = future.await()
            // MotifSession waits for the saved queue before accepting an in-app controller.
            if (!controller.isConnected || controller.currentMediaItem == null) return false
            return when (this) {
                PLAY -> controller.startPlayback()
                PAUSE -> Util.handlePauseButtonAction(controller)
                PREVIOUS, NEXT -> controller.skip()
            }
        } finally {
            // Media3 drains pending commands before unbinding, including on a cold start.
            MediaController.releaseFuture(future)
        }
    }

    private fun MediaController.startPlayback(): Boolean {
        if (playbackState != Player.STATE_ENDED) return Util.handlePlayButtonAction(this)
        if (!isCommandAvailable(Player.COMMAND_SEEK_TO_MEDIA_ITEM) ||
            !isCommandAvailable(Player.COMMAND_GET_TIMELINE) ||
            !isCommandAvailable(Player.COMMAND_PLAY_PAUSE)
        ) return false
        seekToDefaultPosition(currentTimeline.getFirstWindowIndex(shuffleModeEnabled))
        play()
        return true
    }

    private fun MediaController.skip(): Boolean {
        val forward = this@WidgetCommand == NEXT
        val command = if (forward) Player.COMMAND_SEEK_TO_NEXT else Player.COMMAND_SEEK_TO_PREVIOUS
        if (!isCommandAvailable(command)) return false
        val retry = playerError != null
        if (forward) seekToNext() else seekToPrevious()
        if (retry) Util.handlePlayButtonAction(this)
        return true
    }
}
