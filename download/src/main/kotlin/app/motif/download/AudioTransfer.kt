package app.motif.download

import android.content.Context
import android.graphics.BitmapFactory
import android.os.Looper
import androidx.annotation.WorkerThread
import com.chaquo.python.PyException
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.file.Files

/** Blocking operations on the queue's private staging files. */
object AudioTransfer {
    /** A false progress result interrupts the transfer and leaves destination.part resumable. */
    @WorkerThread
    fun fetch(
        context: Context,
        url: String,
        destination: File,
        headers: Map<String, String>,
        progress: (downloaded: Long, total: Long) -> Boolean,
    ) {
        require(headers.isEmpty()) { "Direct file downloads do not accept credentials or headers." }
        val path = stagingPath(context, destination)
        val callback = TransferProgress(progress)
        try {
            val problem = python(context).getModule("motif_transfer")
                .callAttrThrows("fetch", url, path, callback)
            if (problem != null) throw DownloadProblem(problem.toString())
        } catch (_: PyException) {
            // Python transport exceptions can contain the URL, including in nested causes.
            throw IOException("Couldn't download the audio file.")
        }
    }

    /** Updates nonblank fields and optional front artwork on an unpublished local copy. */
    @WorkerThread
    fun tag(
        context: Context,
        file: File,
        title: String,
        artist: String,
        album: String,
        cover: ByteArray?,
    ) {
        val path = stagingPath(context, file)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        if (cover != null) {
            require(cover.size in 1..4_194_304) { "Cover image must be at most 4 MiB." }
            BitmapFactory.decodeByteArray(cover, 0, cover.size, bounds)
            require(bounds.outMimeType in setOf("image/jpeg", "image/png") &&
                bounds.outWidth in 1..4096 && bounds.outHeight in 1..4096
            ) { "Expected a JPEG or PNG cover up to 4096 pixels per side." }
        }
        try {
            python(context).getModule("motif_tags").callAttr(
                "tag", path, title, artist, album, cover, bounds.outMimeType, bounds.outWidth, bounds.outHeight,
            )
        } catch (_: PyException) {
            throw IOException("Couldn't write the audio tags.")
        }
    }

    private fun stagingPath(context: Context, file: File): String {
        check(Looper.myLooper() != Looper.getMainLooper()) { "Audio transfers require a worker thread." }
        val path = file.canonicalFile.toPath()
        val roots = listOf(context.noBackupFilesDir, context.cacheDir, context.filesDir)
        require(file.isAbsolute && !Files.isSymbolicLink(file.toPath()) &&
            roots.any { path.startsWith(it.canonicalFile.toPath()) } && file.extension.lowercase() in audioTypes
        ) { "Expected an app-private audio file." }
        return path.toString()
    }

    @Synchronized
    internal fun python(context: Context): Python {
        if (!Python.isStarted()) Python.start(AndroidPlatform(context.applicationContext))
        return Python.getInstance()
    }
}

internal class TransferProgress(private val progress: (Long, Long) -> Boolean) {
    fun report(downloaded: Long, total: Long) {
        if (Thread.currentThread().isInterrupted || !progress(downloaded, total)) {
            throw InterruptedIOException("Download paused.")
        }
    }
}
