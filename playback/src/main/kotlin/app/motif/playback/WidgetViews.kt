package app.motif.playback

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import androidx.annotation.LayoutRes

private enum class WidgetSize(val width: Int, val height: Int, @LayoutRes val layout: Int) {
    COMPACT(244, 48, R.layout.widget_compact),
    STACKED(244, 112, R.layout.widget_player),
    TALL(244, 144, R.layout.widget_player),
    WIDE(336, 144, R.layout.widget_wide),
}

internal class WidgetViews(private val context: Context, private val track: WidgetTrack?) {
    private val status = track?.status
    private val showPause = status == WidgetStatus.PLAYING || status == WidgetStatus.BUFFERING
    private val title = track?.title?.trim()?.take(256)?.ifBlank { context.getString(R.string.widget_untitled) }
        ?: context.getString(R.string.widget_name)
    private val artist = track?.artist?.trim()?.take(256)?.ifBlank { context.getString(R.string.widget_unknown_artist) }
        ?: context.getString(R.string.widget_empty)
    private val label = status?.let { context.getString(it.label) }.orEmpty()
    private val open = PendingIntent.getActivity(
        context,
        0,
        Intent().setClassName(context, "app.motif.player.MainActivity").apply {
            if (track == null) {
                action = Intent.ACTION_MAIN
                addCategory(Intent.CATEGORY_LAUNCHER)
            } else {
                action = WidgetProvider.ACTION_OPEN_PLAYER
            }
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        },
        PendingIntent.FLAG_IMMUTABLE,
    )
    private val action = when {
        track == null -> open
        showPause -> WidgetCommand.PAUSE.intent(context)
        else -> WidgetCommand.PLAY.intent(context)
    }
    private val previous = if (track?.previous == true) WidgetCommand.PREVIOUS.intent(context) else null
    private val next = if (track?.next == true) WidgetCommand.NEXT.intent(context) else null

    fun update(manager: AppWidgetManager, ids: IntArray, cover: Bitmap?) {
        if (Build.VERSION.SDK_INT >= 31) {
            val layouts = WidgetSize.entries.associate { size ->
                SizeF(size.width.toFloat(), size.height.toFloat()) to layout(size, cover)
            }
            manager.updateAppWidget(ids, RemoteViews(layouts))
            return
        }
        for (id in ids) {
            val options = manager.getAppWidgetOptions(id)
            val portrait = sizeFor(
                options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH),
                options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT),
            )
            val landscape = sizeFor(
                options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH),
                options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT),
            )
            val views = if (portrait == landscape) layout(portrait, cover)
            else RemoteViews(layout(landscape, cover), layout(portrait, cover))
            manager.updateAppWidget(id, views)
        }
    }

    private fun sizeFor(width: Int, height: Int): WidgetSize =
        WidgetSize.entries.lastOrNull { width >= it.width && height >= it.height } ?: WidgetSize.COMPACT

    private fun layout(size: WidgetSize, cover: Bitmap?) = RemoteViews(context.packageName, size.layout).apply {
        val description = if (track == null) context.getString(R.string.widget_open_library)
        else context.getString(R.string.widget_open_player, title, artist, label)
        setContentDescription(android.R.id.background, description)
        setOnClickPendingIntent(android.R.id.background, open)
        setTextViewText(R.id.widget_title, title)
        setTextViewText(R.id.widget_artist, artist)
        setTextViewText(R.id.widget_status, label)
        val showLabel = track != null && (size == WidgetSize.TALL || size == WidgetSize.WIDE)
        setViewVisibility(R.id.widget_status, if (showLabel) View.VISIBLE else View.GONE)
        if (size != WidgetSize.COMPACT) {
            if (cover == null) setImageViewResource(R.id.widget_cover, R.drawable.widget_record)
            else setImageViewBitmap(R.id.widget_cover, cover)
        }

        val icon = when {
            track == null -> R.drawable.widget_open
            showPause -> R.drawable.widget_pause
            else -> R.drawable.widget_play
        }
        setImageViewResource(R.id.widget_action, icon)
        setContentDescription(R.id.widget_action, context.getString(status?.button ?: R.string.widget_open_library))
        setOnClickPendingIntent(R.id.widget_action, action)
        skipButton(R.id.widget_previous, previous)
        skipButton(R.id.widget_next, next)
    }

    private fun RemoteViews.skipButton(id: Int, intent: PendingIntent?) {
        setViewVisibility(id, if (track == null) View.GONE else View.VISIBLE)
        setBoolean(id, "setEnabled", intent != null)
        setOnClickPendingIntent(id, intent)
    }
}
