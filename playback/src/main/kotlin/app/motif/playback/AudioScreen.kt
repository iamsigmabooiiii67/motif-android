package app.motif.playback

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.Locale
import kotlin.math.roundToInt

/** Live sound controls for the playback service and the current Android audio session. */
@Composable
public fun AudioScreen(onBack: () -> Unit) {
    val app = LocalContext.current.applicationContext
    val settings = remember(app) { AudioSettings.get(app) }
    val saved by settings.options.collectAsStateWithLifecycle()
    val support by settings.support.collectAsStateWithLifecycle()
    val warning by settings.warning.collectAsStateWithLifecycle()
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = 640.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp).padding(top = 8.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            AudioHeader(onBack)
            warning?.let {
                Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
            }
            val options = saved
            if (options == null) {
                CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally))
                return@Column
            }
            EqualizerControls(settings, options, support)
            Column {
                val bass = support.bass
                AudioToggle(
                    title = "Bass boost",
                    description = when {
                        !support.hasSession -> "Start playback to check bass support."
                        bass == BassSupport.Unavailable -> "Bass boost isn't available on this output."
                        bass == BassSupport.Fixed -> "This output uses a fixed boost level."
                        else -> "Give low frequencies more weight."
                    },
                    checked = options.bassBoost,
                    enabled = bass != BassSupport.Unavailable,
                ) { settings.change { copy(bassBoost = it) } }
                if (options.bassBoost && bass == BassSupport.Adjustable) {
                    AudioSlider("Bass strength", options.strengthPercent, "${options.strengthPercent}%", 0..100 step 5) {
                        settings.change { copy(strengthPercent = it) }
                    }
                }
            }
            HorizontalDivider()
            ReplayGainControls(settings, options)
            HorizontalDivider()
            Column {
                AudioToggle(
                    title = "Crossfade",
                    description = "Blend the end of one local track into the start of the next.",
                    checked = options.crossfade,
                ) { settings.change { copy(crossfade = it) } }
                if (options.crossfade) {
                    val seconds = if (options.fadeSeconds == 1) "1 second" else "${options.fadeSeconds} seconds"
                    AudioSlider("Crossfade length", options.fadeSeconds, seconds, 1..12) {
                        settings.change { copy(fadeSeconds = it) }
                    }
                    val notice by settings.fadeNotice.collectAsStateWithLifecycle()
                    notice?.let { AudioNote(it) }
                }
            }
        }
    }
}

@Composable
private fun AudioHeader(onBack: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
        }
        Text(
            "Audio",
            Modifier.weight(1f).padding(horizontal = 8.dp).semantics { heading() },
            style = MaterialTheme.typography.headlineLarge,
        )
        Canvas(Modifier.size(52.dp)) {
            val radius = size.minDimension / 2f
            drawCircle(colors.onSurface, radius)
            for (i in 5..9) {
                drawCircle(colors.surface.copy(alpha = 0.4f), radius * i / 10, style = Stroke(0.75.dp.toPx()))
            }
            drawCircle(colors.primaryContainer, radius * 0.4f, center + Offset(radius * 0.09f, 0f))
            drawCircle(colors.onPrimaryContainer, radius * 0.08f)
        }
    }
}

@Composable
private fun EqualizerControls(settings: AudioSettings, options: AudioOptions, support: AudioSupport) {
    val bands = support.bands
    Surface(
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            AudioToggle(
                title = "Equalizer",
                description = when {
                    !support.hasSession -> "Start playback to check the equalizer."
                    bands == null -> "Android can't provide an equalizer on this output."
                    bands.centers.size == 1 -> "1 band at ${frequency(bands.centers.first())}"
                    else -> "${bands.centers.size} bands from ${frequency(bands.centers.first())} to ${frequency(bands.centers.last())}"
                },
                checked = options.equalizer,
                enabled = bands != null,
            ) { settings.change { copy(equalizer = it) } }
            if (bands == null || !options.equalizer) return@Column
            BandCurve(bands, options)
            for (center in bands.centers) {
                val level = bands.level(options, center)
                val label = if (level > 0) "+$level dB" else "$level dB"
                AudioSlider(frequency(center), level, label, bands.rangeDb) {
                    settings.change { copy(levelsDb = levelsDb + (center to it)) }
                }
            }
            TextButton(
                onClick = { settings.change { copy(levelsDb = levelsDb - bands.centers.toSet()) } },
                enabled = bands.centers.any { bands.level(options, it) != 0 },
                modifier = Modifier.align(Alignment.End).heightIn(min = 48.dp),
            ) { Text("Reset to flat") }
        }
    }
}

@Composable
private fun BandCurve(bands: AudioBands, options: AudioOptions) {
    val colors = MaterialTheme.colorScheme
    Canvas(Modifier.fillMaxWidth().height(80.dp).padding(horizontal = 6.dp, vertical = 12.dp)) {
        val range = bands.rangeDb
        fun y(db: Int) = size.height * (range.last - db) / (range.last - range.first)
        val zero = y(0)
        drawLine(colors.outline, Offset(0f, zero), Offset(size.width, zero), 1.dp.toPx())
        var previous: Offset? = null
        bands.centers.forEachIndexed { index, center ->
            val x = if (bands.centers.size == 1) size.width / 2 else size.width * index / bands.centers.lastIndex
            val point = Offset(x, y(bands.level(options, center)))
            drawLine(colors.outlineVariant, Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
            previous?.let { drawLine(colors.primary, it, point, 2.dp.toPx()) }
            drawCircle(colors.primary, 4.dp.toPx(), point)
            previous = point
        }
    }
}

@Composable
private fun ReplayGainControls(settings: AudioSettings, options: AudioOptions) {
    Column {
        AudioToggle(
            title = "ReplayGain",
            description = "Use track gain tags to even out changes in volume.",
            checked = options.replayGain,
        ) { settings.change { copy(replayGain = it) } }
        if (options.replayGain) {
            AudioSlider("ReplayGain headroom", options.headroomDb, "${options.headroomDb} dB", 0..12) {
                settings.change { copy(headroomDb = it) }
            }
            AudioNote("Headroom lowers all tracks so quieter ones can gain volume up to the original level.")
            val gain by settings.trackGainDb.collectAsStateWithLifecycle()
            gain?.let {
                val applied = options.adjustmentDb(it)
                Text(
                    String.format(Locale.getDefault(), "Track gain: %+.1f dB  ·  Applied: %.1f dB", it, applied),
                    modifier = Modifier.padding(top = 8.dp),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

@Composable
private fun AudioToggle(
    title: String,
    description: String,
    checked: Boolean,
    enabled: Boolean = true,
    onChange: (Boolean) -> Unit,
) {
    val active = enabled && checked
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp)
            .toggleable(value = active, enabled = enabled, role = Role.Switch, onValueChange = onChange)
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            AudioNote(description)
        }
        Switch(checked = active, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
private fun AudioNote(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun AudioSlider(label: String, value: Int, display: String, range: IntProgression, change: (Int) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(top = 8.dp).clearAndSetSemantics { },
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
        Text(display, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
    }
    Slider(
        value = value.toFloat(),
        onValueChange = { change(it.roundToInt()) },
        valueRange = range.first.toFloat()..range.last.toFloat(),
        steps = (range.last - range.first) / range.step - 1,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics {
            contentDescription = label
            stateDescription = display
        },
    )
}

private fun frequency(milliHz: Int): String {
    val hz = milliHz / 1_000.0
    if (hz < 1_000) return "${hz.roundToInt()} Hz"
    return if (milliHz % 1_000_000 == 0) "${milliHz / 1_000_000} kHz"
    else String.format(Locale.getDefault(), "%.2f kHz", hz / 1_000)
}
