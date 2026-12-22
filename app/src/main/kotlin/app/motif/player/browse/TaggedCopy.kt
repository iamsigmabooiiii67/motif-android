package app.motif.player.browse

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import app.motif.download.AudioTransfer
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private val formats = setOf("mp3", "aac", "m4a", "flac", "wav", "opus", "ogg")

@Composable
internal fun rememberAudioExtension(uri: String): String? {
    val resolver = LocalContext.current.contentResolver
    val extension by produceState<String?>(null, uri) {
        value = withContext(Dispatchers.IO) {
            try {
                resolver.query(Uri.parse(uri), arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                    if (!it.moveToFirst()) return@use null
                    it.getString(0)?.substringAfterLast('.')?.lowercase()?.takeIf(formats::contains)
                }
            } catch (_: SecurityException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }
        }
    }
    return extension
}

internal suspend fun writeTaggedCopy(
    context: Context,
    source: String,
    destination: Uri,
    extension: String,
    title: String,
    artist: String,
    album: String,
    cover: String?,
) = withContext(Dispatchers.IO) {
    val resolver = context.contentResolver
    require(extension in formats && destination.scheme == "content" && destination != Uri.parse(source))
    val copy = File.createTempFile("tagged-", ".$extension", context.cacheDir)
    try {
        val image = cover?.let { uri ->
            val bytes = ByteArrayOutputStream()
            checkNotNull(resolver.openInputStream(Uri.parse(uri))).use { it.transfer(bytes, 4 * 1024 * 1024L) }
            bytes.toByteArray()
        }
        checkNotNull(resolver.openInputStream(Uri.parse(source))).use { input ->
            copy.outputStream().use { input.transfer(it, context.cacheDir.usableSpace - 32 * 1024 * 1024L) }
        }
        AudioTransfer.tag(context, copy, title.trim(), artist.trim(), album.trim(), image)
        ensureActive()
        checkNotNull(resolver.openOutputStream(destination, "wt")).use { output ->
            copy.inputStream().use { it.transfer(output, copy.length()) }
        }
    } finally {
        copy.delete()
    }
}

private suspend fun InputStream.transfer(output: OutputStream, limit: Long) {
    val buffer = ByteArray(64 * 1024)
    var remaining = limit
    while (true) {
        currentCoroutineContext().ensureActive()
        val count = read(buffer)
        if (count < 0) return
        remaining -= count
        if (remaining < 0) throw IOException("Insufficient space or oversized artwork")
        output.write(buffer, 0, count)
    }
}
