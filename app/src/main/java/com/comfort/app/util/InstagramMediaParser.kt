package com.comfort.app.util

import android.net.Uri
import android.util.Base64
import com.comfort.app.data.VideoQuality
import com.comfort.app.data.VideoSiteRouter
import com.comfort.app.util.BackgroundBrowserExtractor.ExtractedMedia
import com.comfort.app.util.BackgroundBrowserExtractor.Slide
import com.comfort.app.util.BackgroundBrowserExtractor.StoryTarget
import com.comfort.app.util.BackgroundBrowserExtractor.Version
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/**
 * Pure URL, DASH MPD, `efg`, embedded-JSON metadata, and passive-candidate parsing helpers used by
 * [BackgroundBrowserExtractor], kept separate from Android WebView lifecycle management.
 */
internal object InstagramMediaParser {

    internal data class Candidate(
        val url: String,
        val headers: Map<String, String>,
        val isAudio: Boolean,
        val isVideo: Boolean,
        val qualityRank: Int,
        val seenAt: Long,
        /** Which video it's a track of (the efg's xpv_asset_id: a video's picture and its sound
         * share it); null if the link doesn't say. */
        val assetId: String? = null,
    )

    internal data class PageMeta(
        val title: String,
        val uploader: String,
        val takenAt: Long?,
        val description: String,
        val cover: String,
        val slides: List<Slide>,
        val dashManifest: String = "",
    )

    private data class DashTrack(
        val url: String,
        val isVideo: Boolean,
        val shortSide: Int,
        val bandwidth: Long,
    )

    internal data class DashPick(
        val videoUrl: String,
        val audioUrl: String?,
        val note: String,
    )

    internal data class Efg(val tag: String?, val bitrate: Int, val assetId: String?)

    internal val VIDEO_EXT = Regex("""\.(mp4|webm|m4v|mov)(?:[?#]|$)""", RegexOption.IGNORE_CASE)
    internal val AUDIO_EXT = Regex("""\.(m4a|mp3|aac|opus)(?:[?#]|$)""", RegexOption.IGNORE_CASE)
    internal val IMAGE_EXT = Regex("""\.(jpe?g|webp|png|heic)(?:[?#]|$)""", RegexOption.IGNORE_CASE)
    private val HEIGHT_RE = Regex("""(\d{3,4})p""", RegexOption.IGNORE_CASE)
    private val QUALITY_Q_RE = Regex("""_q(\d+)\b""", RegexOption.IGNORE_CASE)

    private val REELS_FEED_PATH = Regex("""^/(?:(?!share/)[A-Za-z0-9_.]+/)?(reels?|tv)/(?!audio(?:/|$))([A-Za-z0-9_-]+)""", RegexOption.IGNORE_CASE)
    private val STORY_HIGHLIGHT_PATH = Regex("""^/stories/highlights/(\d+)(?:/(\d+))?/?$""", RegexOption.IGNORE_CASE)
    private val STORY_USER_PATH = Regex("""^/stories/([A-Za-z0-9_.]+)(?:/(\d+))?/?$""", RegexOption.IGNORE_CASE)
    private val RESERVED_STORY_USERS = setOf(
        "highlights", "p", "reel", "reels", "tv", "stories", "explore", "accounts", "direct",
        "about", "legal", "developer", "developers", "challenge", "consent", "session", "api",
        "graphql", "static", "web", "share", "privacy", "terms", "help", "nametag",
    )
    private val SESSION_ID_COOKIE_RE = Regex("""(?:^|;\s*)sessionid=[^;\s]""")

    /**
     * The post's own page for [link]. "/reels/CODE" opens the scrolling Reels feed on the desktop
     * site, which loads the next reels too, so another's video could be taken for this one's;
     * "/reel/CODE" is the post alone. A profile's "/name/reel/CODE" likewise. Others as given (a
     * "/share/..." link has to be followed to find its post).
     */
    private val POST_CODE_PATH = Regex("""^/(?:(?!share/)[A-Za-z0-9_.]+/)?(?:p/([A-Za-z0-9_-]+)|(?:reels?|tv)/(?!audio(?:/|$))([A-Za-z0-9_-]+))""", RegexOption.IGNORE_CASE)

    private val ON_INSTAGRAM_RE = Regex("""^(.+?)\s+on\s+Instagram(?::\s*["“]?(.+?)["”]?)?$""", RegexOption.IGNORE_CASE)
    private val DESC_AUTHOR_RE = Regex("""-\s*([A-Za-z0-9._]+)\s+on\s+[A-Z][a-z]+\s+\d+,\s+\d{4}:\s*["“]?(.+?)["”]?$""")
    private val GENERIC_TITLE_RE = Regex("""^(?:\(\d+\)\s*)?Instagram(?:\s*[-•|]\s*.*)?$""", RegexOption.IGNORE_CASE)
    private val WHITESPACE_RE = Regex("""\s+""")
    private val BLANK_LINES_RE = Regex("""\n{3,}""")
    private val ASSET_ID_RE = Regex(""""xpv_asset_id"\s*:\s*"?(\d+)""")

    private fun pathOf(link: String): String =
        runCatching { java.net.URI(link).path }.getOrNull()
            ?: runCatching { Uri.parse(link).path }.getOrNull().orEmpty()

    /** A post's code from its link ("/p/CODE", "/reel/CODE", ...); null for any other page. */
    fun postCode(link: String): String? =
        POST_CODE_PATH.find(pathOf(link))
            ?.let { it.groupValues[1].ifEmpty { it.groupValues[2] } }

    /** Story or highlight coordinates from [link], or null if [link] is not an Instagram story/highlight URL. */
    fun storyTarget(link: String): StoryTarget? {
        if (!VideoSiteRouter.isInstagramHost(link)) return null
        val path = pathOf(link)
        STORY_HIGHLIGHT_PATH.matchEntire(path)?.let { m ->
            return StoryTarget(
                username = null,
                itemPk = m.groupValues[2].ifBlank { null },
                highlightId = m.groupValues[1],
            )
        }
        STORY_USER_PATH.matchEntire(path)?.let { m ->
            val user = m.groupValues[1]
            if (user.lowercase() in RESERVED_STORY_USERS) return null
            return StoryTarget(
                username = user,
                itemPk = m.groupValues[2].ifBlank { null },
                highlightId = null,
            )
        }
        return null
    }

    fun hasSessionCookie(cookies: String?): Boolean =
        !cookies.isNullOrBlank() && SESSION_ID_COOKIE_RE.containsMatchIn(cookies)

    fun isVideoOnlyUrl(link: String): Boolean =
        REELS_FEED_PATH.containsMatchIn(pathOf(link))

    fun postPage(link: String): String {
        val m = REELS_FEED_PATH.find(pathOf(link))
        if (m != null) {
            val kind = if (m.groupValues[1].equals("tv", ignoreCase = true)) "tv" else "reel"
            return "https://www.instagram.com/$kind/${m.groupValues[2]}/"
        }
        val trimmed = link.trim()
        val uri = runCatching { java.net.URI(trimmed) }.getOrNull() ?: return ""
        val host = uri.host?.lowercase().orEmpty()
        if (!VideoSiteRouter.isInstagramHostName(host)) return ""
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return ""
        val authority = uri.rawAuthority?.takeIf { it.isNotBlank() } ?: return ""
        val path = uri.rawPath.orEmpty()
        val query = uri.rawQuery?.let { "?$it" }.orEmpty()
        return "https://$authority$path$query"
    }

    fun isAuthOrChallenge(path: String?, cfg: InstagramExtractorConfig.Config): Boolean {
        val p = path?.lowercase() ?: return false
        return cfg.authPathPrefixes.any { p.startsWith(it.lowercase()) }
    }

    fun isAllowedMediaUrl(url: String, cfg: InstagramExtractorConfig.Config? = null): Boolean {
        val parsed = runCatching { Uri.parse(url) }.getOrNull() ?: return false
        if (!parsed.scheme.equals("https", ignoreCase = true)) return false
        val host = parsed.host?.lowercase().orEmpty()
        if (VideoSiteRouter.isInstagramHostName(host)) return true
        val suffixes = cfg?.mediaHostSuffixes?.takeIf { it.isNotEmpty() }
            ?: return VideoSiteRouter.isInstagramCdnHostName(host)
        return suffixes.any { s ->
            val clean = s.lowercase().removePrefix(".")
            host == clean || host.endsWith(".$clean")
        }
    }

    /** What the page's data alone settles: a carousel, the post's quality list, a story/highlight
     * item from `reels_media`, or a photo on a non-video-only URL. A reel/TV link never settles on
     * a cover photo, and a single non-story video without a quality list waits on what the player fetches. */
    fun PageMeta.isDecisive(videoOnly: Boolean, isStory: Boolean = false): Boolean =
        slides.size > 1 || dashManifest.isNotBlank() ||
            (isStory && slides.size == 1) ||
            (!videoOnly && slides.size == 1 && !slides[0].isVideo)

    /** The result from the page's data ([meta]) and what the player fetched ([base]), with the
     * post's date and whole caption when the page had them. */
    fun build(
        meta: PageMeta?,
        base: ExtractedMedia?,
        finalUrl: String,
        pageUrl: String,
        userAgent: String,
        quality: VideoQuality,
    ): ExtractedMedia? = buildMedia(meta, base, finalUrl, pageUrl, userAgent, quality)?.let { got ->
        if (meta == null) got else got.copy(
            uploadedAt = meta.takenAt ?: got.uploadedAt,
            description = meta.description.ifBlank { got.description },
            coverUrl = meta.cover.ifBlank { null } ?: got.coverUrl,
            dashManifest = meta.dashManifest.ifBlank { got.dashManifest },
        )
    }

    private fun buildMedia(
        meta: PageMeta?,
        base: ExtractedMedia?,
        finalUrl: String,
        pageUrl: String,
        userAgent: String,
        quality: VideoQuality,
    ): ExtractedMedia? {
        val videoOnly = isVideoOnlyUrl(finalUrl) || isVideoOnlyUrl(pageUrl)
        if (meta != null && meta.slides.size > 1) {
            val first = meta.slides.first()
            return ExtractedMedia(
                primaryUrl = first.url,
                pairedAudioUrl = null,
                isVideo = first.isVideo,
                pageTitle = meta.title.ifBlank { base?.pageTitle.orEmpty() },
                uploader = meta.uploader.ifBlank { base?.uploader.orEmpty() },
                referer = finalUrl,
                userAgent = userAgent,
                carouselSlides = meta.slides,
            )
        }
        // If the page's embedded JSON contains the full DASH MPD manifest, pick directly from
        // all available rungs according to [quality] — immune to slow-connection ABR downshifts.
        val dashPick = meta?.dashManifest?.takeIf { it.isNotBlank() }?.let { parseDashManifest(it, quality) }
        if (dashPick != null) {
            return ExtractedMedia(
                durationMs = meta.slides.singleOrNull()?.durationMs,
                primaryUrl = dashPick.videoUrl,
                pairedAudioUrl = dashPick.audioUrl ?: base?.pairedAudioUrl,
                isVideo = true,
                pageTitle = meta.title.ifBlank { base?.pageTitle.orEmpty() },
                uploader = meta.uploader.ifBlank { base?.uploader.orEmpty() },
                referer = base?.referer ?: finalUrl,
                userAgent = userAgent,
                extraHeaders = base?.extraHeaders.orEmpty(),
                qualityNote = dashPick.note,
            )
        }
        val only = meta?.slides?.singleOrNull()
        // A photo: the page data's, its largest size. What the player fetched may have been a
        // smaller copy, for the size it was shown at. A video: the version picked by the quality
        // setting, not the rung the player happened to start on (360p on a slow network, set to
        // Best). Not a "photo" over a video the player fetched (or on a /reel/ or /tv/ link): the
        // page's data says photo for a reel it has only the cover of.
        if (only != null && (!videoOnly || only.isVideo) &&
            (base == null || (!only.isVideo && !base.isVideo) || (only.isVideo && only.picked))
        ) {
            return ExtractedMedia(
                durationMs = only.durationMs,
                primaryUrl = only.url,
                pairedAudioUrl = null,
                isVideo = only.isVideo,
                pageTitle = meta.title.ifBlank { base?.pageTitle.orEmpty() },
                uploader = meta.uploader.ifBlank { base?.uploader.orEmpty() },
                referer = finalUrl,
                userAgent = userAgent,
                extraHeaders = base?.extraHeaders.orEmpty(),
                carouselSlides = meta.slides,
            )
        }
        if (base == null || (videoOnly && !base.isVideo)) return null
        return if (meta != null) {
            base.copy(
                durationMs = meta.slides.singleOrNull()?.takeIf { base.isVideo }?.durationMs,
                pageTitle = meta.title.ifBlank { base.pageTitle },
                uploader = meta.uploader.ifBlank { base.uploader },
            )
        } else {
            base
        }
    }

    /**
     * Parses Instagram's embedded DASH MPD XML (`video_dash_manifest`) and selects the best video
     * track matching [quality] (using short-side resolution just like yt-dlp's `res:N`) plus the
     * highest-bitrate paired audio track.
     */
    fun parseDashManifest(xml: String, quality: VideoQuality): DashPick? {
        val tracks = mutableListOf<DashTrack>()
        runCatching {
            val parser = android.util.Xml.newPullParser()
            parser.setFeature(org.xmlpull.v1.XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            parser.setInput(java.io.StringReader(xml))
            var adaptMime = ""
            var repMime = ""
            var repWidth = 0
            var repHeight = 0
            var repBandwidth = 0L
            var inBaseUrl = false
            val baseUrlBuf = StringBuilder()
            var event = parser.eventType
            while (event != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                when (event) {
                    org.xmlpull.v1.XmlPullParser.START_TAG -> when (parser.name.lowercase()) {
                        "adaptationset" -> {
                            adaptMime = parser.getAttributeValue(null, "mimeType")
                                ?: parser.getAttributeValue(null, "contentType")
                                ?: ""
                        }
                        "representation" -> {
                            repMime = parser.getAttributeValue(null, "mimeType") ?: adaptMime
                            repWidth = parser.getAttributeValue(null, "width")?.toIntOrNull() ?: 0
                            repHeight = parser.getAttributeValue(null, "height")?.toIntOrNull() ?: 0
                            repBandwidth = parser.getAttributeValue(null, "bandwidth")?.toLongOrNull() ?: 0L
                        }
                        "baseurl" -> {
                            inBaseUrl = true
                            baseUrlBuf.setLength(0)
                        }
                    }
                    org.xmlpull.v1.XmlPullParser.TEXT -> if (inBaseUrl) baseUrlBuf.append(parser.text)
                    org.xmlpull.v1.XmlPullParser.END_TAG -> when (parser.name.lowercase()) {
                        "baseurl" -> {
                            inBaseUrl = false
                            val u = baseUrlBuf.toString().trim()
                            if (isAllowedMediaUrl(u)) {
                                val lowerMime = repMime.lowercase()
                                val isVideo = lowerMime.startsWith("video") || (repWidth > 0 && repHeight > 0 && !lowerMime.startsWith("audio"))
                                val isAudio = lowerMime.startsWith("audio")
                                if (isVideo || isAudio) {
                                    val shortSide = if (repWidth > 0 && repHeight > 0) minOf(repWidth, repHeight) else maxOf(repWidth, repHeight)
                                    tracks += DashTrack(u, isVideo, shortSide, repBandwidth)
                                }
                            }
                        }
                        "representation" -> {
                            repMime = ""
                            repWidth = 0
                            repHeight = 0
                            repBandwidth = 0L
                        }
                        "adaptationset" -> adaptMime = ""
                    }
                }
                event = parser.next()
            }
        }
        val videos = tracks.filter { it.isVideo }
        if (videos.isEmpty()) return null
        val chosenVideo = when {
            quality == VideoQuality.LOWEST || quality == VideoQuality.AUDIO_ONLY ->
                videos.minWithOrNull(compareBy<DashTrack> { if (it.shortSide > 0) it.shortSide else Int.MAX_VALUE }.thenBy { it.bandwidth })
            quality.resolutionCap() != null -> {
                val cap = quality.resolutionCap()!!
                videos.filter { it.shortSide in 1..cap }
                    .maxWithOrNull(compareBy<DashTrack> { it.shortSide }.thenBy { it.bandwidth })
                    ?: videos.minWithOrNull(compareBy<DashTrack> { if (it.shortSide > 0) it.shortSide else Int.MAX_VALUE }.thenBy { it.bandwidth })
            }
            else ->
                videos.maxWithOrNull(compareBy<DashTrack> { it.shortSide }.thenBy { it.bandwidth })
        } ?: return null
        val chosenAudio = tracks.filter { !it.isVideo }.maxByOrNull { it.bandwidth }
        val kbps = chosenVideo.bandwidth / 1000
        val note = "dash ${chosenVideo.shortSide}p ${kbps}kbps (${videos.size} rungs)"
        return DashPick(chosenVideo.url, chosenAudio?.url, note)
    }

    fun parseInstagramMetadata(
        rawJsResult: String,
        fallbackTitle: String,
        quality: VideoQuality,
        story: StoryTarget? = null,
    ): PageMeta? {
        val obj = runCatching {
            val unwrapped = JSONTokener(rawJsResult).nextValue() as? String ?: return null
            JSONObject(unwrapped)
        }.getOrNull() ?: return null

        val docTitle = obj.optString("title").trim()
        val ogTitle = obj.optString("ogTitle").trim()
        val ogDesc = obj.optString("ogDesc").trim()
        val h1 = obj.optString("h1").trim()
        val domAuthor = obj.optString("author").trim().removePrefix("@")
        val jsonCaption = obj.optString("jsonCaption").trim()
        val jsonAuthor = obj.optString("jsonAuthor").trim().removePrefix("@")
        val dashManifest = obj.optString("dashManifest").trim()

        val slides = buildList {
            val arr = obj.optJSONArray("slides")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val isVideo = item.optBoolean("isVideo", false)
                    // A video: the version the quality setting asks for, of those the post has
                    // (they're whole files with their sound), not always the largest.
                    val version = if (isVideo) pickVersion(item.optJSONArray("versions"), quality) else null
                    val u = version ?: item.optString("url").trim()
                    if (isAllowedMediaUrl(u)) {
                        add(
                            Slide(
                                url = u, isVideo = isVideo, thumb = item.optString("thumb").trim().takeIf { isAllowedMediaUrl(it) }, picked = version != null,
                                durationMs = item.optDouble("dur", 0.0).takeIf { isVideo && it > 0.0 }?.let { (it * 1000).toLong() },
                            ),
                        )
                    }
                }
            }
        }

        var uploader: String
        var caption: String
        val rawTitle: String
        if (story != null) {
            // Story/highlight pages show a "View as <you>" interstitial and generic "Stories • Instagram"
            // title, so ignore DOM h1/ogTitle/author scraping and trust only the reels_media JSON + URL.
            uploader = jsonAuthor.ifBlank { story.username.orEmpty() }
            caption = jsonCaption
            rawTitle = caption.ifBlank {
                when {
                    story.highlightId != null -> "Highlight ${story.highlightId}"
                    story.itemPk != null -> "Story ${story.itemPk}"
                    else -> "Stories"
                }
            }
        } else {
            uploader = jsonAuthor.ifBlank {
                domAuthor.takeIf { it.isNotBlank() && !it.equals("Instagram", ignoreCase = true) }.orEmpty()
            }
            caption = jsonCaption

            // 1. Parse "Author on Instagram: \"caption\"" from ogTitle or docTitle.
            for (candidate in listOf(ogTitle, docTitle)) {
                val m = ON_INSTAGRAM_RE.find(candidate) ?: continue
                if (uploader.isBlank()) uploader = m.groupValues[1].trim().removePrefix("@")
                val c = m.groupValues[2].trim()
                if (c.isNotBlank() && caption.isBlank()) caption = c
            }

            // 2. Parse "12K likes, 4 comments - username on May 1, 2026: \"caption\"" from ogDesc.
            DESC_AUTHOR_RE.find(ogDesc)?.let { m ->
                if (uploader.isBlank()) uploader = m.groupValues[1].trim()
                val c = m.groupValues[2].trim()
                if (c.isNotBlank() && caption.isBlank()) caption = c
            }

            // 3. Rendered <h1> caption is often the most complete caption on logged-in desktop reels.
            if (h1.isNotBlank() && !GENERIC_TITLE_RE.matches(h1)) {
                if (caption.isBlank() || h1.length > caption.length) caption = h1
            }

            // 4. Non-generic ogTitle / docTitle / fallbackTitle.
            rawTitle = caption.ifBlank {
                listOf(ogTitle, docTitle, fallbackTitle)
                    .firstOrNull { it.isNotBlank() && !GENERIC_TITLE_RE.matches(it) }
                    .orEmpty()
            }
        }

        val cleanTitle = rawTitle
            .replace(WHITESPACE_RE, " ")
            .trim(' ', '"', '“', '”', '\'')
            .let { if (it.length > 120) it.take(119).trimEnd() + "…" else it }

        val cleanUploader = uploader
            .replace(WHITESPACE_RE, " ")
            .trim()
            .take(60)

        val takenAt = obj.optLong("takenAt", 0L).takeIf { it > 0 }
        // Whole, its line breaks kept (trailing spaces and blank runs aside).
        val description = caption.lines().joinToString("\n") { it.trimEnd() }.replace(BLANK_LINES_RE, "\n\n").trim()
        return PageMeta(
            title = cleanTitle, uploader = cleanUploader, takenAt = takenAt, description = description,
            cover = obj.optString("cover").trim().takeIf { isAllowedMediaUrl(it) }.orEmpty(),
            slides = slides, dashManifest = dashManifest,
        )
    }

    private fun pickVersion(versions: JSONArray?, quality: VideoQuality): String? {
        if (versions == null) return null
        val all = (0 until versions.length()).mapNotNull { i ->
            val o = versions.optJSONObject(i) ?: return@mapNotNull null
            val url = o.optString("url").trim().takeIf { it.startsWith("http") } ?: return@mapNotNull null
            Version(url, o.optInt("w", 0), o.optInt("h", 0))
        }
        return pickVersion(all, quality)?.url
    }

    /** The version [quality] asks for: by the short side, as yt-dlp's res:N (the largest under
     * the cap, else the smallest there is), the largest for Best, the smallest for Lowest/Audio-only. */
    fun pickVersion(all: List<Version>, quality: VideoQuality): Version? {
        if (all.isEmpty()) return null
        val smallest = { all.minByOrNull { if (it.shortSide > 0) it.shortSide else Int.MAX_VALUE } }
        val cap = quality.resolutionCap()
        return when {
            quality == VideoQuality.LOWEST ||
                quality == VideoQuality.AUDIO_ONLY -> smallest()
            cap != null -> all.filter { it.shortSide in 1..cap }.maxByOrNull { it.shortSide } ?: smallest()
            else -> all.maxByOrNull { it.shortSide }
        }
    }

    /** `vencode_tag`, bitrate and `xpv_asset_id` from Instagram's base64-encoded JSON `efg` query
     * param. The id read as text: it can be longer than a double holds exactly. */
    fun decodeEfg(url: String): Efg? {
        val efg = runCatching { Uri.parse(url).getQueryParameter("efg") }.getOrNull() ?: return null
        val jsonText = runCatching {
            val padded = efg.replace('-', '+').replace('_', '/')
            String(Base64.decode(padded, Base64.DEFAULT), Charsets.UTF_8)
        }.getOrNull() ?: return null
        return runCatching {
            val obj = JSONObject(jsonText)
            Efg(obj.optString("vencode_tag").ifBlank { null }, obj.optInt("bitrate", 0), ASSET_ID_RE.find(jsonText)?.groupValues?.get(1))
        }.getOrNull()
    }

    fun isHighTierVideo(efgBitrate: Int, rank: Int): Boolean =
        if (efgBitrate > 0) efgBitrate >= 1_000_000 else rank >= 80_000

    fun qualityRank(efgTag: String?, bitrate: Int, url: String): Int {
        if (bitrate > 0) return bitrate
        if (efgTag == null) return 100
        val lower = efgTag.lowercase()
        val qTier = QUALITY_Q_RE.find(lower)?.groupValues?.get(1)?.toIntOrNull()
        if (qTier != null) return qTier * 1000
        val height = HEIGHT_RE.find(lower)?.groupValues?.get(1)?.toIntOrNull()
        val base = when {
            height != null -> height * 100
            "progressive" in lower -> 72_000
            "vp9" in lower -> 70_000
            "h264" in lower -> 60_000
            else -> 20_000
        }
        return base + if ("bytestart=" !in url) 10 else 0
    }

    fun pickBest(
        items: List<Candidate>,
        pageTitle: String,
        pageUrl: String,
        userAgent: String,
    ): ExtractedMedia? {
        // Only the video the page started on, the post's own: the page can load others' as well
        // (a feed's next reels, a carousel's other videos), and the best of them all was taken,
        // another reel's at times, with this one's sound. Tracks of one video share an asset id;
        // the first video seen is the post's. Links that don't say are kept as before.
        val firstAsset = items.filter { it.isVideo && it.assetId != null }.minByOrNull { it.seenAt }?.assetId
        val own = if (firstAsset == null) items else items.filter { it.assetId == null || it.assetId == firstAsset }
        val videos = own.filter { it.isVideo }.sortedWith(
            compareByDescending<Candidate> { it.qualityRank }.thenBy { it.seenAt },
        )
        // A post ("/p/") whose page loaded more than one video is a carousel (a reel's page loads
        // others' too, but a post's doesn't): one of its videos, whichever the player loaded best,
        // isn't the post. The engines download it whole instead.
        val isPost = runCatching { Uri.parse(pageUrl).pathSegments }.getOrNull().orEmpty().any { it.equals("p", ignoreCase = true) }
        if (isPost && items.filter { it.isVideo }.mapNotNull { it.assetId }.distinct().size > 1) return null
        if (videos.isNotEmpty()) {
            val bestVideo = videos.first()
            val audio = own.filter { it.isAudio }.let { a -> a.filter { it.assetId == firstAsset && firstAsset != null }.ifEmpty { a } }.minByOrNull { it.seenAt }
            val referer = bestVideo.headers.entries
                .firstOrNull { it.key.equals("Referer", ignoreCase = true) }?.value ?: pageUrl
            return ExtractedMedia(
                primaryUrl = bestVideo.url,
                pairedAudioUrl = audio?.url,
                isVideo = true,
                pageTitle = pageTitle,
                referer = referer,
                userAgent = userAgent,
                extraHeaders = bestVideo.headers,
            )
        }
        // Only return a single-image post; multi-image carousels only load the first slide passively,
        // so returning null lets Instaloader/gallery-dl fetch all slides cleanly.
        val images = items.filter { !it.isVideo && !it.isAudio }
        if (images.size == 1) {
            val img = images.first()
            val referer = img.headers.entries
                .firstOrNull { it.key.equals("Referer", ignoreCase = true) }?.value ?: pageUrl
            return ExtractedMedia(
                primaryUrl = img.url,
                pairedAudioUrl = null,
                isVideo = false,
                pageTitle = pageTitle,
                referer = referer,
                userAgent = userAgent,
                extraHeaders = img.headers,
            )
        }
        return null
    }
}
