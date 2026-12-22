package app.motif.download

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.MediaStore.Audio.Media
import androidx.annotation.RequiresApi
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.file.Files

internal fun Context.canSaveMusic(): Boolean = Build.VERSION.SDK_INT >= 29 ||
    checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

private fun DownloadSource.displayName(): String {
    val stem = listOf(artist, title).filter { it.isNotBlank() }.joinToString(" - ")
        .replace(Regex("""[\\/:*?"<>|\p{Cc}\p{Cf}]"""), "_").trim(' ', '.')
        .ifBlank { "Audio" }
    var end = stem.length
    while (stem.substring(0, end).toByteArray().size > 200) end = Character.offsetByCodePoints(stem, end, -1)
    return "${stem.take(end)}.$extension"
}

internal val DownloadItem.sidecarName: String
    get() = (filename ?: source.displayName()).substringBeforeLast('.') + ".lrc"

internal class MusicFolder(private val context: Context) {
    private val resolver = context.contentResolver

    fun exists(item: DownloadItem): Boolean {
        val uri = item.output?.let(Uri::parse) ?: return false
        if (uri.scheme == "file") return uri.path?.let { File(it).isFile } == true
        return try {
            resolver.openFileDescriptor(uri, "r")?.use { it.statSize != 0L } == true
        } catch (_: FileNotFoundException) {
            false
        }
    }

    // The process can die after publishing but before committing the Saved queue entry.
    fun recover(item: DownloadItem): DownloadItem? {
        val uri = item.output?.let(Uri::parse) ?: return null
        if (uri.scheme == "file") {
            if (!exists(item)) return null
            scan(requireNotNull(uri.path), item.source)
            return item.copy(stage = Stage.Saved)
        }
        if (Build.VERSION.SDK_INT < 29) return null
        val projection = arrayOf(Media.IS_PENDING, Media.DISPLAY_NAME)
        resolver.query(uri, projection, null, null, null)?.use {
            if (!it.moveToFirst()) return null
            if (it.getInt(0) == 0) return item.copy(stage = Stage.Saved, filename = it.getString(1))
        } ?: throw IOException("Music storage unavailable")
        resolver.delete(uri, null, null)
        return null
    }

    fun publish(
        item: DownloadItem,
        audio: PreparedAudio,
        record: (DownloadItem) -> Unit,
        checkActive: () -> Unit,
    ): DownloadItem {
        val pending = item.copy(
            stage = Stage.Saving, digest = audio.digest, message = audio.note, filename = item.source.displayName(),
        )
        return if (Build.VERSION.SDK_INT >= 29) {
            scoped(pending, audio.file, record, checkActive)
        } else {
            legacy(pending, audio.file, record, checkActive)
        }
    }

    @RequiresApi(29)
    private fun scoped(
        pending: DownloadItem,
        file: File,
        record: (DownloadItem) -> Unit,
        checkActive: () -> Unit,
    ): DownloadItem {
        val values = ContentValues().apply {
            put(Media.DISPLAY_NAME, pending.filename)
            put(Media.MIME_TYPE, audioTypes.getValue(pending.source.extension))
            put(Media.RELATIVE_PATH, "${Environment.DIRECTORY_MUSIC}/Motif/")
            put(Media.IS_PENDING, 1)
        }
        val collection = Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = resolver.insert(collection, values) ?: throw DownloadProblem("Couldn't create a file in Music.")
        val item = pending.copy(output = uri.toString())
        try {
            record(item)
            resolver.openOutputStream(uri, "w")?.use { file.copyChecked(it, checkActive) }
                ?: throw DownloadProblem("Couldn't write to Music.")
            checkActive()
            val ready = ContentValues().apply { put(Media.IS_PENDING, 0) }
            if (resolver.update(uri, ready, null, null) != 1) throw DownloadProblem("Couldn't finish saving the file.")
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
        // MediaStore can pick a different name when another artist has the same filename.
        val name = resolver.query(uri, arrayOf(Media.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
        return item.copy(stage = Stage.Saved, filename = name ?: item.filename)
    }

    @Suppress("DEPRECATION")
    private fun legacy(
        pending: DownloadItem,
        file: File,
        record: (DownloadItem) -> Unit,
        checkActive: () -> Unit,
    ): DownloadItem {
        val music = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC)
        val folder = File(music, "Motif")
        if (!folder.isDirectory && !folder.mkdirs()) throw DownloadProblem("Couldn't create Music/Motif.")
        val name = requireNotNull(pending.filename)
        var target = File(folder, name)
        var suffix = 1
        while (target.exists()) {
            target = File(folder, "${name.substringBeforeLast('.')} (${suffix++}).${pending.source.extension}")
        }
        val item = pending.copy(filename = target.name, output = Uri.fromFile(target).toString())
        val temp = File(folder, ".${item.id}.part")
        try {
            temp.outputStream().use { file.copyChecked(it, checkActive) }
            checkActive()
            record(item)
            Files.move(temp.toPath(), target.toPath())
        } finally {
            temp.delete()
        }
        scan(target.absolutePath, item.source)
        var saved = item.copy(stage = Stage.Saved)
        val lyrics = item.source.lyrics ?: return saved
        try {
            temp.writeText(lyrics)
            Files.move(temp.toPath(), File(folder, item.sidecarName).toPath())
            saved = saved.copy(source = item.source.copy(lyrics = null))
        } catch (_: IOException) {
            // Keep the lyrics for a user-selected location if the sibling name already exists.
            return saved
        } finally {
            temp.delete()
        }
        return saved
    }

    private fun scan(path: String, source: DownloadSource) {
        MediaScannerConnection.scanFile(context, arrayOf(path), arrayOf(audioTypes.getValue(source.extension)), null)
    }
}
