package app.motif.lyrics

import app.motif.library.Track
import java.io.IOException
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class EmbeddedLyricsTest {
    private val track = Track("2", "content://audio/2", "Test")

    @Test fun readsUtf16Id3LyricsAfterArtworkAndSkipsTheDescription() {
        val prefix = byteArrayOf(1) + "eng".toByteArray()
        val body = prefix + "Notes\u0000".toByteArray(Charsets.UTF_16) + "Two\nlines".toByteArray(Charsets.UTF_16)
        val frames = frame("APIC", ByteArray(240)) + frame("USLT", body)
        assertEquals("Two\nlines", read(tag(frames))?.plain)
    }

    @Test fun synchronisedFrameBeatsPlainLyricsAndKeepsWordBoundaries() {
        val utf8 = byteArrayOf(3) + "eng".toByteArray()
        val fields = utf8 + byteArrayOf(2, 1, 0)
        val cues = "One \u0000".toByteArray() + int(500) + "two\u0000".toByteArray() + int(900) +
            "\nThree\u0000".toByteArray() + int(2_000)
        val plain = frame("USLT", utf8 + "\u0000Unsynced".toByteArray())
        val sheet = requireNotNull(read(tag(plain + frame("SYLT", fields + cues))))
        assertEquals("One two\nThree", sheet.plain)
        assertEquals(listOf(500L, 2_000L), sheet.lines.map { it.timeMs })
        assertEquals(listOf(Word(500, "One "), Word(900, "two")), sheet.lines[0].words)
    }

    @Test fun readsSyncSafeV24FrameSizesAndUndoesUnsynchronisation() {
        val body = byteArrayOf(0) + "eng\u0000".toByteArray() + "a".repeat(130).toByteArray() +
            byteArrayOf(-1, 0, -32)
        val frame = "USLT".toByteArray() + syncSafe(body.size) + byteArrayOf(0, 2) + body
        val tag = "ID3".toByteArray() + byteArrayOf(4, 0, 0) + syncSafe(frame.size) + frame
        assertEquals("a".repeat(130) + "ÿà", read(tag)?.plain)
    }

    @Test fun flacReadsLittleEndianVorbisCommentsAndPrefersTheTimedField() {
        fun comment(value: String): ByteArray {
            val bytes = value.toByteArray()
            return int(bytes.size).reversedArray() + bytes
        }
        val comments = int(0) + int(2).reversedArray() + comment("LYRICS=Plain") +
            comment("synced_lyrics=[00:00.20]Lumière")
        val streamInfo = int(34) + ByteArray(34)
        val block = int(comments.size or 0x84000000.toInt()) + comments
        val file = "fLaC".toByteArray() + streamInfo + block
        assertEquals(listOf(Line(200, "Lumière")), read(file)?.lines)
        assertNull(read(file.copyOf(file.size - 5)))
    }

    @Test fun truncatedOrInvalidFrameLengthsAreNotTreatedAsLyrics() {
        assertNull(read("ID3".toByteArray()))
        assertNull(read(tag("USLT".toByteArray() + int(-1) + ByteArray(10))))
        assertNull(read(tag(frame("SYLT", byteArrayOf(3, 0, 0, 0, 2, 1, 0, 1)))))
    }

    @Test fun sidecarAcceptsBomEncodingsAndRejectsBinaryData() {
        val text = "[00:01]こんにちは"
        assertEquals(text, sidecarText(text.toByteArray(Charsets.UTF_16).inputStream()))
        assertEquals(text, sidecarText("\uFEFF$text".byteInputStream()))
        assertThrows(IOException::class.java) { sidecarText(byteArrayOf(0, 1, 2).inputStream()) }
    }

    private fun read(bytes: ByteArray): Sheet? = EmbeddedLyrics.read(bytes.inputStream(), track)

    private fun int(n: Int): ByteArray = ByteBuffer.allocate(4).putInt(n).array()

    private fun frame(key: String, bytes: ByteArray) = key.toByteArray() + int(bytes.size) + ByteArray(2) + bytes

    private fun syncSafe(value: Int) = ByteArray(4) { ((value ushr ((3 - it) * 7)) and 127).toByte() }

    private fun tag(frames: ByteArray) = "ID3".toByteArray() + byteArrayOf(3, 0, 0) + syncSafe(frames.size) + frames
}
