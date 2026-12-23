package app.motif.transfer

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink

internal class SoundCloudProblem(val description: String, val status: Int = 0) : Exception(description)

// Responses, request URLs and serialization exceptions can contain credentials or personal data.
internal fun Exception.soundCloudMessage(): String = when (this) {
    is CancellationException -> throw this
    is SoundCloudProblem -> description
    is IOException -> "Couldn't reach SoundCloud or your Worker. Check your connection and try again."
    else -> "Couldn't read the SoundCloud data. Try again."
}

@Serializable
private class Grant(
    @SerialName("access_token") val access: String,
    @SerialName("refresh_token") val refresh: String,
    @SerialName("expires_in") val lifetime: Long,
)

private class Reply(val code: Int, val text: String, val retryAfter: Long?)

// Prevent transparent HTTP follow-ups from replaying a one-use grant.
private class GrantBody(data: String) : RequestBody() {
    private val bytes = data.encodeToByteArray()
    override fun contentType() = "application/json; charset=utf-8".toMediaType()
    override fun contentLength() = bytes.size.toLong()
    override fun isOneShot() = true
    override fun writeTo(sink: BufferedSink) { sink.write(bytes) }
}

internal object SoundCloudHttp {
    private val client = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .callTimeout(25, TimeUnit.SECONDS)
        .build()

    suspend fun exchange(setup: SoundCloudSetup, code: String, verifier: String): SoundCloudTokens =
        grant(setup, buildJsonObject {
            put("client_id", setup.clientId)
            put("grant_type", "authorization_code")
            put("code", code)
            put("code_verifier", verifier)
        }.toString())

    suspend fun refresh(setup: SoundCloudSetup, refresh: String): SoundCloudTokens =
        grant(setup, buildJsonObject {
            put("client_id", setup.clientId)
            put("grant_type", "refresh_token")
            put("refresh_token", refresh)
        }.toString())

    private suspend fun grant(setup: SoundCloudSetup, data: String): SoundCloudTokens {
        val request = Request.Builder().url(setup.endpoint)
            .header("Authorization", "Bearer ${setup.workerKey}")
            .post(GrantBody(data))
        val reply = send(request, 32_768L)
        when (reply.code) {
            200 -> Unit
            400 -> throw SoundCloudProblem("SoundCloud rejected the grant. Check the redirect URI and connect again.")
            401, 403 -> throw SoundCloudProblem("Check your Worker key and the SoundCloud client ID.")
            429 -> throw limited(reply.retryAfter)
            else -> throw SoundCloudProblem("The token Worker is unavailable. Check its URL and configuration.")
        }
        val tokens = soundCloudJson.decodeFromString<Grant>(reply.text)
        require(tokens.access.validToken() && tokens.refresh.validToken() && tokens.lifetime in 1L..604_800L)
        return SoundCloudTokens(tokens.access, tokens.refresh, System.currentTimeMillis() + tokens.lifetime * 1000L)
    }

    private fun String.validToken() = length in 1..8192 && all { it in '!'..'~' }

    suspend fun api(url: HttpUrl, access: String, disconnect: Boolean): String {
        require(url.isHttps && url.host == "api.soundcloud.com" && url.port == 443)
        val request = Request.Builder().url(url).header("Authorization", "OAuth $access")
        if (disconnect) request.post(ByteArray(0).toRequestBody())
        var attempt = 0
        while (true) {
            val reply = send(request, 8L * 1024 * 1024)
            if (reply.code == (if (disconnect) 204 else 200)) return reply.text
            if (!disconnect && reply.code in setOf(429, 502, 503, 504) && attempt < 2) {
                val wait = maxOf(1L shl attempt, reply.retryAfter ?: 0L)
                if (wait <= 4L) {
                    delay(wait * 1000L)
                    attempt++
                    continue
                }
            }
            val message = when (reply.code) {
                401 -> "SoundCloud no longer accepts this connection. Disconnect and connect again."
                403 -> "Your account or app doesn't have access to this SoundCloud list."
                404 -> "This list is no longer available on SoundCloud."
                429 -> throw limited(reply.retryAfter)
                else -> "SoundCloud couldn't complete the request (${reply.code}). Try again later."
            }
            throw SoundCloudProblem(message, reply.code)
        }
    }

    private fun limited(seconds: Long?): SoundCloudProblem {
        val whenToRetry = if (seconds != null && seconds > 0) "in $seconds seconds" else "later"
        return SoundCloudProblem("SoundCloud request limit reached. Try again $whenToRetry.", 429)
    }

    private suspend fun send(builder: Request.Builder, maxBytes: Long): Reply = suspendCancellableCoroutine { cont ->
        val call = client.newCall(builder.header("Accept", "application/json; charset=utf-8")
            .header("Cache-Control", "no-store").header("User-Agent", "Motif/0.1.1").build())
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = cont.resumeWithException(e)

            override fun onResponse(call: Call, response: Response) {
                val reply = try {
                    response.use {
                        val reset = it.header("X-Ratelimit-Reset")?.toLongOrNull()
                        val wait = it.header("Retry-After")?.toLongOrNull()
                            ?: reset?.minus(System.currentTimeMillis() / 1000L)
                        val text = if (!it.isSuccessful) "" else {
                            val source = it.body.source()
                            if (source.request(maxBytes + 1)) throw SoundCloudProblem("The SoundCloud response is too large.")
                            source.readUtf8()
                        }
                        Reply(it.code, text, wait)
                    }
                } catch (e: Exception) {
                    cont.resumeWithException(e)
                    return
                }
                cont.resume(reply)
            }
        })
    }
}
