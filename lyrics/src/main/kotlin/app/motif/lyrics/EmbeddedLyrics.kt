package app.motif.lyrics

import app.motif.library.Track
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStream
import java.nio.ByteBuffer

internal const val MAX_LYRIC_BYTES = 512 * 1024

internal object EmbeddedLyrics {
    private const val MAX_TAG_BYTES = 32 * 1024 * 1024
    private const val OGG = 0x4f676753
    private val fields = setOf("LYRICS", "SYNCEDLYRICS", "UNSYNCEDLYRICS", "SYNCHRONIZEDLYRICS", "UNSYNCHRONIZEDLYRICS", "LRC")
    private val lyricFrames = setOf("ULT", "SLT", "TXX", "USLT", "SYLT", "TXXX")

    fun read(input: InputStream, track: Track): Sheet? {
        val stream = DataInputStream(input.buffered())
        return try {
            val header = stream.readInt()
            when {
                header ushr 8 == 0x494433 -> id3(stream, header and 255, track)
                header == 0x664c6143 -> flac(stream, track)
                header == OGG -> ogg(stream, track)
                else -> null
            }
        } catch (_: EOFException) {
            null
        }
    }

    private fun id3(input: DataInputStream, version: Int, track: Track): Sheet? {
        if (version !in 2..4) return null
        input.readUnsignedByte() // Revision
        val flags = input.readUnsignedByte()
        var left = input.readInt().syncSafe()
        if (left !in 1..MAX_TAG_BYTES) return null
        val unsync = flags and 0x80 != 0
        // Before ID3v2.4, frame lengths refer to the decoded tag, not the bytes on disk.
        val data = if (unsync && version < 4) {
            if (left > 4 * 1024 * 1024) return null
            val tag = input.bytes(left).restoreSync()
            left = tag.size
            DataInputStream(tag.inputStream())
        } else input
        if (flags and 0x40 != 0) {
            if (version == 2 || left < 4) return null
            val size = if (version == 4) data.readInt().syncSafe() - 4 else data.readInt()
            if (size !in 0..left - 4) return null
            data.skipFully(size)
            left -= size + 4
        }
        val headerBytes = if (version == 2) 6 else 10
        var best: Sheet? = null
        repeat(4_096) {
            if (left < headerBytes) return best
            val key = String(data.bytes(if (version == 2) 3 else 4), Charsets.US_ASCII)
            if (key.first() == '\u0000') return best
            val size = when (version) {
                2 -> data.uint24()
                3 -> data.readInt()
                else -> data.readInt().syncSafe()
            }
            val format = if (version == 2) 0 else data.readUnsignedShort() and 255
            if (size !in 0..left - headerBytes) return best
            left -= size + headerBytes
            val encoded = format and (if (version == 4) 0x0c else 0xc0) != 0
            if (key !in lyricFrames || encoded || size !in 1..MAX_LYRIC_BYTES) {
                data.skipFully(size)
                return@repeat
            }
            var frame = data.bytes(size)
            if (version == 4 && (unsync || format and 2 != 0)) frame = frame.restoreSync()
            val group = format and (if (version == 4) 0x40 else 0x20) != 0
            val prefix = (if (group) 1 else 0) + (if (version == 4 && format and 1 != 0) 4 else 0)
            if (frame.size <= prefix) return@repeat
            val sheet = id3Frame(key, frame, prefix, track) ?: return@repeat
            if (best == null || sheet.lines.isNotEmpty()) best = sheet
            if (key.startsWith('S') && sheet.lines.isNotEmpty()) return sheet
        }
        return best
    }

    private fun id3Frame(key: String, frame: ByteArray, start: Int, track: Track): Sheet? {
        val encoding = frame[start].toInt()
        if (encoding !in 0..3) return null
        val userText = key.startsWith('T')
        val synced = key.startsWith('S')
        val description = start + when {
            userText -> 1
            synced -> 6
            else -> 4
        }
        if (description >= frame.size) return null
        val text = Id3Text(frame, encoding, description)
        val label = text.read() ?: return null
        if (userText && !isLyrics(label)) return null
        if (!synced) {
            val raw = text.read(toEnd = true)?.trimEnd('\u0000')?.replace('\u0000', '\n') ?: return null
            return track.localSheet(raw, "Embedded · ID3")
        }
        val unit = frame[start + 4].toInt()
        val type = frame[start + 5].toInt()
        if (unit !in 1..2 || type !in 0..1) return null
        val cues = ArrayList<Word>()
        while (text.position < frame.size && cues.size < 20_000) {
            val token = text.read() ?: return null
            if (text.position + 4 > frame.size) return null
            val time = ByteBuffer.wrap(frame, text.position, 4).int.toLong() and 0xffffffffL
            text.position += 4
            cues += Word(time, token)
        }
        val lines = syltLines(cues)
        val plain = lines.plainText().ifBlank { return null }
        // Unit 1 counts MPEG frames; displaying those as milliseconds would desync the track.
        val timed = if (unit == 2 && cues.inTimeOrder()) lines else emptyList()
        return Sheet(track.title, track.artist, plain, timed, source = "Embedded · ID3")
    }

    private fun syltLines(cues: List<Word>): List<Line> {
        val hasBreaks = cues.any { '\n' in it.text || '\r' in it.text }
        if (!hasBreaks && cues.none { it.text.startsWith(' ') || it.text.endsWith(' ') }) {
            return cues.map { Line(it.timeMs, it.text) }
        }
        val lines = mutableListOf<Line>()
        val words = mutableListOf<Word>()
        fun flush() {
            if (words.isEmpty()) return
            lines += Line(words.first().timeMs, words.joinToString("") { it.text }, words.toList())
            words.clear()
        }
        for (cue in cues) {
            if (!hasBreaks && words.isNotEmpty() && cue.timeMs - words.last().timeMs > 2_000) flush()
            cue.text.lineSequence().forEachIndexed { i, part ->
                if (i > 0) flush()
                if (part.isNotEmpty()) words += Word(cue.timeMs, part)
            }
        }
        flush()
        return lines
    }

    private class Id3Text(val bytes: ByteArray, val encoding: Int, var position: Int) {
        private val width = if (encoding == 1 || encoding == 2) 2 else 1
        private var charset = when (encoding) {
            0 -> Charsets.ISO_8859_1
            3 -> Charsets.UTF_8
            else -> Charsets.UTF_16BE
        }

        fun read(toEnd: Boolean = false): String? {
            val start = position
            if (encoding == 1 && start + 2 <= bytes.size) {
                // Some encoders only include a byte order mark on the first string.
                val bom = ByteBuffer.wrap(bytes, start, 2).short.toInt() and 0xffff
                if (bom == 0xfffe) charset = Charsets.UTF_16LE
                if (bom == 0xfeff) charset = Charsets.UTF_16BE
            }
            if (toEnd) {
                position = bytes.size
            } else {
                while (position + width <= bytes.size) {
                    if (bytes[position] == 0.toByte() && (width == 1 || bytes[position + 1] == 0.toByte())) break
                    position += width
                }
                if (position + width > bytes.size) return null
            }
            val result = String(bytes, start, position - start, charset).removePrefix("\uFEFF")
            if (!toEnd) position += width
            return result
        }
    }

    private fun flac(data: DataInputStream, track: Track): Sheet? {
        var left = MAX_TAG_BYTES
        repeat(1_024) {
            val header = data.readUnsignedByte()
            val size = data.uint24()
            left -= size + 4
            if (left < 0) return null
            if (header and 0x7f == 4) return comments(data, size, track)
            if (header and 0x80 != 0) return null
            data.skipFully(size)
        }
        return null
    }

    private fun ogg(data: DataInputStream, track: Track): Sheet? {
        val packet = ByteArrayOutputStream()
        var first = true
        repeat(32) { page ->
            if (page > 0 && data.readInt() != OGG) return null
            if (data.readUnsignedByte() != 0) return null
            data.skipFully(21)
            val lacing = data.bytes(data.readUnsignedByte())
            for (segment in lacing) {
                val length = segment.toInt() and 255
                if (first) data.skipFully(length) else packet.write(data.bytes(length))
                if (length == 255) continue
                if (first) {
                    first = false
                    continue
                }
                val bytes = packet.toByteArray()
                if (bytes.size < 8) return null
                val tag = String(bytes, 0, 8, Charsets.US_ASCII)
                val start = when {
                    tag.startsWith("\u0003vorbis") -> 7
                    tag == "OpusTags" -> 8
                    else -> return null
                }
                val size = bytes.size - start
                return comments(DataInputStream(bytes.inputStream(start, size)), size, track)
            }
        }
        return null
    }

    private fun comments(data: DataInputStream, size: Int, track: Track): Sheet? {
        if (size < 8) return null
        val vendor = Integer.reverseBytes(data.readInt())
        if (vendor !in 0..size - 8) return null
        data.skipFully(vendor)
        var left = size - vendor - 8
        val count = Integer.reverseBytes(data.readInt())
        var plain: Sheet? = null
        repeat(count.coerceIn(0, 8_192)) {
            if (left < 4) return plain
            val length = Integer.reverseBytes(data.readInt())
            if (length !in 0..left - 4) return plain
            left -= length + 4
            if (length > MAX_LYRIC_BYTES) {
                data.skipFully(length)
                return@repeat
            }
            val field = String(data.bytes(length), Charsets.UTF_8)
            val split = field.indexOf('=')
            if (split !in 1..64 || !isLyrics(field.substring(0, split))) return@repeat
            val sheet = track.localSheet(field.substring(split + 1), "Embedded · Vorbis") ?: return@repeat
            if (sheet.lines.isNotEmpty()) return sheet
            if (plain == null) plain = sheet
        }
        return plain
    }

    private fun isLyrics(key: String): Boolean = key.substringBefore(':').uppercase()
        .filter { it.isLetter() } in fields

    private fun Int.syncSafe(): Int {
        if (this and 0x80808080.toInt() != 0) return -1
        return ((this ushr 3) and 0xfe00000) or ((this ushr 2) and 0x1fc000) or
            ((this ushr 1) and 0x3f80) or (this and 0x7f)
    }

    private fun ByteArray.restoreSync(): ByteArray {
        var written = 0
        var i = 0
        while (i < size) {
            this[written++] = this[i++]
            if (this[written - 1] == (-1).toByte() && i < size && this[i] == 0.toByte()) i++
        }
        return copyOf(written)
    }

    private fun DataInputStream.uint24() = (readUnsignedByte() shl 16) or readUnsignedShort()

    private fun DataInputStream.bytes(count: Int) = ByteArray(count).also { readFully(it) }

    private fun DataInputStream.skipFully(count: Int) {
        var left = count
        while (left > 0) {
            val skipped = skipBytes(left)
            if (skipped == 0) readUnsignedByte()
            left -= maxOf(skipped, 1)
        }
    }
}
