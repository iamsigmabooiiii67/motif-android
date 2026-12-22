package app.motif.library

import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Only inspect framed metadata. Audio samples, artwork and lyrics can all contain tag-like text. */
internal class RecordingTags private constructor(private val bytes: ByteArray, private val end: Int) {
    private val data = ByteBuffer.wrap(bytes)
    private val little = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    var isrc: String? = null
        private set
    private var trackGain: Float? = null
    private var albumGain: Float? = null
    private var r128: Float? = null
    val gainDb: Float? get() = trackGain ?: r128 ?: albumGain
    val audioHeader: Boolean get() = end >= 12 && (
        matches(0, "ID3") || matches(0, "fLaC") || matches(0, "OggS") || matches(4, "ftyp") ||
            matches(0, "RIFF") && matches(8, "WAVE") || u8(0) == 255 && u8(1) and 0xe0 == 0xe0
        )

    private fun field(name: String, raw: String) {
        val value = raw.trim('\u0000', ' ', '\t', '\r', '\n', '\uFEFF')
        when (name.trim().uppercase()) {
            "ISRC" -> if (isrcPattern.matches(value)) isrc = value.replace("-", "").uppercase()
            "REPLAYGAIN_TRACK_GAIN" -> trackGain = gain(value) ?: trackGain
            "REPLAYGAIN_ALBUM_GAIN" -> albumGain = gain(value) ?: albumGain
            // Opus uses signed Q7.8 dB relative to -23 LUFS; ReplayGain targets -18 LUFS.
            "R128_TRACK_GAIN" -> value.toShortOrNull()?.let { r128 = it / 256f + 5f }
        }
    }

    private fun u8(at: Int) = bytes[at].toInt() and 255

    private fun matches(at: Int, text: String): Boolean =
        at >= 0 && at <= end - text.length && text.indices.all { u8(at + it) == text[it].code }

    private fun syncSafe(at: Int): Int {
        var result = 0
        for (i in at until at + 4) {
            if (u8(i) >= 128) return -1
            result = (result shl 7) or u8(i)
        }
        return result
    }

    private fun id3(start: Int, limit: Int) {
        if (limit - start < 10 || !matches(start, "ID3")) return
        val version = u8(start + 3)
        val flags = u8(start + 5)
        if (version !in 3..4 || flags and 0x80 != 0) return
        var pos = start + 10
        val stop = minOf(limit, pos + syncSafe(start + 6))
        if (flags and 0x40 != 0) {
            if (stop - pos < 4) return
            val extended = if (version == 4) syncSafe(pos) else data.getInt(pos) + 4
            if (extended !in 4..(stop - pos)) return
            pos += extended
        }
        while (stop - pos >= 10 && u8(pos) != 0) {
            val size = if (version == 4) syncSafe(pos + 4) else data.getInt(pos + 4)
            if (size !in 1..(stop - pos - 10)) return
            val isCode = matches(pos, "TSRC")
            if ((isCode || matches(pos, "TXXX")) && size <= MAX_TEXT && u8(pos + 9) == 0) {
                val encoding = when (u8(pos + 10)) {
                    0 -> Charsets.ISO_8859_1
                    1 -> Charsets.UTF_16
                    2 -> Charsets.UTF_16BE
                    3 -> Charsets.UTF_8
                    else -> return
                }
                val text = String(bytes, pos + 11, size - 1, encoding)
                if (isCode) field("ISRC", text) else if ('\u0000' in text) {
                    field(text.substringBefore('\u0000'), text.substringAfter('\u0000'))
                }
            }
            pos += size + 10
        }
    }

    private fun comments(start: Int, limit: Int) {
        if (limit - start < 8) return
        val vendorLength = little.getInt(start)
        if (vendorLength !in 0..(limit - start - 8)) return
        var pos = start + 4 + vendorLength
        val count = little.getInt(pos)
        pos += 4
        if (count < 0) return
        repeat(minOf(count, 1024)) {
            if (limit - pos < 4) return
            val size = little.getInt(pos)
            pos += 4
            if (size !in 0..(limit - pos)) return
            if (size in 3..MAX_TEXT) {
                val text = String(bytes, pos, size, Charsets.UTF_8)
                if ('=' in text) field(text.substringBefore('='), text.substringAfter('='))
            }
            pos += size
        }
    }

    private fun flac() {
        var pos = 4
        while (end - pos >= 4) {
            val type = u8(pos)
            val size = data.getInt(pos) and 0x00ffffff
            pos += 4
            if (type and 127 == 4) return comments(pos, minOf(end, pos + size))
            if (type and 128 != 0) return
            pos += size
        }
    }

    private fun ogg() {
        var page = 0
        while (end - page >= 27 && matches(page, "OggS")) {
            val count = u8(page + 26)
            val payload = page + 27 + count
            if (payload > end) return
            var next = payload
            for (i in page + 27 until payload) next += u8(i)
            when {
                matches(payload, "OpusTags") -> return comments(payload + 8, minOf(next, end))
                matches(payload, "\u0003vorbis") -> return comments(payload + 7, minOf(next, end))
                !matches(payload, "OpusHead") && !matches(payload, "\u0001vorbis") -> return
            }
            page = next
        }
    }

    private fun wav() {
        var pos = 12
        while (end - pos >= 8) {
            val size = little.getInt(pos + 4)
            if (size < 0) return
            if (matches(pos, "id3 ") || matches(pos, "ID3 ")) {
                return id3(pos + 8, pos + 8 + minOf(size, end - pos - 8))
            }
            if (size > end - pos - 8) return
            pos += 8 + size + (size and 1)
        }
    }

    private fun mp4(start: Int, limit: Int, parent: String) {
        var pos = start
        var name: String? = null
        while (limit - pos >= 8) {
            val size = data.getInt(pos)
            if (size < 8) return
            val box = String(bytes, pos + 4, 4, Charsets.ISO_8859_1)
            val stop = pos + minOf(size, limit - pos)
            when {
                (box == "moov" && parent == "") || (box == "udta" && parent == "moov") ||
                    (box == "ilst" && parent == "meta") || (box == "----" && parent == "ilst") ->
                    mp4(pos + 8, stop, box)
                box == "meta" && (parent == "udta" || parent == "moov") -> mp4(pos + 12, stop, box)
                parent == "----" && size in 13..MAX_TEXT && size <= limit - pos -> {
                    if (box == "name") name = String(bytes, pos + 12, size - 12, Charsets.UTF_8)
                    if (box == "data" && size > 16 && name != null) {
                        field(name, String(bytes, pos + 16, size - 16, Charsets.UTF_8))
                    }
                }
            }
            pos = stop
        }
    }

    companion object {
        private const val MAX_TEXT = 4096
        const val HEADER_BYTES = 128 * 1024
        private val isrcPattern = Regex("[A-Za-z]{2}-?[A-Za-z0-9]{3}-?[0-9]{2}-?[0-9]{5}")
        private val gainPattern = Regex("([+-]?\\d{1,2}(?:\\.\\d+)?)(?:\\s*dB)?", RegexOption.IGNORE_CASE)

        private fun gain(text: String): Float? = gainPattern.matchEntire(text)
            ?.groupValues?.get(1)?.toFloatOrNull()?.takeIf { it in -60f..60f }

        fun read(input: InputStream, buffer: ByteArray): RecordingTags {
            var count = 0
            while (count < buffer.size) {
                val read = input.read(buffer, count, buffer.size - count)
                if (read <= 0) break
                count += read
            }
            return RecordingTags(buffer, count).apply {
                when {
                    matches(0, "ID3") -> id3(0, end)
                    matches(0, "fLaC") -> flac()
                    matches(0, "OggS") -> ogg()
                    matches(0, "RIFF") && matches(8, "WAVE") -> wav()
                    matches(4, "ftyp") -> mp4(0, end, "")
                }
            }
        }
    }
}
