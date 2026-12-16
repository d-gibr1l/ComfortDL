package com.comfort.app.util

import android.content.Context
import com.comfort.app.data.GalleryDlPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Remotely updatable rules for [BackgroundBrowserExtractor]: its timings, Instagram's CDN hosts,
 * login paths and avatar filter.
 *
 * Hosted in the public ComfortDL repo so Instagram CDN and timing changes can be fixed by editing a
 * single JSON file without shipping a new APK. Strictly gated behind
 * [GalleryDlPreferences.hasDevFeatures] so public release builds never fetch it.
 *
 * Data only, never code: the page-reading JavaScript stays in the app. That script runs in the
 * browser signed in to the user's Instagram, so a fetched one (unsigned) would have let anyone
 * who could push to the repo read the session. Nor a user agent, for the same reason in a
 * smaller way: it decides what Instagram serves the signed-in browser.
 */
object InstagramExtractorConfig {

    const val SOURCE_URL =
        "https://raw.githubusercontent.com/d-gibr1l/ComfortDL/main/config/ig_extractor_config.json"

    private const val CACHE_FILE = "ig_extractor_config.json"
    private const val META_FILE = "ig_extractor_config.meta.json"
    private const val REFRESH_INTERVAL_MS = 24L * 60L * 60L * 1000L
    /** After a failed check (offline, GitHub down): not again for this long, or every Instagram
     * download would try again. */
    private const val RETRY_AFTER_FAILURE_MS = 60L * 60L * 1000L

    /** Checks run here, not in a download: an unreachable host held one up to the 22 s the
     * connection allows, as a blocking read can't be cut short by a coroutine timeout. */
    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)
    private val checking = java.util.concurrent.atomic.AtomicBoolean(false)

    data class Config(
        val version: Int = 1,
        val isRemote: Boolean = false,
        val maxWaitMs: Long = 20_000L,
        val settleAfterVideoMs: Long = 2_500L,
        val settleAfterLoadMs: Long = 3_000L,
        val settleHighTierMs: Long = 900L,
        val settleLowTierMs: Long = 2_200L,
        val maxAttempts: Int = 2,
        val retryDelayMs: Long = 1_200L,
        val minGapMs: Long = 3_000L,
        val maxGapMs: Long = 8_000L,
        val maxLoadsPerHour: Int = 25,
        val mediaHostSuffixes: List<String> = listOf("cdninstagram.com", "fbcdn.net"),
        val authPathPrefixes: List<String> = listOf("/accounts/login", "/challenge", "/consent"),
        val smallAvatarPattern: String = """(?:[/._]s(?:150|240|320)x\d+[/._]|t51\.2885-19|profile_pic|thumbnail)""",
    ) {
        val smallAvatarRegex: Regex by lazy {
            runCatching { Regex(smallAvatarPattern, RegexOption.IGNORE_CASE) }
                .getOrElse { Regex(BUILT_IN.smallAvatarPattern, RegexOption.IGNORE_CASE) }
        }
    }

    sealed interface UpdateResult {
        data class Updated(val version: Int) : UpdateResult
        data class UpToDate(val version: Int) : UpdateResult
        data class Failed(val message: String) : UpdateResult
    }

    val BUILT_IN = Config()

    @Volatile
    private var cached: Config? = null

    private fun cacheFile(context: Context) = File(context.filesDir, CACHE_FILE)
    private fun metaFile(context: Context) = File(context.filesDir, META_FILE)

    /** Returns the active config (cached remote if valid, otherwise [BUILT_IN]). */
    fun current(context: Context): Config {
        if (!GalleryDlPreferences.hasDevFeatures(context)) return BUILT_IN
        cached?.let { return it }
        val f = cacheFile(context)
        val loaded = if (f.isFile) runCatching { parseConfig(f.readText(), isRemote = true) }.getOrNull() else null
        return (loaded ?: BUILT_IN).also { cached = it }
    }

    /** Clears any cached remote config and reverts to [BUILT_IN], and keeps it so: the daily check
     * is off until Update is pressed (it fetched the remote one again at the next download). */
    fun resetToBuiltIn(context: Context) {
        runCatching { cacheFile(context).delete() }
        writeMeta(context, Meta(pinnedBuiltIn = true))
        cached = BUILT_IN
    }

    /** The daily check, started for a download without holding it up: the download goes on with
     * the config it has, the next one gets a newer one. One check at a time. */
    fun refreshInBackground(context: Context) {
        if (!GalleryDlPreferences.hasDevFeatures(context)) return
        if (!checking.compareAndSet(false, true)) return
        val app = context.applicationContext
        scope.launch {
            try { ensureFresh(app) } finally { checking.set(false) }
        }
    }

    /**
     * Fetches the latest remote config from [SOURCE_URL] using ETag caching. No-op in release
     * builds, and skipped when [force] is false and checked within [REFRESH_INTERVAL_MS] (failed
     * within [RETRY_AFTER_FAILURE_MS]), or Reset kept the built-in one. [force] (Update) clears that.
     */
    suspend fun ensureFresh(context: Context, force: Boolean = false): UpdateResult = withContext(Dispatchers.IO) {
        if (!GalleryDlPreferences.hasDevFeatures(context)) {
            return@withContext UpdateResult.UpToDate(BUILT_IN.version)
        }
        val meta = readMeta(context)
        val now = System.currentTimeMillis()
        if (!force && (
                meta.pinnedBuiltIn ||
                    (meta.lastCheckedMs > 0L && now - meta.lastCheckedMs < REFRESH_INTERVAL_MS) ||
                    (meta.failedAtMs > 0L && now - meta.failedAtMs < RETRY_AFTER_FAILURE_MS)
                )
        ) {
            return@withContext UpdateResult.UpToDate(current(context).version)
        }
        fun failed(message: String): UpdateResult {
            writeMeta(context, meta.copy(failedAtMs = now))
            return UpdateResult.Failed(message)
        }
        runCatching {
            val conn = (URL(SOURCE_URL).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 12_000
                instanceFollowRedirects = true
                setRequestProperty("Accept", "application/json")
                if (!force && meta.etag.isNotBlank() && cacheFile(context).isFile) {
                    setRequestProperty("If-None-Match", meta.etag)
                }
            }
            try {
                val code = conn.responseCode
                if (code == HttpURLConnection.HTTP_NOT_MODIFIED) {
                    writeMeta(context, Meta(etag = meta.etag, lastCheckedMs = now))
                    return@withContext UpdateResult.UpToDate(current(context).version)
                }
                if (code !in 200..299) {
                    return@withContext failed("HTTP $code")
                }
                val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val parsed = parseConfig(body, isRemote = true)
                    ?: return@withContext failed("Invalid config JSON")
                val tmp = File(context.filesDir, "$CACHE_FILE.tmp")
                tmp.writeText(body, Charsets.UTF_8)
                val target = cacheFile(context)
                if (!tmp.renameTo(target)) {
                    target.writeText(body, Charsets.UTF_8)
                    tmp.delete()
                }
                val newEtag = conn.getHeaderField("ETag")?.trim().orEmpty()
                writeMeta(context, Meta(etag = newEtag, lastCheckedMs = now))
                cached = parsed
                UpdateResult.Updated(parsed.version)
            } finally {
                conn.disconnect()
            }
        }.getOrElse { err ->
            failed(err.message ?: err.javaClass.simpleName)
        }
    }

    private fun parseConfig(rawJson: String, isRemote: Boolean): Config? {
        val obj = runCatching { JSONObject(rawJson) }.getOrNull() ?: return null
        val version = obj.optInt("version", 0)
        if (version < 1) return null

        val hosts = readStringList(obj.optJSONArray("mediaHostSuffixes"))
            .ifEmpty { BUILT_IN.mediaHostSuffixes }
        val authPrefixes = readStringList(obj.optJSONArray("authPathPrefixes"))
            .ifEmpty { BUILT_IN.authPathPrefixes }
        val avatarPattern = obj.optString("smallAvatarPattern").trim()
            .ifBlank { BUILT_IN.smallAvatarPattern }
        // Validate regex before accepting the remote config.
        if (runCatching { Regex(avatarPattern, RegexOption.IGNORE_CASE) }.isFailure) return null

        val minGap = obj.optLong("minGapMs", BUILT_IN.minGapMs).coerceIn(0L, 30_000L)
        val maxGap = obj.optLong("maxGapMs", BUILT_IN.maxGapMs).coerceIn(minGap, 60_000L)
        return Config(
            version = version,
            isRemote = isRemote,
            maxWaitMs = obj.optLong("maxWaitMs", BUILT_IN.maxWaitMs).coerceIn(5_000L, 60_000L),
            settleAfterVideoMs = obj.optLong("settleAfterVideoMs", BUILT_IN.settleAfterVideoMs).coerceIn(500L, 15_000L),
            settleAfterLoadMs = obj.optLong("settleAfterLoadMs", BUILT_IN.settleAfterLoadMs).coerceIn(500L, 15_000L),
            settleHighTierMs = obj.optLong("settleHighTierMs", BUILT_IN.settleHighTierMs).coerceIn(300L, 10_000L),
            settleLowTierMs = obj.optLong("settleLowTierMs", BUILT_IN.settleLowTierMs).coerceIn(500L, 15_000L),
            maxAttempts = obj.optInt("maxAttempts", BUILT_IN.maxAttempts).coerceIn(1, 4),
            retryDelayMs = obj.optLong("retryDelayMs", BUILT_IN.retryDelayMs).coerceIn(300L, 10_000L),
            minGapMs = minGap,
            maxGapMs = maxGap,
            maxLoadsPerHour = obj.optInt("maxLoadsPerHour", BUILT_IN.maxLoadsPerHour).coerceIn(0, 200),
            mediaHostSuffixes = hosts,
            authPathPrefixes = authPrefixes,
            smallAvatarPattern = avatarPattern,
        )
    }

    private fun readStringList(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val s = arr.optString(i).trim()
                if (s.isNotEmpty()) add(s)
            }
        }
    }

    private data class Meta(
        val etag: String = "",
        val lastCheckedMs: Long = 0L,
        val failedAtMs: Long = 0L,
        /** Reset pressed: the built-in config until Update. */
        val pinnedBuiltIn: Boolean = false,
    )

    private fun readMeta(context: Context): Meta {
        val f = metaFile(context)
        if (!f.isFile) return Meta()
        return runCatching {
            val obj = JSONObject(f.readText())
            Meta(
                etag = obj.optString("etag").trim(),
                lastCheckedMs = obj.optLong("lastCheckedMs", 0L),
                failedAtMs = obj.optLong("failedAtMs", 0L),
                pinnedBuiltIn = obj.optBoolean("pinnedBuiltIn", false),
            )
        }.getOrDefault(Meta())
    }

    private fun writeMeta(context: Context, meta: Meta) {
        runCatching {
            val obj = JSONObject()
                .put("etag", meta.etag)
                .put("lastCheckedMs", meta.lastCheckedMs)
                .put("failedAtMs", meta.failedAtMs)
                .put("pinnedBuiltIn", meta.pinnedBuiltIn)
            metaFile(context).writeText(obj.toString(), Charsets.UTF_8)
        }
    }
}
