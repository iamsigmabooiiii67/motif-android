package app.motif.playback

import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Process
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSession.ConnectionResult
import androidx.media3.session.MediaSession.ControllerInfo
import androidx.media3.session.MediaSession.MediaItemsWithStartPosition
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures.immediateFuture
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

@OptIn(UnstableApi::class)
internal class MotifSession(
    private val scope: CoroutineScope,
    private val catalog: MediaCatalog,
    private val packages: PackageManager,
    private val restored: Deferred<Unit>,
    private val sleep: (Int) -> Unit,
) : MediaLibrarySession.Callback {
    private val edits = Mutex()
    private val transport = Player.Commands.Builder().addAllReadOnlyCommands().addAll(
        Player.COMMAND_PLAY_PAUSE, Player.COMMAND_PREPARE, Player.COMMAND_STOP,
        Player.COMMAND_SEEK_TO_DEFAULT_POSITION, Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
        Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
        Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_MEDIA_ITEM,
        Player.COMMAND_SEEK_BACK, Player.COMMAND_SEEK_FORWARD, Player.COMMAND_SET_MEDIA_ITEM,
        Player.COMMAND_SET_SHUFFLE_MODE, Player.COMMAND_SET_REPEAT_MODE,
    ).build()
    private val libraryCommands = ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon()
        .remove(SessionCommand.COMMAND_CODE_SESSION_SET_RATING).build()

    override fun onConnectAsync(session: MediaSession, controller: ControllerInfo): ListenableFuture<ConnectionResult> {
        val local = controller.uid == Process.myUid()
        val app = local && !session.isMediaNotificationController(controller)
        val result = ConnectionResult.accept(
            if (app) libraryCommands.buildUpon().add(sleepCommand).build() else libraryCommands,
            if (app) ConnectionResult.DEFAULT_PLAYER_COMMANDS else transport,
        )
        if (!local && !controller.isTrusted) {
            // Auto's package name alone is not proof of identity on a sideloaded device.
            if (!controller.isPackageNameVerified) return immediateFuture(ConnectionResult.reject())
            val signer = when {
                session.isAutoCompanionController(controller) -> "com.google.android.gms"
                session.isAutomotiveController(controller) -> "android"
                else -> return immediateFuture(ConnectionResult.reject())
            }
            return scope.future(Dispatchers.IO) {
                if (packages.checkSignatures(controller.packageName, signer) == PackageManager.SIGNATURE_MATCH) {
                    result
                } else ConnectionResult.reject()
            }
        }
        // Legacy browser binding waits synchronously for this future on the main looper.
        if (!app || controller.controllerVersion == ControllerInfo.LEGACY_CONTROLLER_VERSION) {
            return immediateFuture(result)
        }
        return scope.future {
            restored.await()
            result
        }
    }

    override fun onCustomCommand(
        session: MediaSession,
        controller: ControllerInfo,
        customCommand: SessionCommand,
        args: Bundle,
    ): ListenableFuture<SessionResult> {
        val minutes = args.getInt(SLEEP_MINUTES, Int.MIN_VALUE)
        if (controller.uid != Process.myUid()) return immediateFuture(SessionResult(SessionError.ERROR_PERMISSION_DENIED))
        if (customCommand != sleepCommand) return immediateFuture(SessionResult(SessionError.ERROR_NOT_SUPPORTED))
        if (minutes < -1) return immediateFuture(SessionResult(SessionError.ERROR_BAD_VALUE))
        // Custom commands don't join Media3's player command queue. Wait for the current
        // looper turn and any earlier async selection before arming an end-of-track timer.
        return scope.future(Dispatchers.Main) {
            edits.withLock { sleep(minutes) }
            SessionResult(SessionResult.RESULT_SUCCESS)
        }
    }

    override fun onGetLibraryRoot(
        session: MediaLibrarySession,
        browser: ControllerInfo,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<MediaItem>> {
        val extras = Bundle().apply { putBoolean("android.media.browse.SEARCH_SUPPORTED", true) }
        val options = LibraryParams.Builder().setOffline(true).setExtras(extras).build()
        return immediateFuture(LibraryResult.ofItem(catalog.root, options))
    }

    override fun onGetChildren(
        session: MediaLibrarySession,
        browser: ControllerInfo,
        parentId: String,
        page: Int,
        pageSize: Int,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = scope.future(Dispatchers.Default) {
        LibraryResult.ofItemList(catalog.children(parentId, page, pageSize), params)
    }

    override fun onGetItem(
        session: MediaLibrarySession,
        browser: ControllerInfo,
        mediaId: String,
    ): ListenableFuture<LibraryResult<MediaItem>> = scope.future(Dispatchers.Default) {
        val item = catalog.item(mediaId) ?: return@future LibraryResult.ofError<MediaItem>(SessionError.ERROR_BAD_VALUE)
        LibraryResult.ofItem(item, null)
    }

    override fun onSearch(
        session: MediaLibrarySession,
        browser: ControllerInfo,
        query: String,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<Void>> = scope.future {
        val count = try {
            withContext(Dispatchers.Default) { catalog.search(query).size }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Legacy browsers wait for a notification even if the initial search failed.
            session.notifySearchResultChanged(browser, query, 0, params)
            return@future LibraryResult.ofError<Void>(SessionError.ERROR_IO)
        }
        session.notifySearchResultChanged(browser, query, count, params)
        LibraryResult.ofVoid(params)
    }

    override fun onGetSearchResult(
        session: MediaLibrarySession,
        browser: ControllerInfo,
        query: String,
        page: Int,
        pageSize: Int,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = scope.future(Dispatchers.Default) {
        val items = catalog.search(query).queuePage(page, pageSize).map { it.mediaItem() }
        LibraryResult.ofItemList(items, params)
    }

    override fun onAddMediaItems(
        mediaSession: MediaSession,
        controller: ControllerInfo,
        mediaItems: List<MediaItem>,
    ): ListenableFuture<List<MediaItem>> = scope.future {
        resolve(mediaSession, controller, mediaItems, 0, expand = false).items
    }

    override fun onSetMediaItems(
        mediaSession: MediaSession,
        controller: ControllerInfo,
        mediaItems: List<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
    ): ListenableFuture<MediaItemsWithStartPosition> = scope.future {
        val selection = resolve(mediaSession, controller, mediaItems, startIndex, expand = true)
        val position = if (startPositionMs >= 0) startPositionMs else C.TIME_UNSET
        MediaItemsWithStartPosition(selection.items, selection.start, position)
    }

    private suspend fun resolve(
        session: MediaSession,
        controller: ControllerInfo,
        items: List<MediaItem>,
        start: Int,
        expand: Boolean,
    ): Selection = edits.withLock {
        restored.await()
        try {
            val ownRequest = controller.uid == Process.myUid() && !session.isMediaNotificationController(controller)
            withContext(Dispatchers.Default) { catalog.resolve(items, start, expand, ownRequest) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val error = SessionError(SessionError.ERROR_BAD_VALUE, "Couldn't find this selection in the local library.")
            if (controller.controllerVersion != ControllerInfo.LEGACY_CONTROLLER_VERSION) {
                session.sendError(controller, error)
            }
            throw e
        }
    }

    override fun onPlaybackResumption(
        mediaSession: MediaSession,
        controller: ControllerInfo,
        isForPlayback: Boolean,
    ): ListenableFuture<MediaItemsWithStartPosition> = scope.future {
        restored.await()
        val player = mediaSession.player
        val current = player.currentMediaItem
        if (current == null) return@future MediaItemsWithStartPosition(emptyList(), C.INDEX_UNSET, C.TIME_UNSET)
        val position = player.currentPosition
        if (!isForPlayback) return@future MediaItemsWithStartPosition(listOf(current), 0, position)
        val timeline = player.currentTimeline
        val index = player.currentMediaItemIndex
        val items = withContext(Dispatchers.Default) {
            val window = Timeline.Window()
            List(timeline.windowCount) { timeline.getWindow(it, window).mediaItem }
        }
        if (player.currentTimeline !== timeline || player.currentMediaItemIndex != index) {
            throw CancellationException("Queue changed while resuming")
        }
        MediaItemsWithStartPosition(items, index, position)
    }
}
