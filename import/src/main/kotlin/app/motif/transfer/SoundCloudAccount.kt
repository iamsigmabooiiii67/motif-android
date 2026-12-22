package app.motif.transfer

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Base64
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import app.motif.library.Library
import java.security.MessageDigest
import java.security.SecureRandom
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl

internal const val SOUND_CLOUD_REDIRECT = "app.motif.player://soundcloud/callback"

internal sealed interface SoundCloudState {
    data class SignedOut(val detail: String? = null, val checkAccess: Boolean = false) : SoundCloudState
    data class Working(val label: String) : SoundCloudState
    data class Waiting(val startedAt: Long) : SoundCloudState
    data class Connected(val profile: SoundCloudProfile?, val problem: String? = null) : SoundCloudState
    data object NeedsCleanup : SoundCloudState
}

private fun ByteArray.base64Url(): String =
    Base64.encodeToString(this, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)

private fun authorizationUri(client: String, pending: SoundCloudPending): Uri {
    val challenge = MessageDigest.getInstance("SHA-256").digest(pending.verifier.encodeToByteArray())
    val url = "https://secure.soundcloud.com/authorize".toHttpUrl().newBuilder()
        .addQueryParameter("client_id", client)
        .addQueryParameter("redirect_uri", SOUND_CLOUD_REDIRECT)
        .addQueryParameter("response_type", "code")
        .addQueryParameter("code_challenge", challenge.base64Url())
        .addQueryParameter("code_challenge_method", "S256")
        .addQueryParameter("state", pending.state)
        .addQueryParameter("display", "popup")
        .build()
    return Uri.parse(url.toString())
}

internal class SoundCloudAccount private constructor(private val app: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val gate = Mutex()
    private val vault by lazy { SoundCloudVault(app) }
    @Volatile private var transfer: Job? = null
    private val current = MutableStateFlow<SoundCloudState>(SoundCloudState.Working("Checking connection"))
    val state = current.asStateFlow()

    private val startup = scope.launch {
        try {
            val record = vault.read()
            when {
                record == null -> current.value = SoundCloudState.SignedOut()
                record.tokens != null -> current.value = SoundCloudState.Connected(record.profile)
                record.pending?.valid() == true -> waitForBrowser(record.pending)
                else -> clearSignIn("Sign-in expired. Connect again.")
            }
        } catch (e: Exception) {
            storageProblem(e)
        }
    }

    private suspend fun <T> locked(operation: suspend () -> T): T = withContext(Dispatchers.IO) {
        startup.join()
        gate.withLock { operation() }
    }

    suspend fun start(setup: SoundCloudSetup): Uri? = locked {
        if (current.value !is SoundCloudState.SignedOut) return@locked null
        try {
            val random = SecureRandom()
            val pending = SoundCloudPending(
                state = ByteArray(32).also(random::nextBytes).base64Url(),
                verifier = ByteArray(64).also(random::nextBytes).base64Url(),
                createdAt = System.currentTimeMillis(),
            )
            val uri = authorizationUri(setup.clientId, pending)
            vault.save(SoundCloudRecord(setup, pending = pending))
            waitForBrowser(pending)
            uri
        } catch (e: Exception) {
            storageProblem(e)
            null
        }
    }

    private fun waitForBrowser(pending: SoundCloudPending) {
        val waiting = SoundCloudState.Waiting(pending.createdAt)
        current.value = waiting
        scope.launch {
            val remaining = waiting.startedAt + SIGN_IN_WINDOW_MS - System.currentTimeMillis()
            delay(remaining.coerceIn(0L, SIGN_IN_WINDOW_MS))
            locked {
                if (current.value == waiting) clearSignIn("Sign-in expired. Connect again.")
            }
        }
    }

    fun cancel(detail: String? = null) {
        scope.launch {
            locked { if (current.value is SoundCloudState.Waiting) clearSignIn(detail) }
        }
    }

    private fun clearSignIn(detail: String?) {
        try {
            vault.clear()
            current.value = SoundCloudState.SignedOut(detail)
        } catch (e: Exception) {
            storageProblem(e)
        }
    }

    suspend fun redirect(uri: Uri): Boolean {
        val raw = uri.toString()
        if (raw.length > 4096 || raw.substringBefore('?') != SOUND_CLOUD_REDIRECT || uri.fragment != null) return false
        val state = uri.getQueryParameters("state").singleOrNull() ?: return false
        val code = uri.getQueryParameters("code").singleOrNull()
        startup.join()
        if (current.value !is SoundCloudState.Waiting) return false
        return locked {
            if (current.value !is SoundCloudState.Waiting) return@locked false
            try {
                val record = vault.read() ?: return@locked false
                val pending = record.pending ?: return@locked false
                if (!MessageDigest.isEqual(pending.state.encodeToByteArray(), state.encodeToByteArray())) return@locked false

                // Consume even a denial before returning to the launcher. A second redirect cannot retry a grant.
                vault.clear()
                when {
                    !pending.valid() -> current.value = SoundCloudState.SignedOut("Sign-in expired. Connect again.")
                    uri.getQueryParameters("error").isNotEmpty() || code.isNullOrBlank() || code.length > 2048 ->
                        current.value = SoundCloudState.SignedOut("SoundCloud sign-in wasn't completed.")
                    else -> {
                        current.value = SoundCloudState.Working("Connecting to SoundCloud")
                        scope.launch { locked { exchange(record.setup, code, pending.verifier) } }
                    }
                }
                true
            } catch (e: Exception) {
                storageProblem(e)
                false
            }
        }
    }

    private suspend fun exchange(setup: SoundCloudSetup, code: String, verifier: String) {
        val tokens = try {
            SoundCloudHttp.exchange(setup, code, verifier)
        } catch (e: Exception) {
            current.value = SoundCloudState.SignedOut(e.soundCloudMessage(), checkAccess = true)
            return
        }
        val record = SoundCloudRecord(setup, tokens = tokens)
        try {
            vault.save(record)
        } catch (e: Exception) {
            // The grant succeeded, but a later disconnect won't be able to recover its token.
            remove { SoundCloudApi(vault, record).revoke() }
            storageProblem(e)
            return
        }
        identify(record)
    }

    fun retryProfile() {
        scope.launch {
            locked {
                if (current.value !is SoundCloudState.Connected) return@locked
                val record = readSession() ?: return@locked
                current.value = SoundCloudState.Working("Checking your SoundCloud profile")
                identify(record)
            }
        }
    }

    private suspend fun identify(record: SoundCloudRecord) {
        current.value = try {
            SoundCloudState.Connected(SoundCloudApi(vault, record).identify())
        } catch (e: Exception) {
            SoundCloudState.Connected(null, e.soundCloudMessage())
        }
    }

    private fun readSession(): SoundCloudRecord? = try {
        checkNotNull(vault.read()?.takeIf { it.tokens != null })
    } catch (e: Exception) {
        storageProblem(e)
        null
    }

    private fun storageProblem(e: Exception) {
        if (e is CancellationException) throw e
        current.value = SoundCloudState.NeedsCleanup
    }

    suspend fun <T> read(profile: SoundCloudProfile, operation: suspend SoundCloudApi.() -> T): T = locked {
        transfer = currentCoroutineContext().job
        try {
            val active = current.value as? SoundCloudState.Connected
            if (active?.profile != profile) throw SoundCloudProblem("The SoundCloud connection changed.")
            val record = readSession() ?: throw SoundCloudProblem("Couldn't read the SoundCloud connection.")
            check(record.profile == profile)
            SoundCloudApi(vault, record).operation()
        } finally {
            transfer = null
        }
    }

    fun disconnect() {
        val previous = current.value
        if (previous is SoundCloudState.Working || previous is SoundCloudState.Waiting) return
        if (!current.compareAndSet(previous, SoundCloudState.Working("Disconnecting SoundCloud"))) return
        transfer?.cancel()
        scope.launch {
            locked {
                val record = try {
                    vault.read()
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    null
                }
                val cleared = remove { vault.clear() }
                val deleted = remove { removeImports() }
                val discarded = remove { removeReview() }
                val revoked = if (record?.tokens != null) {
                    remove { SoundCloudApi(vault, record).revoke() }
                } else {
                    previous is SoundCloudState.SignedOut && !previous.checkAccess
                }
                current.value = when {
                    !cleared || !deleted || !discarded -> SoundCloudState.NeedsCleanup
                    revoked -> SoundCloudState.SignedOut("SoundCloud disconnected. Imports removed.")
                    else -> SoundCloudState.SignedOut(
                        "Local data removed. Check access in SoundCloud settings to finish disconnecting.",
                        checkAccess = true,
                    )
                }
            }
        }
    }

    // Each cleanup step must run even if the key was lost, storage failed or the device is offline.
    private suspend fun remove(action: suspend () -> Unit): Boolean = try {
        action()
        true
    } catch (e: Exception) {
        if (e is CancellationException) throw e
        false
    }

    private suspend fun removeImports() {
        val library = Library.get(app)
        for (list in library.playlists.first()) {
            if (list.source?.startsWith(SOUND_CLOUD_PREFIX) == true) library.deletePlaylist(list.id)
        }
    }

    private fun removeReview() {
        // ConnectedImports stages exactly one list, independent of any document import.
        val imports = ImportStore(app)
        val queue = imports.restore()
        if (queue.documents.isEmpty() && queue.playlists.size == 1 &&
            imports.current(queue).source.startsWith(SOUND_CLOUD_PREFIX)
        ) imports.discard(queue)
    }

    companion object {
        @Volatile private var instance: SoundCloudAccount? = null

        fun get(context: Context): SoundCloudAccount = instance ?: synchronized(this) {
            instance ?: SoundCloudAccount(context.applicationContext).also { instance = it }
        }
    }
}

/** Accepts only a pending SoundCloud redirect. The launcher receives no callback data or extras. */
class OAuthRedirectActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent?.takeIf { it.action == Intent.ACTION_VIEW }?.dataString?.let(Uri::parse)
        setIntent(Intent())
        if (uri == null) {
            finish()
            return
        }
        lifecycleScope.launch {
            try {
                if (SoundCloudAccount.get(applicationContext).redirect(uri)) {
                    packageManager.getLaunchIntentForPackage(packageName)?.let {
                        it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        startActivity(it)
                    }
                }
            } finally {
                finish()
            }
        }
    }
}
