package app.motif.playback

import android.media.audiofx.AudioEffect
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.util.Log

internal data class AudioBands(val centers: List<Int>, val rangeDb: IntRange) {
    fun level(options: AudioOptions, center: Int): Int =
        (options.levelsDb[center] ?: 0).coerceIn(rangeDb)
}

internal enum class BassSupport { Unavailable, Fixed, Adjustable }

internal data class AudioSupport(
    val hasSession: Boolean = false,
    val bands: AudioBands? = null,
    val bass: BassSupport = BassSupport.Unavailable,
)

internal class AudioEffects(private val settings: AudioSettings) {
    private var session = 0
    private var equalizer: Equalizer? = null
    private var bass: BassBoost? = null
    private var options = AudioOptions()
    private val controlListener = AudioEffect.OnControlStatusChangeListener { effect, _ ->
        if (effect === equalizer || effect === bass) configure()
    }

    fun apply(sessionId: Int, next: AudioOptions) {
        val reconnect = sessionId != session
        if (reconnect) {
            release()
            if (sessionId <= 0) return
            session = sessionId
            equalizer = attach { Equalizer(0, sessionId) }
            bass = attach { BassBoost(0, sessionId) }
        }
        val previous = options
        options = next
        configure(if (reconnect) null else previous)
    }

    private fun configure(previous: AudioOptions? = null) {
        if (session <= 0) return
        val current = settings.support.value
        val eqChanged = previous == null || previous.equalizer != options.equalizer || previous.levelsDb != options.levelsDb
        val bassChanged = previous == null || previous.bassBoost != options.bassBoost ||
            previous.strengthPercent != options.strengthPercent
        settings.support.value = AudioSupport(
            hasSession = true,
            bands = if (eqChanged) configureBands(previous) else current.bands,
            bass = if (bassChanged) configureBass(previous) else current.bass,
        )
    }

    private fun configureBands(previous: AudioOptions?): AudioBands? {
        val eq = equalizer ?: return null
        return try {
            if (!eq.hasControl()) return null
            val layout = settings.support.value.bands ?: eq.layout()
            if (options.equalizer) {
                layout.centers.forEachIndexed { index, center ->
                    val db = layout.level(options, center)
                    if (previous == null || !previous.equalizer || layout.level(previous, center) != db) {
                        eq.setBandLevel(index.toShort(), (100 * db).toShort())
                    }
                }
            }
            if (previous?.equalizer != options.equalizer) eq.enable(options.equalizer)
            layout
        } catch (error: RuntimeException) {
            discard(eq, error)
            equalizer = null
            null
        }
    }

    private fun configureBass(previous: AudioOptions?): BassSupport {
        val effect = bass ?: return BassSupport.Unavailable
        return try {
            if (!effect.hasControl()) return BassSupport.Unavailable
            if (options.bassBoost && effect.strengthSupported) {
                effect.setStrength((options.strengthPercent * 10).toShort())
            }
            if (previous?.bassBoost != options.bassBoost) effect.enable(options.bassBoost)
            if (effect.strengthSupported) BassSupport.Adjustable else BassSupport.Fixed
        } catch (error: RuntimeException) {
            discard(effect, error)
            bass = null
            BassSupport.Unavailable
        }
    }

    private fun AudioEffect.enable(value: Boolean) {
        check(setEnabled(value) == AudioEffect.SUCCESS && getEnabled() == value)
    }

    private fun Equalizer.layout(): AudioBands {
        val limits = bandLevelRange
        val db = (limits[0] / 100)..(limits[1] / 100)
        val count = numberOfBands.toInt()
        check(count in 1..64 && 0 in db && db.first < db.last)
        val centers = List(count) { getCenterFreq(it.toShort()) }
        check(centers.all { it > 0 } && centers.distinct().size == count)
        return AudioBands(centers, db)
    }

    private fun <T : AudioEffect> attach(create: () -> T): T? {
        var effect: T? = null
        return try {
            effect = create()
            effect.setControlStatusListener(controlListener)
            effect
        } catch (error: RuntimeException) {
            discard(effect, error)
            null
        }
    }

    fun release() {
        session = 0
        discard(equalizer)
        discard(bass)
        equalizer = null
        bass = null
        settings.support.value = AudioSupport()
    }

    private fun discard(effect: AudioEffect?, failure: RuntimeException? = null) {
        if (failure != null) Log.w("AudioEffects", "Audio effect unavailable", failure)
        if (effect == null) return
        try {
            effect.setControlStatusListener(null)
            if (effect.hasControl()) effect.setEnabled(false)
        } catch (error: RuntimeException) {
            Log.w("AudioEffects", "Lost control of audio effect", error)
        } finally {
            effect.release()
        }
    }
}
