package com.comfort.app.music.lyrics

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.IOException
import java.io.StringReader
import java.net.URI
import java.net.URLEncoder
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs

/**
 * Aligns synced lyrics to YouTube music videos / uploads that carry an intro or outro
 * different from the studio audio version (e.g. a 6s cinematic MV intro before the song starts).
 *
 * Uses two independent signals:
 * 1. YouTube's `timedtext` format-3 captions (1D-RANSAC consensus over 3-word n-gram matches).
 * 2. SponsorBlock `music_offtopic` intro segments (lazily fetched only when captions yield no
 *    offset and the file duration has headroom for the shift).
 */
object YouTubeLyricsAligner {

    data class TimedWord(val timeMs: Long, val word: String)

    data class CaptionTrack(
        val languageCode: String,
        val kind: String?,
        val baseUrl: String,
    )

    data class Signals(
        val captionWords: List<TimedWord> = emptyList(),
        val sponsorBlockJson: String? = null,
        val captionTracks: List<CaptionTrack> = emptyList(),
        val originalAudioLanguage: String? = null,
        val defaultCaptionTrackIndex: Int? = null,
        val fetchedTrackUrl: String? = null,
    )

    private data class Match(val lineIndex: Int, val dtMs: Long)

    private data class Cluster(
        val distinctCount: Int,
        val median: Long,
        val mad: Long,
        val spread: Long,
    )

    private const val INNERTUBE_PLAYER_URL = "https://www.youtube.com/youtubei/v1/player"
    private const val SPONSORBLOCK_API_URL = "https://sponsor.ajay.app/api/skipSegments"
    private const val ANDROID_CLIENT_VERSION = "20.10.38"
    private const val SIGNALS_TIMEOUT_MS = 2_500L
    private const val ALT_CAPTION_TIMEOUT_MS = 1_500L

    private const val MIN_OFFSET_MS = -30_000L
    private const val MAX_OFFSET_MS = 60_000L
    private const val MAX_HITS_PER_NGRAM = 16
    private const val MAX_CANDIDATES = 2_000
    private const val CLUSTER_WINDOW_MS = 1_500L
    private const val MAX_MAD_MS = 1_000L
    private const val MIN_APPLY_OFFSET_MS = 600L
    private const val TWO_MATCH_DURATION_DELTA_MS = 3_000L
    private const val TWO_MATCH_MAX_SPREAD_MS = 1_000L
    private const val SPONSORBLOCK_HEADROOM_TOLERANCE_MS = 2_000L

    private val VIDEO_ID_REGEX = Regex("^[A-Za-z0-9_-]{11}$")
    private val COMBINING_MARKS_REGEX = Regex("\\p{Mn}+")
    private val ARABIC_TASHKEEL_AND_TATWEEL_REGEX = Regex("[\\u064B-\\u065F\\u0670\\u0640]+")
    private val WHITESPACE_REGEX = Regex("\\s+")
    private val INLINE_ANNOTATION_REGEX = Regex("\\[[^\\]]*]|\\([^)]*\\)")
    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

    private val alignClient by lazy {
        LyricsHttpClient.client.newBuilder()
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(2, TimeUnit.SECONDS)
            .callTimeout(2500, TimeUnit.MILLISECONDS)
            .build()
    }

    /**
     * Extracts the 11-character YouTube video ID from standard watch, music, short, shorts,
     * and embed URLs. Returns `null` for non-YouTube URLs or blank input.
     */
    fun extractVideoId(url: String): String? {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return null
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val host = uri.host?.lowercase(Locale.ROOT)?.removePrefix("www.") ?: return null
        val path = uri.path.orEmpty()
        val candidate = when (host) {
            "youtu.be" -> path.trimStart('/').substringBefore('/').substringBefore('?')
            "youtube.com", "m.youtube.com", "music.youtube.com" -> when {
                path.startsWith("/shorts/") -> path.removePrefix("/shorts/").substringBefore('/')
                path.startsWith("/embed/") -> path.removePrefix("/embed/").substringBefore('/')
                path == "/watch" || path == "/watch/" -> queryParam(uri.rawQuery, "v")
                else -> null
            }
            else -> null
        } ?: return null
        return candidate.takeIf { VIDEO_ID_REGEX.matches(it) }
    }

    private fun queryParam(rawQuery: String?, name: String): String? {
        if (rawQuery.isNullOrEmpty()) return null
        val prefix = "$name="
        for (part in rawQuery.split('&')) {
            if (part.startsWith(prefix)) {
                return part.substring(prefix.length)
            }
        }
        return null
    }

    /**
     * Normalizes a lyric or caption token for fuzzy cross-source matching:
     * strips diacritics/combining marks, Arabic tashkeel/tatweel, folds common Arabic
     * letter variants, lowercases with [Locale.ROOT], and keeps only letters and digits
     * (so apostrophes in contractions like `I'm` / `don't` fold to `im` / `dont`).
     */
    fun normalizeToken(raw: String): String {
        if (raw.isEmpty()) return ""
        val decomposed = Normalizer.normalize(raw, Normalizer.Form.NFD)
        val stripped = ARABIC_TASHKEEL_AND_TATWEEL_REGEX.replace(
            COMBINING_MARKS_REGEX.replace(decomposed, ""),
            "",
        )
        val out = StringBuilder(stripped.length)
        for (ch in stripped) {
            val folded = when (ch) {
                'أ', 'إ', 'آ', 'ٱ' -> 'ا'
                'ى' -> 'ي'
                'ة' -> 'ه'
                else -> ch
            }
            if (folded.isLetterOrDigit()) {
                out.append(folded)
            }
        }
        return out.toString().lowercase(Locale.ROOT)
    }

    /**
     * Parses YouTube `timedtext format="3"` XML into timestamped word tokens,
     * skipping bracketed/parenthesized annotations such as `[Music]` or `[Applause]`.
     */
    fun parseTimedTextWords(xml: String): List<TimedWord> {
        if (xml.isBlank()) return emptyList()
        return runCatching {
            val factory = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = false
                harden("http://apache.org/xml/features/disallow-doctype-decl")
                harden("http://xml.org/sax/features/external-general-entities", false)
                harden("http://xml.org/sax/features/external-parameter-entities", false)
                harden(XMLConstants.FEATURE_SECURE_PROCESSING)
                runCatching { isExpandEntityReferences = false }
            }
            val document = factory.newDocumentBuilder().parse(InputSource(StringReader(xml)))
            val paragraphs = document.getElementsByTagName("p")
            val result = ArrayList<TimedWord>()

            for (i in 0 until paragraphs.length) {
                val p = paragraphs.item(i) as? Element ?: continue
                val tBase = p.getAttribute("t").toLongOrNull() ?: continue
                val spanNodes = p.getElementsByTagName("s")
                if (spanNodes.length > 0) {
                    for (j in 0 until spanNodes.length) {
                        val s = spanNodes.item(j) as? Element ?: continue
                        val wt = tBase + (s.getAttribute("t").toLongOrNull() ?: 0L)
                        emitWords(s.textContent.orEmpty(), wt, result)
                    }
                } else {
                    emitWords(p.textContent.orEmpty(), tBase, result)
                }
            }
            result.sortBy { it.timeMs }
            result
        }.getOrDefault(emptyList())
    }

    private fun DocumentBuilderFactory.harden(feature: String, value: Boolean = true) {
        runCatching { setFeature(feature, value) }
    }

    private fun emitWords(rawText: String, timeMs: Long, out: MutableList<TimedWord>) {
        val cleaned = INLINE_ANNOTATION_REGEX.replace(rawText, " ").trim()
        if (cleaned.isEmpty()) return
        for (token in cleaned.split(WHITESPACE_REGEX)) {
            if (token.isNotEmpty()) {
                out.add(TimedWord(timeMs = timeMs, word = token))
            }
        }
    }

    /**
     * Estimates the offset (in ms) to add to [lines] so they align with [captionWords]
     * using 1D-RANSAC consensus clustering over 3-word n-gram matches.
     * Returns `0L` when no reliable offset is found or when already synced (< 600ms).
     */
    fun estimateOffsetMs(
        lines: List<LyricLine>,
        captionWords: List<TimedWord>,
        fileDurationMs: Long,
    ): Long {
        val capTokens = captionWords.mapNotNull { tw ->
            normalizeToken(tw.word).takeIf { it.isNotEmpty() }?.let { tw.timeMs to it }
        }
        if (capTokens.size < 3) return 0L

        val capIndex = HashMap<String, MutableList<Long>>(capTokens.size)
        for (i in 0..capTokens.size - 3) {
            val key = "${capTokens[i].second} ${capTokens[i + 1].second} ${capTokens[i + 2].second}"
            capIndex.getOrPut(key) { ArrayList(2) }.add(capTokens[i].first)
        }

        val candidates = ArrayList<Match>()
        fun addNearestHits(lineIndex: Int, lineMs: Long, hits: List<Long>): Boolean {
            if (hits.size <= MAX_HITS_PER_NGRAM) {
                for (capTimeMs in hits) {
                    val dtMs = capTimeMs - lineMs
                    if (dtMs in MIN_OFFSET_MS..MAX_OFFSET_MS) {
                        candidates.add(Match(lineIndex, dtMs))
                        if (candidates.size >= MAX_CANDIDATES) return true
                    }
                }
                return false
            }
            val inRange = hits.filter { (it - lineMs) in MIN_OFFSET_MS..MAX_OFFSET_MS }
            val chosen = if (inRange.size > MAX_HITS_PER_NGRAM) {
                inRange.sortedBy { abs(it - lineMs) }.take(MAX_HITS_PER_NGRAM)
            } else {
                inRange
            }
            for (capTimeMs in chosen) {
                candidates.add(Match(lineIndex, capTimeMs - lineMs))
                if (candidates.size >= MAX_CANDIDATES) return true
            }
            return false
        }

        outer@ for ((lineIndex, line) in lines.withIndex()) {
            if (line.isGap) continue
            if (line.words.isNotEmpty()) {
                val normWords = line.words.mapNotNull { w ->
                    normalizeToken(w.text).takeIf { it.isNotEmpty() }?.let { w.startMs to it }
                }
                for (k in 0..normWords.size - 3) {
                    val key = "${normWords[k].second} ${normWords[k + 1].second} ${normWords[k + 2].second}"
                    val hits = capIndex[key] ?: continue
                    if (addNearestHits(lineIndex, normWords[k].first, hits)) break@outer
                }
            } else {
                val tokens = line.text.split(WHITESPACE_REGEX).map(::normalizeToken).filter { it.isNotEmpty() }
                if (tokens.size >= 3) {
                    val key = "${tokens[0]} ${tokens[1]} ${tokens[2]}"
                    val hits = capIndex[key] ?: continue
                    if (addNearestHits(lineIndex, line.timeMs, hits)) break@outer
                }
            }
        }
        if (candidates.isEmpty()) return 0L

        candidates.sortBy { it.dtMs }
        var best: Cluster? = null
        val closestByLine = HashMap<Int, Match>()
        val dts = ArrayList<Long>()
        val deviations = ArrayList<Long>()
        var lo = 0
        var hi = 0
        for (i in candidates.indices) {
            val centerDt = candidates[i].dtMs
            if (i > 0 && centerDt == candidates[i - 1].dtMs) continue
            while (centerDt - candidates[lo].dtMs > CLUSTER_WINDOW_MS) lo++
            while (hi < candidates.size && candidates[hi].dtMs - centerDt <= CLUSTER_WINDOW_MS) hi++
            if (hi - lo < (best?.distinctCount ?: 2)) continue

            closestByLine.clear()
            for (j in lo until hi) {
                val m = candidates[j]
                val dist = abs(m.dtMs - centerDt)
                val prev = closestByLine[m.lineIndex]
                if (prev == null || dist < abs(prev.dtMs - centerDt)) {
                    closestByLine[m.lineIndex] = m
                }
            }
            if (closestByLine.isEmpty()) continue
            dts.clear()
            for (m in closestByLine.values) dts.add(m.dtMs)
            dts.sort()
            val median = medianOfSorted(dts)
            deviations.clear()
            for (dt in dts) deviations.add(abs(dt - median))
            deviations.sort()
            val mad = medianOfSorted(deviations)
            val spread = dts.last() - dts.first()
            val cluster = Cluster(
                distinctCount = dts.size,
                median = median,
                mad = mad,
                spread = spread,
            )
            if (best == null || isBetterCluster(cluster, best)) {
                best = cluster
            }
        }

        val winner = best ?: return 0L
        val lastLyricMs = lines.filterNot { it.isGap }.maxOfOrNull { it.sungUntilMs ?: it.endMs } ?: 0L
        val countOk = winner.distinctCount >= 3 || (
            winner.distinctCount >= 2 &&
                fileDurationMs > 0L &&
                lastLyricMs > 0L &&
                abs(fileDurationMs - lastLyricMs) >= TWO_MATCH_DURATION_DELTA_MS &&
                winner.spread <= TWO_MATCH_MAX_SPREAD_MS
            )
        if (!countOk ||
            winner.mad > MAX_MAD_MS ||
            abs(winner.median) < MIN_APPLY_OFFSET_MS ||
            winner.median !in MIN_OFFSET_MS..MAX_OFFSET_MS
        ) {
            return 0L
        }
        return winner.median
    }

    private fun isBetterCluster(candidate: Cluster, current: Cluster): Boolean {
        if (candidate.distinctCount != current.distinctCount) {
            return candidate.distinctCount > current.distinctCount
        }
        if (candidate.mad != current.mad) {
            return candidate.mad < current.mad
        }
        return abs(candidate.median) < abs(current.median)
    }

    private fun medianOfSorted(sorted: List<Long>): Long {
        val n = sorted.size
        if (n == 0) return 0L
        return if (n % 2 == 1) {
            sorted[n / 2]
        } else {
            (sorted[n / 2 - 1] + sorted[n / 2]) / 2L
        }
    }

    /**
     * Extracts an intro skip offset from SponsorBlock `skipSegments` JSON if a
     * `music_offtopic` intro segment starts at or before 2.5s, ends at or after 1.5s,
     * and the downloaded file has enough duration headroom for the shifted lyrics.
     */
    fun sponsorBlockIntroOffsetMs(
        segmentsJson: String,
        lines: List<LyricLine>,
        fileDurationMs: Long,
    ): Long {
        if (segmentsJson.isBlank()) return 0L
        val array = runCatching { lyricsJson.parseToJsonElement(segmentsJson) as? JsonArray }.getOrNull()
            ?: return 0L
        val lastLyricMs = lines.filterNot { it.isGap }.maxOfOrNull { line ->
            line.sungUntilMs ?: line.words.maxOfOrNull { it.endMs } ?: line.timeMs
        } ?: 0L

        for (element in array) {
            val obj = element as? JsonObject ?: continue
            val category = (obj["category"] as? JsonPrimitive)?.contentOrNull ?: continue
            if (category != "music_offtopic") continue
            val seg = obj["segment"] as? JsonArray ?: continue
            if (seg.size < 2) continue
            val startSec = (seg[0] as? JsonPrimitive)?.doubleOrNull ?: continue
            val endSec = (seg[1] as? JsonPrimitive)?.doubleOrNull ?: continue
            if (startSec <= 2.5 && endSec >= 1.5) {
                val offsetMs = (endSec * 1000.0).toLong()
                if (offsetMs < MIN_APPLY_OFFSET_MS || offsetMs > MAX_OFFSET_MS) {
                    return 0L
                }
                if (fileDurationMs > 0L && lastLyricMs > 0L &&
                    lastLyricMs + offsetMs > fileDurationMs + SPONSORBLOCK_HEADROOM_TOLERANCE_MS
                ) {
                    return 0L
                }
                return offsetMs
            }
        }
        return 0L
    }

    private suspend fun sendAsync(request: Request): String? {
        val call = alignClient.newCall(request)
        return suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    val result = runCatching {
                        response.use {
                            if (!it.isSuccessful) null else it.body?.string()
                        }
                    }
                    if (cont.isActive) {
                        result.fold({ cont.resume(it) }, { cont.resumeWithException(it) })
                    }
                }
            })
        }
    }

    /**
     * Fetches YouTube player caption metadata and eagerly prefetches the best initial caption
     * track words with a short timeout. SponsorBlock is fetched lazily inside [align] only when
     * explicitly enabled via `allowSponsorBlock = true`. Never throws; returns empty [Signals]
     * on error/timeout.
     */
    suspend fun fetchAlignmentSignals(videoId: String): Signals = withContext(Dispatchers.IO) {
        if (!VIDEO_ID_REGEX.matches(videoId)) return@withContext Signals()
        withTimeoutOrNull(SIGNALS_TIMEOUT_MS) {
            fetchCaptionSignals(videoId)
        } ?: Signals()
    }

    private fun baseLanguageCode(raw: String?): String? {
        val cleaned = raw?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
        return cleaned.substringBefore('-').substringBefore('_').substringBefore('.')
    }

    private fun matchesLanguage(track: CaptionTrack, targetLang: String): Boolean {
        val targetBase = baseLanguageCode(targetLang) ?: return false
        val trackBase = baseLanguageCode(track.languageCode) ?: return false
        return trackBase == targetBase || (targetBase == "he" && trackBase == "iw") || (targetBase == "iw" && trackBase == "he")
    }

    private val LATIN_STOPWORDS: Map<String, Set<String>> = mapOf(
        "en" to setOf("the", "and", "you", "that", "with", "for", "your", "dont", "cant", "not", "this", "from", "have", "know", "just", "like", "what", "when", "all"),
        "es" to setOf("que", "de", "la", "el", "en", "con", "por", "para", "como", "pero", "mas", "estoy", "quiero", "tengo", "todo", "esta", "sin", "cuando", "aqui"),
        "fr" to setOf("les", "des", "est", "une", "que", "qui", "pour", "dans", "pas", "sur", "plus", "avec", "tout", "comme", "mais", "nous", "vous", "sont", "cest"),
        "de" to setOf("und", "der", "die", "das", "ich", "nicht", "ist", "ein", "eine", "mit", "von", "zu", "auf", "fur", "aber", "wie", "wenn", "wir", "mich"),
        "pt" to setOf("que", "nao", "com", "uma", "por", "para", "mais", "como", "voce", "meu", "sua", "tudo", "mas", "isso", "aqui", "quando", "estou", "sem"),
        "it" to setOf("che", "non", "per", "una", "con", "come", "piu", "sono", "tutto", "ma", "del", "della", "questo", "quando", "anche", "solo", "sempre", "mia"),
        "tr" to setOf("bir", "ve", "bu", "da", "de", "ile", "icin", "gibi", "ama", "ben", "sen", "var", "yok", "cok", "daha", "her", "kadar", "olan", "benim"),
    )

    private fun detectLyricLanguageHint(lines: List<LyricLine>): String? {
        if (lines.isEmpty()) return null
        val text = buildString {
            for (line in lines) {
                if (line.isGap) continue
                append(line.text).append(' ')
                if (length > 2_000) break
            }
        }
        if (text.isBlank()) return null

        var arabic = 0
        var kana = 0
        var hangul = 0
        var han = 0
        var cyrillic = 0
        var devanagari = 0
        var greek = 0
        var hebrew = 0
        var thai = 0
        var latin = 0
        for (ch in text) {
            when (ch) {
                in '\u0600'..'\u06FF', in '\u0750'..'\u077F' -> arabic++
                in '\u3040'..'\u30FF' -> kana++
                in '\uAC00'..'\uD7AF', in '\u1100'..'\u11FF' -> hangul++
                in '\u4E00'..'\u9FFF' -> han++
                in '\u0400'..'\u04FF' -> cyrillic++
                in '\u0900'..'\u097F' -> devanagari++
                in '\u0370'..'\u03FF' -> greek++
                in '\u0590'..'\u05FF' -> hebrew++
                in '\u0E00'..'\u0E7F' -> thai++
                in 'A'..'Z', in 'a'..'z', in '\u00C0'..'\u024F' -> latin++
            }
        }
        val nonLatinTotal = arabic + kana + hangul + han + cyrillic + devanagari + greek + hebrew + thai
        if (nonLatinTotal >= 5) {
            return when {
                kana >= 3 -> "ja"
                hangul >= 5 -> "ko"
                arabic >= 5 -> "ar"
                cyrillic >= 5 -> "ru"
                devanagari >= 5 -> "hi"
                greek >= 5 -> "el"
                hebrew >= 5 -> "he"
                thai >= 5 -> "th"
                han >= 5 -> "zh"
                else -> null
            }
        }
        if (latin < 10) return null

        val tokens = text.split(WHITESPACE_REGEX).map(::normalizeToken).filter { it.isNotEmpty() }
        if (tokens.size < 6) return null
        val scores = HashMap<String, Int>()
        for ((lang, stops) in LATIN_STOPWORDS) {
            var score = 0
            for (tok in tokens) {
                if (tok in stops) score++
            }
            if (score > 0) scores[lang] = score
        }
        if (scores.isEmpty()) return null
        val ranked = scores.entries.sortedByDescending { it.value }
        val top = ranked[0]
        val second = ranked.getOrNull(1)?.value ?: 0
        return if (top.value >= 3 && top.value >= second * 2) top.key else null
    }

    /**
     * Selects the caption track most likely to match the video's original spoken/sung language
     * (never blindly defaulting to English translations on non-English music videos).
     *
     * Priority:
     * 1. Track matching the detected language/script of [lyricLines] (manual before `asr`).
     * 2. Track matching [originalAudioLanguage] (manual before `asr`).
     * 3. Track at [defaultCaptionTrackIndex] if valid.
     * 4. First available track.
     */
    internal fun selectCaptionTrack(
        tracks: List<CaptionTrack>,
        originalAudioLanguage: String?,
        defaultCaptionTrackIndex: Int?,
        lyricLines: List<LyricLine>,
    ): CaptionTrack? {
        if (tracks.isEmpty()) return null
        fun pickBestIn(candidates: List<CaptionTrack>): CaptionTrack? =
            candidates.firstOrNull { it.kind != "asr" } ?: candidates.firstOrNull()

        val lyricLang = detectLyricLanguageHint(lyricLines)
        if (lyricLang != null) {
            val matching = tracks.filter { matchesLanguage(it, lyricLang) }
            if (matching.isNotEmpty()) return pickBestIn(matching)
            if (lyricLang == "ru") {
                val cyrillicFallback = tracks.filter { baseLanguageCode(it.languageCode) in setOf("ru", "uk", "bg", "sr", "be") }
                if (cyrillicFallback.isNotEmpty()) return pickBestIn(cyrillicFallback)
            }
        }

        if (!originalAudioLanguage.isNullOrBlank()) {
            val matching = tracks.filter { matchesLanguage(it, originalAudioLanguage) }
            if (matching.isNotEmpty()) return pickBestIn(matching)
        }

        if (defaultCaptionTrackIndex != null && defaultCaptionTrackIndex in tracks.indices) {
            return tracks[defaultCaptionTrackIndex]
        }

        return tracks.firstOrNull()
    }

    private suspend fun fetchCaptionSignals(videoId: String): Signals {
        return try {
            val bodyJson = buildJsonObject {
                put("videoId", videoId)
                putJsonObject("context") {
                    putJsonObject("client") {
                        put("clientName", "ANDROID")
                        put("clientVersion", ANDROID_CLIENT_VERSION)
                        put("hl", "en")
                        put("gl", "US")
                    }
                }
            }.toString()
            val playerRequest = Request.Builder()
                .url(INNERTUBE_PLAYER_URL)
                .header("User-Agent", LYRICS_AGENT)
                .post(bodyJson.toRequestBody(JSON_MEDIA_TYPE))
                .build()
            val playerBody = sendAsync(playerRequest) ?: return Signals()

            val root = lyricsJson.parseToJsonElement(playerBody).jsonObject
            val renderer = root["captions"]?.jsonObject
                ?.get("playerCaptionsTracklistRenderer")?.jsonObject
                ?: return Signals()
            val rawTracks = renderer["captionTracks"]?.jsonArray
                ?.mapNotNull { it as? JsonObject }
                ?: return Signals()
            val tracks = rawTracks.mapNotNull { obj ->
                val baseUrl = obj["baseUrl"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
                val lang = obj["languageCode"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val kind = obj["kind"]?.jsonPrimitive?.contentOrNull
                CaptionTrack(languageCode = lang, kind = kind, baseUrl = baseUrl)
            }
            if (tracks.isEmpty()) return Signals()

            val defaultAudioLang = root["streamingData"]?.jsonObject
                ?.get("adaptiveFormats")?.jsonArray
                ?.mapNotNull { it as? JsonObject }
                ?.firstNotNullOfOrNull { fmt ->
                    val audioTrack = fmt["audioTrack"]?.jsonObject ?: return@firstNotNullOfOrNull null
                    val isDefault = audioTrack["audioIsDefault"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull() == true
                    if (!isDefault) return@firstNotNullOfOrNull null
                    baseLanguageCode(audioTrack["id"]?.jsonPrimitive?.contentOrNull)
                }
                ?: tracks.firstOrNull { it.kind == "asr" }?.let { baseLanguageCode(it.languageCode) }

            val defaultAudioIdx = renderer["defaultAudioTrackIndex"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()
            val defaultCaptionTrackIndex = renderer["audioTracks"]?.jsonArray
                ?.getOrNull(defaultAudioIdx ?: 0)?.jsonObject
                ?.get("defaultCaptionTrackIndex")?.jsonPrimitive?.contentOrNull?.toIntOrNull()

            val initial = selectCaptionTrack(
                tracks = tracks,
                originalAudioLanguage = defaultAudioLang,
                defaultCaptionTrackIndex = defaultCaptionTrackIndex,
                lyricLines = emptyList(),
            ) ?: return Signals(captionTracks = tracks, originalAudioLanguage = defaultAudioLang, defaultCaptionTrackIndex = defaultCaptionTrackIndex)

            val words = fetchTrackWords(initial.baseUrl)
            Signals(
                captionWords = words,
                captionTracks = tracks,
                originalAudioLanguage = defaultAudioLang,
                defaultCaptionTrackIndex = defaultCaptionTrackIndex,
                fetchedTrackUrl = initial.baseUrl,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Signals()
        }
    }

    private suspend fun fetchTrackWords(baseUrl: String): List<TimedWord> {
        return try {
            val timedTextUrl = if (baseUrl.contains("fmt=")) baseUrl else {
                val sep = if ('?' in baseUrl) '&' else '?'
                "$baseUrl${sep}fmt=srv3"
            }
            val captionRequest = Request.Builder()
                .url(timedTextUrl)
                .header("User-Agent", LYRICS_AGENT)
                .get()
                .build()
            val xml = sendAsync(captionRequest) ?: return emptyList()
            parseTimedTextWords(xml)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
    }

    private suspend fun fetchSponsorBlockJson(videoId: String): String? {
        return try {
            val encodedCategories = URLEncoder.encode("""["music_offtopic"]""", "UTF-8")
            val encodedId = URLEncoder.encode(videoId, "UTF-8")
            val url = "$SPONSORBLOCK_API_URL?videoID=$encodedId&categories=$encodedCategories"
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", LYRICS_AGENT)
                .get()
                .build()
            sendAsync(request)?.takeIf { it.isNotBlank() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Aligns [lines] against YouTube captions (and optional SponsorBlock fallback when
     * [allowSponsorBlock] is `true`) for [sourceUrl]. Returns [lines] unchanged when the URL is
     * not YouTube, lyrics are unsynced, or no reliable offset is found.
     */
    suspend fun align(
        lines: List<LyricLine>,
        sourceUrl: String,
        fileDurationMs: Long,
        preloadedSignals: Signals? = null,
        allowSponsorBlock: Boolean = false,
    ): List<LyricLine> {
        if (lines.isEmpty() || lines.none { it.timeMs > 0L }) return lines
        val ytId = extractVideoId(sourceUrl) ?: return lines
        val signals = preloadedSignals ?: fetchAlignmentSignals(ytId)
        val captionWords = if (signals.captionTracks.isNotEmpty()) {
            val preferred = selectCaptionTrack(
                tracks = signals.captionTracks,
                originalAudioLanguage = signals.originalAudioLanguage,
                defaultCaptionTrackIndex = signals.defaultCaptionTrackIndex,
                lyricLines = lines,
            )
            if (preferred != null && preferred.baseUrl != signals.fetchedTrackUrl) {
                withTimeoutOrNull(ALT_CAPTION_TIMEOUT_MS) { fetchTrackWords(preferred.baseUrl) }
                    ?: emptyList()
            } else {
                signals.captionWords
            }
        } else {
            signals.captionWords
        }
        var offset = estimateOffsetMs(lines, captionWords, fileDurationMs)
        if (offset == 0L && allowSponsorBlock) {
            val sponsorJson = signals.sponsorBlockJson
                ?: withTimeoutOrNull(1_500L) { fetchSponsorBlockJson(ytId) }
            if (!sponsorJson.isNullOrBlank()) {
                offset = sponsorBlockIntroOffsetMs(sponsorJson, lines, fileDurationMs)
            }
        }
        return lines.shiftedBy(offset)
    }
}

/**
 * Shifts all timestamps in this lyric list (line start, `sungUntilMs`, words, syllables,
 * and nested background vocal) by [offsetMs], clamping to `>= 0L`.
 * Preserves an existing leading `0L` intro gap without shifting or duplicating it, and adds
 * one if the shifted first non-gap line now starts at or after [MIN_GAP_MS].
 */
fun List<LyricLine>.shiftedBy(offsetMs: Long): List<LyricLine> {
    if (offsetMs == 0L || isEmpty()) return this
    val shifted = map { it.shiftBy(offsetMs) }
    val firstNonGap = shifted.firstOrNull { !it.isGap }
    val hasLeadingGap = shifted.firstOrNull()?.let { it.isGap && it.timeMs == 0L } == true
    return if (firstNonGap != null && firstNonGap.timeMs >= MIN_GAP_MS && !hasLeadingGap) {
        listOf(LyricLine(0L, "")) + shifted
    } else {
        shifted
    }
}

private fun LyricLine.shiftBy(offsetMs: Long): LyricLine {
    if (isGap && timeMs == 0L) return this
    return copy(
        timeMs = (timeMs + offsetMs).coerceAtLeast(0L),
        sungUntilMs = sungUntilMs?.let { (it + offsetMs).coerceAtLeast(0L) },
        words = words.map { w ->
            w.copy(
                startMs = (w.startMs + offsetMs).coerceAtLeast(0L),
                endMs = (w.endMs + offsetMs).coerceAtLeast(0L),
                syllables = w.syllables.map { s ->
                    s.copy(
                        startMs = (s.startMs + offsetMs).coerceAtLeast(0L),
                        endMs = (s.endMs + offsetMs).coerceAtLeast(0L),
                    )
                },
            )
        },
        background = background?.shiftBy(offsetMs),
    )
}
