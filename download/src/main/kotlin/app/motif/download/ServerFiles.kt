package app.motif.download

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import okhttp3.Call
import okhttp3.Response

private val byteRange = Regex("bytes ([0-9]+)-([0-9]+)/([0-9]+)", RegexOption.IGNORE_CASE)
private val strongTag = Regex("\"[A-Za-z0-9._:~-]{1,128}\"")
private val httpDate = Regex("[A-Z][a-z]{2}, [0-9]{2} [A-Z][a-z]{2} [0-9]{4} [0-9]{2}:[0-9]{2}:[0-9]{2} GMT")
private const val INCOMPLETE = "The server sent an incomplete file. Retry the download."
private const val DISCONNECTED = "The server was disconnected. Connect and add the track again."

/** Blocking transfer for the download worker. A paused file stays beside its destination as .part. */
object ServerFiles {
    fun fetch(
        context: Context,
        source: DownloadSource,
        destination: File,
        progress: (Long, Long) -> Boolean,
    ) {
        try {
            val part = File("${destination.path}.part")
            val revision = File("${part.path}.if-range")
            var offset = part.length()
            val validator = if (offset > 0 && revision.length() in 1L..130L) {
                revision.readText().takeIf { strongTag.matches(it) || httpDate.matches(it) }
            } else null

            // One full retry covers a replaced file, an obsolete range, or a noncompliant If-Range response.
            repeat(2) {
                val (login, call) = serverDownloadCall(context, source, offset, validator)
                try {
                    call.execute().use { response ->
                        if (offset > 0 && response.code in setOf(412, 416)) {
                            offset = 0
                            return@repeat
                        }
                        response.checkServerStatus()
                        val current = response.validator()?.takeUnless { login.token in it }
                        val start = if (response.code == 206) offset else 0L
                        if (start > 0 && validator != null && current != null && current != validator) {
                            offset = 0
                            return@repeat
                        }
                        val total = response.audioLength(start, source.extension)
                        if (!progress(start, total)) return
                        FileOutputStream(part, start > 0).use { out ->
                            if (part.length() != start) throw DownloadProblem(INCOMPLETE)
                            // A successful If-Range response can omit its representation headers.
                            revision.writeText(current ?: if (start > 0) validator.orEmpty() else "")
                            if (!copy(response, call, out, start, total, progress)) return
                        }
                        if (call.isCanceled()) throw DownloadProblem(DISCONNECTED)
                        if (!part.renameTo(destination)) throw DownloadProblem("Couldn't save the downloaded audio.")
                        revision.delete()
                        return
                    }
                } catch (e: IOException) {
                    if (call.isCanceled()) throw DownloadProblem(DISCONNECTED)
                    throw e
                } finally {
                    ServerAccounts.release(call)
                }
            }
        } catch (e: Exception) {
            throw serverProblem(e, "Couldn't download this track. Check the connection and available storage.")
        }
    }

    private fun Response.validator(): String? = header("ETag")?.takeIf(strongTag::matches)
        ?: header("Last-Modified")?.takeIf(httpDate::matches)

    private fun Response.audioLength(start: Long, extension: String): Long {
        val mime = header("Content-Type")?.substringBefore(';')?.trim()?.lowercase().orEmpty()
        val audio = mime.startsWith("audio/") || mime == "application/ogg" || mime == "application/octet-stream" ||
            (mime == "video/mp4" && extension == "m4a")
        // Subsonic can report denied downloads as an XML or JSON document with HTTP 200.
        if (!audio || "mpegurl" in mime || header("icy-metaint") != null ||
            !header("Content-Encoding", "identity").equals("identity", ignoreCase = true) ||
            (start == 0L && isDocument())
        ) throw DownloadProblem("The server didn't return audio. Check your key and download permissions.")
        val length = body.contentLength()
        if (code == 200) {
            if (length == 0L || header("Content-Range") != null) throw DownloadProblem(INCOMPLETE)
            return length.coerceAtLeast(0)
        }
        val range = byteRange.matchEntire(header("Content-Range").orEmpty())?.groupValues
            ?: throw DownloadProblem(INCOMPLETE)
        val total = range[3].toLongOrNull() ?: throw DownloadProblem(INCOMPLETE)
        if (range[1].toLongOrNull() != start || total <= start || range[2].toLongOrNull() != total - 1 ||
            (length >= 0 && length != total - start)
        ) throw DownloadProblem(INCOMPLETE)
        return total
    }

    private fun Response.isDocument(): Boolean {
        val prefix = peekBody(64).bytes().decodeToString().removePrefix("\uFEFF").trimStart()
        return prefix.startsWith('<') || prefix.startsWith('{') || prefix.startsWith("#EXTM3U")
    }

    private fun copy(
        response: Response, call: Call, out: FileOutputStream, start: Long, total: Long,
        progress: (Long, Long) -> Boolean,
    ): Boolean {
        val input = response.body.byteStream()
        val buffer = ByteArray(64 * 1024)
        var written = start
        while (true) {
            if (call.isCanceled()) throw DownloadProblem(DISCONNECTED)
            val count = input.read(buffer)
            if (count < 0) break
            if (total > 0 && count > total - written) throw DownloadProblem(INCOMPLETE)
            out.write(buffer, 0, count)
            written += count
            if (!progress(written, total)) return false
        }
        if (written == 0L || (total > 0 && written != total)) throw DownloadProblem(INCOMPLETE)
        return total > 0 || progress(written, written)
    }
}
