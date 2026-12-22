package app.motif.download

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal const val MAX_PARALLEL = 4

@Serializable
internal enum class Stage { Waiting, Downloading, Saving, Paused, Failed, Saved }

@Serializable
internal data class DownloadItem(
    val source: DownloadSource,
    val id: String,
    val stage: Stage = Stage.Waiting,
    val bytes: Long = 0,
    val total: Long = 0,
    val message: String? = null,
    val digest: String? = null,
    val output: String? = null,
    val filename: String? = null,
) {
    val active get() = stage == Stage.Downloading || stage == Stage.Saving
    val remaining get() = active || stage == Stage.Waiting
    val fraction get() = if (total > 0) (bytes.toFloat() / total).coerceIn(0f, 1f) else null
}

@Serializable
internal data class QueueState(
    val items: List<DownloadItem> = emptyList(),
    val wifiOnly: Boolean = true,
    val parallel: Int = 2,
)

internal class QueueStore(context: Context) {
    private val root = File(context.noBackupFilesDir, "transfers")
    private val journal = AtomicFile(File(root, "queue"))
    private val json = Json { ignoreUnknownKeys = true }
    private val key by lazy {
        val alias = "app.motif.download.queue.v1"
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        keys.getKey(alias, null) as? SecretKey ?: KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore"
        ).apply {
            init(
                KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build()
            )
        }.generateKey()
    }

    fun destination(item: DownloadItem): File = File(root, "${item.id}/audio.${item.source.extension}")

    fun prune(items: List<DownloadItem>) {
        val retained = items.filter { it.stage != Stage.Saved }.mapTo(mutableSetOf()) { it.id }
        root.listFiles()?.forEach { file ->
            if (file.isDirectory && file.name.length == 36 && file.name !in retained) file.deleteRecursively()
        }
    }

    fun read(): QueueState {
        val data = try {
            journal.readFully()
        } catch (e: FileNotFoundException) {
            if (journal.baseFile.exists()) throw e
            return QueueState()
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, data, 0, 12))
        return json.decodeFromString<QueueState>(cipher.doFinal(data, 12, data.size - 12).decodeToString())
    }

    fun write(state: QueueState) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val data = cipher.doFinal(json.encodeToString(state).encodeToByteArray())
        val out = journal.startWrite()
        try {
            out.write(cipher.iv)
            out.write(data)
            journal.finishWrite(out)
        } catch (e: Exception) {
            journal.failWrite(out)
            throw e
        }
    }
}
