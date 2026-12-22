package app.motif.porter

import android.net.Uri
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

internal const val REDIRECT = "app.motif.porter://oauth/callback"
internal val clientIdPattern = Regex("[a-zA-Z0-9]{32}")
private const val SCOPES = "playlist-read-private playlist-read-collaborative user-library-read"

internal class PorterError(val detail: String, cause: Throwable? = null) : Exception(detail, cause)

internal fun JsonObject.text(key: String): String? =
    (get(key) as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

private fun ByteArray.base64Url(): String = Base64.getUrlEncoder().withoutPadding().encodeToString(this)

internal fun String.sha256(): ByteArray = MessageDigest.getInstance("SHA-256").digest(encodeToByteArray())

internal class SpotifyClient(private val vault: SessionVault) {
    private val http by lazy {
        OkHttpClient.Builder()
            .followRedirects(false)
            .retryOnConnectionFailure(false)
            .callTimeout(45, TimeUnit.SECONDS)
            .build()
    }

    var session: Session? = null
        private set

    fun restore() {
        session = vault.read()
        (session as? Session.Pending)?.checkExpiry()
    }

    fun authorize(clientId: String): Uri {
        check(session == null && clientIdPattern.matches(clientId))
        val random = SecureRandom()
        val pending = Session.Pending(
            clientId = clientId,
            state = ByteArray(32).also(random::nextBytes).base64Url(),
            verifier = ByteArray(64).also(random::nextBytes).base64Url(),
            createdAt = System.currentTimeMillis(),
        )
        remember(pending)
        return Uri.parse("https://accounts.spotify.com/authorize").buildUpon()
            .appendQueryParameter("client_id", clientId)
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("redirect_uri", REDIRECT)
            .appendQueryParameter("scope", SCOPES)
            .appendQueryParameter("state", pending.state)
            .appendQueryParameter("code_challenge_method", "S256")
            .appendQueryParameter("code_challenge", pending.verifier.sha256().base64Url())
            .build()
    }

    suspend fun complete(uri: Uri) {
        val pending = session as? Session.Pending
            ?: throw PorterError("There is no sign-in in progress. Connect to Spotify again.")
        pending.checkExpiry()
        if (!uri.isHierarchical || uri.fragment != null || uri.toString().substringBefore('?') != REDIRECT) {
            throw PorterError("This sign-in link does not belong to Motif Porter.")
        }
        val state = uri.getQueryParameters("state").singleOrNull()
        if (state == null || !MessageDigest.isEqual(pending.state.encodeToByteArray(), state.encodeToByteArray())) {
            throw PorterError("This reply doesn't match your sign-in. Return to the original browser tab or cancel.")
        }

        // Consume the verifier before sending the code, including on denial or a failed exchange.
        disconnect()
        val errors = uri.getQueryParameters("error")
        if (errors.isNotEmpty()) {
            if (errors.singleOrNull() == "access_denied") throw PorterError("You declined Spotify access.")
            throw PorterError("Spotify couldn't authorize this app. Check its Client ID and redirect URI.")
        }
        val code = uri.getQueryParameters("code").singleOrNull()?.takeIf { it.isNotBlank() }
            ?: throw PorterError("Spotify didn't send a valid sign-in code. Connect again.")
        exchange(
            pending.clientId,
            FormBody.Builder()
                .add("grant_type", "authorization_code")
                .add("code", code)
                .add("redirect_uri", REDIRECT)
                .add("code_verifier", pending.verifier),
        )
    }

    fun disconnect() {
        session = null
        vault.clear()
    }

    suspend fun get(url: HttpUrl): JsonObject {
        check(url.isHttps && url.host == "api.spotify.com" && url.port == 443)
        var tokens = session as? Session.Connected ?: throw PorterError("Connect to Spotify again.")
        if (tokens.expiresAt <= System.currentTimeMillis() + 60_000L) tokens = refresh(tokens)
        repeat(2) { attempt ->
            val reply = send(Request.Builder().url(url).header("Authorization", "Bearer ${tokens.access}").build())
            if (reply.code != 401) return reply.json()
            if (attempt == 0) tokens = refresh(tokens)
        }
        disconnect()
        throw PorterError("Spotify access expired. Connect again.")
    }

    private fun Session.Pending.checkExpiry() {
        if (System.currentTimeMillis() - createdAt !in 0L..600_000L) {
            disconnect()
            throw PorterError("The sign-in window expired. Connect to Spotify again.")
        }
    }

    private fun remember(value: Session) {
        vault.write(value)
        session = value
    }

    private suspend fun refresh(previous: Session.Connected) = exchange(
        previous.clientId,
        FormBody.Builder()
            .add("grant_type", "refresh_token")
            .add("refresh_token", previous.refresh),
        previous.refresh,
    )

    private suspend fun exchange(
        clientId: String,
        form: FormBody.Builder,
        previousRefresh: String? = null,
    ): Session.Connected {
        val request = Request.Builder()
            .url("https://accounts.spotify.com/api/token")
            .post(form.add("client_id", clientId).build())
            .build()
        val reply = send(request)
        if (reply.code == 400 || reply.code == 401) {
            if (reply.body.contains("invalid_grant")) {
                disconnect()
                throw PorterError("The Spotify grant expired or was revoked. Connect again.")
            }
            throw PorterError("Spotify rejected the connection. Check your app's Client ID and redirect URI.")
        }
        val data = reply.json()
        val access = data.text("access_token")
        val refresh = data.text("refresh_token") ?: previousRefresh
        val lifetime = data.text("expires_in")?.toLongOrNull()
        if (access == null || refresh == null || lifetime == null || lifetime <= 0 ||
            !data.text("token_type").equals("Bearer", ignoreCase = true)
        ) {
            throw PorterError("Spotify returned an incomplete connection. Connect again.")
        }
        return Session.Connected(clientId, access, refresh, System.currentTimeMillis() + lifetime * 1000)
            .also(::remember)
    }

    private suspend fun send(request: Request): Reply = suspendCancellableCoroutine { continuation ->
        val call = http.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                continuation.resumeWithException(PorterError("Couldn't reach Spotify. Check your internet connection and retry.", e))
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    val reply = response.use {
                        Reply(it.code, it.body.string(), it.header("Retry-After")?.toLongOrNull())
                    }
                    continuation.resume(reply)
                } catch (e: IOException) {
                    continuation.resumeWithException(PorterError("The connection to Spotify was interrupted. Try again.", e))
                }
            }
        })
    }

    private class Reply(val code: Int, val body: String, val retryAfter: Long?) {
        fun json(): JsonObject = when (code) {
            200 -> Json.parseToJsonElement(body) as? JsonObject
                ?: throw PorterError("Spotify returned an unexpected response. Try again.")
            403 -> throw PorterError(
                "Spotify denied access. Check app permissions, the User Management list and the app owner's Premium plan.",
            )
            404 -> throw PorterError("Spotify couldn't find this playlist. Refresh your lists and try again.")
            429 -> {
                val reason = if (body.contains("QUOTA_EXCEEDED")) "Personal quota reached" else "Too many requests"
                val whenToRetry = retryAfter?.let { "in $it seconds" } ?: "later"
                throw PorterError("$reason on Spotify. Try again $whenToRetry.")
            }
            else -> throw PorterError("Spotify couldn't complete the request (HTTP $code). Try again later.")
        }
    }
}
