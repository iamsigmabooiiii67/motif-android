package app.motif.lyrics

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaRouter
import android.os.Build
import android.util.Log
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.LongState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import app.motif.playback.Playback
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

private val Context.lyricPrefs by preferencesDataStore("lyric_display")
private val onlineKey = booleanPreferencesKey("online")
private val preloadKey = booleanPreferencesKey("preload")
private val sizeKey = intPreferencesKey("size_sp")
private val bluetoothKey = intPreferencesKey("bluetooth_ms")
private fun delayKey(id: String) = intPreferencesKey("song_ms:$id")

private fun Context.readPrefs() = lyricPrefs.data.catch { error ->
    if (error !is IOException) throw error
    Log.w("MotifLyrics", "Could not read lyric preferences", error)
    emit(emptyPreferences())
}

internal data class LyricSettings(
    val online: Boolean,
    val preload: Boolean,
    val sizeSp: Int,
    val songMs: Int,
    val bluetoothMs: Int,
)

@Composable
internal fun lyricSettings(id: String): LyricSettings? {
    val context = LocalContext.current.applicationContext
    val settings by remember(context, id) {
        val songKey = delayKey(id)
        context.readPrefs().map { prefs ->
            LyricSettings(
                online = prefs[onlineKey] ?: false,
                preload = prefs[preloadKey] ?: true,
                sizeSp = prefs[sizeKey] ?: 28,
                songMs = prefs[songKey] ?: 0,
                bluetoothMs = prefs[bluetoothKey] ?: 0,
            )
        }
    }.collectAsStateWithLifecycle(initialValue = null)
    return settings
}

private fun CoroutineScope.update(context: Context, change: (MutablePreferences) -> Unit) {
    launch {
        try {
            context.lyricPrefs.edit { change(it) }
        } catch (_: IOException) {
            Toast.makeText(context, "Could not save lyric settings", Toast.LENGTH_LONG).show()
        }
    }
}

/** Opt-in shared by the app settings, lyric display and manual search. */
@Composable
fun LyricsPreference() {
    val context = LocalContext.current.applicationContext
    val scope = LocalLifecycleOwner.current.lifecycleScope
    val online by remember(context) {
        context.readPrefs().map { it[onlineKey] ?: false }
    }.collectAsStateWithLifecycle(initialValue = false)
    SettingsSwitch(
        title = "Online lyrics",
        detail = "Send song titles, artists, albums, duration and searches to LRCLIB to find lyrics.",
        checked = online,
    ) { value -> scope.update(context) { it[onlineKey] = value } }
}

/** Warm only the upcoming queue window. Seeking and play/pause do not restart the work. */
@Composable
fun PrefetchLyrics(playback: Playback) {
    val context = LocalContext.current.applicationContext
    LaunchedEffect(playback, context) {
        val store = LyricsStore.get(context)
        combine(playback.state, context.readPrefs()) { state, prefs ->
            val upcoming = if (state.current == null || prefs[preloadKey] == false) {
                emptyList()
            } else {
                val start = state.index + 1
                state.queue.subList(start, minOf(start + 3, state.queue.size))
                    .distinctBy { it.id }.filterNot { it.id == state.current?.id }
            }
            Triple(state.current?.id, upcoming, prefs[onlineKey] ?: false)
        }.distinctUntilChanged().collectLatest { (_, upcoming, online) ->
            if (upcoming.isEmpty()) return@collectLatest
            delay(350)
            for (track in upcoming) {
                currentCoroutineContext().ensureActive()
                try {
                    store.lookup(track, online)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    Log.w("MotifLyrics", "Skipping prefetch: ${error.javaClass.simpleName}")
                }
            }
        }
    }
}

@Composable
internal fun bluetoothAudio(): Boolean {
    val context = LocalContext.current.applicationContext
    var active by remember { mutableStateOf(false) }
    DisposableEffect(context) {
        val router = context.getSystemService(MediaRouter::class.java)
        val audio = context.getSystemService(AudioManager::class.java)
        val music = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
        fun readRoute() {
            // A paired headset can be connected while the selected output is still the speaker.
            if (Build.VERSION.SDK_INT >= 33) {
                val devices = audio?.getAudioDevicesForAttributes(music).orEmpty()
                if (devices.isNotEmpty()) {
                    active = devices.any {
                        when (it.type) {
                            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                            AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER,
                            AudioDeviceInfo.TYPE_BLE_BROADCAST, AudioDeviceInfo.TYPE_HEARING_AID -> true
                            else -> false
                        }
                    }
                    return
                }
            }
            active = router?.getSelectedRoute(MediaRouter.ROUTE_TYPE_LIVE_AUDIO)?.deviceType ==
                MediaRouter.RouteInfo.DEVICE_TYPE_BLUETOOTH
        }
        val callback = object : MediaRouter.SimpleCallback() {
            override fun onRouteSelected(router: MediaRouter, type: Int, info: MediaRouter.RouteInfo) = readRoute()
            override fun onRouteChanged(router: MediaRouter, info: MediaRouter.RouteInfo) = readRoute()
        }
        router?.addCallback(MediaRouter.ROUTE_TYPE_LIVE_AUDIO, callback)
        readRoute()
        onDispose { router?.removeCallback(callback) }
    }
    return active
}

@Composable
internal fun LyricControls(id: String, settings: LyricSettings, bluetooth: Boolean, lines: List<Line>, position: LongState) {
    val context = LocalContext.current.applicationContext
    val scope = LocalLifecycleOwner.current.lifecycleScope
    if (lines.isNotEmpty()) {
        val delayMs = settings.songMs + if (bluetooth) settings.bluetoothMs else 0
        val current by remember(lines, position, delayMs) {
            derivedStateOf { Lrc.indexAt(lines, position.longValue - delayMs) }
        }
        Text(
            lines.getOrNull(current)?.text?.ifBlank { "Instrumental break" } ?: "Waiting for the first line",
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
    Column(
        Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            "Lyric size",
            style = MaterialTheme.typography.titleLarge,
            fontSize = settings.sizeSp.sp,
            lineHeight = (settings.sizeSp * 1.25f).sp,
        )
        Adjustment("lyric size", sizeKey, settings.sizeSp, 28, 18..44, 2, "sp")
        HorizontalDivider()
        Text("Timing", style = MaterialTheme.typography.titleLarge)
        Text(
            "Use minus to show lyrics earlier or plus to show them later, in 100 ms steps.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text("This song", style = MaterialTheme.typography.titleMedium)
        Adjustment("song delay", delayKey(id), settings.songMs, 0, -60_000..60_000, 100, "ms")
        Text("Bluetooth delay", style = MaterialTheme.typography.titleMedium)
        Text(
            if (bluetooth) "Active for all songs on this output." else "Only applies during Bluetooth playback.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Adjustment("Bluetooth delay", bluetoothKey, settings.bluetoothMs, 0, -5000..5000, 100, "ms")
        HorizontalDivider()
        LyricsPreference()
        SettingsSwitch(
            "Prepare the next 3 songs",
            if (settings.online) "Look ahead in the queue using local and online lyrics." else "Look ahead using local lyrics only.",
            settings.preload,
        ) { value -> scope.update(context) { it[preloadKey] = value } }
    }
}

@Composable
private fun SettingsSwitch(title: String, detail: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .toggleable(checked, role = Role.Switch, onValueChange = onChange).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked, onCheckedChange = null)
    }
}

@Composable
private fun Adjustment(
    name: String,
    key: Preferences.Key<Int>,
    value: Int,
    default: Int,
    range: IntRange,
    step: Int,
    unit: String,
) {
    val context = LocalContext.current.applicationContext
    val scope = LocalLifecycleOwner.current.lifecycleScope
    fun adjust(delta: Int) {
        scope.update(context) { prefs -> prefs[key] = ((prefs[key] ?: default) + delta).coerceIn(range) }
    }
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedIconButton(
            onClick = { adjust(-step) },
            enabled = value > range.first,
            modifier = Modifier.size(48.dp).semantics { contentDescription = "Decrease $name by $step $unit" },
        ) { Text("−", Modifier.clearAndSetSemantics {}, fontSize = 22.sp) }
        val sign = if (value > 0 && default == 0) "+" else ""
        Text(
            "$sign$value $unit",
            Modifier.weight(1f).clearAndSetSemantics { contentDescription = "$name: $value $unit" },
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
        )
        OutlinedIconButton(
            onClick = { adjust(step) },
            enabled = value < range.last,
            modifier = Modifier.size(48.dp).semantics { contentDescription = "Increase $name by $step $unit" },
        ) { Text("+", Modifier.clearAndSetSemantics {}, fontSize = 22.sp) }
        IconButton(
            onClick = { scope.update(context) { it.remove(key) } },
            modifier = Modifier.size(48.dp),
            enabled = value != default,
        ) { Icon(Icons.Default.Refresh, "Reset $name") }
    }
}
