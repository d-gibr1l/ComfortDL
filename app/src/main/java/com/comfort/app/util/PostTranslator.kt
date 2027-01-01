package com.comfort.app.util

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.Locale
import java.util.concurrent.TimeUnit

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

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .callTimeout(8, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    private val cacheLock = Any()
    private val cache = object : LinkedHashMap<Pair<String, String>, Translation>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<String, String>, Translation>?): Boolean =
            size > MAX_CACHE_ENTRIES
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

    internal fun primaryLanguageCode(tag: String): String =
        when (val base = tag.lowercase(Locale.ROOT).substringBefore('-').substringBefore('_')) {
            "iw" -> "he"
            "in" -> "id"
            else -> base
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

        val result = withContext(Dispatchers.IO) {
            runCatching {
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
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val raw = resp.body?.string().orEmpty()
                    parseGtxResponse(raw, query, targetLanguage)
                }
            }.getOrNull()
        } ?: return null

        val translatedBody = if (truncated && !result.alreadyInTargetLanguage && !result.translatedText.endsWith("…")) {
            result.translatedText + "…"
        } else {
            result.translatedText
        }
        val full = result.copy(translatedText = prefix + translatedBody)
        synchronized(cacheLock) { cache[cacheKey] = full }
        return full
    }

    /**
     * Returns the translated text only when [text] is detected to be in a different language from
     * [targetLanguage]; returns `null` if already in [targetLanguage] or if translation fails.
     */
    suspend fun translateIfForeign(
        text: String,
        targetLanguage: String = deviceTargetLanguage(),
    ): String? {
        val res = translate(text, targetLanguage) ?: return null
        return if (res.alreadyInTargetLanguage) null else res.translatedText
    }
}
