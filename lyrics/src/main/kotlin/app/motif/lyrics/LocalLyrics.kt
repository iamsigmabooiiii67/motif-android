package app.motif.lyrics

import android.content.ContentResolver
import android.net.Uri
import app.motif.library.Track
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull

internal class LocalLyrics(private val resolver: ContentResolver) {
    suspend fun lookup(track: Track): Lookup {
        val embedded = read(track.uri, "embedded lyrics") { EmbeddedLyrics.read(it, track) }
        if (embedded.sheet != null) return embedded
        val uri = track.sidecar?.takeIf { it.isNotBlank() } ?: return embedded
        return read(uri, "the lyrics file") { stream ->
            track.localSheet(sidecarText(stream), "Sidecar")
        }
    }

    private suspend fun read(path: String, label: String, decode: (InputStream) -> Sheet?): Lookup {
        val uri = if (path.startsWith('/')) Uri.fromFile(File(path)) else Uri.parse(path)
        if (uri.scheme != ContentResolver.SCHEME_FILE && uri.scheme != ContentResolver.SCHEME_CONTENT) {
            return Lookup()
        }
        return try {
            withTimeoutOrNull(4_000) {
                runInterruptible {
                    val input = resolver.openInputStream(uri) ?: throw IOException("File unavailable")
                    Lookup(sheet = input.use(decode))
                }
            } ?: Lookup(error = "Reading $label timed out.")
        } catch (_: SecurityException) {
            Lookup(error = "Motif no longer has access to $label.")
        } catch (_: IOException) {
            Lookup(error = "Couldn't read $label.")
        } catch (_: IllegalArgumentException) {
            Lookup(error = "Couldn't open $label.")
        }
    }
}

internal fun sidecarText(input: InputStream): String {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(8_192)
    while (true) {
        val count = input.read(buffer)
        if (count < 0) break
        if (output.size() + count > MAX_LYRIC_BYTES) throw IOException("Lyrics file is too large")
        output.write(buffer, 0, count)
    }
    val bytes = output.toByteArray()
    val bom = if (bytes.size >= 2) ByteBuffer.wrap(bytes).short.toInt() and 0xffff else 0
    val text = if (bom == 0xfffe || bom == 0xfeff) {
        String(bytes, Charsets.UTF_16)
    } else try {
        Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
    } catch (_: CharacterCodingException) {
        String(bytes, charset("windows-1252"))
    }
    if ('\u0000' in text) throw IOException("Not a text file")
    return text.removePrefix("\uFEFF")
}
