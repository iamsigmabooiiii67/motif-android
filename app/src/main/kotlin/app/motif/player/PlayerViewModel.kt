package app.motif.player

import android.content.Context
import android.net.Uri
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.Preferences as StorePreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.motif.designsystem.ThemeMode
import app.motif.library.Library
import app.motif.library.MusicScanner
import app.motif.lyrics.LyricsStore
import app.motif.playback.Playback
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import javax.inject.Inject

private val Context.options by preferencesDataStore(
    "appearance",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)
private val themeKey = stringPreferencesKey("theme")
private val dynamicKey = booleanPreferencesKey("dynamic")
private val setupKey = booleanPreferencesKey("setup_complete")

internal data class Preferences(
    val mode: ThemeMode = ThemeMode.System,
    val dynamic: Boolean = false,
    val setupComplete: Boolean = false,
)

private fun StorePreferences.readPreferences() = Preferences(
    mode = ThemeMode.entries.find { it.name == this[themeKey] } ?: ThemeMode.System,
    dynamic = this[dynamicKey] ?: false,
    setupComplete = this[setupKey] ?: false,
)

@HiltViewModel
internal class PlayerViewModel @Inject constructor(
    @ApplicationContext context: Context,
) : ViewModel() {
    private val store = context.options
    private val lyrics = LyricsStore.get(context)
    private val feedback = Channel<String>(Channel.BUFFERED)
    private val expand = Channel<Unit>(Channel.CONFLATED)
    val playerRequests: ReceiveChannel<Unit> = expand
    val messages: ReceiveChannel<String> = feedback
    private val busy = MutableStateFlow(false)
    val transferring: StateFlow<Boolean> = busy
    val library = Library.get(context)
    val playlistLink = PlaylistLink(context, library, viewModelScope)
    private val imports = Channel<Unit>(Channel.CONFLATED)
    val importRequests: ReceiveChannel<Unit> = imports
    val scanner = MusicScanner(context, library)
    val playback = Playback(context)
    private var started = false

    val preferences = store.data.catch { error ->
        if (error !is IOException) throw error
        feedback.send("Couldn't read preferences. Using system colors.")
        emit(emptyPreferences())
    }.map { it.readPreferences() }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    fun connect() {
        if (started) return
        started = true
        viewModelScope.launch {
            playback.state.map { state -> if (state.current == null) state.error else null }
                .distinctUntilChanged().filterNotNull().collect { feedback.send(it) }
        }
        playback.connect()
        scanner.start(viewModelScope)
    }

    fun openPlayer() { expand.trySend(Unit) }
    fun notify(text: String) { feedback.trySend(text) }

    fun sharePlaylist(text: String) {
        if (playlistLink.receive(text)) imports.trySend(Unit)
        else feedback.trySend("Share a public YouTube or YouTube Music playlist link.")
    }

    fun clearLyrics() {
        viewModelScope.launch {
            try {
                lyrics.clear()
                feedback.send("Lyrics cache cleared")
            } catch (_: IOException) {
                feedback.send("Couldn't remove every cached lyric. Try again.")
            }
        }
    }

    fun setTheme(theme: ThemeMode) = change { it.copy(mode = theme) }
    fun setDynamic(enabled: Boolean) = change { it.copy(dynamic = enabled) }
    fun completeSetup() = change { it.copy(setupComplete = true) }

    private fun change(update: (Preferences) -> Preferences) {
        viewModelScope.launch {
            try {
                store.edit { data ->
                    val next = update(data.readPreferences())
                    data[themeKey] = next.mode.name
                    data[dynamicKey] = next.dynamic
                    data[setupKey] = next.setupComplete
                }
            } catch (_: IOException) {
                feedback.send("Couldn't save settings. Check storage and try again.")
            }
        }
    }

    fun transfer(uri: Uri, restore: Boolean) {
        if (!busy.compareAndSet(false, true)) return
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    if (restore) library.restore(uri) else library.backup(uri)
                }
                feedback.send(if (restore) "Library restored" else "Library backed up")
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                feedback.send(if (restore) "Couldn't restore this backup. Check the file and its permissions."
                    else "Couldn't save a backup. Try another location.")
            } finally {
                busy.value = false
            }
        }
    }

    override fun onCleared() {
        playback.release()
        imports.close()
        expand.close()
        feedback.close()
    }
}
