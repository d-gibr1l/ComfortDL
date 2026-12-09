// Adapted from Mixify (https://github.com/MixifyTeam/Mixify, GPL-3.0), as Comfort is.
package com.comfort.app.music.lyrics

import com.comfort.app.music.lyrics.LyricsHttpClient as Http
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Shared plumbing for the lyric providers.
 *
 * They are all raced against each other by [LyricsRepository], so a provider
 * that hangs holds up the whole lookup. [LYRICS_TIMEOUT_SECONDS] is deliberately
 * far shorter than [Http]'s stream-oriented timeouts: a lyric that arrives
 * after the second chorus is of no use to anyone, and the fallbacks behind it
 * are the better answer.
 */
private const val LYRICS_TIMEOUT_SECONDS = 6L

internal const val LYRICS_AGENT = "Comfort (https://github.com/d-gibr1l/ComfortDL)"

val lyricsJson = Json { ignoreUnknownKeys = true; isLenient = true }

private val client by lazy {
    // Derived from the shared client, so the connection pool and DNS stay
    // common — only the deadline differs.
    Http.client.newBuilder()
        .callTimeout(LYRICS_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .connectTimeout(3, TimeUnit.SECONDS)
        .build()
}

// PaxSenix's authenticated routes often have to query an upstream catalogue
// before answering. Keep the fast deadline for the ordinary providers, but
// match PaxSenix's own client timeout here so valid requests are not discarded
// while its backend is still resolving a track.
private val authenticatedClient by lazy {
    client.newBuilder()
        .callTimeout(15, TimeUnit.SECONDS)
        .connectTimeout(10, TimeUnit.SECONDS)
        .build()
}

/**
 * One source's lookup, in its coroutine context: [failed] once a request of it didn't get an
 * answer (no connection, a timeout, a server error). Its "nothing found" is then not an answer,
 * and isn't kept as one (OnlineLyrics), or a song played offline went without lyrics for a week.
 */
internal class LyricsAttempt : AbstractCoroutineContextElement(Key) {
    @Volatile var failed = false
    companion object Key : CoroutineContext.Key<LyricsAttempt>
}

/**
 * [request]'s body when it succeeds, else null. Cancelling the coroutine cancels the request: a
 * blocking execute() ran on after its source lost the race or its time ran out, and the lookup
 * waited for it. A request that got no answer marks the [LyricsAttempt].
 */
private suspend fun send(client: OkHttpClient, request: Request): String? {
    val call = client.newCall(request)
    return try {
        suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = cont.resumeWithException(e)
                override fun onResponse(call: Call, response: Response) {
                    runCatching {
                        response.use {
                            // A server error or a rate limit isn't the song missing.
                            if (it.code >= 500 || it.code == 429) throw IOException("HTTP ${it.code}")
                            if (it.isSuccessful) it.body?.string() else null
                        }
                    }.fold({ cont.resume(it) }, { cont.resumeWithException(it) })
                }
            })
        }
    } catch (e: IOException) {
        currentCoroutineContext()[LyricsAttempt]?.failed = true
        null
    }
}

/** Body of a successful GET, or null (see [send]). */
internal suspend fun lyricsGet(url: String): String? = send(
    client,
    Request.Builder().url(url)
        .header("User-Agent", LYRICS_AGENT)
        .header("Accept", "application/json")
        .build(),
)

/** Body of an authenticated provider GET without service-specific browser headers. */
internal suspend fun lyricsGetBearer(url: String, bearer: String): String? {
    if (bearer.isBlank()) return null
    return send(
        authenticatedClient,
        Request.Builder().url(url)
            .header("User-Agent", LYRICS_AGENT)
            .header("Accept", "application/json, text/plain, */*")
            .header("Authorization", "Bearer $bearer")
            .build(),
    )
}

/**
 * [lyricsGet], with a bearer token and the headers Apple's own web player
 * sends alongside one — `amp-api.music.apple.com` answers a token with no
 * `Origin` at all the same way it answers a wrong one, with a 403.
 */
internal suspend fun lyricsGetAuthorized(url: String, bearer: String): String? = send(
    client,
    Request.Builder().url(url)
        .header("User-Agent", LYRICS_AGENT)
        .header("Accept", "application/json")
        .header("Authorization", "Bearer $bearer")
        .header("Origin", "https://music.apple.com")
        .header("Referer", "https://music.apple.com/")
        .build(),
)

/** Comfort's HTTP client for the lyrics lookups (Mixify's shared Http.client). */
internal object LyricsHttpClient {
    val client: okhttp3.OkHttpClient by lazy {
        okhttp3.OkHttpClient.Builder()
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
    }
}
