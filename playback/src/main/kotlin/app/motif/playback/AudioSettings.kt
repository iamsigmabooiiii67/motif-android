package app.motif.playback

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val Context.audioStore by preferencesDataStore(name = "motif_audio")
private val optionsKey = stringPreferencesKey("options")
private val codec = Json { ignoreUnknownKeys = true }

@Serializable
internal data class AudioOptions(
    val equalizer: Boolean = false,
    // Center frequency in mHz, not a band index: outputs can expose different band layouts.
    val levelsDb: Map<Int, Int> = emptyMap(),
    val bassBoost: Boolean = false,
    val strengthPercent: Int = 40,
    val replayGain: Boolean = false,
    val headroomDb: Int = 6,
    val crossfade: Boolean = false,
    val fadeSeconds: Int = 4,
) {
    // Media3 volume stops at unity. Reserve the same headroom on both sides of a transition.
    fun adjustmentDb(gainDb: Float): Float = if (replayGain) (gainDb - headroomDb).coerceAtMost(0f) else 0f
}

internal class AudioSettings private constructor(context: Context) {
    private val store = context.audioStore
    private val values = MutableStateFlow<AudioOptions?>(null)
    val options = values.asStateFlow()
    val warning = MutableStateFlow<String?>(null)
    val support = MutableStateFlow(AudioSupport())
    val trackGainDb = MutableStateFlow<Float?>(null)
    val fadeNotice = MutableStateFlow<String?>(null)

    init {
        // This writer belongs to the application, so navigating away mid-drag keeps the last edit.
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            var saved = load()
            values.value = saved
            values.filterNotNull().collect { next ->
                if (next == saved) return@collect
                try {
                    store.edit { it[optionsKey] = codec.encodeToString(next) }
                    saved = next
                    warning.value = null
                } catch (_: IOException) {
                    warning.value = "Couldn't save audio settings. Changes apply to this session."
                }
                // StateFlow conflates drag events here without cancelling a write in progress.
                delay(120)
            }
        }
    }

    private suspend fun load(): AudioOptions {
        return try {
            val json = store.data.first()[optionsKey] ?: return AudioOptions()
            val options = codec.decodeFromString<AudioOptions>(json)
            options.copy(
                strengthPercent = options.strengthPercent.coerceIn(0, 100),
                headroomDb = options.headroomDb.coerceIn(0, 12),
                fadeSeconds = options.fadeSeconds.coerceIn(1, 12),
            )
        } catch (_: IOException) {
            warning.value = "Couldn't read audio settings. Using defaults."
            AudioOptions()
        } catch (_: IllegalArgumentException) {
            warning.value = "Saved audio settings were unreadable. Using defaults."
            AudioOptions()
        }
    }

    fun change(edit: AudioOptions.() -> AudioOptions) {
        values.update { it?.edit() }
    }

    companion object {
        private var instance: AudioSettings? = null

        @Synchronized
        fun get(context: Context): AudioSettings = instance
            ?: AudioSettings(context.applicationContext).also { instance = it }
    }
}
