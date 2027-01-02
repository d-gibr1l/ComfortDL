package com.comfort.app.util

import android.content.Context
import com.comfort.app.data.GalleryDlPreferences
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Credentials
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import java.net.URLDecoder
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/**
 * Lightweight on-demand and optional auto-translator for foreign-language post captions and titles
 * (e.g. X/Twitter posts). Uses Google Translate's public GTX endpoint over HTTPS with no cookies,
 * preserves leading `@handle - ` author prefixes, and caches recent translations in memory.
 */
object PostTranslator {

    data class Translation(
        val translatedText: String,
        val sourceLanguage: String,
        val targetLanguage: String,
        val alreadyInTargetLanguage: Boolean,
    )

    private const val MAX_CACHE_ENTRIES = 128
    private const val MAX_QUERY_CHARS = 1500
    private const val MAX_RESPONSE_BYTES = 64 * 1024

    internal data class ProxyConfig(
        val proxy: Proxy,
        val username: String? = null,
        val password: String? = null,
    )

    private val baseClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .callTimeout(8, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    @Volatile private var cachedProxy: Pair<String, OkHttpClient>? = null

    /** Parses the user's proxy URL for OkHttp: NO_PROXY when empty, or null when the configured
     * proxy cannot be used by OkHttp (e.g. an https:// proxy, SOCKS with credentials, or malformed
     * URI) so requests never silently bypass the user's proxy. */
    internal fun proxyConfigFor(proxyUrl: String): ProxyConfig? {
        val trimmed = proxyUrl.trim()
        if (trimmed.isEmpty()) return ProxyConfig(Proxy.NO_PROXY)
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val type = when (uri.scheme?.lowercase(Locale.ROOT)) {
            "http" -> Proxy.Type.HTTP
            "socks4", "socks4a", "socks5", "socks5h" -> Proxy.Type.SOCKS
            else -> return null
        }
        val host = uri.host?.takeIf { it.isNotBlank() } ?: return null
        val port = uri.port
        if (port <= 0) return null
        val rawUserInfo = uri.rawUserInfo
        if (type == Proxy.Type.SOCKS && !rawUserInfo.isNullOrEmpty()) return null
        val username = rawUserInfo?.substringBefore(':')?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrNull() }
        val password = rawUserInfo?.takeIf { ':' in it }?.substringAfter(':')?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrNull() }
        return ProxyConfig(
            proxy = Proxy(type, InetSocketAddress.createUnresolved(host, port)),
            username = username,
            password = password,
        )
    }

    private fun clientForProxy(proxyUrl: String): OkHttpClient? {
        val key = proxyUrl.trim()
        if (key.isEmpty()) return baseClient
        cachedProxy?.let { (url, client) -> if (url == key) return client }
        val cfg = proxyConfigFor(key) ?: return null
        val built = baseClient.newBuilder()
            .proxy(cfg.proxy)
            .apply {
                if (cfg.username != null) {
                    proxyAuthenticator { _, response ->
                        if (response.request.header("Proxy-Authorization") != null) return@proxyAuthenticator null
                        val cred = Credentials.basic(cfg.username, cfg.password.orEmpty())
                        response.request.newBuilder().header("Proxy-Authorization", cred).build()
                    }
                }
            }
            .build()
        cachedProxy = key to built
        return built
    }

    private val cacheLock = Any()
    private val cache = object : LinkedHashMap<Pair<String, String>, Translation>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<String, String>, Translation>?): Boolean =
            size > MAX_CACHE_ENTRIES
    }

    /** Clears cached translations (called when Private Vault locks so private captions don't stay in RAM). */
    fun clearCache() {
        synchronized(cacheLock) { cache.clear() }
    }

    /** Normalized target language tag for the active device/app locale (e.g. "en", "zh-CN", "he"). */
    fun deviceTargetLanguage(locale: Locale = Locale.getDefault()): String {
        val lang = when (val raw = locale.language.lowercase(Locale.ROOT)) {
            "iw" -> "he"
            "in" -> "id"
            "ji" -> "yi"
            "" -> "en"
            else -> raw
        }
        return if (lang == "zh") {
            val country = locale.country.uppercase(Locale.ROOT)
            if (country == "TW" || country == "HK" || country == "MO") "zh-TW" else "zh-CN"
        } else {
            lang
        }
    }

    private val FILE_EXT_REGEX = Regex("""\.[A-Za-z0-9]{2,5}$""")
    private val CAMERA_OR_ID_REGEX = Regex(
        """^(?:(?:IMG|VID|PXL|DSC|DCIM|MOV|MVI|AUD|REC|Screenshot|ScreenRecording|Screen_Recording|photo|video|image|media|download|file)[-_ ]?)?\d[\d_-]*(?:_[A-Za-z0-9]{1,16})?$""",
        RegexOption.IGNORE_CASE,
    )
    private val HEX_HASH_REGEX = Regex("""^[0-9a-fA-F]{8,}$""")
    private val HANDLE_AND_ID_REGEX = Regex("""^[A-Za-z0-9._-]{1,32}_\d{6,}(?:_\d+)?$""")

    /** True when [text] is just a single raw http(s) URL with no caption text around it. */
    fun isUrlOnly(text: String): Boolean {
        val trimmed = text.trim()
        return (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)) &&
            !trimmed.any { it.isWhitespace() }
    }

    /**
     * Extracts translatable caption text from a media filename, or returns `null` for raw IDs,
     * camera/screenshot timestamps, and hashes where a Translate button would just be noise.
     * Only strips actual file extensions (2–5 ASCII alphanumerics) so dots in titles like
     * `"v1.2 update"` are preserved.
     */
    fun captionFromFilename(filename: String): String? {
        val stem = filename.trim().replace(FILE_EXT_REGEX, "").trim()
        if (stem.isEmpty() || isUrlOnly(stem)) return null
        val normalized = if (!stem.contains(' ') && stem.contains('_') && !stem.startsWith("@")) {
            stem.replace('_', ' ').trim()
        } else {
            stem
        }
        if (normalized.any { it.isLetter() && it.code > 127 }) return normalized
        if (CAMERA_OR_ID_REGEX.matches(stem) || HEX_HASH_REGEX.matches(stem) || HANDLE_AND_ID_REGEX.matches(stem)) {
            return null
        }
        val letterCount = normalized.count { it.isLetter() }
        if (letterCount < 3) return null
        return normalized
    }

    /**
     * Splits a leading `@handle - ` author prefix so usernames are not mangled by machine
     * translation, while leaving ordinary hyphenated captions (e.g. `"速報 - 東京で大雪"`) intact.
     */
    internal fun splitAuthorPrefix(text: String): Pair<String, String> {
        if (!text.startsWith("@")) return "" to text
        val sep = text.indexOf(" - ")
        if (sep in 2..48) {
            val handle = text.substring(1, sep)
            val body = text.substring(sep + 3)
            if (body.isNotBlank() && !handle.any { it.isWhitespace() }) {
                return text.substring(0, sep + 3) to body
            }
        }
        return "" to text
    }

    internal fun primaryLanguageCode(tag: String): String {
        val lower = tag.lowercase(Locale.ROOT).replace('_', '-')
        val base = lower.substringBefore('-')
        if (base == "zh") {
            val sub = lower.substringAfter('-', "")
            return if (sub.startsWith("tw") || sub.startsWith("hk") || sub.startsWith("mo") || sub.startsWith("hant")) {
                "zh-tw"
            } else {
                "zh-cn"
            }
        }
        return when (base) {
            "iw" -> "he"
            "in" -> "id"
            else -> base
        }
    }

    internal fun parseGtxResponse(
        body: String,
        originalBody: String,
        targetLang: String,
    ): Translation? {
        val root = runCatching { Json.parseToJsonElement(body) as? JsonArray }.getOrNull() ?: return null
        val segments = root.getOrNull(0) as? JsonArray ?: return null
        val sb = StringBuilder()
        for (item in segments) {
            val seg = item as? JsonArray ?: continue
            val piece = (seg.getOrNull(0) as? JsonPrimitive)?.contentOrNull.orEmpty()
            if (piece.isNotEmpty()) sb.append(piece)
        }
        val translated = sb.toString().trim()
        if (translated.isEmpty()) return null
        val sourceLang = (root.getOrNull(2) as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        val sameLang = sourceLang.isNotEmpty() &&
            primaryLanguageCode(sourceLang) == primaryLanguageCode(targetLang)
        val sameText = translated.equals(originalBody.trim(), ignoreCase = true)
        return Translation(
            translatedText = translated,
            sourceLanguage = sourceLang,
            targetLanguage = targetLang,
            alreadyInTargetLanguage = sameLang || sameText,
        )
    }

    internal fun truncateForQuery(text: String, maxChars: Int = MAX_QUERY_CHARS): Pair<String, Boolean> {
        val clean = text.trim()
        if (clean.length <= maxChars) return clean to false
        val slice = clean.substring(0, maxChars)
        val searchFloor = (maxChars - 150).coerceAtLeast(0)
        var cut = -1
        for (i in slice.lastIndex downTo searchFloor) {
            val ch = slice[i]
            if (ch.isWhitespace() || ch in "。、.!?！？") {
                cut = if (ch.isWhitespace()) i else i + 1
                break
            }
        }
        val capped = (if (cut > 0) slice.substring(0, cut) else slice).trimEnd()
        return capped to true
    }

    /**
     * Translates [text] into [targetLanguage] (defaults to the active app/device language).
     * Returns `null` if [text] is blank or the network request fails.
     */
    suspend fun translate(
        text: String,
        targetLanguage: String = deviceTargetLanguage(),
        context: Context? = null,
    ): Translation? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        val cacheKey = trimmed to targetLanguage
        synchronized(cacheLock) {
            cache[cacheKey]?.let { return it }
        }
        val (prefix, bodyText) = splitAuthorPrefix(trimmed)
        val (query, truncated) = truncateForQuery(bodyText)
        if (query.isEmpty()) return null

        val proxyUrl = context?.let { GalleryDlPreferences.getEffectiveProxyUrl(it) }.orEmpty()
        val httpClient = clientForProxy(proxyUrl) ?: return null

        val url = HttpUrl.Builder()
            .scheme("https")
            .host("translate.googleapis.com")
            .addPathSegments("translate_a/single")
            .addQueryParameter("client", "gtx")
            .addQueryParameter("sl", "auto")
            .addQueryParameter("tl", targetLanguage)
            .addQueryParameter("dt", "t")
            .build()
        // Send q in a POST form body so long non-Latin captions (which expand up to 9x
        // when percent-encoded) never hit HTTP 414 URI Too Long.
        val body = FormBody.Builder()
            .add("q", query)
            .build()
        val req = Request.Builder()
            .url(url)
            .post(body)
            .header("User-Agent", "Mozilla/5.0")
            .build()
        val raw = executeCancellable(httpClient.newCall(req)) ?: return null
        val result = parseGtxResponse(raw, query, targetLanguage) ?: return null

        val translatedBody = if (truncated && !result.alreadyInTargetLanguage && !result.translatedText.endsWith("…")) {
            result.translatedText + "…"
        } else {
            result.translatedText
        }
        val full = result.copy(translatedText = prefix + translatedBody)
        synchronized(cacheLock) { cache[cacheKey] = full }
        return full
    }

    private suspend fun executeCancellable(call: Call): String? = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { runCatching { call.cancel() } }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resume(null)
            }

            override fun onResponse(call: Call, response: Response) {
                val text = runCatching {
                    response.use { resp ->
                        if (!resp.isSuccessful) return@use null
                        val body = resp.body ?: return@use ""
                        if (body.contentLength() > MAX_RESPONSE_BYTES) return@use null
                        val buf = java.io.ByteArrayOutputStream()
                        val chunk = ByteArray(4096)
                        body.byteStream().use { input ->
                            while (true) {
                                val n = input.read(chunk)
                                if (n < 0) break
                                if (buf.size() + n > MAX_RESPONSE_BYTES) return@use null
                                buf.write(chunk, 0, n)
                            }
                        }
                        buf.toString(Charsets.UTF_8.name())
                    }
                }.getOrNull()
                if (cont.isActive) cont.resume(text)
            }
        })
    }

    /**
     * Returns the translated text only when [text] is detected to be in a different language from
     * [targetLanguage]; returns `null` if already in [targetLanguage] or if translation fails.
     */
    suspend fun translateIfForeign(
        text: String,
        targetLanguage: String = deviceTargetLanguage(),
        context: Context? = null,
    ): String? {
        val res = translate(text, targetLanguage, context) ?: return null
        return if (res.alreadyInTargetLanguage) null else res.translatedText
    }
}
