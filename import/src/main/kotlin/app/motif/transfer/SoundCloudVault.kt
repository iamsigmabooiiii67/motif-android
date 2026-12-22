package app.motif.transfer

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.FileNotFoundException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal const val SIGN_IN_WINDOW_MS = 600_000L

@Serializable
internal class SoundCloudSetup(val clientId: String, val endpoint: String, val workerKey: String) {
    init {
        require(validClient(clientId) && validEndpoint(endpoint) && validKey(workerKey))
    }

    companion object {
        private val clientPattern = Regex("[a-zA-Z0-9_-]{1,128}")
        private val keyPattern = Regex("[a-fA-F0-9]{64}")

        fun validClient(value: String) = clientPattern.matches(value)
        fun validKey(value: String) = keyPattern.matches(value)

        fun validEndpoint(value: String): Boolean {
            if (value.length > 267) return false
            val url = value.toHttpUrlOrNull() ?: return false
            return url.isHttps && value == "https://${url.host}/token" && '.' in url.host
        }
    }
}

@Serializable
internal class SoundCloudPending(val state: String, val verifier: String, val createdAt: Long) {
    fun valid() = System.currentTimeMillis() - createdAt in 0L until SIGN_IN_WINDOW_MS
}

@Serializable
internal class SoundCloudTokens(val access: String, val refresh: String, val expiresAt: Long)

@Serializable
internal data class SoundCloudRecord(
    val setup: SoundCloudSetup,
    val pending: SoundCloudPending? = null,
    val tokens: SoundCloudTokens? = null,
    val profile: SoundCloudProfile? = null,
)

// The verifier, Worker key and both rotating tokens share a single atomic commit.
internal class SoundCloudVault(context: Context) {
    private val file = AtomicFile(context.noBackupFilesDir.resolve("soundcloud.session"))
    private val keys by lazy { KeyStore.getInstance(PROVIDER).apply { load(null) } }

    fun read(): SoundCloudRecord? {
        val bytes = try {
            file.readFully()
        } catch (e: FileNotFoundException) {
            if (file.baseFile.exists()) throw e
            return null
        }
        check(bytes.size > IV_SIZE + 16)
        val cipher = Cipher.getInstance(CIPHER)
        val key = checkNotNull(keys.getKey(ALIAS, null))
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, IV_SIZE))
        val plain = cipher.doFinal(bytes, IV_SIZE, bytes.size - IV_SIZE)
        return Json.decodeFromString<SoundCloudRecord>(plain.decodeToString())
    }

    fun save(record: SoundCloudRecord) {
        val key = keys.getKey(ALIAS, null) ?: newKey()
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        check(iv.size == IV_SIZE)
        val encrypted = cipher.doFinal(Json.encodeToString(record).encodeToByteArray())
        val out = file.startWrite()
        try {
            out.write(iv)
            out.write(encrypted)
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out)
            throw e
        }
    }

    fun clear() {
        file.delete()
        if (keys.containsAlias(ALIAS)) keys.deleteEntry(ALIAS)
        check(!file.baseFile.exists())
    }

    private fun newKey(): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
        val usage = KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, usage)
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build(),
        )
        return generator.generateKey()
    }

    private companion object {
        const val ALIAS = "app.motif.player.soundcloud.v1"
        const val PROVIDER = "AndroidKeyStore"
        const val CIPHER = "AES/GCM/NoPadding"
        const val IV_SIZE = 12
    }
}
