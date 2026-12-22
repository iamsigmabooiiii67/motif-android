package app.motif.player.now

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import app.motif.library.Track
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val BIN_COUNT = 384
private const val DEQUEUE_US = 5_000L

internal suspend fun decodeWaveform(context: Context, track: Track): FloatArray? {
    // Don't run a second decoder through an entire audiobook or open a network stream.
    if (track.durationMs !in 500L..1_800_000L) return null
    val uri = Uri.parse(track.uri)
    if (uri.scheme !in setOf("content", "file") && !track.uri.startsWith('/')) return null
    return withContext(Dispatchers.IO) {
        withTimeoutOrNull(20_000L) {
            try {
                val source = MediaExtractor()
                try {
                    if (uri.scheme == null) source.setDataSource(track.uri)
                    else source.setDataSource(context, uri, null)
                    source.decodeAudio(track.durationMs * 1_000L)
                } finally {
                    source.release()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: IOException) {
                null
            } catch (_: RuntimeException) {
                // Providers can revoke access, and codecs can be unavailable during playback.
                null
            }
        }
    }
}

private suspend fun MediaExtractor.decodeAudio(durationUs: Long): FloatArray? {
    val index = (0 until trackCount).firstOrNull {
        getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
    } ?: return null
    selectTrack(index)
    val format = getTrackFormat(index)
    val mime = format.getString(MediaFormat.KEY_MIME) ?: return null
    val codec = MediaCodec.createDecoderByType(mime)
    try {
        codec.configure(format, null, null, 0)
        codec.start()
        val levels = Envelope(durationUs)
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        while (true) {
            currentCoroutineContext().ensureActive()
            val slot = if (inputDone) -1 else codec.dequeueInputBuffer(0)
            if (slot >= 0) {
                val input = codec.getInputBuffer(slot) ?: return null
                val bytes = readSampleData(input, 0)
                if (bytes < 0) {
                    codec.queueInputBuffer(slot, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    inputDone = true
                } else {
                    codec.queueInputBuffer(slot, 0, bytes, sampleTime, 0)
                    advance()
                }
            }
            val output = codec.dequeueOutputBuffer(info, if (slot < 0) DEQUEUE_US else 0L)
            if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) levels.configure(codec.outputFormat)
            if (output < 0) continue
            try {
                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                    val pcm = codec.getOutputBuffer(output) ?: return null
                    levels.add(pcm.order(ByteOrder.LITTLE_ENDIAN), info)
                }
            } finally {
                codec.releaseOutputBuffer(output, false)
            }
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return levels.finish()
        }
    } finally {
        codec.release()
    }
}

private class Envelope(private val durationUs: Long) {
    private val energy = FloatArray(BIN_COUNT)
    private val samples = IntArray(BIN_COUNT)
    private var channels = 0
    private var rate = 0
    private var bytes = 0

    fun configure(format: MediaFormat) {
        channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        val encoding = if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
            format.getInteger(MediaFormat.KEY_PCM_ENCODING)
        } else AudioFormat.ENCODING_PCM_16BIT
        bytes = when (encoding) {
            AudioFormat.ENCODING_PCM_16BIT -> 2
            AudioFormat.ENCODING_PCM_FLOAT -> 4
            else -> error("Unsupported PCM encoding")
        }
    }

    fun add(pcm: ByteBuffer, info: MediaCodec.BufferInfo) {
        val frameBytes = channels * bytes
        if (frameBytes <= 0 || rate <= 0) return
        // PCM buffers need not align with time bins. Keep the energy of both stereo channels.
        for (frame in 0 until info.size / frameBytes step 7) {
            val timeUs = info.presentationTimeUs + frame * 1_000_000L / rate
            if (timeUs !in 0 until durationUs) continue
            val bin = (timeUs * BIN_COUNT / durationUs).toInt()
            val start = info.offset + frame * frameBytes
            for (channel in 0 until channels) {
                val at = start + channel * bytes
                val amplitude = if (bytes == 2) pcm.getShort(at) / 32768f else pcm.getFloat(at)
                energy[bin] += amplitude * amplitude
                samples[bin]++
            }
        }
    }

    fun finish(): FloatArray? {
        if (samples.count { it > 0 } < BIN_COUNT * .9f) return null
        for (bin in energy.indices) energy[bin] = sqrt(energy[bin] / samples[bin].coerceAtLeast(1))
        val peak = energy.max()
        if (peak <= 0f || !peak.isFinite()) return null
        return FloatArray(BIN_COUNT) { energy[it] / peak }
    }
}
