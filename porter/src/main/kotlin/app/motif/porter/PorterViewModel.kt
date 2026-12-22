package app.motif.porter

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class Progress(
    val label: String,
    val cancellable: Boolean = false,
    val read: Int = 0,
    val total: Int = 0,
)

internal data class PorterState(
    val clientId: String = "",
    val loginUrl: Uri? = null,
    val waiting: Boolean = false,
    val connected: Boolean = false,
    val library: LibraryIndex? = null,
    val draft: Draft? = null,
    val progress: Progress? = null,
    val error: String? = null,
    val notice: String? = null,
)

internal class PorterViewModel(private val context: Context) : ViewModel() {
    private val client = SpotifyClient(SessionVault(context))
    private val library = SpotifyLibrary(client)
    private val ui = MutableStateFlow(PorterState())
    val state = ui.asStateFlow()
    private var started = false
    private var job: Job? = null

    fun open(redirect: Uri?) {
        if (started && (redirect == null || !ui.value.waiting)) return
        val restore = !started
        started = true
        work("Checking your connection") {
            if (restore) client.restore()
            ui.update { it.copy(clientId = client.session?.clientId.orEmpty()) }
            if (redirect != null && client.session !is Session.Connected) client.complete(redirect)
            if (client.session is Session.Connected) loadLibrary()
        }
    }

    fun editClientId(value: String) {
        ui.update { it.copy(clientId = value.trim(), error = null, notice = null) }
    }

    fun connect() {
        val id = ui.value.clientId
        if (!clientIdPattern.matches(id)) return
        work("Opening Spotify") {
            val url = client.authorize(id)
            ui.update { it.copy(loginUrl = url) }
        }
    }

    fun browserOpened(success: Boolean) {
        ui.update { it.copy(loginUrl = null) }
        if (!success) disconnect("Couldn't open Spotify. Install or enable a browser and try again.")
    }

    fun disconnect(error: String? = null) {
        val wasConnected = ui.value.connected
        work("Removing connection") {
            try {
                ui.value.draft?.handle?.close()
            } finally {
                ui.value = PorterState(
                    clientId = if (wasConnected) "" else ui.value.clientId,
                    progress = ui.value.progress,
                    notice = if (wasConnected) "Disconnected. Saved files stay in the folders you chose." else null,
                    error = error,
                )
                client.disconnect()
            }
        }
    }

    fun refresh() = work("Reading your Spotify library") { loadLibrary() }

    private suspend fun loadLibrary() {
        ui.update { it.copy(progress = Progress("Finding your playlists", cancellable = true)) }
        val profile = library.profile()
        ui.update { it.copy(library = profile) }
        val owned = library.playlists(profile.userId, ::report)
        ui.update { it.copy(library = profile.copy(owned = owned)) }
    }

    fun prepare(list: MusicList) {
        val index = ui.value.library ?: return
        work("Preparing ${list.name}", cancellable = true) {
            val draft = library.prepare(context.cacheDir, index, list, ::report)
            addCloseable("draft", draft.handle)
            ui.update { it.copy(draft = draft) }
        }
    }

    fun discard() {
        ui.value.draft?.handle?.close()
        ui.update { it.copy(draft = null, error = null) }
    }

    fun save(uri: Uri?) {
        if (uri == null) return
        val draft = ui.value.draft ?: return showError("The export was interrupted. Select the list again.")
        work("Saving ${draft.list.name}") {
            draft.save(context.contentResolver, uri)
            draft.handle.close()
            val tracks = if (draft.written == 1) "1 track" else "${draft.written} tracks"
            ui.update { it.copy(draft = null, notice = "Saved ${draft.list.name} as JSON ($tracks).") }
        }
    }

    fun showError(message: String) {
        ui.update { it.copy(error = message, notice = null) }
    }

    fun cancel() {
        if (ui.value.progress?.cancellable == true) job?.cancel()
    }

    private fun report(read: Int, total: Int) {
        ui.update { it.copy(progress = it.progress?.copy(read = read, total = total)) }
    }

    private fun work(label: String, cancellable: Boolean = false, action: suspend () -> Unit) {
        if (job?.isCompleted == false) return
        ui.update { it.copy(progress = Progress(label, cancellable), error = null, notice = null) }
        job = viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { action() }
            } catch (e: CancellationException) {
                if (ui.value.progress?.cancellable == true && ui.value.draft != null) discard()
                ui.update { it.copy(notice = "Canceled.") }
                throw e
            } catch (e: PorterError) {
                showError(e.detail)
            } catch (_: IOException) {
                showError("Couldn't prepare the file. Check that your device has free space and try again.")
            } catch (_: Exception) {
                showError("Couldn't complete the request. Try again or reconnect to Spotify.")
            } finally {
                val session = client.session
                ui.update {
                    if (session == null) PorterState(clientId = it.clientId, error = it.error, notice = it.notice)
                    else it.copy(
                        progress = null,
                        waiting = session is Session.Pending,
                        connected = session is Session.Connected,
                    )
                }
            }
        }
    }
}
