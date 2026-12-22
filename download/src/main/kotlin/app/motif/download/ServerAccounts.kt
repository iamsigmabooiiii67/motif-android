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
import okhttp3.Call

@Serializable
internal enum class ServerKind(val label: String, val credentialLabel: String) {
    Jellyfin("Jellyfin", "User access token"),
    Subsonic("OpenSubsonic / Navidrome", "OpenSubsonic API key"),
}

@Serializable
internal data class ServerAccount(val kind: ServerKind, val address: String, val id: String) {
    val reference: String get() = "${kind.name}:$id"
}

@Serializable
internal class ServerLogin(val account: ServerAccount, val token: String)

internal object ServerAccounts {
    private const val KEYSTORE = "AndroidKeyStore"
    private val active = mutableMapOf<Call, ServerKind>()

    private fun alias(kind: ServerKind) = "app.motif.download.server.${kind.name}.v1"
    private fun file(context: Context, kind: ServerKind) =
        AtomicFile(File(context.noBackupFilesDir, alias(kind)))

    private fun keys() = KeyStore.getInstance(KEYSTORE).apply { load(null) }

    private fun read(context: Context, kind: ServerKind): ServerLogin? {
        val data = try {
            file(context, kind).readFully()
        } catch (_: FileNotFoundException) {
            return null
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val key = keys().getKey(alias(kind), null) as? SecretKey ?: error("Missing server key")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, data, 0, 12))
        val bytes = cipher.doFinal(data, 12, data.size - 12)
        return try {
            Json.decodeFromString<ServerLogin>(bytes.decodeToString()).also {
                check(it.account.kind == kind)
            }
        } finally {
            bytes.fill(0)
        }
    }

    @Synchronized
    fun current(context: Context, kind: ServerKind): ServerAccount? = read(context, kind)?.account

    @Synchronized
    fun save(context: Context, login: ServerLogin) {
        val kind = login.account.kind
        val file = file(context, kind)
        if (file.baseFile.exists()) throw DownloadProblem("Disconnect the saved account first.")
        val spec = KeyGenParameterSpec.Builder(
            alias(kind), KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        val key = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
            .apply { init(spec) }.generateKey()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val bytes = Json.encodeToString(login).encodeToByteArray()
        val encrypted = try {
            cipher.doFinal(bytes)
        } finally {
            bytes.fill(0)
        }
        val out = file.startWrite()
        try {
            out.write(cipher.iv)
            out.write(encrypted)
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out)
            throw e
        }
        if (file.baseFile.length() != (cipher.iv.size + encrypted.size).toLong()) {
            file.delete()
            keys().deleteEntry(alias(kind))
            throw DownloadProblem("Couldn't save this connection. Check available storage.")
        }
    }

    // Register under the same lock as disconnect so a worker can't start with a stale login.
    @Synchronized
    fun open(context: Context, reference: String, build: (ServerLogin) -> Call): Pair<ServerLogin, Call> {
        val kind = ServerKind.entries.firstOrNull { it.name == reference.substringBefore(':') }
        val login = kind?.let { read(context, it) }
        if (login == null || login.account.reference != reference) {
            throw DownloadProblem("This server was disconnected. Connect and add the track again.")
        }
        val call = build(login)
        active[call] = login.account.kind
        return login to call
    }

    @Synchronized
    fun release(call: Call) {
        active.remove(call)
    }

    @Synchronized
    fun disconnect(context: Context, kind: ServerKind) {
        active.filterValues { it == kind }.keys.forEach { it.cancel() }
        val file = file(context, kind)
        file.delete()
        keys().deleteEntry(alias(kind))
        if (file.baseFile.exists()) throw DownloadProblem("Couldn't remove the saved connection. Try again.")
    }
}
