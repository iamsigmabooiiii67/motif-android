package app.motif.porter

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

@Serializable
internal sealed interface Session {
    val clientId: String

    @Serializable
    data class Pending(
        override val clientId: String,
        val state: String,
        val verifier: String,
        val createdAt: Long,
    ) : Session

    @Serializable
    data class Connected(
        override val clientId: String,
        val access: String,
        val refresh: String,
        val expiresAt: Long,
    ) : Session
}

internal class SessionVault(private val context: Context) {
    private val file by lazy { AtomicFile(File(context.noBackupFilesDir, "spotify.v1")) }
    private val keystore by lazy { KeyStore.getInstance("AndroidKeyStore").apply { load(null) } }

    fun read(): Session? {
        try {
            val bytes = file.readFully()
            val key = keystore.getKey(ALIAS, null) as SecretKey
            val cipher = Cipher.getInstance(CIPHER)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, IV_BYTES))
            val plain = cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES)
            return Json.decodeFromString<Session>(plain.decodeToString())
        } catch (_: FileNotFoundException) {
            return null
        } catch (e: Exception) {
            clear()
            throw PorterError("Could not open the saved connection. Connect again to replace it.", e)
        }
    }

    fun write(session: Session) {
        try {
            val key = keystore.getKey(ALIAS, null) as? SecretKey ?: generateKey()
            val cipher = Cipher.getInstance(CIPHER)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            check(iv.size == IV_BYTES)
            val encrypted = cipher.doFinal(Json.encodeToString(session).encodeToByteArray())
            val output = file.startWrite()
            try {
                output.write(iv)
                output.write(encrypted)
                file.finishWrite(output)
            } catch (e: Exception) {
                file.failWrite(output)
                throw e
            }
        } catch (e: Exception) {
            throw PorterError("Android could not protect the connection. Check device storage and try again.", e)
        }
    }

    fun clear() {
        file.delete()
        try {
            if (keystore.containsAlias(ALIAS)) keystore.deleteEntry(ALIAS)
        } catch (e: Exception) {
            throw PorterError("Could not remove the key. Clear Motif Porter's storage in Android settings.", e)
        }
    }

    private fun generateKey(): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        val spec = KeyGenParameterSpec.Builder(
            ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    private companion object {
        const val ALIAS = "app.motif.porter.spotify.v1"
        const val CIPHER = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
    }
}
